package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

import java.util.TimeZone;

/**
 * Apple-style analog clock for the home screen: a white face (dark in Dark Mode) with the twelve numbers and
 * minute ticks, black hour and minute hands, and an orange second hand that sweeps smoothly (moved every
 * frame from the milliseconds, not ticking once a second). The face is drawn once into a bitmap; each frame only
 * draws the three hands, and it stops completely while the clock isn't on screen.
 */
final class AnalogClock extends View {
    private static final int ORANGE = 0xFFFF9500;

    private Bitmap face;
    private int faceSize = -1;
    private boolean faceDark;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG),
            hand = new Paint(Paint.ANTI_ALIAS_FLAG), sec = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Without the second hand it needs drawing only once a minute (the home screen's clock widget). */
    private final boolean still;

    AnalogClock(Context c) { this(c, false); }

    AnalogClock(Context c, boolean still) {
        super(c);
        this.still = still;
        hand.setStrokeCap(Paint.Cap.ROUND);
        sec.setStrokeCap(Paint.Cap.ROUND);
        sec.setColor(ORANGE);
    }

    @Override protected void onDraw(Canvas c) {
        int s = Math.min(getWidth(), getHeight());
        if (s <= 0) return;
        if (face == null || s != faceSize || faceDark != Theme.dark) {
            if (face != null) face.recycle();
            face = drawFace(s, Theme.dark);
            faceSize = s;
            faceDark = Theme.dark;
        }
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = s / 2f * 0.9f;
        c.drawBitmap(face, cx - s / 2f, cy - s / 2f, bmp);

        long now = System.currentTimeMillis();
        long local = now + TimeZone.getDefault().getOffset(now);
        float secs = (local % 60000L) / 1000f;                 // 0..60, with the milliseconds: a smooth sweep
        float mins = (local % 3600000L) / 60000f;
        float hours = (local % 43200000L) / 3600000f;

        int ink = faceDark ? 0xFFFFFFFF : 0xFF1C1C1E;
        hand.setColor(ink);
        // hour and minute hands: a thin stalk from the centre, then the thick blade (like Apple's)
        blade(c, cx, cy, hours * 30f, r * 0.50f, r * 0.055f, r * 0.11f);
        blade(c, cx, cy, mins * 6f, r * 0.80f, r * 0.045f, r * 0.11f);
        hand.setStrokeWidth(r * 0.045f);
        c.drawCircle(cx, cy, r * 0.07f, fill(ink));

        if (still) { c.drawCircle(cx, cy, r * 0.05f, fill(ORANGE)); return; }
        // second hand: thin orange line with a short tail, orange hub and a small pin
        double a = Math.toRadians(secs * 6f);
        float sx = (float) Math.sin(a), sy = (float) -Math.cos(a);
        sec.setStrokeWidth(Math.max(1.5f, r * 0.022f));
        c.drawLine(cx - sx * r * 0.18f, cy - sy * r * 0.18f, cx + sx * r * 0.88f, cy + sy * r * 0.88f, sec);
        c.drawCircle(cx, cy, r * 0.055f, fill(ORANGE));
        c.drawCircle(cx, cy, r * 0.022f, fill(faceDark ? 0xFF1C1C1E : 0xFFFFFFFF));

        if (isShown() && getWindowVisibility() == VISIBLE) postInvalidateOnAnimation();   // next frame
    }

    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Paint fill(int color) { fillP.setColor(color); return fillP; }

    /** A hand at angle deg: a thin stalk up to `stalk`, then a thick rounded blade out to `len`. */
    private void blade(Canvas c, float cx, float cy, float deg, float len, float thin, float stalk) {
        double a = Math.toRadians(deg);
        float dx = (float) Math.sin(a), dy = (float) -Math.cos(a);
        hand.setStrokeWidth(thin);
        c.drawLine(cx, cy, cx + dx * stalk, cy + dy * stalk, hand);
        hand.setStrokeWidth(thin * 2.4f);
        c.drawLine(cx + dx * stalk, cy + dy * stalk, cx + dx * len, cy + dy * len, hand);
    }

    /** The dial, drawn once: soft shadow, the face, 60 ticks (hours stronger) and the numbers 1 to 12. */
    private static Bitmap drawFace(int s, boolean dark) {
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float cx = s / 2f, cy = s / 2f, r = s / 2f * 0.9f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(cx, cy + s * 0.02f, s / 2f, new int[]{0x66000000, 0x33000000, 0x00000000},
                new float[]{0.86f, 0.92f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy + s * 0.02f, s / 2f, p);                          // shadow, so it lifts off the wallpaper
        p.setShader(null);
        p.setColor(dark ? 0xFF1C1C1E : 0xFFFFFFFF);
        c.drawCircle(cx, cy, r, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1, r * 0.012f));
        p.setColor(dark ? 0x33FFFFFF : 0x14000000);
        c.drawCircle(cx, cy, r, p);
        p.setStrokeCap(Paint.Cap.ROUND);
        int ink = dark ? 0xFFFFFFFF : 0xFF1C1C1E;
        for (int i = 0; i < 60; i++) {
            boolean hour = i % 5 == 0;
            double a = Math.toRadians(i * 6);
            float dx = (float) Math.sin(a), dy = (float) -Math.cos(a);
            float r1 = r * 0.93f, r0 = hour ? r * 0.84f : r * 0.88f;
            p.setStrokeWidth(hour ? r * 0.024f : r * 0.012f);
            p.setColor(hour ? ink : (dark ? 0x80FFFFFF : 0x801C1C1E));
            c.drawLine(cx + dx * r0, cy + dy * r0, cx + dx * r1, cy + dy * r1, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(ink);
        p.setTypeface(Ui.D_MED);
        p.setTextSize(r * 0.22f);
        p.setTextAlign(Paint.Align.CENTER);
        float off = -(p.ascent() + p.descent()) / 2f;
        for (int n = 1; n <= 12; n++) {
            double a = Math.toRadians(n * 30);
            c.drawText(String.valueOf(n), cx + (float) Math.sin(a) * r * 0.66f, cy - (float) Math.cos(a) * r * 0.66f + off, p);
        }
        return b;
    }

    @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) invalidate(); }
    @Override protected void onVisibilityChanged(View changed, int v) { super.onVisibilityChanged(changed, v); if (isShown()) invalidate(); }
    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (face != null) { face.recycle(); face = null; }
    }
}
