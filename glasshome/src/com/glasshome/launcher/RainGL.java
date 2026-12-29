package com.glasshome.launcher;

/*
 * Rain on the window: a port of Codrops' "Rain & Water Effects" (RainEffect) by Lucas Bebber
 * (https://github.com/codrops/RainEffect), used under the Codrops licence (http://tympanus.net/codrops/licensing/,
 * MIT for the demos). The simulation follows raindrops.js and the final shader follows water.frag; drop-alpha.png
 * and drop-color.png in assets/rain come from the same demo.
 *
 * Changes for the car: the liquid map is drawn on the GPU instead of a 2D canvas (same compositing), it runs on
 * its own GL thread at 30 fps (two simulation steps per frame), the wallpaper is the scene behind the glass, and
 * the water can be tinted toward white.
 */

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Random;

/**
 * A SurfaceView, not a TextureView: its frames go straight to the display's own layer, so the rain never makes
 * the launcher redraw (a TextureView redrew the whole screen 30 times a second), and the display hardware
 * scales the small 640x360 picture up to the screen for free. It sits behind the window: the wallpaper view is
 * hidden while it shows (see onFirstFrame).
 *
 * With scene = true (the home screen and the Screen Savers, see {@link SaverWeather}) the weather itself is laid over the
 * wallpaper: moon, stars, clouds, fog, frost and lightning are drawn small into a see-through picture, and the
 * wallpaper under it stays as sharp as it is. Only rain puts wet glass in front of both, which then fades in and out.
 */
final class RainGL extends SurfaceView implements SurfaceHolder.Callback {

    // ------------------------------------------------------------ options (raindrops.js defaults + weather presets)

    static final class Opts {
        float minR = 20, maxR = 50;
        int maxDrops = 300;                     // (900 in the demo; every drop is drawn over the ones below it, which costs a small GPU most)
        float rainChance = 0.35f, rainLimit = 6;
        float dropletsRate = 50, dropletsMin = 3, dropletsMax = 5.5f;
        float dropletsCleaningRadiusMultiplier = 0.28f;
        boolean raining = true;
        float trailRate = 1, trailMin = 0.25f, trailMax = 0.35f;
        float spawnTop = -0.1f, spawnBottom = 0.95f;
        float collisionRadius = 0.45f, collisionRadiusIncrease = 0.0002f;
        float dropFallMultiplier = 1, collisionBoostMultiplier = 0.05f, collisionBoost = 1;
        boolean autoShrink = true;
        float deltaR() { return maxR - minR; }
    }

    /**
     * The weather, mapped to the wet-glass presets: drizzle is barely there, light rain gentle, moderate steady,
     * heavy dense and fast, and a thunderstorm is the heaviest with lightning. The GL thread blends every number
     * toward the new preset, so a weather change eases in instead of jumping.
     */
    void intensity(float strength, boolean drizzle, boolean storm) {
        preset(strength, drizzle, storm, false);
    }

    /** The Screen Saver rain scene: the real rain when it is raining, else gentle rain (never a thunderstorm). */
    void setupScene(float strength, boolean drizzle, boolean storm) {
        preset(strength, drizzle, storm, true);
    }

    private void preset(float s, boolean drizzle, boolean storm, boolean scene) {
        s = Math.max(0.04f, Math.min(1f, s));
        Opts o = new Opts();
        float sa;
        if (drizzle) {                                   // "drizzle": fine drops, mist and a few slow runs
            o.minR = 10; o.maxR = 34 + 14 * s; o.rainLimit = 2;
            o.rainChance = 0.07f + 0.34f * s; o.dropletsRate = 5 + 30 * s; o.dropletsMin = 3.4f; o.dropletsMax = 5.8f;
            o.trailRate = 0.8f + 0.4f * s;
            sa = 0.40f + 0.55f * s;
        } else if (storm) {                              // "storm": dense, fast, windblown runs (scaled a little by the storm's power)
            float k = clamp((s - 0.84f) / 0.16f);
            o.minR = 20; o.maxR = 58; o.rainLimit = 8;
            o.dropletsRate = 74 + 14 * k; o.dropletsMin = 3f; o.dropletsMax = 5.5f;
            o.rainChance = 0.40f + 0.03f * k; o.trailRate = 2.2f + 0.3f * k; o.trailMin = 0.25f; o.trailMax = 0.4f;
            sa = 1.24f + 0.10f * k;
        } else if (s < 0.32f) {                          // very light / light drizzle
            float k = clamp((s - 0.10f) / 0.22f);
            o.minR = 12; o.maxR = 40; o.rainLimit = 2;
            o.rainChance = 0.10f + 0.14f * k; o.dropletsRate = 10 + 20 * k; o.dropletsMin = 3.5f; o.dropletsMax = 6f;
            o.trailRate = 1.0f; sa = 0.52f + 0.20f * k;
        } else if (s < 0.52f) {                          // light rain: gentle, a few slow drops and runs
            float k = clamp((s - 0.32f) / 0.20f);
            o.minR = 15; o.maxR = 44 + 4 * k; o.rainLimit = 3;
            o.rainChance = 0.20f + 0.07f * k; o.dropletsRate = 26 + 14 * k; o.dropletsMin = 3.5f; o.dropletsMax = 5.8f;
            o.trailRate = 1.0f + 0.25f * k; sa = 0.72f + 0.14f * k;
        } else if (s < 0.78f) {                          // moderate rain
            float k = clamp((s - 0.52f) / 0.26f);
            o.minR = 18; o.maxR = 50 + 3 * k; o.rainLimit = 5;
            o.rainChance = 0.28f + 0.08f * k; o.dropletsRate = 42 + 22 * k; o.dropletsMin = 3.2f; o.dropletsMax = 5.8f;
            o.trailRate = 1.4f + 0.6f * k; sa = 0.92f + 0.16f * k;
        } else {                                         // heavy rain: dense and fast
            float k = clamp((s - 0.78f) / 0.22f);
            o.minR = 19; o.maxR = 55 + 2 * k; o.rainLimit = 7;
            o.rainChance = 0.36f + 0.05f * k; o.dropletsRate = 62 + 16 * k; o.dropletsMin = 3f; o.dropletsMax = 5.5f;
            o.trailRate = 1.9f + 0.4f * k; sa = 1.10f + 0.16f * k;
        }
        if (scene) o.rainLimit = Math.max(o.rainLimit, 4);
        o.rainChance *= 0.62f; o.dropletsRate *= 0.65f; o.trailRate *= 0.70f;       // a third fewer runs and drops than it once had
        target = o;
        targetStreak = sa;
    }

    private static float clamp(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }

    /** Scene: it isn't raining. No new drops; those on the glass run off or dry up, and the glass is clean again. */
    void dry() {
        Opts o = new Opts();
        o.raining = false;
        target = o;
        targetStreak = 0f;
    }

    // ------------------------------------------------------------ the living sky (scene only)

    /** What the sky and the glass look like; every number is eased toward the latest one, so weather flows. */
    static final class Sky {
        /** Cloud cover and how solid clouds are, stars, moon glow, fog, night (1) or day (0), rain-grey clouds. */
        float cover, clouds, star, moon, haze, night, grey;
        /** Thunderclouds (0..1), and how fast the clouds go (1 = a calm drift). */
        float storm, speed = 1f;
        /** The glass: how misted over (1 = as in the rain) and how far the frost has grown in from the edges. */
        float mist = 1f, frost;
        /** Curtains of rain in the distance; which clouds stand in the sky ({@link #PARTLY} ..). */
        float shaft;
        /** 1 = a whole sky of its own instead of the wallpaper (the two weather faces). */
        float full;
        int deck;

        void toward(Sky t, float k, float kFrost) {
            cover += (t.cover - cover) * k; clouds += (t.clouds - clouds) * k;
            star += (t.star - star) * k; moon += (t.moon - moon) * k; haze += (t.haze - haze) * k;
            night += (t.night - night) * k; grey += (t.grey - grey) * k;
            storm += (t.storm - storm) * k; speed += (t.speed - speed) * k;
            mist += (t.mist - mist) * k; shaft += (t.shaft - shaft) * k; full += (t.full - full) * k; frost += (t.frost - frost) * kFrost;
        }

        /** A clear day: nothing at all to lay over the wallpaper. */
        boolean empty() {
            return full < 0.01f && clouds < 0.01f && star < 0.01f && moon < 0.01f && haze < 0.01f && grey < 0.01f && storm < 0.01f && frost < 0.01f;
        }
    }

    private final boolean scene;
    private volatile Sky targetSky = new Sky();
    private final Sky sky = new Sky();              // GL thread only
    private boolean skyReady;
    private volatile Bitmap pendingArt, lastArt;
    private volatile boolean saving, still;
    private int texArtA, texArtB, texNoise, texMoon;    // the wallpaper (and the one it fades to), cloud noise, tonight's moon
    private float artMix;                           // 0 .. 1 while fading from wallpaper A to wallpaper B
    /** The weather over the wallpaper; both together for the wet glass to blur and bend; the wet glass itself. */
    private int[] skyT, sceneT, wetT;
    private float wet, enter;                       // how much of the wet glass shows; the weather coming up over the bare wallpaper
    private volatile float base = 1f;
    /** How bright the wallpaper is under the weather (dark mode, a face that needs it dimmer); the weather dims less. */
    void base(float b) { base = b; }
    /** The surface, and the size everything but the last pass is drawn at. */
    private int rw, rh;
    private final SkyLife life = new SkyLife();
    private float c1, c2, c3, skyDt;                // how far each layer of cloud has drifted; time since the last sky picture
    private float skyT0, skyAcc = 1f, dryFor;       // sky clock (s), time since the sky was last drawn, time without any drops
    private boolean glassDry;

    void look(Sky s) { targetSky = s; }

    /** Another wallpaper: the first one is there at once, later ones fade in over a second. */
    void scene(Bitmap b) { if (b != null && !b.isRecycled()) { lastArt = b; pendingArt = b; } }

    /** Battery saver: fewer frames. Reduced motion: the picture stands still. */
    void pace(boolean saving, boolean still) { this.saving = saving; this.still = still; }

    /** Nothing in the sky, nothing on the glass and no fade running: only the wallpaper is left, and it doesn't move. */
    private volatile boolean settled;
    boolean settled() { return settled; }
    /** Called on the UI thread when that becomes so. */
    Runnable onSettled;
    private float[] seenTint;                       // (GL thread) what the last frame was drawn with
    private float seenBase = -1f;
    private long movedAt;

    /** GL thread: true while the picture on the screen can simply stay there; a standing picture costs nothing. */
    private boolean rest(long now) {
        if (!scene || !shown) return false;
        if (colorMatrix != seenTint || base != seenBase) { seenTint = colorMatrix; seenBase = base; movedAt = now; }
        boolean calm = fallWant == 0 && fallN == 0 && glassDry && wet <= 0f && enter >= 1f && artMix <= 0f && pendingArt == null && !struck
                && targetSky.empty() && sky.empty() && now - movedAt > 400;
        if (calm && !settled) {
            android.util.Log.i(TAG, "rain effect: clear, resting");
            final Runnable r = onSettled;
            if (r != null) post(r);
        }
        settled = calm;
        return calm;
    }

    private volatile Opts target = new Opts();
    private volatile float targetStreak = 1f;
    private Opts opts = new Opts();             // what the simulation runs with right now (GL thread only)
    private float streakAmt = 1f;               // blended toward targetStreak (GL thread only)
    /** For a storm: the lightning that flashes the wet glass and the scene behind it. */
    volatile LiveWeather.Bolt bolt;

    /** Eases the simulation toward the latest weather preset; one short exp() a frame. */
    private void blend(float dt) {
        Opts t = target;
        if (t == null) return;
        float k = 1f - (float) Math.exp(-Math.min(0.12f, dt) * 1.7f);
        opts.minR += (t.minR - opts.minR) * k;
        opts.maxR += (t.maxR - opts.maxR) * k;
        opts.rainChance += (t.rainChance - opts.rainChance) * k;
        opts.rainLimit += (t.rainLimit - opts.rainLimit) * k;
        opts.dropletsRate += (t.dropletsRate - opts.dropletsRate) * k;
        opts.dropletsMin += (t.dropletsMin - opts.dropletsMin) * k;
        opts.dropletsMax += (t.dropletsMax - opts.dropletsMax) * k;
        opts.trailRate += (t.trailRate - opts.trailRate) * k;
        opts.trailMin += (t.trailMin - opts.trailMin) * k;
        opts.trailMax += (t.trailMax - opts.trailMax) * k;
        opts.raining = t.raining;
        streakAmt += (targetStreak - streakAmt) * k;
    }

