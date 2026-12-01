package jp.earthquakemonitor.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class WarningMonitoringService extends Service {
    static final String START = "jp.earthquakemonitor.app.START_WARNING_MONITOR";
    static final String STOP = "jp.earthquakemonitor.app.STOP_WARNING_MONITOR";
    private static final URI ENDPOINT = URI.create("wss://api.p2pquake.net/v2/ws");
    private static final String ENABLED = "enabled";
    private static final int INITIAL_RETRY_MS = 2_000;

    // The activity and service run on the same main thread.
    private static boolean running;
    private static boolean screenVisible;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Integer> notifiedSerials = new LinkedHashMap<>();
    private final Runnable reconnect = this::connect;
    private WebSocketClient client;
    private int retryMs = INITIAL_RETRY_MS;

    static boolean isRunning() {
        return running;
    }

    static void setScreenVisible(boolean visible) {
        screenVisible = visible;
    }

    static void start(Context context) {
        context.startForegroundService(new Intent(context, WarningMonitoringService.class).setAction(START));
    }

    static void stop(Context context) {
        preferences(context).edit().putBoolean(ENABLED, false).apply();
        context.stopService(new Intent(context, WarningMonitoringService.class));
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("warning_monitor", MODE_PRIVATE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action) || (action == null && !preferences(this).getBoolean(ENABLED, false))
                || !EarthquakeNotifications.canMonitor(this)) {
            stop(this);
            return START_NOT_STICKY;
        }
        if (!running) {
            Notification monitor = EarthquakeNotifications.monitor(this, false);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(EarthquakeNotifications.MONITOR_ID, monitor, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(EarthquakeNotifications.MONITOR_ID, monitor);
            }
            running = true;
            TsunamiAlerts.get(this).setService(true);
            preferences(this).edit().putBoolean(ENABLED, true).apply();
            connect();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        TsunamiAlerts.get(this).setService(false);
        handler.removeCallbacksAndMessages(null);
        WebSocketClient closing = client;
        client = null;
        if (closing != null) closing.close();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void connect() {
        if (!running || client != null) return;
        client = new WebSocketClient(ENDPOINT, new Draft_6455(), Collections.emptyMap(), 6_000) {
            @Override
            public void onOpen(ServerHandshake handshake) {
                handler.post(() -> {
                    if (client != this) return;
                    retryMs = INITIAL_RETRY_MS;
                    updateMonitor(true);
                    Log.i("QuakeWarning", "P2P earthquake warning stream connected");
                });
            }

            @Override
            public void onMessage(String frame) {
                handler.post(() -> {
                    if (client == this) receive(frame);
                });
            }

            @Override
            public void onClose(int code, String reason, boolean remote) {
                handler.post(() -> {
                    if (client != this) return;
                    client = null;
                    updateMonitor(false);
                    handler.postDelayed(reconnect, retryMs);
                    retryMs = Math.min(retryMs * 2, 30_000);
                });
            }

            @Override
            public void onError(Exception error) {
                Log.w("QuakeWarning", "P2P stream error", error);
            }
        };
        client.setConnectionLostTimeout(25);
        client.connect();
    }

    private void updateMonitor(boolean connected) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.notify(EarthquakeNotifications.MONITOR_ID, EarthquakeNotifications.monitor(this, connected));
    }

    private void receive(String frame) {
        WarningReport report = WarningReport.parse(frame, Instant.now());
        if (report == null) return;

        Integer prior = notifiedSerials.get(report.eventId);
        if (prior == null) {
            if (report.cancelled || screenVisible) return;
            if (notifiedSerials.size() >= 64) {
                notifiedSerials.remove(notifiedSerials.keySet().iterator().next());
            }
        } else if (report.serial <= prior) {
            return;
        }
        EarthquakeNotifications.showWarning(this, report);
        notifiedSerials.put(report.eventId, report.serial);
    }
}
