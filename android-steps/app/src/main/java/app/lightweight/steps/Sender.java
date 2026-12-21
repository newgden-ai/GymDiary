package app.lightweight.steps;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Отправка шагов в дневник Light Weight (та же функция, что у «Команд» на iPhone: action = steps, личный ключ). */
final class Sender {
    private Sender() {}

    static final String URL_BOT = "https://avobjimkmpdbntwxcldb.supabase.co/functions/v1/telegram-bot";
    static final String PUBLIC_KEY = "sb_publishable_N4j63GohZUT4goIim9Ch4g_62KeetyE";   // публичный ключ приложения (не секрет)

    /** Ответ сервера на последнюю отправку (итог по аккаунту, цель). */
    static JSONObject last;

    /** @return HTTP-код ответа, 0 — нет сети. */
    static int send(Context c, String token, String date, int steps) { return send(c, token, date, steps, false); }

    static int send(Context c, String token, String date, int steps, boolean fix) {
        try {
            JSONObject b = new JSONObject();
            b.put("action", "steps");
            if (fix) b.put("fix", true);   // человек сам исправил число — сервер ставит его, а не большее
            b.put("token", token);
            b.put("steps", steps);
            b.put("date", date);
            b.put("device", device(c));
            return post(b);
        } catch (Exception e) { return 0; }
    }

    /** Цель шагов → профиль Light Weight (чтобы на другом телефоне и в дневнике была та же). */
    static int sendGoal(String token, int goal) {
        try {
            JSONObject b = new JSONObject();
            b.put("action", "steps_goal");
            b.put("token", token);
            b.put("goal", goal);
            return post(b);
        } catch (Exception e) { return 0; }
    }

    /** Этажи по лестнице за день → дневник. */
    static synchronized int stairs(String token, String date, int floors) {
        try {
            JSONObject b = new JSONObject();
            b.put("action", "stairs");
            b.put("token", token);
            b.put("floors", floors);
            b.put("date", date);
            return post(b);
        } catch (Exception e) { return 0; }
    }

    /** Гонка шагов недели с друзьями: ответ сервера или null. Не из главного потока. */
    static synchronized JSONObject league(String token) {
        try {
            JSONObject b = new JSONObject();
            b.put("action", "steps_league");
            b.put("token", token);
            return post(b) == 200 ? last : null;
        } catch (Exception e) { return null; }
    }

    private static int post(JSONObject b) {
        HttpURLConnection con = null;
        last = null;
        try {
            byte[] body = b.toString().getBytes(StandardCharsets.UTF_8);
            con = (HttpURLConnection) new URL(URL_BOT).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("apikey", PUBLIC_KEY);
            try (OutputStream os = con.getOutputStream()) { os.write(body); }
            int code = con.getResponseCode();
            if (code == 200) {
                try (java.io.InputStream in = con.getInputStream()) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[1024]; int n;
                    while ((n = in.read(buf)) > 0 && bo.size() < 8192) bo.write(buf, 0, n);
                    last = new JSONObject(bo.toString("UTF-8"));
                } catch (Exception ignored) {}
            }
            return code;
        } catch (Exception e) {
            return 0;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    /** «Android SM-A556B #3fa2»: номер установки — чтобы два одинаковых телефона не затирали друг друга. */
    static String device(Context c) {
        String m = (Build.MODEL == null ? "" : Build.MODEL).replaceAll("[^\\p{L}\\p{N} ._-]", "");
        String d = ("Android " + m).trim();
        if (d.length() > 40) d = d.substring(0, 40);
        SharedPreferences p = StepStore.prefs(c);
        String iid = p.getString("iid", "");
        if (!iid.matches("[0-9a-f]{4}")) {
            iid = String.format(Locale.US, "%04x", new java.security.SecureRandom().nextInt(0x10000));
            p.edit().putString("iid", iid).apply();
        }
        return d + " #" + iid;
    }

    /** Итог по аккаунту и цель из ответа сервера. */
    private static void keep(Context c, String date, int sent) {
        JSONObject r = last;
        if (r == null) return;
        SharedPreferences.Editor e = StepStore.prefs(c).edit();
        int acct = r.optInt("steps", -1);
        if (acct >= 0 && date.equals(StepStore.today())) e.putInt("acct", acct).putInt("acctBase", sent).putString("acctDay", date).putInt("devs", r.optInt("devices", 1));
        String days = r.optString("days", null);
        if (days != null && days.length() < 2000 && days.matches("[0-9:;-]*")) e.putString("srvHist", days);
        int g = r.optInt("goal", 0);
        if (g >= 1000 && !StepStore.prefs(c).getBoolean("goalDirty", false)) e.putInt("goal", g);
        e.apply();
    }

    /** Отправить, что накопилось: вчерашний итог (если есть) и сегодняшнее число. Вызывать не в главном потоке. */
    static synchronized void flush(Context c, boolean force) {
        String token = StepStore.token(c);
        if (token.isEmpty()) return;
        SharedPreferences p = StepStore.prefs(c);
        String pend = p.getString("pendDay", null);
        if (pend != null) {
            int ps = p.getInt("pendSteps", 0);
            if (p.getBoolean("hcOn", false)) ps = (int) Math.max(ps, Math.min(HcSteps.daySteps(c, pend), 200000));
            int code = send(c, token, pend, ps);
            if (code == 200 || code == 400) p.edit().remove("pendDay").remove("pendSteps").apply();   // 400 — день старше 3 суток: больше не пытаемся
            else { status(c, code); return; }
        }
        if (p.getBoolean("goalDirty", false) && sendGoal(token, StepStore.goal(c)) == 200) p.edit().putBoolean("goalDirty", false).apply();
        StepStore.refreshHc(c, force);
        int steps = StepStore.effective(c);
        long now = System.currentTimeMillis();
        boolean changed = steps != p.getInt("sentSteps", -1) || !StepStore.today().equals(p.getString("sentDay", ""));
        boolean fix = p.getBoolean("fixPend", false) && StepStore.today().equals(p.getString("fixDay", ""));
        if (!force && !fix && (!changed || now - p.getLong("sentAt", 0) < 30 * 60_000L)) return;
        int code = send(c, token, StepStore.today(), steps, fix);
        if (code == 200 && fix) p.edit().putBoolean("fixPend", false).apply();
        if (code == 200) keep(c, StepStore.today(), steps);
        if (code == 200) p.edit().putInt("sentSteps", steps).putString("sentDay", StepStore.today()).putLong("sentAt", now).apply();
        status(c, code);
    }

    private static void status(Context c, int code) {
        String t = new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
        String s;
        if (code == 200) s = "Отправлено в дневник в " + t;
        else if (code == 403) s = "Ключ не подходит — получите новый в Light Weight";
        else if (code == 429) s = "Слишком часто — отправим позже";
        else if (code == 0) s = "Нет сети — отправим, когда появится (" + t + ")";
        else s = "Не отправилось (код " + code + ") — повторим";
        StepStore.setStatus(c, s);
    }
}
