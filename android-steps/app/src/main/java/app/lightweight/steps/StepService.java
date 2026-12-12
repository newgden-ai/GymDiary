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
    static final String CH = "steps";
    static final int NID = 7;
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
            net.execute(() -> { Sender.flush(StepService.this, false); h.post(() -> ui(StepStore.effective(StepService.this), true)); });
            h.postDelayed(this, 15 * 60_000L);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "Подсчёт шагов", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        Notification n = notif(StepStore.effective(this));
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
        h.postDelayed(tick, 60_000L);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("send", false)) net.execute(() -> Sender.flush(this, true));
        return START_STICKY;
    }

    @Override public void onSensorChanged(SensorEvent e) {
        StepStore.onCounter(this, e.values[0]);
        ui(StepStore.effective(this), false);
        net.execute(() -> Sender.flush(this, false));
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void ui(int steps, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastUi < 20_000L) return;
        lastUi = now;
        getSystemService(NotificationManager.class).notify(NID, notif(steps));
        StepsWidget.updateAll(this);
    }

    private Notification notif(int steps) {
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_steps)
                .setContentTitle(StepStore.fmt(steps) + " шагов сегодня")
                .setContentText("Цель " + StepStore.fmt(StepStore.goal(this)) + " · Light Weight")
                .setColor(0xFF650E15)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .build();
    }

    @Override public void onDestroy() {
        if (sm != null) sm.unregisterListener(this);
        h.removeCallbacks(tick);
        net.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
