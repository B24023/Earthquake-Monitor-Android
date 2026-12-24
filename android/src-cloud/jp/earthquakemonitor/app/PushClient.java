package jp.earthquakemonitor.app;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.FirebaseApp;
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
        if (app.getSystemService(NotificationManager.class).areNotificationsEnabled()) {
            if (warnings(app)) {
                wanted.add(QUAKES);
                TsunamiRegions.Region region = TsunamiAlerts.get(app).region();
                if (region != null) wanted.add(TSUNAMI + region.code);
            }
            if (AppUpdates.backgroundNoticesEnabled(app)) wanted.add(UPDATES);
        }
        if (current.equals(wanted)) return;
        boolean subscribe = current.stream().allMatch(wanted::contains);
        String topic = (subscribe ? wanted : current).stream()
                .filter(value -> subscribe ? !current.contains(value) : !wanted.contains(value)).findFirst().get();
        FirebaseMessaging messaging = FirebaseMessaging.getInstance();
        syncing = true;
        if (subscribe) {
            messaging.setAutoInitEnabled(true);
            current.add(topic);
            settings.edit().putStringSet("topics", new HashSet<>(current)).apply();
        }
        (subscribe ? messaging.subscribeToTopic(topic) : messaging.unsubscribeFromTopic(topic))
                .addOnCompleteListener(task -> {
                    syncing = false;
                    if (!subscribe && task.isSuccessful()) current.remove(topic);
                    if (subscribe && !task.isSuccessful()) current.remove(topic);
                    settings.edit().putStringSet("topics", new HashSet<>(current)).apply();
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
