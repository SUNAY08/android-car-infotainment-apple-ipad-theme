package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.FrameLayout;

import java.util.Calendar;

/**
 * Live weather on a Screen Saver whose "Weather Effects" switch is on. It reads {@link WeatherNow}, decides what the sky
 * looks like and what falls, and drives the renderers. Nothing here is random or a default: no reading, no effect.
 *
 * Behind it is the home screen's own wallpaper (on Photos the photo, on Digital, Float and Lock Screen (Album) plain black), dimmed as far as the face's words need it;
 * the weather is laid over it and never brings a picture of its own. The Z-order, bottom to top:
 *   1. sky      the wallpaper with moon, stars, clouds, fog, frost and lightning over it   ({@link RainGL})
 *   2. glass    in rain: wet glass in front of that, with drops and trails                  ({@link RainGL})
 *   3. clock    time, date, weather capsule and the Lock button                 (the window itself)
 *   4. falling  rain streaks OR snowflakes over everything, never both          ({@link WeatherGL}); takes no touches
 */
final class SaverWeather {

    static final int CLEAR = 0, CLOUDY = 1, WET = 2, SNOWY = 3, FOGGY = 4;

    /** One weather reading as a picture: pure values, worked out from the reading alone. */
    static final class Look {
        /** {@link #CLEAR} .. {@link #FOGGY}. */
        final int sky;
        final boolean day;
        /** {@link WeatherNow#NONE}, RAIN or SNOW. */
        final int falls;
        final float strength, cover, wind;
        final boolean drizzle, storm, known;
        final float stormPower;

        private Look(WeatherNow.State s) {
            known = s.known && WeatherNow.usable();                      // an old reading counts as none
            day = known ? s.day : dayByClock();
            falls = known ? s.kind : WeatherNow.NONE;
            strength = s.strength;
            wind = s.wind;
            cover = known ? s.cover : 0f;
            drizzle = s.grade == WeatherNow.G_DRIZZLE;
            storm = known && s.storm();
            stormPower = storm ? s.stormPower : 0f;
            sky = falls == WeatherNow.RAIN ? WET : falls == WeatherNow.SNOW ? SNOWY
                    : known && (s.code == 45 || s.code == 48) ? FOGGY : !known || cover >= 0.7f ? CLOUDY : CLEAR;
        }

        static Look of(WeatherNow.State s) { return new Look(s); }

        private static boolean dayByClock() {
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            return h >= 6 && h < 18;
        }

        /** A clear day: nothing to lay over the wallpaper (there is no sun on it, by design). */
        boolean plain() { return falls == WeatherNow.NONE && sky().empty(); }

        /** How the weather over the wallpaper and the glass should look; the GL thread eases toward it. */
        RainGL.Sky sky() {
            RainGL.Sky k = new RainGL.Sky();
            boolean clear = sky == CLEAR;
            k.cover = cover;
            k.clouds = !known ? 0f : clear ? (cover > 0.08f ? 1f : 0f) : sky == FOGGY ? 0.4f : 1f;
            k.star = clear && !day ? 1f - 0.7f * cover : 0f;
            k.moon = clear && !day ? 1f : 0f;
            k.haze = sky == FOGGY ? 1f : sky == SNOWY ? 0.10f + 0.25f * strength : 0f;
            k.night = day ? 0f : 1f;
            k.grey = falls == WeatherNow.NONE ? 0f : 1f;
            k.storm = storm ? 0.70f + 0.30f * stormPower : falls == WeatherNow.RAIN ? 0.45f * Math.max(0f, Math.min(1f, (strength - 0.66f) / 0.26f)) : 0f;   // heavy rain: nearly as dark
            // the wind drives the clouds; a full sky rolls by faster still, a thunderstorm fastest
            k.speed = (0.55f + Math.min(60f, wind) / 16f) * (0.75f + 0.95f * cover) * (storm ? 1.5f : 1f);
            k.mist = storm ? 0.64f : sky == WET ? 0.84f : 0f;               // rain mists the glass over; dry glass isn't there at all
            k.shaft = falls == WeatherNow.RAIN ? (drizzle ? 0.25f : 0.35f + 0.55f * strength) : 0f;
            k.deck = storm ? RainGL.STORMY : falls == WeatherNow.RAIN ? (drizzle || strength < 0.5f ? RainGL.OVERCAST : RainGL.RAINY)
                    : falls == WeatherNow.SNOW || cover >= 0.7f || sky == FOGGY ? RainGL.OVERCAST : RainGL.PARTLY;
            k.frost = falls == WeatherNow.SNOW ? 0.35f + 0.65f * strength : 0f;
            return k;
        }
    }

