package app.lightweight.steps;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Настройки виджета: выбор оформления (открывается при добавлении и по долгому нажатию → «Настроить»). */
public class WidgetConfigActivity extends Activity {
    private int id = AppWidgetManager.INVALID_APPWIDGET_ID;
    private int bgMode;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Bundle ex = getIntent().getExtras();
        if (ex != null) id = ex.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        setResult(RESULT_CANCELED, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return; }
        float d = getResources().getDisplayMetrics().density;
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF0B0C10);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * d);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        TextView t = new TextView(this);
        t.setText("Оформление виджета");
        t.setTextColor(0xFFECECEE);
        t.setTextSize(20);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        root.addView(t);
        bgMode = StepsWidget.bg(this, id);
        build(root, d, pad);
        setContentView(sv);
    }

    private void build(LinearLayout root, float d, int pad) {
        while (root.getChildCount() > 1) root.removeViewAt(1);
        // фон: тёмный / полупрозрачный / прозрачный
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        for (int b = 0; b < WidgetArt.BGS.length; b++) {
            final int mode = b;
            TextView o = new TextView(this);
            o.setText(WidgetArt.BGS[b]);
            o.setGravity(android.view.Gravity.CENTER);
            o.setTextSize(13);
            o.setTextColor(b == bgMode ? 0xFFFFFFFF : 0xFFB0AEB8);
            o.setPadding(0, (int) (9 * d), 0, (int) (9 * d));
            GradientDrawable og = new GradientDrawable();
            og.setCornerRadius(12 * d);
            og.setColor(b == bgMode ? 0xFF650E15 : 0xFF17171B);
            og.setStroke((int) d, b == bgMode ? 0xFFE3262E : 0xFF2A2A30);
            o.setBackground(og);
            o.setOnClickListener(v -> { bgMode = mode; build(root, d, pad); });
            LinearLayout.LayoutParams lo = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (b > 0) lo.leftMargin = (int) (6 * d);
            seg.addView(o, lo);
        }
        LinearLayout.LayoutParams lseg = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lseg.topMargin = (int) (12 * d);
        root.addView(seg, lseg);
        String cur = StepsWidget.style(this, id);
        int steps = Math.max(StepStore.account(this), 6240), goal = StepStore.goal(this);
        int[] week = StepStore.week(this);
        int streak = Math.max(StepStore.streak(this), 3);
        for (int i = 0; i < WidgetArt.STYLES.length; i++) {
            final String st = WidgetArt.STYLES[i];
            boolean wide = "strip".equals(st);
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable g = new GradientDrawable();
            if (bgMode == 0) g.setColor(0xFF17171B);
            else { g.setColors(new int[]{0xFF3B5A7A, 0xFF7A4A5C, 0xFFB07A4A}); g.setOrientation(GradientDrawable.Orientation.TL_BR); }   // «обои», чтобы было видно прозрачность
            g.setCornerRadius(18 * d);
            g.setStroke((int) (st.equals(cur) ? 2 * d : d), st.equals(cur) ? 0xFFE3262E : 0xFF2A2A30);
            item.setBackground(g);
            item.setPadding(pad / 2 + 4, pad / 2 + 4, pad / 2 + 4, pad / 2 + 4);
            ImageView iv = new ImageView(this);
            int w = (int) ((wide ? 280 : 150) * d), h = (int) ((wide ? 80 : 150) * d);
            iv.setImageBitmap(WidgetArt.draw(this, st, w, h, steps, goal, week, bgMode, streak));
            LinearLayout.LayoutParams lpi = new LinearLayout.LayoutParams(w, h);
            lpi.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            item.addView(iv, lpi);
            TextView n = new TextView(this);
            n.setText(WidgetArt.NAMES[i] + (wide ? " · растяните виджет в ширину" : ""));
            n.setTextColor(0xFFECECEE);
            n.setTextSize(14);
            n.setPadding(0, (int) (8 * d), 0, 0);
            item.addView(n);
            item.setOnClickListener(v -> choose(st));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = (int) (12 * d);
            root.addView(item, lp);
        }
    }

    private void choose(String st) {
        StepStore.prefs(this).edit().putString("wstyle_" + id, st).putInt("wbg_" + id, bgMode).apply();
        StepsWidget.update(this, AppWidgetManager.getInstance(this), id);
        setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
        finish();
    }
}
