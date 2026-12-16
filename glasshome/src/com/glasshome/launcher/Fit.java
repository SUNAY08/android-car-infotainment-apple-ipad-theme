package com.glasshome.launcher;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Point;
import android.util.DisplayMetrics;
import android.view.WindowManager;

/**
 * Makes the whole theme fit any head-unit screen. Everything was designed on a 1280 x 720 screen at 160 dpi,
 * so the layout is drawn as if the screen were that size and then scaled to the real one:
 * 1024 x 600 -> 0.8, 1280 x 720 -> 1 (no change), 1920 x 720 -> 1 (more room at the sides),
 * 2000 x 1200 -> 1.56. Units that report a wrong dpi (for example 1280 x 720 at 240 dpi) look right too.
 * 3840 x 2160 (4K) -> 3. Text follows the same scale, times the font size picked in Android settings (up to
 * {@link #MAX_FONT}: a bigger one would push text out of its card).
 */
final class Fit {
    private Fit() {}

    static final float BASE_W = 1280f, BASE_H = 720f;
    private static final float MIN_SCALE = 0.2f, MAX_SCALE = 12f;
    private static final float MIN_FONT = 0.85f, MAX_FONT = 1.1f;
    static float scale = 1f;
    /** The font size picked in Android settings, kept within what the layout has room for. */
    static float font = 1f;

    /** The room the window really got on a screen of {@link #screenW} x {@link #screenH}, if it was less than all of it. */
    private static int windowW, windowH, screenW, screenH;

    /**
     * Tells Fit how big the laid-out window is. A bar that can't be hidden or a camera notch can leave less than the
     * whole screen. Returns true if the theme has to be built again, smaller, to fit in.
     */
    static boolean window(int w, int h) {
        if (w <= 0 || h <= 0 || w < h) return false;
        windowW = w;
        windowH = h;
        return scaleFor(w, h) < scale * 0.99f;
    }

    private static float scaleFor(int w, int h) {
        return Math.min(Math.max(w, h) / BASE_W, Math.min(w, h) / BASE_H);
    }

    /** Works out the scale from the real screen size and puts it into the app's resources. Call before building views. */
    static float apply(Context c) {
        int w, h;
        try {
            Point p = new Point();
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealSize(p);
            w = p.x; h = p.y;
        } catch (Throwable t) {
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            w = dm.widthPixels; h = dm.heightPixels;
        }
        if (w != screenW || h != screenH) {              // another screen size: what we knew about the window is void
            screenW = w;
            screenH = h;
            windowW = windowH = 0;
        }
        float s = scaleFor(w, h);
        if (windowW > 0) s = Math.min(s, scaleFor(windowW, windowH));
        if (!(s >= MIN_SCALE && s <= MAX_SCALE)) s = c.getResources().getDisplayMetrics().density;   // a strange screen: keep Android's
        scale = s;
        set(c.getResources(), s);
        try { set(c.getApplicationContext().getResources(), s); } catch (Throwable ignored) {}
        return s;
    }

    private static void set(Resources r, float s) {
        DisplayMetrics dm = r.getDisplayMetrics();
        float f = r.getConfiguration().fontScale;
        font = f > 0 ? Math.max(MIN_FONT, Math.min(MAX_FONT, f)) : 1f;
        dm.density = s;
        dm.scaledDensity = s * font;
        dm.densityDpi = Math.round(160 * s);
    }
}
