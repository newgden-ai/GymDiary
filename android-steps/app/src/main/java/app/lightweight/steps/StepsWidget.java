package app.lightweight.steps;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Виджет на рабочий стол: шаги за сегодня и полоса до цели. */
public class StepsWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { updateAll(c); }

    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, StepsWidget.class));
        if (ids == null || ids.length == 0) return;
        int steps = StepStore.effective(c), goal = Math.max(1, StepStore.goal(c));
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_steps);
        v.setTextViewText(R.id.w_steps, StepStore.fmt(steps));
        v.setTextViewText(R.id.w_goal, steps >= goal ? "цель выполнена" : "из " + StepStore.fmt(goal));
        v.setTextViewText(R.id.w_label, "шаги сегодня");
        v.setProgressBar(R.id.w_bar, 100, Math.min(100, steps * 100 / goal), false);
        PendingIntent pi = PendingIntent.getActivity(c, 1, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        v.setOnClickPendingIntent(R.id.w_root, pi);
        m.updateAppWidget(ids, v);
    }
}
