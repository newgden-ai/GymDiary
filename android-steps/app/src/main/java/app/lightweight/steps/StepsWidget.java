package app.lightweight.steps;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.RemoteViews;

/** Виджет на рабочий стол. Оформление выбирается в настройках самого виджета (долгое нажатие → «Настроить»). */
public class StepsWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { for (int id : ids) update(c, m, id); keepAlive(c); }
    @Override public void onEnabled(Context c) { keepAlive(c); }
    /** Виджет на рабочем столе — значит, шаги должны считаться всегда: поднимаем службу и страховочную задачу. */
    static void keepAlive(Context c) {
        if (!StepStore.prefs(c).getBoolean("enabled", false)) return;
        StepService.start(c); StepJob.schedule(c);
    }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) { update(c, m, id); }

    @Override public void onDeleted(Context c, int[] ids) {
        android.content.SharedPreferences.Editor e = StepStore.prefs(c).edit();
        for (int id : ids) e.remove("wstyle_" + id).remove("wbg_" + id);
        e.apply();
    }

    static String style(Context c, int id) { return StepStore.prefs(c).getString("wstyle_" + id, "ring"); }
    static int bg(Context c, int id) { return StepStore.prefs(c).getInt("wbg_" + id, 0); }

    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, StepsWidget.class));
        if (ids == null) return;
        for (int id : ids) update(c, m, id);
    }

    static void update(Context c, AppWidgetManager m, int id) {
        Bundle o = m.getAppWidgetOptions(id);
        float d = c.getResources().getDisplayMetrics().density;
        String st = style(c, id);
        int wdp = o == null ? 0 : o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int hdp = o == null ? 0 : o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        if (wdp <= 0) wdp = "strip".equals(st) ? 250 : 150;
        if (hdp <= 0) hdp = "strip".equals(st) ? 70 : 150;
        // ограничиваем размер картинки: виджету хватает, а памяти и батареи меньше
        float k = Math.min(1f, 520f / Math.max(wdp * d, hdp * d));
        int w = Math.round(wdp * d * k), h = Math.round(hdp * d * k);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_img);
        v.setImageViewBitmap(R.id.w_img, WidgetArt.draw(c, st, w, h, StepStore.account(c), StepStore.goal(c), StepStore.week(c), bg(c, id), StepStore.streak(c)));
        v.setContentDescription(R.id.w_img, "Шаги сегодня: " + StepStore.account(c));
        PendingIntent pi = PendingIntent.getActivity(c, id, new Intent(c, MainActivity.class).putExtra("open", "steps"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        v.setOnClickPendingIntent(R.id.w_img, pi);
        m.updateAppWidget(id, v);
    }
}
