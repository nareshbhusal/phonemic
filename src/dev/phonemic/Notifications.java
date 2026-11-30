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

    /** The ic_stat_mic drawable, looked up by name (this build has no generated R class). */
    private static int smallIcon(Context ctx) {
        int id = ctx.getResources().getIdentifier("ic_stat_mic", "drawable", ctx.getPackageName());
        return id != 0 ? id : android.R.drawable.ic_btn_speak_now;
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
        // Android 12+ (apps targeting 31+) insists the PendingIntent says it is immutable.
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent open = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class), flags);
        b.setContentTitle("PhoneMic")
                .setContentText(text)
                .setContentIntent(open)
                .setSmallIcon(smallIcon(ctx));
        if (Build.VERSION.SDK_INT >= 31) {
            // Android 12+ may delay a foreground-service notification by ~10 s;
            // this one is the "your microphone is in use" indicator, so show it at once.
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }
}
