// supabase/functions/telegram-bot/index.ts
//
// Один обработчик на три источника запросов:
//  1) Telegram webhook (заголовок X-Telegram-Bot-Api-Secret-Token = BOT_WEBHOOK_SECRET):
//     /start и анкета (возраст, пол, вес, рост, цель, приватность), ответы про активность за день.
//  2) Приложение: { action: "workout_done", workout_id } + Authorization: Bearer <сессия пользователя>
//     → итог тренировки участнику и его тренерам.
//  3) Расписание (pg_cron, заголовок x-cron-secret = CRON_SECRET): { action: "cron", kind }
//     kind: "morning" — зарядка, "evening" — вопрос об активности, "motivation" — >2 дней без тренировок, "water" — напоминание о воде (10, 13, 16, 19 ч), "daily" (00:00) — итоги прошедшего дня и периодов,
//           "notify" — отправка накопленных уведомлений (заявки в друзья, тренерство).
//
// Секреты (supabase secrets set ...): TELEGRAM_BOT_TOKEN, BOT_WEBHOOK_SECRET, CRON_SECRET,
//   MINI_APP_URL (адрес index.html, напр. https://newgden-ai.github.io/GymDiary/), APP_TZ (по умолчанию Asia/Tashkent).
// Деплой: supabase functions deploy telegram-bot --no-verify-jwt

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { BOT_I18N } from "./i18n.ts";

// номер сборки: бот называет его по /version и пишет в лог — сразу видно, развернулась ли новая версия
const BOT_VERSION = "2026-12-13 · update41";
const BOT_TOKEN = Deno.env.get("TELEGRAM_BOT_TOKEN")!;
const WEBHOOK_SECRET = Deno.env.get("BOT_WEBHOOK_SECRET") ?? "";
const CRON_SECRET = Deno.env.get("CRON_SECRET") ?? "";
const APP_URL = (Deno.env.get("MINI_APP_URL") ?? "").replace(/\/?$/, "/").replace(/index\.html\/$/, "");
const TZ = Deno.env.get("APP_TZ") ?? "Asia/Tashkent";
const SUPABASE_URL = (Deno.env.get("SUPABASE_URL") ?? "").replace(/\/$/, "");
const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);

const cors = { "Access-Control-Allow-Origin": "*", "Access-Control-Allow-Headers": "content-type, apikey, authorization" };
const json = (o: unknown, status = 200) => new Response(JSON.stringify(o), { status, headers: { ...cors, "Content-Type": "application/json" } });

// ---------------- update34: защита от перебора и спама ----------------
// сравнение секретов без утечки по времени
const safeEq = (a: string, b: string) => { if (!a || !b || a.length !== b.length) return false; let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i); return d === 0; };
const clientIp = (req: Request) => (req.headers.get("cf-connecting-ip") ?? req.headers.get("x-forwarded-for") ?? "").split(",")[0].trim() || "?";
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const RL_MEM = new Map<string, { t: number; n: number }>();
// не больше max запросов за windowSec: сначала память функции, затем общий счётчик в базе (stage42; нет таблицы — не блокируем)
async function allowed(key: string, max: number, windowSec: number, memOnly = false) {
  const now = Date.now(), m = RL_MEM.get(key);
  if (m && now - m.t < windowSec * 1000) { if (++m.n > max) return false; } else RL_MEM.set(key, { t: now, n: 1 });
  if (RL_MEM.size > 5000) for (const [k, v] of RL_MEM) if (now - v.t > 3600_000) RL_MEM.delete(k);
  if (memOnly) return true;
  try { const { data, error } = await admin.rpc("gd_rate_hit", { p_key: key, p_max: max, p_window_sec: windowSec }); if (!error && data === false) return false; } catch (_) { /* счётчик недоступен */ }
  return true;
}
const tooMany = () => json({ error: "too_many" }, 429);
const ipKey = async (req: Request) => (await sha256hex("ip:" + clientIp(req))).slice(0, 20);   // IP не храним в открытом виде

// ---------------- Telegram API ----------------
async function tg(method: string, body: Record<string, unknown>) {
  const r = await fetch(`https://api.telegram.org/bot${BOT_TOKEN}/${method}`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
  });
  const j = await r.json().catch(() => ({}));
  if (!j.ok) console.log("TG_ERROR", method, JSON.stringify(j));
  return j;
}
const send = (chat_id: number, text: string, extra: Record<string, unknown> = {}) =>
  tg("sendMessage", { chat_id, text, parse_mode: "HTML", ...extra });
