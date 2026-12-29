package com.glasshome.launcher;

import android.content.Context;
import android.graphics.PixelFormat;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Falling rain or snow over a running Screen Saver, on the GPU: a see-through surface on top of the window, so it falls
 * in front of the clock too. It takes no touches. It has its own EGL thread and is drawn small (the display scales it up):
 *
 *   SNOW  snowflakes in five depth layers (far dust to huge out-of-focus flakes), each with its own size, speed, wind
 *         response and softness
 *   RAIN  four layers of falling streaks (thin and dim far away, wide and bright near) leaning with the wind
 *
 * The scene behind the clock, and the wet or frosted glass, are {@link RainGL}; {@link SaverWeather} drives both.
 * It scales itself down when the unit can't keep up: fewer shader layers first, then a smaller surface.
 */
final class WeatherGL extends SurfaceView implements SurfaceHolder.Callback {

    static final int RAIN = 0, SNOW = 1;

    private static final String TAG = "GlassHome";
    private static final float BASE_SCALE = 0.55f;
    private static final float[] SCALES = {0.55f, 0.45f, 0.38f};

    private final int effect;                   // RAIN / SNOW

    private String kind() { return effect == SNOW ? "snow" : "rain"; }

    /** Automatic precipitation strength 0..1 (drizzle ~.15, light ~.4, moderate ~.62, heavy/storm ~.9-1), blended on the GL thread. */
    private volatile float targetStrength = 0.42f;
    private float strength = 0.42f;            // GL thread only
    /** Thunderstorm power from the live weather; rain overlays read its flashes, snow never does. */
    volatile LiveWeather.Bolt bolt;
    private volatile boolean paused;
    private volatile float drawScale = BASE_SCALE;
    /** 1.0 high, 0.7 medium, 0.45 low: how many layers the shader draws. */
    private volatile float quality = 1f;
    /** Multiplies the rendered scene (Night mode dims the face to 0.55, the weather follows). */
    private volatile float dim = 1f;
    private volatile int scaleStep;
    /** Battery saver: fewer frames, fewer layers. */
    volatile boolean saving;
    /** Follows the real weather: how many, how big, how fast and how long also come from the strength, and it fades in and out. */
    private boolean live;
    private volatile boolean visible = true;
    private float fade = 1f;                    // GL thread only
    private volatile boolean faded;
    private float drift;                        // GL thread only
    /** At night the drops have little light to catch. */
    volatile boolean night;
    private float fallT;                        // seconds of falling, run at the weather's own speed
    /** Called on the UI thread when it has faded out completely. */
    Runnable onFaded;

    /** Called on the UI thread once the first frame is on screen. */
    Runnable onFirstFrame;
    /** Called on the UI thread if EGL/GL fails; the caller should fall back to a plain background. */
    Runnable onFail;

    private volatile boolean running, resized;
    private volatile Thread thread;
    private Surface surface;
    private int sw, sh, viewW, viewH;
    private volatile boolean shown;

    WeatherGL(Context c, int effect) {
        super(c);
        this.effect = effect;
        setClickable(false);
        setFocusable(false);
        setLongClickable(false);
        // A translucent surface over the window: the window's faces and text stay visible underneath.
        setZOrderOnTop(true);
        getHolder().setFormat(PixelFormat.TRANSLUCENT);
        getHolder().addCallback(this);
    }

    /** Automatic weather strength 0..1: the GL thread eases toward it, so weather changes flow. */
    void setStrength(float s) { targetStrength = Math.max(0.04f, Math.min(1f, s)); }

    /** Real weather, fading in from nothing (call before it is shown). */
    void live() { live = true; fade = 0f; }

    /** Fades out (then {@link #onFaded}) or back in. */
    void fade(boolean in) { visible = in; if (in) faded = false; }

    boolean fadedOut() { return faded && !visible; }

    void setDim(float d) { dim = Math.max(0.1f, Math.min(1f, d)); }

