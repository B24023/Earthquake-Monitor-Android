package jp.earthquakemonitor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONException;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class TsunamiAlerts {
    static final String OPEN = "jp.earthquakemonitor.app.OPEN_TSUNAMI_WARNING";
    private static final String CHANNEL = "registered_tsunami";
    private static final int NOTIFICATION_ID = 103;
    private static final long POLL_MS = 25_000;
    private static TsunamiAlerts instance;

    private final Context context;
    private final SharedPreferences prefs;
    private final NotificationManager notifications;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::poll;
    private List<String> registered = Collections.emptyList();
    private Map<String, TsunamiBulletins.Snapshot> snapshots = Collections.emptyMap();
    private boolean screenVisible;
    private boolean service;
    private boolean busy;
    private long generation;
    private long nextPoll;

    static TsunamiAlerts get(Context context) {
        // The activity and monitoring service both call this on the main thread.
        if (instance == null) instance = new TsunamiAlerts(context.getApplicationContext());
        return instance;
    }

    private TsunamiAlerts(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("tsunami_alerts", Context.MODE_PRIVATE);
        notifications = context.getSystemService(NotificationManager.class);
        // The first code remains the user's original forecast area when upgrading.
        String stored = prefs.getString("regions", prefs.getString("region", ""));
        List<String> codes = new ArrayList<>();
        for (String code : stored.split(",")) {
            if (codes.size() < 3 && !codes.contains(code) && TsunamiRegions.find(context, code) != null) codes.add(code);
        }
        registered = Collections.unmodifiableList(codes);
        createChannel();
    }

    private void createChannel() {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "登録地域の津波警報・注意報",
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("登録した津波予報区に気象庁が発表した警報・注意報");
        notifications.createNotificationChannel(channel);
    }

    boolean notificationsEnabled() {
        return notifications.areNotificationsEnabled()
                && notifications.getNotificationChannel(CHANNEL).getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    List<String> codes() {
        return registered;
    }

    void setRegions(List<String> codes) {
        if (codes.equals(registered)) return;
        SharedPreferences.Editor editor = prefs.edit().putString("regions", String.join(",", codes));
        if (codes.isEmpty()) editor.remove("region");
        else editor.putString("region", codes.get(0));
        for (String old : registered) {
            if (codes.contains(old)) continue;
            notifications.cancel(old, NOTIFICATION_ID);
            notifications.cancel("tsunami:" + old, 170);
            editor.remove("notified:" + old);
        }
        editor.apply();
        registered = Collections.unmodifiableList(new ArrayList<>(codes));
        snapshots = Collections.emptyMap();
        nextPoll = 0;
        generation++;
        PushClient.sync(context);
        schedule();
    }

    // While the app is visible the shared monitor page renders the full-screen alerts.
    void setVisible(boolean visible) {
        screenVisible = visible;
        schedule();
    }

    void setService(boolean enabled) {
        service = enabled;
        schedule();
    }

    private boolean shouldPoll() {
        return service && !screenVisible && !registered.isEmpty();
    }

    private void schedule() {
        main.removeCallbacks(poll);
        if (shouldPoll() && !busy) {
            main.postDelayed(poll, Math.max(0, nextPoll - SystemClock.elapsedRealtime()));
        }
    }

    private void poll() {
        if (!shouldPoll() || busy) return;
        busy = true;
        long request = generation;
        List<String> codes = registered;
        Map<String, TsunamiBulletins.Snapshot> previous = snapshots;
        nextPoll = SystemClock.elapsedRealtime() + POLL_MS;
        worker.execute(() -> {
            Map<String, TsunamiBulletins.Snapshot> results = new HashMap<>();
            Map<String, String> files = new HashMap<>();
            // Every forecast area must be evaluated against the same JMA reports.
            TsunamiBulletins.Fetch fetch = name -> {
                if (!files.containsKey(name)) files.put(name, QuakeFeed.tsunami(name));
                return files.get(name);
            };
            try {
                for (String code : codes) {
                    results.put(code, TsunamiBulletins.poll(code, previous.get(code), fetch));
                }
            } catch (IOException | JSONException failure) {
                Log.w("QuakeMonitor", "Unable to confirm JMA tsunami bulletin", failure);
            }
            main.post(() -> {
                busy = false;
                if (request == generation && results.size() == codes.size()) {
                    snapshots = results;
                    for (String code : codes) {
                        TsunamiBulletins.Alert alert = results.get(code).alert;
                        if (alert == null) {
                            notifications.cancel(code, NOTIFICATION_ID);
                            prefs.edit().remove("notified:" + code).apply();
                        } else if (shouldPoll() && notificationsEnabled()) {
                            notifyIfNew(TsunamiRegions.find(context, code), alert);
                        }
                    }
                }
                schedule();
            });
        });
    }

    private void notifyIfNew(TsunamiRegions.Region region, TsunamiBulletins.Alert alert) {
        String key = alert.key(region.code);
        if (key.equals(prefs.getString("notified:" + region.code, ""))) return;
        Intent open = new Intent(context, MainActivity.class).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent details = PendingIntent.getActivity(context, NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE);
        String message = region.name + " · " + alert.level.action + "\n気象庁発表 "
                + TsunamiBulletins.formatTime(alert.issuedAt);
        Notification warning = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(alert.level.label + " · " + alert.level.headline)
                .setContentText(region.name + " · " + alert.level.headline)
                .setStyle(new Notification.BigTextStyle().bigText(message))
                .setCategory(Notification.CATEGORY_EVENT)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(details)
                .setAutoCancel(true)
                .setWhen(alert.issuedAt.toEpochMilli())
                .build();
        notifications.notify(region.code, NOTIFICATION_ID, warning);
        prefs.edit().putString("notified:" + region.code, key).apply();
    }

}
