package com.glasshome.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Gesture hints on the running Screen Saver, low on the screen so the face stays clear:
 *   - vertical:   a down arrow that keeps sliding down, "Swipe Down for Next Screensaver" (up goes back),
 *   - horizontal: left and right arrows sliding gently outwards, "Swipe Left / Right to Explore Variations".
 * Every day they start fresh: each shows (6 s, fading in and out) whenever the Screen Saver opens, until that swipe
 * has been done that day. The next day they come back. "Gesture Tips" in the Screen Saver page shows both again now.
 * Doing a swipe while its hint is up fades that hint at once. It takes no touches, so every swipe works under it.
 */
final class SaverGuide extends View {
    private static final String PREFS = "saverguide", KEY_V = "vertical_done", KEY_H = "horizontal_done";
    private static final float SHOW_S = 6f, FADE_IN = 0.4f, FADE_OUT = 0.6f, BEAT = 1.4f, GONE_S = 0.35f;

    private static SaverGuide current;

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
    }

    /** Done today? (Stored as the day it was done, so tomorrow it is "not yet" again.) */
    private static boolean doneToday(Context c, String key) {
        try { return today().equals(prefs(c).getString(key, "")); } catch (ClassCastException e) { return false; }   // 1.8 test builds kept a yes/no
    }

    /** Anything left to show today? */
    static boolean wanted(Context c) { return !doneToday(c, KEY_V) || !doneToday(c, KEY_H); }

    /** "Gesture Tips": show both hints again. */
    static void reset(Context c) { prefs(c).edit().remove(KEY_V).remove(KEY_H).apply(); }

    /** A swipe that really did something: that hint is done for today, and leaves the screen now. */
    static void learned(Context c, boolean vertical) {
        prefs(c).edit().remove(vertical ? KEY_V : KEY_H).putString(vertical ? KEY_V : KEY_H, today()).apply();
        SaverGuide g = current;
        if (g != null) g.drop(vertical);
    }

    static void show(FrameLayout over, int style) {
        Context c = over.getContext();
        SaverGuide g = new SaverGuide(c, !doneToday(c, KEY_V), !doneToday(c, KEY_H));
        current = g;
        over.addView(g, new FrameLayout.LayoutParams(-1, -1));
    }

    /** Takes the hints away at once (e.g. the Screen Saver was locked while they were up). */
    static void hideNow() {
        SaverGuide g = current;
        current = null;
        if (g != null && g.getParent() instanceof ViewGroup) ((ViewGroup) g.getParent()).removeView(g);
    }

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path chev = new Path();
    private final long t0 = SystemClock.uptimeMillis();
    private final boolean showV, showH;
    private long goneV = -1, goneH = -1;     // when that hint was learned while on screen (uptime ms)

    private SaverGuide(Context c, boolean v, boolean h) {
        super(c);
        showV = v;
        showH = h;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (Paint p : new Paint[]{line, glow}) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(0xFFFFFFFF);
        }
        text.setTypeface(Ui.MED);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(0xFFFFFFFF);
    }

    private void drop(boolean vertical) {
        long now = SystemClock.uptimeMillis();
        if (vertical && goneV < 0) goneV = now;
        if (!vertical && goneH < 0) goneH = now;
    }

    @Override public boolean onTouchEvent(MotionEvent e) { return false; }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (current == this) current = null;
    }

    /** 0..1: fade in, hold, fade out, or fade away early once learned. */
    private float alpha(float t, long gone) {
        float a = Math.max(0f, Math.min(1f, Math.min(t / FADE_IN, (SHOW_S - t) / FADE_OUT)));
        if (gone >= 0) a *= Math.max(0f, 1f - (SystemClock.uptimeMillis() - gone) / (GONE_S * 1000f));
        return a;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w < 2 || h < 2) return;
        float t = (SystemClock.uptimeMillis() - t0) / 1000f;
        float av = showV ? alpha(t, goneV) : 0f, ah = showH ? alpha(t, goneH) : 0f;
        if (t > SHOW_S || (av <= 0f && ah <= 0f && t > FADE_IN)) {
            // Never detach inside a draw pass (it corrupts the display list on Android 9+): let the frame finish first
            final View self = this;
            post(new Runnable() {
                @Override public void run() {
                    if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(self);
                }
            });
            return;
        }
        postInvalidateOnAnimation();
        float u = Math.min(w / Fit.BASE_W, h / Fit.BASE_H);
        float cx = w / 2f;
        line.setStrokeWidth(3.2f * u);
        glow.setStrokeWidth(9f * u);                         // the glow: a wide, faint stroke under the line (no blur: stays smooth)
        text.setTextSize(19 * u);
        text.setShadowLayer(10 * u, 0, 0, 0xB0000000);       // readable on light faces too

        // the horizontal hint is lowest; the vertical one sits above it (or takes its place when it is alone)
        float hy = h - 48 * u, vy = showH ? h - 100 * u : hy;

        if (av > 0f) {                                       // a down arrow sliding down, with a fainter echo above it
            float k = (t % BEAT) / BEAT, fall = ease(k);
            float top = vy - 92 * u, bottom = vy - 40 * u, ay = top + (bottom - top) * fall;
            float a = av * (float) Math.sin(Math.PI * Math.min(1f, k * 1.1f));
            chevron(c, cx, ay - 15 * u, 2, 11 * u, a * 0.45f);
            chevron(c, cx, ay, 2, 15 * u, a);
            label(c, "Swipe Down for Next Screensaver", cx, vy, av);
        }
        if (ah > 0f) {                                       // left and right arrows sliding outwards
            float k2 = ((t + BEAT / 2f) % BEAT) / BEAT, slide = ease(k2) * 16 * u;
            float a2 = ah * (0.45f + 0.55f * (float) Math.sin(Math.PI * k2));
            String s = "Swipe Left / Right to Explore Variations";
            float half = text.measureText(s) / 2f + 34 * u, mid = hy - 6.5f * u;
            chevron(c, cx - half - slide, mid, -1, 12 * u, a2);
            chevron(c, cx + half + slide, mid, 1, 12 * u, a2);
            label(c, s, cx, hy, ah);
        }
    }

    /** One arrow head with a soft glow. dir: 2 = down, -1 = left, 1 = right. */
    private void chevron(Canvas c, float x, float y, int dir, float s, float a) {
        if (a <= 0.01f) return;
        chev.reset();
        if (dir == 2) { chev.moveTo(x - s, y - s * 0.6f); chev.lineTo(x, y + s * 0.4f); chev.lineTo(x + s, y - s * 0.6f); }
        else { chev.moveTo(x - dir * s * 0.5f, y - s); chev.lineTo(x + dir * s * 0.5f, y); chev.lineTo(x - dir * s * 0.5f, y + s); }
        glow.setAlpha(Math.round(55 * a));
        c.drawPath(chev, glow);
        line.setAlpha(Math.round(235 * a));
        c.drawPath(chev, line);
    }

    private void label(Canvas c, String s, float x, float y, float a) {
        text.setAlpha(Math.round(200 * a));
        c.drawText(s, x, y, text);
    }

    private static float ease(float x) { x = Math.max(0f, Math.min(1f, x)); return 1f - (1f - x) * (1f - x) * (1f - x); }
}
