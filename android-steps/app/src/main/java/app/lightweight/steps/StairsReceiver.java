package app.lightweight.steps;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Кнопки уведомления «Подъём по лестнице»: «Сохранить» — отправить этажи за сегодня в дневник, «Не сейчас» — убрать. */
public class StairsReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(StepService.NID_STAIRS);
        if (!"save".equals(i.getStringExtra("a"))) { StepStore.prefs(c).edit().putLong("stairsMuteTill", System.currentTimeMillis() + 3 * 3600_000L).apply(); return; }
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                String token = StepStore.token(app);
                int floors = StepStore.floorsToday(app);
                if (!token.isEmpty() && floors > 0 && Sender.stairs(token, StepStore.today(), floors) == 200)
                    StepStore.prefs(app).edit().putInt("floorsSaved", floors).putString("floorsSavedDay", StepStore.today()).apply();
            } finally { pr.finish(); }
        }).start();
    }
}
