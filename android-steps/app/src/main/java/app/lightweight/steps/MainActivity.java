package app.lightweight.steps;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Главный экран: шаги за сегодня, ключ из Light Weight, цель, состояние отправки. */
public class MainActivity extends Activity implements android.hardware.SensorEventListener {
    private static final int BG = 0xFF0B0C10, SURFACE = 0xFF17171B, LINE = 0xFF2A2A30, TEXT = 0xFFECECEE, DIM = 0xFF8E8C95, CHERRY = 0xFF650E15, RED = 0xFFE3262E;
    private TextView stepsTv, goalTv, statusTv, keyState, srcTv, hcState;
    private Button hcBtn;
    private final java.util.concurrent.ExecutorService bg = java.util.concurrent.Executors.newSingleThreadExecutor();
    private ProgressBar bar;
    private EditText keyIn, goalIn;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() { @Override public void run() { show(); h.postDelayed(this, 2000); } };

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private TextView text(String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color); t.setTypeface(tf);
        return t;
    }

    private GradientDrawable round(int fill, int stroke, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(r));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setTextColor(primary ? 0xFFFFFFFF : TEXT);
        b.setBackground(round(primary ? CHERRY : SURFACE, primary ? 0 : LINE, 14));
        b.setStateListAnimator(null);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(SURFACE, LINE, 18));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setHintTextColor(DIM); e.setTextColor(TEXT); e.setTextSize(15);
        e.setInputType(type); e.setSingleLine(true);
        e.setBackground(round(BG, LINE, 12));
        e.setPadding(dp(12), dp(12), dp(12), dp(12));
        return e;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL), med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(28), dp(18), dp(28));
        sv.addView(root);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.lw_logo);
        logo.setAdjustViewBounds(true);
        LinearLayout.LayoutParams lpLogo = new LinearLayout.LayoutParams(dp(96), dp(96));
        lpLogo.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(logo, lpLogo);

        // шаги за сегодня
        LinearLayout main = card();
        main.addView(text("Шаги сегодня", 13, DIM, med));
        stepsTv = text("0", 56, TEXT, Typeface.create("sans-serif-condensed", Typeface.BOLD));
        main.addView(stepsTv);
        goalTv = text("", 13, DIM, reg);
        main.addView(goalTv);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressDrawable(getDrawable(R.drawable.progress_lw));
        LinearLayout.LayoutParams lpBar = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8));
        lpBar.topMargin = dp(10);
        main.addView(bar, lpBar);
        srcTv = text("", 12.5f, DIM, reg);
        main.addView(srcTv, lp(8));
        statusTv = text("", 13, DIM, reg);
        main.addView(statusTv, lp(6));
        Button sendNow = button("Отправить сейчас", false);
        sendNow.setOnClickListener(v -> { startService(new Intent(this, StepService.class).putExtra("send", true)); Toast.makeText(this, "Отправляем…", Toast.LENGTH_SHORT).show(); });
        main.addView(sendNow, lp(12));
        root.addView(main, lp(16));

        // ключ
        LinearLayout k = card();
        k.addView(text("Связь с вашим дневником", 17, TEXT, Typeface.create("sans-serif-medium", Typeface.BOLD)));
        keyState = text("", 13, DIM, reg);
        k.addView(keyState, lp(4));
        k.addView(text("Ключ: Telegram → Light Weight → «Прогресс» → «Активность» → «Шаги с телефона» → «Получить ключ» → «Копировать». Если ключ уже стоит на iPhone — используйте тот же.", 13, DIM, reg), lp(8));
        keyIn = input("Вставьте ключ", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        k.addView(keyIn, lp(10));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button paste = button("Вставить", false), save = button("Подключить", true);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        half2.leftMargin = dp(8);
        row.addView(paste, half); row.addView(save, half2);
        k.addView(row, lp(10));
        paste.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            ClipData cd = cm == null ? null : cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) keyIn.setText(cd.getItemAt(0).getText().toString().trim());
        });
        save.setOnClickListener(v -> {
            String t = keyIn.getText().toString().trim().toLowerCase();
            if (!t.matches("^[0-9a-f]{64}$")) { Toast.makeText(this, "Ключ — 64 символа из цифр и букв a–f. Скопируйте его целиком.", Toast.LENGTH_LONG).show(); return; }
            StepStore.prefs(this).edit().putString("token", t).putBoolean("enabled", true).apply();
            keyIn.setText("");
            startCounting();
            startService(new Intent(this, StepService.class).putExtra("send", true));
            Toast.makeText(this, "Ключ сохранён — шаги будут приходить в дневник", Toast.LENGTH_LONG).show();
            show();
        });
        root.addView(k, lp(12));

        // Health Connect: шаги из Samsung Health, Mi Fitness, Google Fit, часов
        LinearLayout hc = card();
        hc.addView(text("Другие шагомеры", 17, TEXT, Typeface.create("sans-serif-medium", Typeface.BOLD)));
        hc.addView(text("Samsung Health, Mi Fitness, Google Fit, OnePlus/OPPO Health, часы Garmin и Fitbit записывают шаги в Health Connect. Подключите — и за день возьмём большее: датчик этого телефона или Health Connect (это один телефон, поэтому не складываем).", 13, DIM, reg), lp(6));
        hcState = text("", 13, DIM, reg);
        hc.addView(hcState, lp(8));
        hcBtn = button("Подключить Health Connect", false);
        hcBtn.setOnClickListener(v -> bg.execute(() -> {
            boolean av = HcSteps.available(this), inst = HcSteps.needsInstall(this);
            runOnUiThread(() -> {
                if (av) {
                    try { startActivityForResult(HcSteps.permissionIntent(this), 2); }
                    catch (Exception e) { Toast.makeText(this, "Не удалось открыть Health Connect", Toast.LENGTH_LONG).show(); }
                } else if (inst) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))); }
                    catch (Exception e) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata"))); }
                } else Toast.makeText(this, "На этом телефоне нет Health Connect — считаем датчиком телефона", Toast.LENGTH_LONG).show();
            });
        }));
        hc.addView(hcBtn, lp(10));
        root.addView(hc, lp(12));

        // цель и работа в фоне
        LinearLayout g = card();
        g.addView(text("Цель на день", 17, TEXT, Typeface.create("sans-serif-medium", Typeface.BOLD)));
        goalIn = input("8000", InputType.TYPE_CLASS_NUMBER);
        goalIn.setText(String.valueOf(StepStore.goal(this)));
        g.addView(goalIn, lp(10));
        Button saveGoal = button("Сохранить цель", false);
        saveGoal.setOnClickListener(v -> {
            int n;
            try { n = Integer.parseInt(goalIn.getText().toString().trim()); } catch (Exception e) { n = 0; }
            if (n < 1000 || n > 100000) { Toast.makeText(this, "Цель — от 1 000 до 100 000 шагов", Toast.LENGTH_SHORT).show(); return; }
            StepStore.prefs(this).edit().putInt("goal", n).apply();
            StepsWidget.updateAll(this);
            show();
        });
        g.addView(saveGoal, lp(10));
        g.addView(text("Чтобы подсчёт не останавливался, разрешите приложению работать без ограничений батареи. Виджет: долгое нажатие на рабочем столе → «Виджеты» → «LW Шаги».", 13, DIM, reg), lp(12));
        Button battery = button("Настройки батареи", false);
        battery.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e) { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        });
        g.addView(battery, lp(10));
        root.addView(g, lp(12));

        setContentView(sv);
        startCounting();
    }

    /** Разрешения (физическая активность, уведомления) → запуск подсчёта. */
    private void startCounting() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACTIVITY_RECOGNITION);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) { requestPermissions(need.toArray(new String[0]), 1); return; }
        StepStore.prefs(this).edit().putBoolean("enabled", true).apply();
        StepService.start(this);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != 2) return;
        bg.execute(() -> {
            boolean ok = HcSteps.granted(this);
            StepStore.prefs(this).edit().putBoolean("hcOn", ok).apply();
            if (ok) { StepStore.refreshHc(this, true); startService(new Intent(this, StepService.class).putExtra("send", true)); }
            runOnUiThread(() -> { Toast.makeText(this, ok ? "Health Connect подключён" : "Доступ к шагам в Health Connect не выдан", Toast.LENGTH_LONG).show(); show(); });
        });
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            StepStore.setStatus(this, "Нужно разрешение «Физическая активность» — без него телефон не отдаёт шаги");
            show();
            return;
        }
        StepStore.prefs(this).edit().putBoolean("enabled", true).apply();
        StepService.start(this);
    }

    private void show() {
        int s = StepStore.effective(this), goal = Math.max(1, StepStore.goal(this));
        int sensor = StepStore.steps(this), hcv = StepStore.hcToday(this);
        boolean hcOn = StepStore.prefs(this).getBoolean("hcOn", false);
        srcTv.setText("Датчик телефона: " + StepStore.fmt(sensor) + (hcOn ? " · Health Connect: " + (hcv >= 0 ? StepStore.fmt(hcv) : "—") : ""));
        hcState.setText(hcOn ? "Подключено ✓ — берём шаги и оттуда" : "Не подключено");
        hcState.setTextColor(hcOn ? 0xFF6FCF8E : DIM);
        hcBtn.setText(hcOn ? "Проверить доступ" : "Подключить Health Connect");
        stepsTv.setText(StepStore.fmt(s));
        goalTv.setText(s >= goal ? "Цель " + StepStore.fmt(goal) + " выполнена" : "из " + StepStore.fmt(goal) + " · осталось " + StepStore.fmt(goal - s));
        bar.setProgress(Math.min(100, s * 100 / goal));
        String st = StepStore.status(this);
        statusTv.setText(st.isEmpty() ? "Считаем шаги с момента установки приложения" : st);
        boolean has = !StepStore.token(this).isEmpty();
        keyState.setText(has ? "Ключ сохранён ✓ — шаги уходят в дневник каждые 15 минут" : "Ключ не введён — шаги считаются только на телефоне");
        keyState.setTextColor(has ? 0xFF6FCF8E : RED);
    }

    @Override protected void onResume() {
        super.onResume();
        h.post(refresh);
        android.hardware.SensorManager sm = getSystemService(android.hardware.SensorManager.class);
        android.hardware.Sensor sc = sm == null ? null : sm.getDefaultSensor(android.hardware.Sensor.TYPE_STEP_COUNTER);
        if (sc != null && (Build.VERSION.SDK_INT < 29 || checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED))
            sm.registerListener(this, sc, android.hardware.SensorManager.SENSOR_DELAY_UI);
        // приложение открыто — Health Connect точно отдаёт данные: обновляем и отправляем
        bg.execute(() -> { StepStore.refreshHc(this, true); runOnUiThread(this::show); });
    }
    @Override protected void onPause() {
        h.removeCallbacks(refresh);
        android.hardware.SensorManager sm = getSystemService(android.hardware.SensorManager.class);
        if (sm != null) sm.unregisterListener(this);
        super.onPause();
    }

    // пока экран приложения открыт — шаги видны сразу (в фоне датчик отдаёт их пачкой раз в 5 минут)
    @Override public void onSensorChanged(android.hardware.SensorEvent e) { StepStore.onCounter(this, e.values[0]); }
    @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) {}
}
