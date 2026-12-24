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
import java.util.function.Consumer;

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
    private Consumer<State> screen;
    private TsunamiRegions.Region region;
    private TsunamiBulletins.Snapshot snapshot;
    private boolean service;
    private boolean busy;
    private long generation;
    private long nextPoll;
    private long checkedAt;
    private boolean failed;

    static TsunamiAlerts get(Context context) {
        // The activity and monitoring service both call this on the main thread.
        if (instance == null) instance = new TsunamiAlerts(context.getApplicationContext());
        return instance;
    }

    private TsunamiAlerts(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("tsunami_alerts", Context.MODE_PRIVATE);
        notifications = context.getSystemService(NotificationManager.class);
        region = TsunamiRegions.find(context, prefs.getString("region", ""));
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

    TsunamiRegions.Region region() {
        return region;
    }

    void register(TsunamiRegions.Region selection) {
        if (region == selection) return;
        region = selection;
        snapshot = null;
        failed = false;
        nextPoll = checkedAt = 0;
        generation++;
        if (selection == null) prefs.edit().remove("region").remove("notified").apply();
        else prefs.edit().putString("region", selection.code).remove("notified").apply();
        notifications.cancel(NOTIFICATION_ID);
        PushClient.sync(context);
        updateScreen();
        schedule();
    }

    void watch(Consumer<State> listener) {
        screen = listener;
        updateScreen();
        schedule();
    }

    void setService(boolean enabled) {
        service = enabled;
        schedule();
    }

    private void schedule() {
        main.removeCallbacks(poll);
        if (region != null && (screen != null || service) && !busy) {
            main.postDelayed(poll, Math.max(0, nextPoll - SystemClock.elapsedRealtime()));
        }
    }

    private void poll() {
        if (region == null || (screen == null && !service) || busy) return;
        busy = true;
        long request = generation;
        String code = region.code;
        TsunamiBulletins.Snapshot previous = snapshot;
        nextPoll = SystemClock.elapsedRealtime() + POLL_MS;
        worker.execute(() -> {
            TsunamiBulletins.Snapshot result = null;
            try {
                result = TsunamiBulletins.poll(code, previous, QuakeFeed::tsunami);
            } catch (IOException | JSONException failure) {
                Log.w("QuakeMonitor", "Unable to confirm JMA tsunami bulletin", failure);
            }
            TsunamiBulletins.Snapshot verified = result;
            main.post(() -> complete(request, verified));
        });
    }

    private void complete(long request, TsunamiBulletins.Snapshot verified) {
        busy = false;
        if (request == generation) {
            failed = verified == null;
            if (!failed) {
                snapshot = verified;
                checkedAt = SystemClock.elapsedRealtime();
                TsunamiBulletins.Alert alert = verified.alert;
                if (alert == null) {
                    notifications.cancel(NOTIFICATION_ID);
                    if (prefs.contains("notified")) prefs.edit().remove("notified").apply();
                } else if (screen == null && service && notificationsEnabled()) {
                    notifyIfNew(alert);
                }
            }
            updateScreen();
        }
        schedule();
    }

    State state() {
        TsunamiBulletins.Alert active = snapshot == null ? null : snapshot.alert;
        boolean stale = failed || (snapshot != null && SystemClock.elapsedRealtime() - checkedAt > 2 * POLL_MS);
        return new State(region, active, stale, snapshot != null);
    }

    private void updateScreen() {
        if (screen != null) screen.accept(state());
    }

    private void notifyIfNew(TsunamiBulletins.Alert alert) {
        String key = alert.key(region.code);
        if (key.equals(prefs.getString("notified", ""))) return;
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
        notifications.notify(NOTIFICATION_ID, warning);
        prefs.edit().putString("notified", key).apply();
    }

    static final class State {
        final TsunamiRegions.Region region;
        final TsunamiBulletins.Alert alert;
        final boolean stale;
        final boolean checked;

        State(TsunamiRegions.Region region, TsunamiBulletins.Alert alert, boolean stale, boolean checked) {
            this.region = region;
            this.alert = alert;
            this.stale = stale;
            this.checked = checked;
        }
    }
}
