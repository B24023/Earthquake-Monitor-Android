package jp.earthquakemonitor.app;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.FirebaseApp;
import com.google.firebase.installations.FirebaseInstallations;
import com.google.firebase.messaging.FirebaseMessaging;

import java.util.HashSet;
import java.util.Set;

final class PushClient {
    static final String QUAKES = "monitor_android_quakes_v1";
    static final String UPDATES = "monitor_android_updates_v1";
    static final String TSUNAMI = "monitor_android_tsunami_v1_";
    private static boolean syncing;
    private static boolean changed;

    static boolean available(Context context) {
        return !FirebaseApp.getApps(context).isEmpty();
    }

    static boolean warnings(Context context) {
        return preferences(context).getBoolean("warnings", false);
    }

    static void setWarnings(Context context, boolean enabled) {
        preferences(context).edit().putBoolean("warnings", enabled).apply();
        if (enabled) {
            WarningMonitoringService.stop(context);
            EarthquakeNotifications.createChannels(context);
        }
        sync(context);
    }

    static boolean needsRecovery(Context context) {
        return preferences(context).getBoolean("sync_failed", false);
    }

    static boolean deletionPending(Context context) {
        return preferences(context).getBoolean("delete_registration", false);
    }

    static String status(Context context) {
        if (deletionPending(context)) return syncing ? "通知登録データを削除中です。" : "通知登録データの削除を再試行してください。";
        if (!context.getSystemService(NotificationManager.class).areNotificationsEnabled()) return "Android の通知がオフになっています。";
        if (needsRecovery(context)) return "通知登録を確認できませんでした。通信環境を確認し、復旧をお試しください。";
        if (syncing) return "通知の登録内容を同期中です。";
        return warnings(context) ? "地震速報と登録地域の津波情報を受信する設定です。" : "バックグラウンド受信は停止中です。";
    }

    static void deleteRegistration(Context context) {
        if (!available(context)) return;
        preferences(context).edit().putBoolean("delete_registration", true).putBoolean("warnings", false).apply();
        FirebaseMessaging.getInstance().setAutoInitEnabled(false);
        AppUpdates.setBackgroundNotices(context, false);
        TsunamiAlerts.get(context).setRegions(java.util.Collections.emptyList());
        sync(context);
    }

    // Finish any outstanding subscription change before invalidating the registration.
    // A network error leaves the deletion pending across process and device restarts.
    private static void finishDeletion(SharedPreferences settings) {
        syncing = true;
        FirebaseMessaging.getInstance().deleteToken()
                .onSuccessTask(ignored -> FirebaseInstallations.getInstance().delete())
                .addOnCompleteListener(task -> {
                    syncing = false;
                    changed = false;
                    if (task.isSuccessful()) settings.edit().clear().apply();
                    else Log.w("QuakeMonitor", "FCM notification registration deletion pending");
                });
    }

    static void sync(Context context) {
        if (!available(context)) return;
        if (syncing) {
            changed = true;
            return;
        }
        Context app = context.getApplicationContext();
        SharedPreferences settings = preferences(app);
        Set<String> current = new HashSet<>(settings.getStringSet("topics", new HashSet<>()));
        Set<String> wanted = new HashSet<>();
        String pending = settings.getString("pending_subscription", null);
        if (!deletionPending(app) && app.getSystemService(NotificationManager.class).areNotificationsEnabled()) {
            if (warnings(app)) {
                wanted.add(QUAKES);
                for (String code : TsunamiAlerts.get(app).codes()) wanted.add(TSUNAMI + code);
            }
            if (AppUpdates.backgroundNoticesEnabled(app)) wanted.add(UPDATES);
        }
        // Resolve interrupted operations first, including an unsubscribe if the selection changed.
        if (pending != null) {
            if (wanted.contains(pending)) current.remove(pending);
            else current.add(pending);
        }
        if (current.equals(wanted)) {
            if (deletionPending(app)) finishDeletion(settings);
            else if (needsRecovery(app)) settings.edit().remove("sync_failed").apply();
            return;
        }
        boolean subscribe = current.stream().allMatch(wanted::contains);
        String topic = pending != null && subscribe == wanted.contains(pending) ? pending : (subscribe ? wanted : current).stream()
                .filter(value -> subscribe ? !current.contains(value) : !wanted.contains(value)).findFirst().get();
        FirebaseMessaging messaging = FirebaseMessaging.getInstance();
        syncing = true;
        if (subscribe) {
            messaging.setAutoInitEnabled(true);
            // Record the pending operation separately so it can be retried after a restart.
            settings.edit().putString("pending_subscription", topic).apply();
        }
        (subscribe ? messaging.subscribeToTopic(topic) : messaging.unsubscribeFromTopic(topic))
                .addOnCompleteListener(task -> {
                    syncing = false;
                    if (task.isSuccessful()) {
                        if (subscribe) current.add(topic);
                        else current.remove(topic);
                        SharedPreferences.Editor edit = settings.edit().putStringSet("topics", current);
                        if (topic.equals(settings.getString("pending_subscription", null))) edit.remove("pending_subscription");
                        edit.apply();
                    } else {
                        settings.edit().putBoolean("sync_failed", true).apply();
                    }
                    if (!task.isSuccessful()) Log.w("QuakeMonitor", "FCM preference sync could not complete");
                    boolean retrySettings = changed;
                    changed = false;
                    if (task.isSuccessful() || retrySettings) sync(app);
                });
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("cloud_push", Context.MODE_PRIVATE);
    }
}
