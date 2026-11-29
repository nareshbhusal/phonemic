package dev.phonemic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** The notification Android requires while a foreground service is running. */
final class Notifications {
    private static final String CHANNEL_ID = "phonemic";

    private Notifications() {
    }

    static Notification build(Context ctx, String text) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "PhoneMic", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(ctx, CHANNEL_ID);
        } else {
            b = new Notification.Builder(ctx);
        }
        // Tapping the notification opens the app (to stop the service).
        PendingIntent open = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT);
        b.setContentTitle("PhoneMic")
                .setContentText(text)
                .setContentIntent(open)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now);
        return b.build();
    }
}