    private static final float NIGHT_DIM = 0.55f;

    private final Context ctx;
    private final FrameLayout screen;
    private final StandBy.ClockView face;
    private final LiveWeather.Bolt bolt;
    private final int style;
    private RainGL glass;
    private WeatherGL falling;
    private int fallingKind;
    private final boolean weatherFace;
    private boolean frozen, stopped, noGpu, usable;
    /** A reading that gets too old says nothing any more (no internet for hours): checked once a minute. */
    private final Runnable watch = new Runnable() { @Override public void run() {
        if (stopped) return;
        if (WeatherNow.usable() != usable || behind() != picture) update();
        screen.postDelayed(this, style == StandBy.PHOTOS ? 2_000 : 60_000);
    } };

    SaverWeather(Context c, FrameLayout screen, StandBy.ClockView face, LiveWeather.Bolt bolt) {
        ctx = c;
        this.screen = screen;
        this.face = face;
        this.bolt = bolt;
        style = face.style;
        weatherFace = StandBy.isWeather(style);
    }

    /** Battery saver: fewer frames and simpler layers. */
    private boolean saving() {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    /** "Remove animations" in Android's settings: the right scene, standing still, with nothing falling. */
    private boolean reducedMotion() {
        return Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    void start() {
        screen.postDelayed(watch, 2_000);
        final RainGL g = new RainGL(ctx, true);
        glass = g;
        g.bolt = bolt;
        g.onFirstFrame = new Runnable() { @Override public void run() { if (!stopped && shows) { face.setSceneLive(true); appear(); } } };
        // no GPU: a weather face still has the wallpaper, any other its own black
        g.onFail = new Runnable() { @Override public void run() { stop(); } };
        screen.addView(g, 0, new FrameLayout.LayoutParams(-1, -1));
        update();
    }

    /** A new reading (or a changed option): everything eases to it. */
    void update() {
        if (stopped || glass == null) return;
        usable = WeatherNow.usable();
        Look l = Look.of(WeatherNow.current());
        boolean still = reducedMotion(), saving = saving();
        bolt.setStorm(still ? 0f : l.stormPower);
        glass.pace(saving, still);
        Bitmap pic = behind();
        light = shine();
        tint();
        RainGL.Sky k = l.sky();
        if (weatherFace && l.known) k.full = 1f;                          // Rain Weather and Snow Weather have a whole sky of their own
        glass.look(k);
        if (l.falls == WeatherNow.RAIN) glass.setupScene(l.strength, l.drizzle, l.storm); else glass.dry();
        if (pic != picture) { picture = pic; glass.scene(pic); }
        // (the wallpaper is still being read right after the start); a clear day on plain black has nothing to draw at all
        boolean empty = StandBy.onBlack(style) && l.plain();
        boolean show = pic != null && (shows || !empty);
        if (show != shows) {
            shows = show;
            if (!show) face.setSceneLive(false);
            glass.rain(show);
        }
        fall(still ? WeatherNow.NONE : l.falls, l, saving);
        android.util.Log.i("GlassHome", "saver weather: sky " + l.sky + (l.day ? " day" : " night") + ", falls " + l.falls
                + ", strength " + l.strength + ", cover " + l.cover + (l.known ? "" : ", no reading yet"));
    }

    private static Bitmap black;

    /** The picture the weather lies over: the home screen's wallpaper, on Photos the photo, on some faces plain black. */
    private Bitmap behind() {
        if (StandBy.onBlack(style)) {
            if (black == null) { black = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888); black.eraseColor(0xFF000000); }
            return black;
        }
        Bitmap b = style == StandBy.PHOTOS ? StandBy.photoNow() : null;
        return b != null ? b : StandBy.wallpaper;
    }

    private boolean shows;
    private Bitmap picture;
    /** How bright the wallpaper stands behind this face, and how far it has faded in (0..1). */
    private float light = 1f, in;
    private android.animation.ValueAnimator fade;

    /** The faces were made for black: their words need the wallpaper darker. */
    private float shine() {
        switch (style) {
            case StandBy.BLACK: return 0.24f;
            case StandBy.WORLD: case StandBy.LYRICS: return 0.42f;
            case StandBy.LOCK: case StandBy.DIGITAL: case StandBy.FLOAT: case StandBy.ANALOG: return 0.58f;
            case StandBy.MUSIC: case StandBy.LOCK_ART: return 0.66f;
            case StandBy.SOLAR: case StandBy.WIDGETS: return 0.75f;
            case StandBy.PHOTOS: return 1f;
            default: return 0.88f;
        }
    }

    /** A black face doesn't jump to a picture: the scene comes up behind it. */
    private void appear() {
        if (fade != null || in >= 1f) return;
        if (weatherFace) { in = 1f; tint(); return; }
        fade = android.animation.ValueAnimator.ofFloat(0f, 1f);
        fade.setDuration(1400);
        fade.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator a) { in = (Float) a.getAnimatedValue(); tint(); }
        });
        fade.start();
    }

    private void tint() {
        if (glass == null) return;
        glass.base(light);
        DimLayout root = DimLayout.around(glass);                       // the theme's brightness: the glass lies behind the window, out of its reach
        float k = (weatherFace ? 1f : in) * (StandBy.night(style) ? NIGHT_DIM : 1f) * (root == null ? 1f : root.themeFactor());
        glass.tint(Math.abs(k - 1f) < 0.001f ? null : dimMatrix(k));
    }

    /** One falling layer at most: the old one fades out completely before another kind may start. */
    private void fall(int kind, Look l, boolean saving) {
        float strength = l.strength;
        if (RainGL.lowRam(ctx)) {                                        // 1 GB units: one picture instead of a second one on top of the clock
            glass.falling(frozen ? WeatherNow.NONE : kind, kind == WeatherNow.SNOW ? 20 + Math.round(24 * strength) : 14 + Math.round(30 * strength),
                    l.drizzle ? 0.62f : l.storm ? 1.15f : 1f, kind == WeatherNow.SNOW ? 4f : l.storm ? 15f : 3f + 7f * strength);
            return;
        }
        if (falling != null) {
            if (fallingKind == kind) {
                falling.setStrength(strength);
                falling.saving = saving;
                falling.night = !l.day;
                falling.fade(true);
            } else falling.fade(false);
            return;
        }
        if (kind == WeatherNow.NONE || noGpu) return;
        final WeatherGL w = new WeatherGL(ctx, kind == WeatherNow.SNOW ? WeatherGL.SNOW : WeatherGL.RAIN);
        w.live();
        w.saving = saving;
        w.night = !l.day;
        w.setStrength(strength);
        w.setDim(StandBy.night(style) ? NIGHT_DIM : 1f);
        w.bolt = kind == WeatherNow.RAIN ? bolt : null;                  // snow never flashes
        w.onFaded = new Runnable() { @Override public void run() {
            if (falling != w || !w.fadedOut()) return;
            dropFalling();
            update();                                                    // rain -> snow: the next kind may start now
        } };
        w.onFail = new Runnable() { @Override public void run() { if (falling == w) { noGpu = true; dropFalling(); } } };
        falling = w;
        fallingKind = kind;
        screen.addView(w, new FrameLayout.LayoutParams(-1, -1));
        if (frozen) w.setPaused(true);
    }

    private void dropFalling() {
        WeatherGL w = falling;
        falling = null;
        fallingKind = WeatherNow.NONE;
        if (w == null) return;
        w.setPaused(true);
        screen.removeView(w);
    }

    /** The customize panel is open: nothing falls over it. */
    void freeze(boolean f) {
        frozen = f;
        if (falling != null) falling.setPaused(f);
        else if (RainGL.lowRam(ctx)) update();
    }

    /** Night dim or the theme's brightness changed. */
    void dim() {
        if (falling != null) falling.setDim(StandBy.night(style) ? NIGHT_DIM : 1f);
        tint();
    }

    void stop() {
        if (stopped) return;
        stopped = true;
        screen.removeCallbacks(watch);
        if (fade != null) fade.cancel();
        bolt.setStorm(0f);
        face.setSceneLive(false);
        dropFalling();
        RainGL g = glass;
        glass = null;
        if (g != null) {
            g.rain(false);
            screen.removeView(g);
        }
    }

    /** A dim colour matrix for the scene when the face is set to dim at night (the text's own 0.55). */
    private static float[] dimMatrix(float d) {
        float[] m = new float[20];
        m[0] = m[6] = m[12] = d;
        m[18] = 1f;
        return m;
    }
}