// фото: сначала по ссылке; если Telegram не смог скачать — качаем сами и отправляем файлом;
// если и так не вышло — отправляем текст с пометкой, какая ссылка не открылась (видно, что чинить)
async function sendPhotoSafe(chat_id: number, url: string, caption: string, extra: Record<string, unknown> = {}) {
  const r = await tg("sendPhoto", { chat_id, photo: url, caption, parse_mode: "HTML", ...extra });
  if (r.ok) return { ok: true, how: "url" };
  let status = 0;
  try {
    const img = await fetch(url); status = img.status;
    if (img.ok) {
      const fd = new FormData();
      fd.append("chat_id", String(chat_id)); fd.append("caption", caption); fd.append("parse_mode", "HTML");
      if (extra.reply_markup) fd.append("reply_markup", JSON.stringify(extra.reply_markup));
      fd.append("photo", new Blob([await img.arrayBuffer()], { type: img.headers.get("content-type") ?? "image/jpeg" }), url.split("/").pop() ?? "photo.jpg");
      const up = await (await fetch(`https://api.telegram.org/bot${BOT_TOKEN}/sendPhoto`, { method: "POST", body: fd })).json();
      if (up.ok) return { ok: true, how: "upload" };
      console.log("TG_UPLOAD_ERROR", JSON.stringify(up));
    }
  } catch (e) { console.log("IMG_FETCH_ERROR", url, String(e)); }
  await send(chat_id, caption + `\n\n<i>(картинка не загрузилась: ${esc(url)} — ${status || "нет ответа"})</i>`, extra);
  return { ok: false, status };
}
const kb = (rows: [string, string][][]) => ({ reply_markup: { inline_keyboard: rows.map((r) => r.map(([text, callback_data]) => ({ text, callback_data }))) } });
// кнопка открывает нужную вкладку приложения: ?open=food | stats | admin
const OPEN_VIEW: Record<string, string> = { "🍽 Открыть калории": "food", "💧 Отметить воду": "food", "📊 Открыть статистику": "stats", "🛡️ Открыть админ-панель": "admin" };
const appKb = (text = "📒 Открыть дневник", lang = "ru") => APP_URL ? { reply_markup: { inline_keyboard: [[{ text: L(lang, text), web_app: { url: APP_URL + (OPEN_VIEW[text] ? "?open=" + OPEN_VIEW[text] : "") } }]] } } : {};
const esc = (s: unknown) => String(s ?? "").replace(/[&<>]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" }[c]!));
const pick = <T,>(a: T[]) => a[Math.floor(Math.random() * a.length)];

// ---------------- языки ----------------
// язык человека: выбранный в приложении (profiles.lang) → язык Telegram → русский; тексты — в i18n.ts (ключ = русская фраза)
const LANGS = ["ru", "uk", "en", "fr", "es", "it", "uz", "tr", "zh", "ja", "ko"];
const LOCALE: Record<string, string> = { ru: "ru-RU", uk: "uk-UA", en: "en-GB", fr: "fr-FR", es: "es-ES", it: "it-IT", uz: "uz-Latn-UZ", tr: "tr-TR", zh: "zh-CN", ja: "ja-JP", ko: "ko-KR" };
function normLang(code?: string | null) {
  const c = String(code ?? "").toLowerCase().split(/[-_]/)[0];
  if (LANGS.includes(c)) return c;
  return ["be", "kk", "ky", "tg", "hy", "az", "ka", "tt", "ba"].includes(c) || !c ? "ru" : "en";
}
const langOf = (p: any, from?: any) => p?.lang && LANGS.includes(p.lang) ? p.lang : normLang(from?.language_code);
// род: женщинам — женские формы. key — общий ключ перевода; ruM/ruF — русские формы (и украинские переводы по этим ключам, если есть)
const genderCache = new Map<string, string>();
async function genderOf(uid?: string | null) {
  if (!uid) return "m";
  if (!genderCache.has(uid)) { const { data } = await admin.from("profile_details").select("gender").eq("user_id", uid).maybeSingle(); genderCache.set(uid, data?.gender === "female" ? "f" : "m"); }
  return genderCache.get(uid)!;
}
function G(lang: string, g: string, key: string, ruM: string, ruF: string, v: Record<string, unknown> = {}) {
  const ru = g === "f" ? ruF : ruM;
  if (lang === "ru") return L("ru", ru, v);
  return BOT_I18N[lang]?.[ru] ? L(lang, ru, v) : L(lang, key, v);
}
// L(lang, "Русская фраза {x}", {x}) — перевод + подстановка
function L(lang: string, ru: string, v: Record<string, unknown> = {}) {
  const t = (lang !== "ru" && BOT_I18N[lang]?.[ru]) || ru;
  return t.replace(/\{(\w+)\}/g, (m, k) => (k in v ? String(v[k]) : m));
}

function today(offsetDays = 0) {
  const d = new Date(Date.now() + offsetDays * 86400000);
  return new Intl.DateTimeFormat("en-CA", { timeZone: TZ, year: "numeric", month: "2-digit", day: "2-digit" }).format(d);
}

// ---------------- тексты ----------------
// первое нажатие /start
const WELCOME = "Привет, {name}! 👋\n\nЭто <b>GymDiary</b> — дневник тренировок прямо в Telegram.\n\n🏋️ Записывайте подходы, веса и повторы — тоннаж, рекорды и прогресс посчитаются сами.\n🏆 Получайте ачивки и постеры «Light weight, baby!» за личные рекорды.\n🍽 Считайте калории и БЖУ — больше 2000 продуктов и блюд.\n👥 Тренируйтесь с друзьями и тренером: он видит ваши тренировки и питание, если вы разрешите.\n📊 Итоги тренировок, недели и месяца, утренняя зарядка — я пришлю сюда.\n\nСначала 6 коротких вопросов — это минута. Ответы видите только вы, пока сами не решите иначе.";
// описание бота в Telegram (ставится командой /set_descriptions — только админ)
const BOT_SHORT = "Дневник тренировок: подходы, тоннаж, рекорды, ачивки, калории и тренер — прямо в Telegram 💪";
const BOT_LONG = "GymDiary — дневник тренировок прямо в Telegram.\n\n• Подходы, веса и повторы: тоннаж, рекорды и прогресс считаются сами.\n• Сотни ачивок и постеры «Light weight, baby!» за личные рекорды.\n• Калории и БЖУ: больше 2000 продуктов и блюд.\n• Тренер видит тренировки и питание подопечных, друзья — ваши ачивки.\n• Итоги тренировок, недели и месяца и утренняя зарядка — от бота.\n\nНажмите «Запустить» 👇";
// женские формы мотивационных фраз (по тому же номеру; null — фраза одинакова для всех)
const MOTIVATION_F: (string | null)[] = [null, "Помнишь, зачем ты начинала? Один шаг — одна тренировка. Сегодня отличный день, чтобы вернуться!", null, null, null,
  "Твоя будущая «я» скажет спасибо за сегодняшнюю тренировку. Не подводи её!", null, null, null, null];
const MOTIVATION = [
  "Уже несколько дней без тренировки. Мышцы скучают — даже 20 минут сегодня лучше, чем ничего 💪",
  "Помнишь, зачем ты начинал? Один шаг — одна тренировка. Сегодня отличный день, чтобы вернуться!",
  "Форма не уходит за пару дней, но привычка — уходит. Запланируй тренировку прямо сейчас 📅",
  "Лучшая тренировка — та, которая состоялась. Даже лёгкая. Погнали? 🔥",
  "Дисциплина побеждает мотивацию. Надень кроссовки — остальное приложится 👟",
  "Твой будущий «я» скажет спасибо за сегодняшнюю тренировку. Не подводи его!",
  "Перерыв — это нормально. Возвращение — это сила. Жду твою следующую тренировку 💪",
  "Небольшая цель на сегодня: 15 минут движения. Справишься? Уверен, что да!",
  "Прогресс любит регулярность. Два дня отдыха были, пора снова в бой 🏋️",
  "Light weight, baby! Штанга сама себя не поднимет 😉",
];
// утренняя картинка и подпись — парой (bot/morning/NN.jpg)
const MORNING_SET: [string, string][] = [
  ["01", "Доброе утро! ☀️ Потянись: руки вверх и 5 глубоких вдохов — тело просыпается."],
  ["02", "Доброе утро! Вращения плечами и наклоны в стороны — по 10–15 повторений в каждую сторону 💪"],
  ["03", "Подъём! 30 «джампинг-джеков» — и кровь побежала быстрее 🔥"],
  ["04", "Доброе утро! Выпады — по 8 на каждую ногу. Спокойно, без рывков."],
  ["05", "Доброе утро! Планка 30 секунд: живот подтянут, спина ровная ⏱"],
  ["06", "Доброе утро! Наклон вперёд: тянемся к носкам 20 секунд, колени мягкие."],
  ["07", "Кошка-корова 10–15 плавных повторов — спина будет благодарна весь день 🐱🐮"],
  ["08", "Доброе утро! Шаг на месте 1 минуту, колени высоко — разгоняем пульс 👟"],
  ["09", "Не залипай в телефон — вставай! Шаг на месте 1 минуту, колени высоко."],
  ["10", "Утренний комплекс на 5 минут: потянись, плечи, наклоны, приседания, прыжки, выпады, планка, наклон вперёд, кошка-корова, шаг на месте ✅"],
];

const GOALS: [string, string][] = [
  ["lose", "Похудеть"], ["mass", "Набрать мышечную массу"], ["strength", "Стать сильнее"],
  ["endurance", "Выносливость"], ["health", "Здоровье и тонус"], ["rehab", "Восстановление после травмы"], ["other", "Другое"],
];
const ACTIVITIES: [string, string][] = [
  ["work", "😮‍💨 Тяжёлый рабочий день, нет сил"], ["steps", "🚶 Много шагов за день"],
  ["moving", "📦 Переезд / закупки, таскал тяжёлое"], ["house", "🧹 Уборка, дача, работа по дому"],
  ["outdoor", "🚴 Прогулка, велосипед, плавание"], ["sport", "⚽ Игры, танцы, спорт с друзьями"],
  ["kids", "👶 Дети / выгул собаки"], ["sick", "🤒 Болею / восстанавливаюсь"], ["other", "✍️ Другое"],
];

// ---------------- профиль ----------------
async function ensureProfile(from: { id: number; first_name?: string; last_name?: string; username?: string }) {
  const { data: existing } = await admin.from("profiles").select("*").eq("telegram_id", from.id).maybeSingle();
  if (existing) return existing;
  // человек сначала написал боту, а приложение ещё не открывал — создаём пользователя так же, как telegram-auth
  const email = `tg${from.id}@telegram.trendnevnik.local`;
  const name = [from.first_name, from.last_name].filter(Boolean).join(" ") || "Без имени";
  const { data: created, error } = await admin.auth.admin.createUser({ email, email_confirm: true, user_metadata: { telegram_id: from.id, telegram_username: from.username } });
  let id = created?.user?.id;
  if (!id) { // пользователь есть в auth, но без профиля
    const { data: list } = await admin.auth.admin.listUsers({ page: 1, perPage: 1000 });
    id = list?.users.find((u) => u.email === email)?.id;
    if (!id) throw new Error("createUser: " + error?.message);
  }
  await admin.from("profiles").insert({ id, telegram_id: from.id, telegram_username: from.username ?? null, name });
  const { data } = await admin.from("profiles").select("*").eq("id", id).single();
  return data;
}
// ошибки базы не глотаем: иначе бот «не помнит» шаг анкеты и задаёт один и тот же вопрос по кругу
const must = async (p: PromiseLike<{ error: any }>, what: string) => {
  const { error } = await p;
  if (error) throw new Error(`${what}: ${error.message}`);
};
const setState = (id: string, state: Record<string, unknown>) => must(admin.from("profiles").update({ bot_state: state }).eq("id", id), "profiles.bot_state");
const saveDetails = (id: string, patch: Record<string, unknown>) =>
  must(admin.from("profile_details").upsert({ user_id: id, ...patch, updated_at: new Date().toISOString() }, { onConflict: "user_id" }), "profile_details");

// ---------------- анкета ----------------
async function askAge(chat: number, id: string, lang: string) {
  await setState(id, { step: "age" });
  await send(chat, L(lang, "Сколько вам лет? Напишите число."));
}
async function askGender(chat: number, id: string, lang: string) {
  await setState(id, { step: "gender" });
  await send(chat, L(lang, "Ваш пол:"), kb([[[L(lang, "👨 Мужской"), "g:male"], [L(lang, "👩 Женский"), "g:female"]]]));
}
async function askGoal(chat: number, id: string, lang: string) {
  await setState(id, { step: "goal" });
  await send(chat, L(lang, "Какая у вас цель занятий?"), kb(GOALS.map(([k, t]) => [[L(lang, t), "goal:" + k]])));
}
async function askPrivacy(chat: number, id: string, lang: string) {
  await setState(id, { step: "privacy" });
  await send(chat,
    L(lang, "Кто может видеть ваши данные (возраст, пол, вес, рост, цель)?\nПо умолчанию — только вы. Изменить можно в приложении: Участники → вы → «Личные данные»."),
    kb([[[L(lang, "🔒 Только я"), "priv:me"]], [[L(lang, "🏋️ Я и мой тренер"), "priv:trainer"]], [[L(lang, "👥 Все мои участники"), "priv:all"]]]));
}
// язык ещё не сохранён — запоминаем язык Telegram (в приложении его можно сменить)
async function withLang(p: any, from: any) {
  if (!p.lang) { p.lang = normLang(from?.language_code); await admin.from("profiles").update({ lang: p.lang }).eq("id", p.id); }
  return langOf(p, from);
}

async function onMessage(msg: any) {
  if (!msg.from || msg.chat?.type !== "private") return;
  const chat = msg.chat.id as number;
  const text = String(msg.text ?? "").trim().replace(/^(\/\w+)@\w+/, "$1");  // /cmd@имя_бота → /cmd
  console.log("BOT_MESSAGE", BOT_VERSION, text.slice(0, 40));
  const p = await ensureProfile(msg.from);
  const lang = await withLang(p, msg.from);
  const st = (p.bot_state ?? {}) as Record<string, any>;

  // N5: фото с подписью #прогресс прямо в чат — попадает в «Фото прогресса» в приложении
  if (msg.photo && PHOTO_TAG.test(String(msg.caption ?? ""))) {
    const row = await savePhotoRow(p.id, msg, today(), String(msg.caption ?? "").replace(PHOTO_TAG, "").trim());
    await send(chat, row ? L(lang, "📸 Фото сохранено в «Фото прогресса».") : L(lang, "Не получилось сохранить фото — попробуйте позже."));
    return;
  }
  const lm = /^\/start login_([0-9a-f]{32})$/.exec(text);
  if (lm) {   // T4: вход в установленное приложение — только после явного подтверждения (защита от чужой ссылки)
    const h = await sha256hex(lm[1]);
    const { data: lc } = await admin.from("login_codes").select("*").eq("code_hash", h).is("telegram_id", null).eq("used", false).gt("created_at", new Date(Date.now() - 600_000).toISOString()).maybeSingle();
    if (!lc) { await send(chat, L(lang, "Ссылка для входа устарела. Нажмите «Войти через Telegram» в приложении ещё раз.")); return; }
    await send(chat, L(lang, "Войти в Light Weight на новом устройстве?") + (lc.device ? "\n" + L(lang, "Устройство: {d}", { d: esc(lc.device) }) : "") + "\n\n" + L(lang, "⚠️ Подтверждайте, только если сами только что нажали «Войти через Telegram». Если ссылку прислал кто-то другой — нажмите «Отмена»: иначе он получит доступ к вашему дневнику."),
      kb([[[L(lang, "✅ Да, это я"), "lgn:" + h.slice(0, 40)]], [[L(lang, "Отмена"), "lgn:no"]]]));
    return;
  }
  if (text === "/logout") return signOutAll(chat, p, lang);
  if (text.startsWith("/start")) {
    if (!p.onboarded) {
      await send(chat, L(lang, WELCOME, { name: esc(p.name) }), appKb(undefined, lang));
      return askAge(chat, p.id, lang);
    }
    await setState(p.id, {});
    return send(chat, L(lang, "С возвращением, {name}! Записывайте тренировки в дневнике 👇\n\n/profile — заново заполнить анкету\n/reminders — вкл/выкл напоминания", { name: esc(p.name) }), appKb(undefined, lang));
  }
  if (text === "/profile") return askAge(chat, p.id, lang);
  if (text === "/report") {   // проверить отчёт: итоги последних 7 дней
    const d = today(); const cur = await periodStats(p.id, addDays(d, -6), d);
    return send(chat, L(lang, "📊 Последние 7 дней: тренировок <b>{n}</b>, тоннаж <b>{ton} кг</b>{cardio}.\nПолные итоги придут в воскресенье, в конце месяца, квартала и года в 21:00.",
      { n: cur.n, ton: fmt(cur.ton, lang), cardio: cur.km ? L(lang, ", кардио {km} км", { km: Math.round(cur.km * 10) / 10 }) : "" }));
  }
  if (text === "/set_descriptions" && p.role === "admin") {   // описание бота на всех языках
    const res: string[] = [];
    for (const l of LANGS) {
      const code = l === "ru" ? undefined : l;
      const a = await tg("setMyShortDescription", { short_description: L(l, BOT_SHORT).slice(0, 120), ...(code ? { language_code: code } : {}) });
      const b = await tg("setMyDescription", { description: L(l, BOT_LONG).slice(0, 512), ...(code ? { language_code: code } : {}) });
      res.push(`${l}: ${a.ok && b.ok ? "✅" : "❌ " + (a.description ?? b.description ?? "")}`);
      await sleep(60);
    }
    return send(chat, "Описание бота обновлено:\n" + res.join("\n"));
  }
  if (text === "/version") return send(chat, `Версия бота / Bot version: <b>${BOT_VERSION}</b>\nMINI_APP_URL: <code>${esc(APP_URL || "—")}</code>\nlang: ${lang}`);
  if (text === "/test_images") {
    if (!APP_URL) return send(chat, "⚠️ Секрет MINI_APP_URL не задан — боту неоткуда брать картинки.");
    await send(chat, `Проверяю картинки по адресу приложения:\n<code>${esc(APP_URL)}</code>`);
    const a = await sendPhotoSafe(chat, `${APP_URL}img/weak/01.jpg`, "Тест: картинка");
    const b = await sendPhotoSafe(chat, `${APP_URL}bot/morning/01.jpg`, "Тест: утренняя картинка");
    const c = await sendPhotoSafe(chat, `${APP_URL}img/weak/01.jpg`, "Тест: «Ну давай, заплачь!!!»");
    return send(chat, a.ok && b.ok && c.ok ? "✅ Картинки доступны." : "❌ Часть картинок недоступна — проверьте, что папки img/ и bot/ запушены и MINI_APP_URL указывает на адрес приложения.");
  }
  if (text === "/reminders") {
    const on = !p.reminders;
    await admin.from("profiles").update({ reminders: on }).eq("id", p.id);
    return send(chat, on ? L(lang, "🔔 Напоминания включены.") : L(lang, "🔕 Напоминания выключены. Включить снова — /reminders"));
  }

  const num = Number(text.replace(",", ".").replace(/[^\d.]/g, ""));
  switch (st.step) {
    case "age":
      if (!(num >= 7 && num <= 100)) return send(chat, L(lang, "Напишите возраст числом, например: 29"));
      { const d = new Date(); d.setFullYear(d.getFullYear() - Math.floor(num)); await saveDetails(p.id, { birth_date: d.toISOString().slice(0, 10) }); }
      return askGender(chat, p.id, lang);
    case "weight":
      if (!(num >= 20 && num <= 350)) return send(chat, L(lang, "Напишите вес в килограммах, например: 72.5"));
      await saveDetails(p.id, { weight_kg: num });
      await admin.from("body_weights").upsert({ user_id: p.id, date: today(), weight_kg: num }, { onConflict: "user_id,date" });
      await setState(p.id, { step: "height" });
      return send(chat, L(lang, "Ваш рост в сантиметрах?"));
    case "height":
      if (!(num >= 90 && num <= 250)) return send(chat, L(lang, "Напишите рост в сантиметрах, например: 178"));
      await saveDetails(p.id, { height_cm: num });
      return askGoal(chat, p.id, lang);
    case "goal_other":
      if (!text) return send(chat, L(lang, "Опишите цель в паре слов."));
      await saveDetails(p.id, { goal: text.slice(0, 200) });
      return askPrivacy(chat, p.id, lang);
    case "steps":
      if (!(num >= 0 && num <= 200000)) return send(chat, L(lang, "Напишите количество шагов числом, например: 12000"));
      { const dd = st.date ?? today();
        const { data: cur } = await admin.from("daily_activity").select("kind").eq("user_id", p.id).eq("date", dd).maybeSingle();   // вид активности не теряем
        await admin.from("daily_activity").upsert({ user_id: p.id, date: dd, kind: cur?.kind && cur.kind !== "none" ? cur.kind : "steps", steps: Math.round(num) }, { onConflict: "user_id,date" }); }
      await setState(p.id, {});
      return send(chat, num >= 10000 ? L(lang, "🔥 {n} шагов — отличный результат! Записал.", { n: fmt(num, lang) }) : L(lang, "Записал: {n} шагов 👍", { n: fmt(num, lang) }));
  }
  if (["gender", "goal", "privacy", "activity", "activity_q"].includes(st.step)) return send(chat, L(lang, "Выберите вариант кнопкой в сообщении выше 👆"));
  if (!p.onboarded) return askAge(chat, p.id, lang);
  return send(chat, L(lang, "Дневник тренировок — в приложении 👇"), appKb(undefined, lang));
}

async function onCallback(cb: any) {
  const chat = cb.message?.chat?.id as number;
  const data = String(cb.data ?? "");
  await tg("answerCallbackQuery", { callback_query_id: cb.id });
  if (cb.message) await tg("editMessageReplyMarkup", { chat_id: chat, message_id: cb.message.message_id, reply_markup: { inline_keyboard: [] } });
  const p = await ensureProfile(cb.from);
  const lang = await withLang(p, cb.from);
  const st = (p.bot_state ?? {}) as Record<string, any>;
  const [key, val] = data.split(":");
  if (key === "lgn") {   // T4: подтверждение входа
    if (val === "no") return send(chat, L(lang, "Вход отменён."));
    if (!/^[0-9a-f]{40}$/.test(val ?? "")) return send(chat, L(lang, "Ссылка для входа устарела. Нажмите «Войти через Telegram» в приложении ещё раз."));
    const { data: rows } = await admin.from("login_codes").select("code_hash").like("code_hash", val + "%")
      .is("telegram_id", null).eq("used", false).gt("created_at", new Date(Date.now() - 600_000).toISOString()).limit(2);
    if (rows?.length !== 1) return send(chat, L(lang, "Ссылка для входа устарела. Нажмите «Войти через Telegram» в приложении ещё раз."));
    await admin.from("login_codes").update({ telegram_id: cb.from.id }).eq("code_hash", rows[0].code_hash);
    return send(chat, L(lang, "✅ Вход подтверждён — вернитесь в приложение."));
  }
  if (key === "lgo") return signOutAll(chat, p, lang);

  if (key === "g") {
    await saveDetails(p.id, { gender: val === "female" ? "female" : "male" });
    await setState(p.id, { step: "weight" });
    return send(chat, L(lang, "Ваш вес в килограммах?"));
  }
  if (key === "goal") {
    if (val === "other") { await setState(p.id, { step: "goal_other" }); return send(chat, L(lang, "Напишите свою цель в паре слов.")); }
    await saveDetails(p.id, { goal: GOALS.find(([k]) => k === val)?.[1] ?? val });   // в базе — русская формулировка, приложение переводит
    return askPrivacy(chat, p.id, lang);
  }
  if (key === "priv") {
    await saveDetails(p.id, { show_public: val === "all", show_trainer: val === "all" || val === "trainer" });
    await admin.from("profiles").update({ onboarded: true, bot_state: {} }).eq("id", p.id);
    return send(chat, L(lang, "Готово! ✅ Анкета сохранена.\nЯ буду присылать итоги тренировок, утренние напоминания о зарядке и иногда спрашивать про активность. Выключить напоминания — /reminders"), appKb(undefined, lang));
  }
  if (key === "act") {
    const date = st.date ?? today();
    if (val === "skip") { await setState(p.id, {}); return send(chat, L(lang, "Хорошо 👍 Спрошу завтра.")); }
    if (val === "no") {
      await admin.from("daily_activity").upsert({ user_id: p.id, date, kind: "none" }, { onConflict: "user_id,date" });
      await setState(p.id, {});
      return send(chat, L(lang, "Понял. Отдых тоже часть прогресса 😌 Завтра — новый день!"));
    }
    await setState(p.id, { step: "activity", date });
    return send(chat, L(lang, "Отлично! Какая была активность?"), kb(ACTIVITIES.map(([k, t]) => [[L(lang, t), "actk:" + k]])));
  }
  if (key === "actk") {
    const date = st.date ?? today();
    await admin.from("daily_activity").upsert({ user_id: p.id, date, kind: val }, { onConflict: "user_id,date" });
    if (val === "steps") { await setState(p.id, { step: "steps", date }); return send(chat, L(lang, "Сколько шагов прошли за день?")); }
    await setState(p.id, {});
    const reply: Record<string, string> = {
      work: "Бывает. Восстановление важно — выспись как следует 😴",
      moving: "Это тоже серьёзная нагрузка! Засчитано 💪", sick: "Выздоравливай! Тренировки подождут 🙏",
    };
    return send(chat, L(lang, reply[val] ?? "Записал! Любое движение — в копилку 👍"));
  }
}

// ---------------- итог тренировки ----------------
// «можно с личным весом» (флаг упражнения, иначе — по названию): тоннаж = (свой вес + отягощение) × повторы
const BW_NAME_RX = /подтяг|отжим|брус|выход силой|переворот|пистолет|свой вес|австрал|стойк.*рук|планк|уголок|\bвис|флаж|планш|бёрпи|берпи|выпрыгив|подъём ног в висе|pull-?up|chin-?up|push-?up|dips?\b|muscle-?up|burpee/i;
const isBwEx = (ex: any) => !!ex && ex.type !== "cardio" && ex.type !== "stretch" && (ex.bodyweight === true || (ex.bodyweight == null && BW_NAME_RX.test(ex.name ?? "")));
const TONNAGE_CMP: [number, string][] = [[50, "кот 🐈"], [200, "пианино 🎹"], [800, "мотоцикл 🏍️"], [1500, "легковой автомобиль 🚗"], [3000, "внедорожник 🚙"],
  [5000, "белый носорог 🦏"], [7000, "слон 🐘"], [9000, "мини-экскаватор 🚜"], [15000, "городской автобус 🚌"], [25000, "строительный экскаватор 🏗️"],
  [40000, "грузовик-фура 🚛"], [60000, "башенный кран 🏗️"], [100000, "синий кит 🐋"]];
const MG: Record<string, string> = { chest: "Грудь", back: "Спина", shoulders: "Плечи", biceps: "Бицепс", triceps: "Трицепс", forearms: "Предплечья",
  quads: "Квадрицепс", hamstrings: "Бицепс бедра", glutes: "Ягодицы", calves: "Икры", abs: "Пресс", other: "Другое" };
const fmt = (n: number, lang = "ru") => Math.round(n).toLocaleString(LOCALE[lang] ?? "ru-RU");
const exName = (lang: string, n?: string) => L(lang, n ?? "Упражнение");   // базовые упражнения переведены, свои — как записаны

async function workoutSummary(w: any, lang = "ru") {
  const ids = new Set<string>();
  (w.blocks ?? []).forEach((b: any) => (b.exercises ?? []).forEach((e: any) => ids.add(e.exerciseId)));
  const { data: exs } = ids.size ? await admin.from("exercises").select("*").in("id", [...ids]) : { data: [] };
  const info = new Map((exs ?? []).map((e: any) => [e.id, e]));
  // собственный вес на дату тренировки: подход без веса = повторения × вес спортсмена (как в приложении)
  const { data: bwRow } = await admin.from("body_weights").select("weight_kg").eq("user_id", w.participant_id).lte("date", w.date).order("date", { ascending: false }).limit(1);
  let bw = Number(w.body_weight) || Number(bwRow?.[0]?.weight_kg) || 0;   // вес тела, записанный в самой тренировке, — главный
  if (!bw) { const { data: d } = await admin.from("profile_details").select("weight_kg").eq("user_id", w.participant_id).maybeSingle(); bw = Number(d?.weight_kg) || 0; }
  let total = 0, sets = 0; const groups: Record<string, number> = {}; const lines: string[] = [];
  for (const b of w.blocks ?? []) for (const e of b.exercises ?? []) {
    let t = 0, n = 0;
    const ex: any = info.get(e.exerciseId);
    const ownBw = isBwEx(ex) || e.withBw ? bw : 0;   // «+4 кг» в приложении: свой вес + отягощение
    let km = 0, min = 0, incl = 0, best: { wt: number; r: number } | null = null;
    for (const s of e.sets ?? []) {
      const bw0 = Number(s.weight) || 0, br = Number(s.reps) || 0;
      if (br > 0 && (!best || bw0 > best.wt || (bw0 === best.wt && br > best.r))) best = { wt: bw0, r: br };
      const wt = Number(s.weight) || 0; let v = (wt + ownBw) * (Number(s.reps) || 0);
      // дроп-сет: к подходу прибавляются дропы (вес × повторения каждого)
      if (e.isDropset || s.isDrop) for (const d of s.drops ?? []) { const dw = Number(d.weight) || 0; v += (dw + ownBw) * (Number(d.reps) || 0); }
      if (v > 0 || Number(s.reps) > 0 || Number(s.time) > 0 || Number(s.distance) > 0) n++;
      t += v; km += Number(s.distance) || 0; min += Number(s.time) || 0; incl = Math.max(incl, Number(s.incline) || 0);
    }
    if (!n) continue;
    sets += n; total += t;
    if (ex && t > 0) groups[ex.main_group] = (groups[ex.main_group] ?? 0) + t;
    const cardio = ex?.type === "cardio" ? [km ? L(lang, "{v} км", { v: Math.round(km * 100) / 100 }) : "", min ? L(lang, "{v} мин", { v: Math.round(min) }) : "", incl ? L(lang, "уклон {v}%", { v: incl }) : ""].filter(Boolean).join(", ") : "";
    const bestTxt = ex?.type === "cardio" ? "" : best ? L(lang, " · лучший: <b>{v}</b>", { v: best.wt > 0 ? `${Math.round(best.wt * 10) / 10}×${best.r}` : L(lang, "{n} повт.", { n: best.r }) }) : "";
    lines.push(`• ${esc(exName(lang, ex?.name))}${b.kind === "superset" ? L(lang, " (суперсет)") : b.kind === "circuit" ? L(lang, " (круговая)") : e.isDropset ? L(lang, " (дроп-сет)") : ""}: ${cardio || L(lang, "{n} подх.", { n })}${t > 0 ? `, ${fmt(t, lang)} ${L(lang, "кг")}` : ""}${bestTxt}`);
  }
  const cmp = [...TONNAGE_CMP].reverse().find(([th]) => total >= th);
  const g = Object.entries(groups).sort((a, b) => b[1] - a[1]).map(([k, v]) => `${L(lang, MG[k] ?? k)} ${fmt(v, lang)}`).join(" · ");
  const kg = L(lang, "кг");
  return [
    `🏋️ <b>${esc(w.name ? L(lang, w.name) : L(lang, "Тренировка"))}</b>`,
    `📅 ${w.date}${w.duration ? ` · ⏱ ${L(lang, "{v} мин", { v: w.duration })}` : ""}${Number(w.body_weight) ? ` · ⚖️ ${w.body_weight} ${kg}` : ""}`,
    lines.length ? lines.join("\n") : L(lang, "Подходы не заполнены"),
    "\n" + L(lang, "Подходов: <b>{n}</b>", { n: sets }) + (total > 0 ? " · " + L(lang, "Тоннаж: <b>{v} кг</b>", { v: fmt(total, lang) }) : ""),
    cmp ? L(lang, "Это как поднять: {v}", { v: L(lang, cmp[1]) }) : "",
    g ? L(lang, "По группам: {v}", { v: g }) : "",
    w.result ? L(lang, "Самочувствие: {v}", { v: esc(w.result) }) : "",
  ].filter(Boolean).join("\n");
}

// ---------------- LIGHT WEIGHT: новые рекорды ----------------
// постеры: img/lightweight/01.jpg … в папке приложения; добавили персонажа — увеличьте LW_COUNT
const LW_COUNT = 15;
async function findRecords(w: any) {
  const { data: others } = await admin.from("workouts").select("id,blocks").eq("participant_id", w.participant_id).neq("id", w.id);
  const prev: Record<string, number> = {};
  for (const o of others ?? []) for (const b of o.blocks ?? []) for (const e of b.exercises ?? []) for (const s of e.sets ?? [])
    if (Number(s.reps) >= 1) prev[e.exerciseId] = Math.max(prev[e.exerciseId] ?? 0, Number(s.weight) || 0);
  const out: { exerciseId: string; weight: number; reps: number }[] = [];
  for (const b of w.blocks ?? []) for (const e of b.exercises ?? []) {
    let best: { weight: number; reps: number } | null = null;
    for (const s of e.sets ?? []) {
      const wt = Number(s.weight) || 0, r = Number(s.reps) || 0;
      if (wt > 0 && r >= 1 && (!best || wt > best.weight || (wt === best.weight && r > best.reps))) best = { weight: wt, reps: r };
    }
    if (best && (prev[e.exerciseId] ?? 0) > 0 && best.weight > prev[e.exerciseId] && !out.some((x) => x.exerciseId === e.exerciseId))
      out.push({ exerciseId: e.exerciseId, ...best });
  }
  if (!out.length) return [];
  const { data: exs } = await admin.from("exercises").select("id,name").in("id", out.map((x) => x.exerciseId));
  return out.map((r) => ({ ...r, name: exs?.find((e: any) => e.id === r.exerciseId)?.name ?? "Упражнение" }));
}

// ---------------- «НУ ДАВАЙ, ЗАПЛАЧЬ!!!»: тренировка на 25%+ слабее обычного по группе мышц ----------------
// сравниваем тоннаж каждой группы мышц с её средним за прошлые тренировки (последние 120 дней, нужно ≥ 3 тренировок этой группы)
const WEAK_COUNT = 3;
function groupTonnage(w: any, info: Map<string, any>, bw: number) {
  const g: Record<string, number> = {};
  for (const b of w.blocks ?? []) for (const e of b.exercises ?? []) {
    const ex = info.get(e.exerciseId); if (!ex || ex.type === "cardio") continue;
    const own = isBwEx(ex) || e.withBw ? bw : 0; let t = 0;
    for (const s of e.sets ?? []) {
      const wt = Number(s.weight) || 0; t += (wt + own) * (Number(s.reps) || 0);
      if (e.isDropset || s.isDrop) for (const d of s.drops ?? []) { const dw = Number(d.weight) || 0; t += (dw + own) * (Number(d.reps) || 0); }
    }
    if (t > 0) g[ex.main_group] = (g[ex.main_group] ?? 0) + t;
  }
  return g;
}
async function weakWorkout(w: any) {
  const since = new Date(Date.now() - 120 * 86400000).toISOString().slice(0, 10);
  const { data: prev } = await admin.from("workouts").select("id,date,blocks,body_weight").eq("participant_id", w.participant_id)
    .neq("id", w.id).gte("date", since).lte("date", w.date);
  const all = [w, ...(prev ?? [])];
  const ids = new Set<string>(); all.forEach((x: any) => (x.blocks ?? []).forEach((b: any) => (b.exercises ?? []).forEach((e: any) => ids.add(e.exerciseId))));
  if (!ids.size) return null;
  const { data: exs } = await admin.from("exercises").select("*").in("id", [...ids]);
  const info = new Map((exs ?? []).map((e: any) => [e.id, e]));
  const { data: d } = await admin.from("profile_details").select("weight_kg").eq("user_id", w.participant_id).maybeSingle();
  const bwOf = (x: any) => Number(x.body_weight) || Number(w.body_weight) || Number(d?.weight_kg) || 0;
  const cur = groupTonnage(w, info, bwOf(w));
  const hist: Record<string, number[]> = {};
  for (const x of prev ?? []) for (const [k, v] of Object.entries(groupTonnage(x, info, bwOf(x)))) (hist[k] ??= []).push(v);
  const worse = Object.entries(cur).map(([k, v]) => { const h = hist[k] ?? []; if (h.length < 3) return null;
    const avg = h.reduce((a, b) => a + b, 0) / h.length; const drop = 1 - v / avg; return drop >= 0.25 ? { k, v, avg, drop } : null; })
    .filter(Boolean) as { k: string; v: number; avg: number; drop: number }[];
  return worse.length ? worse.sort((a, b) => b.drop - a.drop) : null;
}

// ---------------- N5 фото прогресса: хранятся в чате с ботом, в базе — только file_id ----------------
async function authUser(req: Request) {
  const jwt = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const { data: u } = await admin.auth.getUser(jwt); return u?.user ?? null;
}
const PHOTO_TAG = /#(прогресс|progress)/i;
async function savePhotoRow(userId: string, m: any, date: string, note: string) {
  const ph = (m?.photo ?? []).slice(-1)[0]; if (!ph) return null;
  const { data } = await admin.from("progress_photos").insert({ user_id: userId, date, file_id: ph.file_id, message_id: m.message_id, note: note.slice(0, 200) || null }).select().single();
  return data;
}
async function onProgressPhoto(req: Request, body: any) {
  const u = await authUser(req); if (!u) return json({ error: "not authorized" }, 401);
  if (!await allowed("photo:" + u.id, 30, 3600)) return tooMany();
  const mm = /^data:image\/jpeg;base64,([A-Za-z0-9+/=]+)$/.exec(String(body.image ?? ""));
  if (!mm || mm[1].length > 7_000_000) return json({ error: "bad image" }, 400);   // ≈ до 5 МБ
  const bin = Uint8Array.from(atob(mm[1]), (c) => c.charCodeAt(0));
  if (bin[0] !== 0xff || bin[1] !== 0xd8) return json({ error: "bad image" }, 400);
  const date = /^\d{4}-\d{2}-\d{2}$/.test(String(body.date ?? "")) ? String(body.date) : today();
  const note = String(body.note ?? "").replace(/[<>]/g, "").slice(0, 200);
  const { data: p } = await admin.from("profiles").select("telegram_id,lang").eq("id", u.id).maybeSingle();
  if (!p?.telegram_id) return json({ error: "no telegram" }, 400);
  const fd = new FormData();
  fd.append("chat_id", String(p.telegram_id));
  fd.append("caption", `#прогресс ${date.split("-").reverse().join(".")}${note ? " · " + note : ""}`);
  fd.append("photo", new Blob([bin], { type: "image/jpeg" }), "progress.jpg");
  const r = await (await fetch(`https://api.telegram.org/bot${BOT_TOKEN}/sendPhoto`, { method: "POST", body: fd })).json();
  if (!r.ok) { console.log("PHOTO_SEND_ERR", r.description); return json({ error: "telegram error" }, 502); }
  const row = await savePhotoRow(u.id, r.result, date, note);
  return row ? json({ ok: true, photo: row }) : json({ error: "table progress_photos missing" }, 500);
}
// картинка из чата обратно в приложение: только свои фото (или подопечного — для его тренера)
async function onPhotoGet(req: Request, body: any) {
  const u = await authUser(req); if (!u) return json({ error: "not authorized" }, 401);
  if (!UUID_RE.test(String(body.id ?? ""))) return json({ error: "bad id" }, 400);
  if (!await allowed("pget:" + u.id, 600, 3600, true)) return tooMany();
  const { data: row } = await admin.from("progress_photos").select("user_id,file_id").eq("id", String(body.id ?? "")).maybeSingle();
  if (!row) return json({ error: "not found" }, 404);
  if (row.user_id !== u.id) {
    const { data: l } = await admin.from("trainer_links").select("trainer_id").eq("trainer_id", u.id).eq("trainee_id", row.user_id).eq("active", true).limit(1);
    if (!l?.length) return json({ error: "forbidden" }, 403);
  }
  const f = await tg("getFile", { file_id: row.file_id });
  if (!f.ok) return json({ error: "file not available" }, 410);
  const img = await fetch(`https://api.telegram.org/file/bot${BOT_TOKEN}/${f.result.file_path}`);
  if (!img.ok) return json({ error: "download failed" }, 502);
  return new Response(await img.arrayBuffer(), { headers: { ...cors, "Content-Type": "image/jpeg", "Cache-Control": "private, max-age=86400" } });
}

// F7 картинка-итог: приложение рисует JPEG 9:16, бот присылает её пользователю — дальше «Переслать» или «Сторис» в Telegram
async function onShareCard(req: Request, body: any) {
  const jwt = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const { data: u } = await admin.auth.getUser(jwt);
  if (!u?.user) return json({ error: "not authorized" }, 401);
  if (!await allowed("share:" + u.user.id, 12, 3600)) return tooMany();
  const m = /^data:image\/jpeg;base64,([A-Za-z0-9+/=]+)$/.exec(String(body.image ?? ""));
  if (!m || m[1].length > 2_800_000) return json({ error: "bad image" }, 400);   // ≈ до 2 МБ
  const { data: p } = await admin.from("profiles").select("telegram_id,lang").eq("id", u.user.id).maybeSingle();
  if (!p?.telegram_id) return json({ error: "no telegram" }, 400);
  const bin = Uint8Array.from(atob(m[1]), (c) => c.charCodeAt(0));
  if (bin[0] !== 0xff || bin[1] !== 0xd8) return json({ error: "bad image" }, 400);   // только JPEG
  const fd = new FormData();
  fd.append("chat_id", String(p.telegram_id));
  fd.append("caption", L(langOf(p), "Ваш итог тренировки — перешлите друзьям или выложите в сторис."));
  fd.append("photo", new Blob([bin], { type: "image/jpeg" }), "lightweight.jpg");
  const r = await (await fetch(`https://api.telegram.org/bot${BOT_TOKEN}/sendPhoto`, { method: "POST", body: fd })).json();
  if (!r.ok) console.log("SHARE_SEND_ERR", r.description);
  return json(r.ok ? { ok: true } : { error: "telegram error" }, r.ok ? 200 : 502);
}
async function onWorkoutDone(req: Request, body: any) {
  const jwt = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const { data: u } = await admin.auth.getUser(jwt);
  if (!u?.user) return json({ error: "not authorized" }, 401);
  if (!UUID_RE.test(String(body.workout_id ?? ""))) return json({ error: "bad id" }, 400);
  if (!await allowed("wdone:" + u.user.id, 30, 3600)) return tooMany();
  const { data: w } = await admin.from("workouts").select("*").eq("id", body.workout_id).maybeSingle();
  if (!w) return json({ error: "workout not found" }, 404);
  const me = u.user.id;
  const { data: links } = await admin.from("trainer_links").select("trainer_id").eq("trainee_id", w.participant_id).eq("active", true);
  const isTrainer = (links ?? []).some((l: any) => l.trainer_id === me);
  if (w.participant_id !== me && w.created_by !== me && !isTrainer) return json({ error: "forbidden" }, 403);

  const { data: people } = await admin.from("profiles").select("*").in("id", [w.participant_id, ...(links ?? []).map((l: any) => l.trainer_id)]);
  const athlete = (people ?? []).find((x: any) => x.id === w.participant_id);
  const al = langOf(athlete);
  const text = await workoutSummary(w, al);
  // ачивки, полученные за эту тренировку (приложение присылает названия уже на языке пользователя)
  const achs = Array.isArray(body.achievements) ? body.achievements.filter((x: unknown) => typeof x === "string").slice(0, 30) : [];
  const achText = achs.length ? "\n\n" + L(al, "🏅 <b>Новые ачивки ({n}):</b>", { n: achs.length }) + "\n" + achs.map((a: string) => "• " + esc(a.slice(0, 80))).join("\n") : "";
  if (athlete?.telegram_id) await send(athlete.telegram_id, L(al, "✅ Тренировка завершена!") + "\n\n" + text + achText, appKb("📒 Открыть дневник", al));
  // ачивки серии «Light weight» (рекорды, герои, мировые рекорды): постер + за что дали
  const lwAch = Array.isArray(body.lw) ? body.lw.slice(0, 5) : [];
  if (athlete?.telegram_id && APP_URL) for (const a of lwAch) {
    // R10: постеры с реальными людьми не отправляем — только текст
    await send(athlete.telegram_id, `🏆 <b>LIGHT WEIGHT — ${esc(String(a.title ?? "").slice(0, 80))}</b>\n\n${L(al, "За что:")} ${esc(String(a.desc ?? "").slice(0, 300))}`);
    await sleep(40);
  }
  // новый рекорд — постер «Light weight» с подписью
  const records = await findRecords(w);
  if (athlete?.telegram_id && records.length && APP_URL) {
    const n = String(1 + Math.floor(Math.random() * LW_COUNT)).padStart(2, "0");
    const caption = "🏆 LIGHT WEIGHT, BABY!\n\n" + records.map((r) =>
      L(al, "Впервые достигнут вес {kg} кг в упражнении «{ex}», количество повторений {reps}.", { kg: fmt(r.weight, al), ex: esc(exName(al, r.name)), reps: r.reps })).join("\n");
    await send(athlete.telegram_id, caption);   // R10: без постера с реальным человеком
    void n;
  }
  // слабая тренировка — постер «Ну давай, заплачь!!!» (не вместе с рекордом: рекорд важнее)
  if (athlete?.telegram_id && !records.length && APP_URL) {
    const weak = await weakWorkout(w).catch((e) => { console.log("WEAK_ERR", String(e)); return null; });
    if (weak) {
      const top = Math.round(weak[0].drop * 100);
      const caption = L(al, "😤 НУ ДАВАЙ, ЗАПЛАЧЬ!!!\n\nТренировка на {p}% хуже обычного:", { p: top }) + "\n" + weak.map((x) =>
        "• " + L(al, "{group}: {v} кг против обычных {avg} кг (−{p}%)", { group: L(al, MG[x.k] ?? x.k), v: fmt(x.v, al), avg: fmt(x.avg, al), p: Math.round(x.drop * 100) })).join("\n") + "\n\n" + L(al, "Следующая — злее. 💪");
      const n = String(1 + Math.floor(Math.random() * WEAK_COUNT)).padStart(2, "0");
      await sendPhotoSafe(athlete.telegram_id, `${APP_URL}img/weak/${n}.jpg`, caption);
    }
  }
  for (const t of (people ?? []).filter((x: any) => x.id !== w.participant_id && x.telegram_id)) {
    const tl = langOf(t);
    await send(t.telegram_id, G(tl, await genderOf(w.participant_id), "👀 Подопечный <b>{name}</b> завершил тренировку:", "👀 Подопечный <b>{name}</b> завершил тренировку:", "👀 Подопечная <b>{name}</b> завершила тренировку:", { name: esc(athlete?.name) }) + "\n\n" + (tl === al ? text : await workoutSummary(w, tl)));
  }
  return json({ ok: true });
}

// ---------------- резервная копия: приложение присылает свои данные, бот отдаёт их файлом в чат ----------------
async function onBackup(req: Request, body: any) {
  const jwt = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const { data: u } = await admin.auth.getUser(jwt);
  if (!u?.user) return json({ error: "not authorized" }, 401);
  if (!await allowed("backup:" + u.user.id, 6, 3600)) return tooMany();
  const { data: p } = await admin.from("profiles").select("*").eq("id", u.user.id).maybeSingle();
  if (!p?.telegram_id) return json({ error: "no telegram" }, 400);
  const text = JSON.stringify(body.data ?? {});
  if (text.length > 40_000_000) return json({ error: "too big" }, 413);
  const lang = langOf(p), name = String(body.name ?? "gymdiary-backup.json").replace(/[^\w.-]/g, "_").slice(0, 80);
  const fd = new FormData();
  fd.append("chat_id", String(p.telegram_id));
  fd.append("caption", L(lang, "📦 Резервная копия дневника. Сохраните файл: на новом устройстве или аккаунте откройте Настройки → «Загрузить из файла»."));
  fd.append("document", new Blob([text], { type: "application/json" }), name);
  const r = await (await fetch(`https://api.telegram.org/bot${BOT_TOKEN}/sendDocument`, { method: "POST", body: fd })).json().catch(() => ({}));
  return r.ok ? json({ ok: true }) : json({ error: "telegram: " + (r.description ?? "failed") }, 502);
}

// ---------------- ежемесячная резервная копия (stage43): 1–2 числа каждому присылается файл его дневника ----------------
// Файл тот же, что «Резервная копия» в приложении (raw: строки базы) — его можно загрузить обратно: Настройки → «Загрузить из файла».
async function allRows(table: string, col: string, uid: string, cols = "*") {
  const out: any[] = [];
  for (let i = 0; i < 100_000; i += 1000) {
    const { data, error } = await admin.from(table).select(cols).eq(col, uid).range(i, i + 999);
    if (error) { if (i === 0) console.log("BACKUP_TABLE_SKIP", table, error.message); break; }
    out.push(...(data ?? [])); if ((data ?? []).length < 1000) break;
  }
  return out;
}
async function buildBackup(uid: string) {
  const [workouts, templates, exercises, weights, activity, food, measurements, det] = await Promise.all([
    allRows("workouts", "participant_id", uid), allRows("templates", "owner_id", uid), allRows("exercises", "owner_id", uid),
    allRows("body_weights", "user_id", uid, "date,weight_kg"), allRows("daily_activity", "user_id", uid, "date,kind,steps"),
    allRows("food_log", "user_id", uid, "date,meal,unit,name,grams,kcal,protein,fat,carbs"),
    allRows("body_measurements", "user_id", uid, "date,chest,waist,hips,glutes,arm,thigh,calf,extra_name,extra"),
    allRows("profile_details", "user_id", uid)]);
  const details = det[0] ? (({ user_id, updated_at, ...rest }) => rest)(det[0]) : null;
  return { app: "GymDiary", version: 3, raw: true, owner: uid, exportedAt: new Date().toISOString(),
    workouts, templates, exercises, weights, details, activity, food, measurements };
}
async function monthlyBackups() {
  const month = today().slice(0, 7), started = Date.now();
  const { data: done, error: logErr } = await admin.from("backup_log").select("user_id").eq("month", month);
  if (logErr) { console.log("BACKUP_LOG_MISSING", logErr.message); return 0; }   // stage43 не выполнен
  const skip = new Set((done ?? []).map((r: any) => r.user_id));
  const { data: ps } = await admin.from("profiles").select("*").not("telegram_id", "is", null);
  let sent = 0;
  for (const p of ps ?? []) {
    if (skip.has(p.id)) continue;
    if (Date.now() - started > 100_000 || sent >= 150) break;   // остальным — в следующий запуск (задание повторяется каждый час 1–2 числа)
    try {
      const obj = await buildBackup(p.id);
      if (!obj.workouts.length && !obj.food.length && !obj.weights.length && !obj.measurements.length && !obj.templates.length) {
        await admin.from("backup_log").upsert({ user_id: p.id, month }, { onConflict: "user_id,month" }); continue; }   // пустой дневник — файл не нужен
      const lang = langOf(p), fd = new FormData(), text = JSON.stringify(obj);
      if (text.length > 45_000_000) { console.log("BACKUP_TOO_BIG", p.id); await admin.from("backup_log").upsert({ user_id: p.id, month }, { onConflict: "user_id,month" }); continue; }
      fd.append("chat_id", String(p.telegram_id));
      fd.append("caption", L(lang, "📦 Ежемесячная копия вашего дневника (тренировок в файле: {n}). Сохраните её. Если данные пропадут или вы перейдёте на новый аккаунт: Профиль → Настройки → «Резервная копия» → «Загрузить из файла» и выберите этот файл — всё восстановится.", { n: String(obj.workouts.length) }));
      fd.append("disable_notification", "true");
      fd.append("document", new Blob([text], { type: "application/json" }), `lightweight-backup-${month}.json`);
      const r = await (await fetch(`https://api.telegram.org/bot${BOT_TOKEN}/sendDocument`, { method: "POST", body: fd })).json().catch(() => ({}));
      if (r.ok || /blocked|deactivated|not found/i.test(r.description ?? "")) await admin.from("backup_log").upsert({ user_id: p.id, month }, { onConflict: "user_id,month" });
      if (r.ok) sent++; else console.log("BACKUP_SEND_ERR", p.id, r.description);
      await sleep(80);
    } catch (e) { console.log("BACKUP_ERR", p.id, String(e)); }
  }
  return sent;
}

// ---------------- итоги недели / месяца / квартала / года ----------------
function addDays(ds: string, n: number) { const d = new Date(ds + "T12:00:00Z"); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10); }
function periodsEndingToday(d: string) {
  const dt = new Date(d + "T12:00:00Z"), tomorrow = addDays(d, 1), out: { key: string; title: string; from: string; prevFrom: string; prevTo: string; y?: number; q?: number }[] = [];
  const y = +d.slice(0, 4), m = +d.slice(5, 7);
  if (tomorrow.slice(0, 4) !== d.slice(0, 4)) out.push({ key: "year", title: "Итоги {y} года", y, from: `${y}-01-01`, prevFrom: `${y - 1}-01-01`, prevTo: `${y - 1}-12-31` });
  if (tomorrow.slice(5, 7) !== d.slice(5, 7) && m % 3 === 0) { const q = m / 3, qs = `${y}-${String(m - 2).padStart(2, "0")}-01`;
    out.push({ key: "quarter", title: "Итоги {q}-го квартала", q, from: qs, prevFrom: new Date(Date.UTC(y, m - 6, 1)).toISOString().slice(0, 10), prevTo: addDays(qs, -1) }); }
  if (tomorrow.slice(5, 7) !== d.slice(5, 7) && m % 6 === 0) { const hs = `${y}-${String(m - 5).padStart(2, "0")}-01`;
    out.push({ key: "half", title: "Итоги полугодия", from: hs, prevFrom: new Date(Date.UTC(y, m - 12, 1)).toISOString().slice(0, 10), prevTo: addDays(hs, -1) }); }
  if (tomorrow.slice(5, 7) !== d.slice(5, 7)) { const ms = d.slice(0, 8) + "01";
    out.push({ key: "month", title: "Итоги месяца", from: ms, prevFrom: new Date(Date.UTC(y, m - 2, 1)).toISOString().slice(0, 10), prevTo: addDays(ms, -1) }); }
  if (dt.getUTCDay() === 0) out.push({ key: "week", title: "Итоги недели", from: addDays(d, -6), prevFrom: addDays(d, -13), prevTo: addDays(d, -7) });
  return out;
}
async function periodStats(uid: string, from: string, to: string) {
  const { data: ws } = await admin.from("workouts").select("id,date,duration,blocks,body_weight,name").eq("participant_id", uid).gte("date", from).lte("date", to);
  const list = (ws ?? []).filter((w: any) => (w.blocks ?? []).some((b: any) => (b.exercises ?? []).some((e: any) => (e.sets ?? []).some((s: any) => Number(s.reps) > 0 || Number(s.time) > 0 || Number(s.distance) > 0))));
  const ids = new Set<string>(); list.forEach((w: any) => (w.blocks ?? []).forEach((b: any) => (b.exercises ?? []).forEach((e: any) => ids.add(e.exerciseId))));
  const { data: exs } = ids.size ? await admin.from("exercises").select("*").in("id", [...ids]) : { data: [] };
  const info = new Map((exs ?? []).map((e: any) => [e.id, e]));
  const { data: d } = await admin.from("profile_details").select("weight_kg").eq("user_id", uid).maybeSingle();
  let ton = 0, min = 0, km = 0, best: any = null; const groups: Record<string, number> = {};
  for (const w of list) {
    const g = groupTonnage(w, info, Number(w.body_weight) || Number(d?.weight_kg) || 0); const t = Object.values(g).reduce((a, b) => a + b, 0);
    ton += t; min += Number(w.duration) || 0; for (const [k, v] of Object.entries(g)) groups[k] = (groups[k] ?? 0) + v;
    if (!best || t > best.t) best = { t, date: w.date, name: w.name };
    for (const b of w.blocks ?? []) for (const e of b.exercises ?? []) for (const s of e.sets ?? []) km += info.get(e.exerciseId)?.type === "cardio" ? Number(s.distance) || 0 : 0;
  }
  return { n: list.length, ton, min, km, best, groups };
}
// N6a прогресс по упражнениям: лучший подход прошлого периода → лучший подход этого (сила по Эпли: вес × (1 + повт/30))
async function exProgress(uid: string, from: string, to: string, prevFrom: string, lang: string) {
  const { data: ws } = await admin.from("workouts").select("date,blocks").eq("participant_id", uid).gte("date", prevFrom).lte("date", to);
  const best: Record<string, { a?: any; b?: any }> = {};
  for (const w of ws ?? []) for (const bl of w.blocks ?? []) for (const e of bl.exercises ?? []) for (const s of e.sets ?? []) {
    const wt = Number(s.weight) || 0, r = Number(s.reps) || 0; if (s.warm || !r) continue;
    const sc = wt > 0 ? wt * (1 + Math.min(r, 12) / 30) : r / 1000, k = w.date >= from ? "b" : "a", B = best[e.exerciseId] ??= {};
    if (!B[k] || sc > B[k].sc) B[k] = { sc, w: wt, r };
  }
  const ids = Object.keys(best).filter((k) => best[k].a && best[k].b && best[k].b.sc > best[k].a.sc);
  if (!ids.length) return [];
  const { data: exs } = await admin.from("exercises").select("id,name,type").in("id", ids);
  const st = (x: any) => x.w > 0 ? `${fmt(x.w, lang)}×${x.r}` : `${x.r} ${L(lang, "повт.")}`;
  return (exs ?? []).filter((e: any) => e.type !== "cardio").map((e: any) => ({ e, p: Math.round((best[e.id].b.sc / best[e.id].a.sc - 1) * 100) }))
    .filter((x: any) => x.p > 0).sort((a: any, b: any) => b.p - a.p).slice(0, 3)
    .map((x: any) => `• ${esc(exName(lang, x.e.name))}: ${st(best[x.e.id].a)} → <b>${st(best[x.e.id].b)}</b> (+${x.p}%)`);
}
async function periodReports(p: any, d: string) {
  let sent = 0; const lang = langOf(p), kg = L(lang, "кг");
  for (const per of periodsEndingToday(d)) {
    const cur = await periodStats(p.id, per.from, d), prev = await periodStats(p.id, per.prevFrom, per.prevTo);
    if (!cur.n && !prev.n) continue;
    const diff = prev.ton > 0 ? Math.round((cur.ton / prev.ton - 1) * 100) : null;
    const top = Object.entries(cur.groups).sort((a, b) => b[1] - a[1]).slice(0, 3).map(([k, v]) => `${L(lang, MG[k] ?? k)} ${fmt(v, lang)} ${kg}`).join(" · ");
    const text = [`📊 <b>${L(lang, per.title, { y: per.y, q: per.q })}</b> (${per.from.split("-").reverse().join(".")} — ${d.split("-").reverse().join(".")})`, "",
      L(lang, "Тренировок: <b>{n}</b>", { n: cur.n }) + (prev.n ? L(lang, " (было {n})", { n: prev.n }) : ""),
      L(lang, "Тоннаж: <b>{v} кг</b>", { v: fmt(cur.ton, lang) }) + (diff !== null ? L(lang, " ({d}% к прошлому периоду)", { d: (diff >= 0 ? "+" : "") + diff }) : ""),
      cur.min ? L(lang, "Время в зале: <b>{v} ч</b>", { v: Math.round(cur.min / 60 * 10) / 10 }) : "",
      cur.km ? L(lang, "Кардио: <b>{v} км</b>", { v: Math.round(cur.km * 10) / 10 }) : "",
      top ? L(lang, "Больше всего: {v}", { v: top }) : "",
      cur.best ? L(lang, "Лучшая тренировка: {name} {date} — {v} кг", { name: esc(cur.best.name ? L(lang, cur.best.name) : L(lang, "тренировка")), date: cur.best.date.split("-").reverse().join("."), v: fmt(cur.best.t, lang) }) : "",
      ...(per.key !== "week" && cur.n ? await exProgress(p.id, per.from, d, per.prevFrom, lang).then((l) => l.length ? ["", L(lang, "🏆 Самый большой прогресс:"), ...l] : []).catch(() => []) : []),
      "", cur.n === 0 ? L(lang, "За период ни одной тренировки. Самое время вернуться 💪") : diff !== null && diff >= 0 ? L(lang, "Прогресс есть — так держать! 🔥") : L(lang, "Следующий период — сильнее. 💪")].filter((x, i, a) => x || (i > 0 && a[i - 1])).join("\n");
    await send(p.telegram_id, text, appKb("📊 Открыть статистику", lang)); sent++; await sleep(40);
  }
  return sent;
}

