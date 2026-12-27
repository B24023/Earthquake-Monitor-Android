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
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
    private static final int NOTIFICATION_PERMISSION = 41;
    private static final String INTRO_SEEN = "notification_intro_seen";
    private static final int BACKGROUND = Color.rgb(240, 244, 242);

    private final QuakeFeed feed = new QuakeFeed();
    private final Handler updateHandler = new Handler(Looper.getMainLooper());
    private final Runnable updatePoll = this::checkForUpdates;
    private FrameLayout content;
    private WebView webView;
    private MonitorSettings monitorSettings;
    private Runnable pendingNotificationAction;
    private AlertDialog welcomeDialog;
    private AlertDialog notificationSettings;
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

        monitorSettings = new MonitorSettings(this);
        boolean openTsunami = TsunamiAlerts.OPEN.equals(getIntent().getAction());
        content.addView(webView, new FrameLayout.LayoutParams(-1, -1));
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
        TsunamiAlerts.get(this).setVisible(true);
        webView.onResume();
        webView.resumeTimers();
        webView.evaluateJavascript("window.dispatchEvent(new Event('quake-monitor-resume'));", null);
        if (introSeen()) {
            resumeUpdateChecks();
        } else {
            showWelcome();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        AppUpdates.setForeground(false);
        TsunamiAlerts.get(this).setVisible(false);
        updateHandler.removeCallbacks(updatePoll);
        WarningMonitoringService.setScreenVisible(false);
        webView.evaluateJavascript("window.dispatchEvent(new Event('quake-monitor-suspend'));", null);
        webView.pauseTimers();
        webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        monitorSettings.close();
        content.removeView(webView);
        webView.destroy();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!TsunamiAlerts.OPEN.equals(intent.getAction())) return;
        webView.evaluateJavascript("location.hash='#tsunami';"
                + "if (!document.getElementById('tsunami-banner').hidden) document.getElementById('tsunami-banner').click();", null);
    }

    @Override
    public void onBackPressed() {
        webView.evaluateJavascript("(() => {"
                + "const dialog = document.querySelector('dialog[open]');"
                + "if (dialog) { dialog.close(); return true; }"
                + "if (location.hash && location.hash !== '#earthquake') { location.hash = '#earthquake'; return true; }"
                + "return false; })()", handled -> {
            if (!isFinishing() && !isDestroyed() && !"true".equals(handled)) super.onBackPressed();
        });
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
        if (!AppUpdates.needsOffer(this, update)) return;
        if (!canCheckForUpdates()) {
            if (!PushClient.available(this)) AppUpdates.notifyInBackground(this, update);
            return;
        }

        // Keep the alert visible while the user is reading a warning or an app dialog.
        webView.evaluateJavascript(
                "document.querySelector('dialog[open], #tsunami-banner:not([hidden]), #tsunami-page:not([hidden])[data-alert]') === null",
                clear -> {
                    if (!canCheckForUpdates()) {
                        if (!PushClient.available(this)) AppUpdates.notifyInBackground(this, update);
                    } else if ("true".equals(clear) && hasWindowFocus()) {
                        new AlertDialog.Builder(this)
                                .setTitle("新しいバージョンがあります")
                                .setMessage("地震観測モニタ " + update.tag + " が公開されました。\n\nGitHubから最新版のAPKをダウンロードできます。")
                                .setNegativeButton("後で", null)
                                .setPositiveButton("アップデート", (dialog, which) -> AppUpdates.openDownload(this, update))
                                .show();
                    } else {
                        updateHandler.removeCallbacks(updatePoll);
                        updateHandler.postDelayed(updatePoll, 15_000);
                    }
                });
    }

    private void showNotificationSettings() {
        boolean cloud = PushClient.available(this);
        boolean running = PushClient.available(this) ? PushClient.warnings(this) : WarningMonitoringService.isRunning();
        boolean updateNotices = AppUpdates.backgroundNoticesEnabled(this);
        boolean deleting = cloud && PushClient.deletionPending(this);
        boolean recover = cloud && !deleting && PushClient.needsRecovery(this);
        java.util.List<String> actions = new java.util.ArrayList<>(java.util.Arrays.asList(
            running ? "バックグラウンド受信を停止" : "バックグラウンド受信を開始",
            "デモ通知を表示",
            updateNotices ? "アップデート通知をオフにする" : "アップデート通知を有効にする",
            "Android の通知設定"
        ));
        if (recover) actions.add("通知端末登録を復旧する");
        if (cloud) actions.add(deleting ? "通知登録データの削除を再試行" : "通知登録データを削除");
        String status = cloud ? PushClient.status(this) : running ? "バックグラウンド受信中です。" : "バックグラウンド受信は停止中です。";
        android.widget.ArrayAdapter<String> items = new android.widget.ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, actions) {
            @Override public boolean isEnabled(int index) {
                return !deleting || index >= 3;
            }

            @Override public View getView(int position, View reuse, android.view.ViewGroup parent) {
                android.widget.TextView row = (android.widget.TextView) super.getView(position, reuse, parent);
                row.setGravity(android.view.Gravity.CENTER);
                row.setTextSize(17);
                row.setTextColor(!isEnabled(position) ? Color.GRAY : cloud && position == actions.size() - 1
                        ? Color.rgb(196, 38, 44) : Color.rgb(0, 94, 184));
                return row;
            }
        };
        android.widget.TextView heading = new android.widget.TextView(this);
        heading.setText("地震速報の通知\n" + status);
        heading.setGravity(android.view.Gravity.CENTER);
        heading.setTextSize(14);
        int spacing = Math.round(16 * getResources().getDisplayMetrics().density);
        heading.setPadding(spacing, spacing, spacing, spacing);
        notificationSettings = new AlertDialog.Builder(this)
                .setCustomTitle(heading)
                .setAdapter(items, (dialog, position) -> {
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
                    } else if (position == 3) {
                        openSystemNotificationSettings();
                    } else if (recover && position == 4) {
                        new AlertDialog.Builder(this).setTitle("通知端末登録を復旧しますか？")
                                .setMessage("現在の通知設定と登録地域を保ったまま再登録します。")
                                .setNegativeButton("キャンセル", null)
                                .setPositiveButton("復旧する", (d, which) -> PushClient.sync(this)).show();
                    } else if (cloud) {
                        new AlertDialog.Builder(this).setTitle("通知登録データを削除しますか？")
                                .setMessage("この端末の地震・津波・更新通知を停止し、登録地域とFirebaseの通知登録データを削除します。")
                                .setNegativeButton("キャンセル", null)
                                .setPositiveButton("削除する", (d, which) -> {
                                    PushClient.deleteRegistration(this);
                                    webView.evaluateJavascript("window.dispatchEvent(new Event('quake-regions-cleared'))", null);
                                }).show();
                    }
                })
                .setNegativeButton("閉じる", null)
                .create();
        notificationSettings.getWindow().setGravity(android.view.Gravity.BOTTOM);
        notificationSettings.show();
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
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
            monitorSettings.close();
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            Uri page = Uri.parse(url);
            if (isAppOrigin(page) && "/".equals(page.getPath()) && page.getEncodedQuery() == null) {
                monitorSettings.connect(view, Uri.parse(HOME));
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (isAppOrigin(uri)) {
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
                case "/assets/hazard-reports.js":
                    return asset("assets/hazard-reports.js", "text/javascript");
                case "/assets/settings.js":
                    return asset("assets/settings.js", "text/javascript");
                case "/assets/tabs.js":
                    return asset("assets/tabs.js", "text/javascript");
                case "/assets/tsunami-bulletins.js":
                    return asset("assets/tsunami-bulletins.js", "text/javascript");
                case "/assets/tsunami-regions.json":
                    return asset("assets/tsunami-regions.json", "application/json");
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
                            && (path.startsWith(ADVISORY_FOLLOWUP) || path.startsWith(TSUNAMI) || path.startsWith(NEWS) || "/api/weather".equals(path)
                                || path.startsWith("/api/hazards/")))) {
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
            if ("/api/weather".equals(path) || path.startsWith("/api/hazards/")) {
                byte[] data = "/api/weather".equals(path) ? EarthquakeNewsFeed.read("weather")
                        : EarthquakeNewsFeed.hazard(path.substring("/api/hazards/".length()));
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
