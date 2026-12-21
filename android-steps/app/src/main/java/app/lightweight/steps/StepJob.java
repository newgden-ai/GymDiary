package app.lightweight.steps;

import android.Manifest;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * Страховка шагомера: если система остановила фоновую службу (экономия батареи на Xiaomi/Samsung/Huawei и др.),
 * раз в ~30 минут Android сам запускает эту задачу. Она коротко читает датчик шагов (он считает и без нас),
 * сохраняет число, отправляет в дневник и пробует снова запустить службу. Батарею почти не тратит:
 * система сама группирует такие задачи и выполняет их, когда телефон и так проснулся.
 */
public class StepJob extends JobService {
    static final int JOB_ID = 4711;

    static void schedule(Context c) {
        try {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (js == null) return;
            for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == JOB_ID) return;   // уже стоит
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, StepJob.class))
                .setPeriodic(30 * 60_000L)
                .setPersisted(true)                                   // и после перезагрузки
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE);    // датчик читаем всегда, отправка — если есть сеть
            js.schedule(b.build());
        } catch (Exception ignored) { }
    }

    /** Разовый быстрый перезапуск (через 1–5 минут), когда службу остановили. */
    static void kick(Context c) {
        try {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (js == null) return;
            js.schedule(new JobInfo.Builder(JOB_ID + 1, new ComponentName(c, StepJob.class))
                .setMinimumLatency(60_000L).setOverrideDeadline(5 * 60_000L).build());
        } catch (Exception ignored) { }
        schedule(c);
    }

    static void cancel(Context c) {
        try { JobScheduler js = c.getSystemService(JobScheduler.class); if (js != null) { js.cancel(JOB_ID); js.cancel(JOB_ID + 1); } } catch (Exception ignored) { }
    }

    private SensorManager sm;
    private SensorEventListener l;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean done = false;

    @Override public boolean onStartJob(JobParameters params) {
        if (!StepStore.prefs(this).getBoolean("enabled", false)) { cancel(this); return false; }
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return false;
        StepService.start(this);   // если система разрешит — служба снова считает живьём
        sm = getSystemService(SensorManager.class);
        Sensor s = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        if (s == null) { send(params); return true; }
        l = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                if (done) return;
                StepStore.onCounter(StepJob.this, e.values[0]);
                stopSensor(); send(params);
            }
            @Override public void onAccuracyChanged(Sensor s, int a) { }
        };
        sm.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL);
        h.postDelayed(() -> { if (!done) { stopSensor(); send(params); } }, 10_000L);   // датчик промолчал — отправим, что есть
        return true;
    }

    private void stopSensor() { try { if (sm != null && l != null) sm.unregisterListener(l); } catch (Exception ignored) { } }

    private void send(JobParameters params) {
        if (done) return; done = true;
        new Thread(() -> {
            try { StepStore.rollDay(this); Sender.flush(this, false); Updater.check(this, false); StepStore.prefs(this).edit().putLong("jobAt", System.currentTimeMillis()).apply(); }
            catch (Exception ignored) { }
            jobFinished(params, false);
        }).start();
    }

    @Override public boolean onStopJob(JobParameters params) { stopSensor(); return true; }
}
