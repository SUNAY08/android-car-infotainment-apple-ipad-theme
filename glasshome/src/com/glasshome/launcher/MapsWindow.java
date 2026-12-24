package com.glasshome.launcher;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

/**
 * "Google Maps mode" (on = the nav button opens Google Maps with Glass Home's panel beside it), plus the old try:
 * The real Google Maps app, small, inside the nav page's map box (traffic, Google's route, everything) -- using
 * Android's own resizable "freeform" windows (turned on once with freeform-on.sh + a restart).
 *
 * Off by default; the "Google Maps" pill on the map turns it on and off. Glass Home only ever starts Maps in a window
 * of the box's size and, when you leave the nav page or open a sheet, brings its own screen back to the front (which
 * puts Maps behind it). Nothing in the unit's own apps or settings is touched by this class.
 */
final class MapsWindow {
    static final String PKG = "com.google.android.apps.maps";
    private static final int FREEFORM_STACK = 2;               // Android 7-8.1: the freeform windows' stack

    private static Boolean on;
    static boolean shown;
    private static long lastTry;

    /** Freeform windows are switched on in this unit (freeform-on.sh, then a restart). */
    static boolean supported(Context c) {
        try {
            if (Settings.Global.getInt(c.getContentResolver(), "enable_freeform_support", 0) == 1) return true;
            return c.getPackageManager().hasSystemFeature("android.software.freeform_window_management");
        } catch (Throwable t) { return false; }
    }

    static boolean on(Context c) {
        if (on == null) on = c.getSharedPreferences("nav", Context.MODE_PRIVATE).getBoolean("maps_in_box", false);
        return on;
    }

    static void setOn(Context c, boolean v) {
        on = v;
        c.getSharedPreferences("nav", Context.MODE_PRIVATE).edit().putBoolean("maps_in_box", v).apply();
    }

    /**
     * Options that open Google Maps full screen again (not stuck small in the box), or null when this unit has no
     * freeform windows (then a plain start is full screen anyway).
     */
    static android.os.Bundle fullScreen(Context c) {
        if (!supported(c)) return null;
        try {
            ActivityOptions o = ActivityOptions.makeBasic();
            ActivityOptions.class.getMethod("setLaunchStackId", int.class).invoke(o, 1);   // 1 = full-screen apps
            return o.toBundle();
        } catch (Throwable t) { return null; }
    }

    /** Starts (or brings back) Google Maps as a window exactly over this part of the screen. */
    static boolean show(Context c, Rect r) {
        if (!Boolean.FALSE.equals(Safety.reversing(c))) return false;   // reverse camera on (or unknown): never start anything
        long now = SystemClock.elapsedRealtime();
        if (now - lastTry < 4000) return false;                // never keep hammering if it doesn't come up
        lastTry = now;
        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(PKG);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ActivityOptions o = ActivityOptions.makeBasic();
            o.setLaunchBounds(r);
            try { ActivityOptions.class.getMethod("setLaunchStackId", int.class).invoke(o, FREEFORM_STACK); }
            catch (Throwable t) { android.util.Log.w("GlassMapsBox", "no freeform stack option: " + t); }
            c.startActivity(i, o.toBundle());
            shown = true;
            android.util.Log.i("GlassMapsBox", "Google Maps in the box at " + r.toShortString());
            return true;
        } catch (Throwable t) {
            android.util.Log.w("GlassMapsBox", "couldn't open Google Maps in the box: " + t);
            return false;
        }
    }

    /** Puts Glass Home's own screen back in front (Maps goes behind it). */
    static void hide(Context c) {
        if (!shown) return;
        if (Boolean.TRUE.equals(Safety.reversing(c))) return;          // never bring anything over the reverse camera
        shown = false;
        try {
            Intent i = new Intent(c, MainActivity.class);
            // Start from the application context (not an Activity caller token): that reliably moves the
            // singleTask launcher's background task back over Google Maps instead of queuing a pending intent.
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("keep", true);                         // stay on the screen you're on
            Context appCtx = c.getApplicationContext();
            (appCtx != null ? appCtx : c).startActivity(i);
        } catch (Throwable ignored) {}
    }

    /** The screen area of the map box, minus its bottom strip (speed + the pill stay visible) and the dock. */
    static Rect boxRect(View box, int keepBottom) {
        int[] at = new int[2];
        box.getLocationOnScreen(at);
        int screenH = box.getRootView().getHeight();
        int bottom = Math.min(at[1] + box.getHeight(), screenH - Dock.heightPx() - Ui.dp(8)) - keepBottom;
        return new Rect(at[0], at[1], at[0] + box.getWidth(), Math.max(at[1] + Ui.dp(200), bottom));
    }

    private MapsWindow() {}
}
