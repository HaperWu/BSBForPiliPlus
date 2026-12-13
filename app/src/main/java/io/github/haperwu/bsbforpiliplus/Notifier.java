package io.github.haperwu.bsbforpiliplus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * Notices shown from inside the PiliPlus process.
 *
 * <p>Hints use a {@link Toast}: it needs no permission, is attributed to the host app and works even
 * when PiliPlus has no notification permission. The manual-skip prompt additionally needs a tappable
 * action, so it is posted as a notification whose {@link PendingIntent} targets our own
 * {@code StatsReceiver}; that receiver forwards a broadcast back into the hooked process, which keeps
 * the module UI and the skip engine fully decoupled.
 */
final class Notifier {

    private static final String CHANNEL_ID = "bsb_notice";
    private static final int NOTIFICATION_ID = 0x5B5B;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Toast toast;

    private Notifier() {
    }

    static void showHint(Context context, String title, String text, int durationMs) {
        if (context == null) {
            return;
        }
        String body = text == null || text.isEmpty() ? title : title + " · " + text;
        MAIN.post(() -> {
            try {
                if (toast != null) {
                    toast.cancel();
                }
                toast = Toast.makeText(context.getApplicationContext(), body, Toast.LENGTH_SHORT);
                toast.show();
            } catch (Throwable t) {
                XLog.w("toast failed: " + t);
            }
        });
    }

    static void showManual(Context context, String title, String text, long remainingMs) {
        if (context == null) {
            return;
        }
        try {
            NotificationManager manager =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                showHint(context, title, text, 2000);
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "手动跳过", NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("SponsorBlock 手动跳过提示");
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
            Intent action = new Intent(context, StatsReceiver.class);
            action.setAction(Prefs.MODULE_PKG + ".SKIP_NOW");
            PendingIntent pending = PendingIntent.getBroadcast(
                    context, 1, action,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            builder.setContentTitle(title == null || title.isEmpty() ? "SponsorBlock" : title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_media_next)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setOngoing(false)
                    .addAction(new Notification.Action.Builder(
                            null, "跳过", pending).build());
            manager.notify(NOTIFICATION_ID, builder.build());
        } catch (Throwable t) {
            XLog.w("manual notice failed: " + t);
            showHint(context, title, text, 2000);
        }
    }
}
