package app.lightweight.steps;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Хранение на телефоне: шаги за сегодня, последнее значение датчика, ключ, что уже отправлено. */
final class StepStore {
    private StepStore() {}

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("lw_steps", Context.MODE_PRIVATE); }

    static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }

    /** Датчик TYPE_STEP_COUNTER отдаёт общий счёт с последней перезагрузки телефона — превращаем его в шаги за сегодня. */
    static synchronized int onCounter(Context c, float counter) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        int steps = rollDay(p, e);
        float last = p.getFloat("last", -1f);
        if (last >= 0f) {
            float delta = counter - last;
            if (delta < 0f) delta = counter;                 // телефон перезагрузили — счёт датчика начался с нуля
            if (delta > 0f && delta < 40000f) steps += (int) delta;
        }
        e.putFloat("last", counter).putInt("steps", steps).apply();
        return steps;
    }

    /** Новый день: вчерашнее число запоминаем для отправки, сегодняшнее — с нуля. */
    static synchronized int rollDay(Context c) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        int s = rollDay(p, e);
        e.apply();
        return s;
    }

    private static int rollDay(SharedPreferences p, SharedPreferences.Editor e) {
        String d = today(), day = p.getString("day", null);
        int steps = p.getInt("steps", 0);
        if (day == null) { e.putString("day", d); return steps; }
        if (!d.equals(day)) {
            if (steps > 0 || p.getBoolean("hcOn", false)) e.putString("pendDay", day).putInt("pendSteps", steps);
            e.putString("day", d).putInt("steps", 0);
            return 0;
        }
        return steps;
    }

    static int steps(Context c) { return rollDay(c); }

    /** Шаги этого телефона за сегодня: датчик или Health Connect — что больше (это один и тот же телефон, не складываем). */
    static int effective(Context c) {
        int s = steps(c);
        SharedPreferences p = prefs(c);
        if (p.getBoolean("hcOn", false) && today().equals(p.getString("hcDay", ""))) s = Math.max(s, p.getInt("hc", 0));
        return s;
    }

    static int hcToday(Context c) {
        SharedPreferences p = prefs(c);
        return p.getBoolean("hcOn", false) && today().equals(p.getString("hcDay", "")) ? p.getInt("hc", 0) : -1;
    }

    /** Обновить число из Health Connect (не чаще раза в 3 минуты). Только не из главного потока. */
    static void refreshHc(Context c, boolean force) {
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("hcOn", false)) return;
        long now = System.currentTimeMillis();
        if (!force && now - p.getLong("hcAt", 0) < 15 * 60_000L) return;
        String d = today();
        long v = HcSteps.daySteps(c, d);
        SharedPreferences.Editor e = p.edit().putLong("hcAt", now);
        if (v >= 0) e.putString("hcDay", d).putInt("hc", (int) Math.min(v, 200000));
        e.apply();
    }
    static int goal(Context c) { return prefs(c).getInt("goal", 8000); }
    static String token(Context c) { return prefs(c).getString("token", ""); }
    static String status(Context c) { return prefs(c).getString("status", ""); }
    static void setStatus(Context c, String s) { prefs(c).edit().putString("status", s).apply(); }

    static String fmt(int n) { return String.format(new Locale("ru"), "%,d", n); }
}
