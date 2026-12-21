package app.lightweight.steps;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * update41: одно приложение «Light Weight». Внутри — то же приложение, что в Telegram (сайт на GitHub Pages, работает и без сети),
 * плюс шагомер, виджеты, лестница и пульс — через мост LWNative (только для нашего адреса).
 */
public class MainActivity extends Activity {
    static final String HOST = "newgden-ai.github.io";
    static final String HOME = "https://" + HOST + "/GymDiary/";
    static final int REQ_STEPS = 11, REQ_CAMERA = 12, REQ_FILE = 13;

    WebView web;
    final ExecutorService bg = Executors.newSingleThreadExecutor();
    private ValueCallback<Uri[]> fileCb;
    private PermissionRequest camReq;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#0B0C10"));
        getWindow().setNavigationBarColor(Color.parseColor("#0B0C10"));
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0B0C10"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0B0C10"));
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Android 15 рисует под системными полосами — отступаем на их высоту (и на клавиатуру)
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets s = ins.getInsets(WindowInsets.Type.systemBars()), k = ins.getInsets(WindowInsets.Type.ime());
                top = s.top; bottom = Math.max(s.bottom, k.bottom);
            } else { top = ins.getSystemWindowInsetTop(); bottom = ins.getSystemWindowInsetBottom(); }
            v.setPadding(0, top, 0, bottom);
            return ins;
        });
        setContentView(root);

        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);   // звуки таймера отдыха
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setUserAgentString(ws.getUserAgentString() + " LightWeightApp/" + Updater.localCode(this));
        web.addJavascriptInterface(new LWBridge(this), "LWNative");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("https".equals(u.getScheme()) && HOST.equals(u.getHost()) && String.valueOf(u.getPath()).startsWith("/GymDiary")) return false;
                // всё остальное (Telegram для входа, ссылки, оплата) — в своих приложениях, не внутри
                try { startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {}
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try { startActivityForResult(p.createIntent(), REQ_FILE); } catch (Exception e) { fileCb = null; return false; }
                return true;
            }
            @Override public void onPermissionRequest(PermissionRequest req) {   // камера для штрихкода — только нашему сайту
                runOnUiThread(() -> {
                    if (req.getOrigin() == null || !HOST.equals(req.getOrigin().getHost())) { req.deny(); return; }
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { req.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE}); return; }
                    camReq = req;
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
                });
            }
        });
        if (b != null) web.restoreState(b);
        else web.loadUrl(startUrl(getIntent()));
        bg.execute(() -> Updater.check(this, false));
        if (StepStore.prefs(this).getBoolean("enabled", false)) { StepService.start(this); StepJob.schedule(this); new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::askBgOnce, 2500); }   // служба могла быть остановлена системой
    }

    private String startUrl(Intent i) {
        String open = i == null ? null : i.getStringExtra("open");
        return HOME + "?app=android" + (open != null && open.matches("[a-z]{1,12}") ? "&open=" + open : "");
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        String open = i.getStringExtra("open");
        if (open != null && open.matches("[a-z]{1,12}")) web.evaluateJavascript("window.lwOpen && lwOpen('" + open + "')", null);
        if (i.getBooleanExtra("update", false)) bg.execute(() -> Updater.install(this));
    }

    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }

    @Override public void onBackPressed() {
        // «Назад» — как в приложении: закрыть окно / вернуться на экран выше; на главном — свернуть
        web.evaluateJavascript("(window.lwBack && lwBack()) ? 1 : 0", v -> { if (!"1".equals(v)) moveTaskToBack(true); });
    }

    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        web.evaluateJavascript("window.lwResume && lwResume()", null);
        if (getIntent() != null && getIntent().getBooleanExtra("update", false)) { getIntent().removeExtra("update"); bg.execute(() -> Updater.install(this)); }
    }
    @Override protected void onPause() { web.onPause(); super.onPause(); }

    /** Разрешения для шагомера (физическая активность, уведомления) → запуск подсчёта; итог — в приложение. */
    void enableSteps() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.ACTIVITY_RECOGNITION);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) { requestPermissions(need.toArray(new String[0]), REQ_STEPS); return; }
        StepStore.prefs(this).edit().putBoolean("enabled", true).apply();
        StepService.start(this); StepJob.schedule(this); askBgOnce();
        web.evaluateJavascript("window.lwStepsChanged && lwStepsChanged()", null);
    }

    /** Один раз после включения шагов — системное окно «работать в фоне без ограничений батареи». */
    void askBgOnce() {
        if (StepStore.prefs(this).getBoolean("bgAsked", false) || Background.exempt(this)) return;
        StepStore.prefs(this).edit().putBoolean("bgAsked", true).apply();
        Background.askExempt(this);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_CAMERA) {
            PermissionRequest r = camReq; camReq = null;
            if (r != null) { if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) r.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE}); else r.deny(); }
            return;
        }
        if (code == REQ_STEPS) {
            if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Без разрешения «Физическая активность» телефон не отдаёт шаги", Toast.LENGTH_LONG).show();
                web.evaluateJavascript("window.lwStepsChanged && lwStepsChanged()", null);
                return;
            }
            StepStore.prefs(this).edit().putBoolean("enabled", true).apply();
            StepService.start(this); StepJob.schedule(this); askBgOnce();
            web.evaluateJavascript("window.lwStepsChanged && lwStepsChanged()", null);
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_FILE && fileCb != null) { fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data)); fileCb = null; }
    }

    @Override protected void onDestroy() { bg.shutdown(); super.onDestroy(); }
}
