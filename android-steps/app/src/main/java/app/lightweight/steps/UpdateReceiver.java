package app.lightweight.steps;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Ответ установщика Android: нужно подтверждение — показываем системное окно «Обновить» (или уведомление, если приложение в фоне). */
public class UpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { c.startActivity(confirm); return; } catch (Exception ignored) {}
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm == null) return;
            nm.createNotificationChannel(new NotificationChannel(Updater.CH, "Обновления приложения", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent pi = PendingIntent.getActivity(c, 4, confirm, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            nm.notify(Updater.NID, new Notification.Builder(c, Updater.CH).setSmallIcon(R.drawable.ic_stat_lw)
                    .setContentTitle("Обновление Light Weight Steps готово").setContentText("Нажмите «Обновить»")
                    .setAutoCancel(true).setContentIntent(pi).build());
        } else if (st == PackageInstaller.STATUS_SUCCESS) {
            StepStore.prefs(c).edit().remove("updAvail").apply();
        } else {
            StepStore.setStatus(c, "Обновление не установилось — повторим позже");
        }
    }
}
