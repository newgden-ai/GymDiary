// supabase/functions/telegram-auth/index.ts   (update34: защита от перебора, «захвата заранее», без утечки текста ошибок)
//
// Что делает: принимает initData из Telegram Mini App, проверяет её подлинность
// (что данные действительно от Telegram, а не подделаны), создаёт/находит профиль
// пользователя и выдаёт код, с которым фронтенд получает настоящую сессию Supabase.
//
// Секреты, которые нужно задать в Supabase (Project Settings → Edge Functions → Secrets,
// или командой `supabase secrets set`):
//   TELEGRAM_BOT_TOKEN      — токен от BotFather
//   SUPABASE_URL            — подставляется автоматически Supabase, вручную не нужно
//   SUPABASE_SERVICE_ROLE_KEY — подставляется автоматически Supabase, вручную не нужно

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const BOT_TOKEN = Deno.env.get("TELEGRAM_BOT_TOKEN")!;
const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;
const SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
const MAX_AUTH_AGE_SECONDS = 86400; // initData считается свежей не дольше суток

const admin = createClient(SUPABASE_URL, SERVICE_ROLE_KEY);

async function hmacRaw(keyBytes: Uint8Array, message: string): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey(
    "raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]
  );
  const sig = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(message));
  return new Uint8Array(sig);
}
function toHex(bytes: Uint8Array): string {
  return Array.from(bytes).map((b) => b.toString(16).padStart(2, "0")).join("");
}

// Официальный алгоритм проверки Telegram WebApp initData:
// https://core.telegram.org/bots/webapps#validating-data-received-via-the-mini-app
async function verifyInitData(initData: string, botToken: string) {
  const params = new URLSearchParams(initData);
  const hash = params.get("hash");
  if (!hash) return null;
  params.delete("hash");

  const pairs: string[] = [];
  for (const [k, v] of params.entries()) pairs.push(`${k}=${v}`);
  pairs.sort();
  const dataCheckString = pairs.join("\n");

  const secretKey = await hmacRaw(new TextEncoder().encode("WebAppData"), botToken);
  const computed = toHex(await hmacRaw(secretKey, dataCheckString));
  // сравнение без утечки по времени
  if (computed.length !== hash.length) return null;
  let diff = 0;
  for (let i = 0; i < computed.length; i++) diff |= computed.charCodeAt(i) ^ hash.charCodeAt(i);
  if (diff !== 0) return null;

  const authDate = Number(params.get("auth_date") || 0);
  const age = Date.now() / 1000 - authDate;
  if (!authDate || age > MAX_AUTH_AGE_SECONDS || age < -300) return null;   // устаревшие и «из будущего» данные не принимаем

  const userRaw = params.get("user");
  if (!userRaw) return null;
  const u = JSON.parse(userRaw) as { id: number; first_name?: string; last_name?: string; username?: string };
  if (!Number.isSafeInteger(u?.id) || u.id <= 0) return null;
  return u;
}
const ipOf = (req: Request) => (req.headers.get("cf-connecting-ip") ?? req.headers.get("x-forwarded-for") ?? "").split(",")[0].trim() || "?";
async function sha(t: string) { return toHex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(t)))).slice(0, 20); }
const fail = (msg: string, status: number, h: Record<string, string>) => new Response(JSON.stringify({ error: msg }), { status, headers: h });

