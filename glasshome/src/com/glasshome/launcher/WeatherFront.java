package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The part of the weather that touches the icons. It lies over the whole screen but takes no touches, so
 * everything under it works as before. {@link WeatherLayer} (behind the icons) draws the sky; this draws:
 *
 *   rain / drizzle  the icons get wet: a film of water, beads that show the icon through them, now and then a heavy drop
 *                   that runs down ({@link WetIcon}); falling rain in the wind, small splashes where it hits an icon
 *   thunderstorm    the same, and each lightning strike flashes up in the water on the icons, from the side it struck
 *   hail            ice pellets bounce off the icons
 *   snow            flakes settle and build a little cap of snow on top of each icon
 *   fog             wide banks of mist drift across the screen, over the icons
 *   clouds          the shadows of passing clouds slide over the icons
 *
 * Icons are found by tag: app icons carry "wx", Dock tiles "wx-dock". Their places are re-read twice a second,
 * so it follows page changes. Only a few dozen small shapes per frame; it stops when there is nothing to draw.
 */
final class WeatherFront extends View {
    private final WeatherLayer back;
    private final ViewGroup root;
    private final Random rnd = new Random(11);
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final List<RectF> icons = new ArrayList<>();
    private float[] caps = new float[0];                 // snow height on each icon
    private final List<float[]> parts = new ArrayList<>();   // x, y, vx, vy, age, life, kind, size
    private long lastScan, lastFrame;
    private final int[] at = new int[2], me = new int[2];
    private float spawnAcc;
    // reused: no gradients or arrays are created while it animates (garbage collection made frames stutter)
    private final List<float[]> pool = new ArrayList<>();
    private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();
    private Bitmap soft;
    private final android.graphics.ColorFilter toBlack =
            new android.graphics.PorterDuffColorFilter(0xFF000000, android.graphics.PorterDuff.Mode.SRC_IN);
    private float[] part(float x, float y, float vx, float vy, float age, float life, int kind, float extra) {
        if (parts.size() >= MAX_PARTS) return DUMMY;
        float[] q = pool.isEmpty() ? new float[8] : pool.remove(pool.size() - 1);
        q[0] = x; q[1] = y; q[2] = vx; q[3] = vy; q[4] = age; q[5] = life; q[6] = kind; q[7] = extra;
        parts.add(q);
        return q;
    }

    private void drop(int i) { pool.add(parts.remove(i)); }

    private static final int MAX_PARTS = 260;
    private final float[] DUMMY = new float[8];
    private static final int DROP = 0, SPLASH = 1, RING = 2, DRIP = 3, FLAKE = 4, PELLET = 5;

