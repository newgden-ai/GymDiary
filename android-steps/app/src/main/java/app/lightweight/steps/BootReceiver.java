package app.lightweight.steps;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/** После перезагрузки телефона или обновления приложения подсчёт продолжается сам. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (Build.VERSION.SDK_INT >= 29 && c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return;
        if (!StepStore.prefs(c).getBoolean("enabled", false)) return;
        StepService.start(c);
        StepJob.schedule(c);
    }
}