Deno.serve(async (req) => {
  const corsHeaders = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "content-type, apikey, authorization",
  };
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });

  try {
    // update34: не больше 60 попыток входа за 10 минут с одного адреса (stage42; без таблицы — не блокируем)
    try {
      const { data: okRate, error: rlErr } = await admin.rpc("gd_rate_hit", { p_key: "auth:" + await sha(ipOf(req)), p_max: 60, p_window_sec: 600 });
      if (!rlErr && okRate === false) return fail("Слишком много попыток входа — подождите несколько минут", 429, corsHeaders);
    } catch (_) { /* счётчик недоступен */ }
    const { initData } = await req.json();
    if (typeof initData === "string" && initData.length > 8192) return fail("initData слишком длинная", 400, corsHeaders);
    if (!initData) {
      return new Response(JSON.stringify({ error: "initData отсутствует" }), { status: 400, headers: corsHeaders });
    }

    const tgUser = await verifyInitData(initData, BOT_TOKEN);
    if (!tgUser) {
      return new Response(JSON.stringify({ error: "Подпись Telegram не прошла проверку" }), { status: 401, headers: corsHeaders });
    }

    const syntheticEmail = `tg${tgUser.id}@telegram.trendnevnik.local`;
    const displayName = [tgUser.first_name, tgUser.last_name].filter(Boolean).join(" ") || "Без имени";

    // Ищем пользователя по telegram_id в profiles (это наш источник правды,
    // так как auth.admin.listUsers не умеет фильтровать по метаданным надёжно)
    const { data: existing, error: profileLookupError } = await admin
      .from("profiles")
      .select("id")
      .eq("telegram_id", tgUser.id)
      .maybeSingle();

    if (profileLookupError) console.log("PROFILE_LOOKUP_ERROR:", JSON.stringify(profileLookupError));

    let userId: string;

    if (existing) {
      userId = existing.id;
    } else {
      const mk = () => admin.auth.admin.createUser({
        email: syntheticEmail,
        email_confirm: true,
        user_metadata: { telegram_id: tgUser.id, telegram_username: tgUser.username },
      });
      let { data: created, error: createErr } = await mk();
      if (createErr) {
        // защита от «захвата заранее»: кто-то зарегистрировал этот служебный адрес сам (через открытую регистрацию).
        // Такая учётка не наша (нет профиля) — удаляем её и создаём настоящую.
        const { data: gl } = await admin.auth.admin.generateLink({ type: "magiclink", email: syntheticEmail });
        const squat = gl?.user;
        if (squat && !(await admin.from("profiles").select("id").eq("id", squat.id).maybeSingle()).data) {
          console.log("SQUATTED_EMAIL_REMOVED", squat.id);
          await admin.auth.admin.deleteUser(squat.id);
          ({ data: created, error: createErr } = await mk());
        }
      }
      if (createErr || !created?.user) {
        console.log("CREATE_USER_ERROR", createErr?.message);
        return fail("Не удалось создать пользователя", 500, corsHeaders);
      }
      userId = created.user.id;

      const { error: profileErr } = await admin.from("profiles").insert({
        id: userId,
        telegram_id: tgUser.id,
        telegram_username: tgUser.username ?? null,
        name: displayName,
      });
      if (profileErr) {
        console.log("CREATE_PROFILE_ERROR", profileErr.message);
        return fail("Не удалось создать профиль", 500, corsHeaders);
      }
    }

    // Обновляем имя/username на случай, если человек их поменял в Telegram
    await admin.from("profiles").update({
      telegram_username: tgUser.username ?? null,
      name: displayName,
    }).eq("id", userId);

    // Выпускаем одноразовый код для входа (magic link OTP), которым фронтенд
    // на следующем шаге обменяется на настоящую сессию через supabase.auth.verifyOtp
    const { data: linkData, error: linkErr } = await admin.auth.admin.generateLink({
      type: "magiclink",
      email: syntheticEmail,
    });
    if (linkErr || !linkData) {
      console.log("LINK_ERROR", linkErr?.message);
      return fail("Не удалось выпустить код входа", 500, corsHeaders);
    }

    return new Response(JSON.stringify({
      email: syntheticEmail,
      otp: linkData.properties.email_otp,
    }), { headers: { ...corsHeaders, "Content-Type": "application/json" } });
  } catch (e) {
    console.log("AUTH_ERROR", String(e));
    return fail("Ошибка входа, попробуйте ещё раз", 500, corsHeaders);
  }
});
