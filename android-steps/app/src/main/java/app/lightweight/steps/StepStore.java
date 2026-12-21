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
        long now = System.currentTimeMillis();
        if (last >= 0f) {
            float delta = counter - last;
            if (delta < 0f) delta = counter;                 // телефон перезагрузили — счёт датчика начался с нуля
            if (delta > 0f && delta < 200000f) {
                // update43: служба могла долго спать (ночь, экономия батареи). Датчик отдаёт сумму за весь перерыв —
                // в «сегодня» идёт только часть после полуночи (по дневным часам 7–23), остальное — во вчера.
                long lastAt = p.getLong("lastAt", 0);
                if (lastAt <= 0) lastAt = Math.max(p.getLong("sentAt", 0), p.getLong("jobAt", 0));   // первое чтение после обновления
                long mid = midnight(now);
                int add = (int) delta;
                if (lastAt > 0 && lastAt < mid) {
                    double all = awake(lastAt, now), td = awake(mid, now);
                    add = all > 0 ? (int) Math.round(delta * td / all)
                                  : (int) Math.round(delta * (double) (now - mid) / Math.max(1, now - lastAt));   // весь перерыв ночью — по времени
                    int yPart = (int) delta - add;
                    String yd = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(mid - 3_600_000L));
                    if (yPart > 0 && yd.equals(p.getString("pendDay", null))) e.putInt("pendSteps", Math.min(200000, p.getInt("pendSteps", 0) + yPart));
                }
                steps += Math.min(add, 60000);
            }
        }
        e.putFloat("last", counter).putLong("lastAt", now).putInt("steps", steps).apply();
        return steps;
    }

    static long midnight(long t) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(t);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** Сколько «дневных» минут (7:00–23:00) между a и b — ночью шагов почти нет. */
    static double awake(long a, long b) {
        double m = 0;
        long d = midnight(a);
        for (int i = 0; i < 400 && d < b; i++) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(d); c.add(java.util.Calendar.DAY_OF_MONTH, 1);
            long next = c.getTimeInMillis();
            long s = Math.max(a, d + 7 * 3_600_000L), f = Math.min(b, d + 23 * 3_600_000L);
            if (f > s) m += (f - s) / 60000.0;
            d = next;
        }
        return m;
    }

    /** Человек сам поправил число за сегодня (в «Шагах» → шестерёнка). Дальше датчик считает от этого числа. */
    static synchronized void fixToday(Context c, int n) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        rollDay(p, e);
        e.putString("day", today()).putInt("steps", n).putString("fixDay", today())
         .putInt("acct", n).putInt("acctBase", n).putString("acctDay", today()).putBoolean("fixPend", true).apply();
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
            // история для виджета «Неделя»: «дата:шаги;…», последние 7 дней
            int mine = Math.max(steps, p.getBoolean("hcOn", false) && day.equals(p.getString("hcDay", "")) ? p.getInt("hc", 0) : 0);
            if (day.equals(p.getString("acctDay", ""))) mine = Math.max(mine, p.getInt("acct", 0) + Math.max(0, mine - p.getInt("acctBase", 0)));   // всё за день по аккаунту
            String h = p.getString("hist", "") + day + ":" + mine + ";";
            String[] parts = h.split(";");
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, parts.length - 35); i < parts.length; i++) if (!parts[i].isEmpty()) sb.append(parts[i]).append(';');
            e.putString("hist", sb.toString());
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
        if (p.getBoolean("hcOn", false) && today().equals(p.getString("hcDay", "")) && !today().equals(p.getString("fixDay", ""))) s = Math.max(s, p.getInt("hc", 0));
        return s;
    }

    /** Шаги аккаунта за сегодня: что сервер сложил со всех телефонов + то, что этот телефон прошёл после отправки. */
    static int account(Context c) {
        SharedPreferences p = prefs(c);
        int mine = effective(c);
        if (!today().equals(p.getString("acctDay", ""))) return mine;
        return Math.max(mine, p.getInt("acct", 0) + Math.max(0, mine - p.getInt("acctBase", 0)));
    }

    /** Сколько телефонов прислали шаги сегодня (по ответу сервера). */
    static int devices(Context c) {
        SharedPreferences p = prefs(c);
        return today().equals(p.getString("acctDay", "")) ? p.getInt("devs", 1) : 1;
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
        String info = HcSteps.getInfo();
        if (info != null && !info.isEmpty()) e.putString("hcInfo", info + " (" + new SimpleDateFormat("HH:mm", Locale.US).format(new Date()) + ")");
        e.apply();
    }
    /** Шаги за последние 7 дней, последний элемент — сегодня. */
    static int[] week(Context c) { return days(c, 7); }

    /** Серия: дней подряд с выполненной целью (сегодня считается, если цель уже есть; иначе серия ещё не прервана). */
    static int streak(Context c) {
        int[] d = days(c, 35);
        int g = goal(c), n = 0, i = d.length - 1;
        if (d[i] < g) i--;
        for (; i >= 0 && d[i] >= g; i--) n++;
        return n;
    }

    /** Шаги за последние n дней (до 35), последний элемент — сегодня. */
    static int[] days(Context c, int count) {
        int[] out = new int[count];
        final int L = count - 1;
        String h = prefs(c).getString("hist", ""), sh = prefs(c).getString("srvHist", "");
        java.util.Calendar cal = java.util.Calendar.getInstance();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        out[L] = account(c);
        for (int i = L - 1; i >= 0; i--) {
            cal.add(java.util.Calendar.DAY_OF_MONTH, -1);
            String key = f.format(cal.getTime()) + ":";
            int k = h.indexOf(key);
            out[i] = Math.max(histVal(h, key), histVal(sh, key));   // своё на телефоне или что в дневнике (все телефоны, ручной ввод) — большее
        }
        return out;
    }

    private static int histVal(String h, String key) {
        int k = h.indexOf(key);
        if (k < 0) return 0;
        int e = h.indexOf(';', k);
        try { return Integer.parseInt(h.substring(k + key.length(), e < 0 ? h.length() : e)); } catch (Exception ex) { return 0; }
    }

    /** Этажи за сегодня (по барометру, ~3 м на этаж). */
    static int floorsToday(Context c) {
        SharedPreferences p = prefs(c);
        return today().equals(p.getString("floorsDay", "")) ? p.getInt("floors", 0) : 0;
    }

    static int goal(Context c) { return prefs(c).getInt("goal", 8000); }
    static String token(Context c) { return prefs(c).getString("token", ""); }
    static String status(Context c) { return prefs(c).getString("status", ""); }
    static void setStatus(Context c, String s) { prefs(c).edit().putString("status", s).apply(); }

    static String fmt(int n) { return String.format(new Locale("ru"), "%,d", n); }
}
