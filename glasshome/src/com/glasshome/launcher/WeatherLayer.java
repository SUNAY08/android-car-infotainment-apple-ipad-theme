package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * Live weather over the wallpaper, like iOS: falling rain, drifting clouds,
 * stars on a clear night, haze in fog. Light on the CPU: few elements, low frame rate, and it stops whenever
 * the home screen isn't on show.
 */
final class WeatherLayer extends View {
    static final int NONE = 0, SUN = 1, CLEAR_NIGHT = 2, CLOUDS = 3, RAIN = 4, STORM = 5, FOG = 6, SNOW = 7, DRIZZLE = 8;

    private int mode = NONE;
    private boolean partly, night, paused, hail;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random rnd = new Random(7);
    private final LiveWeather.Particles flakes = new LiveWeather.Particles();
    final LiveWeather.Bolt bolt = new LiveWeather.Bolt();
    private final float[][] stars = new float[64][4];          // x, y, phase, size
    // x, y (fractions of the screen), width (fraction), speed: a few cloud banks at different depths
    private final float[][] clouds = {{0.10f, 0.12f, 0.42f, 0.010f}, {0.52f, 0.05f, 0.55f, 0.006f}, {0.88f, 0.20f, 0.38f, 0.013f},
            {-0.25f, 0.30f, 0.30f, 0.017f}};
    private long shootAt, shootNext;
    private float sx, sy, sdx, sdy;
    private long lastFrame;

    WeatherLayer(Context c) {
        super(c);
        setWillNotDraw(false);
        for (float[] s : stars) {
            s[0] = rnd.nextFloat(); s[1] = rnd.nextFloat() * 0.6f; s[2] = rnd.nextFloat() * 6.28f;
            float k = rnd.nextFloat();
            s[3] = k > 0.9f ? 3.2f : k > 0.65f ? 2.2f : 1.4f;     // a few big bright ones, many small
        }
    }

    /** Applies the shared live weather: mode, automatic intensity and thunderstorm power (also lights the rain). */
    void set(WeatherNow.State s) {
        boolean wasNight = night;
        night = !s.day;
        partly = s.code == 1 || s.code == 2;
        int code = s.code, m;
        if (s.kind == WeatherNow.RAIN) {
            if (s.storm()) m = STORM;
            else if (s.grade == WeatherNow.G_DRIZZLE) m = DRIZZLE;
            else m = RAIN;
        } else if (s.kind == WeatherNow.SNOW) m = SNOW;
        else if (code <= 2) m = s.day ? SUN : CLEAR_NIGHT;
        else if (code == 3) m = CLOUDS;
        else if (code == 45 || code == 48) m = FOG;
        else m = CLOUDS;
        hail = code == 96 || code == 99;
        // automatic intensity straight from the weather: drizzle ~0.15 .. heavy ~0.92, thunderstorm ~0.84-1
        float lv = s.strength;
        boolean changed = m != mode || lv != level || wasNight != night;
        level = lv;
        mode = m;
        bolt.setStorm(s.storm() ? s.stormPower : 0f);                      // clear sky / rain / snow: no lightning
        invalidate();
        if (changed && front != null) front.changed();
        if (mood != null) mood.run();                   // the wallpaper takes on the weather's light
    }

    /** From an Open-Meteo weather code and whether the sun is up; also shown as the shared weather until the next real reading. */
    void set(int code, boolean isDay) {
        set(WeatherNow.preview(new WeatherNow.Sample(code, isDay)));
    }

    Runnable mood;
    private float level = 0.7f;
    /** Automatic precipitation strength 0..1 (drizzle very light .. heavy, thunderstorm dense). */
    float level() { return level; }
    int mode() { return mode; }
    boolean night() { return night; }
    boolean hail() { return hail; }
    WeatherFront front;

