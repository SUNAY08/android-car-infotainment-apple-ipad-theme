package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;

/**
 * Start-up flash when the car starts, and a short goodbye when the ignition goes off. No clock here
 * (right after power-on the time can still be wrong). Tap anywhere and it's gone; it also removes
 * itself after a few seconds no matter what, so it can never stay stuck on screen.
 *
 * Start-up: your silver Honda City (studio render, background removed) drives in from the right
 * with its wheels turning, stops, turns towards you (side view -> front three-quarter) and a light
 * glides over the paint; then YOUR logo (/sdcard/GlassHome/startup-logo.png, put there with
 * ./set-logo.sh) lights up above it with a red glow and a shine.
 */
final class Welcome {
    private Welcome() {}

    private static FrameLayout showing;
    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** Your own intro video (./set-intro.sh puts it here). When present it replaces the drawn car animation. */
    /** The car maker's badge in the drawn start screen: yours only, not in the build you give to others. */
    static boolean showBrand = true;

    static File videoFile() { return new File(Environment.getExternalStorageDirectory(), "GlassHome/startup.mp4"); }

    /** Put any video of your own car here (from a pen drive, a phone, the file manager): the newest one plays at start. */
    static File introDir() { return new File(Environment.getExternalStorageDirectory(), "GlassHome/Startup Video"); }

    /** Pictures here show up in Glass Walls under "Yours". */
    static File wallsDir() { return new File(Environment.getExternalStorageDirectory(), "GlassHome/Wallpapers"); }

    private static final String[] VIDEO = {".mp4", ".mkv", ".3gp", ".webm", ".mov", ".m4v"};

    static boolean isVideo(File f) {
        String n = f.getName().toLowerCase(java.util.Locale.ROOT);
        if (n.startsWith(".")) return false;
        for (String e : VIDEO) if (n.endsWith(e)) return true;
        return false;
    }

    /** Your own start video: the newest one in the folder, else the one set over the cable (startup.mp4). */
    static File userVideo() {
        File best = null;
        File[] fs = introDir().listFiles();
        if (fs != null) for (File f : fs)
            if (f.isFile() && f.length() > 0 && isVideo(f) && (best == null || f.lastModified() > best.lastModified())) best = f;
        if (best == null && videoFile().exists()) best = videoFile();
        return best;
    }

    /** Makes the two folders (with a short note in each) so they're easy to find from a file manager. */
    static void prepareFolders(Context c) {
        try {
            note(introDir(), "Put a video of your car here (mp4, mkv, 3gp, webm, mov).\n"
                    + "iPad Theme plays it when the car starts, without sound. The newest video in this folder is used.\n"
                    + "Remove it (or press \"Built-in\" in Appearance) to go back to the built-in start screen.\n");
            note(wallsDir(), "Put your own pictures here (jpg or png).\n"
                    + "They show up in iPad Wallpapers under \"Yours\" - pick one there to make it the wallpaper.\n");
        } catch (Throwable ignored) {}
    }