// ---------------- питание: норма (как в приложении) и отчёты ----------------
const KCAL_GOALS: Record<string, [string, number]> = { lose: ["снижение веса", 0.85], cut: ["сушка", 0.8], keep: ["поддержание веса", 1], gain: ["набор мышечной массы", 1.1] };
function ageFrom(b?: string) {
  if (!b) return 0; const d = new Date(b + "T12:00:00Z"), n = new Date();
  let a = n.getUTCFullYear() - d.getUTCFullYear();
  if (n.getUTCMonth() < d.getUTCMonth() || (n.getUTCMonth() === d.getUTCMonth() && n.getUTCDate() < d.getUTCDate())) a--;
  return a;
}
async function foodNormOf(uid: string) {
  const { data: d } = await admin.from("profile_details").select("*").eq("user_id", uid).maybeSingle();
  if (!d) return null;
  const w = +d.weight_kg || 0, h = +d.height_cm || 0, age = ageFrom(d.birth_date), act = +d.activity || 1.375;
  const goal = d.kcal_goal || (/похуд/i.test(d.goal || "") ? "lose" : /масс/i.test(d.goal || "") ? "gain" : "keep");
  const bmr = w && h && age && d.gender ? 10 * w + 6.25 * h - 5 * age + (d.gender === "male" ? 5 : -161) : 0;
  const kcal = +d.kcal_target || (bmr ? Math.round(bmr * act * (KCAL_GOALS[goal] ?? KCAL_GOALS.keep)[1] / 10) * 10 : 0);
  if (!kcal) return { kcal: 0, goal, p: 0 };
  const pk = +d.protein_per_kg || (goal === "keep" ? 1.6 : goal === "cut" ? 2.2 : 2), fk = +d.fat_per_kg || (goal === "cut" ? 0.8 : 0.9);   // своё БЖУ на кг веса, если задано
  return { kcal, goal, p: Math.round(w ? w * pk : kcal * 0.25 / 4), f: Math.round(w ? w * fk : kcal * 0.3 / 9) };
}
// вода (N1): записи «Вода» / «Минеральная вода» в мл без калорий; норма — своя или 33 мл/кг (+0,5 л в день тренировки)
const isWater = (r: any) => r.unit === "ml" && !(Number(r.kcal) > 0) && /^(вода|минеральная вода)/i.test(String(r.name ?? "").trim());
async function waterOf(uid: string, d: string) {
  const [{ data: rows }, { data: det }, { data: ws }, { data: bw }] = await Promise.all([
    admin.from("food_log").select("name,unit,grams,kcal").eq("user_id", uid).eq("date", d),
    admin.from("profile_details").select("weight_kg,water_goal_ml,water_remind").eq("user_id", uid).maybeSingle(),
    admin.from("workouts").select("duration").eq("participant_id", uid).eq("date", d),
    admin.from("body_weights").select("weight_kg").eq("user_id", uid).lte("date", d).order("date", { ascending: false }).limit(1),
  ]);
  const weight = Number(bw?.[0]?.weight_kg) || Number(det?.weight_kg) || 0;
  // +0,5 л за каждый час тренировки (минимум 0,5 л в день тренировки) — как в приложении
  const mins = (ws ?? []).reduce((a: number, r: any) => a + (Number(r.duration) || 0), 0), extra = (ws ?? []).length ? Math.max(500, Math.round(mins / 60 * 2) * 250) : 0;
  const norm = Number(det?.water_goal_ml) || ((weight ? Math.round(weight * 33 / 250) * 250 : 2000) + extra);
  const drunk = (rows ?? []).filter(isWater).reduce((a: number, r: any) => a + (Number(r.grams) || 0), 0);
  return { norm, drunk, remind: det?.water_remind !== false };
}
const ltr = (ml: number, lang: string) => (Math.round(ml / 10) / 100).toLocaleString(LOCALE[lang] ?? "ru-RU");
const WATER_TIPS = [
  "Вода помогает мышцам восстанавливаться и снижает усталость на тренировке.",
  "Даже 2% обезвоживания заметно снижают силу и выносливость.",
  "Пейте понемногу в течение дня — так вода усваивается лучше, чем залпом.",
  "Жажда часто маскируется под голод — сначала выпейте стакан воды.",
];
async function foodRows(uid: string, from: string, to: string) {
  const { data } = await admin.from("food_log").select("date,meal,kcal,protein,fat,carbs").eq("user_id", uid).gte("date", from).lte("date", to);
  return (data ?? []).filter((r: any) => Number(r.kcal) > 0);   // записи воды (0 ккал) — не еда: не считаем их днями питания
}
const sum = (rows: any[], k: string) => rows.reduce((a, r) => a + (Number(r[k]) || 0), 0);
// итог дня: съедено / норма / БЖУ / по приёмам пищи + вывод
async function foodDaily(p: any, d: string) {
  const rows = await foodRows(p.id, d, d);
  if (!rows.length) return 0;
  const lang = langOf(p), n = await foodNormOf(p.id), kcal = sum(rows, "kcal"), pr = sum(rows, "protein"), g = L(lang, "г");
  const MEALS: [string, string[]][] = [["Завтрак", ["breakfast"]], ["Обед", ["lunch"]], ["Ужин", ["dinner"]], ["Перекусы", ["snack1", "snack2", "snack3"]]];
  const meals = MEALS.map(([t, ks]) => [t, sum(rows.filter((r: any) => ks.includes(r.meal)), "kcal")] as [string, number]).filter(([, v]) => v > 0)
    .map(([t, v]) => `${L(lang, t)} ${fmt(v, lang)}`).join(" · ");
  const lines = [L(lang, "🍽 <b>Питание за день</b> ({date})", { date: d.split("-").reverse().slice(0, 2).join(".") }), "",
    n?.kcal ? L(lang, "Съедено: <b>{v} ккал</b> из {norm} ({p}%)", { v: fmt(kcal, lang), norm: fmt(n.kcal, lang), p: Math.round(kcal / n.kcal * 100) }) : L(lang, "Съедено: <b>{v} ккал</b>", { v: fmt(kcal, lang) }),
    `${L(lang, "Белки")} ${fmt(pr, lang)}${n?.p ? "/" + n.p : ""} ${g} · ${L(lang, "Жиры")} ${fmt(sum(rows, "fat"), lang)}${n?.f ? "/" + n.f : ""} ${g} · ${L(lang, "Углеводы")} ${fmt(sum(rows, "carbs"), lang)} ${g}`,
    meals, ""];
  const wt = await waterOf(p.id, d).catch(() => null);
  if (wt && wt.drunk > 0) lines.splice(lines.length - 1, 0, L(lang, "💧 Вода: {v} из {n} л", { v: ltr(wt.drunk, lang), n: ltr(wt.norm, lang) }));
  // N2 оценка дня /100 (та же формула, что в приложении): калории 40, белок 30, вода 15, баланс жиров и углеводов 15
  if (n?.kcal && kcal > 0) {
    const band = (x: number, lo: number, hi: number, z0: number, z1: number) => x >= lo && x <= hi ? 1 : x < lo ? Math.max(0, (x - z0) / (lo - z0)) : Math.max(0, (z1 - x) / (z1 - hi));
    const f = sum(rows, "fat"), c = sum(rows, "carbs"), nf = n.f ?? 0, nc = Math.max(0, Math.round((n.kcal - (n.p ?? 0) * 4 - nf * 9) / 4));
    const score = Math.round(band(kcal / n.kcal, 0.9, 1.1, 0.5, 1.5) * 40) + Math.round((n.p ? Math.min(1, pr / n.p) : 1) * 30)
      + Math.round((wt?.norm ? Math.min(1, wt.drunk / wt.norm) : 0) * 15)
      + Math.round(((nf ? band(f / nf, 0.8, 1.2, 0.4, 1.6) : 1) + (nc ? band(c / nc, 0.8, 1.2, 0.4, 1.6) : 1)) / 2 * 15);
    lines.splice(2, 0, L(lang, "⭐ Оценка дня: <b>{v}/100</b>", { v: score }));
  }
  if (!n?.kcal) lines.push(L(lang, "Заполните возраст, пол, рост и вес в личных данных — я посчитаю вашу норму и подскажу, всё ли в порядке."));
  else {
    const r = kcal / n.kcal;
    lines.push(L(lang, "<b>Вывод:</b>") + " " + (r < 0.8 ? L(lang, "недобор {v} ккал — организму не хватает энергии на тренировки и восстановление. Если что-то съели и не записали — добавьте.", { v: fmt(n.kcal - kcal, lang) })
      : r > 1.1 ? L(lang, "перебор {v} ккал. Один такой день не страшен — завтра просто держитесь нормы.", { v: fmt(kcal - n.kcal, lang) })
      : L(lang, "калорийность в норме — отлично! ✅")));
    if (n.p && pr < n.p * 0.8) lines.push(L(lang, "Белка маловато: {v} из {t} г — добавьте мясо, рыбу, творог, яйца или протеин.", { v: fmt(pr, lang), t: n.p }));
  }
  await send(p.telegram_id, lines.filter((x, i, a) => x || (i > 0 && a[i - 1])).join("\n"), appKb("🍽 Открыть калории", lang));
  return 1;
}
// итоги питания за неделю / месяц / квартал / год: среднее за день, дни в норме, вес — и вывод
async function foodPeriodReports(p: any, d: string) {
  let sent = 0; const lang = langOf(p);
  for (const per of periodsEndingToday(d)) {
    const rows = await foodRows(p.id, per.from, d);
    const days = new Set(rows.map((r: any) => r.date));
    if (!days.size) continue;
    const n = await foodNormOf(p.id);
    const byDay: Record<string, number> = {}; rows.forEach((r: any) => byDay[r.date] = (byDay[r.date] ?? 0) + (Number(r.kcal) || 0));
    const avg = sum(rows, "kcal") / days.size, avgP = sum(rows, "protein") / days.size;
    const inNorm = n?.kcal ? Object.values(byDay).filter((v) => v >= n.kcal * 0.9 && v <= n.kcal * 1.1).length : 0;
    const prevRows = await foodRows(p.id, per.prevFrom, per.prevTo), prevDays = new Set(prevRows.map((r: any) => r.date)).size;
    const prevAvg = prevDays ? sum(prevRows, "kcal") / prevDays : 0;
    const { data: ws } = await admin.from("body_weights").select("date,weight_kg").eq("user_id", p.id).gte("date", per.from).lte("date", d).order("date", { ascending: true });
    const w0 = Number(ws?.[0]?.weight_kg) || 0, w1 = Number(ws?.[ws.length - 1]?.weight_kg) || 0, dw = ws && ws.length > 1 ? Math.round((w1 - w0) * 10) / 10 : null;
    const kg = L(lang, "кг");
    const lines = [`🍽 <b>${L(lang, per.title, { y: per.y, q: per.q })}: ${L(lang, "питание")}</b> (${per.from.split("-").reverse().join(".")} — ${d.split("-").reverse().join(".")})`, "",
      L(lang, "Дней с записями: <b>{n}</b>", { n: days.size }),
      L(lang, "В среднем за день: <b>{v} ккал</b>", { v: fmt(avg, lang) }) + (n?.kcal ? L(lang, " (норма {v})", { v: fmt(n.kcal, lang) }) : "") + (prevAvg ? L(lang, ", в прошлом периоде {v}", { v: fmt(prevAvg, lang) }) : ""),
      n?.kcal ? L(lang, "Дней в норме (±10%): <b>{n} из {t}</b>", { n: inNorm, t: days.size }) : "",
      L(lang, "Белок в среднем: {v} г/день", { v: fmt(avgP, lang) }) + (n?.p ? L(lang, " (цель {v} г)", { v: n.p }) : ""),
      dw !== null ? L(lang, "Вес: {a} → {b} {kg} ({d})", { a: w0, b: w1, kg, d: (dw > 0 ? "+" : "") + dw }) : "", ""];
    // вывод: калории + направление веса относительно цели
    let out: string;
    if (!n?.kcal) out = L(lang, "заполните личные данные — тогда я сравню питание с вашей нормой.");
    else {
      const r = avg / n.kcal, share = inNorm / days.size;
      out = share >= 0.7 ? L(lang, "отличная дисциплина — большинство дней в норме 🔥")
        : r > 1.1 ? L(lang, "в среднем перебор {v} ккал в день.", { v: fmt(avg - n.kcal, lang) })
        : r < 0.8 ? L(lang, "в среднем недобор {v} ккал в день — это мешает восстановлению и росту силы.", { v: fmt(n.kcal - avg, lang) })
        : L(lang, "почти в норме, но дни сильно скачут — старайтесь держаться ровнее.");
      if (dw !== null) {
        const ok = n.goal === "lose" ? dw < 0 : n.goal === "gain" ? dw > 0 : Math.abs(dw) <= 1;
        out += " " + (ok ? L(lang, "Вес меняется как нужно для вашей цели ({goal}) ✅", { goal: L(lang, KCAL_GOALS[n.goal][0]) })
          : L(lang, "Вес пока не идёт к цели ({goal}) — скорректируйте норму на 100–200 ккал.", { goal: L(lang, KCAL_GOALS[n.goal][0]) }));
      }
      if (n.p && avgP < n.p * 0.8) out += " " + L(lang, "Добавьте белка.");
    }
    lines.push(L(lang, "<b>Вывод:</b>") + " " + out);
    await send(p.telegram_id, lines.filter((x, i, a) => x || (i > 0 && a[i - 1])).join("\n"), appKb("🍽 Открыть калории", lang)); sent++; await sleep(40);
  }
  return sent;
}