    WeatherFront(Context c, WeatherLayer back, ViewGroup root) {
        super(c);
        this.back = back;
        this.root = root;
        back.front = this;
        light = RainGL.lowRam(c);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    // ------------------------------------------------------------ 1 GB units

    /**
     * Drawing here means drawing the whole window again: 30 times a second that took half of a small GPU, for a few drops.
     * So on such a unit nothing here runs all the time. The rain falls in {@link RainGL}'s picture, the water on the icons
     * stands, and every now and then one drop splashes on one icon: only that small spot is drawn again.
     */
    private final boolean light;
    private boolean quiet, ticking;
    private long nextSplash;
    private int spot = -1;
    private final RectF spotRect = new RectF();
    private float lit;

    /** Another page than Home is in front: no splashes, no lightning on its icons. */
    void quiet(boolean q) { quiet = q; lastScan = 0; tickSoon(0); }

    /** Shown again after something covered the whole screen. */
    void wake() { lastScan = 0; invalidate(); tickSoon(0); }

    private final Runnable tick = new Runnable() { @Override public void run() { ticking = false; tickLight(); } };
    private void tickSoon(long ms) {
        if (!light) return;
        removeCallbacks(tick);
        ticking = true;
        postDelayed(tick, ms);
    }

    private void tickLight() {
        if (!isShown() || getWindowVisibility() != VISIBLE || getWidth() <= 0) return;      // (started again when it is back)
        long now = SystemClock.uptimeMillis();
        int mode = back.mode();
        boolean raining = mode == WeatherLayer.RAIN || mode == WeatherLayer.DRIZZLE || mode == WeatherLayer.STORM;
        if ((raining || wetness > 0f) && now - lastScan > 900) { scan(); lastScan = now; }
        boolean water = soak(raining);
        float flash = raining && mode == WeatherLayer.STORM && !quiet ? Math.min(1f, back.bolt.level()) : 0f;
        flash = flash > 0.45f ? 1f : flash > 0.12f ? 0.4f : 0f;                              // in steps: on, afterglow, off
        if (flash != lit) { lit = flash; nearest(); }
        if (raining && !quiet && parts.isEmpty() && now >= nextSplash && !icons.isEmpty() && now - movedAt > 700) {
            nextSplash = now + (long) ((mode == WeatherLayer.DRIZZLE ? 2800 : mode == WeatherLayer.STORM ? 2000 : 1900 - 700 * back.level()) * (0.6f + 0.8f * rnd.nextFloat()));
            RectF r = icons.get(rnd.nextInt(icons.size()));
            float x = r.left + r.width() * (0.12f + rnd.nextFloat() * 0.76f), top = iconTop(r, x);
            if (onScreen(r) && !Float.isNaN(top)) {
                if (back.hail() && rnd.nextFloat() < 0.6f) part(x, top - Ui.dp(26), 0, Ui.dp(560), 0, 0.42f, PELLET, top);
                else splash(x, top);
                spotRect.set(x - Ui.dp(34), top - Ui.dp(36), x + Ui.dp(34), top + Ui.dp(26));
                lastFrame = now;
            }
        }
        boolean busy = !parts.isEmpty();
        if (busy) invalidate((int) spotRect.left, (int) spotRect.top, (int) spotRect.right, (int) spotRect.bottom);
        if (busy) tickSoon(50);
        else if (raining && mode == WeatherLayer.STORM && !quiet) tickSoon(90);              // (lightning can strike at any moment)
        else if (raining || water) tickSoon(!raining ? 250 : wetness < 1f || making || !gate ? 120 : 300);
    }

    /** Lightning shows in the water of the three icons nearest to it, not on all of them. */
    private final int[] near = {-1, -1, -1};
    private void nearest() {
        float x = back.bolt.x * getWidth();
        if (lit >= 1f || near[0] < 0) {
            for (int k = 0; k < 3; k++) {
                near[k] = -1;
                float best = Float.MAX_VALUE;
                for (int i = 0; i < icons.size(); i++) {
                    if (i == near[0] && k > 0 || i == near[1] && k > 1) continue;
                    RectF r = icons.get(i);
                    float dx = r.centerX() - x, dy = r.top * 0.7f, d = dx * dx + dy * dy;
                    if (onScreen(r) && d < best) { best = d; near[k] = i; }
                }
            }
        }
        for (int k : near) if (k >= 0 && k < icons.size()) { RectF r = icons.get(k); invalidate((int) r.left, (int) r.top, (int) r.right + 1, (int) r.bottom + 1); }
    }

    private void drawLight(Canvas c) {
        long now = SystemClock.uptimeMillis();
        if (lit > 0f) for (int k : near) {
            Wet x = k >= 0 && k < views.size() ? water.get(views.get(k)) : null;
            if (x == null || x.glint == null) continue;
            RectF r = icons.get(k);
            float s = Math.min(r.width(), r.height()), l = (r.left + r.right - s) / 2f, t = (r.top + r.bottom - s) / 2f;
            bmp.setColorFilter(null);
            bmp.setAlpha(Math.round(255 * lit * wetness));
            dst.set(l, t, l + s, t + s);
            c.drawBitmap(x.glint, null, dst, bmp);
            bmp.setAlpha(255);
        }
        if (parts.isEmpty()) return;
        float dt = Math.min(0.08f, (now - lastFrame) / 1000f);
        lastFrame = now;
        step(c, dt);
    }

    /** The weather changed: start clean (old snow melts away). */
    void changed() {
        pool.addAll(parts);
        parts.clear();
        flakesOnGlass.clear();
        fall = null;
        caps = new float[0];
        lastScan = 0;
        invalidate();
        tickSoon(0);
    }

    @Override public boolean onTouchEvent(android.view.MotionEvent e) { return false; }

    /** Back on screen (another app was in front): pick up the weather again. */
    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        lastFrame = 0;
        if (v == VISIBLE) { lastScan = 0; invalidate(); tickSoon(0); }
    }

    // ------------------------------------------------------------ where the icons are

    private final List<RectF> spare = new ArrayList<>();

    private RectF rect(float l, float t, float r, float b) {
        RectF x = spare.isEmpty() ? new RectF() : spare.remove(spare.size() - 1);
        x.set(l, t, r, b);
        return x;
    }

    private void scan() {
        spare.addAll(icons);
        icons.clear();
        views.clear();
        getLocationInWindow(me);
        collect(root);
        if (caps.length != icons.size()) caps = new float[icons.size()];
    }

