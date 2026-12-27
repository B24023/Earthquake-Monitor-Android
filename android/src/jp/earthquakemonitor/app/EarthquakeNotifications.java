package jp.earthquakemonitor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;

final class EarthquakeNotifications {
    static final int MONITOR_ID = 100;
    private static final int WARNING_ID = 101;
    private static final int DEMO_ID = 102;
    private static final String MONITOR_CHANNEL = "warning_monitor";
    private static final String WARNING_CHANNEL = "earthquake_warning";
    private static final String DEMO_CHANNEL = "warning_demo";

    private EarthquakeNotifications() {}

    static void createChannels(Context context) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                MONITOR_CHANNEL, "地震速報・津波の監視状態", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(
                WARNING_CHANNEL, "緊急地震速報の補助通知", NotificationManager.IMPORTANCE_HIGH));
        notifications.createNotificationChannel(new NotificationChannel(
                DEMO_CHANNEL, "通知デモ", NotificationManager.IMPORTANCE_LOW));
    }

    static boolean canMonitor(Context context) {
        createChannels(context);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        return notifications.areNotificationsEnabled()
                && notifications.getNotificationChannel(MONITOR_CHANNEL).getImportance() != NotificationManager.IMPORTANCE_NONE
                && (notifications.getNotificationChannel(WARNING_CHANNEL).getImportance() != NotificationManager.IMPORTANCE_NONE
                    || (!TsunamiAlerts.get(context).codes().isEmpty() && TsunamiAlerts.get(context).notificationsEnabled()));
    }

    static Notification monitor(Context context, boolean connected) {
        Intent stop = new Intent(context, WarningMonitoringService.class).setAction(WarningMonitoringService.STOP);
        PendingIntent stopAction = PendingIntent.getService(context, 0, stop, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = notification(context, MONITOR_CHANNEL)
                .setContentTitle(connected ? "地震速報を監視中" : "地震速報の接続待ち")
                .setContentText(connected ? "P2P地震情報に接続済み" : "P2P地震情報に接続しています")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                        "監視を停止", stopAction).build());
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    static void showWarning(Context context, WarningReport report) {
        String summary = report.cancelled ? "P2P地震情報から取消報を受信しました。"
                : report.areas.isEmpty() ? "P2P地震情報から警報を受信しました。" : "対象地域 " + report.areas;
        String detail = summary + "\n警報発表 " + report.issueTime() + "\nP2P地震情報による補助通知";
        Notification alert = notification(context, WARNING_CHANNEL)
                .setContentTitle(report.cancelled ? "緊急地震速報（警報）の取消" : "緊急地震速報（警報）")
                .setContentText(summary)
                .setStyle(new Notification.BigTextStyle().bigText(detail))
                .setWhen(report.issuedAt.toEpochMilli())
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000)
                .build();
        context.getSystemService(NotificationManager.class).notify(report.eventId, WARNING_ID, alert);
    }

    static void showDemo(Context context) {
        createChannels(context);
        String sample = "表示テストです。対象地域や発表時刻がここに表示されます。";
        Notification demo = notification(context, DEMO_CHANNEL)
                .setContentTitle("地震速報の通知デモ")
                .setContentText(sample)
                .setStyle(new Notification.BigTextStyle().bigText(sample))
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000)
                .build();
        context.getSystemService(NotificationManager.class).notify(DEMO_ID, demo);
    }

    private static Notification.Builder notification(Context context, String channel) {
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return new Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE));
    }
}