// ---------------- расписание ----------------
// ---------------- update40: напоминания о еде (обычный режим / интервальное голодание / Рамадан) ----------------
// время восхода/захода Солнца (NOAA, точность ±2 мин): высота h° → минуты UTC; фаджр −18°, магриб −0,833°
function sunUtc(date: string, lat: number, lon: number, h: number) {
  const d = new Date(date + "T12:00:00Z"), N = Math.floor((d.getTime() - Date.UTC(d.getUTCFullYear(), 0, 0)) / 864e5), g = 2 * Math.PI / 365 * (N - 1);
  const eqt = 229.18 * (0.000075 + 0.001868 * Math.cos(g) - 0.032077 * Math.sin(g) - 0.014615 * Math.cos(2 * g) - 0.040849 * Math.sin(2 * g));
  const decl = 0.006918 - 0.399912 * Math.cos(g) + 0.070257 * Math.sin(g) - 0.006758 * Math.cos(2 * g) + 0.000907 * Math.sin(2 * g) - 0.002697 * Math.cos(3 * g) + 0.00148 * Math.sin(3 * g);
  const la = lat * Math.PI / 180, c = (Math.sin(h * Math.PI / 180) - Math.sin(la) * Math.sin(decl)) / (Math.cos(la) * Math.cos(decl));
  if (c > 1 || c < -1) return null;
  const ha = Math.acos(c) * 180 / Math.PI, noon = 720 - 4 * lon - eqt;
  return { rise: noon - 4 * ha, set: noon + 4 * ha };
}
const hm = (t: string) => { const m = /^(\d{1,2}):(\d{2})$/.exec(String(t ?? "")); return m ? Math.min(1439, +m[1] * 60 + +m[2]) : -1; };
const MEAL_SLOTS: Record<number, string[]> = { 2: ["10:00", "18:00"], 3: ["09:00", "13:30", "19:00"], 4: ["08:00", "12:00", "16:00", "20:00"], 5: ["08:00", "11:00", "14:00", "17:00", "20:00"], 6: ["08:00", "10:30", "13:00", "15:30", "18:00", "20:30"] };
// напоминания на сегодня: [минуты UTC, текст]
function mealSlots(plan: any, date: string): [number, string][] {
  const tz = Number.isFinite(+plan.tz) ? Math.max(-720, Math.min(840, +plan.tz)) : 300, out: [number, string][] = [];
  if (plan.mode === "ramadan") {
    const lat = +plan.lat, lon = +plan.lon;
    if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 66) return out;
    const fajr = sunUtc(date, lat, lon, -18), mag = sunUtc(date, lat, lon, -0.833);
    if (fajr) out.push([fajr.rise - 40, "🌙 Сухур: до начала поста около 40 минут ({t}). Время поесть и выпить воды — белок и медленные углеводы дольше держат сытость."]);
    if (mag) out.push([mag.set, "🌇 Ифтар ({t}) — время разговеться. Начните с воды и лёгкой еды, не налегайте сразу на жирное и сладкое."]);
  } else if (plan.mode === "if") {
    const a = hm(plan.from), b = hm(plan.to);
    if (a < 0 || b < 0) return out;
    out.push([a - tz, "🍽 Окно питания открылось ({t}). Начните с белка и овощей."]);
    out.push([b - 30 - tz, "⏳ Через 30 минут окно питания закроется. Если ещё не поели — сейчас самое время."]);
  } else {
    const n = Math.max(2, Math.min(6, Math.round(+plan.n) || 3));
    for (const t of MEAL_SLOTS[n]) out.push([hm(t) - tz, "🍽 Время поесть ({t}). Не забудьте записать еду в дневник — так норма считается точнее."]);
  }
  return out.map(([m, t]) => [((Math.round(m) % 1440) + 1440) % 1440, t] as [number, string]);
}
async function mealReminders() {
  const { data: rows } = await admin.from("profile_details").select("user_id,meal_plan").not("meal_plan", "is", null);
  const on = (rows ?? []).filter((r: any) => r.meal_plan && r.meal_plan.on === true);
  if (!on.length) return 0;
  const now = new Date(), nowMin = now.getUTCHours() * 60 + now.getUTCMinutes(), bucket = Math.floor(nowMin / 15);
  let sent = 0;
  for (const r of on) {
    const plan = r.meal_plan, tz = Number.isFinite(+plan.tz) ? +plan.tz : 300;
    const localDate = new Date(now.getTime() + tz * 60000).toISOString().slice(0, 10);
    const due = mealSlots(plan, localDate).filter(([m]) => Math.floor(m / 15) === bucket);
    if (!due.length) continue;
    const { data: p } = await admin.from("profiles").select("id,telegram_id,lang").eq("id", r.user_id).maybeSingle();
    if (!p?.telegram_id) continue;
    // обычный режим: недавно (2 ч) уже записали еду — не дёргаем
    if (plan.mode !== "ramadan" && plan.skipIfLogged !== false) {
      const { data: last } = await admin.from("food_log").select("created_at,name,unit,kcal").eq("user_id", p.id).gte("created_at", new Date(now.getTime() - 2 * 3600000).toISOString()).limit(20);
      if ((last ?? []).some((x: any) => !isWater(x))) continue;
    }
    const lang = langOf(p);
    for (const [m, t] of due) {
      const lm = ((m + tz) % 1440 + 1440) % 1440, tt = String(Math.floor(lm / 60)).padStart(2, "0") + ":" + String(lm % 60).padStart(2, "0");
      await send(p.telegram_id, L(lang, t, { t: tt }), appKb("🍽 Открыть калории", lang)); sent++; await sleep(40);
    }
  }
  return sent;
}
// гонка шагов за неделю: я + принятые друзья (кто не скрыл шаги)
async function stepsLeague(uid: string, from: string) {
  const { data: fr } = await admin.from("friendships").select("requester_id,addressee_id").eq("status", "accepted").or(`requester_id.eq.${uid},addressee_id.eq.${uid}`);
  const ids = [uid, ...new Set((fr ?? []).map((f: any) => f.requester_id === uid ? f.addressee_id : f.requester_id))].slice(0, 50);
  const [{ data: ps }, { data: acts }] = await Promise.all([
    admin.from("profiles").select("id,name,coach").in("id", ids),
    admin.from("daily_activity").select("user_id,steps").in("user_id", ids).gte("date", from).lte("date", addDays(from, 6)),
  ]);
  const sum: Record<string, number> = {};
  (acts ?? []).forEach((a: any) => { sum[a.user_id] = (sum[a.user_id] ?? 0) + (Number(a.steps) || 0); });
  return (ps ?? []).filter((p: any) => p.id === uid || !p.coach?.stepsHide)
    .map((p: any) => ({ name: String(p.name ?? "").slice(0, 40), steps: sum[p.id] ?? 0, me: p.id === uid }))
    .sort((a: any, b: any) => b.steps - a.steps);
}
const mondayOf = (d: string) => { const x = new Date(d + "T12:00:00Z"), k = (x.getUTCDay() + 6) % 7; return addDays(d, -k); };

