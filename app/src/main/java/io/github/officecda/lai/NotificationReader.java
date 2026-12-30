package io.github.officecda.lai;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Arrays;

/** Reads the current notifications, only when the user asks for it. */
public class NotificationReader extends NotificationListenerService {
    private static volatile NotificationReader connected;

    @Override public void onListenerConnected() {
        connected = this;
    }

    @Override public void onListenerDisconnected() {
        connected = null;
    }

    static boolean allowed(Context context) {
        return context.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(
                new ComponentName(context, NotificationReader.class));
    }

    /** Blocks briefly while Android binds the listener. */
    static String read(Context context) throws InterruptedException {
        if (!allowed(context)) throw new IllegalStateException("Grant LAI notification access first");
        if (connected == null) requestRebind(new ComponentName(context, NotificationReader.class));
        for (int i = 0; i < 30 && connected == null; i++) Thread.sleep(100);
        NotificationReader reader = connected;
        if (reader == null) throw new IllegalStateException("Notification access is not ready yet");
        StatusBarNotification[] active = reader.getActiveNotifications();
        Arrays.sort(active, (a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
        ArrayList<NotificationText.Item> items = new ArrayList<>();
        PackageManager packages = context.getPackageManager();
        for (StatusBarNotification posted : active) {
            Notification notification = posted.getNotification();
            if (context.getPackageName().equals(posted.getPackageName())
                    || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            items.add(item(appName(packages, posted.getPackageName()), notification.extras));
        }
        return NotificationText.prompt(items);
    }

    private static String appName(PackageManager packages, String name) {
        try {
            return packages.getApplicationLabel(packages.getApplicationInfo(name, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return name;
        }
    }

    private static NotificationText.Item item(String app, Bundle extras) {
        NotificationText.Item item = new NotificationText.Item(app);
        item.add(extras.getCharSequence(Notification.EXTRA_TITLE));
        CharSequence big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        item.add(big != null ? big : extras.getCharSequence(Notification.EXTRA_TEXT));
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null) for (CharSequence line : lines) item.add(line);
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null) {
            for (Notification.MessagingStyle.Message message :
                    Notification.MessagingStyle.Message.getMessagesFromBundleArray(messages)) {
                CharSequence sender = message.getSenderPerson() == null
                        ? null : message.getSenderPerson().getName();
                item.add(sender == null ? message.getText() : sender + ": " + message.getText());
            }
        }
        return item;
    }
}
