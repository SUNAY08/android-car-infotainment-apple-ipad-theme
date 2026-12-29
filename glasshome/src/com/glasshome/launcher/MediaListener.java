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

    /** The Maps navigation notification we're following, and the last arrow drawn (so a re-post with the same icon reuses it). */
    private String navKey;
    private long arrowHash;
    private Bitmap arrowCrisp;

    @Override public void onListenerConnected() {
        connected = true;
        if (ThemeMode.isActive(this)) NightDim.start(this);       // switched off: no dimming over the unit's launcher
        android.util.Log.i("GlassHome", "notification reader connected");
        boolean any = false;
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) {
                if (isNav(sbn)) any = true;
                onNotificationPosted(sbn);
            }
        } catch (Exception ignored) {}
        if (!any && NavHub.current != null) { navKey = null; NavHub.post(null); }   // reconnected with nothing navigating
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (!isNav(sbn)) return;
        Notification n = sbn.getNotification();
        Bundle e = n.extras;
        String title = str(e.getCharSequence(Notification.EXTRA_TITLE));
        if (title == null) title = str(e.getCharSequence(Notification.EXTRA_TITLE_BIG));
        String text = str(e.getCharSequence(Notification.EXTRA_TEXT));
        if (text == null) text = str(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (text == null) text = str(e.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        if (text == null) text = join(e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES));
        String sub = str(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (sub == null) sub = str(e.getCharSequence(Notification.EXTRA_INFO_TEXT));
        if (sub == null) sub = str(e.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        if (title == null && text == null && sub == null) return;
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
        if (arrow != null) {
            long h = hash(arrow);
            if (h == arrowHash && arrowCrisp != null) arrow = arrowCrisp;     // same icon as last time: keep the same bitmap
            else {
                arrow = NavHub.crisp(arrow, 160);                             // sharp at the nav page's arrow size
                arrowHash = h;
                arrowCrisp = arrow;
            }
        }
        navKey = sbn.getKey();
        android.util.Log.i("GlassHome", "maps turn: " + title + " | " + text + " | " + sub);
        NavHub.post(NavHub.parse(title, text, sub, arrow));
    }

    private static long hash(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        long v = 1125899906842597L;
        for (int p : px) v = 31 * v + p;
        return v;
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
        if (!isNav(sbn)) return;
        // Maps removes its navigation notification when guidance ends; an old notification replaced by a newer one
        // (different key) must not wipe the guidance we already took from the new one.
        if (navKey != null && !navKey.equals(sbn.getKey())) return;
        navKey = null;
        NavHub.post(null);
    }

    private static boolean isNav(StatusBarNotification sbn) {
        if (!MAPS.equals(sbn.getPackageName())) return false;
        Notification n = sbn.getNotification();
        return "navigation".equals(n.category) || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
    }

    private static String str(CharSequence c) {
        return c == null || c.length() == 0 ? null : c.toString();
    }

    private static String join(CharSequence[] lines) {
        if (lines == null || lines.length == 0) return null;
        StringBuilder b = new StringBuilder();
        for (CharSequence c : lines) {
            if (c == null || c.length() == 0) continue;
            if (b.length() > 0) b.append(" \u00B7 ");
            b.append(c);
        }
        return b.length() == 0 ? null : b.toString();
    }
}