async function recipients() {
  const { data } = await admin.from("profiles").select("*").not("telegram_id", "is", null).eq("reminders", true);
  return data ?? [];
}
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

// абонемент: за 4 дня и за 1 день до окончания (запускается вместе с утренней рассылкой)
async function membershipReminders() {
  let sent = 0;
  const in4 = today(4), in1 = today(1);
  const { data: list } = await admin.from("profile_details").select("user_id,membership_end").in("membership_end", [in4, in1]);
  for (const m of list ?? []) {
    const { data: p } = await admin.from("profiles").select("*").eq("id", m.user_id).maybeSingle();
    const lang = langOf(p);
    if (!p?.telegram_id) continue;
    const [y, mo, da] = m.membership_end.split("-");
    const text = m.membership_end === in1
      ? L(lang, "🎫 Завтра ({date}) последний день абонемента в зал. Не забудьте продлить!", { date: `${da}.${mo}` })
      : L(lang, "🎫 Абонемент в зал заканчивается через 4 дня — {date}. Самое время продлить 💪", { date: `${da}.${mo}.${y}` });
    await send(p.telegram_id, text, appKb("🎫 Обновить дату абонемента", lang));
    sent++; await sleep(40);
  }
  return sent;
}

// изменения в дневнике питания: всё от одного человека за 2 минуты — одним сообщением
async function foodNotifications(list: any[]) {
  let sent = 0;
  const MEAL: Record<string, string> = { breakfast: "завтрак", snack1: "перекус", lunch: "обед", snack2: "перекус", dinner: "ужин", snack3: "вечерний перекус" };
  const groups = new Map<string, any[]>();
  for (const n of list) { const k = `${n.user_id}|${n.payload?.from}|${n.payload?.by}`; groups.set(k, [...(groups.get(k) ?? []), n]); }
  for (const items of groups.values()) {
    const n0 = items[0];
    const { data: ps } = await admin.from("profiles").select("*").in("id", [n0.user_id, n0.payload?.from].filter(Boolean));
    const to = ps?.find((x: any) => x.id === n0.user_id), from = ps?.find((x: any) => x.id === n0.payload?.from);
    const lang = langOf(to), fg = await genderOf(from?.id);
    const who = `<b>${esc(from?.name ?? L(lang, "Участник"))}</b>`;
    const lines = items.map((n: any) => {
      const p = n.payload ?? {}, u = L(lang, p.unit === "ml" ? "мл" : "г"), when = `${L(lang, MEAL[p.meal] ?? "")}, ${String(p.date ?? "").split("-").reverse().slice(0, 2).join(".")}`;
      const verb = L(lang, p.action === "insert" ? "добавлено" : p.action === "delete" ? "удалено" : "изменено");
      const nm = (x: string) => esc(L(lang, x));   // продукты из базы переведены, свои — как записаны
      const what = p.action === "update" && (p.old_grams != p.grams || p.old_name !== p.name)
        ? `${nm(p.old_name ?? p.name)} ${Number(p.old_grams)} ${u} → ${nm(p.name)} ${Number(p.grams)} ${u}` : `${nm(p.name)} ${Number(p.grams)} ${u}`;
      return `• ${verb}: ${what} (${when})`;
    });
    const head = n0.payload?.by === "trainer"
      ? G(lang, fg, "🍽 Тренер {who} изменил(а) ваш дневник питания:", "🍽 Тренер {who} изменил ваш дневник питания:", "🍽 Тренер {who} изменила ваш дневник питания:", { who })
      : G(lang, fg, "🍽 {who} изменил(а) записи в своём дневнике питания, которые вносили вы:", "🍽 {who} изменил записи в своём дневнике питания, которые вносили вы:", "🍽 {who} изменила записи в своём дневнике питания, которые вносили вы:", { who });
    if (to?.telegram_id) { await send(to.telegram_id, `${head}\n${lines.join("\n")}`, appKb(undefined, lang)); sent++; await sleep(40); }
    await admin.from("notifications").update({ telegram_sent: true }).in("id", items.map((n: any) => n.id));
  }
  return sent;
}

