package app.lightweight.steps;

import android.Manifest;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.Build;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Мост «приложение ↔ сайт»: страница Light Weight (только наш адрес, см. MainActivity) получает шаги с телефона
 * и может включить шагомер, поставить виджет, сохранить цель. Ничего, кроме этого, сайту не открыто.
 */
public class LWBridge {
    private final MainActivity a;
    LWBridge(MainActivity a) { this.a = a; }

    @JavascriptInterface public String state() {
        try {
            SharedPreferences p = StepStore.prefs(a);
            SensorManager sm = a.getSystemService(SensorManager.class);
            JSONObject o = new JSONObject();
            o.put("app", "android");
            o.put("version", Updater.localCode(a));
            o.put("enabled", p.getBoolean("enabled", false));
            o.put("perm", Build.VERSION.SDK_INT < 29 || a.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED);
            o.put("hasToken", !StepStore.token(a).isEmpty());
            o.put("sensor", sm != null && sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null);
            o.put("baro", sm != null && sm.getDefaultSensor(Sensor.TYPE_PRESSURE) != null);
            o.put("account", StepStore.account(a));
            o.put("mine", StepStore.effective(a));
            o.put("devices", StepStore.devices(a));
            o.put("goal", StepStore.goal(a));
            o.put("streak", StepStore.streak(a));
            o.put("floors", StepStore.floorsToday(a));
            o.put("hcOn", p.getBoolean("hcOn", false));
            o.put("sentAt", p.getLong("sentAt", 0));
            o.put("jobAt", p.getLong("jobAt", 0));
            o.put("status", StepStore.status(a));
            o.put("bg", Background.exempt(a));
            o.put("autostart", Background.hasAutostart());
            o.put("pin", Build.VERSION.SDK_INT >= 26 && a.getSystemService(AppWidgetManager.class) != null && a.getSystemService(AppWidgetManager.class).isRequestPinAppWidgetSupported());
            o.put("update", p.getLong("updAvail", 0) > Updater.localCode(a));
            JSONArray w = new JSONArray();
            for (int v : StepStore.week(a)) w.put(v);
            o.put("week", w);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    /** Ключ устройства от сервера (создаёт сайт после входа) — шагомер подключается без вставки ключа. */
    @JavascriptInterface public boolean setToken(String t) {
        if (t == null || !t.matches("[0-9a-f]{64}")) return false;
        StepStore.prefs(a).edit().putString("token", t).apply();
        a.runOnUiThread(() -> { try { a.startService(new Intent(a, StepService.class).putExtra("send", true)); } catch (Exception ignored) {} });
        return true;
    }

    @JavascriptInterface public void enableSteps() { a.runOnUiThread(a::enableSteps); }
    @JavascriptInterface public void batteryExempt() { a.runOnUiThread(() -> Background.askExempt(a)); }
    @JavascriptInterface public void autostart() { a.runOnUiThread(() -> Background.openAutostart(a)); }

    @JavascriptInterface public void setGoal(int g) {
        if (g < 1000 || g > 50000) return;
        StepStore.prefs(a).edit().putInt("goal", g).putBoolean("goalDirty", true).apply();
        sendNow();
    }

    /** Исправить шаги за сегодня вручную (0–100000) и сразу отправить. */
    @JavascriptInterface public void fixToday(int n) {
        if (n < 0 || n > 100000) return;
        StepStore.fixToday(a, n);
        sendNow();
    }

    @JavascriptInterface public void sendNow() {
        a.runOnUiThread(() -> { try { if (StepStore.prefs(a).getBoolean("enabled", false)) a.startService(new Intent(a, StepService.class).putExtra("send", true)); } catch (Exception ignored) {} });
    }

    @JavascriptInterface public void pinWidget() {
        a.runOnUiThread(() -> {
            try {
                AppWidgetManager am = a.getSystemService(AppWidgetManager.class);
                if (am != null && am.isRequestPinAppWidgetSupported()) { am.requestPinAppWidget(new ComponentName(a, StepsWidget.class), null, null); return; }
            } catch (Exception ignored) {}
            android.widget.Toast.makeText(a, "Долгое нажатие на рабочем столе → «Виджеты» → «Light Weight»", android.widget.Toast.LENGTH_LONG).show();
        });
    }

    /** Подробные настройки шагомера (батарея, Health Connect, пульс, ключ) — нативный экран. */
    @JavascriptInterface public void openSettings() { a.runOnUiThread(() -> a.startActivity(new Intent(a, StepsActivity.class))); }

    @JavascriptInterface public void saveStairs() {
        new Thread(() -> {
            String t = StepStore.token(a); int f = StepStore.floorsToday(a);
            if (!t.isEmpty() && f > 0 && Sender.stairs(t, StepStore.today(), f) == 200)
                StepStore.prefs(a).edit().putInt("floorsSaved", f).putString("floorsSavedDay", StepStore.today()).apply();
        }).start();
    }

    /** Пульсовые зоны за сегодня (Health Connect) — ответ приходит в window.lwHr(json). */
    @JavascriptInterface public void requestHr() {
        a.bg.execute(() -> {
            SharedPreferences p = StepStore.prefs(a);
            int age = p.getInt("age", 30), max = (int) Math.round(208 - 0.7 * age);
            int[] z = p.getBoolean("hcOn", false) && HcSteps.hrGranted(a) ? HcSteps.hrZones(a, StepStore.today(), max) : null;
            StringBuilder js = new StringBuilder("window.lwHr && lwHr(");
            if (z == null) js.append("null"); else { js.append("{max:").append(max).append(",z:["); for (int i = 0; i < z.length; i++) js.append(i > 0 ? "," : "").append(z[i]); js.append("]}"); }
            js.append(")");
            a.runOnUiThread(() -> a.web.evaluateJavascript(js.toString(), null));
        });
    }

    @JavascriptInterface public void update() { a.bg.execute(() -> Updater.install(a)); }
}
