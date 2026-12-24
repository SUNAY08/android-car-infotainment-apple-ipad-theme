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
 *   rain / drizzle  drops land on the icons' tops and splash, a few drips run down the glass
 *   thunderstorm    the same, and every icon flashes white with each lightning strike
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
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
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
    }

    @Override public boolean onTouchEvent(android.view.MotionEvent e) { return false; }

    /** Back on screen (another app was in front): pick up the weather again. */
    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        lastFrame = 0;
        if (v == VISIBLE) { lastScan = 0; invalidate(); }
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
        } else if ("wx-dock".equals(tag) && v.getWidth() > 0) {
            v.getLocationInWindow(at);
            float s = Dock.tileIn(v.getWidth()), l = at[0] - me[0] + (v.getWidth() - s) / 2f, t = at[1] - me[1] + Dock.tileTop(s);
            icons.add(rect(l, t, l + s, t + s));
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
        if (w <= 0 || mode == WeatherLayer.NONE || mode == WeatherLayer.SUN || mode == WeatherLayer.CLEAR_NIGHT) return;
        if (!isShown() || getWindowVisibility() != VISIBLE) return;
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        if (mode != WeatherLayer.SNOW && now - lastScan > 500) { scan(); lastScan = now; }

        switch (mode) {
            case WeatherLayer.RAIN: falling(c, dt, w, h, Math.round(22 + 74 * back.level()), 1f); rain(c, dt, 2.8f * back.level(), false); break;
            case WeatherLayer.DRIZZLE: falling(c, dt, w, h, Math.round(16 + 30 * back.level()), 0.6f); rain(c, dt, 0.9f * back.level(), false); break;
            case WeatherLayer.STORM: if (back.hail()) hail(c, dt); else { falling(c, dt, w, h, Math.round(88 + 18 * back.level()), 1.3f); rain(c, dt, 3.4f * back.level(), true); }
                lightning(c); break;
            case WeatherLayer.SNOW: snowFall(c, dt, w, h); break;
            case WeatherLayer.FOG: fog(c, w, h, now); steam(c, w, h); break;
            case WeatherLayer.CLOUDS: shadows(c, w, h, now); break;
        }
        if (mode == WeatherLayer.FOG) postInvalidateDelayed(50);          // fog drifts slowly: 20 fps is smooth enough
        else if (mode == WeatherLayer.CLOUDS) postInvalidateDelayed(33);  // slow drift: 30 fps is plenty
        else if (fallingRain || mode == WeatherLayer.SNOW) postInvalidateDelayed(33);   // rain and snow: 30 fps, leaves the UI thread room
        else postInvalidateOnAnimation();
    }

    /** rate = splashes per second on each icon. */
    // ------------------------------------------------------------ rain falling over the whole screen

    /** x, y, speed (px/s), width, length per drop */
    private float[] fall;
    private int fallCount;
    private float fallSize;
    private Bitmap fallDrop, fallDropDark;

    /**
     * Rain falling straight down across the whole screen, over the icons. Each drop is a thin rounded streak, clear
     * at its top, white at its tip (like the drops splashing on the icons); the faster a drop falls, the longer and wider it is, so the
     * near, fast ones read as big and the slow, short ones as far away. count = how many at once, size = their scale.
     */
    private Bitmap streakBitmap(boolean dark) {
        if (!dark) {
            if (fallDrop == null) fallDrop = makeStreak(new int[]{0x00FFFFFF, 0x8CF4F8FF, 0xEBFFFFFF}, new float[]{0f, 0.55f, 1f});
            return fallDrop;
        }
        if (fallDropDark == null) fallDropDark = makeStreak(new int[]{0x0090C8FF, 0xD0E7F6FF, 0xFFFFFFFF}, new float[]{0f, 0.28f, 1f});
        return fallDropDark;
    }

    /** One streak, drawn once. Dark mode keeps the body bright, or the drop vanishes into the black wallpaper. */
    private static Bitmap makeStreak(int[] colors, float[] stops) {
        int bw = 12, bh = 96;
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas b = new Canvas(bmp);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setShader(new android.graphics.LinearGradient(0, 0, 0, bh, colors, stops, Shader.TileMode.CLAMP));
        b.drawRoundRect(new RectF(1, 0, bw - 1, bh), bw / 2f, bw / 2f, q);
        return bmp;
    }

    private void falling(Canvas c, float dt, float w, float h, int count, float size) {
        boolean dark = Theme.dark;
        Bitmap streak = streakBitmap(dark);
        if (fall == null || count != fallCount || size != fallSize) {
            fallCount = count;
            fallSize = size;
            fall = new float[count * 5];
            for (int i = 0; i < count; i++) seedDrop(i, w, h, true);
        }
        bmp.setColorFilter(null);
        bmp.setAlpha(dark ? 255 : 210);
        for (int i = 0; i < fallCount; i++) {
            int j = i * 5;
            fall[j + 1] += fall[j + 2] * dt;
            if (fall[j + 1] - fall[j + 4] > h) seedDrop(i, w, h, false);
            float x = fall[j], y = fall[j + 1], hw = fall[j + 3] / 2f;
            dst.set(x - hw, y - fall[j + 4], x + hw, y);
            c.drawBitmap(streak, null, dst, bmp);
        }
        bmp.setAlpha(255);
    }

    /** A new drop somewhere along the top (or anywhere, when the rain starts). */
    private void seedDrop(int i, float w, float h, boolean anywhere) {
        int j = i * 5;
        float sp = 300 + rnd.nextFloat() * 1200;                     // px a second
        float k = (sp - 300) / 1200f;                               // 0 slow and far .. 1 fast and near
        fall[j] = rnd.nextFloat() * w;
        fall[j + 2] = Ui.dp(sp) * fallSize;
        fall[j + 3] = Ui.dp(1f + k * 2.5f * rnd.nextFloat() + 0.4f) * fallSize;
        fall[j + 4] = Ui.dp(4f + k * 44f * (0.4f + 0.6f * rnd.nextFloat())) * fallSize;
        fall[j + 1] = anywhere ? rnd.nextFloat() * h : -rnd.nextFloat() * h * 0.15f;
    }

    private void rain(Canvas c, float dt, float rate, boolean storm) {
        for (RectF r : icons) {
            if (!onScreen(r)) continue;
            if (rnd.nextFloat() < rate * dt) {                 // a drop lands on the curve, not the empty corner
                float x = r.left + r.width() * (0.06f + rnd.nextFloat() * 0.88f);
                float top = iconTop(r, x);
                if (!Float.isNaN(top)) part(x, top - Ui.dp(70), 0, Ui.dp(storm ? 1100 : 900), 0, 0.075f, DROP, top);
            }
            if (rnd.nextFloat() < 0.18f * dt) {                // now and then a drip runs down the glass
                float x = r.left + r.width() * (0.2f + rnd.nextFloat() * 0.6f);
                float top = iconTop(r, x);
                if (Float.isNaN(top)) continue;
                part(x, top + Ui.dp(4), 0, Ui.dp(30 + rnd.nextInt(30)), 0, (r.bottom - top - Ui.dp(10)) / Ui.dp(45), DRIP, Ui.dp(2.2f));
            }
        }
        step(c, dt);
    }

    private void splash(float x, float y) {
        part(x, y, 0, 0, 0, 0.32f, RING, 0);
        int n = 4 + rnd.nextInt(3);
        for (int i = 0; i < n; i++) {
            float vx = (rnd.nextFloat() - 0.5f) * Ui.dp(240), vy = -Ui.dp(90 + rnd.nextInt(130));
            part(x, y, vx, vy, 0, 0.32f + rnd.nextFloat() * 0.18f, SPLASH, Ui.dp(1.3f + rnd.nextFloat()));
        }
    }

    private void hail(Canvas c, float dt) {
        for (RectF r : icons) {
            if (!onScreen(r) || rnd.nextFloat() > 1.6f * dt) continue;
            float x = r.left + r.width() * (0.08f + rnd.nextFloat() * 0.84f);
            float top = iconTop(r, x);
            if (Float.isNaN(top)) continue;
            part(x, top - Ui.dp(90), (rnd.nextFloat() - 0.5f) * Ui.dp(40), Ui.dp(700), 0, 1.6f, PELLET, top);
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
                bmp.setAlpha(190);
                dst.set(q[0] - Ui.dp(1.1f), q[1] - Ui.dp(40), q[0] + Ui.dp(1.1f), q[1]);
                c.drawBitmap(WeatherLayer.streak(), null, dst, bmp);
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
                    p.setColor(((int) ((1 - life) * 220) << 24) | 0xFFFFFF);
                    c.drawCircle(q[0], q[1], q[7], p);
                    break;
                case RING: {
                    float rw = Ui.dp(4) + life * Ui.dp(14);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Ui.dp(1.2f));
                    p.setColor(((int) ((1 - life) * 170) << 24) | 0xFFFFFF);
                    c.drawOval(q[0] - rw, q[1] - rw * 0.28f, q[0] + rw, q[1] + rw * 0.28f, p);
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case DRIP:
                    q[1] += q[3] * dt;
                    p.setColor(((int) (Math.min(1f, (1 - life) * 3f) * 110) << 24) | 0xFFFFFF);
                    c.drawCircle(q[0], q[1], q[7], p);
                    p.setStrokeWidth(q[7] * 0.9f);
                    p.setColor(((int) (Math.min(1f, (1 - life) * 3f) * 45) << 24) | 0xFFFFFF);
                    c.drawLine(q[0], q[1] - Ui.dp(14), q[0], q[1], p);     // the wet trail behind it
                    break;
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

    /** Each lightning strike lights every icon up white for a moment, with a bright rim. */
    private void lightning(Canvas c) {
        float on = back.bolt.level();
        if (on <= 0) return;
        for (RectF r : icons) {
            if (!onScreen(r)) continue;
            float s = Math.min(r.width(), r.height());
            path.set(Icons.squircle((r.left + r.right - s) / 2f, (r.top + r.bottom - s) / 2f, s));
            p.setStyle(Paint.Style.FILL);
            p.setColor(((int) (on * 140) << 24) | 0xF4F7FF);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(((int) (on * 255) << 24) | 0xFFFFFF);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
        }
        postInvalidateOnAnimation();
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