async function cron(kind: string) {
  let sent = 0;
  if (kind === "notify") {
    const { data: list } = await admin.from("notifications").select("*").eq("telegram_sent", false).order("created_at").limit(200);
    sent += await foodNotifications((list ?? []).filter((n: any) => n.type === "food_changed"));
    for (const n of (list ?? []).filter((n: any) => n.type !== "food_changed")) {
      const ids = [n.user_id, n.payload?.from].filter(Boolean);
      const { data: ps } = await admin.from("profiles").select("*").in("id", ids);
      const to = ps?.find((x: any) => x.id === n.user_id), from = ps?.find((x: any) => x.id === n.payload?.from);
      const lang = langOf(to);
      const who = `<b>${esc(from?.name ?? L(lang, "Участник"))}</b>`, name = esc(n.payload?.name), fg = await genderOf(from?.id);
      const GOAL: Record<string, string> = { lose: "снижение веса", keep: "поддержание веса", gain: "набор мышечной массы" };
      const text: Record<string, string> = {
        friend_request: L(lang, "📨 {who} хочет добавить вас в участники. Ответьте в разделе «Участники».", { who }),
        friend_accepted: G(lang, fg, "🤝 {who} подтвердил(а) заявку — теперь вы участники друг у друга.", "🤝 {who} подтвердил заявку — теперь вы участники друг у друга.", "🤝 {who} подтвердила заявку — теперь вы участники друг у друга.", { who }),
        trainer_offer: L(lang, "🏋️ {who} предлагает стать вашим тренером. Принять или отклонить можно в разделе «Участники».", { who }),
        trainer_assigned: G(lang, fg, "✅ {who} принял(а) вас как тренера. Его (её) тренировки теперь в вашем календаре.", "✅ {who} принял вас как тренера. Его тренировки теперь в вашем календаре.", "✅ {who} приняла вас как тренера. Её тренировки теперь в вашем календаре.", { who }),
        achievement_pending: L(lang, "🏅 Новый сертификат на проверке от {who}: «{name}». Откройте Настройки → Админ-панель.", { who, name })
          + [n.payload?.result, n.payload?.date ? String(n.payload.date).split("-").reverse().join(".") : "", n.payload?.place].filter(Boolean).map((x) => "\n• " + esc(x)).join(""),
        achievement_submitted: L(lang, "📨 Сертификат «{name}» отправлен на проверку. Как только администратор его посмотрит, я напишу — он появится в «Достижениях → Соревнования».", { name }),
        achievement_approved: L(lang, "🏅 Ваш сертификат «{name}» подтверждён! Он уже в «Достижениях → Соревнования».", { name }),
        food_norm: G(lang, fg, "🎯 Тренер {who} изменил(а) вашу норму питания: цель — <b>{goal}</b>, норма — <b>{target}</b>. Подробности в разделе «Калории».", "🎯 Тренер {who} изменил вашу норму питания: цель — <b>{goal}</b>, норма — <b>{target}</b>. Подробности в разделе «Калории».", "🎯 Тренер {who} изменила вашу норму питания: цель — <b>{goal}</b>, норма — <b>{target}</b>. Подробности в разделе «Калории».", { who,
          goal: L(lang, GOAL[n.payload?.goal] ?? "по расчёту"), target: n.payload?.target ? n.payload.target + " " + L(lang, "ккал") : L(lang, "по расчёту приложения") }),
        achievement_badge: n.payload?.name ? L(lang, "🏅 За сертификат «{name}» вам выдана ачивка!", { name })
          : L(lang, "🎖️ Вам выдана персональная ачивка!") + (n.payload?.note ? "\n" + L(lang, "За что:") + " " + esc(String(n.payload.note).slice(0, 300)) : ""),
        achievement_rejected: L(lang, "Сертификат «{name}» отклонён.", { name }) + (n.payload?.comment ? " " + L(lang, "Причина: {v}.", { v: esc(n.payload.comment) }) : "") + " " + L(lang, "Можно загрузить заново."),
      };
      // своя ачивка за сертификат (картинка из хранилища badges этого проекта) — присылаем картинкой
      const badgeImg = String(n.payload?.badge_img ?? ""), okImg = badgeImg.startsWith(`${SUPABASE_URL}/storage/v1/object/public/badges/`);
      if (to?.telegram_id && text[n.type] && okImg && ["achievement_approved", "achievement_badge"].includes(n.type)) {
        const cap = text[n.type] + `\n\n🏆 <b>${esc(String(n.payload?.badge_title ?? "").slice(0, 80))}</b>` + (n.payload?.badge_desc ? `\n${esc(String(n.payload.badge_desc).slice(0, 300))}` : "");
        await sendPhotoSafe(to.telegram_id, badgeImg, cap, appKb(undefined, lang)); sent++; await sleep(40);
      } else if (to?.telegram_id && n.type === "achievement_pending" && n.payload?.cert_id) {
        // админу — фото сертификата (закрытое хранилище: временная ссылка на 1 час)
        const { data: cert } = await admin.from("user_achievements").select("certificate_image_url").eq("id", n.payload.cert_id).maybeSingle();
        const { data: signed } = cert?.certificate_image_url ? await admin.storage.from("certificates").createSignedUrl(cert.certificate_image_url, 3600) : { data: null };
        if (signed?.signedUrl) await sendPhotoSafe(to.telegram_id, signed.signedUrl, text[n.type], appKb("🛡️ Открыть админ-панель", lang));
        else await send(to.telegram_id, text[n.type], appKb("🛡️ Открыть админ-панель", lang));
        sent++; await sleep(40);
      } else if (to?.telegram_id && text[n.type]) { await send(to.telegram_id, text[n.type], appKb(undefined, lang)); sent++; await sleep(40); }
      await admin.from("notifications").update({ telegram_sent: true }).eq("id", n.id);
    }
    return sent;
  }

  if (kind === "backup_month") return await monthlyBackups();
  if (kind === "meals") return await mealReminders();
  if (kind === "morning") sent += await membershipReminders(); // напоминания об абонементе — всем, даже с выключенными напоминаниями
  const users = await recipients();
  const d = today();
  for (const p of users) {
    const lang = langOf(p);
    try {
      // 00:00 — итоги прошедшего дня (питание) и закончившихся недели / месяца / квартала / года
      if (kind === "daily") {
        const y = today(-1);
        sent += await periodReports(p, y).catch((e) => { console.log("REPORT_ERR", String(e)); return 0; });
        sent += await foodDaily(p, y).catch((e) => { console.log("FOOD_DAY_ERR", String(e)); return 0; });
        sent += await foodPeriodReports(p, y).catch((e) => { console.log("FOOD_REPORT_ERR", String(e)); return 0; });
        // понедельник: итоги недельной гонки шагов с друзьями (если есть хотя бы один друг с шагами)
        if (mondayOf(d) === d) {
          const lg = await stepsLeague(p.id, addDays(d, -7)).catch(() => []);
          if (lg.length > 1 && lg.some((x: any) => !x.me && x.steps > 0)) {
            const medal = ["🥇", "🥈", "🥉"], place = lg.findIndex((x: any) => x.me) + 1;
            const lines = lg.slice(0, 10).map((x: any, i: number) => `${medal[i] ?? (i + 1) + "."} ${x.me ? "<b>" + esc(x.name) + "</b>" : esc(x.name)} — ${x.steps.toLocaleString(LOCALE[lang] ?? "ru-RU")}`);
            await send(p.telegram_id, L(lang, "👟 Гонка шагов за неделю — итоги") + "\n\n" + lines.join("\n") + "\n\n" + L(lang, place === 1 ? "Вы первый на этой неделе! 🔥" : "Ваше место: {n}. Новая неделя — новый шанс.", { n: place }), appKb("📊 Открыть статистику", lang)); sent++;
          }
        }
      }
      if (kind === "morning") {
        { const [n, t] = pick(MORNING_SET); await sendPhotoSafe(p.telegram_id, `${APP_URL}bot/morning/${n}.jpg`, L(lang, t)); }
        sent++;
      } else if (kind === "evening") {
        if (p.last_evening_date === d) continue;
        const [{ count: w }, { data: act }] = await Promise.all([
          admin.from("workouts").select("id", { count: "exact", head: true }).eq("participant_id", p.id).eq("date", d).eq("status", "done"),
          admin.from("daily_activity").select("kind,steps").eq("user_id", p.id).eq("date", d).maybeSingle(),
        ]);
        if (act && (Number(act.steps) > 0 || act.kind === "none")) continue;   // шаги уже записаны или ответил «без активности»
        // каждый вечер спрашиваем шаги (число пишут в ответ); в день без тренировки — ещё и про другую активность
        await admin.from("profiles").update({ last_evening_date: d, bot_state: { step: "steps", date: d } }).eq("id", p.id);
        if ((w ?? 0) > 0 || act) await send(p.telegram_id, L(lang, "Сколько шагов вы прошли сегодня? Напишите число, например: 8000."), kb([[[L(lang, "🤷 Не считал(а)"), "act:skip"]]]));
        else await send(p.telegram_id, L(lang, "Сегодня тренировки не было. Сколько шагов вы прошли за день? Напишите число, например: 8000.\n\nБыла другая активность — нажмите кнопку ниже."), kb([[[L(lang, "🏃 Другая активность"), "act:yes"]], [[L(lang, "😴 Без активности"), "act:no"]]]));
        sent++;
      } else if (kind === "water") {
        const wt = await waterOf(p.id, d);
        if (!wt.remind || wt.drunk >= wt.norm) continue;                       // выключено или норма уже выпита
        const slot = [5, 8, 11, 14].indexOf(new Date().getUTCHours());
        const head = wt.drunk > 0
          ? L(lang, "💧 Выпито {v} из {n} л ({p}%).", { v: ltr(wt.drunk, lang), n: ltr(wt.norm, lang), p: Math.round(wt.drunk / wt.norm * 100) })
          : L(lang, "💧 Сегодня ещё не отмечено ни одного стакана воды. Ваша норма — {n} л.", { n: ltr(wt.norm, lang) });
        await send(p.telegram_id, `${head}\n${L(lang, WATER_TIPS[slot >= 0 ? slot : Math.floor(Math.random() * WATER_TIPS.length)])}`, appKb("💧 Отметить воду", lang));
        sent++;
      } else if (kind === "motivation") {
        const border = today(-3); // тренировки не было больше 2 дней
        if (p.last_motivation_date && p.last_motivation_date > today(-3)) continue;
        if (p.created_at.slice(0, 10) > border) continue;
        const { data: last } = await admin.from("workouts").select("date").eq("participant_id", p.id).eq("status", "done").lte("date", d).order("date", { ascending: false }).limit(1);
        if (last?.[0] && last[0].date > border) continue;
        await admin.from("profiles").update({ last_motivation_date: d }).eq("id", p.id);
        { const i = Math.floor(Math.random() * MOTIVATION.length), g = await genderOf(p.id), f = MOTIVATION_F[i];
          await send(p.telegram_id, f ? G(lang, g, MOTIVATION[i], MOTIVATION[i], f) : L(lang, MOTIVATION[i]), appKb("📅 Запланировать тренировку", lang)); }
        sent++;
      }
    } catch (e) { console.log("CRON_USER_ERROR", p.id, String(e)); }
    await sleep(40); // лимит Telegram ~30 сообщений/сек
  }
  return sent;
}

