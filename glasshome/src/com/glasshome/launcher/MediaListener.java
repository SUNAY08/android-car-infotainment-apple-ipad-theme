package com.glasshome.launcher;

import android.app.Notification;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Lets the home screen read what's playing (media sessions need an enabled listener) and
 * picks up Google Maps' navigation notification for the next-turn card. Ignores every other notification.
 */
public class MediaListener extends NotificationListenerService {
    private static final String MAPS = "com.google.android.apps.maps";

    /** true while Android has this reader connected (it can be enabled yet not connected). */
    static volatile boolean connected;
    private static long lastKick;

    @Override public void onListenerConnected() {
        connected = true;
        if (ThemeMode.isActive(this)) NightDim.start(this);       // switched off: no dimming over the unit's launcher
        android.util.Log.i("GlassHome", "notification reader connected");
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) onNotificationPosted(sbn);
        } catch (Exception ignored) {}
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (!isNav(sbn)) return;
        Notification n = sbn.getNotification();
        Bundle e = n.extras;
        String title = str(e.getCharSequence(Notification.EXTRA_TITLE));
        String text = str(e.getCharSequence(Notification.EXTRA_TEXT));
        String sub = str(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (sub == null) sub = str(e.getCharSequence(Notification.EXTRA_INFO_TEXT));
        Bitmap arrow = null;
        try {
            if (Build.VERSION.SDK_INT >= 23 && n.getLargeIcon() != null) {
                Drawable d = n.getLargeIcon().loadDrawable(this);
                if (d != null) {
                    int w = Math.max(1, d.getIntrinsicWidth()), h = Math.max(1, d.getIntrinsicHeight());
                    arrow = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(arrow);
                    d.setBounds(0, 0, w, h);
                    d.draw(c);
                }
            }
        } catch (Exception ignored) {}
        if (arrow != null) arrow = NavHub.crisp(arrow, 240);   // sharp at the nav page's 118dp size
        if (title == null && text == null) return;
        android.util.Log.i("GlassHome", "maps turn: " + title + " | " + text + " | " + sub);
        NavHub.post(new NavHub.Info(title, text, sub, arrow));
    }

    /** Android 8.1 doesn't reconnect a reader on its own (e.g. after an app update or force-stop): ask for it. */
    @Override public void onListenerDisconnected() {
        connected = false;
        android.util.Log.i("GlassHome", "notification reader disconnected");
    }

    @Override public void onDestroy() {
        connected = false;
        super.onDestroy();
    }

    /** Asks Android to connect the reader if it isn't (a normal start always connects it; only a force-stop breaks it). */
    static void ensureConnected(android.content.Context c) {
        if (connected || Build.VERSION.SDK_INT < 24) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastKick < 30_000L) return;
        lastKick = now;
        try { requestRebind(new android.content.ComponentName(c, MediaListener.class)); } catch (Exception ignored) {}
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        if (isNav(sbn)) NavHub.post(null);
    }

    private static boolean isNav(StatusBarNotification sbn) {
        if (!MAPS.equals(sbn.getPackageName())) return false;
        Notification n = sbn.getNotification();
        return "navigation".equals(n.category) || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
    }

    private static String str(CharSequence c) {
        return c == null || c.length() == 0 ? null : c.toString();
    }
}