    // ------------------------------------------------------------ the simulation (raindrops.js)

    private static final float W = 1280;            // the window measured in screen points (dpi 1)
    private float h = 720;
    private final Random rnd = new Random();

    private float random() { return rnd.nextFloat(); }
    private float random(float to) { return rnd.nextFloat() * to; }
    private float random(float from, float to) { return from + rnd.nextFloat() * (to - from); }
    private boolean chance(float c) { return rnd.nextFloat() <= c; }

    private static final class Drop {
        float x, y, r, spreadX, spreadY, momentum, momentumX, lastSpawn, nextSpawn, shrink;
        Drop parent;
        boolean isNew = true, killed;
        boolean trail;                  // one of the few drops that wipe a trail through the mist
    }

    private ArrayList<Drop> drops = new ArrayList<>(), next = new ArrayList<>();
    private float dropletsCounter;
    private int cleaning;                          // textureCleaningIterations
    private final float areaMultiplier = (float) Math.sqrt((1280f * 720f) / (1024f * 768f));

    // what the GPU has to draw this frame (collected over the simulation steps)
    private final FloatBuffer newDroplets = floats(4 * 3000), clears = floats(4 * 3000), wipes = floats(4 * 3000);
    private int nNewDroplets, nClears, nWipes;

    private final ArrayList<Drop> pool = new ArrayList<>();   // drops that ran off are reused: no GC pauses

    private Drop createDrop() {
        if (drops.size() >= opts.maxDrops * areaMultiplier * (small ? 0.7f : 1f)) return null;
        if (pool.isEmpty()) return new Drop();
        Drop d = pool.remove(pool.size() - 1);
        d.x = d.y = d.r = d.spreadX = d.spreadY = d.momentum = d.momentumX = d.lastSpawn = d.nextSpawn = d.shrink = 0;
        d.parent = null;
        d.isNew = true;
        d.killed = false;
        d.trail = false;
        return d;
    }

    private void updateRain(float ts, ArrayList<Drop> out) {
        Opts o = opts;
        if (!o.raining) return;
        float limit = o.rainLimit * ts * areaMultiplier;
        int count = 0;
        while (chance(o.rainChance * ts * areaMultiplier) && count < limit) {
            count++;
            float n = random();
            float r = o.minR + n * n * n * o.deltaR();
            Drop d = createDrop();
            if (d == null) break;
            d.x = random(W);
            d.y = random(h * o.spawnTop, h * o.spawnBottom);
            d.r = r;
            d.momentum = 1 + ((r - o.minR) * 0.1f) + random(2);
            d.spreadX = 1.5f;
            d.spreadY = 1.5f;
            out.add(d);
        }
    }

    private void updateDroplets(float ts) {
        Opts o = opts;
        if (cleaning > 0) cleaning--;
        if (o.raining) {
            dropletsCounter += o.dropletsRate * ts * areaMultiplier;
            while (dropletsCounter >= 1) {
                dropletsCounter--;
                float n = random();
                float r = o.dropletsMin + n * n * (o.dropletsMax - o.dropletsMin);
                if (nNewDroplets < 3000) { newDroplets.put(random(W)).put(random(h)).put(r).put(0); nNewDroplets++; }
            }
        }
    }

    private final Comparator<Drop> order = new Comparator<Drop>() {
        @Override public int compare(Drop a, Drop b) {
            float va = a.y * W + a.x, vb = b.y * W + b.x;
            return va > vb ? 1 : va == vb ? 0 : -1;
        }
    };

    private float k97, k4, k7;                     // per-step decay factors, worked out once (pow is slow on the A7)

    private static final int MAX_TRAILS = 4;      // only a few clear streaks through the mist at a time
    private int trails;

    private void updateDrops(float ts) {
        Opts o = opts;
        trails = 0;
        for (Drop d : drops) if (d.trail && !d.killed) trails++;
        k97 = (float) Math.pow(0.97, ts); k4 = (float) Math.pow(0.4, ts); k7 = (float) Math.pow(0.7, ts);
        next.clear();
        updateDroplets(ts);
        updateRain(ts, next);
        Collections.sort(drops, order);
        for (int i = 0; i < drops.size(); i++) {
            Drop drop = drops.get(i);
            if (drop.killed) continue;
            // gravity: a chance of the drop creeping down
            if (chance((drop.r - (o.minR * o.dropFallMultiplier)) * (0.1f / o.deltaR()) * ts))
                drop.momentum += random((drop.r / o.maxR) * 4);
            // clean small drops
            if (o.autoShrink && drop.r <= o.minR && chance(0.05f * ts)) drop.shrink += 0.01f;
            if (!o.raining && chance(0.04f * ts)) drop.shrink += 0.02f;          // the rain stopped: every drop dries up
            drop.r -= drop.shrink * ts;
            if (drop.r <= 0) drop.killed = true;
            // trails
            if (o.raining) {
                drop.lastSpawn += drop.momentum * ts * o.trailRate;
                if (drop.lastSpawn > drop.nextSpawn) {
                    Drop t = createDrop();
                    if (t != null) {
                        t.x = drop.x + (random(-drop.r, drop.r) * 0.1f);
                        t.y = drop.y - (drop.r * 0.01f);
                        t.r = drop.r * random(o.trailMin, o.trailMax);
                        t.spreadY = drop.momentum * 0.1f;
                        t.parent = drop;
                        next.add(t);
                        drop.r *= k97;
                        drop.lastSpawn = 0;
                        drop.nextSpawn = random(o.minR, o.maxR) - (drop.momentum * 2 * o.trailRate) + (o.maxR - drop.r);
                    }
                }
            }
            // normalise spread
            drop.spreadX *= k4;
            drop.spreadY *= k7;
            // position
            boolean moved = drop.momentum > 0;
            if (moved && !drop.killed) {
                drop.y += drop.momentum;
                drop.x += drop.momentumX;
                if (drop.y > h + drop.r) drop.killed = true;
            }
            // collision
            boolean check = (moved || drop.isNew) && !drop.killed;
            drop.isNew = false;
            if (check) {
                int end = Math.min(drops.size(), i + 30);       // (70 in the demo: the nearest neighbours are enough)
                for (int j = i + 1; j < end; j++) {
                    Drop d2 = drops.get(j);
                    if (drop != d2 && drop.r > d2.r && drop.parent != d2 && d2.parent != drop && !d2.killed) {
                        float dx = d2.x - drop.x, dy = d2.y - drop.y;
                        float d = (float) Math.sqrt(dx * dx + dy * dy);
                        if (d < (drop.r + d2.r) * (o.collisionRadius + (drop.momentum * o.collisionRadiusIncrease * ts))) {
                            float a1 = (float) Math.PI * drop.r * drop.r, a2 = (float) Math.PI * d2.r * d2.r;
                            float targetR = (float) Math.sqrt((a1 + (a2 * 0.8f)) / Math.PI);
                            if (targetR > o.maxR) targetR = o.maxR;
                            drop.r = targetR;
                            drop.momentumX += dx * 0.1f;
                            drop.spreadX = 0;
                            drop.spreadY = 0;
                            d2.killed = true;
                            drop.momentum = Math.max(d2.momentum, Math.min(40, drop.momentum + (targetR * o.collisionBoostMultiplier) + o.collisionBoost));
                        }
                    }
                }
            }
            // slow down
            drop.momentum -= Math.max(1, (o.minR * 0.5f) - drop.momentum) * 0.1f * ts;
            if (drop.momentum < 0) drop.momentum = 0;
            drop.momentumX *= k7;
            if (!drop.killed) {
                next.add(drop);
                if (moved && o.dropletsRate > 0 && nClears < 3000) {
                    clears.put(drop.x).put(drop.y).put(drop.r * o.dropletsCleaningRadiusMultiplier).put(0);
                    nClears++;
                }
                if (!drop.trail && trails < MAX_TRAILS && drop.momentum > 4 && drop.r > 14) { drop.trail = true; trails++; }
                if (drop.trail && drop.momentum > 1 && nWipes < 3000) {   // it wipes the mist off the glass
                    wipes.put(drop.x).put(drop.y).put(drop.r * 0.3f).put(0);   // a thin trail, narrower than the drop
                    nWipes++;
                }
            }
        }
        for (Drop d : drops) if (d.killed && pool.size() < 600) { d.parent = null; pool.add(d); }
        for (Drop d : next) if (d.parent != null && d.parent.killed) d.parent = null;
        ArrayList<Drop> t = drops;
        drops = next;
        next = t;
    }

    // ------------------------------------------------------------ the view and its thread

    private volatile Bitmap pendingBg, lastBg;
    private volatile float[] colorMatrix;
    private volatile boolean running, resized;
    private volatile Thread thread;
    private Surface surface;
    /** Called on the UI thread once the rain is on screen (the wallpaper view can then hide). */
    Runnable onFirstFrame;
    private volatile boolean shown;
    /**
     * Shown in place of the rain until its first frame is drawn (the wallpaper as it looks now), so starting up,
     * or coming back to the home screen, never flashes black.
     */
    private android.graphics.drawable.Drawable cover;

    void cover(android.graphics.drawable.Drawable d) { cover = d; if (!shown) setBackground(d); }

    /** Something busy is on screen (the music page with its lyrics): the rain steps down to 24 fps to leave room. */
    void busyUi(boolean busy) { uiBusy = busy; }
    private volatile boolean uiBusy;
    private boolean glassTurn;
    private float glassDt, glassStep;
    private int sw, sh;
    private final Context ctx;
    /** Called on the UI thread if the GPU can't do it. */
    Runnable onFail;
    private static final String TAG = "GlassHome";
    /** Drawn at this share of the screen's size and scaled up by the view. */
    private static final float SCALE = 0.5f;      // (the car's GPU is a single-core Mali-T820: 640x360 is plenty)
    /** How white the water looks (0: just the scene through it, as in the original). */
    private static final float WHITE = 0f;     // 0 = exactly as the original

    RainGL(Context c) { this(c, false); }

    RainGL(Context c, boolean scene) {
        super(c);
        ctx = c;
        this.scene = scene;
        if (scene) { setClickable(false); setFocusable(false); }
        DimLayout.seeThrough(this);
        getHolder().addCallback(this);
        getHolder().setFormat(PixelFormat.RGBA_8888);
    }

    void background(Bitmap b) {
        if (b == null || b.isRecycled() || b.getWidth() < 8) return;
        try {
            int w = Math.max(8, Math.round(b.getWidth() * SCALE)), hh = Math.max(8, Math.round(b.getHeight() * SCALE));
            Bitmap s = Bitmap.createScaledBitmap(b, w, hh, true);
            if (s == b) s = b.copy(Bitmap.Config.ARGB_8888, false);
            lastBg = s;
            pendingBg = s;
        } catch (Throwable ignored) {}
    }

    void tint(float[] m) { colorMatrix = m; }

    void rain(boolean on) {
        if (!on) shown = false;
        if (on && getVisibility() != VISIBLE) cleaning = 50;
        if (on != (getVisibility() == VISIBLE)) {
            setVisibility(on ? VISIBLE : GONE);
            DimLayout d = DimLayout.around(this);
            if (d != null) d.invalidate();
        }
        if (on) start(); else stop();
    }

    /** With the wallpaper itself in the picture it has the screen's own size (up to 1280 wide); wet glass alone is soft anyway. */
    private float scale(int w) { return scene ? Math.min(1f, (lowRam(ctx) ? 960f : 1280f) / w) : SCALE; }