    private void collect(View v) {
        if (v == this || v == back || v.getVisibility() != VISIBLE || v.getAlpha() < 0.5f) return;
        Object tag = v.getTag();
        if ("wx".equals(tag) && v.getWidth() > 0) {
            v.getLocationInWindow(at);
            float l = at[0] - me[0], t = at[1] - me[1];
            icons.add(rect(l, t, l + v.getWidth() * v.getScaleX(), t + v.getHeight() * v.getScaleY()));
            views.add(v);
        } else if ("wx-dock".equals(tag) && v.getWidth() > 0) {
            v.getLocationInWindow(at);
            float s = Dock.tileIn(v.getWidth()), l = at[0] - me[0] + (v.getWidth() - s) / 2f, t = at[1] - me[1] + Dock.tileTop(s);
            icons.add(rect(l, t, l + s, t + s));
            views.add(v);
        }
        if (v instanceof ViewGroup && !(v instanceof ImageView)) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i));
        }
    }

    private boolean onScreen(RectF r) { return r.right > 0 && r.left < getWidth() && r.bottom > 0 && r.top < getHeight(); }

    // ------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas c) {
        int mode = back.mode();
        float w = getWidth(), h = getHeight();
        if (light) { drawLight(c); return; }
        if (w <= 0 || !isShown() || getWindowVisibility() != VISIBLE) return;
        boolean raining = mode == WeatherLayer.RAIN || mode == WeatherLayer.DRIZZLE || mode == WeatherLayer.STORM;
        if (soak(raining) && !raining) {                               // it stopped: the icons dry within half a minute
            if (SystemClock.uptimeMillis() - lastScan > 500) { scan(); lastScan = SystemClock.uptimeMillis(); }
            postInvalidateDelayed(200);
        }
        if (mode == WeatherLayer.NONE || mode == WeatherLayer.SUN || mode == WeatherLayer.CLEAR_NIGHT) return;
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        if (mode != WeatherLayer.SNOW && now - lastScan > 500) { scan(); lastScan = now; }

        switch (mode) {
            case WeatherLayer.RAIN: falling(c, dt, w, h, Math.round(14 + 28 * back.level()), 1f); rain(c, dt, 1.4f * back.level(), false); break;
            case WeatherLayer.DRIZZLE: falling(c, dt, w, h, Math.round(10 + 15 * back.level()), 0.62f); rain(c, dt, 0.5f * back.level(), false); break;
            case WeatherLayer.STORM: if (back.hail()) hail(c, dt); else { falling(c, dt, w, h, Math.round(34 + 11 * back.level()), 1.15f); rain(c, dt, 1.7f * back.level(), true); }
                lightning(c); break;
            case WeatherLayer.SNOW: snowFall(c, dt, w, h); break;
            case WeatherLayer.FOG: fog(c, w, h, now); steam(c, w, h); break;
            case WeatherLayer.CLOUDS: shadows(c, w, h, now); break;
        }
        if (mode == WeatherLayer.FOG) postInvalidateDelayed(50);          // fog drifts slowly: 20 fps is smooth enough
        else if (mode == WeatherLayer.CLOUDS) postInvalidateDelayed(33);  // slow drift: 30 fps is plenty
        else if (fallingRain || mode == WeatherLayer.SNOW) postInvalidateDelayed(RainGL.lowRam(getContext()) ? 42 : 33);   // rain and snow: 30 fps, leaves the UI thread room
        else postInvalidateOnAnimation();
    }

    /** rate = splashes per second on each icon. */
    // ------------------------------------------------------------ rain falling over the whole screen

    /** x, y, speed (px/s), width, length, brightness per drop */
    private float[] fall;
    private int fallCount;
    private float fallSize, windClock;
    private Bitmap fallDrop, fallBlur;
    private static final int F = 6;

    /**
     * One streak, drawn once: what a falling drop leaves in a camera's shutter. No hard edge anywhere, brightest just above the
     * drop, thinning out behind it. blur: one so near that it is out of focus.
     */
    private static Bitmap makeStreak(boolean blur) {
        int bw = blur ? 24 : 10, bh = 96;
        int[] px = new int[bw * bh];
        for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) {
            float s = 1f - (y + 0.5f) / bh, d = ((x + 0.5f) / bw - 0.5f) * 2f;     // s: 0 at the drop, 1 at the end of the streak
            float head = Math.min(1f, s / (blur ? 0.35f : 0.12f));
            float k = head * head * (3f - 2f * head) * (1f - s) * (1.35f - 0.5f * s) * (float) Math.exp(-d * d * (blur ? 3.2f : 4.5f)) * (1f - d * d);
            px[y * bw + x] = Math.round(255 * Math.max(0f, Math.min(1f, k))) << 24 | 0xDCE6F0;
        }
        return Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888);
    }

    /** Rain across the whole screen, leaning with the wind: many fine drops far away, few near ones, a couple out of focus. */
    private void falling(Canvas c, float dt, float w, float h, int count, float size) {
        if (fallDrop == null) { fallDrop = makeStreak(false); fallBlur = makeStreak(true); }
        if (fall == null || count != fallCount || size != fallSize) {
            fallCount = count;
            fallSize = size;
            fall = new float[count * F];
            for (int i = 0; i < count; i++) seedDrop(i, w, h, true);
        }
        windClock += dt;
        double gust = 0.55 + 0.30 * Math.sin(windClock * 0.17) + 0.15 * Math.sin(windClock * 0.61 + 1.3);
        float lean = (float) ((back.mode() == WeatherLayer.STORM ? 15 : 3 + 7 * back.level()) * gust);      // degrees
        bmp.setColorFilter(null);
        c.save();
        c.rotate(lean, w / 2f, h / 2f);
        int soft = Math.max(1, fallCount / 16);
        for (int i = 0; i < fallCount; i++) {
            int j = i * F;
            fall[j + 1] += fall[j + 2] * dt;
            if (fall[j + 1] - fall[j + 4] > h * 1.12f) seedDrop(i, w, h, false);
            boolean near = i < soft;
            float x = fall[j], y = fall[j + 1], hw = fall[j + 3] * (near ? 3.2f : 0.5f), len = fall[j + 4] * (near ? 1.7f : 1f);
            // it carries the light of the sky: brighter high up; on a dark wallpaper it needs a little more of it
            float a = fall[j + 5] * (0.80f + 0.35f * (1f - y / h)) * (Theme.dark ? 1.15f : 1f) * (near ? 0.34f : 1f);
            bmp.setAlpha(Math.max(0, Math.min(255, Math.round(255 * a))));
            dst.set(x - hw, y - len, x + hw, y);
            c.drawBitmap(near ? fallBlur : fallDrop, null, dst, bmp);
        }
        c.restore();
        bmp.setAlpha(255);
    }

    /** A new drop somewhere along the top (or anywhere, when the rain starts). */
    private void seedDrop(int i, float w, float h, boolean anywhere) {
        int j = i * F;
        float n = rnd.nextFloat(), k = i < Math.max(1, fallCount / 16) ? 1f : n * n;                        // 0 far .. 1 near: most are far
        float sp = 620 + 1150 * k + 160 * rnd.nextFloat();                                                 // dp a second
        fall[j] = (-0.14f + 1.28f * rnd.nextFloat()) * w;
        fall[j + 2] = Ui.dp(sp) * (0.72f + 0.28f * fallSize);
        fall[j + 3] = Ui.dp(1.15f + 1.35f * k + 0.35f * rnd.nextFloat()) * (0.6f + 0.4f * fallSize);
        fall[j + 4] = fall[j + 2] * (0.017f + 0.012f * rnd.nextFloat());                                   // the way it falls while the shutter is open
        fall[j + 5] = 0.26f + 0.30f * k + 0.24f * rnd.nextFloat();
        fall[j + 1] = anywhere ? rnd.nextFloat() * h * 1.1f : -h * (0.12f + 0.15f * rnd.nextFloat());
    }

    // ------------------------------------------------------------ water on the icons

    private final List<View> views = new ArrayList<>();             // the icons, in the order of {@link #icons}
    private final java.util.WeakHashMap<View, Wet> water = new java.util.WeakHashMap<>();
    /** How wet the icons are, 0 dry .. 1: it comes in seconds and dries off slowly. */
    private float wetness;
    private long soakAt, tookAt;
    private boolean making, gate;
    private long waitingFrom, movedAt;
    private float lastSum;
    private final Path tile = new Path();

    /** The water lying over one icon. It belongs to the icon's view, so it moves, shrinks and grows with it on its own. */
    private static final class Wet extends android.graphics.drawable.Drawable {
        Bitmap over, was, glint;
        float[][] runs;
        float in, amount;                                           // the newer picture fading in over the older one
        long due;                                                   // when it has changed enough to be made anew
        float l, t;
        int size;
        private final Paint q = new Paint(Paint.FILTER_BITMAP_FLAG);
        private float shown;
        boolean hidden;

        /** The icon is only drawn again when there is something to see: in steps, never every frame. */
        void show(float wetness) {
            float k = Math.round(wetness * 20f) / 20f;
            if (k != shown) { shown = k; invalidateSelf(); }
        }
        private float drawnIn;
        void fade(float to) { in = to; if (in >= 1f || Math.abs(in - drawnIn) >= 0.11f) { drawnIn = in; invalidateSelf(); } }
        @Override public void draw(Canvas c) {
            if (shown <= 0f || hidden) return;
            if (was != null) { q.setAlpha(Math.round(255 * shown * (1f - in * in))); c.drawBitmap(was, l, t, q); }
            if (over != null) { q.setAlpha(Math.round(255 * shown * in * (2f - in))); c.drawBitmap(over, l, t, q); }
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter f) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** Wets or dries the icons a little further. True while there is water on them. */
    private boolean soak(boolean raining) {
        long now = SystemClock.uptimeMillis();
        float dt = soakAt == 0 ? 0f : Math.min(0.25f, (now - soakAt) / 1000f);
        soakAt = now;
        float sum = 0f;                                                // a page on the move? (the Dock's icons stay where they are)
        for (int i = 0, n = views.size(); i < n; i += Math.max(1, n / 5)) { views.get(i).getLocationInWindow(at); sum += at[0] * (1 + i) + at[1]; }
        if (Math.abs(sum - lastSum) > 1f) { lastSum = sum; movedAt = now; }
        boolean moving = now - movedAt < 350;
        wetness = raining ? Math.min(1f, wetness + dt / 5f) : Math.max(0f, wetness - dt / 22f);
        if (wetness <= 0f && !raining) {
            if (!water.isEmpty()) {
                for (java.util.Map.Entry<View, Wet> e : water.entrySet()) if (e.getKey() != null) e.getKey().getOverlay().remove(e.getValue());
                water.clear();
                WORK.execute(new Runnable() { @Override public void run() { WetIcon.done(); } });
            }
            return false;
        }
        if (moving) return true;                                       // the finger comes first: not one icon is drawn anew meanwhile
        boolean waiting = false;
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            Wet x = water.get(v);
            if (x == null) {
                if (!raining) continue;
                water.put(v, x = new Wet());
                x.setBounds(0, 0, Math.max(1, v.getWidth()), Math.max(1, v.getHeight()));
                v.getOverlay().add(x);
            }
            if (x.over == null && raining && onScreen(icons.get(i))) waiting = true;
            // new water comes up on all the icons together: that is one short stretch of drawing instead of one for each
            if (x.over != null && x.in < 1f && (gate || x.in > 0f)) {
                x.fade(Math.min(1f, x.in + dt / (x.was == null ? 0.8f : 2f)));
                if (x.in >= 1f) x.was = null;
            }
            x.show(wetness);
            // one icon at a time, and none while a page slides: the picture is taken here, the water worked out on another thread
            if (raining && !making && now - tookAt > 60 && now >= x.due && onScreen(icons.get(i))) { tookAt = now; take(v, x); }
        }
        if (!waiting) { gate = true; waitingFrom = 0; }
        else {
            if (waitingFrom == 0) waitingFrom = now;
            gate = now - waitingFrom > 2500;
        }
        return true;
    }

    /** One quiet thread for all of it, behind everything else the car is doing. */
    private static final java.util.concurrent.ExecutorService WORK = java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(final Runnable r) {
            Thread t = new Thread(new Runnable() { @Override public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            } }, "wet-icon");
            t.setDaemon(true);
            return t;
        }
    });
    /** The icons' shape in each size (home, library, Dock): drawn once. */
    private final android.util.SparseArray<Bitmap> shapes = new android.util.SparseArray<>();

    private Bitmap shape(int s) {
        Bitmap b = shapes.get(s);
        if (b != null) return b;
        b = Bitmap.createBitmap(s, s, Bitmap.Config.ALPHA_8);
        tile.set(Icons.squircle(0, 0, s));
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        new Canvas(b).drawPath(tile, p);
        if (shapes.size() > 6) shapes.clear();
        shapes.put(s, b);
        return b;
    }

    private void take(final View v, final Wet x) {
        boolean dock = "wx-dock".equals(v.getTag());
        final int s = Math.round(dock ? Dock.tileIn(v.getWidth()) : Math.min(v.getWidth(), v.getHeight()));
        final float left = (v.getWidth() - s) / 2f, top = dock ? Dock.tileTop(s) : (v.getHeight() - s) / 2f;
        if (s < 24 || s > 400) { x.due = Long.MAX_VALUE; return; }
        long t0 = System.nanoTime();
        final float amount = Math.max(0.12f, Math.min(1f, back.level()));
        final Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888), form = shape(s);
        Canvas c = new Canvas(b);
        c.translate(-left, -top);
        x.hidden = true;                                               // the icon alone, without its water
        v.draw(c);
        x.hidden = false;
        making = true;
        final long seed = rnd.nextLong();
        WORK.execute(new Runnable() { @Override public void run() {
            Bitmap over = null, glint = null;
            float[][] runs = null;
            try {
                int[] px = new int[s * s];
                b.getPixels(px, 0, s, 0, 0, s, s);
                b.recycle();
                int row = form.getRowBytes();
                java.nio.ByteBuffer m8 = java.nio.ByteBuffer.allocate(row * s);
                form.copyPixelsToBuffer(m8);
                byte[] m = m8.array();
                for (int i = 0; i < px.length; i++) {                  // glass tiles are see-through: a mid grey stands in for what is behind them
                    int a = px[i] >>> 24;
                    int r = (px[i] >> 16 & 255) * a + 118 * (255 - a), g = (px[i] >> 8 & 255) * a + 126 * (255 - a), bl = (px[i] & 255) * a + 138 * (255 - a);
                    px[i] = (m[i / s * row + i % s] & 255) << 24 | r / 255 << 16 | g / 255 << 8 | bl / 255;
                }
                WetIcon.Water w = WetIcon.make(px, s, amount, seed);
                over = Bitmap.createBitmap(w.over, s, s, Bitmap.Config.ARGB_8888);
                glint = Bitmap.createBitmap(w.glint, s, s, Bitmap.Config.ARGB_8888);
                over.prepareToDraw();                                  // (its way to the GPU starts here, not in the middle of a frame)
                runs = w.runs;
            } catch (Throwable e) { android.util.Log.w("GlassHome", "wet icon: " + e); }
            final Bitmap o = over, gl = glint;
            final float[][] ru = runs;
            post(new Runnable() { @Override public void run() {
                making = false;
                // it changes slowly, and all icons in the same stretch: the rest of the time not one of them is drawn again
                long now = SystemClock.uptimeMillis();
                x.due = (now / ROUND_MS + 1) * ROUND_MS + ROUND_MS / 2;
                if (o == null || gl == null) return;
                x.was = x.over; x.over = o; x.glint = gl; x.runs = ru; x.in = 0f; x.drawnIn = 0f;
                x.l = left; x.t = top; x.size = s; x.amount = amount;
            } });
        } });
        tookNs += System.nanoTime() - t0;
        if (++took % 10 == 0) { android.util.Log.i("GlassHome", "wet icons: " + took + " made, " + tookNs / took / 10000 / 100f + " ms each on the screen's thread"); }
    }
    private static final long ROUND_MS = 90_000;
    private long tookNs;
    private int took;

    private void rain(Canvas c, float dt, float rate, boolean storm) {
        for (RectF r : icons) {
            if (!onScreen(r)) continue;
            if (rnd.nextFloat() < rate * dt) {                 // a drop lands on the curve, not the empty corner
                float x = r.left + r.width() * (0.06f + rnd.nextFloat() * 0.88f);
                float top = iconTop(r, x);
                if (!Float.isNaN(top)) part(x, top - Ui.dp(70), 0, Ui.dp(storm ? 1100 : 900), 0, 0.075f, DROP, top);
            }
        }
        for (int i = 0; i < icons.size() && i < views.size(); i++) {
            Wet x = water.get(views.get(i));                       // now and then a heavy drop runs down the track it has made before
            RectF r = icons.get(i);
            if (x == null || x.runs == null || x.runs.length == 0 || x.in < 1f || !onScreen(r) || rnd.nextFloat() > (0.05f + 0.10f * back.level()) * dt) continue;
            float[] q = part(0, 0.04f, 0, 0.05f, 0, 9f, DRIP, rnd.nextInt(x.runs.length));
            q[0] = i;
            q[1] = x.runs[(int) q[7]][3];
        }
        step(c, dt);
    }

    private void splash(float x, float y) {
        part(x, y, 0, 0, 0, 0.22f, RING, 0);
        int n = 2 + rnd.nextInt(4);
        for (int i = 0; i < n; i++) {
            float vx = (rnd.nextFloat() - 0.5f) * Ui.dp(170), vy = -Ui.dp(50 + rnd.nextInt(120));
            part(x, y, vx, vy, 0, 0.20f + rnd.nextFloat() * 0.16f, SPLASH, Ui.dp(0.45f + 0.75f * rnd.nextFloat() * rnd.nextFloat()));
        }
    }

    private void hail(Canvas c, float dt) {
        for (RectF r : icons) {
            if (!onScreen(r) || rnd.nextFloat() > 0.6f * dt) continue;
            float x = r.left + r.width() * (0.08f + rnd.nextFloat() * 0.84f);
            float top = iconTop(r, x);
            if (Float.isNaN(top)) continue;
            part(x, top - Ui.dp(90), (rnd.nextFloat() - 0.5f) * Ui.dp(40), Ui.dp(700), 0, 0.9f, PELLET, top);
        }
        step(c, dt);
    }

    /** A few larger flakes in front of the screen. No icon caps: those redrew every icon, every frame. */
    private float[] drift;
    private void snowFall(Canvas c, float dt, float w, float h) {
        Bitmap flake = LiveWeather.snowflake();
        int n = 18;
        if (drift == null || drift.length != n * 5) {
            drift = new float[n * 5];
            for (int i = 0; i < n; i++) seedFlake(i, w, h, true);
        }
        bmp.setColorFilter(null);
        for (int i = 0; i < n; i++) {
            int j = i * 5;
            drift[j] += (float) Math.sin(drift[j + 1] * 0.01f + drift[j + 4]) * Ui.dp(18) * dt;
            drift[j + 1] += drift[j + 2] * dt;
            drift[j + 4] += dt * 0.4f;
            if (drift[j + 1] > h + drift[j + 3]) seedFlake(i, w, h, false);
            float s = drift[j + 3];
            c.save();
            c.translate(drift[j], drift[j + 1]);
            c.rotate(drift[j + 4] * 28f);
            dst.set(-s, -s, s, s);
            bmp.setAlpha(210);
            c.drawBitmap(flake, null, dst, bmp);
            c.restore();
        }
        bmp.setAlpha(255);
    }

    private void seedFlake(int i, float w, float h, boolean anywhere) {
        int j = i * 5;
        drift[j] = rnd.nextFloat() * w;
        drift[j + 1] = anywhere ? rnd.nextFloat() * h : -rnd.nextFloat() * h * 0.2f;
        drift[j + 2] = Ui.dp(28 + rnd.nextInt(36));
        drift[j + 3] = Ui.dp(5 + rnd.nextInt(7));
        drift[j + 4] = rnd.nextFloat() * 6.28f;
    }

    /** How far the squircle's edge sits below its crown, from the middle (0) out to the side (1). Built once. */
    private static final float[] CURVE = new float[33];
    static {
        for (int i = 0; i <= 32; i++) {
            double dx = i / 32.0;
            double inside = 1.0 - Math.pow(dx, 2.5);
            CURVE[i] = inside <= 0 ? 1f : (float) (1.0 - Math.pow(inside, 0.4));
        }
    }

    /** Squircle's top edge at this x, or NaN in the empty corner outside the curve. */
    private float iconTop(RectF r, float x) {
        float rad = Math.min(r.width(), r.height()) * 0.5f;
        if (rad <= 0f) return Float.NaN;
        float cx = (r.left + r.right) * 0.5f;
        float nx = Math.abs(x - cx) / rad;
        if (nx >= 0.98f) return Float.NaN;
        float crown = (r.top + r.bottom) * 0.5f - rad;
        return crown + curveDrop(nx) * rad;
    }

    private static float curveDrop(float nx) {
        if (nx <= 0f) return 0f;
        if (nx >= 1f) return 1f;
        float f = nx * 32f;
        int i = (int) f;
        if (i >= 32) return CURVE[32];
        float t = f - i;
        return CURVE[i] + (CURVE[i + 1] - CURVE[i]) * t;
    }

    /** Moves and draws every particle; drops that reach an icon turn into a splash. */
    private void step(Canvas c, float dt) {
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = parts.size() - 1; i >= 0; i--) {
            float[] q = parts.get(i);
            q[4] += dt;
            int kind = (int) q[6];
            if (kind == DROP) {
                q[1] += q[3] * dt;
                if (q[1] >= q[7]) { splash(q[0], q[7]); drop(i); continue; }
                bmp.setColorFilter(null);                       // the same straight streak as the rain behind
                if (fallDrop == null) fallDrop = makeStreak(false);
                bmp.setAlpha(120);
                dst.set(q[0] - Ui.dp(0.9f), q[1] - Ui.dp(24), q[0] + Ui.dp(0.9f), q[1]);
                c.drawBitmap(fallDrop, null, dst, bmp);
                bmp.setAlpha(255);
                continue;
            }
            if (q[4] >= q[5]) { drop(i); continue; }
            float life = q[4] / q[5];
            switch (kind) {
                case SPLASH:
                    q[2] *= 0.98f;
                    q[3] += Ui.dp(900) * dt;                    // gravity
                    q[0] += q[2] * dt;
                    q[1] += q[3] * dt;
                    p.setColor(((int) ((1 - life) * 175) << 24) | 0xE8F0F8);
                    c.drawCircle(q[0], q[1], q[7], p);
                    break;
                case RING: {
                    float rw = Ui.dp(2) + life * Ui.dp(8);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Ui.dp(0.8f));
                    p.setColor(((int) ((1 - life) * 58) << 24) | 0xFFFFFF);
                    c.drawOval(q[0] - rw, q[1] - rw * 0.28f, q[0] + rw, q[1] + rw * 0.28f, p);
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case DRIP: {                                        // x = which icon, y = how far down (0..1), vy = speed, extra = which run
                    int n = (int) q[0];
                    Wet x = n < views.size() ? water.get(views.get(n)) : null;
                    if (x == null || x.runs == null || q[7] >= x.runs.length || q[1] > x.runs[(int) q[7]][4]) { drop(i); continue; }
                    // it sticks, gathers, lets go: never one steady speed
                    float go = (float) (0.5 + 0.5 * Math.sin(q[4] * 2.7 + q[7] * 2.1 + n));
                    q[3] += ((0.015f + 0.42f * go * go * go) - q[3]) * Math.min(1f, dt * 5f);
                    q[1] += q[3] * dt;
                    RectF r = icons.get(n);
                    float sz = Math.min(r.width(), r.height()), l = (r.left + r.right - sz) / 2f, t = (r.top + r.bottom - sz) / 2f;
                    float rr = sz * 0.030f, sx = l + WetIcon.runX(x.runs[(int) q[7]], q[1]) * sz, sy = t + q[1] * sz;
                    float a = Math.min(1f, Math.min(q[1] - x.runs[(int) q[7]][3], x.runs[(int) q[7]][4] - q[1]) * 14f + 0.05f) * wetness;
                    if (runDrop == null) runDrop = makeRunDrop();
                    bmp.setColorFilter(null);
                    bmp.setAlpha(Math.max(0, Math.round(255 * a)));
                    float tall = 1.5f + Math.min(1.1f, q[3] * 2.6f);     // the faster, the longer
                    dst.set(sx - rr * 1.25f, sy - rr * tall, sx + rr * 1.25f, sy + rr * 1.35f);
                    c.drawBitmap(runDrop, null, dst, bmp);
                    bmp.setAlpha(255);
                    break;
                }
                case PELLET: {
                    q[3] += Ui.dp(1400) * dt;
                    float ny = q[1] + q[3] * dt;
                    if (q[3] > 0 && q[1] <= q[7] && ny >= q[7]) {           // hits the top: bounces, smaller each time
                        ny = q[7];
                        q[3] = -q[3] * 0.38f;
                        q[2] = (rnd.nextFloat() - 0.5f) * Ui.dp(220);
                        q[7] += Ui.dp(400);                                  // next stop: off the bottom of the icon
                    }
                    q[0] += q[2] * dt;
                    q[1] = ny;
                    p.setColor(0xE6F2F8FF);
                    c.drawCircle(q[0], q[1], Ui.dp(2.6f), p);
                    break;
                }
            }
        }
    }

    // ------------------------------------------------------------ on the glass: snow flakes stick, then melt
    // (rain on the glass is drawn on the GPU by RainGL, behind the icons)

    /** Set while rain falls over the screen (RainGL draws the water on the glass). */
    static volatile boolean fallingRain;

    /** x, y, size now, size it grows to, age */
    private final List<float[]> flakesOnGlass = new ArrayList<>();
    private Bitmap crystal, mist;

    /** A few flakes stick to the screen's glass, then shrink and fade as they melt. count = how many at most. */
    private void snowOnGlass(Canvas c, float dt, float w, float h, int count) {
        if (crystal == null) makeSprites();
        if (flakesOnGlass.size() < count && rnd.nextFloat() < dt * count / 12f) {   // new ones arrive gently, never on an icon
            float r = Ui.dp(4 + rnd.nextInt(4));
            float x = rnd.nextFloat() * w, y = rnd.nextFloat() * h * 0.92f;
            flakesOnGlass.add(new float[]{x, y, r * 0.4f, r, 0});
        }
        bmp.setColorFilter(null);
        for (int i = flakesOnGlass.size() - 1; i >= 0; i--) {
            float[] b = flakesOnGlass.get(i);
            b[4] += dt;
            if (b[4] < 2f) b[2] = Math.min(b[3], b[2] + dt * Ui.dp(6));
            float life = 1f - Math.max(0f, (b[4] - 6f) / 5f);
            if (life <= 0f) { flakesOnGlass.remove(i); continue; }
            bmp.setAlpha((int) (life * 230));
            float r = b[2] * (0.6f + 0.4f * life);
            dst.set(b[0] - r, b[1] - r, b[0] + r, b[1] + r);
            c.drawBitmap(crystal, null, dst, bmp);
        }
        bmp.setAlpha(255);
    }

    /** Fog: the glass steams up a little along its lower edge. */
    private void steam(Canvas c, float w, float h) {
        if (mist == null) makeSprites();
        bmp.setColorFilter(null);
        bmp.setAlpha(255);
        dst.set(0, h * 0.7f, w, h);
        c.drawBitmap(mist, null, dst, bmp);
    }

    /** Drawn once: a snow crystal and the misted edge. */
    private void makeSprites() {
        int s = Ui.dp(32);
        float m = s / 2f;
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        Canvas c;
        crystal = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        c = new Canvas(crystal);
        q.setColor(0xF2FFFFFF);
        q.setStrokeWidth(Ui.dp(1.6f));
        q.setStrokeCap(Paint.Cap.ROUND);
        for (int k = 0; k < 6; k++) {                                                  // six arms with little branches
            double a = Math.PI / 3 * k;
            float ex = m + (float) Math.cos(a) * m * 0.9f, ey = m + (float) Math.sin(a) * m * 0.9f;
            c.drawLine(m, m, ex, ey, q);
            float bx = m + (float) Math.cos(a) * m * 0.55f, by = m + (float) Math.sin(a) * m * 0.55f;
            c.drawLine(bx, by, bx + (float) Math.cos(a + 0.7) * m * 0.25f, by + (float) Math.sin(a + 0.7) * m * 0.25f, q);
            c.drawLine(bx, by, bx + (float) Math.cos(a - 0.7) * m * 0.25f, by + (float) Math.sin(a - 0.7) * m * 0.25f, q);
        }
        mist = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
        c = new Canvas(mist);
        q.setShader(new android.graphics.LinearGradient(0, 0, 0, 32, 0x00E8ECF0, 0x40E8ECF0, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 64, 32, q);
        q.setShader(null);
    }

    private Bitmap runDrop;

    /** A running drop: dark towards the light, bright on its far side, one glint; what is under it shows through. */
    private static Bitmap makeRunDrop() {
        int n = 40;
        int[] px = new int[n * n];
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            float dx = ((x + 0.5f) / n - 0.5f) * 2f, dy = ((y + 0.5f) / n - 0.5f) * 2f;
            float wide = dy < 0.25f ? 0.86f * (float) Math.sqrt(Math.max(0f, 1f - (float) Math.pow((0.25f - dy) / 1.25f, 1.6))) : 0.86f * (float) Math.sqrt(Math.max(0f, 1f - (float) Math.pow((dy - 0.25f) / 0.70f, 2)));
            if (wide <= 0.02f) continue;
            float d = Math.abs(dx) / wide, in = Math.max(0f, Math.min(1f, (1f - d) * wide * n / 2f));
            if (in <= 0f) continue;
            float hx = dx + 0.26f, hy = dy - 0.02f, spot = Math.max(0f, 1f - (float) Math.sqrt(hx * hx + hy * hy * 0.7f) / 0.26f);
            float low = Math.max(0f, Math.min(1f, (dy - 0.15f) / 0.7f)), rim = d * d * d;
            float white = Math.min(1f, spot * 1.6f + low * 0.42f), dark = (1f - white) * (0.10f + 0.40f * rim + 0.14f * Math.max(0f, -dy));
            float a = white + dark;
            int g = Math.round(255 * white / Math.max(0.001f, a));
            px[y * n + x] = Math.round(255 * Math.min(1f, a) * in) << 24 | g << 16 | g << 8 | g;
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
    }

    private final Paint glow = new Paint(Paint.FILTER_BITMAP_FLAG);

    /** A strike doesn't paint the icons white: it flashes up in the water on them, and the near ones catch more of it. */
    private void lightning(Canvas c) {
        float on = Math.min(1f, back.bolt.level());
        if (on <= 0.01f) return;
        float from = back.bolt.x * getWidth();
        for (int i = 0; i < icons.size(); i++) {
            RectF r = icons.get(i);
            if (!onScreen(r)) continue;
            float s = Math.min(r.width(), r.height()), l = (r.left + r.right - s) / 2f, t = (r.top + r.bottom - s) / 2f;
            float dx = from - (l + s / 2f), dy = -getHeight() * 0.15f - t, d = Math.max(1f, (float) Math.sqrt(dx * dx + dy * dy));
            float near = 1f / (1f + d * d / (getWidth() * getWidth() * 0.16f));
            dst.set(l, t, l + s, t + s);
            glow.setColor(Math.round(255 * on * (0.05f + 0.16f * near)) << 24 | 0xDCE4FF);
            c.drawBitmap(shape(Math.max(1, Math.round(s))), null, dst, glow);
            Wet x = i < views.size() ? water.get(views.get(i)) : null;
            if (x != null && x.glint != null) {
                bmp.setColorFilter(null);
                bmp.setAlpha(Math.round(255 * on * wetness * (0.45f + 0.55f * near)));
                c.drawBitmap(x.glint, null, dst, bmp);
                bmp.setAlpha(255);
            }
        }
    }

    /** Fog: three wide banks of mist drifting sideways across the screen, over the icons. */
    /**
     * Fog like a forest morning: thin wisps drift past in front of the icons, closer and quicker than the thick
     * banks behind them, so an icon is veiled a little as a wisp crosses it, more over its top, then comes clear.
     */
    private void fog(Canvas c, float w, float h, long now) {
        boolean night = back.night();
        WeatherLayer.fogBank(c, w, h, now, -0.05f, 0.42f, 16f, night ? 0x40 : 0x5C, 0.2f);   // veils the top row
        WeatherLayer.fogBank(c, w, h, now, 0.35f, 0.85f, 22f, night ? 0x33 : 0x47, 0.7f);    // and drifts lower down
    }

    /** Cloudy: soft shadows of the clouds slide slowly across the icons. */
    private void shadows(Canvas c, float w, float h, long now) {
        double t = now / 1000.0;
        for (int k = 0; k < 2; k++) {
            float x = (float) (((t * (0.01f + k * 0.005f) + k * 0.5) % 1.6) - 0.3) * w;
            float y = h * (0.35f + 0.3f * k);
            float r = w * 0.32f;
            if (soft == null) soft = WeatherLayer.softDisc(128, 0f);
            bmp.setColorFilter(toBlack);
            bmp.setAlpha(0x24);
            dst.set(x - r, y - r * 0.6f, x + r, y + r * 0.6f);
            c.drawBitmap(soft, null, dst, bmp);
        }
    }
}