    /** Weather codes as Open-Meteo sends them: anything else falls back to clouds. */
    private static final int[] DEMO = {3, 63, 95, 96, 73, 45, 0, 1};
    private static final String[] DEMO_NAMES = {"Clouds", "Rain", "Thunderstorm", "Hail storm", "Snow", "Fog", "Clear night", "Sun"};
    private int demo = -1;

    /**
     * Long-press on the weather: step through every effect, to see how each looks. After the last one, or with a tap, the
     * real weather is back; it also returns by itself with the next update. null = real weather now.
     */
    String demoNext() {
        if (++demo >= DEMO.length) { demoEnd(); return null; }
        set(DEMO[demo], DEMO[demo] != 0);
        return DEMO_NAMES[demo];
    }

    boolean demoing() { return demo >= 0 && WeatherNow.previewing(); }

    /** Back to the real weather, at once. */
    void demoEnd() {
        demo = -1;
        set(WeatherNow.preview(null));
    }

    /** The live sky behind the window ({@link RainGL}) shows all of this already: nothing to draw here. */
    private boolean glassSky;
    void glassSky(boolean on) { if (on != glassSky) { glassSky = on; lastFrame = 0; invalidate(); } }

    /** Stop drawing while something covers the whole screen (the screensaver). */
    void setPaused(boolean pause) { paused = pause; if (!pause) invalidate(); }

