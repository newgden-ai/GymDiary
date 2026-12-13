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
public class StepsActivity extends Activity implements android.hardware.SensorEventListener {
    private static final int BG = 0xFF0B0C10, SURFACE = 0xFF17171B, LINE = 0xFF2A2A30, TEXT = 0xFFECECEE, DIM = 0xFF8E8C95, CHERRY = 0xFF650E15, RED = 0xFFE3262E;
    private TextView stepsTv, goalTv, statusTv, keyState, srcTv, hcState, headTv;
    private ImageView weekImg;
    private LinearLayout leagueBox, hrCard, hrBox;
    private TextView hrHead;
    private String weekKey = "";
    private Button hcBtn;
    private final java.util.concurrent.ExecutorService bg = java.util.concurrent.Executors.newSingleThreadExecutor();
    private ProgressBar bar;
    private EditText keyIn;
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

        // шапка: логотип слева, «настройки» справа (тёмная контрастная кнопка)
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.lw_logo);
        logo.setAdjustViewBounds(true);
        head.addView(logo, new LinearLayout.LayoutParams(dp(64), dp(64)));
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageView gear = new ImageView(this);
        gear.setImageResource(R.drawable.ic_gear);
        gear.setBackground(round(SURFACE, LINE, 14));
        gear.setPadding(dp(11), dp(11), dp(11), dp(11));
        gear.setContentDescription("Настройки");
        head.addView(gear, new LinearLayout.LayoutParams(dp(46), dp(46)));
        root.addView(head);

        // шаги за сегодня (карандаш справа вверху — цель на день)
        LinearLayout main = card();
        LinearLayout mh = new LinearLayout(this);
        mh.setOrientation(LinearLayout.HORIZONTAL);
        mh.setGravity(Gravity.CENTER_VERTICAL);
        headTv = text("Шаги сегодня", 13, DIM, med);
        mh.addView(headTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageView pen = new ImageView(this);
        pen.setImageResource(R.drawable.ic_pencil);
        pen.setPadding(dp(8), dp(8), dp(8), dp(8));
        pen.setContentDescription("Цель на день");
        mh.addView(pen, new LinearLayout.LayoutParams(dp(36), dp(36)));
        main.addView(mh);
        pen.setOnClickListener(v -> editGoal());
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
        root.addView(main, lp(12));

        // неделя: серия дней с целью + столбики (как «цель недели» и серия в Light Weight)
        LinearLayout wk = card();
        wk.addView(text("Неделя", 13, DIM, med));
        weekImg = new ImageView(this);
        wk.addView(weekImg, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(120)));
        root.addView(wk, lp(12));

        // виджет: кнопка сама предлагает поставить его на рабочий стол (Android 8+), без поиска в списке виджетов
        LinearLayout wc = card();
        wc.addView(text("Виджет на рабочий стол", 13, DIM, med));
        Button pin = button("Добавить виджет", true);
        pin.setOnClickListener(v -> pinWidget());
        wc.addView(pin, lp(8));
        wc.addView(text("Сменить оформление (кольцо, логотип, серия, неделя) и фон (тёмный, полупрозрачный, прозрачный): удерживайте виджет → «Настроить» (на некоторых телефонах — значок карандаша). Не получилось — долгое нажатие на рабочем столе → «Виджеты» → «Light Weight».", 12.5f, DIM, reg), lp(8));
        root.addView(wc, lp(12));

        // гонка шагов недели с друзьями (те же данные, что в Light Weight → «Друзья»)
        LinearLayout lg = card();
        lg.addView(text("Гонка шагов · эта неделя", 13, DIM, med));
        leagueBox = new LinearLayout(this);
        leagueBox.setOrientation(LinearLayout.VERTICAL);
        lg.addView(leagueBox, lp(6));
        root.addView(lg, lp(12));

        // пульсовые зоны (часы/браслет пишут пульс в Health Connect); карточка видна, только когда есть данные
        hrCard = card();
        hrHead = text("Пульс сегодня", 13, DIM, med);
        hrCard.addView(hrHead);
        hrBox = new LinearLayout(this);
        hrBox.setOrientation(LinearLayout.VERTICAL);
        hrCard.addView(hrBox, lp(6));
        hrCard.setVisibility(View.GONE);
        hrCard.setOnClickListener(v -> editAge());
        root.addView(hrCard, lp(12));
        LinearLayout settings = new LinearLayout(this);
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setVisibility(StepStore.token(this).isEmpty() ? View.VISIBLE : View.GONE);   // без ключа сразу показываем, что сделать
        root.addView(settings, lp(0));
        gear.setOnClickListener(v -> settings.setVisibility(settings.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));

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
        settings.addView(k, lp(12));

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
        settings.addView(hc, lp(12));

        // цель и работа в фоне
        LinearLayout g = card();
        g.addView(text("Батарея и виджет", 17, TEXT, Typeface.create("sans-serif-medium", Typeface.BOLD)));
        g.addView(text("Чтобы подсчёт не останавливался, разрешите приложению работать без ограничений батареи. Виджет: долгое нажатие на рабочем столе → «Виджеты» → «Light Weight».\n\nУведомление о подсчёте — тихое: без звука, без значка в строке состояния и не показывается на экране блокировки. Совсем убрать: удерживайте его → «Отключить» (на Android 13+ подсчёт продолжится).", 13, DIM, reg), lp(12));
        Button battery = button("Настройки батареи", false);
        battery.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e) { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        });
        g.addView(battery, lp(10));
        settings.addView(g, lp(12));

        setContentView(sv);
        startCounting();
    }

    /** Карандаш на главной плашке: цель шагов на день. */
    private void editGoal() {
        EditText in = input("8000", InputType.TYPE_CLASS_NUMBER);
        in.setText(String.valueOf(StepStore.goal(this)));
        in.setSelectAllOnFocus(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(in, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Цель на день, шагов")
            .setView(box)
            .setPositiveButton("Сохранить", (d, w) -> {
                int n;
                try { n = Integer.parseInt(in.getText().toString().trim()); } catch (Exception e) { n = 0; }
                if (n < 1000 || n > 50000) { Toast.makeText(this, "Цель — от 1 000 до 50 000 шагов", Toast.LENGTH_SHORT).show(); return; }
                // goalDirty: отправим в дневник — цель станет общей для всех телефонов и мини-приложения
                StepStore.prefs(this).edit().putInt("goal", n).putBoolean("goalDirty", true).apply();
                if (!StepStore.token(this).isEmpty()) startService(new Intent(this, StepService.class).putExtra("send", true));
                StepsWidget.updateAll(this);
                show();
            })
            .setNegativeButton("Отмена", null)
            .show();
    }

    private void pinWidget() {
        try {
            android.appwidget.AppWidgetManager am = getSystemService(android.appwidget.AppWidgetManager.class);
            if (am != null && am.isRequestPinAppWidgetSupported()) {
                am.requestPinAppWidget(new android.content.ComponentName(this, StepsWidget.class), null, null);
                return;
            }
        } catch (Exception ignored) {}
        Toast.makeText(this, "Этот рабочий стол не умеет добавлять виджеты из приложения: долгое нажатие на рабочем столе → «Виджеты» → «Light Weight»", Toast.LENGTH_LONG).show();
    }

    private void editAge() {
        EditText in = input("30", InputType.TYPE_CLASS_NUMBER);
        in.setText(String.valueOf(StepStore.prefs(this).getInt("age", 30)));
        in.setSelectAllOnFocus(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(in, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Возраст — для пульсовых зон")
            .setView(box)
            .setPositiveButton("Сохранить", (d, w) -> {
                int a;
                try { a = Integer.parseInt(in.getText().toString().trim()); } catch (Exception e) { a = 0; }
                if (a < 10 || a > 90) { Toast.makeText(this, "Возраст — от 10 до 90", Toast.LENGTH_SHORT).show(); return; }
                StepStore.prefs(this).edit().putInt("age", a).apply();
                loadExtras(true);
            })
            .setNegativeButton("Отмена", null)
            .show();
    }

    /** Фон: гонка шагов (не чаще раза в 10 мин) и пульсовые зоны. */
    private void loadExtras(boolean force) {
        final String token = StepStore.token(this);
        bg.execute(() -> {
            android.content.SharedPreferences p = StepStore.prefs(this);
            if (!token.isEmpty() && (force || System.currentTimeMillis() - p.getLong("leagueAt", 0) > 10 * 60_000L)) {
                org.json.JSONObject r = Sender.league(token);
                if (r != null) p.edit().putString("leagueJson", r.toString()).putLong("leagueAt", System.currentTimeMillis()).apply();
            }
            final int age = p.getInt("age", 30), maxHr = (int) Math.round(208 - 0.7 * age);
            final int[] z = p.getBoolean("hcOn", false) && HcSteps.hrGranted(this) ? HcSteps.hrZones(this, StepStore.today(), maxHr) : null;
            runOnUiThread(() -> { fillLeague(p.getString("leagueJson", "")); fillHr(z, maxHr); });
        });
    }

    private void fillLeague(String js) {
        leagueBox.removeAllViews();
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL), bold = Typeface.create("sans-serif-medium", Typeface.BOLD);
        org.json.JSONArray a = null;
        try { a = new org.json.JSONObject(js).optJSONArray("list"); } catch (Exception ignored) {}
        if (a == null || a.length() < 2) {
            leagueBox.addView(text(StepStore.token(this).isEmpty() ? "Подключите ключ — и соревнуйтесь с друзьями, кто больше пройдёт за неделю." : "Добавьте друзей в Light Weight → «Друзья» — и соревнуйтесь, кто больше пройдёт за неделю. Итоги — в понедельник в чате с ботом.", 13, DIM, reg));
            return;
        }
        long mx = 1;
        for (int i = 0; i < a.length(); i++) mx = Math.max(mx, a.optJSONObject(i).optLong("steps"));
        String[] medal = {"🥇", "🥈", "🥉"};
        for (int i = 0; i < Math.min(a.length(), 10); i++) {
            org.json.JSONObject x = a.optJSONObject(i);
            boolean me = x.optBoolean("me");
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(5), 0, dp(5));
            row.addView(text(i < 3 ? medal[i] : String.valueOf(i + 1), 14, TEXT, bold), new LinearLayout.LayoutParams(dp(30), LinearLayout.LayoutParams.WRAP_CONTENT));
            TextView n = text(x.optString("name"), 14, TEXT, me ? bold : reg);
            n.setSingleLine(true);
            row.addView(n, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            pb.setProgress((int) (x.optLong("steps") * 100 / mx));
            pb.setProgressDrawable(getDrawable(R.drawable.progress_lw));
            LinearLayout.LayoutParams lpb = new LinearLayout.LayoutParams(dp(80), dp(6));
            lpb.leftMargin = dp(8); lpb.rightMargin = dp(8);
            row.addView(pb, lpb);
            row.addView(text(StepStore.fmt((int) x.optLong("steps")), 14, me ? 0xFFE3262E : TEXT, bold));
            leagueBox.addView(row);
        }
    }

    private void fillHr(int[] z, int maxHr) {
        hrBox.removeAllViews();
        int sum = 0;
        if (z != null) for (int v : z) sum += v;
        if (z == null || sum == 0) { hrCard.setVisibility(View.GONE); return; }
        hrCard.setVisibility(View.VISIBLE);
        hrHead.setText("Пульс сегодня по зонам · макс. " + maxHr + " (нажмите — возраст)");
        String[] names = {"1 · разминка 50–60%", "2 · жиросжигание 60–70%", "3 · аэробная 70–80%", "4 · анаэробная 80–90%", "5 · максимум 90%+"};
        int[] cols = {0xFF5A5A66, 0xFF3CCF87, 0xFFE6D3B3, 0xFFF0A040, 0xFFE3262E};
        int mx = 1;
        for (int v : z) mx = Math.max(mx, v);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        for (int i = 4; i >= 0; i--) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(3), 0, dp(3));
            row.addView(text(names[i], 12.5f, DIM, reg), new LinearLayout.LayoutParams(dp(170), LinearLayout.LayoutParams.WRAP_CONTENT));
            View bar = new View(this);
            bar.setBackground(round(cols[i], 0, 4));
            LinearLayout wrap = new LinearLayout(this);
            wrap.addView(bar, new LinearLayout.LayoutParams(Math.max(dp(3), (int) (dp(110) * (z[i] / (float) mx))), dp(8)));
            row.addView(wrap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(text(z[i] + " мин", 13, TEXT, reg));
            hrBox.addView(row);
        }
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
        int s = StepStore.account(this), mine = StepStore.effective(this), goal = Math.max(1, StepStore.goal(this));
        int sensor = StepStore.steps(this), hcv = StepStore.hcToday(this), devs = StepStore.devices(this);
        boolean hcOn = StepStore.prefs(this).getBoolean("hcOn", false);
        headTv.setText(devs > 1 ? "Шаги сегодня · все телефоны (" + devs + ")" : "Шаги сегодня");
        int fl = StepStore.floorsToday(this);
        boolean flSaved = StepStore.today().equals(StepStore.prefs(this).getString("floorsSavedDay", "")) && StepStore.prefs(this).getInt("floorsSaved", 0) >= fl;
        srcTv.setText((devs > 1 ? "Этот телефон: " + StepStore.fmt(mine) + " · " : "") + "Датчик: " + StepStore.fmt(sensor) + (hcOn ? " · Health Connect: " + (hcv >= 0 ? StepStore.fmt(hcv) : "—") : "")
                + (fl > 0 ? "\nЛестница: " + fl + " эт." + (flSaved ? " · в дневнике ✓" : "") : ""));
        int[] wk = StepStore.week(this);
        int streak = StepStore.streak(this);
        String key = java.util.Arrays.toString(wk) + goal + "/" + streak + "/" + weekImg.getWidth();
        if (weekImg.getWidth() > 0 && !key.equals(weekKey)) {   // перерисовываем только когда что-то поменялось
            weekKey = key;
            weekImg.setImageBitmap(WidgetArt.weekPanel(this, weekImg.getWidth(), weekImg.getHeight(), wk, goal, streak));
        }
        String hi = StepStore.prefs(this).getString("hcInfo", "");
        hcState.setText(hcOn ? "Подключено ✓ — берём шаги и оттуда" + (hi.isEmpty() ? "" : "\n" + hi) : "Не подключено");
        hcState.setTextColor(hcOn ? 0xFF6FCF8E : DIM);
        hcBtn.setText(hcOn ? "Проверить доступ" : "Подключить Health Connect");
        stepsTv.setText(StepStore.fmt(s));
        goalTv.setText(s >= goal ? "Цель " + StepStore.fmt(goal) + " выполнена" : "из " + StepStore.fmt(goal) + " · осталось " + StepStore.fmt(goal - s));
        bar.setProgress(Math.min(100, s * 100 / goal));
        String st = StepStore.status(this);
        statusTv.setText(st.isEmpty() ? "Считаем шаги с момента установки приложения" : st);
        boolean has = !StepStore.token(this).isEmpty();
        keyState.setText(has ? "Ключ сохранён ✓ — шаги уходят в дневник раз в 30 минут и при открытии" : "Ключ не введён — шаги считаются только на телефоне");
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
        loadExtras(false);
        // самообновление: по нажатию на уведомление — сразу ставим; иначе тихая проверка раз в 6 часов
        final boolean upd = getIntent() != null && getIntent().getBooleanExtra("update", false);
        if (upd) getIntent().removeExtra("update");
        bg.execute(() -> {
            if (upd) {
                if (!getPackageManager().canRequestPackageInstalls()) {
                    runOnUiThread(() -> {
                        Toast.makeText(this, "Разрешите установку обновлений для Light Weight и вернитесь назад", Toast.LENGTH_LONG).show();
                        try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) {}
                    });
                    getIntent().putExtra("update", true);
                    return;
                }
                runOnUiThread(() -> Toast.makeText(this, "Скачиваем обновление…", Toast.LENGTH_SHORT).show());
                Updater.install(this);
            } else Updater.check(this, false);
        });
        // общий итог по аккаунту (шаги с других телефонов) — запрашиваем при открытии, не чаще раза в 3 минуты
        long sentAt = StepStore.prefs(this).getLong("sentAt", 0);
        if (!StepStore.token(this).isEmpty() && System.currentTimeMillis() - sentAt > 3 * 60_000L)
            try { startService(new Intent(this, StepService.class).putExtra("send", true)); } catch (Exception ignored) {}
    }
    // нажали уведомление «Новая версия», когда приложение уже открыто
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); }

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
