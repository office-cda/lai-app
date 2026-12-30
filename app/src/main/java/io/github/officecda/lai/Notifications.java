package io.github.officecda.lai;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

final class Notifications {
    static final String CHANNEL = "assistant";
    static final int ID = 1;
    static final int CAPTURE_ID = 2;
    static final String MORE = "more";
    static final String LOCATION = "location";
    static final String SCREENSHOT = "screenshot";

    static void channel(Context context) {
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "LAI assistant", NotificationManager.IMPORTANCE_LOW));
    }

    private static PendingIntent action(Context context, String action, int request) {
        Intent intent = new Intent(context, ActionActivity.class).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void show(Context context, String status) {
        context.getSystemService(NotificationManager.class).notify(ID, build(context, status));
    }

    static Notification build(Context context, String status) {
        channel(context);
        PendingIntent settings = PendingIntent.getActivity(context, 0,
                new Intent(context, SettingsActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("LAI").setContentText(status).setContentIntent(settings)
                .setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, VoiceService.talkLabel,
                        action(context, VoiceService.TALK, 1)).build())
                .addAction(new Notification.Action.Builder(null,
                        VoiceService.handsFree ? "Hands-free off" : "Hands-free on",
                        action(context, VoiceService.HANDS_FREE, 2)).build())
                .addAction(new Notification.Action.Builder(null, "More", action(context, MORE, 3)).build())
                .build();
    }

    static Notification capture(Context context) {
        channel(context);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("LAI").setContentText("Capturing one screenshot")
                .setOngoing(true).build();
    }
}