// ---------------- подписки за Telegram Stars ----------------
// приложение просит ссылку на оплату → бот создаёт счёт в звёздах (XTR) с продлением раз в 30 дней
const PLANS: Record<string, { title: string; desc: string; def: number }> = {
  pro: { title: "Light Weight Pro", desc: "Программы и упрощённый режим, подбор весов, подробный прогресс, рекомендации, отчёты бота и своё БЖУ.", def: 220 },
  trainer: { title: "Light Weight Тренер", desc: "Всё из Pro + тренерский режим: подопечные, их тренировки и питание, правка дневника и уведомления.", def: 440 },
};
async function planPrice(plan: string) {
  const { data } = await admin.from("app_texts").select("value").eq("key", "price_" + plan).maybeSingle();
  const v = parseInt(String(data?.value ?? ""), 10);
  return v > 0 && v <= 10000 ? v : PLANS[plan].def;
}
// срок подписки: 1 месяц — автопродление звёздами; 3/6/12 месяцев — разовая оплата со скидкой
const PERIOD_DISC: Record<number, number> = { 1: 0, 3: 0.10, 6: 0.125, 12: 0.15 };
const REF_DISC = 0.05;   // ещё 5%, если пользователь пригласил друга или ученика (принятая дружба по его заявке / принятый ученик)
async function hasInvited(uid: string) {
  const a = await admin.from("friendships").select("id", { count: "exact", head: true }).eq("requester_id", uid).eq("status", "accepted");
  const b = await admin.from("trainer_links").select("id", { count: "exact", head: true }).eq("trainer_id", uid).eq("status", "accepted");
  return ((a.count ?? 0) + (b.count ?? 0)) > 0;
}
const periodPrice = (base: number, months: number, ref: boolean) => Math.max(1, Math.round(base * months * (1 - PERIOD_DISC[months]) * (ref ? 1 - REF_DISC : 1)));
async function onInvoice(req: Request, body: any) {
  const jwt = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const { data: u } = await admin.auth.getUser(jwt);
  if (!u?.user) return json({ error: "not authorized" }, 401);
  if (!await allowed("inv:" + u.user.id, 20, 3600)) return tooMany();
  const plan = String(body.plan ?? "");
  if (!PLANS[plan]) return json({ error: "unknown plan" }, 400);
  const { data: p } = await admin.from("profiles").select("*").eq("id", u.user.id).maybeSingle();
  const months = Number(body.months ?? 1);
  if (!(months in PERIOD_DISC)) return json({ error: "unknown period" }, 400);
  const lang = langOf(p), ref = await hasInvited(u.user.id), price = periodPrice(await planPrice(plan), months, ref);
  const title = L(lang, PLANS[plan].title) + (months > 1 ? " · " + L(lang, "{n} мес.", { n: months }) : "");
  const inv: Record<string, unknown> = {
    title, description: L(lang, PLANS[plan].desc),
    payload: JSON.stringify({ u: u.user.id, p: plan, m: months }), currency: "XTR",
    prices: [{ label: title, amount: price }],
  };
  if (months === 1) inv.subscription_period = 2592000;   // Telegram продлевает подписку звёздами только помесячно
  const r = await tg("createInvoiceLink", inv);
  if (!r.ok) { console.log("INVOICE_ERR", r.description); return json({ error: "invoice error" }, 500); }
  return json({ ok: true, link: r.result, price, months, ref });
}
// перед оплатой Telegram спрашивает, можно ли принять платёж
async function onPreCheckout(q: any) {
  let ok = false;
  try { const pl = JSON.parse(q.invoice_payload); ok = !!PLANS[pl.p] && (Number(pl.m ?? 1) in PERIOD_DISC) && q.currency === "XTR" && !!(await admin.from("profiles").select("id").eq("id", pl.u).maybeSingle()).data; } catch (_) { ok = false; }
  await tg("answerPreCheckoutQuery", ok ? { pre_checkout_query_id: q.id, ok: true } : { pre_checkout_query_id: q.id, ok: false, error_message: "Не удалось оформить подписку, попробуйте ещё раз." });
}
// оплата прошла (и каждое ежемесячное продление) — продлеваем подписку
async function onPaid(m: any) {
  const sp = m.successful_payment; let pl: any = {};
  try { pl = JSON.parse(sp.invoice_payload); } catch (_) { return; }
  if (!PLANS[pl.p]) return;
  const months = Number(pl.m ?? 1) || 1;
  const { data: cur } = await admin.from("subscriptions").select("*").eq("user_id", pl.u).maybeSingle();
  if (cur?.charge_id && cur.charge_id === sp.telegram_payment_charge_id) return;   // Telegram прислал тот же платёж повторно — срок не удваиваем
  const curUntil = cur && cur.plan === pl.p && new Date(cur.until) > new Date() ? new Date(cur.until) : new Date();
  // помесячная — до даты от Telegram; на 3/6/12 месяцев — прибавляем к оставшемуся сроку того же тарифа
  let until = months === 1 && sp.subscription_expiration_date ? new Date(sp.subscription_expiration_date * 1000) : new Date(curUntil.getTime() + months * 30 * 86400000);
  if (cur && cur.plan === pl.p && new Date(cur.until) > until) until = new Date(cur.until);
  const keep = cur && cur.plan === "trainer" && pl.p === "pro" && new Date(cur.until) > until;   // тренерский по коду не теряем
  if (!keep) await admin.from("subscriptions").upsert({ user_id: pl.u, plan: pl.p, until: until.toISOString(), source: "stars", charge_id: sp.telegram_payment_charge_id, updated_at: new Date().toISOString() }, { onConflict: "user_id" });
  const { data: p } = await admin.from("profiles").select("*").eq("id", pl.u).maybeSingle();
  const lang = langOf(p);
  await send(m.chat.id, L(lang, "⭐ Спасибо! Подписка «{plan}» активна до {date}. Всё уже открыто в приложении.", { plan: L(lang, PLANS[pl.p].title), date: until.toISOString().slice(0, 10).split("-").reverse().join(".") }), appKb(undefined, lang));
}