    private static void note(File dir, String text) throws java.io.IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File n = new File(dir, "READ ME.txt");
        if (n.exists()) return;
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(n)) { o.write(text.getBytes("UTF-8")); }
    }

    static File logoFile() { return new File(Environment.getExternalStorageDirectory(), "GlassHome/startup-logo.png"); }

    /** Set by the install script's "welcome-test": play it even though one was just shown. */
    static boolean force;

    /**
     * The hello plays once per car start. Remembered on disk (not just in memory), so if Glass Home is
     * restarted by the unit (low memory) or ever crashes mid-video, it can't start the hello again and again.
     * Saved BEFORE playing, so even a crash during the video can't make a loop.
     */
    private static boolean greetOnce(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("welcome", Context.MODE_PRIVATE);
        long now = android.os.SystemClock.elapsedRealtime(), last = p.getLong("at", -1);
        boolean recent = last >= 0 && last <= now && now - last < 5 * 60_000L;   // same power-on, < 5 min ago
        if (recent && !force) return false;
        force = false;
        p.edit().putLong("at", now).commit();
        return true;
    }

    /** hello = car started; else goodbye. The weather arguments are no longer shown (kept for callers). */
    static void show(final FrameLayout root, boolean hello, long holdMs, int weatherGlyph, String temp, String place) {
        if (hello && !greetOnce(root.getContext())) return;
        dismiss();
        final Context c = root.getContext();
        final FrameLayout o = new FrameLayout(c);
        o.setBackgroundColor(0xFF000000);
        o.setClickable(true);
        showing = o;

        Bitmap logo = null;
        if (hello) {
            try {
                File f = logoFile();
                if (f.exists()) {
                    BitmapFactory.Options op = new BitmapFactory.Options();
                    op.inSampleSize = 1;
                    op.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(f.getPath(), op);
                    while (op.outWidth / op.inSampleSize > 1400 || op.outHeight / op.inSampleSize > 800) op.inSampleSize *= 2;
                    op.inJustDecodeBounds = false;
                    logo = BitmapFactory.decodeFile(f.getPath(), op);
                }
            } catch (Throwable ignored) {}
            if (logo == null) {                      // the logo picture you sent, built into the app
                try (java.io.InputStream in = c.getAssets().open("welcome-logo.png")) { logo = BitmapFactory.decodeStream(in); }
                catch (Throwable ignored) {}
            }
        }
        // 1) a video of your own (the Startup Video folder) always wins
        // 2) Honda City picked: the City video built into the app
        // 3) any other car picked: its maker's badge glowing on black
        // 4) nothing picked: your own build's drawn car / logo, else the Gearware Auto logo
        CarPick.Brand maker = hello ? CarPick.brand(c) : null;
        File intro = null;
        if (hello) {
            intro = userVideo();
            // Honda City: the City start video (assets/brands/honda-city.mp4 in the shared build, welcome-intro.mp4 in your own)
            if (intro == null && CarPick.isHondaCity(c)) intro = assetVideo(c, "brands/honda-city.mp4", "brand-honda-city.mp4");
            if (intro == null && (CarPick.isHondaCity(c) || (maker == null && !isRelease(c)))) intro = builtInVideo(c);
            // a maker's own start video, if the app has one (assets/brands/<id>.mp4, e.g. Suzuki)
            if (intro == null && maker != null) intro = assetVideo(c, "brands/" + maker.id + ".mp4", "brand-" + maker.id + ".mp4");
        }
        if (intro != null && playVideo(root, o, logo, intro)) return;
        Bitmap car = null, front = null, quarter = null;
        if (hello && maker != null) {
            final long total = 2200;                         // as long as the Suzuki video
            final Flash flash = new Flash(c, null, null, null, null, true, total);
            flash.maker = maker;
            flash.model = CarPick.model(c);
            o.addView(flash, new FrameLayout.LayoutParams(-1, -1));
            root.addView(o, new FrameLayout.LayoutParams(-1, -1));
            timers(o, flash, total);
            return;
        }
        if (hello) {
            try (java.io.InputStream in = c.getAssets().open("welcome-car.png")) { car = BitmapFactory.decodeStream(in); }
            catch (Throwable ignored) {}
        }
        // no logo or car of your own (the build for others): the Gearware Auto logo instead of an empty black screen
        Bitmap channel = hello && logo == null && car == null ? Gearware.logo(c) : null;
        final long total = channel != null ? 3800 : hello ? 6500 : Math.min(holdMs, 4000);
        final Flash flash = new Flash(c, logo, car, front, quarter, hello, total);
        flash.channel = channel;
        o.addView(flash, new FrameLayout.LayoutParams(-1, -1));

        root.addView(o, new FrameLayout.LayoutParams(-1, -1));
        timers(o, flash, total);
    }

    /** Tap = gone; fades out after total; always removed in the end, even if it never drew. */
    private static void timers(final FrameLayout o, final Flash flash, final long total) {
        final Runnable leave = new Runnable() {
            @Override public void run() {
                if (o.getParent() == null) return;
                if (showing == o) showing = null;
                o.animate().alpha(0f).setDuration(380).withEndAction(new Runnable() {
                    @Override public void run() { remove(o); }
                }).start();
            }
        };
        o.setOnClickListener(new View.OnClickListener() {           // tap anywhere: gone at once
            @Override public void onClick(View v) { if (showing == o) showing = null; remove(o); }
        });
        final Runnable kill = new Runnable() { @Override public void run() { if (showing == o) showing = null; remove(o); } };
        // the clock starts when the first frame shows (a cold start can keep the screen busy for a second or two)
        flash.onFirstFrame = new Runnable() {
            @Override public void run() {
                UI.postDelayed(leave, total + 300);
                UI.postDelayed(kill, total + 2000);
            }
        };
        UI.postDelayed(kill, total + 8000);                    // never drawn at all: still goes away
    }

    /**
     * Plays the intro video full screen (sound off), then the logo with its red light line and "Drive safe"
     * for a moment, then goes. Tap = gone. If the video can't play, the drawn animation runs instead.
     */
    private static Boolean release;

    /** The build you give to others (assets/release.txt). */
    static boolean isRelease(Context c) {
        if (release == null) {
            try { c.getAssets().open("release.txt").close(); release = true; } catch (Throwable t) { release = false; }
        }
        return release;
    }

    /** The video built into the app (the Honda City one), copied out once per app version; null if this build has none. */
    private static File builtInVideo(Context c) { return assetVideo(c, "welcome-intro.mp4", "welcome-intro.mp4"); }

    /** A video inside the app (assets/<asset>), copied out once per app version so the player can open it; null if none. */
    private static File assetVideo(Context c, String asset, String name) {
        try {
            File f = new File(c.getFilesDir(), name);
            long installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
            if (!f.exists() || f.length() == 0 || f.lastModified() < installed) {      // new app version: copy again
                try (java.io.InputStream in = c.getAssets().open(asset);
                     java.io.OutputStream out = new java.io.FileOutputStream(f)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean playVideo(final FrameLayout root, final FrameLayout o, final Bitmap logo, final File file) {
        final Context c = root.getContext();
        try {
            final android.widget.VideoView vv = new android.widget.VideoView(c);
            DimLayout.seeThrough(vv);
            o.addView(vv, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            root.addView(o, new FrameLayout.LayoutParams(-1, -1));
            final Runnable kill = new Runnable() { @Override public void run() { if (showing == o) showing = null; try { vv.stopPlayback(); } catch (Throwable ignored) {} remove(o); } };
            o.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { kill.run(); } });
            final Runnable leave = new Runnable() {
                @Override public void run() {
                    if (o.getParent() == null) return;
                    if (showing == o) showing = null;
                    o.animate().alpha(0f).setDuration(380).withEndAction(kill).start();
                }
            };
            final boolean[] started = {false}, rendering = {false};
            final Runnable noStart = new Runnable() {             // the player hung while opening: don't sit on black
                @Override public void run() { if (!started[0]) kill.run(); }
            };
            final Runnable noPicture = new Runnable() {           // playing but no picture came: go
                @Override public void run() {
                    // some players never send "rendering start": a moving position also counts as playing
                    int pos = 0;
                    try { pos = vv.getCurrentPosition(); } catch (Throwable ignored) {}
                    if (!rendering[0] && pos < 300) kill.run();
                }
            };
            vv.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(android.media.MediaPlayer mp) {
                    if (o.getParent() == null) return;
                    if (started[0]) { kill.run(); return; }       // re-opened after the screen was covered: never replay
                    started[0] = true;
                    try { mp.setVolume(0f, 0f); } catch (Throwable ignored) {}
                    try { mp.setLooping(false); } catch (Throwable ignored) {}
                    try {
                        mp.setOnInfoListener(new android.media.MediaPlayer.OnInfoListener() {
                            @Override public boolean onInfo(android.media.MediaPlayer m, int what, int extra) {
                                if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) rendering[0] = true;
                                return false;
                            }
                        });
                    } catch (Throwable ignored) {}
                    vv.start();
                    UI.postDelayed(noPicture, 3000);
                    int d = 0;
                    try { d = mp.getDuration(); } catch (Throwable ignored) {}
                    long cap = d > 0 ? Math.min(d + 1500L, 16_000L) : 14_000L;
                    UI.postDelayed(kill, cap);                    // the video's own length, plus a moment
                }
            });
            vv.setOnCompletionListener(new android.media.MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(android.media.MediaPlayer mp) {
                    if (o.getParent() == null) return;
                    // the video ends on black with the logo gone: nothing more to show, just go
                    UI.postDelayed(leave, 150);
                    UI.postDelayed(kill, 1200);
                }
            });
            vv.setOnErrorListener(new android.media.MediaPlayer.OnErrorListener() {
                @Override public boolean onError(android.media.MediaPlayer mp, int what, int extra) { kill.run(); return true; }
            });
            // if the unit covers the screen (its own launcher, a call, the camera) the video surface is torn down and
            // VideoView would start the video again from the beginning when it comes back: end the hello instead
            vv.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
                @Override public void surfaceCreated(android.view.SurfaceHolder h) {}
                @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int hh) {}
                @Override public void surfaceDestroyed(android.view.SurfaceHolder h) { if (started[0]) UI.post(kill); }
            });
            vv.setVideoPath(file.getPath());
            UI.postDelayed(noStart, 4000);
            UI.postDelayed(kill, 16_000);                      // whatever happens, never longer than this
            return true;
        } catch (Throwable t) {
            remove(o);
            return false;
        }
    }

    private static void remove(View o) {
        if (o.getParent() != null) ((ViewGroup) o.getParent()).removeView(o);
    }

    /** Remove it right away (Home pressed, screensaver started...). */
    static void dismiss() {
        FrameLayout o = showing;
        showing = null;
        if (o != null) remove(o);
    }

    static boolean showing() { return showing != null; }

    /** The animation itself, drawn frame by frame. */
    private static final class Flash extends View {
        private final Bitmap logo, car, front, quarter;
        private final Bitmap[] wheels = new Bitmap[2];
        // wheel centres and rim radii in welcome-car.png pixels (found with a circle detector)
        private static final float[][] WHEEL = {{186.8f, 257f, 53f}, {810.4f, 262f, 51f}};
        private final boolean hello;
        private final long total, t0 = SystemClock.uptimeMillis();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF r = new RectF();

        Flash(Context c, Bitmap logo, Bitmap car, Bitmap front, Bitmap quarter, boolean hello, long total) {
            super(c);
            this.logo = logo;
            this.car = car;
            this.front = front;
            this.quarter = quarter;
            setLayerType(LAYER_TYPE_HARDWARE, null);
            if (car != null) {
                for (int i = 0; i < 2; i++) {
                    float rim = WHEEL[i][2];
                    int x = Math.round(WHEEL[i][0] - rim), y = Math.round(WHEEL[i][1] - rim), d = Math.round(rim * 2);
                    x = Math.max(0, Math.min(car.getWidth() - d, x));
                    y = Math.max(0, Math.min(car.getHeight() - d, y));
                    wheels[i] = Bitmap.createBitmap(car, x, y, d, d);
                }
            }
            this.hello = hello;
            this.total = total;
        }

        private static float ease(float x) { x = Math.max(0f, Math.min(1f, x)); return 1f - (1f - x) * (1f - x) * (1f - x); }

        float logoAt = 2.9f, driveAt = 3.6f;
        private final android.graphics.Matrix mx = new android.graphics.Matrix();
        private final float[] src8 = new float[8], dst8 = new float[8];
        boolean floor = true, brand = showBrand;

        /** Called once the first frame is on screen (the timers start then, not while the app is still loading). */
        Runnable onFirstFrame;
        private long last;
        private float clock;                                   // animation time: never jumps more than 1/20 s per frame

        @Override protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            if (last == 0) { last = now; if (onFirstFrame != null) { onFirstFrame.run(); onFirstFrame = null; } }
            clock += Math.min(0.05f, (now - last) / 1000f);    // a slow frame (app still starting) slows it, never skips a scene
            last = now;
            float w = getWidth(), h = getHeight(), t = clock;
            if (t * 1000 < total + 400) postInvalidateOnAnimation();
            float cx = w / 2f, cy = h / 2f;

            if (!hello) { goodbye(c, w, h, t); return; }
            if (maker != null) { makerStart(c, w, h, t); return; }
            if (channel != null) { channelStart(c, w, h, t); return; }

            float bottom = h * 0.88f;
            float sideW = w * 0.64f;
            float carH = car != null ? sideW / car.getWidth() * car.getHeight() : h * 0.38f;    // every view ends this tall

            // studio floor: a soft pool of light the car drives onto
            if (floor) {
                p.setShader(new RadialGradient(cx, bottom, w * 0.55f, new int[]{0x2EFFFFFF, 0x0DFFFFFF, 0x00FFFFFF}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                p.setAlpha(Math.round(255 * Math.min(1f, t / 0.6f)));
                c.save(); c.scale(1f, 0.16f, cx, bottom); c.drawCircle(cx, bottom, w * 0.55f, p); c.restore();
                p.setShader(null); p.setAlpha(255);
            }

            // ONE picture, one continuous move: the car comes out of the distance at an angle (nose towards
            // you), grows as it nears, swings round into a clean side profile and stops; wheels turning all along.
            if (car != null) {
                float m = ease(t / 2.6f);                                    // 0 far away .. 1 parked
                float sy = Math.max(0f, Math.min(1f, (t - 0.4f) / 2.0f));
                float yaw = -38f * (1f - sy * sy * (3f - 2f * sy));            // stays angled while it nears, then squares up
                float sc = 0.24f + 0.76f * m;
                float cw = sideW * sc, k = cw / car.getWidth(), ch = car.getHeight() * k;
                float carCx = cx + w * 0.16f * (1f - m);                      // comes in from the right-hand distance
                float settleAt = 2.6f;
                float bob = t > settleAt && t < settleAt + 0.4f ? (float) Math.sin((t - settleAt) / 0.4f * Math.PI) * h * 0.004f : 0f;
                float b = h * 0.6f + (bottom - h * 0.6f) * m + bob;
                float left = carCx - cw / 2f, top = b - ch;
                float al = Math.min(1f, t / 0.5f);
                shadow(c, carCx, b, cw * (0.75f + 0.25f * (1f - Math.abs(yaw) / 38f)));

                // perspective by hand: the nose (left) end is nearer = taller, the tail end farther = shorter
                // and a little higher, and the whole car foreshortened; all of it eases to flat as it turns
                float f = Math.abs(yaw) / 38f;
                float shrink = 0.5f * f, squeeze = 0.34f * f;
                float midY = top + ch / 2f, half = ch / 2f;
                float L = left + cw * squeeze * 0.5f, R = left + cw - cw * squeeze * 0.5f;
                src8[0] = left; src8[1] = top; src8[2] = left + cw; src8[3] = top; src8[4] = left + cw; src8[5] = b; src8[6] = left; src8[7] = b;
                dst8[0] = L; dst8[1] = top;
                dst8[2] = R; dst8[3] = midY - half * (1f - shrink) - ch * 0.10f * f;
                dst8[4] = R; dst8[5] = midY + half * (1f - shrink) - ch * 0.10f * f;
                dst8[6] = L; dst8[7] = b;
                mx.setPolyToPoly(src8, 0, dst8, 0, 4);
                c.save();
                c.concat(mx);
                r.set(left, top, left + cw, b);
                drawWithReflection(c, car, r, al, h);
                p.setAlpha(Math.round(255 * al));
                float dist = (w * 0.35f) * (1f - m);                            // what is still to roll
                float deg = (float) Math.toDegrees(dist / (WHEEL[0][2] * k)) % 360f;
                for (int i = 0; i < 2; i++) {
                    if (wheels[i] == null) continue;
                    float wx = left + WHEEL[i][0] * k, wy = top + WHEEL[i][1] * k, rr = WHEEL[i][2] * k;
                    c.save();
                    path.reset();
                    path.addCircle(wx, wy, rr * 0.98f, android.graphics.Path.Direction.CW);
                    c.clipPath(path);
                    c.rotate(deg, wx, wy);
                    r.set(wx - rr, wy - rr, wx + rr, wy + rr);
                    c.drawBitmap(wheels[i], null, r, p);
                    c.restore();
                }
                p.setAlpha(255);
                c.restore();
            }

            // 4) above the car, from 2.9 s: your logo with the red light line, glow and shine
            float tl = t - logoAt;
            float ly = h * 0.2f;
            if (tl > 0f && logo == null && brand) honda(c, w, h, cx, ly, tl);
            if (tl > 0f && logo != null) redLine(c, w, h, cx, ly, tl);
            if (tl > 0f && logo != null) {
                float g = ease(tl / 0.6f) * (1f - 0.3f * (float) Math.sin(Math.min(1f, Math.max(0f, (tl - 0.6f) / 1.4f)) * Math.PI));
                p.setShader(new RadialGradient(cx, ly, Math.max(1f, h * 0.42f), new int[]{0x80E4002B, 0x1FE4002B, 0x00000000}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                p.setAlpha(Math.round(255 * g));
                c.drawRect(0, 0, w, h * 0.5f, p);
                p.setShader(null);
                float in = ease(tl / 0.45f), sc = 1.2f - 0.2f * in;
                float maxW = w * 0.36f, maxH = h * 0.3f, kk = Math.min(maxW / logo.getWidth(), maxH / logo.getHeight()) * sc;
                float lw = logo.getWidth() * kk, lh = logo.getHeight() * kk;
                r.set(cx - lw / 2f, ly - lh / 2f, cx + lw / 2f, ly + lh / 2f);
                c.saveLayer(r.left, r.top, r.right, r.bottom, null);
                p.setAlpha(Math.round(255 * in));
                c.drawBitmap(logo, null, r, p);
                p.setAlpha(255);
                float s2 = (tl - 0.5f) / 0.8f;
                if (s2 > 0f && s2 < 1f) {
                    float x = r.left - r.width() * 0.3f + r.width() * 1.6f * s2, sw = r.width() * 0.16f;
                    p.setShader(new LinearGradient(x - sw, 0, x + sw, 0, new int[]{0x00FFFFFF, 0xE6FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                    p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP));
                    c.save();
                    c.rotate(-15, x, ly);
                    c.drawRect(x - sw, r.top - r.height(), x + sw, r.bottom + r.height(), p);
                    c.restore();
                    p.setXfermode(null);
                    p.setShader(null);
                }
                c.restore();
            }

            // no "Drive safe" text: the start screen is just the picture
        }

        /** "HONDA" in letter-spaced chrome (our own font), red glow underneath, a light streak through the letters. */
        private void honda(Canvas c, float w, float h, float cx, float ly, float tl) {
            String word = "HONDA";
            float in = ease(tl / 0.5f), sc = 1.15f - 0.15f * in;
            float g = ease(tl / 0.6f) * (1f - 0.3f * (float) Math.sin(Math.min(1f, Math.max(0f, (tl - 0.6f) / 1.4f)) * Math.PI));
            p.setShader(new RadialGradient(cx, ly, Math.max(1f, h * 0.4f), new int[]{0x80E4002B, 0x1FE4002B, 0x00000000}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * g));
            c.drawRect(0, 0, w, h * 0.45f, p);
            p.setShader(null);
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            q.setTypeface(Ui.D_BOLD);
            q.setTextAlign(Paint.Align.CENTER);
            q.setTextSize(h * 0.13f * sc);
            q.setLetterSpacing(0.3f);
            float base = ly + h * 0.045f, th = h * 0.095f * sc, tw = q.measureText(word);
            // red glow
            q.setColor(0xFFE4002B);
            q.setAlpha(Math.round(170 * in));
            q.setMaskFilter(new android.graphics.BlurMaskFilter(h * 0.025f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            c.drawText(word, cx, base, q);
            q.setMaskFilter(null);
            // chrome letters + streak, kept inside the letters
            r.set(cx - tw / 2f - h * 0.05f, base - th * 1.2f, cx + tw / 2f + h * 0.05f, base + th * 0.3f);
            c.saveLayer(r.left, r.top, r.right, r.bottom, null);
            q.setShader(new LinearGradient(0, base - th, 0, base, new int[]{0xFFFFFFFF, 0xFFE3E6EA, 0xFF8E949C, 0xFFF4F5F7}, new float[]{0f, 0.46f, 0.54f, 1f}, Shader.TileMode.CLAMP));
            q.setAlpha(Math.round(255 * in));
            c.drawText(word, cx, base, q);
            float s2 = (tl - 0.45f) / 0.8f;
            if (s2 > 0f && s2 < 1f) {
                float x = r.left - r.width() * 0.2f + r.width() * 1.4f * s2, sw = r.width() * 0.08f;
                p.setShader(new LinearGradient(x - sw, 0, x + sw, 0, new int[]{0x00FFFFFF, 0xF2FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP));
                c.save();
                c.rotate(-15, x, ly);
                c.drawRect(x - sw, r.top - r.height(), x + sw, r.bottom + r.height(), p);
                c.restore();
                p.setXfermode(null);
                p.setShader(null);
            }
            c.restore();
        }

        private final java.util.Random rnd = new java.util.Random(7);
        private float[] sparks;

        /**
         * A smooth red light line behind the logo: it shoots out from the centre to both sides, glows,
         * and little sparkles run along it and twinkle.
         */
        private void redLine(Canvas c, float w, float h, float cx, float y, float tl) {
            float grow = ease(tl / 0.7f), half = w * 0.48f * grow;
            float pulse = 0.85f + 0.15f * (float) Math.sin(tl * 3.2f);
            // wide soft glow
            p.setShader(new LinearGradient(cx - half, 0, cx + half, 0, new int[]{0x00E4002B, 0x99E4002B, 0x00E4002B}, null, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * pulse));
            p.setMaskFilter(new android.graphics.BlurMaskFilter(h * 0.02f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            c.drawRect(cx - half, y - h * 0.012f, cx + half, y + h * 0.012f, p);
            p.setMaskFilter(null);
            // bright core: red at the ends, nearly white in the middle
            p.setShader(new LinearGradient(cx - half, 0, cx + half, 0, new int[]{0x00FF2A3A, 0xFFFF2A3A, 0xFFFFD6DA, 0xFFFF2A3A, 0x00FF2A3A}, null, Shader.TileMode.CLAMP));
            p.setAlpha(255);
            c.drawRect(cx - half, y - h * 0.0022f, cx + half, y + h * 0.0022f, p);
            p.setShader(null);
            // sparkles drifting outwards along the line
            if (sparks == null) {
                sparks = new float[40 * 3];
                for (int i = 0; i < 40; i++) { sparks[i * 3] = rnd.nextFloat(); sparks[i * 3 + 1] = rnd.nextFloat() * 2f - 1f; sparks[i * 3 + 2] = rnd.nextFloat(); }
            }
            for (int i = 0; i < 40; i++) {
                float pos = (sparks[i * 3] + tl * (0.18f + 0.12f * sparks[i * 3 + 2])) % 1f;     // 0 centre .. 1 end
                float side = i % 2 == 0 ? -1f : 1f;
                float sx = cx + side * pos * half, sy = y + sparks[i * 3 + 1] * h * 0.006f;
                float tw = 0.5f + 0.5f * (float) Math.sin(tl * 9f + i * 1.7f);                    // twinkle
                float a = tw * (1f - pos) * grow;
                if (a <= 0.02f) continue;
                float rr = h * (0.0025f + 0.003f * sparks[i * 3 + 2]);
                p.setColor(i % 3 == 0 ? 0xFFFFFFFF : 0xFFFF5A66);
                p.setAlpha(Math.round(255 * a));
                c.drawCircle(sx, sy, rr, p);
                if (sparks[i * 3 + 2] > 0.7f) {                                                   // a few bigger star glints
                    p.setStrokeWidth(Math.max(1f, rr * 0.35f));
                    c.drawLine(sx - rr * 3, sy, sx + rr * 3, sy, p);
                    c.drawLine(sx, sy - rr * 3, sx, sy + rr * 3, p);
                }
            }
            p.setAlpha(255);
        }

        /** The car and, below it, its faint mirror image on the glossy floor, fading out downwards. */
        private void drawWithReflection(Canvas c, Bitmap b, RectF dst, float alpha, float h) {
            if (alpha <= 0f) return;
            float bt = dst.bottom, rh = dst.height() * 0.35f;
            c.save();
            c.clipRect(dst.left - 2, bt, dst.right + 2, bt + rh);
            c.scale(1f, -1f, 0, bt);
            p.setAlpha(Math.round(255 * alpha * 0.22f));
            c.drawBitmap(b, null, dst, p);
            c.restore();
            p.setShader(new LinearGradient(0, bt, 0, bt + rh, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
            p.setAlpha(255);
            c.drawRect(dst.left - 2, bt, dst.right + 2, bt + rh + 1, p);
            p.setShader(null);
            p.setAlpha(Math.round(255 * alpha));
            c.drawBitmap(b, null, dst, p);
            p.setAlpha(255);
        }

        private void shadow(Canvas c, float x, float bottom, float width) {
            p.setShader(new RadialGradient(x, bottom, width * 0.55f, 0xB3000000, 0x00000000, Shader.TileMode.CLAMP));
            c.save();
            c.scale(1f, 0.1f, x, bottom - width * 0.01f);
            c.drawCircle(x, bottom - width * 0.01f, width * 0.55f, p);
            c.restore();
            p.setShader(null);
        }

        private final android.graphics.Path path = new android.graphics.Path();

        /** Set when there is no picture of your own to show. */
        Bitmap channel;

        /** The car picked in CarPick (not Honda City): its badge glows and sparkles on black, nothing else. */
        CarPick.Brand maker;
        String model;
        private final RectF badgeBox = new RectF();

        private Bitmap room;
        private final android.graphics.Camera cam = new android.graphics.Camera();
        private final android.graphics.Path ray = new android.graphics.Path();
        private float[] dust;

        /**
         * Like the Suzuki video: the chrome badge floats in a dark room under a spotlight. Shafts of cool light come
         * down from the top left, dust drifts in them, the badge turns a little and bobs, a light slides over its metal,
         * and it throws a soft shadow onto a grainy floor lit by the same light. About 2 seconds, then it fades.
         */
        private void makerStart(Canvas c, float w, float h, float t) {
            float cx = w / 2f, cy = h * 0.40f, floorY = h * 0.70f;
            float in = ease(t / 0.35f), out = 1f - ease((t - (total / 1000f - 0.35f)) / 0.35f), vis = Math.max(0f, Math.min(in, out));
            if (room == null || room.getWidth() != Math.round(w / 2f)) room = makeFloor(Math.max(2, Math.round(w / 2f)), Math.max(2, Math.round(h / 2f)));
            p.setAlpha(Math.round(255 * vis));
            r.set(0, 0, w, h);
            c.drawBitmap(room, null, r, p);

            // light on the floor under the badge
            p.setShader(new RadialGradient(cx, floorY, w * 0.32f, new int[]{0x55A9C8FF, 0x18A9C8FF, 0x00A9C8FF}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * vis));
            c.save(); c.scale(1f, 0.22f, cx, floorY); c.drawCircle(cx, floorY, w * 0.32f, p); c.restore();
            p.setShader(null);

            // shafts of light from above, swaying a little
            float ox = cx - w * 0.07f, oy = -h * 0.15f;
            for (int i = 0; i < 6; i++) {
                float sway = (float) Math.sin(t * 0.9f + i * 1.3f) * w * 0.012f;
                float bx = cx - w * 0.17f + i * w * 0.07f + sway, spread = w * (0.018f + 0.01f * (i % 3));
                ray.reset();
                ray.moveTo(ox - w * 0.004f, oy);
                ray.lineTo(ox + w * 0.004f, oy);
                ray.lineTo(bx + spread, floorY);
                ray.lineTo(bx - spread, floorY);
                ray.close();
                float flick = 0.75f + 0.25f * (float) Math.sin(t * 2.2f + i * 2.1f);
                int a = Math.round((i == 1 || i == 3 ? 0x34 : 0x1E) * flick * vis);
                p.setShader(new LinearGradient(0, oy, 0, floorY, new int[]{(a << 24) | 0xCFE2FF, ((a / 3) << 24) | 0xCFE2FF, 0x00CFE2FF}, new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
                p.setAlpha(255);
                c.drawPath(ray, p);
            }
            p.setShader(null);

            // the badge: a slow quarter-turn of perspective, a gentle bob
            Bitmap bm = CarPick.badge(getContext(), maker);
            float bob = 0f;                                         // the badge stays still: only the light moves
            float bh = h * 0.36f, bw = bm == null ? w * 0.42f : Math.min(w * 0.42f, bh * bm.getWidth() / (float) bm.getHeight());
            if (bm != null) bh = bw * bm.getHeight() / (float) bm.getWidth();
            float by = cy + bob;

            // its shadow on the floor: smaller and darker when it is lower
            float lift = (floorY - (by + bh / 2f)) / h;
            p.setShader(new RadialGradient(cx, floorY, Math.max(1f, bw * 0.5f), new int[]{0xD0000000, 0x00000000}, null, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * vis * Math.max(0.4f, 1f - lift * 1.5f)));
            c.save(); c.scale(1f, 0.11f, cx, floorY + h * 0.005f); c.drawCircle(cx, floorY + h * 0.005f, bw * (0.45f + lift * 0.4f), p); c.restore();
            p.setShader(null);

            c.save();
            badgeBox.set(cx - bw / 2f, by - bh / 2f, cx + bw / 2f, by + bh / 2f);
            if (bm != null) {
                c.saveLayer(badgeBox.left - 4, badgeBox.top - 4, badgeBox.right + 4, badgeBox.bottom + 4, null);
                p.setAlpha(Math.round(255 * vis));
                c.drawBitmap(bm, null, badgeBox, p);
                // light catching the metal: brighter from the side the spotlight is on
                p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP));
                p.setShader(new LinearGradient(badgeBox.left, badgeBox.top, badgeBox.right, badgeBox.bottom, 0x30DDEBFF, 0x00000000, Shader.TileMode.CLAMP));
                p.setAlpha(255);
                c.drawRect(badgeBox, p);
                float sweep = (t - 0.35f) / 1.1f;                       // one soft light sliding across it
                if (sweep > 0f && sweep < 1f) {
                    float x = badgeBox.left - bw * 0.3f + bw * 1.6f * sweep;
                    c.save();
                    c.rotate(-22, x, by);
                    float wide = bw * 0.2f, thin = Math.max(3f, bw * 0.04f);
                    p.setShader(new LinearGradient(x - wide, 0, x + wide, 0, new int[]{0x00FFFFFF, 0x50FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                    c.drawRect(x - wide, badgeBox.top - bh, x + wide, badgeBox.bottom + bh, p);
                    p.setShader(new LinearGradient(x - thin, 0, x + thin, 0, new int[]{0x00FFFFFF, 0xAAFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                    c.drawRect(x - thin, badgeBox.top - bh, x + thin, badgeBox.bottom + bh, p);
                    c.restore();
                }
                p.setShader(null);
                p.setXfermode(null);
                c.restore();
            } else {
                CarPick.drawBadge(c, getContext(), maker, badgeBox, vis, (t - 0.45f) / 0.9f, p);
            }
            c.restore();

            // stars of light that flash on single points of the metal, one after another
            float sv = vis;
            glint(c, badgeBox.right - bw * 0.14f, badgeBox.top + bh * 0.16f, h, (t - 0.45f) / 0.55f, sv);
            glint(c, badgeBox.left + bw * 0.18f, badgeBox.top + bh * 0.55f, h, (t - 0.95f) / 0.5f, sv);
            glint(c, badgeBox.left + bw * 0.62f, badgeBox.bottom - bh * 0.12f, h, (t - 1.35f) / 0.5f, sv);

            // dust in the light
            if (dust == null) {
                dust = new float[36 * 4];
                for (int i = 0; i < 36; i++) { dust[i * 4] = rnd.nextFloat(); dust[i * 4 + 1] = rnd.nextFloat(); dust[i * 4 + 2] = rnd.nextFloat(); dust[i * 4 + 3] = rnd.nextFloat(); }
            }
            for (int i = 0; i < 36; i++) {
                float dx = cx - w * 0.22f + dust[i * 4] * w * 0.44f + (float) Math.sin(t * 0.6f + i) * w * 0.01f;
                float dy = (dust[i * 4 + 1] + t * 0.03f * (0.5f + dust[i * 4 + 2])) % 1f * floorY;
                float a = (0.4f + 0.6f * (float) Math.sin(t * 3f + i * 1.9f)) * vis * 0.55f;
                if (a <= 0.02f) continue;
                p.setColor(0xFFDCE8FF);
                p.setAlpha(Math.round(255 * a));
                c.drawCircle(dx, dy, h * (0.0015f + 0.002f * dust[i * 4 + 3]), p);
            }
            p.setAlpha(255);
        }

        /** The dark room, drawn once at half size: black walls, a grainy stone floor that fades into the dark. */
        private Bitmap makeFloor(int w, int h) {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(b);
            c.drawColor(0xFF000000);
            float floorY = h * 0.70f;
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            q.setShader(new LinearGradient(0, floorY - h * 0.08f, 0, h, new int[]{0xFF000000, 0xFF0B0E13, 0xFF050608}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, floorY - h * 0.08f, w, h, q);
            q.setShader(null);
            java.util.Random g = new java.util.Random(5);
            for (int i = 0; i < 2600; i++) {                 // grit: smaller and denser towards the back
                float y = floorY - h * 0.04f + (float) Math.pow(g.nextFloat(), 1.6) * (h - floorY + h * 0.04f);
                float depth = (y - floorY + h * 0.04f) / (h - floorY + h * 0.04f);
                float x = g.nextFloat() * w;
                float near = 1f - Math.abs(x - w / 2f) / (w * 0.55f);
                int v = 30 + g.nextInt(70);
                q.setColor(0xFF000000 | (v << 16) | (v << 8) | Math.min(255, v + 12));
                q.setAlpha(Math.round(255 * Math.max(0f, near) * (0.25f + 0.75f * depth) * 0.8f));
                c.drawCircle(x, y, 0.4f + depth * 1.2f * g.nextFloat(), q);
            }
            q.setShader(new RadialGradient(w / 2f, h * 0.45f, w * 0.75f, new int[]{0x00000000, 0x00000000, 0xC0000000}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            q.setAlpha(255);
            c.drawRect(0, 0, w, h, q);                       // dark corners
            return b;
        }

        /** A star of light on one point: a bright core, long thin rays that grow and fade (k = 0..1 over its life). */
        private void glint(Canvas c, float x, float y, float h, float k) { glint(c, x, y, h, k, 1f); }

        private void glint(Canvas c, float x, float y, float h, float k, float vis) {
            if (k <= 0f || k >= 1f || vis <= 0f) return;
            float a = (float) Math.sin(k * Math.PI) * vis, len = h * 0.075f * a, th = Math.max(1.2f, h * 0.0028f);
            p.setShader(new RadialGradient(x, y, Math.max(1f, h * 0.04f), new int[]{0xE6FFFFFF, 0x40DDEBFF, 0x00DDEBFF}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * a));
            c.drawCircle(x, y, h * 0.04f, p);
            for (int i = 0; i < 2; i++) {                    // the long cross, then a short diagonal one
                float l = i == 0 ? len : len * 0.45f;
                c.save();
                c.rotate(i == 0 ? 0f : 45f, x, y);
                p.setShader(new LinearGradient(x - l, 0, x + l, 0, new int[]{0x00FFFFFF, 0xFFFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                p.setAlpha(Math.round(255 * a * (i == 0 ? 1f : 0.7f)));
                c.drawRect(x - l, y - th / 2f, x + l, y + th / 2f, p);
                p.setShader(new LinearGradient(0, y - l, 0, y + l, new int[]{0x00FFFFFF, 0xFFFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                c.drawRect(x - th / 2f, y - l, x + th / 2f, y + l, p);
                c.restore();
            }
            p.setShader(null);
            p.setAlpha(255);
        }

        /** A glowing line in the given colour that shoots out to both sides, with sparkles running along it. */
        private void lightLine(Canvas c, float w, float h, float cx, float y, float tl, int color) {
            float grow = ease(tl / 0.7f), half = w * 0.36f * grow;
            float pulse = 0.85f + 0.15f * (float) Math.sin(tl * 3.2f);
            p.setShader(new LinearGradient(cx - half, 0, cx + half, 0, new int[]{CarPick.withAlpha(color, 0), CarPick.withAlpha(color, 0x99), CarPick.withAlpha(color, 0)}, null, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * pulse));
            p.setMaskFilter(new android.graphics.BlurMaskFilter(h * 0.02f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            c.drawRect(cx - half, y - h * 0.012f, cx + half, y + h * 0.012f, p);
            p.setMaskFilter(null);
            int core = mix(color, 0xFFFFFFFF, 0.8f);
            p.setShader(new LinearGradient(cx - half, 0, cx + half, 0, new int[]{CarPick.withAlpha(color, 0), color | 0xFF000000, core, color | 0xFF000000, CarPick.withAlpha(color, 0)}, null, Shader.TileMode.CLAMP));
            p.setAlpha(255);
            c.drawRect(cx - half, y - h * 0.0022f, cx + half, y + h * 0.0022f, p);
            p.setShader(null);
            if (sparks == null) {
                sparks = new float[40 * 3];
                for (int i = 0; i < 40; i++) { sparks[i * 3] = rnd.nextFloat(); sparks[i * 3 + 1] = rnd.nextFloat() * 2f - 1f; sparks[i * 3 + 2] = rnd.nextFloat(); }
            }
            int spark = mix(color, 0xFFFFFFFF, 0.35f);
            for (int i = 0; i < 40; i++) {
                float pos = (sparks[i * 3] + tl * (0.18f + 0.12f * sparks[i * 3 + 2])) % 1f;
                float sx = cx + (i % 2 == 0 ? -1f : 1f) * pos * half, sy = y + sparks[i * 3 + 1] * h * 0.006f;
                float a = (0.5f + 0.5f * (float) Math.sin(tl * 9f + i * 1.7f)) * (1f - pos) * grow;
                if (a <= 0.02f) continue;
                p.setColor(i % 3 == 0 ? 0xFFFFFFFF : spark);
                p.setAlpha(Math.round(255 * a));
                c.drawCircle(sx, sy, h * (0.0025f + 0.003f * sparks[i * 3 + 2]), p);
            }
            p.setAlpha(255);
        }

        private static int mix(int a, int b, float k) {
            int r = Math.round(((a >> 16) & 255) * (1 - k) + ((b >> 16) & 255) * k);
            int g = Math.round(((a >> 8) & 255) * (1 - k) + ((b >> 8) & 255) * k);
            int bl = Math.round((a & 255) * (1 - k) + (b & 255) * k);
            return 0xFF000000 | (r << 16) | (g << 8) | bl;
        }

        private void channelStart(Canvas c, float w, float h, float t) {
            Gearware.background(c, w, h, p);
            Gearware.startLogo(c, channel, w, h, t, p);
        }

        private void goodbye(Canvas c, float w, float h, float t) {
            p.setTypeface(Ui.D_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(h * 0.08f);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(255 * ease(t / 0.5f)));
            c.drawText("See you soon", w / 2f, h / 2f, p);
            p.setAlpha(255);
        }
    }
}