    @Override protected void onSizeChanged(int w, int hh, int ow, int oh) {
        super.onSizeChanged(w, hh, ow, oh);
        if (w > 0 && hh > 0)                                   // drawn small; the display scales it up
            getHolder().setFixedSize(Math.max(16, Math.round(w * scale(w))), Math.max(16, Math.round(hh * scale(w))));
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {}

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int hh) {
        boolean first = surface == null;
        surface = holder.getSurface();
        if (!first && (w != sw || hh != sh)) resized = true;
        sw = w; sh = hh;
        if (getVisibility() == VISIBLE) start();
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        stop(true);
        surface = null;
        shown = false;                                         // next time it comes back: covered until drawn
        if (cover != null) setBackground(cover);
    }

    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v == VISIBLE && getVisibility() == VISIBLE) start(); else stop();
    }

    /** The one before this: its GL must be gone before the next may use the surface. Waited for off the screen's thread. */
    private Thread before;

    private synchronized void start() {
        if (running || surface == null || sw <= 0) return;
        if (!shown && cover != null && getBackground() == null) setBackground(cover);
        running = true;
        final Surface st = surface;
        final Thread old = before;
        thread = new Thread(new Runnable() { @Override public void run() {
            foreground();
            if (old != null) try { old.join(4000); } catch (InterruptedException ignored) {}
            if (mine()) loop(st);
        } }, "rain-effect");
        thread.start();
    }

    /**
     * A little behind the screen's own thread, but not "background": Java's NORM_PRIORITY - 1 means that on Android, and there every
     * sleep takes 40 ms longer than asked. The rain ran at 12 to 15 frames a second for that reason alone.
     */
    static void foreground() { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 2); }

    /** False as soon as this thread has been told to stop, also when another has already been started after it. */
    private boolean mine() { return running && thread == Thread.currentThread(); }

    private void stop() { stop(false); }

    /** gone: the surface is being taken away, only then the screen has to wait until nothing draws on it any more. */
    private synchronized void stop(boolean gone) {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) before = t;
        t = before;
        if (gone && t != null && t != Thread.currentThread()) {
            try { t.join(500); } catch (InterruptedException ignored) {}
        }
    }

    private void fail(String why, Throwable t) {
        if (!mine()) return;                                          // (it was on its way out anyway)
        android.util.Log.w(TAG, "rain effect: FAILED " + why, t);
        running = false;
        final Runnable r = onFail;
        if (r != null) post(r);
    }

    private int frames, checks;
    private long statAt, simNs, drawNs, swapNs;
    private boolean warm;
    private int frameMs = 33;
    private float busy;
    private float streakQ = 1f;                 // 1 = all four falling layers, less when the unit is busy
    private float timeAcc;                      // seconds of falling-rain animation

    private void loop(Surface st) {
        try {
            if (!eglUp(st)) { fail("egl 0x" + Integer.toHexString(EGL14.eglGetError()), null); return; }
            if (!setup()) return;                                     // (gone again before it was ready)
            android.util.Log.i(TAG, "rain effect: ready " + sw + "x" + sh + (scene ? " over the wallpaper" : "") + " on " + GLES20.glGetString(GLES20.GL_RENDERER));
            opts = target;
            streakAmt = targetStreak;
            long last = SystemClock.uptimeMillis();
            statAt = last;
            while (mine()) {
                long now = SystemClock.uptimeMillis();
                float dt = Math.min(0.1f, (now - last) / 1000f);
                last = now;
                blend(dt);
                if (resized) { resized = false; sizeTargets(); movedAt = now; }
                Bitmap b = pendingBg;
                if (b != null) { pendingBg = null; loadBackground(b); }
                if (scene) stepSky(dt);
                if (asleep(now)) { SystemClock.sleep(120); frames = 0; simNs = drawNs = swapNs = 0; statAt = now; continue; }
                if (rest(now)) {
                    frames = 0; simNs = drawNs = swapNs = 0; statAt = now;
                    SystemClock.sleep(80);
                    continue;
                }
                if (bgReady && !warm && !opts.raining) warm = true;           // (starts dry)
                if (bgReady && !warm) {                                // shown already wet
                    warm = true;
                    for (int i = 0; i < 240 && mine(); i++) {
                        updateDrops(1f);
                        if (i % 20 == 19) { wipes.clear(); nWipes = 0; frame(false); }   // (the mist starts whole)
                    }
                }
                if (bgReady) {
                    long t0 = System.nanoTime();
                    // Codrops steps in 60ths of a second (at most 1.1 per step); we draw 30 a second: two steps each
                    // The water on the glass creeps: on a small GPU it moves on in every second picture only, the falling rain in every one.
                    glassDt += dt;
                    glassTurn = !small || !shown || wet < 1f || !glassTurn;
                    if (glassTurn) {
                        float ts = Math.min(small ? 5f : 2.2f, glassDt * 60f);
                        int steps = small ? Math.max(1, Math.round(ts / 1.6f)) : ts > 1.1f ? 2 : 1;
                        if (!glassDry && !still) for (int i = 0; i < steps; i++) updateDrops(ts / steps);
                        glassStep = glassDt;
                        glassDt = 0f;
                    }
                    lastDt = dt;
                    long t1 = System.nanoTime();
                    frame(true);
                    long t2 = System.nanoTime();
                    if (!EGL14.eglSwapBuffers(dpy, win)) { fail("swap 0x" + Integer.toHexString(EGL14.eglGetError()), null); break; }
                    long t3 = System.nanoTime();
                    simNs += t1 - t0; drawNs += t2 - t1; swapNs += t3 - t2;
                    frames++;
                    if (!shown) {                                // the rain is up: the cover can go
                        shown = true;
                        final Runnable r = onFirstFrame;
                        post(new Runnable() { @Override public void run() { setBackground(null); if (r != null) r.run(); } });
                    }
                    if (checks < 3) {
                        checks++;
                        int err = GLES20.glGetError();
                        if (err != 0) android.util.Log.w(TAG, "rain effect: gl error 0x" + Integer.toHexString(err));
                    }
                }
                if (now - statAt > 10000) {
                    int f = Math.max(1, frames);
                    android.util.Log.i(TAG, "rain effect: " + frames / 10 + " fps, " + drops.size() + " drops, ms per frame: sim "
                            + simNs / f / 100000 / 10f + " draw " + drawNs / f / 100000 / 10f + " swap " + swapNs / f / 100000 / 10f);
                    frames = 0;
                    simNs = drawNs = swapNs = 0;
                    statAt = now;
                }
                long spent = SystemClock.uptimeMillis() - now;
                busy = busy * 0.95f + spent * 0.05f;                  // if the unit can't keep 30, settle at 24
                if (busy > 30 && frameMs == 33) {
                    frameMs = 42; streakQ = 0.6f;
                    if (scene && !lowSky) { lowSky = true; free(skyT); skyT = skyTarget(); skyAcc = 1f; }
                    android.util.Log.i(TAG, "rain effect: busy, 24 fps, 2 streak layers");
                } else if (busy > 36 && frameMs >= 42 && streakQ > 0.25f) {
                    streakQ = 0.2f;
                    android.util.Log.i(TAG, "rain effect: busy, 1 streak layer");
                } else if (busy < 18 && frameMs >= 42 && streakQ <= 0.25f) {
                    streakQ = 0.6f;
                } else if (busy < 18 && frameMs == 42 && !small) {
                    frameMs = 33; streakQ = 1f;
                    android.util.Log.i(TAG, "rain effect: recovered, 30 fps");
                }
                int every = uiBusy ? Math.max(frameMs, 42) : frameMs;
                if (scene) {
                    if (glassDry && wet <= 0f && enter >= 1f && artMix <= 0f && !struck && fallWant == 0 && fallN == 0) every = Math.max(every, sky.star > 0.05f && frameMs == 33 ? 42 : 83);   // clouds alone drift a pixel at a time: 12 fps look the same
                    else if (glassDry) every = Math.max(every, frameMs == 33 ? 42 : 66);   // clouds and stars: 24 fps, less on a busy unit
                    if (saving) every = Math.max(every, 66);
                    if (still && artMix <= 0f) every = 400;
                }
                long sleep = every - spent;
                if (sleep > 0) SystemClock.sleep(sleep);
            }
        } catch (Throwable t) {
            fail("crash", t);
        } finally {
            eglDown();
        }
    }

    // ------------------------------------------------------------ GL

    private EGLDisplay dpy;
    private EGLContext egl;
    private EGLSurface win;

    private boolean eglUp(Surface st) {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) return false;
        int[] attr = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
        EGLConfig[] cfg = new EGLConfig[1];
        int[] n = new int[1];
        if (!EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0) || n[0] == 0) return false;
        egl = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        win = EGL14.eglCreateWindowSurface(dpy, cfg[0], st, new int[]{EGL14.EGL_NONE}, 0);
        return win != null && win != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(dpy, win, win, egl);
    }

    private void eglDown() {
        bgReady = false;
        if (dpy == null) return;
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (win != null) EGL14.eglDestroySurface(dpy, win);
        if (egl != null) EGL14.eglDestroyContext(dpy, egl);
        EGL14.eglTerminate(dpy);
        dpy = null; win = null; egl = null;
        droplets = liquid = blurA = blurB = fgT = mistT = null;
        texScene = 0;
        texArtA = texArtB = texNoise = 0;
        skyT = sceneT = wetT = null;
        texMoon = 0;
        deckA = deckB = null;
        deckMix = deckIn = 0f;
        wet = enter = 0f;
        artMix = 0f;
        glassDry = false;
        dryFor = 0f;
        skyAcc = 1f;
        if (lastArt != null && pendingArt == null) pendingArt = lastArt;
        locs.clear();
        checks = 0;
        warm = false;
        if (lastBg != null && pendingBg == null) pendingBg = lastBg;
    }

    private static final String VS_QUAD =
            "attribute vec2 aPos; attribute vec2 aUV; varying vec2 vUV;\n" +
            "void main(){ vUV = aUV; gl_Position = vec4(aPos, 0.0, 1.0); }";
    // sprites in screen points (y down, like the canvas), carrying the drop's depth
    private static final String VS_SPRITE =
            "attribute vec2 aPos; attribute vec2 aUV; attribute float aSize; uniform vec2 uView;\n" +
            "varying vec2 vUV; varying float vSize;\n" +
            "void main(){ vUV = aUV; vSize = aSize;\n" +
            " gl_Position = vec4(aPos.x / uView.x * 2.0 - 1.0, 1.0 - aPos.y / uView.y * 2.0, 0.0, 1.0); }";
    // renderDropsGfx(): drop-color, "screen"-blended with blue = depth, cut to drop-alpha; drawn source-over
    private static final String FS_DROP =
            "precision mediump float; varying vec2 vUV; varying float vSize; uniform sampler2D uColor, uAlpha;\n" +
            "void main(){ vec3 c = texture2D(uColor, vUV).rgb; float a = texture2D(uAlpha, vUV).a;\n" +
            " c.b = 1.0 - (1.0 - c.b) * (1.0 - vSize);\n" +
            " gl_FragColor = vec4(c * a, a); }";
    // clearDroplets(): a solid circle, "destination-out"
    private static final String FS_CLEAR =
            "precision mediump float; varying vec2 vUV;\n" +
            "void main(){ float d = length(vUV - 0.5) * 2.0; gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0 - smoothstep(0.92, 1.0, d)); }";
    // wiping the mist: a soft-edged spot
    private static final String FS_WIPE =
            "precision mediump float; varying vec2 vUV;\n" +
            "void main(){ float d = length(vUV - 0.5) * 2.0; gl_FragColor = vec4(0.0, 0.0, 0.0, (1.0 - smoothstep(0.45, 1.0, d)) * 0.9); }";
    private static final String FS_FILL =
            "precision mediump float; uniform vec4 uColor; void main(){ gl_FragColor = uColor; }";
    private static final String FS_COPY =
            "precision mediump float; varying vec2 vUV; uniform sampler2D uTex;\n" +
            "void main(){ gl_FragColor = texture2D(uTex, vUV); }";
    private static final String FS_BLUR =
            "precision mediump float; varying vec2 vUV; uniform sampler2D uTex; uniform vec2 uStep;\n" +
            "void main(){\n" +
            " vec3 c = texture2D(uTex, vUV).rgb * 0.2270;\n" +
            " c += (texture2D(uTex, vUV + uStep * 1.3846).rgb + texture2D(uTex, vUV - uStep * 1.3846).rgb) * 0.3162;\n" +
            " c += (texture2D(uTex, vUV + uStep * 3.2308).rgb + texture2D(uTex, vUV - uStep * 3.2308).rgb) * 0.0703;\n" +
            " gl_FragColor = vec4(c, 1.0); }";
    // water.frag (no parallax, no shine, no shadow: as the weather demo uses it); the liquid map is stored
    // premultiplied here, so it is unpremultiplied first; the scene textures are bottom-up like the screen
    // Frost on the glass (scene only): ice grows in from the edges in crystals.
    private static final String GLSL_FROST =
            "vec2 frost(vec2 tc){\n" +                                             // x = how thick, y = its crystals
            " vec2 q = tc * vec2(uAspect, 1.0);\n" +
            " vec2 e = min(tc, 1.0 - tc) * vec2(uAspect, 1.0);\n" +
            " float edge = e.x * e.y / (e.x + e.y + 0.001) * 1.25;\n" +          // (deeper in the corners)
            " float n = texture2D(uNoise, q * 0.53 + 0.11).r * 0.50 + texture2D(uNoise, q.yx * vec2(1.7, 1.9) + 0.37).r * 0.30 + texture2D(uNoise, q * vec2(6.1, 5.3)).r * 0.20;\n" +
            " return vec2(smoothstep(0.0, 0.24, 0.20 * uFrost * (0.45 + 1.1 * n) - edge + 0.03) * smoothstep(0.0, 0.10, uFrost),\n" +
            "  smoothstep(0.30, 0.62, texture2D(uNoise, vec2(q.x * 2.9 + q.y * 1.3, q.y * 3.1 - q.x * 0.7) + n * 0.6).r * texture2D(uNoise, vec2(q.y * 5.3 + q.x * 1.7, q.x * 4.9)).r * 1.6)); }\n";

    private static final String HIGHP =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n";

    // The last pass (scene only): the wallpaper as it is, the weather over it, and in rain the wet glass in front of both.
    private static final String FS_OUT = HIGHP +
            "varying vec2 vUV; uniform sampler2D uA, uB, uOver, uWetT; uniform float uMix, uWet, uEnter, uBase;\n" +
            "uniform mat4 uCM; uniform vec3 uCO;\n" +
            "void main(){\n" +
            " if (uWet > 0.999) {\n" +                                       // all of it behind wet glass (nearly always in rain): one picture is enough
            "  gl_FragColor = vec4(clamp((uCM * vec4(texture2D(uWetT, vUV).rgb, 1.0)).rgb + uCO, 0.0, 1.0), 1.0); return;\n" +
            " }\n" +
            " vec2 a = vec2(vUV.x, 1.0 - vUV.y);\n" +                        // (the picture's top row is first)
            " vec3 col = texture2D(uA, a).rgb;\n" +
            " if (uMix > 0.0) col = mix(col, texture2D(uB, a).rgb, uMix);\n" +
            " vec4 o = texture2D(uOver, vUV) * uEnter;\n" +
            " col = col * uBase * (1.0 - o.a) + o.rgb * mix(uBase, 1.0, 0.55);\n" +
            " if (uWet > 0.0) col = mix(col, texture2D(uWetT, vUV).rgb, uWet);\n" +
            " col = (uCM * vec4(col, 1.0)).rgb + uCO;\n" +
            " gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0); }";

    // The weather (scene only) as a see-through picture: l = the light it adds, 1 - t = how much of what is behind it hides. y runs up.
    // uFull = 1 (the two weather faces): a whole sky of its own; the colours of the air come from real HDR photographs of the sky.
    private static final String FS_SKY = HIGHP + SkyLife.GLSL_CLOUD +
            "varying vec2 vUV; uniform sampler2D uA, uMoonT; uniform vec2 uMoonP; uniform vec3 uBolt;\n" +
            "uniform vec3 uAirH, uAirM, uAirZ, uSunC, uAmbC, uFogC; uniform vec2 uC3; uniform float uFull, uShaft, uFogQ;\n" +
            "uniform float uStar, uMoon, uHaze, uNight, uGrey, uStorm, uFrost;\n" + GLSL_FROST +
            "vec3 l; float t;\n" +
            "void over(vec3 c, float m){ l = mix(l, c, m); t *= 1.0 - m; }\n" +
            "vec3 film(vec3 x){ x = max(x, 0.0); return sqrt(clamp(x * (2.51 * x + 0.03) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0)); }\n" +   // HDR light onto a screen, as a camera would
            "void main(){\n" +
            " float e = vUV.y;\n" +
            " vec2 q = vec2(vUV.x * uAspect, e);\n" +
            " float up = smoothstep(0.05, 0.45, e);\n" +
            " vec3 cl = cloud(vUV);\n" +
            " vec3 air = mix(mix(uAirH, uAirM, smoothstep(0.0, 0.34, e)), uAirZ, smoothstep(0.22, 1.05, e));\n" +
            " float side = exp(-1.5 * length((vUV - vec2(1.22, 0.92)) * vec2(1.25, 1.0)));\n" +            // it is lighter towards the sun, which itself is out of the picture
            " air += uSunC * side * 0.16 * (1.0 - uCover * 0.7);\n" +
            " l = film(air) * uFull;\n" +
            " t = (1.0 - 0.34 * uStar - 0.08 * uGrey) * (1.0 - uFull);\n" +       // a clear night is dark enough for its stars, rain greys the light
            " if (uStar > 0.01) {\n" +                                              // the Milky Way: a faint, patchy band across the night
            "  vec2 b = vec2(q.x * 0.80 + q.y * 0.60, q.y * 0.80 - q.x * 0.60);\n" +
            "  float band = exp(-pow((b.y + 0.22 + 0.05 * sin(b.x * 3.0)) * 5.2, 2.0));\n" +
            "  float dust = texture2D(uNoise, b * vec2(0.55, 1.3)).r * 0.65 + texture2D(uNoise, b * vec2(1.9, 3.3) + 0.4).r * 0.35;\n" +
            "  l += mix(vec3(0.26, 0.32, 0.50), vec3(0.46, 0.40, 0.44), dust) * band * smoothstep(0.30, 0.85, dust) * 0.40 * uStar * up;\n" +
            " }\n" +
            " if (uMoon > 0.01) {\n" +
            "  vec2 mp = (q - uMoonP * vec2(uAspect, 1.0)) / 0.312;\n" +       // (the picture is six moon radii wide)
            "  if (max(abs(mp.x), abs(mp.y)) < 0.5) { vec4 m = texture2D(uMoonT, vec2(mp.x + 0.5, 0.5 - mp.y)) * uMoon; l = l * (1.0 - m.a) + m.rgb; t *= 1.0 - m.a; }\n" +
            "  float md = length(mp) * 0.312;\n" +
            "  l += vec3(0.52, 0.63, 0.88) * (exp(-md * 5.0) * 0.13 + exp(-md * 3.0) * cl.x * 0.20) * uMoon;\n" +   // (clouds near it catch its light)
            " }\n" +
            // the clouds in this hour's light; far ones sink into the haze over the horizon
            " vec3 lit = uSunC * cl.y * (0.80 + 0.55 * side) + uAmbC * cl.z;\n" +
            // lightning inside them: it soaks through where they are thin, their folds stand out dark against it
            " float bz = uBolt.z;\n" +
            " if (bz > 0.004) {\n" +
            "  vec2 bv = (q - vec2(uBolt.x * uAspect, uBolt.y)) * vec2(1.0, 1.55);\n" +
            "  float bd = dot(bv, bv);\n" +
            "  float fold = 0.20 + 3.2 * cl.z * cl.z / 0.06 * 0.30 + cl.y * 1.4;\n" +
            "  lit += bz * fold * (vec3(1.55, 1.65, 2.25) / (1.0 + bd * 95.0) + vec3(0.24, 0.27, 0.42) / (1.0 + bd * 7.0));\n" +
            " }\n" +
            " float far = exp(-e * mix(7.5, 4.6 + 1.8 * uStorm, uGrey)) * mix(0.62, 0.90 - 0.30 * uStorm, uGrey);\n" +
            " lit = mix(lit, uAirH * (1.0 + bz * 0.35), far);\n" +
            " over(film(lit), cl.x * mix(mix(0.06, 0.76, smoothstep(0.08, 0.72, e)) * (1.0 - 0.16 * uGrey), 1.0, uFull));\n" +       // (over a wallpaper it still shows through)
            " l += bz * (1.0 - uFull) * vec3(0.05, 0.056, 0.085);\n" +
            " if (uFull < 1.0) { float k = 1.0 - 0.30 * uStorm * (1.0 - uFull); t *= k; }\n" +           // a thunderstorm turns the day to dusk
            // rain far away hangs under the clouds in slanting curtains
            " if (uShaft > 0.01) {\n" +
            "  float sx = q.x + e * 0.13;\n" +
            "  float s = texture2D(uNoise, vec2(sx * 0.33 + uC2.x, 0.13 + e * 0.03)).r * 0.62 + texture2D(uNoise, vec2(sx * 1.30 + uC2.x * 2.0, 0.57 + e * 0.05)).r * 0.38;\n" +
            "  over(film(mix(uAirH, uAmbC * 0.30, 0.35) * (1.0 + bz * 0.6)), smoothstep(0.38, 0.72, s) * uShaft * (1.0 - smoothstep(0.10, 0.72, e)) * mix(0.40, 0.80, uFull));\n" +
            " }\n" +
            // fog: marched through four slices of drifting, uneven air, near ones faster and coarser; each hides a part of the rest
            " if (uHaze > 0.01) {\n" +
            "  float seen = 1.0, lightIn = 0.0;\n" +
            "  for (int i = 0; i < 4; i++) {\n" +
            "   float z = float(i), f = 0.22 + 0.17 * z;\n" +
            "   if (z > uFogQ) break;\n" +
            "   float n = texture2D(uNoise, vec2(q.x * f, q.y * f * 2.3) + vec2(uC3.x * (1.35 - 0.28 * z) + z * 0.31, z * 0.23 + uC2.x * 0.4)).r;\n" +
            "   float n2 = texture2D(uNoise, vec2(q.x * f * 2.9 + uC3.x * 1.9, q.y * f * 5.6 + z * 0.4)).r;\n" +
            "   float d = smoothstep(0.24, 0.86, n * 0.72 + n2 * 0.28 + 0.20 * (0.55 - e)) * (0.62 + 0.55 * exp(-e * 2.2));\n" +
            "   float a = 1.0 - exp(-d * uHaze * 0.62);\n" +
            "   lightIn += seen * a * (0.58 + 0.42 * e + 0.62 * (n2 - 0.5) - 0.34 * (n - 0.5) + 0.12 * z); seen *= 1.0 - a;\n" +
            "  }\n" +
            "  float m = 1.0 - seen;\n" +
            "  if (m > 0.001) over(film(uFogC * lightIn / m), m * mix(0.72, 1.0, uFull));\n" +
            " }\n" +
            // frost: its ice takes on the light that is behind it
            " if (uFrost > 0.004) {\n" +
            "  vec2 f = frost(vUV);\n" +
            "  float lum = dot(texture2D(uA, vec2(vUV.x, 1.0 - vUV.y)).rgb * t + l, vec3(0.30, 0.59, 0.11));\n" +
            "  over(vec3(0.80, 0.89, 1.0) * (0.30 + 0.62 * lum + 0.16 * f.y), f.x * (0.48 + 0.34 * f.y));\n" +
            " }\n" +
            // graded like film: soft contrast, colours held back, more so the greyer the weather; a hair of noise against banding
            " if (uFull > 0.0) {\n" +
            "  float y = dot(l, vec3(0.30, 0.59, 0.11));\n" +
            "  vec3 g = mix(vec3(y), l, mix(0.98, 0.80, uGrey));\n" +
            "  g = mix(g, g * g * (3.0 - 2.0 * g), 0.22);\n" +
            "  g *= mix(vec3(1.0), vec3(0.965, 0.995, 1.03), max(uGrey, uNight * 0.6));\n" +
            "  l = mix(l, g, uFull) + (texture2D(uNoise, gl_FragCoord.xy * 0.37).r - 0.5) * 0.008;\n" +
            " }\n" +
            " gl_FragColor = vec4(clamp(l, 0.0, 1.0), 1.0 - t); }";

    // (compiled with SCENE for the weather over a wallpaper, where the rain falls on a layer of its own in front of the clock)
    private static final String FS_WATER =
            "uniform sampler2D uWaterMap, uFg, uBg, uSharp, uMist; uniform vec2 uResolution;\n" +
            "uniform float uMinRefraction, uRefractionDelta, uBrightness, uAlphaMultiply, uAlphaSubtract;\n" +
            "uniform float uWhite, uFlash, uTime, uWind, uStreakQ, uStreakAmt, uAspect, uSpec, uMistK, uBoltX, uMilk;\n" +
            "uniform mat4 uCM; uniform vec3 uCO;\n" +
            "vec4 blend(vec4 bg, vec4 fg){ vec3 bgm = bg.rgb * bg.a; vec3 fgm = fg.rgb * fg.a; float ia = 1.0 - fg.a;\n" +
            " float a = fg.a + bg.a * ia; vec3 rgb = a != 0.0 ? (fgm + bgm * ia) / a : vec3(0.0); return vec4(rgb, a); }\n" +
            "float rh21(vec2 p){ p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }\n" +
            // one depth layer of falling rain in front of the window: thin far to wide near, leaning with the wind,
            // a bright leading head at the bottom and a tail fading upward (p is y-down, aspect-scaled)
            "float sLayer(vec2 p, float cols, float rows, float speed, float len, float wpx, float alpha, float seed){\n" +
            " float slant = uWind * (0.30 + speed * 0.55);\n" +
            " float x = p.x - slant * (p.y - 0.5) - uWind * uTime * 0.22;\n" +
            " float gx = x * cols;\n" +
            " float ci = floor(gx);\n" +
            " float fx = fract(gx) - 0.5;\n" +
            " float h1 = rh21(vec2(ci, seed));\n" +
            " float h2 = rh21(vec2(ci + 17.0, seed + 3.1));\n" +
            " float dx = abs(fx - (h1 - 0.5) * 0.64);\n" +
            " float w = max(0.75, wpx * (0.55 + 0.65 * h2)) * cols / uResolution.x;\n" +
            " float yy = p.y * rows - uTime * speed * rows * (0.80 + 0.40 * h2) + h1 * 11.0;\n" +
            " float f = fract(yy);\n" +
            " float lenS = clamp(len * rows, 0.05, 0.75);\n" +
            " float a = 1.0 - clamp((1.0 - f) / lenS, 0.0, 1.0);\n" +
            " a = a * (0.50 + 0.50 * a);\n" +
            " return alpha * (1.0 - smoothstep(0.0, w, dx)) * a * (0.45 + 0.55 * h2);\n" +
            "}\n" +
            "float streaks(vec2 tc){\n" +
            " vec2 p = vec2(tc.x * uAspect, 1.0 - tc.y);\n" +
            " float s = sLayer(p, 20.0, 1.7, 0.85, 0.11, 0.75, 0.34, 1.0);\n" +
            " if (uStreakQ > 0.25) s += sLayer(p, 13.0, 2.1, 1.15, 0.10, 0.95, 0.42, 2.0);\n" +
            " if (uStreakQ > 0.55) s += sLayer(p, 8.0, 2.5, 1.50, 0.095, 1.20, 0.48, 3.0);\n" +
            " if (uStreakQ > 0.85) s += sLayer(p, 5.0, 2.9, 1.90, 0.090, 1.50, 0.42, 4.0);\n" +
            " return min(s * uStreakAmt, 1.4);\n" +
            "}\n" +
            "void main(){\n" +
            " vec2 px = vec2(1.0) / uResolution;\n" +
            " vec2 tc = gl_FragCoord.xy / uResolution;\n" +              // bottom-up
            // the glass is misted over: the wallpaper blurred and a little milky; where drops ran, it's wiped clear
            " float mist = texture2D(uMist, tc).a;\n" +
            "#ifdef SCENE\n" +
            " mist *= uMistK;\n" +
            " vec3 fogged = mix(texture2D(uBg, tc).rgb, vec3(0.80, 0.84, 0.88) * uMilk, 0.2 * uMistK);\n" +
            " vec3 clearV = texture2D(uSharp, tc).rgb;\n" +
            "#else\n" +
            " vec3 fogged = mix(texture2D(uBg, tc).rgb, vec3(0.80, 0.84, 0.88), 0.2);\n" +
            " vec3 clearV = texture2D(uSharp, vec2(tc.x, 1.0 - tc.y)).rgb;\n" +
            "#endif\n" +
            " vec4 bg = vec4(mix(clearV, fogged, mist), 1.0);\n" +
            " vec4 cur = texture2D(uWaterMap, tc);\n" +
            " float spec = 0.0;\n" +
            " vec4 fg = vec4(0.0);\n" +
            " if (cur.a > 0.0) {\n" +
            "  cur.rgb /= cur.a;\n" +
            "  float d = cur.b; float x = cur.g; float y = cur.r;\n" +
            "  float a = clamp(cur.a * uAlphaMultiply - uAlphaSubtract, 0.0, 1.0);\n" +
            "  vec2 refraction = (vec2(x, y) - 0.5) * 2.0;\n" +
            "  refraction.y = -refraction.y;\n" +                           // (the original's y runs down the screen)
            "  vec2 pos = tc + px * refraction * (uMinRefraction + d * uRefractionDelta);\n" +
            "  vec4 tex = texture2D(uFg, pos);\n" +
            "  tex.rgb += (vec3(1.0) - tex.rgb) * uWhite * smoothstep(0.0, 0.5, d);\n" +   // water lit up: lighter, still clear
            "  fg = vec4(tex.rgb * uBrightness, a);\n" +
            // wet highlights: drop edges catch a cool rim, and a crisp glint sits up and left of the rounded centre
            "  float rl = length(refraction);\n" +
            "  float rim = smoothstep(0.55, 1.0, rl) * a;\n" +
            "  vec2 gh = refraction - vec2(-0.30, 0.42);\n" +              // round, small and soft-edged, like the sky in a real drop
            "  float glint = exp(-dot(gh, gh) * 16.0) * a;\n" +
            "  spec = (rim * 0.05 + glint * 0.30) * smoothstep(0.05, 0.45, d) * uSpec * (0.35 + 0.65 * dot(texture2D(uBg, tc).rgb, vec3(0.6)));\n" +
            "  fg.rgb *= 1.0 + 0.16 * clamp(refraction.y, -1.0, 1.0) * smoothstep(0.0, 0.3, d);\n" +      // the sky is upside down in it: lighter below
            " }\n" +
            " vec3 col = blend(bg, fg).rgb;\n" +
            // wet highlights catch the flash and glint brighter; falling streaks light up with it too
            " col += vec3(0.88, 0.93, 1.0) * spec * (1.0 + 1.6 * uFlash);\n" +
            // falling rain in front of the glass: depth layers give the scene air between the window and the wallpaper
            "#ifndef SCENE\n" +
            " if (uStreakQ > 0.05) col += vec3(0.66, 0.78, 0.98) * streaks(tc) * 0.55 * (1.0 + 0.9 * uFlash);\n#endif\n" +
            // a thunderstorm's sky glow comes from the top; the whole scene below catches a softer wash
            " float skyGlow = smoothstep(0.18, 1.0, tc.y);\n" +
            "#ifdef SCENE\n" +                                             // (the lit clouds are in the picture behind: only the glass itself catches a little)
            " col += uFlash * (vec3(0.030, 0.036, 0.050) + vec3(0.16, 0.18, 0.25) * skyGlow * exp(-1.6 * abs(tc.x - uBoltX) * uAspect));\n" +
            "#else\n" +
            " col += uFlash * mix(vec3(0.040, 0.050, 0.065), vec3(0.56, 0.62, 0.78), skyGlow);\n#endif\n" +
            " col = (uCM * vec4(col, 1.0)).rgb + uCO;\n" +
            " gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0); }";

    private int pDrop, pClear, pWipe, pFill, pCopy, pBlur, pWater, pSky, pOut;
    private int texColor, texAlpha, texScene;
    private int quadBuf, quadFlipBuf;
    private FloatBuffer sprites;
    private static final int FLOATS = 5, MAX_SPRITES = 3200;
    private int[] droplets, liquid, blurA, blurB, fgT, mistT;
    private boolean bgReady;

    private static FloatBuffer floats(int n) {
        return ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    /** An older, small GPU (the car's Mali-T820): it starts light instead of finding out by stuttering. */
    static boolean smallGpu() {
        String r = String.valueOf(GLES20.glGetString(GLES20.GL_RENDERER));
        return r.contains("Mali-T") || r.contains("Mali-4") || r.contains("PowerVR") || r.contains("Adreno (TM) 3");
    }
    /** 1 GB units (1.5 GB and less): the same light start, whatever their GPU is called. */
    static boolean lowRam(Context c) {
        if (lowRam == null) {
            android.app.ActivityManager.MemoryInfo m = new android.app.ActivityManager.MemoryInfo();
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) am.getMemoryInfo(m);
            // ... or a GPU of that kind, as far as it was seen the last time
            lowRam = am != null && (am.isLowRamDevice() || m.totalMem < 1_600_000_000L) || c.getSharedPreferences("weather-gpu", Context.MODE_PRIVATE).getBoolean("small", false);
        }
        return lowRam;
    }
    private static volatile Boolean lowRam;
    private boolean small, lowSky;

    /** Compiling takes this GPU a moment: whoever waits for this thread to end (the screen's own!) is let go between two programs. */
    private boolean setup() throws java.io.IOException {
        boolean weak = smallGpu();
        if (weak && !lowRam(ctx)) ctx.getSharedPreferences("weather-gpu", Context.MODE_PRIVATE).edit().putBoolean("small", true).apply();
        small = weak || lowRam(ctx);
        lowSky = small;
        if (small) { frameMs = 50; streakQ = Math.min(streakQ, 0.6f); }        // 20 steady frames look smoother than 30 that stumble
        pDrop = program(VS_SPRITE, FS_DROP);
        pClear = program(VS_SPRITE, FS_CLEAR);
        pWipe = program(VS_SPRITE, FS_WIPE);
        if (!mine()) return false;
        pFill = program(VS_QUAD, FS_FILL);
        pCopy = program(VS_QUAD, FS_COPY);
        pBlur = program(VS_QUAD, FS_BLUR);
        if (!mine()) return false;
        pWater = program(VS_QUAD, (scene ? "#define SCENE\n" + HIGHP : "precision mediump float;\n") + FS_WATER);
        if (scene) {
            pSky = program(VS_QUAD, FS_SKY);
            if (!mine()) return false;
            life.setup();
            if (!mine()) return false;
            pOut = program(VS_QUAD, FS_OUT);
            pFall = program(VS_SPRITE, FS_FALL);
            if (!mine()) return false;
            texNoise = noiseTexture();
        }
        quadBuf = buffer(new float[]{-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1});
        quadFlipBuf = buffer(new float[]{-1, -1, 0, 1, 1, -1, 1, 1, -1, 1, 0, 0, 1, 1, 1, 0});
        sprites = floats(FLOATS * 6 * MAX_SPRITES);
        sv = new float[FLOATS * 6 * MAX_SPRITES];
        texColor = asset("rain/drop-color.png");
        texAlpha = asset("rain/drop-alpha.png");
        sizeTargets();
        return mine();
    }

    /** A picture from assets, as straight RGBA rows in file order (top row first, as a canvas draws it). */
    private int asset(String name) throws java.io.IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        o.inPremultiplied = false;
        Bitmap b = BitmapFactory.decodeStream(ctx.getAssets().open(name), null, o);
        int w = b.getWidth(), hh = b.getHeight();
        int[] argb = new int[w * hh];
        b.getPixels(argb, 0, w, 0, 0, w, hh);
        b.recycle();
        ByteBuffer px = ByteBuffer.allocateDirect(w * hh * 4).order(ByteOrder.nativeOrder());
        for (int c : argb) px.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c).put((byte) (c >>> 24));
        px.position(0);
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        params();
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, hh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
        return t[0];
    }

    private void sizeTargets() {
        free(droplets); free(liquid); free(mistT);
        h = W * sh / (float) sw;
        rw = scene ? Math.max(16, small ? 480 : sw / 2) : sw;                       // all but the last pass: 640x360 is plenty for this GPU
        rh = scene ? Math.max(16, small ? 480 * sh / sw : sh / 2) : sh;
        droplets = target(rw, rh);
        liquid = target(rw, rh);
        mistT = target(Math.max(8, rw / 2), Math.max(8, rh / 2));   // mist is soft: half size is plenty
        clear(droplets);
        bind(mistT);                                                  // the glass starts fogged
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (scene) {
            free(skyT); free(sceneT); free(wetT);
            skyT = skyTarget();
            sceneT = target(rw, rh);
            wetT = target(rw, rh);
            texScene = sceneT[0];
            blurTargets();
            skyAcc = 1f;                                              // draw it before the next frame
        } else if (texScene != 0) sceneTextures();
    }

    /** Clouds are soft: on a small or busy GPU they are drawn at 480 x 270, a little over half the work. */
    private int[] skyTarget() { return lowSky ? target(rw * 3 / 4, rh * 3 / 4) : target(rw, rh); }

    // ---- the living sky

    /** Everything about the scene behind the glass, once per frame: eases it, loads new art, redraws the sky when due. */
    private void stepSky(float dt) {
        Bitmap art = artMix <= 0f ? pendingArt : null;                // (a running fade finishes first)
        if (art != null) {
            pendingArt = null;
            int t = texture(art);
            if (texArtA == 0) texArtA = texArtB = t;
            else { texArtB = t; artMix = 0.0001f; }
        }
        if (texArtA == 0) return;
        if (!skyReady || still) { sky.toward(targetSky, 1f, 1f); skyReady = true; }
        else sky.toward(targetSky, ease(dt, 0.8f), ease(dt, targetSky.frost > sky.frost ? 0.09f : 0.25f));   // frost creeps in over half a minute
        if (artMix > 0f) {
            artMix += dt / 1.1f;
            if (artMix >= 1f) {
                GLES20.glDeleteTextures(1, new int[]{texArtA}, 0);
                texArtA = texArtB;
                artMix = 0f;
                skyAcc = 1f;
            }
        }
        if (!still) {
            skyT0 = (skyT0 + dt) % 3600f;
            skyDt += dt;
            float go = dt * sky.speed;                                // near clouds pass faster than the fine, high ones
            c1 = (c1 + go * 0.00105f) % 1f; c2 = (c2 + go * 0.0030f) % 1f; c3 = (c3 + go * 0.0105f) % 1f;
        }
        stepDecks(dt, targetSky.deck, targetSky.clouds > 0f);
        LiveWeather.Bolt b = bolt;
        boolean strike = false;
        if (b != null && targetSky.storm > 0f && !still) {
            b.pump(0, 0, 1280, 720);                                  // (nobody else draws the lightning of this scene)
            long age = b.age();
            strike = age >= 0 && (age < LiveWeather.Bolt.LEADER_MS + 60 || b.level() > 0.01f);
        }
        if (strike != struck) { struck = strike; skyAcc = 1f; }
        // once the last drop has dried up, the water isn't drawn at all until it rains again
        dryFor = !opts.raining && drops.isEmpty() ? dryFor + dt : 0f;
        if (enter == 0f && !opts.raining && drops.isEmpty()) glassDry = true;      // (starts dry: no wet glass at all)
        if (dryFor > 6f && !glassDry) { glassDry = true; clear(droplets); streakAmt = 0f; }
        else if (opts.raining && glassDry) glassDry = false;
        wet = clamp(wet + (glassDry ? -dt : dt) / 1.6f);
        if (enter < 1f) enter = Math.min(1f, enter + dt / 1.1f);
        skyAcc += dt;
        if (bgReady && skyAcc < (strike ? (small ? 0.12f : 0f) : small && wet <= 0f && enter >= 1f && artMix <= 0f ? 0.12f : wet < 1f || artMix > 0f ? 0f : small ? 0.25f : 0.10f)) return;   // behind wet glass 10 times a second is enough
        skyAcc = 0f;
        drawSky();
        bgReady = true;
    }

    private boolean struck;
    private final SkyLife.Clouds clouds = new SkyLife.Clouds() {
        @Override public void set(int prog) { clouds(prog, 0); }
    };

    private void clouds(int prog, int unit) {
        tex(prog, "uNoise", unit, texNoise);
        tex(prog, "uS1", 3, deckA == null || deckA.tex == 0 ? texNoise : deckA.tex);
        tex(prog, "uS2", 4, deckB == null || deckB.tex == 0 ? texNoise : deckB.tex);
        int a = deckA == null ? 0 : deckA.kind, b = deckB == null ? 0 : deckB.kind;
        GLES20.glUniform2f(loc(prog, "uK1"), DECK_SUN[a], DECK_AMB[a]);
        GLES20.glUniform2f(loc(prog, "uK2"), DECK_SUN[b], DECK_AMB[b]);
        GLES20.glUniform1f(loc(prog, "uSMix"), deckB == null || deckB.tex == 0 ? 0f : deckMix * deckMix * (3f - 2f * deckMix));
        GLES20.glUniform2f(loc(prog, "uC1"), c1, 0f);
        GLES20.glUniform2f(loc(prog, "uC2"), c2, 0.31f);
        GLES20.glUniform1f(loc(prog, "uCover"), sky.cover);
        GLES20.glUniform1f(loc(prog, "uClouds"), deckA == null || deckA.tex == 0 ? 0f : sky.clouds * deckIn);
        GLES20.glUniform1f(loc(prog, "uAspect"), sw / (float) Math.max(1, sh));
    }

    // ---- the cloud pictures: at most two are in memory, the second only while one sky turns into another

    static final int PARTLY = 0, OVERCAST = 1, RAINY = 2, STORMY = 3;
    private static final String[] DECKS = {"partly", "overcast", "rain", "storm"};
    /** How bright 255 is in each picture: sunlight, light from the sky. */
    private static final float[] DECK_SUN = {3.4f, 3.4f, 3.4f, 0.6f}, DECK_AMB = {1f, 1f, 1f, 0.5f};

    private static final class Deck {
        final int kind;
        int tex;
        volatile Bitmap ready;
        volatile boolean failed;
        Deck(int k) { kind = k; }
    }
    private Deck deckA, deckB;                      // GL thread only
    private float deckMix, deckIn;

    /** Read away from the GL thread, so the picture never stops for it. */
    private Deck readDeck(final int kind) {
        final Deck d = new Deck(kind);
        Thread t = new Thread(new Runnable() { @Override public void run() {
            try (java.io.InputStream in = ctx.getAssets().open("sky/" + DECKS[kind] + ".jpg")) {
                d.ready = BitmapFactory.decodeStream(in);
            } catch (Throwable e) { android.util.Log.w(TAG, "clouds: " + e); }
            if (d.ready == null) d.failed = true;
        } }, "clouds");
        t.setPriority(Thread.MIN_PRIORITY + 1);
        t.start();
        return d;
    }

    private void upload(Deck d) {
        Bitmap b = d == null || d.tex != 0 ? null : d.ready;
        if (b == null) return;
        d.ready = null;
        d.tex = texture(b);
        b.recycle();
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
    }

    private void stepDecks(float dt, int want, boolean needed) {
        upload(deckA); upload(deckB);
        if (deckA == null) { if (needed) deckA = readDeck(want); return; }
        if (deckA.tex != 0) deckIn = Math.min(1f, deckIn + dt / 1.2f);
        if (deckB == null) {
            if (deckA.tex != 0 && needed && want != deckA.kind) { deckB = readDeck(want); deckMix = 0f; }
        } else if (deckB.failed) deckB = null;
        else if (deckB.tex != 0) {
            deckMix += dt / 5f;                                       // one sky turns into the next over five seconds
            if (deckMix >= 1f || still) {
                GLES20.glDeleteTextures(1, new int[]{deckA.tex}, 0);
                deckA = deckB;
                deckB = null;
                deckMix = 0f;
                c1 = (c1 + 0.37f) % 1f;                               // (where the second one stood)
            }
        }
    }

    // ---- the light of the hour. The air's colours over the horizon, half way and high up are measured from HDR photographs
    // of a clear, an overcast and an evening sky (Poly Haven, CC0), away from the sun; linear light, 1 = a sunlit white cloud

    private static final float[][] CLEAR = {{0.62f, 0.80f, 0.98f}, {0.25f, 0.47f, 0.93f}, {0.085f, 0.19f, 0.52f}},
            GREY = {{0.60f, 0.62f, 0.65f}, {0.50f, 0.54f, 0.58f}, {0.36f, 0.42f, 0.50f}},
            WETSKY = {{0.34f, 0.38f, 0.42f}, {0.25f, 0.285f, 0.32f}, {0.17f, 0.20f, 0.24f}},
            DARK = {{0.150f, 0.172f, 0.186f}, {0.075f, 0.09f, 0.105f}, {0.04f, 0.05f, 0.064f}},
            NIGHTWET = {{0.020f, 0.023f, 0.030f}, {0.011f, 0.013f, 0.019f}, {0.006f, 0.007f, 0.012f}},
            NIGHTSKY = {{0.030f, 0.044f, 0.080f}, {0.012f, 0.021f, 0.048f}, {0.004f, 0.008f, 0.024f}};

    private final float[][] air = new float[3][3];
    private final float[] sunC = new float[3], ambC = new float[3], fogC = new float[3];

    private void light(Sky s) {
        float grey = clamp((s.cover - 0.55f) / 0.4f), wet = s.grey, storm = clamp(s.storm * 1.25f), n = s.night;
        for (int i = 0; i < 3; i++) for (int c = 0; c < 3; c++) {
            float v = CLEAR[i][c] + (GREY[i][c] - CLEAR[i][c]) * Math.max(grey, s.haze);
            v += (WETSKY[i][c] - v) * wet;
            v += (DARK[i][c] - v) * storm;
            air[i][c] = v + ((NIGHTSKY[i][c] * (1f - wet) + NIGHTWET[i][c] * wet) * (1f + 0.6f * grey) - v) * n;
        }
        float dim = (1f - 0.18f * wet) * (1f - 0.42f * storm * (1f - clamp((s.storm - 0.5f) / 0.2f)) - 0.10f * storm);
        set(sunC, 0.60f * dim, 0.565f * dim, 0.52f * dim, 0.034f, 0.042f, 0.062f, n);        // moonlight at night
        set(ambC, 0.40f * dim, 0.47f * dim, 0.575f * dim, 0.022f, 0.030f, 0.050f, n);
        float deep = clamp((s.storm - 0.5f) / 0.2f);
        for (int c = 0; c < 3; c++) { sunC[c] *= 1f + 2.6f * deep; ambC[c] *= 1f - 0.22f * deep; }     // (its picture is far darker: the little light there is shapes it)
        set(fogC, 0.60f, 0.635f, 0.665f, 0.030f, 0.038f, 0.052f, n);
        float over = (1f - s.full) * n;
        for (int c = 0; c < 3; c++) {                                     // over a wallpaper the night's clouds must still be seen
            sunC[c] *= 1f + 1.6f * over; ambC[c] *= 1f + 1.6f * over; fogC[c] *= 1f + 1.2f * over;
        }
    }

    private static void set(float[] to, float r, float g, float b, float nr, float ng, float nb, float n) {
        to[0] = r + (nr - r) * n; to[1] = g + (ng - g) * n; to[2] = b + (nb - b) * n;
    }

    private void vec(int prog, String name, float[] v) { GLES20.glUniform3f(loc(prog, name), v[0], v[1], v[2]); }

    private static float ease(float dt, float rate) { return 1f - (float) Math.exp(-dt * rate); }

    private void drawSky() {
        Sky s = sky;
        float asp = sw / (float) Math.max(1, sh);
        if (struck && bolt != null) life.look(bolt, asp);
        if (s.moon > 0.01f && texMoon == 0) moonTexture();
        GLES20.glDisable(GLES20.GL_BLEND);
        bind(skyT);
        GLES20.glUseProgram(pSky);
        clouds(pSky, 0);
        tex(pSky, "uA", 1, texArtA);
        tex(pSky, "uMoonT", 2, texMoon == 0 ? texNoise : texMoon);
        LiveWeather.Bolt bo = bolt;
        GLES20.glUniform3f(loc(pSky, "uBolt"), life.boltX, life.boltY, struck && bo != null ? Math.min(1.2f, bo.level()) : 0f);
        GLES20.glUniform1f(loc(pSky, "uStorm"), s.storm);
        GLES20.glUniform1f(loc(pSky, "uStar"), s.star);
        GLES20.glUniform1f(loc(pSky, "uMoon"), texMoon == 0 ? 0f : s.moon);
        GLES20.glUniform2f(loc(pSky, "uMoonP"), 0.74f, 0.82f);
        GLES20.glUniform1f(loc(pSky, "uHaze"), s.haze);
        GLES20.glUniform1f(loc(pSky, "uNight"), s.night);
        GLES20.glUniform1f(loc(pSky, "uGrey"), s.grey);
        GLES20.glUniform1f(loc(pSky, "uFrost"), s.frost);
        light(s);
        vec(pSky, "uAirH", air[0]); vec(pSky, "uAirM", air[1]); vec(pSky, "uAirZ", air[2]);
        vec(pSky, "uSunC", sunC); vec(pSky, "uAmbC", ambC); vec(pSky, "uFogC", fogC);
        GLES20.glUniform2f(loc(pSky, "uC3"), c3, 0.67f);
        GLES20.glUniform1f(loc(pSky, "uFull"), s.full);
        GLES20.glUniform1f(loc(pSky, "uShaft"), s.shaft);
        GLES20.glUniform1f(loc(pSky, "uFogQ"), saving || small || frameMs > 33 ? 1.5f : 3.5f);          // a busy unit marches two slices, not four
        drawQuad(quadBuf, true);
        GLES20.glEnable(GLES20.GL_BLEND);
        life.night(s.star, skyT0, skyDt, asp, clouds);
        if (struck) life.lightning(bo, asp, 1f, clouds);
        GLES20.glDisable(GLES20.GL_BLEND);
        skyDt = 0f;
        if (glassDry && wet <= 0f) return;                             // nobody looks through wet glass now
        bind(sceneT);
        out(null, 0f);
        blurScene(false);
    }

    /** Tonight's moon in its real phase, once per start (nothing at new moon). */
    private void moonTexture() {
        long now = System.currentTimeMillis();
        float lit = WeatherLayer.moonFraction(now);
        if (lit < 0.02f) return;
        texMoon = texture(WeatherLayer.drawMoon(38, lit, WeatherLayer.moonAge(now) < 29.530588853 / 2));
    }

    /** The wallpaper with the weather over it, and wet: that much of the wet glass in front. */
    private void out(float[] matrix, float wet) {
        GLES20.glUseProgram(pOut);
        tex(pOut, "uA", 0, texArtA);
        tex(pOut, "uB", 1, texArtB);
        tex(pOut, "uOver", 2, skyT[0]);
        tex(pOut, "uWetT", 3, wetT[0]);
        GLES20.glUniform1f(loc(pOut, "uMix"), artMix * artMix * (3f - 2f * artMix));
        GLES20.glUniform1f(loc(pOut, "uWet"), wet * wet * (3f - 2f * wet));
        GLES20.glUniform1f(loc(pOut, "uEnter"), enter * enter * (3f - 2f * enter));
        GLES20.glUniform1f(loc(pOut, "uBase"), base);
        colours(pOut, matrix);
        drawQuad(quadBuf, true);
    }

    // ---- what falls, drawn into this same picture: on a small GPU anything that moves in front of the icons makes the whole
    // window be drawn again, icons, cards and Dock, which costs more than all of the weather behind them

    /** kind: {@link WeatherNow#RAIN}, SNOW or NONE; count at once; lean in degrees; size 1 = as on Home. Any thread. */
    void falling(int kind, int count, float size, float lean) {
        fallKind = kind; fallWant = kind == WeatherNow.NONE ? 0 : Math.min(MAX_FALL, count); fallSize = size; fallLean = lean;
    }
    private static final int MAX_FALL = 80, FN = 6;
    private volatile int fallKind, fallWant;
    private volatile float fallSize = 1f, fallLean;
    private final float[] fall = new float[MAX_FALL * FN];          // x, y, speed, width, length, brightness (points of a 1280 window)
    private int fallN, falls;                                        // GL thread: how many are in the air, and what
    private float leanNow, fallClock;
    private int pFall;

    /** Drops and flakes without a hard edge; u across, v along (1 = the leading end). */
    private static final String FS_FALL =
            "precision mediump float; varying vec2 vUV; varying float vSize; uniform float uSnow, uFlash;\n" +
            "void main(){\n" +
            " float d = (vUV.x - 0.5) * 2.0, s = 1.0 - vUV.y;\n" +
            " float rain = smoothstep(0.0, 0.12, s) * (1.0 - s) * (1.35 - 0.5 * s) * exp(-d * d * 4.5) * (1.0 - d * d);\n" +
            " vec2 q = (vUV - 0.5) * 2.0;\n" +
            " float snow = 1.0 - smoothstep(0.25, 1.0, length(q));\n" +
            " float a = clamp(mix(rain, snow, uSnow) * vSize * (1.0 + 0.9 * uFlash), 0.0, 1.0);\n" +
            " gl_FragColor = vec4(mix(vec3(0.86, 0.90, 0.94), vec3(0.95, 0.97, 1.0), uSnow) * a, a); }";

    private void seed(int i, boolean anywhere) {
        int j = i * FN;
        boolean snow = falls == WeatherNow.SNOW;
        float n = random(), k = n * n;                                // most of them far away
        fall[j] = random(-0.14f, 1.14f) * W;
        fall[j + 1] = anywhere ? random(h * 1.1f) : -random(0.05f, 0.25f) * h;
        fall[j + 2] = snow ? 46 + 80 * k + random(24) : (620 + 1150 * k + random(160)) * (0.72f + 0.28f * fallSize);
        fall[j + 3] = snow ? 3.2f + 7f * k + random(1.5f) : (1.5f + 1.5f * k + random(0.4f)) * (0.6f + 0.4f * fallSize);
        fall[j + 4] = snow ? fall[j + 3] : fall[j + 2] * random(0.019f, 0.032f);
        fall[j + 5] = snow ? random(0.45f, 0.85f) * (1f - 0.35f * k) : 0.30f + 0.30f * k + random(0.24f);
    }

    /** Over everything, at the screen's own size: small quads, next to nothing for the GPU. */
    private void drawFalling() {
        int want = still ? 0 : fallWant, kind = fallKind;
        if (kind != falls && fallN == 0) falls = kind;
        if (kind != falls) want = 0;                                  // (rain ends before snow begins)
        if (fallN == 0 && want == 0) return;
        if (fallN < want) { boolean first = fallN == 0 && !fallSeen; while (fallN < want) seed(fallN++, first); fallSeen = true; }
        boolean snow = falls == WeatherNow.SNOW;
        float dt = Math.min(0.1f, lastDt), dim = boltDim();
        fallClock += dt;
        float gust = 0.55f + 0.30f * (float) Math.sin(fallClock * 0.17f) + 0.15f * (float) Math.sin(fallClock * 0.61f + 1.3f);
        leanNow += (fallLean * gust - leanNow) * Math.min(1f, dt * 1.5f);
        float tan = (float) Math.tan(Math.toRadians(leanNow));
        sn = 0;
        int drawn = 0;
        for (int i = 0; i < fallN; i++) {
            int j = i * FN;
            fall[j + 1] += fall[j + 2] * dt;
            fall[j] -= fall[j + 2] * dt * tan;
            if (snow) fall[j] += (float) Math.sin(fallClock * 0.9f + i * 1.7f) * 14f * dt;
            float len = fall[j + 4], hw = snow ? fall[j + 3] : fall[j + 3] * 0.5f + 0.35f, x = fall[j], y = fall[j + 1];
            if (y - len > h * 1.04f) {
                if (i >= want) {                                      // fewer now: this one was the last in its place
                    fallN--;
                    System.arraycopy(fall, fallN * FN, fall, j, FN);
                    i--;
                    continue;
                }
                seed(i, false);
                continue;
            }
            float a = fall[j + 5] * (snow ? 1f : 0.80f + 0.35f * (1f - y / h)) * dim;
            float dx = snow ? 0f : len * tan, top = snow ? y - hw : y - len, low = snow ? y + hw : y;
            corner(x - hw, low, 0, 1, a); corner(x + hw, low, 1, 1, a); corner(x - hw + dx, top, 0, 0, a);
            corner(x + hw, low, 1, 1, a); corner(x + hw + dx, top, 1, 0, a); corner(x - hw + dx, top, 0, 0, a);
            drawn++;
        }
        if (fallN == 0) { fallSeen = false; return; }
        if (drawn == 0) return;
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUseProgram(pFall);
        GLES20.glUniform1f(loc(pFall, "uSnow"), snow ? 1f : 0f);
        GLES20.glUniform1f(loc(pFall, "uFlash"), snow ? 0f : flash());
        drawSprites(pFall, drawn);
        GLES20.glDisable(GLES20.GL_BLEND);
    }
    private boolean fallSeen;

    // ---- only what is looked at is drawn

    /** Another page is in front of Home: the weather behind it stands still until it is back. */
    void quiet(boolean q) { if (q != quiet) { quiet = q; quietAt = SystemClock.uptimeMillis(); } }
    private volatile boolean quiet;
    private volatile long quietAt;
    private Sky quietSky;
    private float[] quietTint;

    /** GL thread: true while nothing has to be drawn because another page is in front. A change still gets its few seconds. */
    private boolean asleep(long now) {
        if (!quiet || !shown) return false;
        if (targetSky != quietSky || colorMatrix != quietTint || pendingArt != null || artMix > 0f) {
            quietSky = targetSky; quietTint = colorMatrix; quietAt = now;
        }
        return now - quietAt > 2500;
    }

    /** The last pass, onto the screen. */
    private void finish() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, sw, sh);
        GLES20.glDisable(GLES20.GL_BLEND);
        out(colorMatrix, wet);
        if (struck && wet > 0f) {                                    // through the misted glass a bolt would be a mere glow: some of it stays crisp
            GLES20.glEnable(GLES20.GL_BLEND);
            life.lightning(bolt, sw / (float) Math.max(1, sh), 0.60f * boltDim() * wet, clouds);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        drawFalling();
    }

    private int texture(Bitmap b) {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        params();
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        return t[0];
    }

    private static final int NOISE = 256;
    private static byte[] noise;

    /** Soft cloud noise that repeats seamlessly: five octaves of value noise, stretched to the full range. */
    private static synchronized byte[] noise() {
        if (noise != null) return noise;
        Random r = new Random(77);
        float[] sum = new float[NOISE * NOISE];
        float amp = 1f;
        for (int cells = 4; cells <= 64; cells *= 2, amp *= 0.52f) {
            float[] grid = new float[cells * cells];
            for (int i = 0; i < grid.length; i++) grid[i] = r.nextFloat();
            for (int y = 0; y < NOISE; y++) for (int x = 0; x < NOISE; x++) {
                float gx = x * cells / (float) NOISE, gy = y * cells / (float) NOISE;
                int ix = (int) gx, iy = (int) gy, jx = (ix + 1) % cells, jy = (iy + 1) % cells;
                float fx = gx - ix, fy = gy - iy;
                fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy);
                float a = grid[iy * cells + ix] * (1 - fx) + grid[iy * cells + jx] * fx;
                float b = grid[jy * cells + ix] * (1 - fx) + grid[jy * cells + jx] * fx;
                sum[y * NOISE + x] += amp * (a * (1 - fy) + b * fy);
            }
        }
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (float v : sum) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        byte[] n = new byte[sum.length];
        for (int i = 0; i < n.length; i++) n[i] = (byte) Math.round(255 * (sum[i] - lo) / (hi - lo));
        return noise = n;
    }

    static int noiseTexture() {
        byte[] n = noise();
        ByteBuffer px = ByteBuffer.allocateDirect(n.length);
        px.put(n).position(0);
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        params();
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, NOISE, NOISE, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, px);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        return t[0];
    }

    private void loadBackground(Bitmap b) {
        if (b.isRecycled()) return;
        if (texScene != 0) GLES20.glDeleteTextures(1, new int[]{texScene}, 0);
        texScene = texture(b);
        sceneTextures();
        bgReady = true;
    }

    /**
     * The demo's two scene pictures: the background (behind the glass, blurred, 384 wide in the demo) and the
     * foreground seen through the drops (a small soft copy, 96 wide in the demo). Here both from the wallpaper.
     */
    private void sceneTextures() {
        blurTargets();
        blurScene(true);                                       // (turned bottom-up)
    }

    private void blurTargets() {
        free(blurA); free(blurB); free(fgT);
        int bw = Math.max(8, rw / 3), bh = Math.max(8, rh / 3);
        blurA = target(bw, bh);
        blurB = target(bw, bh);
        fgT = target(Math.max(8, rw / 6), Math.max(8, rh / 6));
    }

    private void blurScene(boolean flip) {
        int bw = blurA[2], bh = blurA[3];
        GLES20.glDisable(GLES20.GL_BLEND);
        pass(texScene, blurA, 0, 0, flip);
        for (int k = 0; k < 2; k++) {
            pass(blurA[0], blurB, 1f / bw, 0, false);
            pass(blurB[0], blurA, 0, 1f / bh, false);
        }
        pass(texScene, fgT, 0, 0, flip);
    }

    private void pass(int src, int[] dst, float sx, float sy, boolean flip) {
        bind(dst);
        GLES20.glUseProgram(pBlur);
        tex(pBlur, "uTex", 0, src);
        GLES20.glUniform2f(loc(pBlur, "uStep"), sx, sy);
        drawQuad(flip ? quadFlipBuf : quadBuf, true);
    }

    private final float[] cmBuf = new float[16], coBuf = new float[3];
    private float mistAcc, lastDt = 1f / 30f;

    private void frame(boolean show) {
        Opts o = opts;
        if (show) timeAcc += lastDt;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        if (glassDry || show && !glassTurn) { if (show) finish(); return; }
        GLES20.glEnable(GLES20.GL_BLEND);
        // the droplets canvas: new droplets (source-over), wiped where drops moved (destination-out)
        bind(droplets);
        if (cleaning > 0 || scene && !o.raining) {                 // clearTexture(): fade them out (also when the rain has stopped)
            GLES20.glBlendFunc(GLES20.GL_ZERO, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            fill(0, 0, 0, cleaning > 0 ? 0.05f : 0.012f);
        }
        if (nNewDroplets > 0) {
            sn = 0;
            newDroplets.flip();
            for (int i = 0; i < nNewDroplets; i++) {
                float x = newDroplets.get(), y = newDroplets.get(), r = newDroplets.get();
                newDroplets.get();
                dropSprite(x, y, r, 0, 0, 0);
            }
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            drawDrops(nNewDroplets);
            newDroplets.clear();
            nNewDroplets = 0;
        }
        if (nClears > 0) {
            sn = 0;
            clears.flip();
            for (int i = 0; i < nClears; i++) {
                float x = clears.get(), y = clears.get(), r = clears.get();
                clears.get();
                quad(x - r, y - r, x + r, y - r + r * 2 * 1.5f, 0);
            }
            GLES20.glBlendFunc(GLES20.GL_ZERO, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            drawSprites(pClear, nClears);
            clears.clear();
            nClears = 0;
        }
        // the mist: fogs back up over about 3.5 s, wiped where the few trail drops ran
        bind(mistT);
        mistAcc += (show ? glassStep : lastDt) / 3.5f;
        if (mistAcc >= 2f / 255f) {
            float add = (float) Math.floor(mistAcc * 255f / 2f) * 2f / 255f;
            mistAcc -= add;
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
            fill(0, 0, 0, add);
        }
        if (nWipes > 0) {
            sn = 0;
            wipes.flip();
            for (int i = 0; i < nWipes; i++) {
                float x = wipes.get(), y = wipes.get(), r = wipes.get();
                wipes.get();
                quad(x - r, y - r * 2f, x + r, y + r * 2f, 0);
            }
            GLES20.glBlendFunc(GLES20.GL_ZERO, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            drawSprites(pWipe, nWipes);
            wipes.clear();
            nWipes = 0;
        }
        if (!show) return;
        // the liquid canvas: the droplets, then every drop on top
        bind(liquid);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUseProgram(pCopy);
        tex(pCopy, "uTex", 0, droplets[0]);
        drawQuad(quadBuf, true);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        sn = 0;
        int n = 0;
        for (Drop d : drops) {
            if (n >= MAX_SPRITES) break;
            float depth = Math.max(0, Math.min(1, ((d.r - o.minR) / o.deltaR()) * 0.9f));
            depth *= 1f / (((d.spreadX + d.spreadY) * 0.5f) + 1);
            depth = (float) Math.floor(depth * 254) / 255f;
            dropSprite(d.x, d.y, d.r, d.spreadX, d.spreadY, depth);
            n++;
        }
        if (n > 0) drawDrops(n);
        // the window (water.frag)
        if (scene) bind(wetT);
        else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, sw, sh);
        }
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUseProgram(pWater);
        tex(pWater, "uWaterMap", 0, liquid[0]);
        tex(pWater, "uFg", 1, fgT[0]);
        tex(pWater, "uBg", 2, blurA[0]);
        tex(pWater, "uSharp", 3, texScene);
        tex(pWater, "uMist", 4, mistT[0]);
        GLES20.glUniform2f(loc(pWater, "uResolution"), rw, rh);
        float k = rw / W;                                            // refraction is in pixels of a 1280 window
        GLES20.glUniform1f(loc(pWater, "uMinRefraction"), 256 * k);
        GLES20.glUniform1f(loc(pWater, "uRefractionDelta"), 256 * k);
        GLES20.glUniform1f(loc(pWater, "uBrightness"), 1.04f);
        GLES20.glUniform1f(loc(pWater, "uAlphaMultiply"), 6);
        GLES20.glUniform1f(loc(pWater, "uAlphaSubtract"), 3);
        GLES20.glUniform1f(loc(pWater, "uWhite"), WHITE);
        GLES20.glUniform1f(loc(pWater, "uFlash"), flash());
        float wind = 0.20f + 0.06f * (float) Math.sin(timeAcc * 0.21f) + 0.03f * (float) Math.sin(timeAcc * 0.57f + 1.1f);
        GLES20.glUniform1f(loc(pWater, "uTime"), timeAcc);
        GLES20.glUniform1f(loc(pWater, "uWind"), wind);
        GLES20.glUniform1f(loc(pWater, "uStreakQ"), streakQ);
        GLES20.glUniform1f(loc(pWater, "uStreakAmt"), streakAmt);
        GLES20.glUniform1f(loc(pWater, "uAspect"), sw / (float) Math.max(1, sh));
        GLES20.glUniform1f(loc(pWater, "uSpec"), 1f);
        if (scene) {
            GLES20.glUniform1f(loc(pWater, "uMistK"), sky.mist);
            GLES20.glUniform1f(loc(pWater, "uBoltX"), life.boltX);
            GLES20.glUniform1f(loc(pWater, "uMilk"), (1f - 0.45f * sky.storm) * (0.25f + 0.75f * base) * (1f - 0.35f * sky.night));
        }
        colours(pWater, scene ? null : colorMatrix);                   // (the scene gets its colours in the last pass)
        drawQuad(quadBuf, false);
        if (scene) finish();
    }

    /** How much the colour matrix dims (the crisp bolt is drawn after it). */
    private float boltDim() { float[] m = colorMatrix; return m == null ? 1f : Math.max(0f, Math.min(1f, m[0] + m[1] + m[2])); }

    /** The colour matrix (dark mode, weather mood). */
    private void colours(int prog, float[] cm) {
        float[] m4 = cmBuf, co = coBuf;
        java.util.Arrays.fill(m4, 0f);
        java.util.Arrays.fill(co, 0f);
        if (cm == null) { m4[0] = m4[5] = m4[10] = m4[15] = 1; }
        else {
            for (int r = 0; r < 4; r++) for (int c = 0; c < 4; c++) m4[c * 4 + r] = cm[r * 5 + c];
            co[0] = cm[4] / 255f; co[1] = cm[9] / 255f; co[2] = cm[14] / 255f;
        }
        GLES20.glUniformMatrix4fv(loc(prog, "uCM"), 1, false, m4, 0);
        GLES20.glUniform3f(loc(prog, "uCO"), co[0], co[1], co[2]);
    }

    /**
     * Storm: only the real lightning lights the wet glass and the scene behind it (the bolt's brightness from the
     * thunderstorm state). Never a made-up flash: a clear sky, rain, drizzle or snow stays completely dark.
     */
    private float flash() {
        LiveWeather.Bolt b = bolt;
        if (b == null) return 0f;
        return Math.min(1.3f, b.level());
    }

    // ---- sprites (canvas coordinates: y down; the pictures' top row at the top)

    private float[] sv;                              // the corners of this batch, handed to GL in one go (one by one costs the A7 dearly)
    private int sn;

    private void corner(float x, float y, float u, float v, float d) {
        float[] f = sv;
        int i = sn;
        f[i] = x; f[i + 1] = y; f[i + 2] = u; f[i + 3] = v; f[i + 4] = d;
        sn = i + 5;
    }

    private void quad(float l, float t, float r, float b, float depth) {
        if (sn + 30 > sv.length) return;
        corner(l, b, 0, 1, depth); corner(r, b, 1, 1, depth); corner(l, t, 0, 0, depth);
        corner(r, b, 1, 1, depth); corner(r, t, 1, 0, depth); corner(l, t, 0, 0, depth);
    }

    /** drawDrop(): the drop picture, 1 x 1.5 of its radius, widened by its spread. */
    private void dropSprite(float x, float y, float r, float spreadX, float spreadY, float depth) {
        float hw = r * (spreadX + 1), hh = r * 1.5f * (spreadY + 1);
        quad(x - hw, y - hh, x + hw, y + hh, depth);
    }

    private void drawDrops(int count) {
        GLES20.glUseProgram(pDrop);
        tex(pDrop, "uColor", 0, texColor);
        tex(pDrop, "uAlpha", 1, texAlpha);
        drawSprites(pDrop, count);
    }

    private void drawSprites(int prog, int count) {
        GLES20.glUseProgram(prog);
        GLES20.glUniform2f(loc(prog, "uView"), W, h);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        int stride = FLOATS * 4;
        sprites.clear();
        sprites.put(sv, 0, Math.min(sv.length, count * 6 * FLOATS));
        sprites.position(0);
        GLES20.glVertexAttribPointer(A_POS, 2, GLES20.GL_FLOAT, false, stride, sprites);
        GLES20.glEnableVertexAttribArray(A_POS);
        sprites.position(2);
        GLES20.glVertexAttribPointer(A_UV, 2, GLES20.GL_FLOAT, false, stride, sprites);
        GLES20.glEnableVertexAttribArray(A_UV);
        sprites.position(4);
        GLES20.glVertexAttribPointer(A_SIZE, 1, GLES20.GL_FLOAT, false, stride, sprites);
        GLES20.glEnableVertexAttribArray(A_SIZE);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count * 6);
        GLES20.glDisableVertexAttribArray(A_POS);
        GLES20.glDisableVertexAttribArray(A_UV);
        GLES20.glDisableVertexAttribArray(A_SIZE);
    }

    // ---- small GL helpers

    private void fill(float r, float g, float b, float a) {
        GLES20.glUseProgram(pFill);
        GLES20.glUniform4f(loc(pFill, "uColor"), r, g, b, a);
        drawQuad(quadBuf, false);
    }

    private void drawQuad(int buf, boolean uv) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf);
        GLES20.glVertexAttribPointer(A_POS, 2, GLES20.GL_FLOAT, false, 16, 0);
        GLES20.glEnableVertexAttribArray(A_POS);
        if (uv) {
            GLES20.glVertexAttribPointer(A_UV, 2, GLES20.GL_FLOAT, false, 16, 8);
            GLES20.glEnableVertexAttribArray(A_UV);
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(A_POS);
        if (uv) GLES20.glDisableVertexAttribArray(A_UV);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    private void bind(int[] t) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t[1]);
        GLES20.glViewport(0, 0, t[2], t[3]);
    }

    private void clear(int[] t) {
        bind(t);
        GLES20.glClearColor(0, 0, 0, 0);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
    }

    private void tex(int prog, String name, int unit, int t) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t);
        GLES20.glUniform1i(loc(prog, name), unit);
    }

    private final java.util.HashMap<Integer, java.util.HashMap<String, Integer>> locs = new java.util.HashMap<>();

    private int loc(int prog, String name) {
        java.util.HashMap<String, Integer> m = locs.get(prog);
        if (m == null) locs.put(prog, m = new java.util.HashMap<>());
        Integer l = m.get(name);
        if (l == null) m.put(name, l = GLES20.glGetUniformLocation(prog, name));
        return l;
    }

    private static final int A_POS = 0, A_UV = 1, A_SIZE = 2;

    private static int[] target(int w, int hh) {
        int[] t = new int[1], f = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, hh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        params();
        GLES20.glGenFramebuffers(1, f, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0);
        return new int[]{t[0], f[0], w, hh};
    }

    private static void free(int[] t) {
        if (t == null) return;
        GLES20.glDeleteTextures(1, new int[]{t[0]}, 0);
        GLES20.glDeleteFramebuffers(1, new int[]{t[1]}, 0);
    }

    private static void params() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private static int buffer(float[] data) {
        int[] b = new int[1];
        GLES20.glGenBuffers(1, b, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, b[0]);
        FloatBuffer fb = floats(data.length);
        fb.put(data).position(0);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.length * 4, fb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        return b[0];
    }

    private static int program(String vs, String fs) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs));
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs));
        GLES20.glBindAttribLocation(p, A_POS, "aPos");
        GLES20.glBindAttribLocation(p, A_UV, "aUV");
        if (vs.contains("aSize")) GLES20.glBindAttribLocation(p, A_SIZE, "aSize");
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("rain effect link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("rain effect shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }
}
