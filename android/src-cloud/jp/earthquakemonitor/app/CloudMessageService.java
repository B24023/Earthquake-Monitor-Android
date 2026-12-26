package jp.earthquakemonitor.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

public final class CloudMessageService extends FirebaseMessagingService {
    @Override
    public void onMessageReceived(RemoteMessage message) {
        Map<String, String> data = message.getData();
        new Handler(Looper.getMainLooper()).post(() -> show(data));
    }

    private void show(Map<String, String> data) {
        String kind = data.getOrDefault("kind", "");
        if ("admin_notice".equals(kind)) {
            if (!AppUpdates.backgroundNoticesEnabled(this)) return;
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (!manager.areNotificationsEnabled()) return;
            manager.createNotificationChannel(new android.app.NotificationChannel(
                    "app_updates", "アプリのアップデート", NotificationManager.IMPORTANCE_DEFAULT));
            String url = data.get("apk_url");
            Intent open = new Intent(this, MainActivity.class);
            if (url != null && url.startsWith("https://")) {
                open = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
                open.addCategory(Intent.CATEGORY_BROWSABLE);
            }
            int id = data.hashCode();
            PendingIntent tap = PendingIntent.getActivity(this, id, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            String body = data.get("body");
            Notification notice = new Notification.Builder(this, "app_updates")
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle(data.get("title"))
                    .setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body))
                    .setContentIntent(tap).setGroup("monitor_admin_notice").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY).setAutoCancel(true).build();
            manager.notify("admin_notice", id, notice);
            return;
        }
        if ("update".equals(kind)) {
            try {
                String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                boolean test = "true".equals(data.get("test"));
                ReleaseUpdate update = ReleaseUpdate.forTag(data.get("tag"), version, test);
                AppUpdates.notifyUpdate(this, update, test);
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (!PushClient.warnings(this) || !manager.areNotificationsEnabled()) return;
        long remaining;
        try {
            remaining = Long.parseLong(data.get("expires")) - System.currentTimeMillis();
        } catch (NumberFormatException badTime) {
            return;
        }
        if (remaining <= 0 || remaining > 600_000) return;
        String title = data.get("title");
        String body = data.get("body");
        String key = data.getOrDefault("key", "");
        if (title == null || body == null || !key.matches("[a-zA-Z0-9_:-]{1,64}")) return;

        String channel;
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if ("tsunami".equals(kind)) {
            TsunamiRegions.Region region = TsunamiAlerts.get(this).region();
            if (region == null || !region.code.equals(data.get("region"))) return;
            channel = "registered_tsunami";
            open.setAction(TsunamiAlerts.OPEN);
        } else if ("warning".equals(kind) || "observation".equals(kind)) {
            EarthquakeNotifications.createChannels(this);
            channel = "earthquake_warning";
        } else {
            return;
        }
        PendingIntent tap = PendingIntent.getActivity(this, kind.hashCode(), open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).setContentIntent(tap)
                .setOnlyAlertOnce(true).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setTimeoutAfter(remaining).build();
        manager.notify(key, 170, notification);
    }
}