    @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || mode == NONE || paused || glassSky) return;
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.03f : Math.min(0.1f, (now - lastFrame) / 1000f);
        lastFrame = now;
        double t = now / 1000.0;
        long frame;
        switch (mode) {
            case SUN: if (partly) clouds(c, w, h, dt, 0x2EFFFFFF); frame = partly ? 33 : 0; break;      // (no sun on the wallpaper)
            case CLEAR_NIGHT: stars(c, w, h, t); moon(c, w, h, 1f); boolean streak = shooting(c, w, h); if (partly) clouds(c, w, h, dt, 0x1AFFFFFF);
                frame = streak ? 16 : 50; break;          // twinkling needs 20 fps; full rate only while a star falls
            case CLOUDS: if (night) moon(c, w, h, 0.85f); clouds(c, w, h, dt, night ? 0x26FFFFFF : 0x4DFFFFFF); frame = 33; break;
            case FOG: fog(c, w, h); frame = 50; break;
            case STORM: rain(c, w, h, dt, true); frame = fallingRain ? 33 : 16; break;
            case SNOW: clouds(c, w, h, dt, 0x22FFFFFF); LiveWeather.snow(c, 0, 0, w, h, dt, flakes, 0.3f + 0.7f * level); frame = 33; break;
            case DRIZZLE: clouds(c, w, h, dt, 0x26FFFFFF); LiveWeather.drizzle(c, 0, 0, w, h, dt, flakes, 0.4f + 0.6f * level); frame = 16; break;
            default: rain(c, w, h, dt, false); frame = fallingRain ? 33 : 16; break;
        }
        if (frame > 0 && isShown() && getWindowVisibility() == VISIBLE) {
            if (frame <= 16) postInvalidateOnAnimation(); else postInvalidateDelayed(frame);    // rain / snow in step with the screen
        }
    }

    // ---- everything soft is drawn once and reused: no new gradients per frame (they were what made it stutter)
    private Shader nightGlow, fogShader;
    private float shaderW, shaderH;
    private Bitmap halo, puff;
    private final RectF dst = new RectF();
    private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private float[] lines;
    private int puffColor;
    private android.graphics.ColorFilter puffFilter;

    private void shaders(float w, float h) {
        if (w == shaderW && h == shaderH && nightGlow != null) return;
        shaderW = w; shaderH = h;
        nightGlow = new RadialGradient(w * 0.86f, -h * 0.05f, h * 0.7f, 0x2EC8D6FF, 0x00C8D6FF, Shader.TileMode.CLAMP);
        fogShader = new LinearGradient(0, h * 0.35f, 0, h, 0x00D8DCE0, 0x40D8DCE0, Shader.TileMode.CLAMP);
    }

    /** A small soft white disc (fades to clear at its edge); scaled and tinted to make halos and cloud puffs. */
    static Bitmap softDisc(int size, float core) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setShader(new RadialGradient(size / 2f, size / 2f, size / 2f, new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0x00FFFFFF},
                new float[]{0f, core, 1f}, Shader.TileMode.CLAMP));
        new Canvas(b).drawCircle(size / 2f, size / 2f, size / 2f, q);
        return b;
    }

    private void stars(Canvas c, float w, float h, double t) {
        shaders(w, h);
        p.setShader(nightGlow);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (halo == null) halo = softDisc(64, 0f);
        for (float[] s : stars) {
            float a = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * 1.3 + s[2]));
            float x = s[0] * w, y = s[1] * h, r = Ui.dp(s[3]);
            if (s[3] > 3f) {                                       // big star: soft halo and a four-point glint
                bmp.setAlpha((int) (a * 90));
                dst.set(x - r * 4f, y - r * 4f, x + r * 4f, y + r * 4f);
                c.drawBitmap(halo, null, dst, bmp);
                p.setColor(((int) (a * 200) << 24) | 0xFFFFFF);
                p.setStrokeWidth(Ui.dp(1));
                float g = r * 3.2f * a;
                c.drawLine(x - g, y, x + g, y, p);
                c.drawLine(x, y - g, x, y + g, p);
            }
            p.setColor(((int) (a * (s[3] > 2f ? 235 : 160)) << 24) | 0xFFFFFF);
            c.drawCircle(x, y, r, p);
        }
    }

    // ---- the moon, as it is tonight: its phase from the date, lit from the right while it grows (as seen from India)

    private Bitmap moonBmp;
    private long moonDay = -1;
    private float moonLit;

    /** Days since the last new moon (0..29.53), from a known new moon (6 Jan 2000, 18:14 UTC). */
    static double moonAge(long ms) {
        double p = 29.530588853, d = (ms - 947182440000L) / 86400000.0;
        return ((d % p) + p) % p;
    }

    /** How much of the disc is lit tonight, 0 (new moon) .. 1 (full moon). */
    static float moonFraction(long ms) { return (float) ((1 - Math.cos(2 * Math.PI * moonAge(ms) / 29.530588853)) / 2); }

    /** The home screen's weather text: the moon is drawn just under it (it used to hide behind the top-right buttons). */
    android.view.View moonAnchor;
    private final int[] at = new int[2], me = new int[2];

    private void moon(Canvas c, float w, float h, float alpha) {
        long nowMs = System.currentTimeMillis(), day = nowMs / 3_600_000L;    // redrawn once an hour, as it changes
        int r = Ui.dp(34);                                                    // a bit bigger than before (30)
        if (moonBmp == null || day != moonDay) {
            moonDay = day;
            double age = moonAge(nowMs);
            moonLit = moonFraction(nowMs);
            moonBmp = drawMoon(r, moonLit, age < 29.530588853 / 2);
        }
        if (moonLit < 0.02f) return;                                          // new moon: nothing to see
        float cx = w * 0.84f, cy = h * 0.16f;
        android.view.View a = moonAnchor;
        if (a != null && a.isShown() && a.getHeight() > 0) {
            a.getLocationInWindow(at);
            getLocationInWindow(me);
            cx = at[0] - me[0] + a.getWidth() / 2f;
            cy = at[1] - me[1] + a.getHeight() + r + Ui.dp(10);              // just below "Mountain View"
        }
        bmp.setAlpha(Math.round(255 * alpha));
        c.drawBitmap(moonBmp, cx - moonBmp.getWidth() / 2f, cy - moonBmp.getHeight() / 2f, bmp);
        bmp.setAlpha(255);
    }

    /** The moon at radius r: only its lit shape, bright, with a soft halo around that shape and faint seas on it. */
    static Bitmap drawMoon(int r, float lit, boolean waxing) {
        int pad = r * 3, size = 2 * pad;
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float cx = pad, cy = pad;
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        // only the lit shape shows: the dark side stays as dark as the sky around it (no faint full disc, no
        // round glow lighting it up); the glow is a soft halo that follows the lit shape itself
        // the lit part: the bright limb on one side, the shadow line (half an ellipse) on the other
        Path litPath = new Path();
        float a = r * Math.abs(1 - 2 * lit);
        RectF limb = new RectF(cx - r, cy - r, cx + r, cy + r), term = new RectF(cx - a, cy - r, cx + a, cy + r);
        litPath.moveTo(cx, cy - r);
        litPath.arcTo(limb, -90, 180);
        litPath.arcTo(term, 90, lit < 0.5f ? -180 : 180);
        litPath.close();
        if (!waxing) {                                                          // waning: lit from the left
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(-1, 1, cx, cy);
            litPath.transform(m);
        }
        q.setMaskFilter(new android.graphics.BlurMaskFilter(r * 0.45f, android.graphics.BlurMaskFilter.Blur.NORMAL));
        q.setColor(((int) (60 + 50 * lit) << 24) | 0xF2F4FF);                  // halo around the bright part only
        c.drawPath(litPath, q);
        q.setMaskFilter(null);
        c.save();
        c.clipPath(litPath);
        q.setShader(new RadialGradient(cx - r * 0.3f, cy - r * 0.35f, r * 1.4f, 0xFFFFFFFC, 0xFFEDEAE0, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, q);
        q.setShader(null);
        float[][] seas = {{-0.25f, -0.3f, 0.32f}, {0.2f, -0.15f, 0.26f}, {0.05f, 0.25f, 0.3f}, {-0.35f, 0.2f, 0.18f}, {0.35f, 0.35f, 0.14f}};
        for (float[] m : seas) {                                                // the darker "seas", soft-edged
            float mx = cx + m[0] * r, my = cy + m[1] * r, mr = m[2] * r;
            q.setShader(new RadialGradient(mx, my, mr, 0x22807A6E, 0x00807A6E, Shader.TileMode.CLAMP));
            c.drawCircle(mx, my, mr, q);
        }
        q.setShader(null);
        c.restore();
        return b;
    }

    /** Now and then a shooting star streaks down across the sky (every 4-10 s), its tail fading behind it. */
    private boolean shooting(Canvas c, float w, float h) {
        long now = SystemClock.uptimeMillis();
        if (shootNext == 0) shootNext = now + 2000;
        if (now > shootNext) {
            shootAt = now;
            shootNext = now + 4000 + rnd.nextInt(6000);
            sx = w * (0.15f + rnd.nextFloat() * 0.7f);
            sy = h * (0.02f + rnd.nextFloat() * 0.2f);
            float ang = (float) Math.toRadians(25 + rnd.nextInt(30)), sp = w * 0.7f;
            sdx = (rnd.nextBoolean() ? 1 : -1) * (float) Math.cos(ang) * sp;
            sdy = (float) Math.sin(ang) * sp;
        }
        float e = (now - shootAt) / 1000f;
        if (shootAt == 0 || e > 0.9f) {                                     // wake up in time for the next one
            if (shootNext - now < 60) postInvalidateOnAnimation();
            return false;
        }
        float hx = sx + sdx * e, hy = sy + sdy * e;                        // head
        float tail = Math.min(e, 0.28f), tx = hx - sdx * tail, ty = hy - sdy * tail;
        float fade = e < 0.7f ? 1f : (0.9f - e) / 0.2f;
        p.setShader(new LinearGradient(tx, ty, hx, hy, 0x00FFFFFF, ((int) (fade * 255) << 24) | 0xFFFFFF, Shader.TileMode.CLAMP));
        p.setStrokeWidth(Ui.dp(2.2f));
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(tx, ty, hx, hy, p);
        p.setShader(null);
        p.setColor(((int) (fade * 255) << 24) | 0xFFFFFF);
        c.drawCircle(hx, hy, Ui.dp(2.4f), p);
        return true;
    }

    /** Cloud banks drifting slowly behind the icons: each is a cluster of soft puffs, so it reads as a real cloud. */
    private static final float[][] PUFFS = {{0f, 0f, 0.55f}, {-0.32f, 0.10f, 0.40f}, {0.30f, 0.08f, 0.45f}, {-0.12f, -0.16f, 0.38f}, {0.16f, -0.18f, 0.34f}};

    private void clouds(Canvas c, float w, float h, float dt, int color) { cloudsOf(c, w, h, dt, clouds, color); }

    private void cloudsOf(Canvas c, float w, float h, float dt, float[][] banks, int color) {
        for (float[] cl : banks) {
            cl[0] += dt * cl[3];
            if (cl[0] - cl[2] > 1.1f) cl[0] = -cl[2];
            float cx = cl[0] * w, cy = cl[1] * h, size = cl[2] * w;
            if (puff == null) puff = softDisc(128, 0.45f);
            if (puffColor != (color | 0xFF000000)) {
                puffColor = color | 0xFF000000;
                puffFilter = new android.graphics.PorterDuffColorFilter(puffColor, android.graphics.PorterDuff.Mode.SRC_IN);
            }
            bmp.setColorFilter(puffFilter);
            bmp.setAlpha(color >>> 24);
            for (float[] pf : PUFFS) {
                float px = cx + pf[0] * size, py = cy + pf[1] * size * 0.5f, r = pf[2] * size * 0.6f;
                if (px + r < 0 || px - r > w) continue;
                dst.set(px - r, py - r, px + r, py + r);
                c.drawBitmap(puff, null, dst, bmp);
            }
        }
        bmp.setColorFilter(null);
        bmp.setAlpha(255);
    }

    private void fog(Canvas c, float w, float h) {
        shaders(w, h);
        p.setShader(fogShader);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        long now = SystemClock.uptimeMillis();                      // thick banks of fog drifting behind the icons
        fogBank(c, w, h, now, 0.50f, 1.08f, 9f, night ? 0x66 : 0x8C, 0.0f);
        fogBank(c, w, h, now, 0.22f, 0.78f, 6f, night ? 0x4D : 0x6B, 0.45f);
    }

    // ---- forest fog: wisps of mist made from soft noise, in banks that drift past at different depths

    private static Bitmap fogTex;
    private static final Paint FOG_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final RectF FOG_DST = new RectF();

    /**
     * A strip of fog, worked out once: layered soft noise (big slow swirls with finer wisps on top), white, its
     * thickness thinning out at the top and bottom edges. It wraps around side to side, so it can drift forever.
     */
    static Bitmap fogTex() {
        if (fogTex != null) return fogTex;
        int w = 256, h = 96;
        float[] base = new float[w * h];
        Random r = new Random(41);
        float amp = 1f, total = 0;
        for (int oct = 0; oct < 4; oct++) {
            int gx = 4 << oct, gy = Math.max(2, (int) (gx * 0.38f));      // wider than tall: banks, not blobs
            float[] g = new float[gx * (gy + 1)];
            for (int i = 0; i < g.length; i++) g[i] = r.nextFloat();
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    float fx = x * gx / (float) w, fy = y * gy / (float) h;
                    int x0 = (int) fx, y0 = (int) fy;
                    float tx = fx - x0, ty = fy - y0;
                    tx = tx * tx * (3 - 2 * tx); ty = ty * ty * (3 - 2 * ty);
                    int x1 = (x0 + 1) % gx, y1 = Math.min(gy, y0 + 1);
                    float a = g[y0 * gx + x0 % gx], b = g[y0 * gx + x1], cc = g[y1 * gx + x0 % gx], d = g[y1 * gx + x1];
                    base[y * w + x] += amp * ((a + (b - a) * tx) + ((cc + (d - cc) * tx) - (a + (b - a) * tx)) * ty);
                }
            total += amp;
            amp *= 0.5f;
        }
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            float v = y / (float) (h - 1), env = (float) Math.sin(Math.PI * v);   // thins out at top and bottom
            env = env * env * (1.4f - 0.4f * v);                                      // a little heavier low down
            for (int x = 0; x < w; x++) {
                float n = base[y * w + x] / total;
                float a = Math.max(0f, Math.min(1f, (n - 0.32f) * 2.2f)) * env;
                px[y * w + x] = ((int) (a * 255) << 24) | 0xF2F4F6;
            }
        }
        return fogTex = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /**
     * One bank of fog between top and bottom (shares of the screen), drifting sideways at speed px/s; alpha is how
     * thick it is; offset sets each bank apart. Drawn twice side by side so it wraps without a seam.
     */
    static void fogBank(Canvas c, float w, float h, long now, float top, float bottom, float speed, int alpha, float offset) {
        Bitmap t = fogTex();
        float tw = w * 1.7f;
        float x = (float) (((now / 1000.0) * Ui.dp(speed) + offset * tw) % tw);
        FOG_PAINT.setAlpha(alpha);
        FOG_DST.set(x - tw, h * top, x, h * bottom);
        c.drawBitmap(t, null, FOG_DST, FOG_PAINT);
        FOG_DST.offset(tw, 0);
        c.drawBitmap(t, null, FOG_DST, FOG_PAINT);
    }

    // ---- rain: the sky behind the wet glass (the drops are RainGL's, the falling rain WeatherFront's)

    private static Bitmap streak;

    /** One rain streak, drawn once: faint at the top, brightest at its tip (the drops that land on the icons). */
    static Bitmap streak() {
        if (streak != null) return streak;
        int w = 8, h = 96;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setShader(new LinearGradient(0, 0, 0, h, 0x00FFFFFF, 0xF2FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(2, 0, w - 2, h), 2, 2, q);
        q.setShader(new LinearGradient(0, h * 0.5f, 0, h, 0x00FFFFFF, 0x66FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(0, h * 0.5f, w, h), 4, 4, q);                      // a softer glow around the tip
        return streak = b;
    }

    /** Rain is showing: the falling rain is drawn over the icons by WeatherFront, the glass by RainGL. */
    static volatile boolean fallingRain;
    private Shader stormSky;
    private float stormH;
    private final float[][] stormClouds = {{0.05f, 0.02f, 0.50f, 0.008f}, {0.45f, -0.02f, 0.60f, 0.005f}, {0.85f, 0.04f, 0.48f, 0.010f},
            {0.25f, 0.10f, 0.42f, 0.013f}, {0.65f, 0.12f, 0.40f, 0.011f}, {-0.2f, 0.07f, 0.45f, 0.009f}};

    /**
     * Rain: a greyer sky with heavy cloud drifting at the top. A thunderstorm like the iOS Weather app: the sky
     * goes dark, a thick low deck of dark cloud rolls across the top, and lightning lights the clouds from inside
     * and forks down out of them.
     */
    private void rain(Canvas c, float w, float h, float dt, boolean storm) {
        if (storm) {
            if (stormSky == null || stormH != h) {
                stormH = h;
                stormSky = new LinearGradient(0, 0, 0, h, new int[]{0x9E05070C, 0x5C0A0D14, 0x400A0D14},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            }
            p.setShader(stormSky);                                      // dark, darkest at the top
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            cloudsOf(c, w, h, dt, stormClouds, 0x6E2A3038);             // a thick, low, dark deck of cloud
            bolt.draw(c, 0, 0, w, h);                                   // the bolt comes out of the cloud, all the way down
        } else {
            p.setColor(Theme.dark ? 0x4A24344C : 0x2E000000);           // night: a cool wash, so the streaks have a sky
            c.drawRect(0, 0, w, h, p);
            clouds(c, w, h, dt, 0x40A0A8B0);                            // heavy grey cloud drifting at the top, like iOS
        }
    }
}
