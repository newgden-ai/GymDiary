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

    /** @return HTTP-код ответа, 0 — нет сети. */
    static int send(String token, String date, int steps) {
        HttpURLConnection con = null;
        try {
            JSONObject b = new JSONObject();
            b.put("action", "steps");
            b.put("token", token);
            b.put("steps", steps);
            b.put("date", date);
            b.put("device", device());
            byte[] body = b.toString().getBytes(StandardCharsets.UTF_8);
            con = (HttpURLConnection) new URL(URL_BOT).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("apikey", PUBLIC_KEY);
            try (OutputStream os = con.getOutputStream()) { os.write(body); }
            return con.getResponseCode();
        } catch (Exception e) {
            return 0;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    static String device() {
        String m = (Build.MODEL == null ? "" : Build.MODEL).replaceAll("[^\\p{L}\\p{N} ._-]", "");
        String d = ("Android " + m).trim();
        return d.length() > 40 ? d.substring(0, 40) : d;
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
            int code = send(token, pend, ps);
            if (code == 200 || code == 400) p.edit().remove("pendDay").remove("pendSteps").apply();   // 400 — день старше 3 суток: больше не пытаемся
            else { status(c, code); return; }
        }
        StepStore.refreshHc(c, force);
        int steps = StepStore.effective(c);
        long now = System.currentTimeMillis();
        boolean changed = steps != p.getInt("sentSteps", -1) || !StepStore.today().equals(p.getString("sentDay", ""));
        if (!force && (!changed || now - p.getLong("sentAt", 0) < 15 * 60_000L)) return;
        int code = send(token, StepStore.today(), steps);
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
