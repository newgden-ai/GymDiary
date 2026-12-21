package app.lightweight.steps;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/** Работа в фоне: исключение из экономии батареи (одно системное окно) и автозапуск у Xiaomi/Huawei/Honor/Oppo/Vivo/Samsung. */
final class Background {
    private Background() {}

    static boolean exempt(Context c) {
        try { PowerManager pm = c.getSystemService(PowerManager.class); return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()); }
        catch (Exception e) { return false; }
    }

    /** Системное окно «Разрешить приложению работать в фоне?» — один раз. Шагомер почти не тратит батарею: датчик считает сам, мы читаем его пачками. */
    static void askExempt(Activity a) {
        if (exempt(a)) return;
        try { a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + a.getPackageName()))); }
        catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e2) { openApp(a); }
        }
    }

    static String oem() { return Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(); }

    /** Есть ли у производителя отдельный «автозапуск», который глушит фон даже без экономии батареи. */
    static boolean hasAutostart() {
        String m = oem();
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") || m.contains("huawei") || m.contains("honor")
            || m.contains("oppo") || m.contains("realme") || m.contains("oneplus") || m.contains("vivo") || m.contains("iqoo") || m.contains("meizu") || m.contains("asus");
    }

    private static final String[][] AUTOSTART = {
        {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
        {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
        {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
        {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
        {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
        {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"},
        {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
        {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
        {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
        {"com.meizu.safe", "com.meizu.safe.security.SHOW_APPSEC"},
        {"com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"},
    };

    static void openAutostart(Activity a) {
        for (String[] c : AUTOSTART) {
            try { a.startActivity(new Intent().setComponent(new ComponentName(c[0], c[1])).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; }
            catch (Exception ignored) { }
        }
        openApp(a);
    }

    static void openApp(Activity a) {
        try { a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName()))); } catch (Exception ignored) { }
    }
}