    /** Freeze and hide the precipitation (e.g. while the customization panel is open). */
    void setPaused(boolean p) {
        paused = p;
        setVisibility(p ? INVISIBLE : VISIBLE);
        if (!p && getVisibility() == VISIBLE && getWindowVisibility() == VISIBLE) start();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        viewW = w; viewH = h;
        if (w > 0 && h > 0) {
            getHolder().setFixedSize(Math.max(16, Math.round(w * drawScale)), Math.max(16, Math.round(h * drawScale)));
        }
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {}

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        boolean first = surface == null;
        surface = holder.getSurface();
        if (!first && (w != sw || h != sh)) resized = true;
        sw = w; sh = h;
        if (getVisibility() == VISIBLE && !paused && getWindowVisibility() == VISIBLE) start();
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        stop(true);
        surface = null;
        shown = false;
    }

    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v == VISIBLE && getVisibility() == VISIBLE && !paused) start(); else stop();
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    /** The one before this: its GL must be gone before the next may use the surface. Waited for off the screen's thread. */
    private Thread before;

    private synchronized void start() {
        if (running || surface == null || sw <= 0) return;
        running = true;
        final Surface st = surface;
        final Thread old = before;
        thread = new Thread(new Runnable() { @Override public void run() {
            RainGL.foreground();
            if (old != null) try { old.join(4000); } catch (InterruptedException ignored) {}
            if (mine()) loop(st);
        } }, "weather-fx");
        thread.start();
    }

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
        android.util.Log.w(TAG, "weather fx: FAILED " + why, t);
        running = false;
        final Runnable r = onFail;
        if (r != null) post(r);
    }

    private int frames, checks;
    private long statAt, simNs, drawNs, swapNs;

    private void loop(Surface st) {
        try {
            if (!eglUp(st)) { fail("egl 0x" + Integer.toHexString(EGL14.eglGetError()), null); return; }
            setup();
            strength = targetStrength;
            if ((RainGL.smallGpu() || RainGL.lowRam(getContext())) && scaleStep == 0) {                  // the car's GPU: starts light
                scaleStep = 1;
                post(new Runnable() { @Override public void run() { setDrawScale(SCALES[1]); } });
            }
            android.util.Log.i(TAG, "weather fx: ready " + kind() + " "
                    + sw + "x" + sh + " on " + GLES20.glGetString(GLES20.GL_RENDERER));
            long last = SystemClock.uptimeMillis();
            statAt = last;
            float t = 0f, busy = 0f;
            long winStart = last; int winFrames = 0; float winWork = 0f; int calm = 0, hot = 0;
            while (mine()) {
                long now = SystemClock.uptimeMillis();
                if (paused) { SystemClock.sleep(60); last = now; continue; }
                float dt = Math.min(0.1f, (now - last) / 1000f);
                last = now;
                t += dt;
                if (visible) fade = Math.min(1f, fade + dt / 1.6f);
                else if (fade > 0f) fade = Math.max(0f, fade - dt / 1.6f);
                else if (!faded) {
                    faded = true;
                    final Runnable r = onFaded;
                    if (r != null) post(r);
                }
                if (resized) { resized = false; }
                long t0 = System.nanoTime();
                frame(t % 3600f, dt);
                long t1 = System.nanoTime();
                if (!EGL14.eglSwapBuffers(dpy, win)) { fail("swap 0x" + Integer.toHexString(EGL14.eglGetError()), null); break; }
                long t2 = System.nanoTime();
                drawNs += t1 - t0; swapNs += t2 - t1;
                frames++;
                winFrames++; winWork += (t2 - t0) / 1000000f;
                if (!shown) {
                    shown = true;
                    final Runnable r = onFirstFrame;
                    post(new Runnable() { @Override public void run() { if (r != null) r.run(); } });
                }
                if (checks < 3) {
                    checks++;
                    int err = GLES20.glGetError();
                    if (err != 0) android.util.Log.w(TAG, "weather fx: gl error 0x" + Integer.toHexString(err));
                }
                if (now - statAt > 10000) {
                    int f = Math.max(1, frames);
                    android.util.Log.i(TAG, "weather fx: " + kind()
                            + " " + frames / 10 + " fps, draw " + drawNs / f / 100000 / 10f + " ms, swap " + swapNs / f / 100000 / 10f
                            + " ms, quality " + quality + ", scale " + drawScale);
                    frames = 0; drawNs = swapNs = 0;
                    statAt = now;
                }
                // adaptive quality, judged every 3 s on the real work per frame
                long spent = SystemClock.uptimeMillis() - now;
                busy = busy * 0.92f + spent * 0.08f;
                if (now - winStart > 3000 && winFrames > 0) {
                    float avg = winWork / winFrames;
                    winStart = now; winFrames = 0; winWork = 0f;
                    if (avg > 25f) { hot++; calm = 0; } else if (avg < 14f) { calm++; hot = 0; } else { hot = 0; calm = 0; }
                    if (hot >= 2) {
                        if (quality > 0.69f) { quality = 0.7f; android.util.Log.i(TAG, "weather fx: medium quality"); }
                        else if (quality > 0.44f) { quality = 0.45f; android.util.Log.i(TAG, "weather fx: low quality"); }
                        else if (scaleStep < SCALES.length - 1) {
                            scaleStep++;
                            final float s = SCALES[scaleStep];
                            post(new Runnable() { @Override public void run() { setDrawScale(s); } });
                            android.util.Log.i(TAG, "weather fx: scale " + s);
                        }
                        hot = 0;
                    } else if (calm >= 3) {
                        if (scaleStep > 0) { hot = 0; }
                        else if (quality < 0.69f) { quality = 0.7f; calm = 0; }
                        else if (quality < 0.99f) { quality = 1f; calm = 0; }
                    }
                }
                long sleep = 33 - spent;                         // 30 fps is smooth for snow and a transparent overlay
                if (busy > 27) sleep = Math.min(sleep, 42 - spent);
                if (saving) sleep = Math.max(sleep, 50 - spent);
                if (sleep > 0) SystemClock.sleep(sleep);
            }
        } catch (Throwable th) {
            fail("crash", th);
        } finally {
            eglDown();
        }
    }

    private void setDrawScale(float s) {
        drawScale = s;
        if (viewW > 0 && viewH > 0) {
            try { getHolder().setFixedSize(Math.max(16, Math.round(viewW * s)), Math.max(16, Math.round(viewH * s))); } catch (Throwable ignored) {}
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
        if (dpy == null) return;
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (win != null) EGL14.eglDestroySurface(dpy, win);
        if (egl != null) EGL14.eglDestroyContext(dpy, egl);
        EGL14.eglTerminate(dpy);
        dpy = null; win = null; egl = null;
        locs.clear();
        checks = 0;
        shown = false;
    }

    // ---- shaders

    private static final String VS_QUAD =
            "attribute vec2 aPos; attribute vec2 aUV; varying vec2 vUV;\n" +
            "void main(){ vUV = aUV; gl_Position = vec4(aPos, 0.0, 1.0); }";

    /** The falling runs for hours: with 16-bit floats (mediump on this GPU) it would start to stutter within minutes. */
    private static final String PRECISION =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n";

    private static final String FS_SNOW = PRECISION +
            "varying vec2 vUV;\n" +
            "uniform float uTime, uAspect, uQual, uDrift, uLightAmt, uDensity, uDim, uFade, uSkip, uSizeK;\n" +
            "uniform vec2 uLight;\n" +
            "const vec3 COOL = vec3(0.80, 0.88, 1.0);\n" +
            "const vec3 WARM = vec3(1.0, 0.84, 0.60);\n" +
            "float h21(vec2 p){ p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }\n" +
            "vec2 h22(vec2 p){ float n = h21(p); return vec2(n, h21(p + n * 37.7 + 3.1)); }\n" +
            // one snow layer: premultiplied (a, a); bokeh 0 = crisp flake, 1 = soft out-of-focus disc
            "vec4 layer(vec2 sp, float cell, float speed, float size, float alpha, float bokeh, float seed){\n" +
            " vec2 p = sp;\n" +
            " p.y += speed * uTime;\n" +
            " p.x -= uDrift * (0.30 + speed * 2.6);\n" +
            " p.x += sin(uTime * (0.31 + seed * 0.07) + sp.y * 3.5 + seed) * 0.014;\n" +
            " vec2 g = p / cell;\n" +
            " vec2 id = floor(g);\n" +
            " vec2 f = fract(g) - 0.5;\n" +
            " vec2 h1 = h22(id + seed * 19.3);\n" +
            " vec2 h2 = h22(id + seed * 7.1 + 11.0);\n" +
            " f.x += sin(uTime * (0.55 + h1.x * 0.7) + h1.y * 6.283) * (0.07 + 0.07 * h1.x);\n" +
            " f.y += cos(uTime * (0.40 + h2.x * 0.6) + h2.y * 6.283) * 0.05;\n" +
            " vec2 q = f - (h1 - 0.5) * 0.34;\n" +
            " float ex = step(uSkip, h2.x);\n" +
            " float d = length(q) / (size * uSizeK * (0.55 + 0.9 * h2.y));\n" +
            " float crisp = (1.0 - smoothstep(0.18, 1.0, d)) * 0.85 + exp(-d * d * 2.2) * 0.22;\n" +
            " float disc = 1.0 - smoothstep(0.66, 1.0, d);\n" +
            " float bok = disc * (0.42 + 0.55 * smoothstep(0.25, 0.80, d)) + exp(-d * d * 0.8) * 0.12;\n" +
            " float shape = mix(crisp, bok, bokeh);\n" +
            " float glint = 0.86 + 0.14 * sin(uTime * (1.1 + h2.y * 2.0) + h1.x * 25.0);\n" +
            " float a = clamp(shape, 0.0, 1.0) * alpha * ex * (0.55 + 0.45 * h1.y) * glint;\n" +
            " return vec4(a, a, a, a);\n" +
            "}\n" +
            "void main(){\n" +
            " vec2 sp = vec2(vUV.x * uAspect, vUV.y);\n" +
            " float dl = distance(vUV, uLight);\n" +
            " float warm = uLightAmt * exp(-dl * dl * 5.0);\n" +
            " vec3 lit = mix(COOL, WARM, clamp(warm, 0.0, 1.0));\n" +
            " vec4 s = vec4(0.0);\n" +
            " if (uQual > 0.30) {\n" +
            "  s += layer(sp, 0.048, 0.024, 0.120, 0.30, 0.0, 1.0);\n" +
            "  s += layer(sp, 0.070, 0.046, 0.112, 0.38, 0.0, 2.0);\n" +
            " }\n" +
            " if (uQual > 0.65) s += layer(sp, 0.100, 0.076, 0.105, 0.42, 0.30, 3.0);\n" +
            " s += layer(sp, 0.155, 0.122, 0.098, 0.42, 0.55, 4.0);\n" +
            " if (uQual > 0.50) s += layer(sp, 0.270, 0.195, 0.088, 0.24, 1.0, 5.0);\n" +
            " s *= uDensity;\n" +
            " vec3 col = clamp(lit * (0.84 + warm * 0.70) * s.rgb, 0.0, 1.0);\n" +
            " gl_FragColor = vec4(col * uDim, clamp(s.a, 0.0, 0.94)) * uFade; }";

    /**
     * Rain as a camera sees it: every drop is its own (place, size, speed, brightness), drawn out by the time the shutter is
     * open, bright where it catches the sky and nearly invisible otherwise. Far drops are fine and dim, near ones few,
     * long and out of focus. It all leans with the wind.
     */
    private static final String FS_RAIN = PRECISION +
            "varying vec2 vUV;\n" +
            "uniform float uTime, uQual, uWind, uDrift, uDensity, uResX, uDim, uFlash, uFade, uSkip, uLenK, uNightK;\n" +
            "float h21(vec2 p){ p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }\n" +
            // cols x rows cells, at most one drop in each; blur = how far out of focus (0 sharp)
            "float layer(vec2 uv, float cols, float rows, float speed, float len, float wpx, float alpha, float blur, float seed){\n" +
            " float py = 1.0 - uv.y;\n" +
            " float x = uv.x + uWind * (py - 0.5) * 1.5 + uDrift * (0.6 + speed * 0.4) + 4.0;\n" +
            " float gx = x * cols, ci = floor(gx);\n" +
            " float c = h21(vec2(ci, seed));\n" +
            " float yy = py * rows - uTime * speed * rows * (0.86 + 0.28 * c) + c * 23.0;\n" +
            " float ri = floor(yy);\n" +
            " vec2 id = vec2(ci * 0.731 + seed * 3.7, mod(ri, 289.0) * 0.617);\n" +
            " float h1 = h21(id), h2 = h21(id + 7.13), h3 = h21(id + 3.71);\n" +
            " float big = h2 * h2;\n" +                                         // many small ones, few big ones
            " float w = max(0.62, wpx * (0.55 + 0.75 * big)) / uResX * cols;\n" +
            " float dx = (fract(gx) - 0.5 - (h1 - 0.5) * 0.74) / w;\n" +
            " float L = min(0.86, len * uLenK * rows * (0.60 + 0.65 * big));\n" +
            " float s = (1.0 - fract(yy)) / L;\n" +                              // 0 at the drop, 1 at the end of its streak
            " if (s > 1.0) return 0.0;\n" +
            " float along = smoothstep(0.0, 0.10 + 0.25 * blur, s) * (1.0 - s) * (1.35 - 0.55 * s);\n" +
            " float across = exp(-dx * dx * mix(2.6, 1.3, blur));\n" +
            " return alpha * across * along * step(uSkip, h3) * (0.38 + 0.62 * h1);\n" +
            "}\n" +
            "void main(){\n" +
            " vec2 uv = vUV;\n" +
            " float s = 0.0;\n" +
            " if (uQual > 0.30) {\n" +
            "  s += layer(uv, 41.0, 5.2, 0.95, 0.040, 0.62, 0.26, 0.0, 1.0);\n" +
            "  s += layer(uv, 27.0, 3.7, 1.30, 0.062, 0.72, 0.34, 0.0, 2.0);\n" +
            " }\n" +
            " s += layer(uv, 16.0, 2.5, 1.85, 0.098, 0.95, 0.42, 0.0, 3.0);\n" +
            " if (uQual > 0.65) s += layer(uv, 6.0, 1.35, 2.60, 0.190, 3.6, 0.13, 1.0, 4.0);\n" +
            " s *= uDensity;\n" +
            " float fl = clamp(uFlash, 0.0, 1.3);\n" +
            // drops are little lenses full of sky: bright high up, dim down where the ground is in them; a flash makes every one glint
            " float a = clamp(s * (0.72 + 0.42 * uv.y) * (1.0 - 0.30 * uNightK) * (1.0 + 1.5 * fl), 0.0, 0.80);\n" +
            " vec3 col = mix(vec3(0.80, 0.86, 0.93), vec3(0.94, 0.96, 1.0), clamp(fl * 0.7, 0.0, 1.0));\n" +
            " gl_FragColor = vec4(col * a * uDim, a) * uFade; }";

    private int pSnow, pRain;
    private int quadBuf;

    private void setup() {
        if (effect == SNOW) pSnow = program(VS_QUAD, FS_SNOW);
        else pRain = program(VS_QUAD, FS_RAIN);
        quadBuf = buffer(new float[]{-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1});
    }

    private float wind(float t) {
        // a steady breeze with slow gusts; heavy weather blows harder (the strength eases with the weather)
        float base = 0.022f + 0.050f * strength;
        if (effect == SNOW) {
            // snow swirls: the breeze wanders across zero so the flakes drift both ways, each layer at its own pace
            float sw = (float) (Math.sin(t * 0.13) * 0.65 + Math.sin(t * 0.29 + 1.1) * 0.35 + Math.sin(t * 0.71 + 0.5) * 0.18);
            return base * (sw * 1.15f + 0.08f);
        }
        float gust = (float) (Math.sin(t * 0.17) * 0.55 + Math.sin(t * 0.43 + 1.3) * 0.30 + Math.sin(t * 0.91 + 0.4) * 0.15);
        float g2 = Math.max(-0.6f, Math.min(1.0f, gust + 0.25f));
        float gale = strength > 0.75f ? 0.030f * (strength - 0.75f) / 0.25f * (float) Math.max(0, Math.sin(t * 0.23)) : 0f;
        return base * (0.45f + g2) + gale;
    }

    private void frame(float t, float dt) {
        float k = 1f - (float) Math.exp(-Math.min(0.12f, dt) * 1.6f);
        strength += (targetStrength - strength) * k;
        float w = wind(t);
        float d = dim;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, sw, sh);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glClearColor(0f, 0f, 0f, 0f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        boolean snow = effect == SNOW;
        int prog = snow ? pSnow : pRain;
        GLES20.glUseProgram(prog);
        // light rain is sparse, slow and short, heavy rain dense, fast and long; light snow is few small flakes
        fallT = (fallT + dt * (!live ? 1f : snow ? 0.75f + 0.55f * strength : 0.70f + 0.60f * strength)) % 3600f;
        GLES20.glUniform1f(loc(prog, "uTime"), fallT);
        GLES20.glUniform1f(loc(prog, "uFade"), fade);
        GLES20.glUniform1f(loc(prog, "uSkip"), !live ? (snow ? 0.22f : 0f) : snow ? 0.78f - 0.68f * strength : 0.86f - 0.29f * strength);
        if (snow) GLES20.glUniform1f(loc(prog, "uSizeK"), live ? 0.82f + 0.36f * strength : 1f);
        else GLES20.glUniform1f(loc(prog, "uLenK"), live ? 0.65f + 0.75f * strength : 1f);
        GLES20.glUniform1f(loc(prog, "uQual"), saving ? Math.min(quality, 0.45f) : quality);
        // how far the wind has carried them: added up, never wind x time (then every gust shoved the whole picture sideways)
        drift = (drift + w * dt * (snow ? 1f : 1.4f)) % 1000f;
        GLES20.glUniform1f(loc(prog, "uDrift"), drift);
        GLES20.glUniform1f(loc(prog, "uWind"), w);
        if (!snow) GLES20.glUniform1f(loc(prog, "uNightK"), night ? 1f : 0f);
        GLES20.glUniform1f(loc(prog, "uDim"), d);
        float dens = live ? 0.50f + 0.65f * strength : 0.45f + 1.10f * strength;   // (live: it also falls in front of the clock)
        GLES20.glUniform1f(loc(prog, "uDensity"), dens);
        if (snow) {
            GLES20.glUniform1f(loc(prog, "uAspect"), sw / (float) Math.max(1, sh));
            GLES20.glUniform2f(loc(prog, "uLight"), 0.10f, 0.92f);
            GLES20.glUniform1f(loc(prog, "uLightAmt"), 0.30f);
        } else {
            GLES20.glUniform1f(loc(prog, "uResX"), Math.max(1, sw));
            float fl = 0f;
            LiveWeather.Bolt b = bolt;
            if (b != null && b.active()) fl = Math.min(1.3f, b.level());
            GLES20.glUniform1f(loc(prog, "uFlash"), fl);
        }
        drawQuad();
    }

    // ---- small GL helpers

    private void drawQuad() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadBuf);
        GLES20.glVertexAttribPointer(A_POS, 2, GLES20.GL_FLOAT, false, 16, 0);
        GLES20.glEnableVertexAttribArray(A_POS);
        GLES20.glVertexAttribPointer(A_UV, 2, GLES20.GL_FLOAT, false, 16, 8);
        GLES20.glEnableVertexAttribArray(A_UV);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(A_POS);
        GLES20.glDisableVertexAttribArray(A_UV);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    private final java.util.HashMap<Integer, java.util.HashMap<String, Integer>> locs = new java.util.HashMap<>();

    private int loc(int prog, String name) {
        java.util.HashMap<String, Integer> m = locs.get(prog);
        if (m == null) locs.put(prog, m = new java.util.HashMap<>());
        Integer l = m.get(name);
        if (l == null) m.put(name, l = GLES20.glGetUniformLocation(prog, name));
        return l;
    }

    private static final int A_POS = 0, A_UV = 1;

    private static int buffer(float[] data) {
        int[] b = new int[1];
        GLES20.glGenBuffers(1, b, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, b[0]);
        FloatBuffer fb = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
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
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("weather fx link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("weather fx shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }
}