// ---------------- T4 вход в установленное приложение (вне Telegram) через бота ----------------
// приложение берёт одноразовый код (login_start) → человек жмёт ссылку t.me/<бот>?start=login_<код> → бот запоминает,
// чей это Telegram → приложение забирает вход (login_poll). В базе — только SHA-256 кода, срок 10 минут, один раз.
let BOT_NAME = "";
async function botName() { if (!BOT_NAME) { const r = await tg("getMe", {}); BOT_NAME = r?.result?.username ?? ""; } return BOT_NAME; }
async function onLoginStart(req: Request, body: any) {
  if (!await allowed("lstart:" + await ipKey(req), 30, 600)) return tooMany();
  const b = new Uint8Array(16); crypto.getRandomValues(b);
  const code = [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
  await admin.from("login_codes").delete().lt("created_at", new Date(Date.now() - 3600_000).toISOString());   // уборка старых
  const device = String(body?.device ?? "").replace(/[^\p{L}\p{N} ·._-]/gu, "").slice(0, 40) || null;
  let { error } = await admin.from("login_codes").insert({ code_hash: await sha256hex(code), device });
  if (error && /device/.test(error.message ?? "")) ({ error } = await admin.from("login_codes").insert({ code_hash: await sha256hex(code) }));   // до stage42
  if (error) return json({ error: "login codes table missing" }, 500);
  return json({ code, link: `https://t.me/${await botName()}?start=login_${code}` });
}
async function onLoginPoll(req: Request, body: any) {
  const code = String(body.code ?? "").toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(code)) return json({ error: "bad code" }, 400);
  if (!await allowed("lpoll:" + await ipKey(req), 600, 600, true)) return tooMany();
  const h = await sha256hex(code);
  const { data: lc } = await admin.from("login_codes").select("*").eq("code_hash", h).maybeSingle();
  if (!lc || lc.used || Date.now() - new Date(lc.created_at).getTime() > 600_000) return json({ error: "expired" }, 410);
  if (!lc.telegram_id) return json({ wait: true });
  await admin.from("login_codes").update({ used: true }).eq("code_hash", h);
  const { data: p } = await admin.from("profiles").select("id").eq("telegram_id", lc.telegram_id).maybeSingle();
  const { data: au } = p ? await admin.auth.admin.getUserById(p.id) : { data: null } as any;
  const email = au?.user?.email;
  if (!email) return json({ error: "no account" }, 404);   // сначала нужно один раз открыть мини-приложение в Telegram
  const { data: link, error } = await admin.auth.admin.generateLink({ type: "magiclink", email });
  if (error || !link) return json({ error: "link failed" }, 500);
  // сообщение в Telegram: о каждом новом входе человек узнаёт сразу и может сбросить вход везде
  try {
    const { data: pp } = await admin.from("profiles").select("lang").eq("id", p!.id).maybeSingle(); const ll = langOf(pp);
    await send(lc.telegram_id, L(ll, "🔐 Выполнен вход в Light Weight: {d}.\nЕсли это были не вы — нажмите кнопку ниже: вход сбросится на всех устройствах.", { d: esc(lc.device || L(ll, "новое устройство")) }),
      kb([[[L(ll, "Это не я — выйти везде"), "lgo:all"]]]));
  } catch (_) { /* уведомление не критично */ }
  return json({ email, otp: link.properties.email_otp });
}

// «Выйти на всех устройствах»: /logout или кнопка «Это не я» после входа. Сбрасывает сессии (stage42) и ключ шагов.
async function signOutAll(chat: number, p: any, lang: string) {
  if (!await allowed("logout:" + p.id, 10, 3600, true)) return;
  const { data: n, error } = await admin.rpc("gd_signout_all", { p_user: p.id });
  await admin.from("step_tokens").delete().eq("user_id", p.id);
  await admin.from("step_device_tokens").delete().eq("user_id", p.id);
  await admin.from("login_codes").update({ used: true }).eq("telegram_id", p.telegram_id ?? chat).eq("used", false);
  if (error || n === -1) { console.log("SIGNOUT_ERR", error?.message ?? "no access to auth.sessions"); return send(chat, L(lang, "Не получилось сбросить вход — сообщите администратору.")); }
  return send(chat, L(lang, "🔒 Вход сброшен на всех устройствах (в течение часа приложение попросит войти заново). Ключ шагов с iPhone тоже отключён — при необходимости создайте новый.\n\nВ Telegram приложение откроется как обычно."));
}

// ---------------- N7 шаги с телефона («Команды» на iPhone) ----------------
// { action: "steps", token, steps, date?, device? } — без входа, по личному ключу (в базе только его SHA-256)
const sha256hex = async (t: string) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(t)))].map((b) => b.toString(16).padStart(2, "0")).join("");
// update41: ключ шагов — общий (step_tokens) или ключ устройства из приложения Light Weight (step_device_tokens)
async function stepTokenRow(th: string): Promise<any> {
  const { data: tk } = await admin.from("step_tokens").select("*").eq("token_hash", th).maybeSingle();
  if (tk) return tk;
  const { data: dt } = await admin.from("step_device_tokens").select("user_id").eq("token_hash", th).maybeSingle();
  if (!dt) return null;
  await admin.from("step_device_tokens").update({ last_used_at: new Date().toISOString() }).eq("token_hash", th);
  const { data: main } = await admin.from("step_tokens").select("merge").eq("user_id", dt.user_id).maybeSingle();
  return { user_id: dt.user_id, merge: main?.merge ?? "sum", device_token: true };
}
async function onSteps(req: Request, body: any) {
  if (!await allowed("steps-ip:" + await ipKey(req), 300, 3600)) return tooMany();
  const token = String(body.token ?? "").trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(token)) return json({ error: "bad token" }, 403);
  const th = await sha256hex(token);
  if (!await allowed("steps:" + th.slice(0, 20), 30, 3600)) return tooMany();
  const tk = await stepTokenRow(th);
  if (!tk) return json({ error: "bad token" }, 403);
  // «Команды» могут прислать «8 123» или «8123,0» — берём цифры до запятой/точки
  const steps = Math.round(Number(String(body.steps ?? "").replace(/[\s  ]/g, "").replace(",", ".")));
  if (!Number.isFinite(steps) || steps < 0 || steps > 200000) return json({ error: "bad steps" }, 400);
  const d0 = today(), date = /^\d{4}-\d{2}-\d{2}$/.test(String(body.date ?? "")) ? String(body.date) : d0;
  if (date > d0 || date < addDays(d0, -3)) return json({ error: "bad date" }, 400);
  const device = String(body.device ?? "phone").replace(/[^\p{L}\p{N} _.#-]/gu, "").slice(0, 48) || "phone";
  const uid = tk.user_id;
  // update40: у приложения Android к имени добавлен номер установки («Android SM-A55 #3fa2») — два одинаковых телефона больше не затирают друг друга;
  // старую запись без номера за этот день убираем, чтобы этот же телефон не посчитался дважды
  const hash = device.lastIndexOf(" #");
  if (hash > 0) await admin.from("step_devices").delete().eq("user_id", uid).eq("date", date).eq("device", device.slice(0, hash));
  await admin.from("step_devices").upsert({ user_id: uid, date, device, steps, updated_at: new Date().toISOString() }, { onConflict: "user_id,date,device" });
  const { data: all } = await admin.from("step_devices").select("device,steps").eq("user_id", uid).eq("date", date);
  // несколько телефонов: по умолчанию складываем (телефоны носят по отдельности), по выбору человека — берём большее (stage44)
  const per = (all ?? []).map((r: any) => Number(r.steps) || 0);
  const best = (tk.merge ?? "sum") === "max" ? Math.max(steps, ...per) : Math.min(200000, per.reduce((a: number, b: number) => a + b, 0));
  const { data: cur } = await admin.from("daily_activity").select("kind,steps").eq("user_id", uid).eq("date", date).maybeSingle();
  // ручную запись с бо́льшим числом не уменьшаем
  const total = Math.max(best, Number(cur?.steps) || 0);
  await admin.from("daily_activity").upsert({ user_id: uid, date, kind: cur?.kind && cur.kind !== "none" ? cur.kind : "steps", steps: total }, { onConflict: "user_id,date" });
  await admin.from("step_tokens").update({ last_used_at: new Date().toISOString() }).eq("user_id", uid);
  const { data: pr } = await admin.from("profiles").select("coach").eq("id", uid).maybeSingle();
  const goal = Number(pr?.coach?.stepsGoal) || 8000;
  // история за 5 недель — для графика недели и серии в приложении (то же, что видно в дневнике)
  const { data: hist } = await admin.from("daily_activity").select("date,steps").eq("user_id", uid).gte("date", addDays(d0, -34)).lte("date", d0);
  const days = (hist ?? []).filter((r: any) => Number(r.steps) > 0).map((r: any) => String(r.date).slice(0, 10) + ":" + Math.round(Number(r.steps))).join(";");
  return json({ ok: true, date, steps: total, goal, devices: (all ?? []).length, days });
}

async function tokenUser(req: Request, body: any, key: string, max: number) {
  if (!await allowed("steps-ip:" + await ipKey(req), 300, 3600)) return null;
  const token = String(body.token ?? "").trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(token)) return null;
  const th = await sha256hex(token);
  if (!await allowed(key + th.slice(0, 20), max, 3600)) return null;
  const tk = await stepTokenRow(th);
  return tk?.user_id ?? null;
}
// { action: "steps_league", token } — гонка шагов недели для приложения Steps
async function onStepsLeague(req: Request, body: any) {
  const uid = await tokenUser(req, body, "steps-lg:", 30);
  if (!uid) return json({ error: "bad token" }, 403);
  const from = mondayOf(today());
  return json({ ok: true, from, list: (await stepsLeague(uid, from)).slice(0, 20) });
}
// { action: "stairs", token, floors, date? } — подъём по лестнице (этажи за день, приложение присылает итог дня)
async function onStairs(req: Request, body: any) {
  const uid = await tokenUser(req, body, "stairs:", 30);
  if (!uid) return json({ error: "bad token" }, 403);
  const floors = Math.round(Number(body.floors));
  if (!Number.isFinite(floors) || floors < 0 || floors > 500) return json({ error: "bad floors" }, 400);
  const d0 = today(), date = /^\d{4}-\d{2}-\d{2}$/.test(String(body.date ?? "")) ? String(body.date) : d0;
  if (date > d0 || date < addDays(d0, -3)) return json({ error: "bad date" }, 400);
  const { data: cur } = await admin.from("daily_activity").select("kind,steps,floors").eq("user_id", uid).eq("date", date).maybeSingle();
  await admin.from("daily_activity").upsert({ user_id: uid, date, kind: cur?.kind ?? "steps", steps: cur?.steps ?? 0, floors: Math.max(floors, Number(cur?.floors) || 0) }, { onConflict: "user_id,date" });
  return json({ ok: true, floors: Math.max(floors, Number(cur?.floors) || 0) });
}

// { action: "steps_goal", token, goal } — цель шагов из приложения Android → профиль (та же «Норма шагов», что в мини-приложении)
async function onStepsGoal(req: Request, body: any) {
  if (!await allowed("steps-ip:" + await ipKey(req), 300, 3600)) return tooMany();
  const token = String(body.token ?? "").trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(token)) return json({ error: "bad token" }, 403);
  const th = await sha256hex(token);
  if (!await allowed("steps-goal:" + th.slice(0, 20), 20, 3600)) return tooMany();
  const tk = await stepTokenRow(th);
  if (!tk) return json({ error: "bad token" }, 403);
  const goal = Math.round(Number(body.goal));
  if (!Number.isFinite(goal) || goal < 1000 || goal > 50000) return json({ error: "bad goal" }, 400);
  const { data: pr } = await admin.from("profiles").select("coach").eq("id", tk.user_id).maybeSingle();
  if (!pr) return json({ error: "bad token" }, 403);
  const coach = pr.coach && typeof pr.coach === "object" && !Array.isArray(pr.coach) ? pr.coach : {};
  await admin.from("profiles").update({ coach: { ...coach, stepsGoal: goal } }).eq("id", tk.user_id);
  return json({ ok: true, goal });
}

// ---------------- вход ----------------
Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  try {
    if (Number(req.headers.get("content-length") ?? 0) > 45_000_000) return json({ error: "too big" }, 413);
    if (req.headers.get("x-telegram-bot-api-secret-token") !== null) {
      // секрет обязателен: без него любой мог бы прислать «сообщение от Telegram» от имени другого человека
      if (!safeEq(req.headers.get("x-telegram-bot-api-secret-token") ?? "", WEBHOOK_SECRET)) return new Response("forbidden", { status: 403 });
      const upd = await req.json();
      const chatId = upd.message?.chat?.id ?? upd.callback_query?.message?.chat?.id;
      // флуд одного человека не должен грузить базу и бота для остальных: больше 40 сообщений в минуту — молча пропускаем
      const fromId = upd.message?.from?.id ?? upd.callback_query?.from?.id;
      if (fromId && !upd.pre_checkout_query && !upd.message?.successful_payment && !await allowed("chat:" + fromId, 40, 60, true)) return new Response("ok");
      try {
        if (upd.pre_checkout_query) await onPreCheckout(upd.pre_checkout_query);
        else if (upd.message?.successful_payment) await onPaid(upd.message);
        else if (upd.message) await onMessage(upd.message);
        else if (upd.callback_query) await onCallback(upd.callback_query);
      } catch (e) {
        console.log("BOT_UPDATE_ERROR", String(e));
        if (chatId) await send(chatId, "⚠️ Не удалось сохранить ответ — попробуйте ещё раз чуть позже. Если повторится, сообщите администратору.");
      }
      return new Response("ok");
    }
    const body = await req.json().catch(() => ({}));
    if (body.action === "workout_done") return await onWorkoutDone(req, body);
    if (body.action === "share_card") return await onShareCard(req, body);
    if (body.action === "progress_photo") return await onProgressPhoto(req, body);
    if (body.action === "photo_get") return await onPhotoGet(req, body);
    if (body.action === "backup") return await onBackup(req, body);
    if (body.action === "invoice") return await onInvoice(req, body);
    if (body.action === "steps") return await onSteps(req, body);
    if (body.action === "steps_goal") return await onStepsGoal(req, body);
    if (body.action === "steps_league") return await onStepsLeague(req, body);
    if (body.action === "stairs") return await onStairs(req, body);
    if (body.action === "login_start") return await onLoginStart(req, body);
    if (body.action === "login_poll") return await onLoginPoll(req, body);
    if (body.action === "cron") {
      if (!safeEq(req.headers.get("x-cron-secret") ?? "", CRON_SECRET)) return json({ error: "forbidden" }, 403);
      return json({ ok: true, sent: await cron(String(body.kind)) });
    }
    return json({ error: "unknown request" }, 400);
  } catch (e) {
    console.log("BOT_ERROR", String(e));
    // Telegram должен получить 200, иначе будет бесконечно повторять апдейт
    return req.headers.get("x-telegram-bot-api-secret-token") ? new Response("ok") : json({ error: "server error" }, 500);   // подробности — только в журнале функции
  }
});
