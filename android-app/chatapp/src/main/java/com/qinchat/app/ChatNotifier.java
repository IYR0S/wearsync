package com.qinchat.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * Android 4.4.4 KitKat (API 19) WhatsApp-Style Notification Helper.
 * Fires a regular messaging notification (sound + vibrate + ticker) without any incoming phone call UI!
 */
public final class ChatNotifier {

    private ChatNotifier() {
    }

    private static int notifIdForPeer(String peerPhone) {
        String norm = VoicemailCalc.normalizePhone(peerPhone);
        return 4200 + Math.abs(norm.hashCode() % 1000);
    }

    public static void notifyIncoming(Context context, String peerPhone, String senderName, String messageBody) {
        if (context == null || messageBody == null) return;
        Context app = context.getApplicationContext();
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        String title = (senderName != null && !senderName.trim().isEmpty())
                ? senderName.trim()
                : VoicemailCalc.formatDisplayPhone(peerPhone);

        Intent openIntent = new Intent(app, ChatRoomActivity.class);
        openIntent.putExtra(ChatRoomActivity.EXTRA_PEER_PHONE, VoicemailCalc.normalizePhone(peerPhone));
        openIntent.putExtra(ChatRoomActivity.EXTRA_PEER_NAME, title);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        int id = notifIdForPeer(peerPhone);
        PendingIntent pi = PendingIntent.getActivity(
                app,
                id,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT);

        try {
            Notification.Builder builder = new Notification.Builder(app)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(messageBody)
                    .setTicker(title + ": " + messageBody)
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis())
                    .setDefaults(Notification.DEFAULT_ALL)
                    .setContentIntent(pi);

            Notification notif = new Notification.BigTextStyle(builder)
                    .bigText(messageBody)
                    .build();

            nm.notify(id, notif);
        } catch (Throwable ignored) {
        }
    }

    public static void cancelForPeer(Context context, String peerPhone) {
        if (context == null || peerPhone == null) return;
        NotificationManager nm = (NotificationManager) context.getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.cancel(notifIdForPeer(peerPhone));
            } catch (Throwable ignored) {
            }
        }
    }
}
