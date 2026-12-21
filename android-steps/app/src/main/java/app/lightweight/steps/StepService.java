package app.lightweight.steps;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Подсчёт шагов: постоянное тихое уведомление (без него Android останавливает датчик в фоне). */
public class StepService extends Service implements SensorEventListener {
    static final String CH = "steps_quiet";   // update40: новый канал — свёрнутое, без значка в строке состояния и не на экране блокировки
    static final int NID = 7, NID_STAIRS = 8;
    static final String CH_STAIRS = "stairs";
    private Sensor baro;
    private boolean baroBusy;
    private SensorEventListener baroL;
    private SensorManager sm;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private long lastUi = 0;

    static void start(Context c) {
        try {
            c.startForegroundService(new Intent(c, StepService.class));
        } catch (Exception ignored) { /* нет разрешения или запуск из фона запрещён — запустится при открытии приложения */ }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            StepStore.rollDay(StepService.this);
            net.execute(() -> { Sender.flush(StepService.this, false); Updater.check(StepService.this, false); h.post(() -> ui(StepStore.account(StepService.this), true)); });
            h.postDelayed(this, 30 * 60_000L);   // Handler не будит спящий телефон: сработает, когда тот проснётся сам
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        try { nm.deleteNotificationChannel("steps"); } catch (Exception ignored) {}   // старый канал (было видно на экране блокировки)
        NotificationChannel ch = new NotificationChannel(CH, "Подсчёт шагов (тихо)", NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
        Notification n = notif(StepStore.account(this));
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
            else startForeground(NID, n);
        } catch (Exception e) {   // нет разрешения «Физическая активность» — не падаем, ждём, пока его дадут в приложении
            StepStore.setStatus(this, "Нужно разрешение «Физическая активность»");
            stopSelf();
            return;
        }
        sm = getSystemService(SensorManager.class);
        Sensor s = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        if (s == null) StepStore.setStatus(this, "В этом телефоне нет датчика шагов");
        else sm.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL, 300_000_000);   // пачка раз в 5 минут: телефон почти не просыпается (как у системных шагомеров)
        baro = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_PRESSURE);
        if (baro != null) {
            NotificationChannel st = new NotificationChannel(CH_STAIRS, "Подъём по лестнице", NotificationManager.IMPORTANCE_DEFAULT);
            st.setShowBadge(false);
            nm.createNotificationChannel(st);
        }
        h.postDelayed(tick, 60_000L);
        StepJob.schedule(this);   // страховка, если система остановит службу
    }

    /**
     * Лестница: при каждой пачке шагов (раз в ~5 мин) одно измерение барометра — почти не тратит батарею.
     * Набрали ≥ 6 м высоты и при этом шли (≥ 20 шагов) — это лестница, а не лифт; 3 м ≈ 1 этаж.
     */
    private void checkStairs() {
        if (baro == null || baroBusy) return;
        baroBusy = true;
        final SensorEventListener l = new SensorEventListener() {
            boolean done;
            @Override public void onSensorChanged(SensorEvent e) {
                if (done) return;
                done = true;
                sm.unregisterListener(this);
                baroBusy = false;
                onPressure(e.values[0]);
            }
            @Override public void onAccuracyChanged(Sensor s, int a) {}
        };
        baroL = l;
        sm.registerListener(l, baro, SensorManager.SENSOR_DELAY_NORMAL);
        h.postDelayed(() -> { sm.unregisterListener(l); baroBusy = false; }, 10_000L);   // датчик не ответил — не держим его включённым
    }

    private void onPressure(float hpa) {
        android.content.SharedPreferences p = StepStore.prefs(this);
        float alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, hpa);
        long now = System.currentTimeMillis();
        int steps = StepStore.steps(this);
        float lastAlt = p.getFloat("baroAlt", Float.NaN);
        long lastAt = p.getLong("baroAt", 0);
        int lastSteps = p.getInt("baroSteps", -1);
        android.content.SharedPreferences.Editor e = p.edit().putFloat("baroAlt", alt).putLong("baroAt", now).putInt("baroSteps", steps);
        if (!Float.isNaN(lastAlt) && now - lastAt < 12 * 60_000L && lastSteps >= 0 && steps - lastSteps >= 20) {
            float gain = alt - lastAlt;
            if (gain >= 6f && gain < 200f) {
                int add = Math.round(gain / 3f);
                String d = StepStore.today();
                int floors = (d.equals(p.getString("floorsDay", "")) ? p.getInt("floors", 0) : 0) + add;
                e.putString("floorsDay", d).putInt("floors", floors);
                e.apply();
                if (now > p.getLong("stairsMuteTill", 0) && !StepStore.token(this).isEmpty()) stairsNotif(floors);
                return;
            }
        }
        e.apply();
    }

    private void stairsNotif(int floors) {
        Intent save = new Intent(this, StairsReceiver.class).putExtra("a", "save");
        Intent no = new Intent(this, StairsReceiver.class).putExtra("a", "no");
        PendingIntent ps = PendingIntent.getBroadcast(this, 1, save, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent pn = PendingIntent.getBroadcast(this, 2, no, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CH_STAIRS)
                .setSmallIcon(R.drawable.ic_stat_lw)
                .setContentTitle("Лестница: " + floors + " " + (floors % 10 == 1 && floors % 100 != 11 ? "этаж" : (floors % 10 >= 2 && floors % 10 <= 4 && (floors % 100 < 12 || floors % 100 > 14)) ? "этажа" : "этажей") + " сегодня")
                .setContentText("Похоже, вы поднимались по лестнице. Сохранить в дневник?")
                .setColor(0xFFE3262E)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(null, "Сохранить", ps).build())
                .addAction(new Notification.Action.Builder(null, "Не сейчас", pn).build())
                .build();
        getSystemService(NotificationManager.class).notify(NID_STAIRS, n);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("send", false)) net.execute(() -> { Sender.flush(this, true); h.post(() -> ui(StepStore.account(this), true)); });
        return START_STICKY;
    }

    @Override public void onSensorChanged(SensorEvent e) {
        StepStore.onCounter(this, e.values[0]);
        checkStairs();
        ui(StepStore.account(this), false);
        net.execute(() -> Sender.flush(this, false));
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void ui(int steps, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastUi < 60_000L) return;   // уведомление и виджет — не чаще раза в минуту
        lastUi = now;
        getSystemService(NotificationManager.class).notify(NID, notif(steps));
        StepsWidget.updateAll(this);
    }

    private Notification notif(int steps) {
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).putExtra("open", "steps"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int goal = Math.max(1, StepStore.goal(this)), pct = Math.min(100, steps * 100 / goal);
        String left = steps >= goal ? "Цель выполнена 🔥" : "осталось " + StepStore.fmt(goal - steps);
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat_lw)
                .setContentTitle(StepStore.fmt(steps) + " · " + pct + "%")
                .setContentText(left + " · цель " + StepStore.fmt(goal))
                .setProgress(100, pct, false)
                .setColor(0xFFE3262E)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setCategory(Notification.CATEGORY_STATUS)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .build();
    }

    /** Смахнули приложение из списка недавних: некоторые телефоны при этом гасят службу — просим систему поднять нас через минуту. */
    @Override public void onTaskRemoved(Intent rootIntent) { StepJob.kick(this); super.onTaskRemoved(rootIntent); }

    @Override public void onDestroy() {
        if (StepStore.prefs(this).getBoolean("enabled", false)) StepJob.kick(this);   // остановили не мы — поднимемся при первой возможности
        if (sm != null) { sm.unregisterListener(this); if (baroL != null) sm.unregisterListener(baroL); }
        h.removeCallbacksAndMessages(null);
        net.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
