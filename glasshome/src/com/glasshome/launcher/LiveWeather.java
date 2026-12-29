package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;

import java.util.Calendar;
import java.util.Random;

/**
 * Weather that moves, like the iPhone's: a small live icon (home screen) and a live scene for the weather widget.
 * Sun rays turn, rain falls, clouds drift, stars twinkle, lightning flashes.
 */
final class LiveWeather {
    private LiveWeather() {}

    static boolean night(int glyph) {
        if (glyph == Glyphs.MOON || glyph == Glyphs.MOON_CLOUD) return true;
        if (glyph == Glyphs.SUN || glyph == Glyphs.SUN_CLOUD) return false;
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return h < 6 || h >= 19;
    }

    // ------------------------------------------------------------ the small live icon

    /** Drop-in for the weather GlyphView: same glyph / colour fields, but animated. */
    static final class Icon extends Ui.GlyphView {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Icon(Context c, int glyph, int color) { super(c, glyph, color); }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) * scale, x = (getWidth() - s) / 2f, y = (getHeight() - s) / 2f;
            double t = SystemClock.uptimeMillis() / 1000.0;
            c.save();
            c.translate(x, y);
            switch (glyph) {
                case Glyphs.SUN: sun(c, s, t, 0, 0, 1f); break;
                case Glyphs.MOON: moon(c, s, t); break;
                case Glyphs.SUN_CLOUD: sun(c, s * 0.62f, t, 0, 0, 1f); cloud(c, s, t, 0.30f, 0.38f, 0.70f); break;
                case Glyphs.MOON_CLOUD: Glyphs.draw(c, Glyphs.MOON, 0, 0, s * 0.62f, 0xFFE5E5EA); cloud(c, s, t, 0.30f, 0.38f, 0.70f); break;
                case Glyphs.RAIN: case Glyphs.STORM: rain(c, s, t, glyph == Glyphs.STORM); break;
                case Glyphs.SNOW: snowIcon(c, s, t); break;
                case Glyphs.DRIZZLE: drizzleIcon(c, s, t); break;
                case Glyphs.FOG: fog(c, s, t); break;
                default: cloud(c, s, t, 0.05f, 0.12f, 0.92f);
            }
            c.restore();
            // 1 GB units: with the weather itself on the screen this small icon rests, or the whole screen is put together again 15 times a second for it
            boolean rests = RainGL.lowRam(getContext()) && glyph != Glyphs.SUN && glyph != Glyphs.MOON;
            if (!rests && isShown() && getWindowVisibility() == VISIBLE) postInvalidateDelayed(66);
        }

        @Override protected void onWindowVisibilityChanged(int v) {
            super.onWindowVisibilityChanged(v);
            if (v == VISIBLE) invalidate();
        }

        private void sun(Canvas c, float s, double t, float ox, float oy, float k) {
            float cx = ox + s / 2f, cy = oy + s / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFD60A);
            float pulse = 1f + 0.05f * (float) Math.sin(t * 2.2);
            c.drawCircle(cx, cy, s * 0.2f * pulse, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(s * 0.075f);
            c.save();
            c.rotate((float) (t * 30 % 360), cx, cy);                  // rays turn slowly
            for (int i = 0; i < 8; i++) {
                c.save(); c.rotate(i * 45, cx, cy);
                c.drawLine(cx, cy - s * 0.42f, cx, cy - s * 0.32f, p);
                c.restore();
            }
            c.restore();
            p.setStyle(Paint.Style.FILL);
        }

        private void moon(Canvas c, float s, double t) {
            Glyphs.draw(c, Glyphs.MOON, s * 0.02f, s * 0.12f, s * 0.80f, color);
            float[][] st = {{0.80f, 0.16f, 0f}, {0.92f, 0.46f, 2.1f}, {0.70f, 0.04f, 4.0f}};
            for (float[] q : st) {
                float a = 0.25f + 0.75f * (0.5f + 0.5f * (float) Math.sin(t * 2.4 + q[2]));
                p.setColor(((int) (a * 255) << 24) | 0xFFFFFF);
                c.drawCircle(q[0] * s, q[1] * s, s * 0.045f, p);
            }
        }

        private void cloud(Canvas c, float s, double t, float ox, float oy, float k) {
            float dx = (float) Math.sin(t * 0.9) * s * 0.06f;             // drifts to and fro
            Glyphs.draw(c, Glyphs.CLOUD, ox * s + dx, oy * s, s * k, 0xFFF2F2F7);
        }

        private void rain(Canvas c, float s, double t, boolean storm) {
            Glyphs.draw(c, Glyphs.CLOUD, s * 0.06f, -s * 0.08f, s * 0.88f, 0xFFF2F2F7);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(s * 0.06f);
            p.setColor(0xFF64D2FF);
            for (int i = 0; i < 3; i++) {
                float ph = (float) ((t * 1.6 + i * 0.33) % 1.0);       // each drop falls and restarts
                float x = s * (0.32f + i * 0.18f) - ph * s * 0.06f, y = s * (0.62f + ph * 0.34f);
                p.setAlpha((int) (255 * (1f - ph * 0.8f)));
                c.drawLine(x, y, x - s * 0.04f, y + s * 0.11f, p);
            }
            p.setAlpha(255);
            if (storm && (t % 3.2) < 0.25) {                            // lightning flash
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFD60A);
                Path b = new Path();
                b.moveTo(s * 0.55f, s * 0.52f); b.lineTo(s * 0.42f, s * 0.74f); b.lineTo(s * 0.52f, s * 0.74f);
                b.lineTo(s * 0.44f, s * 0.96f); b.lineTo(s * 0.64f, s * 0.68f); b.lineTo(s * 0.54f, s * 0.68f); b.close();
                c.drawPath(b, p);
            }
            p.setStyle(Paint.Style.FILL);
        }

        private void snowIcon(Canvas c, float s, double t) {
            Glyphs.draw(c, Glyphs.CLOUD, s * 0.06f, -s * 0.08f, s * 0.88f, 0xFFF2F2F7);
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 4; i++) {
                float ph = (float) ((t * 0.55 + i * 0.25) % 1.0);       // flakes drift down slowly, swaying
                float x = s * (0.28f + i * 0.15f) + (float) Math.sin(t * 2 + i) * s * 0.03f, y = s * (0.6f + ph * 0.36f);
                p.setColor(((int) (255 * (1f - ph * 0.7f)) << 24) | 0xFFFFFF);
                c.drawCircle(x, y, s * 0.04f, p);
            }
        }

        private void drizzleIcon(Canvas c, float s, double t) {
            Glyphs.draw(c, Glyphs.CLOUD, s * 0.06f, -s * 0.08f, s * 0.88f, 0xFFF2F2F7);
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 4; i++) {
                float ph = (float) ((t * 1.0 + i * 0.27) % 1.0);        // small light drops, gentler than rain
                float x = s * (0.30f + i * 0.14f), y = s * (0.62f + ph * 0.32f);
                p.setColor(((int) (230 * (1f - ph * 0.8f)) << 24) | 0x64D2FF);
                c.drawCircle(x, y, s * 0.025f, p);
            }
        }

        private void fog(Canvas c, float s, double t) {
            Glyphs.draw(c, Glyphs.CLOUD, s * 0.05f, -s * 0.05f, s * 0.9f, 0xFFF2F2F7);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(s * 0.06f);
            p.setColor(0xCCF2F2F7);
            for (int i = 0; i < 2; i++) {
                float dx = (float) Math.sin(t * 1.2 + i * 1.7) * s * 0.07f;
                c.drawLine(s * 0.18f + dx, s * (0.80f + i * 0.13f), s * 0.82f + dx, s * (0.80f + i * 0.13f), p);
            }
            p.setStyle(Paint.Style.FILL);
        }
    }

    // ------------------------------------------------------------ shared moving parts

    /** A set of falling things (x, y in 0..1, size, speed, phase), created on first use. */
    static final class Particles {
        float[] a;
        final Random rnd = new Random(11);
        float[] get(int n) {
            if (a == null || a.length != n * 5) {
                a = new float[n * 5];
                for (int i = 0; i < n; i++) {
                    a[i * 5] = rnd.nextFloat(); a[i * 5 + 1] = rnd.nextFloat(); a[i * 5 + 2] = 0.5f + rnd.nextFloat();
                    a[i * 5 + 3] = 0.6f + rnd.nextFloat() * 0.6f; a[i * 5 + 4] = rnd.nextFloat() * 6.28f;
                }
            }
            return a;
        }
    }

    private static final Paint FX = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static Bitmap flakeBmp;
    private static final RectF flakeDst = new RectF();

    /** One six-arm crystal, drawn once and scaled. */
    static Bitmap snowflake() {
        if (flakeBmp != null) return flakeBmp;
        int s = 64;
        flakeBmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas b = new Canvas(flakeBmp);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setColor(0xFFFFFFFF);
        q.setStrokeCap(Paint.Cap.ROUND);
        q.setStrokeWidth(2.4f);
        float m = s / 2f;
        for (int k = 0; k < 6; k++) {
            double a = Math.PI / 3 * k;
            float ex = m + (float) Math.cos(a) * m * 0.86f, ey = m + (float) Math.sin(a) * m * 0.86f;
            b.drawLine(m, m, ex, ey, q);
            float bx = m + (float) Math.cos(a) * m * 0.5f, by = m + (float) Math.sin(a) * m * 0.5f;
            b.drawLine(bx, by, bx + (float) Math.cos(a + 0.6) * m * 0.22f, by + (float) Math.sin(a + 0.6) * m * 0.22f, q);
            b.drawLine(bx, by, bx + (float) Math.cos(a - 0.6) * m * 0.22f, by + (float) Math.sin(a - 0.6) * m * 0.22f, q);
        }
        q.setStyle(Paint.Style.FILL);
        b.drawCircle(m, m, 2.2f, q);
        return flakeBmp;
    }

    /** Snowflakes drifting down, swaying. k scales their size. */
    static void snow(Canvas c, float l, float t, float w, float h, float dt, Particles ps, float k) {
        float[] a = ps.get(36);
        double now = SystemClock.uptimeMillis() / 1000.0;
        Bitmap flake = snowflake();
        FX.setStyle(Paint.Style.FILL);
        FX.setFilterBitmap(true);
        for (int i = 0; i < a.length; i += 5) {
            a[i + 1] += dt * 0.07f * a[i + 3];
            if (a[i + 1] > 1.05f) { a[i + 1] = -0.05f; a[i] = ps.rnd.nextFloat(); }
            float x = l + (a[i] + 0.015f * (float) Math.sin(now * 0.8 + a[i + 4])) * w, y = t + a[i + 1] * h;
            float s = Math.max(5f, 9f * k * a[i + 2]);
            c.save();
            c.translate(x, y);
            c.rotate((float) (now * 12 + a[i + 4] * 40));
            flakeDst.set(-s, -s, s, s);
            FX.setAlpha((int) (150 + 80 * a[i + 2] / 1.5f));
            c.drawBitmap(flake, null, flakeDst, FX);
            c.restore();
        }
        FX.setAlpha(255);
    }

    /** Drizzle: fine, short, sparse drops falling gently. */
    static void drizzle(Canvas c, float l, float t, float w, float h, float dt, Particles ps, float k) {
        float[] a = ps.get(35);
        FX.setStyle(Paint.Style.STROKE);
        FX.setStrokeCap(Paint.Cap.ROUND);
        FX.setStrokeWidth(Math.max(1f, 1.6f * k * (w > 900 ? 1.5f : 1f)));
        for (int i = 0; i < a.length; i += 5) {
            a[i + 1] += dt * 0.45f * a[i + 3];
            if (a[i + 1] > 1.05f) { a[i + 1] = -0.05f; a[i] = ps.rnd.nextFloat(); }
            float x = l + a[i] * w, y = t + a[i + 1] * h, len = h * 0.025f * a[i + 2];
            FX.setColor(0x55DDEBFF);
            c.drawLine(x, y, x + len * 0.15f, y - len, FX);
        }
        FX.setStyle(Paint.Style.FILL);
    }

    /** A jagged lightning bolt with a glow, a flash of the sky, then a short second flicker — every few seconds. */
    /**
     * Lightning like the iOS Weather app. A strike is not one flash: the cloud first glows from inside, then a
     * jagged bolt with forked branches drops out of it, and the same channel flickers three or four times
     * (return strokes) before an afterglow dies away. Sometimes only the clouds light up (sheet lightning).
     * The bolt is drawn as a few strokes of falling width and rising brightness, so it glows without blur.
     */
    static final class Bolt {
        private final Random rnd = new Random();
        private volatile long at;
        private long next;
        /** Which strike this is, where across the sky (0..1), and for how long its leader feels its way down before it lights up. */
        volatile int id;
        volatile float x = 0.5f;
        static final int LEADER_MS = 110;
        private volatile float storm;                                // 0 = no thunderstorm: no lightning at all
        private final Path main = new Path(), forks = new Path();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] pulse = new float[24];                 // start ms, length ms, strength (up to 9)
        private int pulses;
        private float ox, oy, ox2, oy2;                   // where it leaves the cloud; a second patch of cloud that lights up
        private boolean sheet;
        private final float[] pts = new float[2 * 65];
        private static Bitmap halo;
        private final RectF dst = new RectF();
        private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.ColorFilter cold =
                new android.graphics.PorterDuffColorFilter(0xFFE6ECFF, android.graphics.PorterDuff.Mode.SRC_IN);

        /**
         * Storm power 0..1 from the live weather (see {@link WeatherNow}): sets how often strikes come and how
         * strong they are. 0 switches lightning off completely (clear sky, plain rain, snow, fog).
         */
        void setStorm(float p) {
            p = p <= 0.02f ? 0f : Math.min(1f, p);
            if (p == storm) return;
            boolean was = storm > 0f;
            storm = p;
            if (p == 0f) { at = 0; next = 0; pulses = 0; }
            else if (!was || next == 0) next = SystemClock.uptimeMillis() + (long) (450 + rnd.nextFloat() * 900 * (1.25f - p));
        }

        boolean active() { return storm > 0f; }
        /** Lights up a cloud from inside but never leaves it. */
        boolean sheet() { return sheet; }
        /** Milliseconds since this strike began, -1 before the first. */
        long age() { return at == 0 ? -1 : SystemClock.uptimeMillis() - at; }

        /** How bright the strike is right now (0 = dark): the icons, glass, sky and scene light up with it. */
        float level() {
            if (at == 0 || storm <= 0f) return 0f;
            return strength(SystemClock.uptimeMillis() - at);
        }

        private float strength(long e) {
            float s = 0f;
            for (int k = 0; k < pulses; k++) {
                float st = pulse[k * 3], len = pulse[k * 3 + 1], amp = pulse[k * 3 + 2];
                if (e < st || e >= st + len) continue;
                float f = (e - st) / len;                                  // snaps on, dies away
                s = Math.max(s, amp * (f < 0.12f ? f / 0.12f : (1f - f) * (1f - f) / 0.7744f));
            }
            return s;
        }

        /** Natural gaps: mostly a few seconds, sometimes a lull, now and then two strikes close together. */
        private long nextWait() {
            float p = Math.max(0.2f, storm);
            float mean = 4.2f + (float) Math.pow(1f - p, 1.4f) * 18f;  // power 1: ~4 s, .7: ~7.5 s, .4: ~13 s
            float u = Math.max(0.04f, rnd.nextFloat());
            float gap = -mean * (float) Math.log(u);                  // exponential: clustered, never metronomic
            gap = Math.max(1.1f, Math.min(gap, mean * 2.6f));
            if (rnd.nextFloat() < 0.08f + 0.12f * p) gap = Math.min(gap, 0.35f + rnd.nextFloat() * (0.55f + 0.9f * p));
            return (long) (gap * 1000f);
        }

        /**
         * Advances the storm clock and starts a strike when one is due. Drawn bolts call this themselves;
         * a lightning flash that is only read (wet glass, transparent overlay) can pump it directly.
         */
        void pump(float l, float t, float w, float h) {
            if (storm <= 0f) { next = 0; return; }
            long now = SystemClock.uptimeMillis();
            if (next == 0) {
                next = now + (long) (500 + rnd.nextFloat() * 900 * (1.3f - storm));
                return;
            }
            if (now >= next) {
                next = now + nextWait();
                strike(l, t, w, h);
                id++;
                android.util.Log.i("GlassHome", "lightning " + id + (sheet ? " in the cloud" : " to the ground"));
                at = now;                                          // published after the strokes are ready
            }
        }

        private void strike(float l, float t, float w, float h) {
            float p = Math.max(0.2f, storm);
            sheet = rnd.nextFloat() < 0.52f - 0.20f * p;               // strong storms reach the ground more often
            float amp = 0.56f + 0.44f * p;
            x = 0.10f + rnd.nextFloat() * 0.80f;
            ox = l + w * x;
            oy = t + h * 0.08f;
            ox2 = l + w * (0.1f + rnd.nextFloat() * 0.8f);
            oy2 = t + h * (0.03f + rnd.nextFloat() * 0.1f);
            pulses = 0;                                                // the flicker: several return strokes
            float when = sheet ? 0 : LEADER_MS;
            int n = sheet ? 2 + (p > 0.85f ? 1 : 0) : 2 + (int) (p * 2.2f) + rnd.nextInt(2);
            for (int k = 0; k < n; k++) {
                pulse[pulses * 3] = when;
                pulse[pulses * 3 + 1] = 105 + rnd.nextInt(150);
                pulse[pulses * 3 + 2] = (k == 0 ? 1f : 0.5f + rnd.nextFloat() * 0.45f) * amp * (sheet ? 0.62f : 1f);
                pulses++;
                when += 120 + rnd.nextInt(195);
            }
            pulse[pulses * 3] = when - 40;                             // the afterglow
            pulse[pulses * 3 + 1] = 800 + rnd.nextInt(700);        // a long afterglow
            pulse[pulses * 3 + 2] = (sheet ? 0.22f : 0.34f) * (0.75f + 0.45f * p);
            pulses++;
            main.rewind();
            forks.rewind();
            if (sheet) return;
            float ex = ox + (rnd.nextFloat() - 0.5f) * w * (0.28f + 0.12f * p), ey = t + h * (0.84f + rnd.nextFloat() * 0.16f);
            int m = jag(ox, oy, ex, ey, w * 0.09f, 64);                    // the main channel
            main.moveTo(pts[0], pts[1]);
            for (int i = 1; i <= m; i++) main.lineTo(pts[i * 2], pts[i * 2 + 1]);
            float[] mainPts = pts.clone();
            int nf = 2 + rnd.nextInt(3 + (int) (p * 2f));                  // forks off it, the upper ones longer
            for (int f = 0; f < nf; f++) {
                int at = 4 + rnd.nextInt(m * 2 / 3);
                float bx = mainPts[at * 2], by = mainPts[at * 2 + 1];
                float len = h * (0.12f + rnd.nextFloat() * 0.22f) * (1f - at / (float) m * 0.6f);
                float ang = (float) Math.toRadians((rnd.nextBoolean() ? 1 : -1) * (20 + rnd.nextInt(40)));
                float fx = bx + (float) Math.sin(ang) * len, fy = by + (float) Math.cos(ang) * len;
                int k = jag(bx, by, fx, fy, len * 0.18f, 16);
                forks.moveTo(pts[0], pts[1]);
                for (int i = 1; i <= k; i++) forks.lineTo(pts[i * 2], pts[i * 2 + 1]);
                if (rnd.nextFloat() < 0.5f) {                              // and a fork off the fork
                    int j = 3 + rnd.nextInt(k - 4);
                    float gx = pts[j * 2], gy = pts[j * 2 + 1], gl = len * 0.45f;
                    float ga = ang + (float) Math.toRadians((rnd.nextBoolean() ? 1 : -1) * (25 + rnd.nextInt(25)));
                    int q = jag(gx, gy, gx + (float) Math.sin(ga) * gl, gy + (float) Math.cos(ga) * gl, gl * 0.2f, 8);
                    forks.moveTo(pts[0], pts[1]);
                    for (int i = 1; i <= q; i++) forks.lineTo(pts[i * 2], pts[i * 2 + 1]);
                }
            }
        }

        /** A jagged line from (x1,y1) to (x2,y2) in n pieces (a power of 2): each midpoint pushed sideways, less each time. */
        private int jag(float x1, float y1, float x2, float y2, float spread, int n) {
            pts[0] = x1; pts[1] = y1; pts[n * 2] = x2; pts[n * 2 + 1] = y2;
            float dx = x2 - x1, dy = y2 - y1, len = (float) Math.sqrt(dx * dx + dy * dy) + 1e-3f;
            float nx = -dy / len, ny = dx / len;
            for (int step = n; step > 1; step /= 2) {
                for (int i = 0; i < n; i += step) {
                    int mid = i + step / 2;
                    float off = (rnd.nextFloat() - 0.5f) * spread;
                    pts[mid * 2] = (pts[i * 2] + pts[(i + step) * 2]) / 2f + nx * off;
                    pts[mid * 2 + 1] = (pts[i * 2 + 1] + pts[(i + step) * 2 + 1]) / 2f + ny * off;
                }
                spread *= 0.55f;
            }
            return n;
        }

        void draw(Canvas c, float l, float t, float w, float h) {
            pump(l, t, w, h);
            if (at == 0) return;
            float on = level();
            if (on <= 0.005f) return;
            float pwr = Math.max(0.2f, storm);
            float k = Math.min(1f, w / Ui.dp(500));                        // thinner in the small widget
            p.setStyle(Paint.Style.FILL);
            p.setColor(((int) (Math.min(1f, on) * 0x42) << 24) | 0xDCE6FF);  // the whole sky lights up, a cold white
            c.drawRect(l, t, l + w, t + h / 0.74f, p);
            if (halo == null) halo = WeatherLayer.softDisc(128, 0f);
            bmp.setColorFilter(cold);
            bmp.setAlpha(Math.min(255, (int) (on * 195)));                  // the cloud glows from inside where it strikes
            float r = w * (0.40f + 0.10f * pwr);
            dst.set(ox - r, oy - r * 0.72f, ox + r, oy + r * 0.72f);
            c.drawBitmap(halo, null, dst, bmp);
            bmp.setAlpha(Math.min(255, (int) (on * 130)));
            r = w * 0.25f;
            dst.set(ox2 - r, oy2 - r * 0.62f, ox2 + r, oy2 + r * 0.62f);
            c.drawBitmap(halo, null, dst, bmp);
            bmp.setColorFilter(null);
            if (sheet) return;
            float b = Math.min(1f, on * (1.25f + 0.35f * pwr));             // the bolt itself stays bright a bit longer
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            stroke(c, forks, b * 0.7f, k, 0.6f);
            stroke(c, main, b, k, 0.85f + 0.30f * pwr);
            p.setStyle(Paint.Style.FILL);
        }

        /** Wide and faint, then narrower and brighter, then a white-hot core: a glow without any blur. */
        private void stroke(Canvas c, Path path, float b, float k, float width) {
            float[][] layers = {{30, 0.07f}, {13, 0.18f}, {6f, 0.4f}, {2.8f, 0.9f}, {1.3f, 1f}};
            for (int i = 0; i < layers.length; i++) {
                int col = i < 3 ? 0x9FB4FF : i == 3 ? 0xE8EEFF : 0xFFFFFF;
                p.setColor(((int) (Math.min(1f, b * layers[i][1]) * 255) << 24) | col);
                p.setStrokeWidth(Math.max(0.8f, Ui.dp(layers[i][0]) * k * width));
                c.drawPath(path, p);
            }
        }
    }

    // ------------------------------------------------------------ the live scene inside the weather widget

    /** Paints the sky behind the widget's text: colour by weather and time, plus the moving weather itself. */
    static final class Scene {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random(3);
        private float[] drops;
        private final float[][] stars = new float[22][3];
        private final float[][] clouds = {{0.10f, 0.20f, 0.55f}, {0.70f, 0.08f, 0.65f}, {1.05f, 0.30f, 0.50f}};
        private long last;
        private final Particles parts = new Particles();
        private final Bolt bolt = new Bolt();

        Scene() { for (float[] q : stars) { q[0] = rnd.nextFloat(); q[1] = rnd.nextFloat() * 0.6f; q[2] = rnd.nextFloat() * 6.28f; } }

        /** still: Weather Effects are off, so the card keeps its sky but nothing moves or falls. */
        void draw(Canvas c, RectF r, float radius, int glyph, boolean still) {
            long now = still ? 0 : SystemClock.uptimeMillis();
            float dt = still ? 0f : last == 0 ? 0.03f : Math.min(0.1f, (now - last) / 1000f);
            last = now;
            double t = now / 1000.0;
            boolean night = night(glyph), rain = glyph == Glyphs.RAIN || glyph == Glyphs.STORM;
            boolean snow = glyph == Glyphs.SNOW, drizzle = glyph == Glyphs.DRIZZLE;
            boolean cloudy = glyph == Glyphs.CLOUD || glyph == Glyphs.FOG || rain || snow || drizzle;
            int top, bottom;
            if (glyph == Glyphs.STORM) { top = night ? 0xFF14171F : 0xFF33394A; bottom = night ? 0xFF262B38 : 0xFF525A6E; }
            else if (snow) { top = night ? 0xFF2A3344 : 0xFF8FA3B8; bottom = night ? 0xFF3D4759 : 0xFFC3D0DD; }
            else if (rain || drizzle) { top = night ? 0xFF1F2630 : 0xFF4A5868; bottom = night ? 0xFF2E3846 : 0xFF6D7C8C; }
            else if (cloudy) { top = night ? 0xFF1E2636 : 0xFF5F7A98; bottom = night ? 0xFF323E55 : 0xFF8AA3BD; }
            else { top = night ? 0xFF0B1430 : 0xFF2F7FD6; bottom = night ? 0xFF22305A : 0xFF6CB2EE; }
            c.save();
            Path clip = new Path();
            clip.addRoundRect(r, radius, radius, Path.Direction.CW);
            c.clipPath(clip);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(r, p);
            p.setShader(null);
            float w = r.width(), h = r.height();
            if (!cloudy && !night) {                                         // sun glow, top right, breathing
                float br = 0.85f + 0.15f * (float) Math.sin(t * 0.9);
                p.setShader(new RadialGradient(r.right - w * 0.12f, r.top + h * 0.12f, h * 0.75f,
                        new int[]{((int) (0x90 * br) << 24) | 0xFFE9A8, 0x40FFC04D, 0x00FFC04D}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(r, p);
                p.setShader(null);
            }
            if (night && !rain) {                                            // twinkling stars
                for (float[] q : stars) {
                    float a = 0.2f + 0.8f * (0.5f + 0.5f * (float) Math.sin(t * 1.6 + q[2]));
                    p.setColor(((int) (a * 200) << 24) | 0xFFFFFF);
                    c.drawCircle(r.left + q[0] * w, r.top + q[1] * h, Math.max(1.2f, h * 0.008f), p);
                }
            }
            if (cloudy || glyph == Glyphs.SUN_CLOUD || glyph == Glyphs.MOON_CLOUD) {   // drifting clouds
                int col = night ? 0x33FFFFFF : rain ? 0x40E6EBF0 : 0x59FFFFFF;
                for (float[] cl : clouds) {
                    cl[0] += dt * 0.035f;
                    if (cl[0] - cl[2] > 1.2f) cl[0] = -cl[2];
                    float cx = r.left + cl[0] * w, cy = r.top + cl[1] * h, rr = cl[2] * w * 0.5f;
                    p.setShader(new RadialGradient(cx, cy, rr, col, col & 0x00FFFFFF, Shader.TileMode.CLAMP));
                    c.save(); c.scale(1f, 0.5f, cx, cy); c.drawCircle(cx, cy, rr, p); c.restore();
                }
                p.setShader(null);
            }
            if (rain && !still) {                                            // falling rain
                if (drops == null) {
                    drops = new float[40 * 4];
                    for (int i = 0; i < 40; i++) {
                        drops[i * 4] = rnd.nextFloat() * 1.2f; drops[i * 4 + 1] = rnd.nextFloat();
                        drops[i * 4 + 2] = 0.05f + rnd.nextFloat() * 0.05f; drops[i * 4 + 3] = 1.1f + rnd.nextFloat() * 0.8f;
                    }
                }
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(Math.max(1.5f, h * 0.008f));
                p.setColor(0x66D8E8FF);
                for (int i = 0; i < drops.length; i += 4) {
                    drops[i + 1] += drops[i + 3] * dt;
                    drops[i] -= drops[i + 3] * dt * 0.15f;
                    if (drops[i + 1] > 1.05f) { drops[i + 1] = -0.1f; drops[i] = rnd.nextFloat() * 1.2f; }
                    float x = r.left + drops[i] * w, y = r.top + drops[i + 1] * h, len = drops[i + 2] * h;
                    c.drawLine(x, y, x + len * 0.15f, y - len, p);
                }
                p.setStyle(Paint.Style.FILL);
                if (glyph == Glyphs.STORM) {                                    // a real lightning bolt, as strong as the storm
                    WeatherNow.State ws = WeatherNow.current();
                    bolt.setStorm(ws.storm() ? ws.stormPower : 0f);
                    bolt.draw(c, r.left, r.top, w, h * 0.9f);
                } else bolt.setStorm(0f);
            }
            if (snow && !still) snow(c, r.left, r.top, w, h, dt, parts, h / 380f);
            if (drizzle && !still) drizzle(c, r.left, r.top, w, h, dt, parts, h / 600f);
            c.restore();
        }
    }
}
