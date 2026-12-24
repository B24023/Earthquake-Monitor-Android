package jp.earthquakemonitor.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowInsets;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;

public final class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String HOME = "https://" + HOST + "/";
    private static final String API = "/api/earthquakes";
    private static final String ADVISORY_FOLLOWUP = "/api/advisory-followup/";
    private static final String TSUNAMI = "/api/tsunami/";
    private static final String NEWS = "/api/earthquake-news/";
    private static final String P2P_HOST = "api.p2pquake.net";
    private static final String NOTIFICATION_SETTINGS = "/settings/notifications";
    private static final String REGION_SETTINGS = "/settings/tsunami-region";
    private static final String JMA_TSUNAMI = "https://www.jma.go.jp/bosai/map.html?contents=tsunami";
    private static final int NOTIFICATION_PERMISSION = 41;
    private static final String INTRO_SEEN = "notification_intro_seen";
    private static final int BACKGROUND = Color.rgb(240, 244, 242);

    private final QuakeFeed feed = new QuakeFeed();
    private final Handler updateHandler = new Handler(Looper.getMainLooper());
    private final Runnable updatePoll = this::checkForUpdates;
    private FrameLayout content;
    private WebView webView;
    private LinearLayout monitor;
    private Button tsunamiBanner;
    private TsunamiAlerts tsunamiAlerts;
    private TsunamiRegionDialog regionSettings;
    private TsunamiAlertView tsunamiPanel;
    private TsunamiBulletins.Alert drawnAlert;
    private boolean drawnStale;
    private TsunamiAlerts.State tsunamiState;
    private String acknowledgedTsunami;
    private boolean tsunamiPreview;
    private boolean openTsunami;
    private Runnable pendingNotificationAction;
    private AlertDialog welcomeDialog;
    private AlertDialog notificationSettings;
    private AlertDialog previewChoices;
    private boolean resumed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        content = new FrameLayout(this);
        content.setBackgroundColor(BACKGROUND);
        if (Build.VERSION.SDK_INT >= 30) {
            if (Build.VERSION.SDK_INT < 35) {
                getWindow().setDecorFitsSystemWindows(false);
            }
            content.setOnApplyWindowInsetsListener((view, windowInsets) -> {
                int types = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime();
                android.graphics.Insets padding = windowInsets.getInsets(types);
                view.setPadding(padding.left, padding.top, padding.right, padding.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        webView = new WebView(this);
        webView.setBackgroundColor(BACKGROUND);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.setWebViewClient(new MonitorClient());

        tsunamiAlerts = TsunamiAlerts.get(this);
        openTsunami = TsunamiAlerts.OPEN.equals(getIntent().getAction());
        monitor = new LinearLayout(this);
        monitor.setOrientation(LinearLayout.VERTICAL);
        tsunamiBanner = new Button(this);
        tsunamiBanner.setAllCaps(false);
        tsunamiBanner.setTextSize(16);
        tsunamiBanner.setVisibility(View.GONE);
        tsunamiBanner.setOnClickListener(view -> {
            openTsunami = true;
            showTsunamiState(tsunamiAlerts.state());
        });
        monitor.addView(tsunamiBanner, new LinearLayout.LayoutParams(-1, -2));
        monitor.addView(webView, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(monitor, new FrameLayout.LayoutParams(-1, -1));
        setContentView(content);
        webView.loadUrl(openTsunami ? HOME + "#tsunami" : HOME);
    }

    @Override
    protected void onResume() {
        super.onResume();
        PushClient.sync(this);
        WarningMonitoringService.setScreenVisible(true);
        resumed = true;
        AppUpdates.setForeground(true);
        tsunamiAlerts.watch(this::showTsunamiState);
        webView.onResume();
        webView.resumeTimers();
        webView.evaluateJavascript("window.dispatchEvent(new Event('quake-monitor-resume'));", null);
        if (introSeen() || tsunamiPanel != null) {
            resumeUpdateChecks();
        } else {
            showWelcome();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        AppUpdates.setForeground(false);
        tsunamiAlerts.watch(null);
        updateHandler.removeCallbacks(updatePoll);
        WarningMonitoringService.setScreenVisible(false);
        webView.evaluateJavascript("window.dispatchEvent(new Event('quake-monitor-suspend'));", null);
        webView.pauseTimers();
        webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (regionSettings != null && regionSettings.isShowing()) regionSettings.dismiss();
        monitor.removeView(webView);
        webView.destroy();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!TsunamiAlerts.OPEN.equals(intent.getAction())) return;
        openTsunami = true;
        webView.evaluateJavascript("window.location.hash = '#tsunami';", null);
        if (resumed) showTsunamiState(tsunamiAlerts.state());
    }

    @Override
    public void onBackPressed() {
        if (tsunamiPanel != null) closeTsunamiPanel();
        else super.onBackPressed();
    }

    private void showTsunamiState(TsunamiAlerts.State state) {
        boolean hadAlert = tsunamiState != null && tsunamiState.alert != null;
        tsunamiState = state;
        if (regionSettings != null && regionSettings.isShowing()) regionSettings.update(state);
        TsunamiBulletins.Alert alert = state.alert;
        if (alert == null) {
            acknowledgedTsunami = null;
            tsunamiBanner.setVisibility(View.GONE);
            if (!tsunamiPreview) removeTsunamiPanel();
            if (state.region == null || (state.checked && !state.stale)) openTsunami = false;
            if (hadAlert) resumeUpdateChecks();
            return;
        }

        tsunamiBanner.setText(alert.level.label + " · " + state.region.name + (state.stale ? "（前回取得）" : ""));
        tsunamiBanner.setTextColor(TsunamiAlertView.ink(alert.level));
        tsunamiBanner.setBackgroundTintList(android.content.res.ColorStateList.valueOf(TsunamiAlertView.color(alert.level)));
        tsunamiBanner.setVisibility(View.VISIBLE);
        boolean acknowledged = alert.key(state.region.code).equals(acknowledgedTsunami);
        if (!acknowledged || openTsunami || (tsunamiPanel != null && !tsunamiPreview)) {
            openTsunami = false;
            if (tsunamiPanel != null && !tsunamiPreview && drawnAlert == alert && drawnStale == state.stale) return;
            if (regionSettings != null && regionSettings.isShowing()) regionSettings.dismiss();
            if (welcomeDialog != null) welcomeDialog.dismiss();
            if (notificationSettings != null && notificationSettings.isShowing()) notificationSettings.dismiss();
            if (previewChoices != null && previewChoices.isShowing()) previewChoices.dismiss();
            drawTsunamiPanel(state.region.name, alert, state.stale, false);
        }
    }

    private void drawTsunamiPanel(String region, TsunamiBulletins.Alert alert, boolean stale, boolean demo) {
        removeTsunamiPanel();
        tsunamiPreview = demo;
        drawnAlert = alert;
        drawnStale = stale;
        tsunamiPanel = new TsunamiAlertView(this, region, alert, stale, demo, this::closeTsunamiPanel,
                () -> openJmaPage(JMA_TSUNAMI));
        monitor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        content.addView(tsunamiPanel, new FrameLayout.LayoutParams(-1, -1));
        tsunamiPanel.setFocusableInTouchMode(true);
        tsunamiPanel.requestFocus();
        if (!demo) tsunamiPanel.announceForAccessibility(region + " " + alert.level.label + " " + alert.level.action);
    }

    private void removeTsunamiPanel() {
        if (tsunamiPanel == null) return;
        content.removeView(tsunamiPanel);
        tsunamiPanel = null;
        tsunamiPreview = false;
        drawnAlert = null;
        monitor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    private void closeTsunamiPanel() {
        if (!tsunamiPreview && tsunamiState != null && tsunamiState.alert != null) {
            acknowledgedTsunami = tsunamiState.alert.key(tsunamiState.region.code);
        }
        boolean wasPreview = tsunamiPreview;
        removeTsunamiPanel();
        if (wasPreview) resumeUpdateChecks();
    }

    private void showRegionSettings() {
        if (regionSettings != null && regionSettings.isShowing()) return;
        regionSettings = new TsunamiRegionDialog(this, tsunamiAlerts, this::showTsunamiPreview,
                () -> openJmaPage(TsunamiRegions.LOOKUP), this::showNotificationSettings);
        regionSettings.show();
    }

    private void showTsunamiPreview() {
        if (tsunamiAlerts.state().alert != null) {
            openTsunami = true;
            showTsunamiState(tsunamiAlerts.state());
            return;
        }
        TsunamiBulletins.Level[] levels = TsunamiBulletins.Level.values();
        String[] labels = {levels[0].label, levels[1].label, levels[2].label};
        previewChoices = new AlertDialog.Builder(this).setTitle("津波警告の表示テスト")
                .setItems(labels, (dialog, position) -> {
                    if (tsunamiAlerts.state().alert != null) {
                        showTsunamiState(tsunamiAlerts.state());
                        return;
                    }
                    TsunamiRegions.Region region = tsunamiAlerts.region();
                    String[] heights = {"1 m", "3 m", "巨大"};
                    drawTsunamiPanel(region == null ? "予報区の表示例" : region.name,
                            new TsunamiBulletins.Alert(levels[position], "preview", Instant.now(),
                                    heights[position], "ただちに津波来襲と予測"), false, true);
                })
                .setNegativeButton("閉じる", null).show();
    }

    private void openJmaPage(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException failure) {
            Toast.makeText(this, "ブラウザを起動できません。", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean introSeen() {
        return getPreferences(MODE_PRIVATE).getBoolean(INTRO_SEEN, false);
    }

    private void showWelcome() {
        if (welcomeDialog != null) return;
        welcomeDialog = new AlertDialog.Builder(this)
                .setTitle("地震観測モニタへようこそ")
                .setMessage("気象庁が発表した地震情報と観測震度を地図で確認できます。\n\n"
                        + "通知を許可すると、新しい APK の案内を受け取れます。"
                            + "画面下部の「地域登録」で津波警報・注意報を受け取る地域を選べます。"
                            + "アプリを閉じた後も受け取るには、画面下部の「通知設定」でバックグラウンド受信を開始してください。")
                .setPositiveButton("通知を許可", (dialog, button) -> finishWelcome(true))
                .setNegativeButton("後で", (dialog, button) -> finishWelcome(false))
                .setCancelable(false)
                .create();
        welcomeDialog.setOnDismissListener(dialog -> {
            welcomeDialog = null;
            resumeUpdateChecks();
        });
        welcomeDialog.show();
    }

    private void finishWelcome(boolean allow) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(INTRO_SEEN, true).apply();
        if (allow) enableUpdateNotices();
    }

    private void enableUpdateNotices() {
        withNotificationPermission(() -> AppUpdates.setBackgroundNotices(this, true));
    }

    private boolean canCheckForUpdates() {
        return resumed && introSeen() && welcomeDialog == null && pendingNotificationAction == null
                && tsunamiPanel == null && (tsunamiState == null || tsunamiState.alert == null)
                && !isFinishing() && !isDestroyed();
    }

    private void resumeUpdateChecks() {
        updateHandler.removeCallbacks(updatePoll);
        if (canCheckForUpdates()) {
            UpdateCheckService.syncSchedule(this);
            checkForUpdates();
        }
    }

    private void checkForUpdates() {
        if (!canCheckForUpdates()) return;
        AppUpdates.check(this, this::offerUpdate);
        updateHandler.postDelayed(updatePoll, AppUpdates.CHECK_INTERVAL_MS);
    }

    private void offerUpdate(ReleaseUpdate update) {
        if (!AppUpdates.needsOffer(this, update) || tsunamiPanel != null
                || (tsunamiState != null && tsunamiState.alert != null)) return;
        if (!canCheckForUpdates()) {
            if (!PushClient.available(this)) AppUpdates.notifyInBackground(this, update);
            return;
        }

        // Keep the alert visible while the user is reading a warning or an app dialog.
        webView.evaluateJavascript(
                "document.querySelector('#recent-earthquake[open], #tsunami-page:not([hidden])[data-alert]') === null",
                clear -> {
                    if (!canCheckForUpdates()) {
                        if (!PushClient.available(this)) AppUpdates.notifyInBackground(this, update);
                    } else if ("true".equals(clear) && hasWindowFocus()) {
                        AppUpdates.openDownload(this, update);
                    } else {
                        updateHandler.removeCallbacks(updatePoll);
                        updateHandler.postDelayed(updatePoll, 15_000);
                    }
                });
    }

    private void showNotificationSettings() {
        boolean running = PushClient.available(this) ? PushClient.warnings(this) : WarningMonitoringService.isRunning();
        boolean updateNotices = AppUpdates.backgroundNoticesEnabled(this);
        String[] actions = {
            running ? "バックグラウンド受信を停止" : "バックグラウンド受信を開始",
            "デモ通知を表示",
            updateNotices ? "アップデート通知をオフにする" : "アップデート通知を有効にする",
            "Android の通知設定"
        };
        notificationSettings = new AlertDialog.Builder(this)
                .setTitle("地震速報・津波の通知")
                .setItems(actions, (dialog, position) -> {
                    if (position == 0 && running) {
                        if (PushClient.available(this)) PushClient.setWarnings(this, false);
                        else WarningMonitoringService.stop(this);
                    } else if (position == 0) {
                        withNotificationPermission(this::startWarningMonitor);
                    } else if (position == 1) {
                        withNotificationPermission(() -> EarthquakeNotifications.showDemo(this));
                    } else if (position == 2 && updateNotices) {
                        AppUpdates.setBackgroundNotices(this, false);
                    } else if (position == 2) {
                        enableUpdateNotices();
                    } else {
                        openSystemNotificationSettings();
                    }
                })
                .setNegativeButton("閉じる", null)
                .show();
    }

    private void startWarningMonitor() {
        if (PushClient.available(this)) {
            PushClient.setWarnings(this, true);
            return;
        }
        if (!EarthquakeNotifications.canMonitor(this)) {
            Toast.makeText(this, "監視状態と、地震速報または登録地域の津波通知を許可してください。", Toast.LENGTH_LONG).show();
            openSystemNotificationSettings();
            return;
        }
        WarningMonitoringService.start(this);
    }

    private void withNotificationPermission(Runnable action) {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotificationAction = action;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
        } else if (!getSystemService(NotificationManager.class).areNotificationsEnabled()) {
            openSystemNotificationSettings();
        } else {
            action.run();
        }
    }

    private void openSystemNotificationSettings() {
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != NOTIFICATION_PERMISSION) return;
        Runnable action = pendingNotificationAction;
        pendingNotificationAction = null;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (action != null) action.run();
        } else {
            Toast.makeText(this, "通知を受け取るには Android の設定で通知を許可してください。", Toast.LENGTH_LONG).show();
        }
        resumeUpdateChecks();
    }

    private final class MonitorClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (isAppOrigin(uri)) {
                if (request.isForMainFrame() && request.hasGesture() && REGION_SETTINGS.equals(uri.getPath())) {
                    showRegionSettings();
                    return true;
                }
                if (request.isForMainFrame() && request.hasGesture() && NOTIFICATION_SETTINGS.equals(uri.getPath())) {
                    showNotificationSettings();
                    return true;
                }
                return !"/".equals(uri.getPath());
            }

            String host = uri.getHost();
            if (request.isForMainFrame() && request.hasGesture() && "https".equals(uri.getScheme())
                    && ("www.jma.go.jp".equals(host) || "www.naturalearthdata.com".equals(host)
                        || "www.p2pquake.net".equals(host) || isNewsSource(uri))) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (ActivityNotFoundException error) {
                    Toast.makeText(MainActivity.this, "ブラウザを起動できません。", Toast.LENGTH_SHORT).show();
                }
            }
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (!"GET".equals(request.getMethod())) {
                return response(403, "Forbidden", "");
            }
            if (!isAppOrigin(uri)) {
                return !request.isForMainFrame() && isP2pEndpoint(uri) ? null : response(403, "Forbidden", "");
            }

            String path = uri.getPath() == null ? "" : uri.getPath();
            switch (path) {
                case "/":
                    return asset("index.html", "text/html");
                case "/assets/monitor.css":
                    return asset("assets/monitor.css", "text/css");
                case "/assets/monitor.js":
                    return asset("assets/monitor.js", "text/javascript");
                case "/assets/realtime.js":
                    return asset("assets/realtime.js", "text/javascript");
                case "/assets/tsunami.js":
                    return asset("assets/tsunami.js", "text/javascript");
                case "/assets/earthquake-news.js":
                    return asset("assets/earthquake-news.js", "text/javascript");
                case "/assets/weather.css":
                    return asset("assets/weather.css", "text/css");
                case "/assets/weather.js":
                    return asset("assets/weather.js", "text/javascript");
                case "/assets/land.json":
                    return asset("assets/land.json", "application/json");
                default:
                    if (path.equals(API) || path.startsWith(API + "/") || (uri.getEncodedQuery() == null
                            && (path.startsWith(ADVISORY_FOLLOWUP) || path.startsWith(TSUNAMI) || path.startsWith(NEWS) || "/api/weather".equals(path)))) {
                        return api(path);
                    }
                    return response(404, "Not Found", "");
            }
        }
    }

    private static boolean isAppOrigin(Uri uri) {
        return "https".equals(uri.getScheme()) && HOST.equals(uri.getEncodedAuthority());
    }

    private static boolean isNewsSource(Uri uri) {
        String path = uri.getPath();
        return path != null && (("www.data.jma.go.jp".equals(uri.getEncodedAuthority())
                && (path.startsWith("/developer/xml/data/") || path.startsWith("/eew/data/nc/fc_hist/")))
                || ("xml.kishou.go.jp".equals(uri.getEncodedAuthority()) && "/xmlpull.html".equals(path)));
    }

    private static boolean isP2pEndpoint(Uri uri) {
        return P2P_HOST.equals(uri.getEncodedAuthority())
                && (("https".equals(uri.getScheme()) && "/v2/history".equals(uri.getPath()))
                    || ("wss".equals(uri.getScheme()) && "/v2/ws".equals(uri.getPath())));
    }

    private WebResourceResponse asset(String path, String mimeType) {
        try {
            return new WebResourceResponse(mimeType, "UTF-8", getAssets().open(path));
        } catch (IOException error) {
            Log.e("QuakeMonitor", "Unable to open asset " + path, error);
            return response(500, "Internal Server Error", "");
        }
    }

    private WebResourceResponse api(String path) {
        boolean catalog = path.equals(API);
        try {
            if ("/api/weather".equals(path)) {
                byte[] data = EarthquakeNewsFeed.read("weather");
                return data == null ? response(502, "Bad Gateway", "{}")
                        : new WebResourceResponse("application/json", "UTF-8", 200, "OK",
                                Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(data));
            }
            if (path.startsWith(NEWS)) {
                byte[] data = EarthquakeNewsFeed.read(path.substring(NEWS.length()));
                return data == null ? response(404, "Not Found", "{}")
                        : new WebResourceResponse("text/plain", "UTF-8", 200, "OK",
                                Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(data));
            }
            if (path.startsWith(TSUNAMI)) {
                String data = QuakeFeed.tsunami(path.substring(TSUNAMI.length()));
                return data == null ? response(404, "Not Found", "{}") : response(200, "OK", data);
            }
            JSONObject data;
            if (path.startsWith(ADVISORY_FOLLOWUP)) {
                data = feed.advisoryFollowup(path.substring(ADVISORY_FOLLOWUP.length()));
            } else {
                data = catalog ? feed.catalog() : feed.detail(path.substring(API.length() + 1));
            }
            return data == null ? response(404, "Not Found", "{}") : response(200, "OK", data.toString());
        } catch (IOException | JSONException error) {
            Log.w("QuakeMonitor", "JMA feed unavailable", error);
            return catalog ? response(503, "Service Unavailable", "{}") : response(502, "Bad Gateway", "{}");
        }
    }

    private static WebResourceResponse response(int status, String reason, String body) {
        return new WebResourceResponse("application/json", "UTF-8", status, reason,
                Collections.singletonMap("Cache-Control", "no-store"),
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }
}
