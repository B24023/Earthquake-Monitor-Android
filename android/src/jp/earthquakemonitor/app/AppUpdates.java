package jp.earthquakemonitor.app;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class AppUpdates {
    static final long CHECK_INTERVAL_MS = 60 * 60_000L;
    private static final long MIN_REQUEST_INTERVAL_MS = 15 * 60_000L;
    private static final int MAX_RESPONSE_CHARS = 256_000;
    private static final int NOTIFICATION_ID = 103;
    private static final int TEST_NOTIFICATION_ID = 202;
    private static final String CHANNEL = "app_updates";
    private static final String BACKGROUND_NOTICES = "background_notices";
    private static final String CHECKED_AT = "checked_at";
    private static final String AVAILABLE_TAG = "available_tag";
    private static final String OFFERED_TAG = "offered_tag";
    private static final String RELEASE_API = "https://api.github.com/repos/" + ReleaseUpdate.REPOSITORY + "/releases/latest";
    private static final Executor NETWORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean foreground;

    private AppUpdates() {}

    static void setForeground(boolean visible) {
        foreground = visible;
    }

    static boolean backgroundNoticesEnabled(Context context) {
        return preferences(context).getBoolean(BACKGROUND_NOTICES, false)
                && context.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    static void setBackgroundNotices(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(BACKGROUND_NOTICES, enabled).apply();
        UpdateCheckService.syncSchedule(context);
        PushClient.sync(context);
        if (!enabled) {
            NotificationManager notifications = context.getSystemService(NotificationManager.class);
            notifications.cancel(NOTIFICATION_ID);
            notifications.cancel(TEST_NOTIFICATION_ID);
        }
    }

    static void check(Context context, Consumer<ReleaseUpdate> callback) {
        Context app = context.getApplicationContext();
        NETWORK.execute(() -> {
            ReleaseUpdate update = latestUpdate(app);
            MAIN.post(() -> callback.accept(update));
        });
    }

    static boolean needsOffer(Context context, ReleaseUpdate update) {
        return update != null && !update.tag.equals(preferences(context).getString(OFFERED_TAG, null));
    }

    static void openDownload(Activity activity, ReleaseUpdate update) {
        if (!needsOffer(activity, update)) return;
        try {
            activity.startActivity(browserIntent(activity, update));
            rememberOffer(activity, update);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(activity, "APK を開けるブラウザが見つかりません。", Toast.LENGTH_LONG).show();
        }
    }

    static void notifyInBackground(Context context, ReleaseUpdate update) {
        notifyUpdate(context, update, false);
    }

    static void notifyUpdate(Context context, ReleaseUpdate update, boolean test) {
        if (update == null || !backgroundNoticesEnabled(context)) return;
        if (!test && (foreground || !needsOffer(context, update))) return;

        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "アプリのアップデート", NotificationManager.IMPORTANCE_DEFAULT));
        if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) return;

        int id = test ? TEST_NOTIFICATION_ID : NOTIFICATION_ID;
        String title = test ? "【テスト】地震観測モニタのアップデート" : "地震観測モニタのアップデート";
        PendingIntent download = PendingIntent.getActivity(context, id, browserIntent(context, update),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(update.tag + " の APK をブラウザでダウンロードできます。")
                .setContentIntent(download)
                .setAutoCancel(true)
                .build();
        manager.notify(id, notification);
        if (!test) rememberOffer(context, update);
    }

    private static Intent browserIntent(Context context, ReleaseUpdate update) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        // Resolve a generic HTTPS URL so repository-specific app links do not take the download.
        Intent generic = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo browser = context.getPackageManager().resolveActivity(generic, PackageManager.MATCH_DEFAULT_ONLY);
        if (browser != null && browser.activityInfo != null) {
            String browserPackage = browser.activityInfo.packageName;
            for (ResolveInfo candidate : context.getPackageManager().queryIntentActivities(generic, PackageManager.MATCH_DEFAULT_ONLY)) {
                if (browserPackage.equals(candidate.activityInfo.packageName)) {
                    return intent.setPackage(browserPackage);
                }
            }
        }
        intent.setSelector(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER));
        return intent;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("app_updates", Context.MODE_PRIVATE);
    }

    private static void rememberOffer(Context context, ReleaseUpdate update) {
        preferences(context).edit().putString(OFFERED_TAG, update.tag).apply();
    }

    private static ReleaseUpdate latestUpdate(Context context) {
        try {
            String installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            SharedPreferences store = preferences(context);
            long now = System.currentTimeMillis();
            long lastCheck = store.getLong(CHECKED_AT, 0);
            if (now >= lastCheck && now - lastCheck < MIN_REQUEST_INTERVAL_MS) {
                return ReleaseUpdate.forTag(store.getString(AVAILABLE_TAG, null), installed);
            }

            store.edit().putLong(CHECKED_AT, now).remove(AVAILABLE_TAG).apply();
            JSONObject release = readRelease();
            ReleaseUpdate update = release == null ? null : ReleaseUpdate.fromRelease(release, installed);
            if (update != null) store.edit().putString(AVAILABLE_TAG, update.tag).apply();
            return update;
        } catch (IOException | JSONException | PackageManager.NameNotFoundException error) {
            Log.w("QuakeUpdate", "Could not check GitHub Releases", error);
            return null;
        }
    }

    private static JSONObject readRelease() throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(RELEASE_API).openConnection();
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(6_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "Earthquake-Monitor-Android");
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("GitHub returned HTTP " + status);
            try (InputStreamReader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                StringBuilder body = new StringBuilder();
                char[] buffer = new char[4096];
                int count;
                while ((count = reader.read(buffer)) != -1) {
                    if (body.length() + count > MAX_RESPONSE_CHARS) throw new IOException("Release response is too large");
                    body.append(buffer, 0, count);
                }
                return new JSONObject(body.toString());
            }
        } finally {
            connection.disconnect();
        }
    }
}
