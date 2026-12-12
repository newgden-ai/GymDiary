package app.lightweight.steps;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Самообновление «Light Weight Steps» с GitHub (Releases → steps-latest).
 * Первый раз Android спросит «Обновить?» (приложение ставили из браузера). Дальше, когда установщиком числится
 * само приложение, Android 12+ обновляет его тихо, без нажатий. Проверка — не чаще раза в 6 часов, только по сети.
 */
final class Updater {
    private Updater() {}

    static final String BASE = "https://github.com/newgden-ai/GymDiary/releases/download/steps-latest/";
    static final String CH = "update";
    static final int NID = 9;

    static long localCode(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { return Long.MAX_VALUE; }
    }

    private static byte[] get(String url, int max) throws Exception {
        HttpURLConnection con = null;
        for (int hop = 0; hop < 5; hop++) {      // GitHub отдаёт файл через перенаправление
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(15000);
            con.setReadTimeout(60000);
            int code = con.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = con.getHeaderField("Location");
                con.disconnect();
                if (loc == null || !loc.startsWith("https://")) throw new Exception("bad redirect");
                url = loc;
                continue;
            }
            if (code != 200) { con.disconnect(); throw new Exception("http " + code); }
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > max) throw new Exception("too big"); }
                return bo.toByteArray();
            } finally { con.disconnect(); }
        }
        throw new Exception("redirects");
    }

    /** Есть ли новая версия на GitHub; 0 — нет или не удалось проверить. */
    static long remoteCode() {
        try { return new JSONObject(new String(get(BASE + "steps-version.json", 4096), "UTF-8")).optInt("code", 0); }
        catch (Exception e) { return 0; }
    }

    /** Установщик этого приложения — оно само (значит, Android разрешит тихое обновление). */
    static boolean selfInstaller(Context c) {
        try {
            if (Build.VERSION.SDK_INT < 31) return false;
            return c.getPackageName().equals(c.getPackageManager().getInstallSourceInfo(c.getPackageName()).getInstallingPackageName());
        } catch (Exception e) { return false; }
    }

    /** Фоновая проверка (сервис, открытие приложения). Не из главного потока. */
    static synchronized void check(Context c, boolean force) {
        android.content.SharedPreferences p = StepStore.prefs(c);
        long now = System.currentTimeMillis();
        if (!force && now - p.getLong("updAt", 0) < 6 * 3600_000L) return;
        p.edit().putLong("updAt", now).apply();
        long remote = remoteCode();
        if (remote <= localCode(c)) { p.edit().remove("updAvail").apply(); return; }
        p.edit().putLong("updAvail", remote).apply();
        if (selfInstaller(c) && c.getPackageManager().canRequestPackageInstalls()) install(c);   // тихо, без нажатий
        else notifyAvailable(c);
    }

    static void notifyAvailable(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH, "Обновления приложения", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent pi = PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class).putExtra("update", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(NID, new Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat_lw)
                .setContentTitle("Новая версия Light Weight Steps")
                .setContentText("Нажмите — обновим за пару секунд, данные и ключ сохранятся")
                .setColor(0xFFE3262E)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build());
    }

    /** Скачать APK и установить поверх (данные сохраняются). Не из главного потока. */
    static boolean install(Context c) {
        PackageInstaller.Session s = null;
        try {
            byte[] apk = get(BASE + "lightweight-steps.apk", 80 * 1024 * 1024);
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            int id = pi.createSession(params);
            s = pi.openSession(id);
            try (OutputStream out = s.openWrite("lw-steps.apk", 0, apk.length)) { out.write(apk); s.fsync(out); }
            PendingIntent status = PendingIntent.getBroadcast(c, id, new Intent(c, UpdateReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            s.commit(status.getIntentSender());
            s.close();
            return true;
        } catch (Exception e) {
            if (s != null) try { s.abandon(); } catch (Exception ignored) {}
            StepStore.setStatus(c, "Обновление не скачалось — попробуем позже");
            return false;
        }
    }
}
