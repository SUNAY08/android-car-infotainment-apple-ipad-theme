package com.glasshome.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Environment;
import android.os.SystemClock;
import android.view.View;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * iPhone StandBy, landscape: three pages (Widgets, Photos, Clock) and five clock faces
 * (Digital, Analog, World, Solar, Float), with Night Mode turning everything red.
 */
final class StandBy {
    private StandBy() {}

    static final int WIDGETS = 0, PHOTOS = 1, DIGITAL = 2, ANALOG = 3, WORLD = 4, SOLAR = 5, FLOAT = 6, BLACK = 7, MUSIC = 8,
            LOCK = 9, LOCK_ART = 10, BLANK = 11, LYRICS = 12, RAIN = 13, SNOW = 14, COUNT = 15;
    static final String[] NAMES = {"Widgets", "Photos", "Digital", "Analog", "World", "Solar", "Float", "Black", "Music",
            "Lock Screen (Black)", "Lock Screen (Album)", "Blank", "Lyrics", "Rain Weather", "Snow Weather"};
    static final int CLOCKS = 11;

    static boolean isClock(int s) { return s >= DIGITAL; }

    /** What is falling on a Screen Saver right now; the real weather decides, nobody picks it. */
    static final int WX_OFF = 0, WX_RAIN = 1, WX_SNOW = 2;
    /** The two weather faces: painted scene plus a calm, scene-first clock (and the weather itself). */
    static boolean isWeather(int style) { return style == RAIN || style == SNOW; }
    /** "Weather Effects", the one switch for it: on = the real weather, whatever it is; off = none at all. Each face has its own. */
    static final String WX = "wx";
    /** "Navigation Information": one switch for the whole Screen Saver, kept apart from Weather Effects. */
    static final String NAV = "navinfo";
    /** Test builds only: 0 / 1 stands in front of the switch, never saved. */
    static int testFx = -1;
    /** These stand on plain black, always: never the home screen's wallpaper. The weather is laid straight over the black. */
    static boolean onBlack(int style) { return style == DIGITAL || style == FLOAT || style == LOCK_ART; }
    static boolean weatherOn(int style) { return style != BLANK && (testFx >= 0 ? testFx : get(style, WX)) == 1; }
    /** Navigation directions on the Screen Saver: on by default, off for Blank, remembered across restarts. */
    static boolean navOn(int style) { return style != BLANK && prefs != null && prefs.getBoolean("navinfo", true); }
    static void setNav(boolean on) { prefs.edit().putBoolean("navinfo", on).apply(); }
    static int effect(int style) {
        if (!weatherOn(style) || !WeatherNow.usable()) return WX_OFF;
        int kind = WeatherNow.current().kind;
        return kind == WeatherNow.RAIN ? WX_RAIN : kind == WeatherNow.SNOW ? WX_SNOW : WX_OFF;
    }

    /** Before the switch was ever touched: on everywhere, but not on Black (made to be black) or where the old effect had been set to Off by hand. */
    private static int weatherDefault(int style) {
        if (prefs == null) return 0;
        if (isWeather(style)) return prefs.getInt(pref(style, "live"), 0) == 0 ? 1 : 0;
        return style != BLACK && prefs.getInt(pref(style, "effect"), 1) != 0 ? 1 : 0;
    }

    /** What the home screen has for a background right now (its wallpaper, or the playing song's colours); behind every face with weather. */
    static volatile Bitmap wallpaper;

    /** The photo on the Photos face right now, or null. */
    static Bitmap photoNow() { Bitmap b = photo; return b == null || b.isRecycled() ? null : b; }

    /** Live data from the home screen; empty strings / null when not known (never made up). */
    interface Data {
        String temp(); String place(); int weatherGlyph();
        String songTitle(); String songArtist(); Bitmap songArt(); boolean playing();
        /** 0 = previous, 1 = play / pause, 2 = next. */
        void media(int which);
        long position(); long duration();
        float volume(); void setVolume(float f); void volumeDone();
        void seek(float f);
    }
    static Data data;

    // ------------------------------------------------------------ options

    static final class Opt {
        final String key, label;
        final String[] values;
        final int def;
        Opt(String k, String l, int d, String... v) { key = k; label = l; def = d; values = v; }
    }

    static final String[] COLOR_NAMES = {"Red", "Orange", "Yellow", "Green", "Mint", "Blue", "Purple", "Pink", "White"};
    static final int[] COLORS = {0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFF30D158, 0xFF66D4CF, 0xFF0A84FF, 0xFFBF5AF2, 0xFFFF375F, 0xFFF2F2F7};
    /** There was a "Minimum" (0.06) below these: head units all but switch their backlight off there, so the screen went black. */
    static final String[] BRIGHT = {"Low", "Medium", "Unchanged"};
    static final float[] BRIGHT_VALUES = {0.12f, 0.35f, -1f};
    /** Blank has nothing to read, so its lowest step may be as dark as it gets (never 0: firmware takes that as "screen off"). */
    private static final float BLANK_LOW = 0.06f;
    static final String[] BLACK_LEVEL_NAMES = {"Barely visible", "Dim", "Soft", "Clear"};
    /** Plain greys only, no colour at all. */
    static final int[] BLACK_LEVELS = {0xFF303033, 0xFF48484C, 0xFF66666B, 0xFF9A9AA0};
    /** No red any more: at night the faces just get dimmer, following Glass Home's Dark mode. */
    static final String[] NIGHT = {"Off", "With Dark mode", "Always"};

    static Opt[] options(int style) {
        Opt bright = new Opt("bright", "Screen brightness", 2, BRIGHT);
        Opt night = new Opt("night", "Dim at night", 1, NIGHT);
        Opt weather = new Opt(WX, "Weather Effects", weatherDefault(style), "Off", "On");
        Opt nav = new Opt(NAV, "Navigation Information", 1, "Off", "On");
        boolean weatherRow = true, navRow = true, nightRow = true;
        List<Opt> list = new ArrayList<>();
        switch (style) {
            case DIGITAL: list.add(new Opt("color", "Colour", 0, COLOR_NAMES)); break;
            case ANALOG: list.add(new Opt("color", "Accent", 1, COLOR_NAMES)); break;
            case FLOAT: list.add(new Opt("color", "Colour", 3, COLOR_NAMES)); break;
            case BLACK:
                list.add(new Opt("level", "Digit brightness", 2, BLACK_LEVEL_NAMES));
                list.add(new Opt("date", "Date", 0, "On", "Off"));
                list.add(new Opt("size", "Size", 1, "Small", "Medium", "Large"));
                nightRow = false;
                bright = new Opt("bright", "Screen brightness", 0, BRIGHT);
                break;
            case MUSIC:
            case LOCK_ART: bright = new Opt("bright", "Screen brightness", 0, BRIGHT); break;
            case LOCK:
                night = new Opt("night", "Dim at night", 0, NIGHT);
                bright = new Opt("bright", "Screen brightness", 0, BRIGHT);
                break;
            case BLANK: nightRow = false; weatherRow = false; navRow = false; bright = new Opt("bright", "Screen brightness", 0, BRIGHT); break;
            // dark like the black lock screen, screen dimmed ("Low") but the words easy to read
            case LYRICS:
                list.add(new Opt("script", "Lyrics in", 0, Lyrics.SCRIPT_NAMES));
                night = new Opt("night", "Dim at night", 0, NIGHT);
                bright = new Opt("bright", "Screen brightness", 0, BRIGHT);
                break;
            // the two weather faces: the real weather as a scene (see SaverWeather), night dim and a dim starting brightness
            case RAIN:
            case SNOW:
                night = new Opt("night", "Dim at night", 0, NIGHT);
                bright = new Opt("bright", "Screen brightness", 0, BRIGHT);
                break;
        }
        if (weatherRow) list.add(weather);
        if (navRow) list.add(nav);
        if (nightRow) list.add(night);
        list.add(bright);
        return list.toArray(new Opt[0]);
    }

    private static SharedPreferences prefs;

    static void init(Context c) {
        if (prefs != null) return;
        prefs = c.getApplicationContext().getSharedPreferences("standby2", Context.MODE_PRIVATE);
        if (prefs.getBoolean("noMinimum", false)) return;              // once: choices saved while "Minimum" still came first
        SharedPreferences.Editor e = prefs.edit().putBoolean("noMinimum", true);
        for (int st = 0; st < COUNT; st++) {
            String k = pref(st, "bright");
            if (prefs.contains(k)) e.putInt(k, Math.max(0, Math.min(BRIGHT.length - 1, prefs.getInt(k, 1) - 1)));
        }
        e.apply();
    }

    static int defaultStyle() { int s = prefs.getInt("default", DIGITAL); return s >= 0 && s < COUNT ? s : DIGITAL; }
    static void setDefault(int s) { prefs.edit().putInt("default", s).apply(); }
    /** Screen Saver lock: kept across faces, rotation and restarts until unlocked on the screen itself. */
    static boolean locked() { return prefs.getBoolean("locked", false); }
    static void setLocked(boolean l) { prefs.edit().putBoolean("locked", l).apply(); }
    static int lastClock() { int s = prefs.getInt("clock", DIGITAL); return isClock(s) ? s : DIGITAL; }
    static void setLastClock(int s) { if (isClock(s)) prefs.edit().putInt("clock", s).apply(); }
    static int widget(int side) { return prefs.getInt("w" + side, 0); }
    static void setWidget(int side, int v) { prefs.edit().putInt("w" + side, v).apply(); }

    /** Black's first version saved too-dark choices; its settings start fresh under new names. */
    private static String pref(int style, String key) {
        return style == BLACK ? style + ".v3." + key : style == LOCK ? style + ".v2." + key : style + "." + key;
    }

    static int get(int style, String key) {
        if (NAV.equals(key)) return navOn(style) ? 1 : 0;
        for (Opt o : options(style)) if (o.key.equals(key)) return prefs.getInt(pref(style, key), o.def);
        return 0;
    }

    static void cycle(int style, Opt o) {
        if (NAV.equals(o.key)) { setNav(!navOn(style)); return; }
        prefs.edit().putInt(pref(style, o.key), (get(style, o.key) + 1) % o.values.length).apply();
    }

    static void set(int style, String key, int v) {
        if (NAV.equals(key)) { setNav(v != 0); return; }
        prefs.edit().putInt(pref(style, key), v).apply();
    }

    /**
     * The Screen Saver's order for swiping down (next) and up (previous): the clocks first, then the rest, and last
     * Blank: a completely black screen with nothing on it at all (no name, no dots, no hints).
     */
    static final int[] ORDER = {DIGITAL, ANALOG, WORLD, SOLAR, FLOAT, BLACK, LYRICS, RAIN, SNOW, MUSIC, LOCK, LOCK_ART, PHOTOS, WIDGETS, BLANK};

    static int orderIndex(int style) { for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == style) return i; return -1; }

    /** What swiping left / right changes on this face (its colour, digit brightness, lyrics script), or null. */
    static Opt variation(int style) {
        // the weather faces have no manual controls: their intensity follows the real weather automatically
        if (isWeather(style)) return null;
        for (Opt o : options(style)) if ("color".equals(o.key) || "level".equals(o.key) || "script".equals(o.key)) return o;
        return null;
    }

    static float brightness(int style) {
        int b = get(style, "bright");
        return style == BLANK && b == 0 ? BLANK_LOW : BRIGHT_VALUES[b];
    }

    static boolean night(int style) {
        int n = get(style, "night");
        if (n == 2) return true;
        if (n == 0) return false;
        return Theme.dark;
    }

    static int accent(int style) { return COLORS[get(style, "color")]; }

    // ------------------------------------------------------------ photos (shared, loaded off the UI thread)

    private static final List<File> photoFiles = new ArrayList<>();
    private static Bitmap photo, photoPrev;
    private static int photoIdx = -1, photoW, photoH;
    private static long photoAt;
    private static boolean loading;

    static File photoDir() { return new File(Environment.getExternalStorageDirectory(), "GlassHome/photos"); }

    private static void scanPhotos() {
        photoFiles.clear();
        File[] list = photoDir().listFiles();
        if (list != null) {
            Arrays.sort(list);
            for (File f : list) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")) photoFiles.add(f);
            }
        }
        if (photoFiles.isEmpty()) {
            File g = new File(Environment.getExternalStorageDirectory(), "GlassHome");
            for (String n : new String[]{"wallpaper.jpg", "wallpaper.jpeg", "wallpaper.png", "wallpaper.webp"}) {
                File f = new File(g, n);
                if (f.exists()) { photoFiles.add(f); break; }
            }
        }
    }

    /** Moves to the next photo (dir = +1 / -1); the view is redrawn when it has loaded. */
    static void nextPhoto(final View v, final int dir, final int w, final int h) {
        if (loading || w <= 0 || h <= 0) return;
        loading = true;
        new Thread(new Runnable() {
            @Override public void run() {
                if (photoFiles.isEmpty() || photoIdx < 0) scanPhotos();
                Bitmap b = null;
                int idx = photoIdx;
                if (!photoFiles.isEmpty()) {
                    idx = ((photoIdx < 0 ? 0 : photoIdx + dir) % photoFiles.size() + photoFiles.size()) % photoFiles.size();
                    b = decode(photoFiles.get(idx), w, h);
                }
                final Bitmap fb = b;
                final int fi = idx;
                v.post(new Runnable() {
                    @Override public void run() {
                        loading = false;
                        if (fb != null) { photoPrev = photo; photo = fb; photoAt = SystemClock.uptimeMillis(); }
                        photoIdx = Math.max(0, fi);
                        photoW = v.getWidth(); photoH = v.getHeight();
                        v.invalidate();
                    }
                });
            }
        }).start();
    }

    private static Bitmap decode(File f, int w, int h) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap src = BitmapFactory.decodeFile(f.getPath(), o);
            if (src == null) return null;
            float sc = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.translate((w - src.getWidth() * sc) / 2f, (h - src.getHeight() * sc) / 2f);
            c.scale(sc, sc);
            c.drawBitmap(src, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
            src.recycle();
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ world map (land = 1), 96 x 44, latitude 80 to -58

    private static final String[] MAP = {
            "000000000000000000101011111101111111111111000000000111000000000000000000000100000000000000000000",
            "000000000000000001110111111000001111111111000000000000000000000100000000111111000000011100000000",
            "000000000000001111110100110100000111111111000000000000000000001000100011111111111110011100000000",
            "000011111110111110101101010011000011111110000000000001111100000011100111111111111111111111111011",
            "111111111111111111111111100011100011110000010000000111111001111111111111111111111111111111111111",
            "000011111111111111111110000001000001000000000000001110111111111111111111111111111111111111111111",
            "000001100001111111111110000110000000000000000000011110011111111111111111111111111111111110010000",
            "000001000000011111111111100011100000000000000000001100111111111111111111111111111111100000110000",
            "000000000000011111111111110111111000000000000101001111111111111111111111111111111111110000100000",
            "000000000000001111111111111111000000000000000000111111111111111111111111111111111111100001000000",
            "000000000000000111111111111111100000000000000001111111111111111111111111111111111111100000000000",
            "000000000000000111111111111110100000000000000000110011110011111111111111111111111111001000000000",
            "000000000000000111111111111110000000000000000011001011001111111111111111111111111110010000000000",
            "000000000000000111111111111100000000000000000011000100111111111111111111111111110000010000000000",
            "000000000000000011111111111000000000000000000011111000000011111111111111111111110011100000000000",
            "000000000000000000111111110000000000000000000111111101100111111111111111111111110000000000000000",
            "000000000000000000111100000000000000000000000111111111111111101111111111111111110010000000000000",
            "000000000000000000011100000000000000000000001111111111111011100010111111111111111000000000000000",
            "000001000000000000001100010000000000000000011111111111111111111100111110011111000000000000000000",
            "000000000000000000001100100011000000000000001111111111111101111000011110011100001000000000000000",
            "000000000000000000000001010000000000000000001111111111111111110000001000001110000000000000000000",
            "000000000000000000000000010000000000000000001111111111111111001000001000001110000000000000000000",
            "000000000000000000000000000011110000000000001111111111111111110000001100000000000100000000000000",
            "000000000000000000000000000111111000000000000111111111111111100000000100000000000100000000000000",
            "000000000000000000000000000111111100000000000000000111111111000000000000001100100000000000000000",
            "000000000000000000000000000111111100000000000000001111111110000000000000000101100000000000000000",
            "000000000000000000000000000111111111100000000000000111111110000000000000000100101011110000000000",
            "000000000000000000000000001111111111111000000000000111111110000000000000000010000000011001000000",
            "000000000000000000000000000111111111111000000000000011111110000000000000000000000000000100000000",
            "000000000000000000000000000011111111110000000000000011111110000000000000000000000001000000000000",
            "000000000000000000000000000011111111110000000000000111111110100000000000000000000111001000000000",
            "000000000000000000000000000001111111100000000000000111111100100000000000000000001111111000000000",
            "000000000000000000000000000001111111100000000000000011111000100000000000000000011111111100000000",
            "000000000000000000000000000001111110000000000000000011111000100000000000000000111111111110000000",
            "000000000000000000000000000001111110000000000000000011111000000000000000000000111111111110000000",
            "000000000000000000000000000001111100000000000000000001110000000000000000000000011111111110000000",
            "000000000000000000000000000001110100000000000000000000000000000000000000000000010000011100000000",
            "000000000000000000000000000011111000000000000000000000000000000000000000000000000000011100000001",
            "000000000000000000000000000011100000000000000000000000000000000000000000000000000000000000000000",
            "000000000000000000000000000001100000000000000000000000000000000000000000000000000000000000000100",
            "000000000000000000000000000011000000000000000000000000000000000000000000000000000000000000000000",
            "000000000000000000000000000011000000000000000000000000000000000000000000000000000000000000000000",
            "000000000000000000000000000001000000000000000000000000000000000000000000000000000000000000000000",
            "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000"
    };

    // ------------------------------------------------------------ the view

    /** One cached LinearGradient, rebuilt only when its geometry or colours actually change (no per-frame garbage). */
    private static final class GradCache {
        private float x0, y0, x1, y1;
        private int c0, c1;
        private LinearGradient g;
        LinearGradient get(float x0, float y0, float x1, float y1, int c0, int c1) {
            if (g == null || x0 != this.x0 || y0 != this.y0 || x1 != this.x1 || y1 != this.y1 || c0 != this.c0 || c1 != this.c1) {
                this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.c0 = c0; this.c1 = c1;
                g = new LinearGradient(x0, y0, x1, y1, c0, c1, Shader.TileMode.CLAMP);
            }
            return g;
        }
    }

    private static final class RadialCache {
        private float cx, cy, r;
        private int c0, c1;
        private RadialGradient g;
        RadialGradient get(float cx, float cy, float r, int c0, int c1) {
            if (g == null || cx != this.cx || cy != this.cy || r != this.r || c0 != this.c0 || c1 != this.c1) {
                this.cx = cx; this.cy = cy; this.r = r; this.c0 = c0; this.c1 = c1;
                g = new RadialGradient(cx, cy, r, c0, c1, Shader.TileMode.CLAMP);
            }
            return g;
        }
    }

    private static final String[] DIGIT = {"0", "1", "2", "3", "4", "5", "6", "7", "8", "9"};

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    private static float smooth(float t) { t = clamp01(t); return t * t * (3f - 2f * t); }
    private static float easeOut(float t) { t = clamp01(t); float r = 1f - t; return 1f - r * r * r; }
    private static int alpha(int color, float f) {
        int a = Math.round(((color >>> 24) & 255) * clamp01(f));
        return (a << 24) | (color & 0x00FFFFFF);
    }
    private static int mixColor(int a, int b, float t) {
        t = clamp01(t);
        int aa = Math.round(mix((a >>> 24) & 255, (b >>> 24) & 255, t));
        int rr = Math.round(mix((a >> 16) & 255, (b >> 16) & 255, t));
        int gg = Math.round(mix((a >> 8) & 255, (b >> 8) & 255, t));
        int bb = Math.round(mix(a & 255, b & 255, t));
        return (aa << 24) | (rr << 16) | (gg << 8) | bb;
    }

    static final class ClockView extends View {
        int style;
        /** Weather faces: once the live GL scene has drawn its first frame, its painted stand-in steps aside. */
        private boolean sceneLive;
        /** Shared lightning of the running Screen Saver; null in previews. */
        private LiveWeather.Bolt bolt;
        // weather capsule state: cross-fades smoothly whenever the code, temperature or glyph changes
        private int wxCode = -1, wxPrevCode = -1, wxGlyph = Glyphs.SUN, wxPrevGlyph = Glyphs.SUN;
        private String wxTemp = "", wxPrevTemp = "", wxLabel = "", wxPrevLabel = "";
        private boolean wxKnown;
        private long wxAnimAt = -10000;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint redLayer = new Paint();
        private final boolean is24;
        private final Calendar cal = Calendar.getInstance();
        private final Date clockNow = new Date();
        private final Rect tmpRect = new Rect();
        private final RectF tmp = new RectF(), barFill = new RectF();
        /** Screensaver navigation card: placement and inner icon / arrow boxes, reused every frame. */
        private final RectF navCard = new RectF(), navIcon = new RectF(), navArrowBox = new RectF();
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        /** Small vertical page dots (iOS shows them while you flip faces / widgets): which, how many, until when. */
        private int dotsSide = -1, dotsIdx, dotsCount;
        private long dotsUntil;
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                syncWeatherAnim();
                if (!isShown() || style == BLANK) { postDelayed(this, 1000); return; }
                invalidate();
                if (navShowing()) { removeCallbacks(navTick); post(navTick); }
                long nowMs = SystemClock.uptimeMillis();
                boolean anim = wxAnimAt >= 0 && nowMs - wxAnimAt < 480L;
                boolean storm = wxLightning();
                boolean sweep = (style == ANALOG && get(ANALOG, "sec") == 0) || style == WIDGETS;
                // moving faces at 60 fps (next screen refresh); still clocks only once a second
                long d;
                if (storm || anim) d = 33;                                    // lightning / weather text transition at 30 fps
                else if (sweep || style == FLOAT || style == LYRICS) d = 16;
                else if (style == MUSIC) d = 33;
                else if (style == PHOTOS && photo != null) d = 50;           // slow Ken Burns pan / zoom at 20 fps
                else d = 1000 - System.currentTimeMillis() % 1000 + 5;
                if (style == PHOTOS && SystemClock.uptimeMillis() - photoAt > 20000) nextPhoto(ClockView.this, 1, getWidth(), getHeight());
                postDelayed(this, d);
            }
        };

        /** Only the navigation card, each time its distance reads differently; the face itself keeps its own pace. */
        private final Runnable navTick = new Runnable() {
            @Override public void run() {
                removeCallbacks(this);
                if (!isShown() || !navShowing()) return;
                invalidate((int) navCard.left, (int) navCard.top, (int) navCard.right + 1, (int) navCard.bottom + 1);
                postDelayed(this, NavHub.nextChange());
            }
        };

        // cached gradients / radials for the moving faces (built lazily, never per frame)
        private final GradCache gLyricsTime = new GradCache(), gLockTimeArt = new GradCache(), gLockTimeBlk = new GradCache(),
                gMiniCard = new GradCache(), gMiniSheen = new GradCache(), gArtSheen = new GradCache(),
                gLockCardBlk = new GradCache(), gLockCardBlkSheen = new GradCache(), gLockCardArt = new GradCache(),
                gMusicTime = new GradCache(), gMusicScrim = new GradCache(), gMusicArtSheen = new GradCache(),
                gBlackTime = new GradCache(), gWorldTime = new GradCache(), gSolarTime = new GradCache(),
                gPhotoTop = new GradCache(), gPhotoBottom = new GradCache(), gPhotoTime = new GradCache(),
                gPhotoEmpty = new GradCache(), 
                gCardSq = new GradCache(), gCardWide = new GradCache(), gCardSqSheen = new GradCache(), gCardWideSheen = new GradCache(),
                gCalToday = new GradCache(), gWxScrim = new GradCache();
        private final RadialCache rAnalogBg = new RadialCache(), rAnalogDial = new RadialCache(),
                rMusicGlow = new RadialCache(),
                rWidgetBg = new RadialCache(), rWidgetDial = new RadialCache(), rTodayGlow = new RadialCache();
        private long timeKey = Long.MIN_VALUE;
        private String timeText = "";
        private long floatKey = Long.MIN_VALUE;
        private String floatDigits = "", floatHh = "";
        private long dateKey = Long.MIN_VALUE;
        private String dEee = "", dEeeUp = "", dNum = "", dEEEEdMMMM = "", dEEEd = "", dEEEdMMM = "", dMonthUp = "";

        ClockView(Context c, int style) {
            super(c);
            this.style = style;
            is24 = android.text.format.DateFormat.is24HourFormat(c);
            ColorMatrix m = new ColorMatrix();
            m.setScale(0.55f, 0.55f, 0.55f, 1f);              // same colours, just darker (no red)
            redLayer.setColorFilter(new ColorMatrixColorFilter(m));
        }

        void setStyle(int s) { style = s; if (s == PHOTOS) ensurePhoto(); invalidate(); }

        /** Live GL scene ready (or gone): stop / resume painting the static stand-in behind the weather faces. */
        void setSceneLive(boolean live) { if (sceneLive != live) { sceneLive = live; invalidate(); } }
        boolean sceneLive() { return sceneLive; }

        /** Shared lightning for this face, from the running Screen Saver. */
        void setBolt(LiveWeather.Bolt b) { bolt = b; }

        /** True when this face shows rain with a real thunderstorm behind it. */
        private boolean wxLightning() {
            return bolt != null && !sceneLive && effect(style) == WX_RAIN && WeatherNow.current().storm();
        }

        /** The weather changed: bring the glass capsule / widget text in with a gentle cross-fade. */
        void weatherChanged() {
            syncWeatherAnim();
            invalidate();
            if (isAttachedToWindow()) { removeCallbacks(tick); post(tick); }
        }

        /** Keeps the capsule's previous and current weather text ready for the transition (no allocation per frame). */
        private void syncWeatherAnim() {
            WeatherNow.State ws = WeatherNow.current();
            String temp = data == null ? "" : data.temp();
            if (temp == null) temp = "";
            int glyph = data == null ? Glyphs.CLOUD : data.weatherGlyph();
            String label = ws.known ? WeatherNow.label(ws.code) : "";            // no reading yet: no condition is claimed
            if (wxKnown && ws.code == wxCode && glyph == wxGlyph && temp.equals(wxTemp) && label.equals(wxLabel)) return;
            boolean first = !wxKnown;
            wxPrevTemp = wxTemp; wxPrevLabel = wxLabel; wxPrevGlyph = wxGlyph;
            wxTemp = temp; wxLabel = label; wxGlyph = glyph; wxCode = ws.code; wxKnown = true;
            wxAnimAt = first ? SystemClock.uptimeMillis() - 5000L : SystemClock.uptimeMillis();
        }

        /** 0..1 ease of the weather text transition (1 = settled). */
        private float wxAnim(long now) {
            if (wxAnimAt < 0) return 1f;
            float t = (now - wxAnimAt) / 460f;
            return t >= 1f ? 1f : t <= 0f ? 0f : easeOut(t);
        }

        /** Shows page dots for a moment. side: 0 = left card, 1 = right card, 2 = whole screen. */
        void showDots(int side, int idx, int count) {
            dotsSide = side; dotsIdx = idx; dotsCount = count;
            dotsUntil = SystemClock.uptimeMillis() + 1600;
            invalidate();
            postDelayed(new Runnable() { @Override public void run() { invalidate(); } }, 1700);
        }

        private void ensurePhoto() {
            if (getWidth() > 0 && (photo == null || photoW != getWidth())) nextPhoto(this, 0, getWidth(), getHeight());
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (style == PHOTOS) ensurePhoto(); }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(tick); post(tick); if (style == PHOTOS) ensurePhoto(); }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick); removeCallbacks(navTick); }

        private String fmt(String pattern, Date d, TimeZone z) {
            SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.ENGLISH);
            if (z != null) f.setTimeZone(z);
            return f.format(d);
        }

        /** Current minute's time, formatted once (60 fps faces call this every frame). */
        private String time(Date d) {
            long key = d.getTime() / 60000L;
            if (key != timeKey) { timeKey = key; timeText = fmt(is24 ? "H:mm" : "h:mm", d, null); }
            return timeText;
        }

        /** This day's date labels, formatted once. Also leaves the shared Calendar set to now. */
        private void cacheDate(Date now) {
            cal.setTime(now);
            long key = (long) cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR);
            if (key == dateKey) return;
            dateKey = key;
            dEee = fmt("EEE", now, null);
            dEeeUp = dEee.toUpperCase(Locale.ENGLISH);
            dNum = fmt("d", now, null);
            dEEEEdMMMM = fmt("EEEE, d MMMM", now, null);
            dEEEd = fmt("EEE d", now, null);
            dEEEdMMM = fmt("EEE d MMM", now, null).toUpperCase(Locale.ENGLISH);
            dMonthUp = fmt("MMMM", now, null).toUpperCase(Locale.ENGLISH);
        }

        private void reset() {
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setStrokeWidth(0);
            p.setShadowLayer(0, 0, 0, 0);
            p.setTextAlign(Paint.Align.LEFT);
            p.setLetterSpacing(0);
            p.setAlpha(255);
        }

        /** Hairline glass rim around a rounded rect (works with or without a fill shader already set on p). */
        private void rim(Canvas c, RectF r, float rad, int color, float width) {
            reset();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, width));
            p.setColor(color);
            float in = p.getStrokeWidth() / 2f;
            tmp.set(r);
            tmp.inset(in, in);
            c.drawRoundRect(tmp, Math.max(0f, rad - in), Math.max(0f, rad - in), p);
            reset();
        }

        /** Glossy top sheen over a rounded rect, dark or glass: one cached gradient fill. */
        private void sheen(Canvas c, GradCache cache, RectF r, float rad, int top, float portion) {
            reset();
            float hh = r.height() * portion;
            p.setShader(cache.get(0, r.top, 0, r.top + hh, top, top & 0x00FFFFFF));
            c.drawRoundRect(r, rad, rad, p);
            reset();
        }

        /** How round the corners of a song's picture are: a cover's own, or the music icon's. */
        private float coverCorner(Bitmap art, float size, float rad) { return art == null || Icons.isNoteTile(art) ? size * 0.24f : rad; }

        /**
         * The picture of a song. A real cover: cropped to a rounded square, no line around it. Without one, the music icon in
         * its own shape and nothing around it: no second frame, and the light rim drawn into the icon falls outside the shape.
         */
        private void cover(Canvas c, RectF r, float rad, Bitmap art, GradCache sheenCache, int sheenTop) {
            float as = r.width();
            boolean icon = art == null || Icons.isNoteTile(art);
            Bitmap b = art != null ? art : Icons.darkNoteTile(Ui.dp(320));
            float sc = Math.max(as / b.getWidth(), as / b.getHeight()) * (icon ? 1.09f : 1f);
            Matrix mx = new Matrix();
            mx.setScale(sc, sc);
            mx.postTranslate(r.centerX() - b.getWidth() * sc / 2f, r.centerY() - b.getHeight() * sc / 2f);
            BitmapShader sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            sh.setLocalMatrix(mx);
            reset();
            p.setFilterBitmap(true);
            p.setShader(sh);
            if (icon) {
                if (iconPath == null || !iconAt.equals(r)) { iconAt.set(r); iconPath = Icons.squircle(r.left, r.top, as); }
                c.drawPath(iconPath, p);
            } else c.drawRoundRect(r, rad, rad, p);
            reset();
            if (!icon && sheenCache != null) sheen(c, sheenCache, r, rad, sheenTop, 0.5f);      // a soft gloss on top
        }

        private Path iconPath;                       // the icon's shape, kept: this is drawn many times a second
        private final RectF iconAt = new RectF();

        /** Subtle glass backing behind the main play / pause button, like the app's liquid-glass controls. */
        private void playBack(Canvas c, float cx, float cy, float rad) { playBack(c, cx, cy, rad, 0f); }

        /** Same glass backing, lit up while the button is held (k = press strength). */
        private void playBack(Canvas c, float cx, float cy, float rad, float k) {
            reset();
            p.setColor(0x2E000000);
            c.drawCircle(cx, cy, rad, p);
            if (Math.abs(k) > 0.01f) {                       // bright glass tint makes the press obvious on the circle
                p.setColor(alpha(0xFFFFFF, Math.min(0.30f, 0.22f * Math.max(0f, k))));
                c.drawCircle(cx, cy, rad, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, rad * 0.055f));
            float sa = k > 0.01f ? Math.min(0.92f, 0.26f + 0.50f * k) : 0.26f;
            p.setColor(0xFFFFFF | (Math.round(sa * 255f) << 24));
            c.drawCircle(cx, cy, rad, p);
            reset();
        }

        /** SF Rounded look: heavy Inter Display with a round-joined outline that softens every corner. */
        private void rounded(float size) {
            p.setTypeface(Ui.D_BLACK);
            p.setTextSize(size);
            p.setStyle(Paint.Style.FILL_AND_STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(size * 0.045f);
        }

        private final android.graphics.Path textPath = new android.graphics.Path();

        /**
         * Huge digits are drawn as outlines: the unit's graphics chip silently skips text glyphs this big
         * (that is why one digit of the clock went missing).
         */
        private void big(Canvas c, String t, float x, float y) {
            textPath.reset();
            p.getTextPath(t, 0, t.length(), x, y, textPath);
            c.drawPath(textPath, p);
        }

        private void fitWidth(String t, float maxW) {
            float w = p.measureText(t);
            if (w > maxW) p.setTextSize(p.getTextSize() * maxW / w);
        }

        private void center(Canvas c, String t, float cx, float cy) {
            p.getFontMetrics(fm);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(t, cx, cy - (fm.ascent + fm.descent) / 2f, p);
            p.setTextAlign(Paint.Align.LEFT);
        }

        /** Height of digits (cap height) for the current paint. */
        private float capH() {
            p.getTextBounds("0", 0, 1, tmpRect);
            return tmpRect.height();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            Date now = clockNow;
            now.setTime(System.currentTimeMillis());
            cacheDate(now);
            syncWeatherAnim();
            boolean red = night(style);
            if (red) c.saveLayer(0, 0, w, h, redLayer);
            reset();
            boolean weather = isWeather(style);
            boolean lightning = wxLightning() && !sceneLive;           // the live scene has its own
            if (sceneLive) {
                // the living sky stands behind the window: only the face itself is drawn
            } else if (!weather) {
                p.setColor(0xFF000000);
                c.drawRect(0, 0, w, h, p);
            } else {
                // the home screen's wallpaper, until the live weather over it is on screen (and always if the GPU can't run it);
                // then this view draws only the clock and its soft dark legibility scrims
                p.setColor(0xFF000000);
                c.drawRect(0, 0, w, h, p);
                Bitmap art = wallpaper;
                if (art != null && !art.isRecycled()) {
                    reset();
                    p.setFilterBitmap(true);
                    float sc = Math.max(w / art.getWidth(), h / art.getHeight());
                    float dw = art.getWidth() * sc, dh = art.getHeight() * sc;
                    tmp.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
                    c.drawBitmap(art, null, tmp, p);
                    p.setFilterBitmap(false);
                }
            }
            // lightning sits over the sky (and the live wet-glass scene) but under the weather face's clock scrims
            if (weather && lightning) drawBolt(c, w, h);
            switch (style) {
                case WIDGETS: widgets(c, w, h, now); break;
                case PHOTOS: photos(c, w, h, now); break;
                case DIGITAL: digital(c, w, h, now); break;
                case ANALOG: analogFace(c, w, h, now); break;
                case WORLD: world(c, w, h, now); break;
                case SOLAR: solar(c, w, h, now); break;
                case FLOAT:
                    // these digits fill the screen: while Maps guides they stand a little smaller, below the card
                    if (navShowing()) { c.save(); c.scale(0.87f, 0.87f, w / 2f, h * 0.985f); floatFace(c, w, h, now); c.restore(); }
                    else floatFace(c, w, h, now);
                    break;
                case BLACK: blackFace(c, w, h, now); break;
                case MUSIC: musicFace(c, w, h, now); break;
                case LOCK: lockFace(c, w, h, now, false); break;
                case LOCK_ART: lockFace(c, w, h, now, true); break;
                case BLANK: break;                                   // nothing at all: a plain black screen
                case LYRICS: lyricsFace(c, w, h, now); break;
                case RAIN: weatherFace(c, w, h, now, false); break;
                case SNOW: weatherFace(c, w, h, now, true); break;
            }
            if (!weather && lightning) drawBolt(c, w, h);
            if (navShowing()) drawNavWidget(c, w, h);
            dots(c, w, h);
            if (red) c.restore();
            if (pressIdx >= 0 || releaseIdx >= 0) postInvalidateOnAnimation();
        }

        // ---------------------------------------------------- navigation card

        /** Google Maps is guiding and "Navigation Information" is on. Same source as Home and the Navigation page. */
        private boolean navShowing() { return NavHub.current != null && navOn(style); }

        /** Always on the right, like Home. Each face gives it a free spot, clear of the clock, the date and the lock button. */
        private void placeNav(float w, float h) {
            float cw = Math.min(w * 0.39f, h * 0.70f), ch = h * 0.16f;
            float right = w * 0.97f, top = h * 0.105f;                              // under the lock button
            switch (style) {
                case WIDGETS: case FLOAT: case BLACK: case MUSIC: right = w * 0.905f; top = h * 0.022f; break;   // beside it
                case SOLAR: cw = Math.min(w * 0.36f, h * 0.65f); break;
                case PHOTOS: right = w * 0.955f; top = h * 0.40f; break;              // under the time
                case ANALOG: cw = w * 0.297f; right = w * 0.985f; top = h * 0.978f - ch; break;   // beside the dial's foot
                case LOCK: case LOCK_ART: cw = w * 0.297f; right = w * 0.985f; break;
                case WORLD: cw = Math.min(w * 0.36f, h * 0.65f); right = w * 0.955f; top = h * 0.665f; break;     // over the date
                case LYRICS: cw = w * 0.3125f; right = w * 0.95f; break;                // over the small player
                default: break;
            }
            navCard.set(right - cw, top, right, top + ch);
        }

        /** The next turn on dark glass: Maps' own arrow, the distance counting down, the road, and what is left of the trip. */
        private void drawNavWidget(Canvas c, float w, float h) {
            NavHub.Info i = NavHub.current;
            if (i == null) return;
            placeNav(w, h);
            RectF r = navCard;
            float cw = r.width(), ch = r.height(), rad = ch * 0.30f;
            reset();
            p.setColor(0x3D000000);                                               // soft foot under the glass
            tmp.set(r.left, r.top + ch * 0.055f, r.right, r.bottom + ch * 0.055f);
            c.drawRoundRect(tmp, rad, rad, p);
            p.setColor(0xCC1A1A1F);
            c.drawRoundRect(r, rad, rad, p);
            rim(c, r, rad, 0x3DFFFFFF, h * 0.0018f);

            float pad = ch * 0.14f, tile = ch - 2 * pad;
            navIcon.set(r.left + pad, r.top + pad, r.left + pad + tile, r.bottom - pad);
            reset();
            p.setColor(0xFF1E8E3E);                                               // the green of Home's navigation card
            c.drawRoundRect(navIcon, tile * 0.27f, tile * 0.27f, p);
            float in = tile * 0.14f;
            navArrowBox.set(navIcon.left + in, navIcon.top + in, navIcon.right - in, navIcon.bottom - in);
            Bitmap arrow = i.arrow;
            if (arrow != null && !arrow.isRecycled()) {
                float sc = Math.min(navArrowBox.width() / arrow.getWidth(), navArrowBox.height() / arrow.getHeight());
                float aw = arrow.getWidth() * sc / 2f, ah = arrow.getHeight() * sc / 2f;
                tmp.set(navArrowBox.centerX() - aw, navArrowBox.centerY() - ah, navArrowBox.centerX() + aw, navArrowBox.centerY() + ah);
                reset();
                p.setFilterBitmap(true);
                c.drawBitmap(arrow, null, tmp, p);
                p.setFilterBitmap(false);
            } else Glyphs.draw(c, Glyphs.NAV, navArrowBox.left, navArrowBox.top, navArrowBox.width(), 0xFFFFFFFF);

            float x = navIcon.right + ch * 0.13f, max = r.right - pad - x;
            boolean trip = i.eta != null && !i.eta.isEmpty();
            float down = trip ? 0f : ch * 0.09f;                                   // two lines stand in the middle
            navLine(c, NavHub.liveDistance(), Ui.D_SEMI, ch * 0.36f, 0xFFFFFFFF, x, r.top + ch * 0.405f + down, max);
            navLine(c, i.road, Ui.SEMI, ch * 0.215f, 0xF2FFFFFF, x, r.top + ch * 0.645f + down, max);
            String eta = i.eta;
            if (trip && cw < h * 0.6f) eta = eta.replace(" ETA", "");                // the narrow card: the clock time says it
            if (trip) navLine(c, eta, Ui.MED, ch * 0.170f, 0xB8FFFFFF, x, r.top + ch * 0.855f, max);
            reset();
        }

        private void navLine(Canvas c, String t, android.graphics.Typeface face, float size, int color, float x, float y, float max) {
            if (t == null || t.isEmpty()) return;
            reset();
            p.setTypeface(face);
            p.setTextSize(size);
            float wide = p.measureText(t);
            if (wide > max) p.setTextSize(size * Math.max(0.84f, max / wide));      // a little smaller first, only then cut
            p.setColor(color);
            c.drawText(ellipsize(t, max), x, y, p);
        }

        // ---------------------------------------------------- small shared bits

        /** "Mon 23" + weather, the line iOS puts above the big clock. */
        private void infoLine(Canvas c, float x, float y, float size, int color, Date now) {
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(size);
            p.setColor(color);
            String d = dEEEd;
            c.drawText(d, x, y, p);
            String t = data == null ? "" : data.temp();
            if (t != null && !t.isEmpty()) {
                float gx = x + p.measureText(d) + size * 0.6f, g = size * 1.15f;
                Glyphs.draw(c, data.weatherGlyph(), gx, y - size * 0.95f, g, color);
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(size);
                p.setColor(color);
                c.drawText(t, gx + g + size * 0.25f, y, p);
            }
        }

        /** Storm lightning from the shared bolt: sky glow, cloud halo and the fork, upper ~60% of the scene. */
        private void drawBolt(Canvas c, float w, float h) {
            if (bolt != null) bolt.draw(c, 0, 0, w, h * 0.60f);
        }

        private void dots(Canvas c, float w, float h) {
            if (dotsSide < 0 || SystemClock.uptimeMillis() > dotsUntil || dotsCount < 2) return;
            reset();
            float r = h * 0.007f, gap = h * 0.03f, x;
            if (dotsSide == 0) x = w * 0.015f; else x = w * 0.985f;
            float y0 = h / 2f - gap * (dotsCount - 1) / 2f;
            for (int i = 0; i < dotsCount; i++) {
                p.setColor(i == dotsIdx ? 0xFFFFFFFF : 0x59FFFFFF);
                c.drawCircle(x, y0 + i * gap, r, p);
            }
        }

        // ---------------------------------------------------- Weather (rain / snow)

        private float infoLineWidth(float size) {
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(size);
            float tw = p.measureText(dEEEd);
            String t = data == null ? "" : data.temp();
            if (t != null && !t.isEmpty()) tw += size * 0.6f + size * 1.15f + size * 0.25f + p.measureText(t);
            return tw;
        }

        /** A Liquid Glass capsule holding the condition glyph, temperature and a concise text label. */
        private void drawWxCapsule(Canvas c, float w, float h, boolean center, float alpha, float dy,
                                   String temp, String label, int glyph) {
            if (alpha <= 0.004f) return;
            if (temp == null) temp = "";
            if (label == null) label = "";
            String tv = temp.isEmpty() ? "--°" : temp;
            float capH = h * 0.138f;
            float padX = h * 0.050f, gap = h * 0.020f;
            float gSize = h * 0.078f, tSize = h * 0.094f, lSize = h * 0.046f;
            float maxW = w * (center ? 0.76f : 0.74f);
            reset();
            p.setTypeface(Ui.D_MED);
            p.setTextSize(tSize);
            float tw = p.measureText(tv);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(lSize);
            float lw = label.isEmpty() ? 0f : p.measureText(label);
            float inner = gSize + gap + tw + (lw > 0 ? gap * 0.85f + lw : 0f);
            float capW = inner + padX * 2f;
            if (capW > maxW) {                           // long labels shrink to fit, never wrapping or clipping
                float sc = maxW / capW;
                capH *= sc; padX *= sc; gap *= sc; gSize *= sc; tSize *= sc; lSize *= sc;
                reset();
                p.setTypeface(Ui.D_MED);
                p.setTextSize(tSize);
                tw = p.measureText(tv);
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(lSize);
                lw = label.isEmpty() ? 0f : p.measureText(label);
                inner = gSize + gap + tw + (lw > 0 ? gap * 0.85f + lw : 0f);
                capW = inner + padX * 2f;
            }
            float left = center ? (w - capW) / 2f : w * 0.065f;
            float top = h * 0.345f + dy;
            float rad = capH / 2f;
            int a = Math.round(Math.max(0f, Math.min(1f, alpha)) * 255f);
            // soft foot under the glass, translucent fill, a light sheen and a hairline rim: no heavy border
            reset();
            p.setColor(0xFF000000);
            p.setAlpha(Math.round(a * 0.13f));
            tmp.set(left, top + h * 0.007f, left + capW, top + capH + h * 0.007f);
            c.drawRoundRect(tmp, rad, rad, p);
            reset();
            p.setColor(0xFFF4F7FF);
            p.setAlpha(Math.round(a * 0.20f));
            tmp.set(left, top, left + capW, top + capH);
            c.drawRoundRect(tmp, rad, rad, p);
            reset();
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(a * 0.075f));
            tmp.set(left + capH * 0.06f, top + capH * 0.08f, left + capW - capH * 0.06f, top + capH * 0.52f);
            c.drawRoundRect(tmp, rad * 0.8f, rad * 0.8f, p);
            reset();
            p.setStyle(Paint.Style.STROKE);
            float sw = Math.max(1f, h * 0.0022f);
            p.setStrokeWidth(sw);
            p.setColor(0xFFF8FBFF);
            p.setAlpha(Math.round(a * 0.34f));
            float in = sw / 2f;
            tmp.set(left + in, top + in, left + capW - in, top + capH - in);
            c.drawRoundRect(tmp, Math.max(0f, rad - in), Math.max(0f, rad - in), p);
            reset();
            float cx = left + padX;
            float gy = top + (capH - gSize) * 0.5f;
            Glyphs.draw(c, glyph, cx, gy, gSize, alpha(0xFFF4F8FF, alpha));
            cx += gSize + gap;
            reset();
            p.setTypeface(Ui.D_MED);
            p.setTextSize(tSize);
            p.setColor(alpha(0xFFFFFFFF, alpha));
            p.getFontMetrics(fm);
            float baseY = top + capH / 2f - (fm.ascent + fm.descent) / 2f;
            c.drawText(tv, cx, baseY, p);
            cx += tw;
            if (lw > 0) {
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(lSize);
                p.setColor(alpha(0xE6FFFFFF, alpha));
                p.getFontMetrics(fm);
                c.drawText(label, cx + gap * 0.85f, top + capH / 2f - (fm.ascent + fm.descent) / 2f, p);
            }
            reset();
        }

        /**
         * The two weather faces: a calm, cinematic clock laid over the scene. Rain is a big left-aligned time in a
         * bright rounded-free face, warm city bokeh behind; Snow is centred, lighter and icy, over the moonlit drifts.
         * Both draw their own soft scrims and a Liquid Glass weather capsule (glyph, temperature, condition) that
         * cross-fades gently whenever the weather changes.
         */
        private void weatherFace(Canvas c, float w, float h, Date now, boolean snow) {
            String t = time(now);
            reset();
            if (snow) {
                // soft dark veil over the lower half (mountains + snow field) so the centred type reads cleanly
                p.setShader(new LinearGradient(0, h * 0.26f, 0, h,
                        new int[]{0x00040A16, 0x40040A16, 0x8C040A16}, new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                reset();
            } else {
                // night-rain veil: darker towards the bottom-left where the clock sits, clear at the top right
                p.setShader(new LinearGradient(0, h * 0.18f, 0, h,
                        new int[]{0x0002050C, 0x3302050C, 0xA602050C}, new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                reset();
            }
            float x = snow ? w * 0.5f : w * 0.065f;
            // date above the time
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.055f);
            p.setLetterSpacing(0.02f);
            p.setColor(0xCCFFFFFF);
            if (snow) center(c, dEEEd, x, h * 0.548f);
            else c.drawText(dEEEd, x, h * 0.548f, p);
            reset();
            // glass weather capsule: old value rises and fades out while the new one settles in
            long ms = SystemClock.uptimeMillis();
            float f = wxAnim(ms);
            if (f < 1f) {
                drawWxCapsule(c, w, h, snow, 1f - f, -h * 0.016f * f, wxPrevTemp, wxPrevLabel, wxPrevGlyph);
            }
            drawWxCapsule(c, w, h, snow, f, h * 0.016f * (1f - f), wxTemp, wxLabel, wxGlyph);
            // big time
            reset();
            if (snow) {
                p.setTypeface(Ui.D_LIGHT);
                p.setTextSize(h * 0.42f);
                fitWidth(t, w * 0.84f);
                float size = p.getTextSize();
                float tw = p.measureText(t), tx = (w - tw) / 2f, base = h * 0.885f;
                textPath.reset();
                p.getTextPath(t, 0, t.length(), tx, base, textPath);
                p.setStyle(Paint.Style.FILL_AND_STROKE);
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setStrokeWidth(size * 0.085f);
                p.setColor(0x59030A18);
                c.drawPath(textPath, p);
                p.setStyle(Paint.Style.FILL);
                p.setStrokeWidth(0f);
                p.setShader(new LinearGradient(0, base - size * 0.78f, 0, base, 0xFFFFFFFF, 0xFFC4D9FA, Shader.TileMode.CLAMP));
                p.setColor(0xFFFFFFFF);
                c.drawPath(textPath, p);
                reset();
            } else {
                p.setTypeface(Ui.D_SEMI);
                p.setTextSize(h * 0.42f);
                fitWidth(t, w * 0.86f);
                float size = p.getTextSize();
                float base = h * 0.885f;
                textPath.reset();
                p.getTextPath(t, 0, t.length(), x, base, textPath);
                p.setStyle(Paint.Style.FILL_AND_STROKE);
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setStrokeWidth(size * 0.095f);
                p.setColor(0x66010710);
                c.drawPath(textPath, p);
                p.setStyle(Paint.Style.FILL);
                p.setStrokeWidth(0f);
                p.setShader(new LinearGradient(0, base - size * 0.78f, 0, base, 0xFFFFFFFF, 0xFFCFE4FF, Shader.TileMode.CLAMP));
                p.setColor(0xFFFFFFFF);
                c.drawPath(textPath, p);
                reset();
            }
        }

        // ---------------------------------------------------- Digital

        private void digital(Canvas c, float w, float h, Date now) {
            int col = accent(style);
            String t = time(now);
            rounded(h * 0.80f);
            fitWidth(t, w * 0.92f);
            float size = p.getTextSize();
            float cap = capH();
            float base = h * 0.90f, top = base - cap;
            float tw = p.measureText(t), x = (w - tw) / 2f;

            // build the huge digits once; a wide faint stroke behind gives a soft halo without a blur pass
            rounded(h * 0.80f);
            p.setTextSize(size);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), x, base, textPath);
            p.setStyle(Paint.Style.FILL_AND_STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(size * 0.085f);
            p.setColor(alpha(Icons.lighten(col, 0.22f), 0.20f));
            c.drawPath(textPath, p);
            p.setStrokeWidth(size * 0.045f);
            p.setShader(new LinearGradient(0, top, 0, base,
                    new int[]{Icons.lighten(col, 0.44f), col, darken(col, 0.10f)}, new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP));
            p.setColor(col);
            c.drawPath(textPath, p);
            reset();

            infoLine(c, x + h * 0.01f, Math.max(h * 0.12f, top - h * 0.05f), h * 0.068f, (col & 0x00FFFFFF) | 0xE6000000, now);
        }

        // ---------------------------------------------------- Analog

        private void analogFace(Canvas c, float w, float h, Date now) {
            int col = accent(style);
            float cx = w / 2f, cy = h / 2f, r = h * 0.47f;

            // soft accent halo and a barely-there dial bowl give the face depth on the black
            reset();
            p.setShader(rAnalogBg.get(cx, cy, r * 1.65f, alpha(col, 0.17f), 0x00000000));
            c.drawRect(0, 0, w, h, p);
            reset();
            p.setShader(rAnalogDial.get(cx, cy, r * 1.02f, 0xFF111114, 0xFF030304));
            c.drawCircle(cx, cy, r * 1.02f, p);
            reset();

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(r * 0.0045f);
            p.setColor(0x1FFFFFFF);
            c.drawCircle(cx, cy, r * 1.005f, p);
            for (int i = 0; i < 60; i++) {
                if (i % 5 == 0) continue;
                double a = Math.PI * 2 * i / 60;
                p.setColor(0x47FFFFFF);
                p.setStrokeWidth(r * 0.010f);
                c.drawLine(cx + (float) Math.sin(a) * r * 0.925f, cy - (float) Math.cos(a) * r * 0.925f,
                        cx + (float) Math.sin(a) * r * 0.970f, cy - (float) Math.cos(a) * r * 0.970f, p);
            }
            for (int i = 0; i < 12; i++) {                       // hour marks: clearer, so the dial reads at a glance
                double a = Math.PI * 2 * i / 12;
                p.setColor(0xD9FFFFFF);
                p.setStrokeWidth(r * 0.019f);
                c.drawLine(cx + (float) Math.sin(a) * r * 0.895f, cy - (float) Math.cos(a) * r * 0.895f,
                        cx + (float) Math.sin(a) * r * 0.972f, cy - (float) Math.cos(a) * r * 0.972f, p);
            }
            reset();
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(r * 0.195f);
            p.setColor(0xFFFFFFFF);
            for (int i = 1; i <= 12; i++) {
                double a = Math.PI * 2 * i / 12;
                center(c, String.valueOf(i), cx + (float) Math.sin(a) * r * 0.775f, cy - (float) Math.cos(a) * r * 0.775f);
            }
            // seconds with their fraction: the second hand sweeps smoothly like the iPhone, no tick
            float s = cal.get(Calendar.SECOND) + cal.get(Calendar.MILLISECOND) / 1000f, m = cal.get(Calendar.MINUTE) + s / 60f, hr = cal.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, hr / 12f, r * 0.50f, r * 0.055f, 0xFFFFFFFF, true);
            hand(c, cx, cy, m / 60f, r * 0.80f, r * 0.04f, 0xFFFFFFFF, true);
            hand(c, cx, cy, s / 60f, r * 0.88f, r * 0.014f, col, false);
            // glowing tip of the second hand
            double sa = Math.PI * 2 * (s / 60f);
            float tipX = cx + (float) Math.sin(sa) * r * 0.88f, tipY = cy - (float) Math.cos(sa) * r * 0.88f;
            reset();
            p.setColor(alpha(col, 0.16f)); c.drawCircle(tipX, tipY, r * 0.06f, p);
            p.setColor(alpha(col, 0.36f)); c.drawCircle(tipX, tipY, r * 0.034f, p);
            p.setColor(col); c.drawCircle(tipX, tipY, r * 0.018f, p);
            reset();
            p.setColor(0xFFFFFFFF);
            c.drawCircle(cx, cy, r * 0.045f, p);
            p.setColor(col);
            c.drawCircle(cx, cy, r * 0.028f, p);
            p.setColor(0xFF000000);
            c.drawCircle(cx, cy, r * 0.011f, p);
            // date in the corner like iOS
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.06f);
            p.setLetterSpacing(0.12f);
            p.setColor(col);
            c.drawText(dEeeUp, w * 0.05f, h * 0.13f, p);
            reset();
            p.setColor(0xFFFFFFFF);
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(h * 0.11f);
            c.drawText(dNum, w * 0.05f, h * 0.25f, p);
        }

        /** iOS hand: thin stem from the centre, then a thicker rounded blade. */
        private void hand(Canvas c, float cx, float cy, float turn, float len, float width, int color, boolean blade) {
            double a = Math.PI * 2 * turn;
            float sx = (float) Math.sin(a), sy = -(float) Math.cos(a);
            reset();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(color);
            if (blade) {
                p.setStrokeWidth(width * 0.4f);
                c.drawLine(cx, cy, cx + sx * len * 0.2f, cy + sy * len * 0.2f, p);
                p.setStrokeWidth(width);
                c.drawLine(cx + sx * len * 0.2f, cy + sy * len * 0.2f, cx + sx * len, cy + sy * len, p);
            } else {
                p.setStrokeWidth(width);
                c.drawLine(cx - sx * len * 0.18f, cy - sy * len * 0.18f, cx + sx * len, cy + sy * len, p);
            }
        }

        // ---------------------------------------------------- World

        private void world(Canvas c, float w, float h, Date now) {
            RectF m = new RectF(w * 0.03f, h * 0.04f, w * 0.97f, h * 0.68f);
            int cols = MAP[0].length(), rows = MAP.length;
            float cw = m.width() / cols, ch = m.height() / rows, dr = Math.min(cw, ch) * 0.36f;
            // sun position
            Calendar u = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            u.setTime(now);
            float utcH = u.get(Calendar.HOUR_OF_DAY) + u.get(Calendar.MINUTE) / 60f;
            double sunLon = (12 - utcH) * 15, sunLat = 23.44 * Math.sin(2 * Math.PI * (u.get(Calendar.DAY_OF_YEAR) - 81) / 365.0);
            double sLat = Math.toRadians(sunLat), sLon = Math.toRadians(sunLon);
            reset();
            for (int j = 0; j < rows; j++) {
                double lat = Math.toRadians(80 - (j + 0.5) * 138.0 / rows);
                String row = MAP[j];
                for (int i = 0; i < cols; i++) {
                    if (row.charAt(i) != '1') continue;
                    double lon = Math.toRadians(-180 + (i + 0.5) * 360.0 / cols);
                    double cos = Math.sin(lat) * Math.sin(sLat) + Math.cos(lat) * Math.cos(sLat) * Math.cos(lon - sLon);
                    // night -> twilight -> warm terminator -> day, blended softly so the day line looks painted
                    int dotCol;
                    if (cos > 0.16) dotCol = 0xFF9C9CA3;
                    else if (cos > 0.02) dotCol = mixColor(0xFF8C7A69, 0xFF9C9CA3, (float) ((cos - 0.02) / 0.14));
                    else if (cos > -0.16) dotCol = mixColor(0xFF4C4650, 0xFF8C7A69, (float) ((cos + 0.16) / 0.18));
                    else dotCol = mixColor(0xFF303036, 0xFF4C4650, clamp01((float) (cos + 0.32) / 0.16f));
                    p.setColor(dotCol);
                    c.drawCircle(m.left + (i + 0.5f) * cw, m.top + (j + 0.5f) * ch, dr, p);
                }
            }
            // where we are (from the time zone; the car has no fixed home)
            float[] ll = here();
            float px = m.left + (ll[1] + 180f) / 360f * m.width(), py = m.top + (80f - ll[0]) / 138f * m.height();
            reset();
            p.setShader(new RadialGradient(px, py, dr * 8f, 0x80FF9F0A, 0x00FF9F0A, Shader.TileMode.CLAMP));
            c.drawCircle(px, py, dr * 8f, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dr * 0.5f);
            p.setColor(0x80FF9F0A);
            c.drawCircle(px, py, dr * 2.7f, p);
            reset();
            p.setColor(0xFFFF9F0A);
            c.drawCircle(px, py, dr * 1.8f, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(px, py, dr * 0.8f, p);
            // big time bottom-left, place above it
            reset();
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(h * 0.30f);
            p.setColor(0xFFFFFFFF);
            float cap = capH(), base = h * 0.95f;
            p.setShader(gWorldTime.get(0, base - cap, 0, base, 0xFFFFFFFF, 0xCCFFFFFF));
            big(c, time(now), w * 0.045f, base);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.055f);
            p.setLetterSpacing(0.03f);
            p.setColor(0xFFFF9F0A);
            String place = data == null ? "" : data.place();
            if (place == null || place.isEmpty()) {
                String id = TimeZone.getDefault().getID();
                place = id.contains("/") ? id.substring(id.lastIndexOf('/') + 1).replace('_', ' ') : "Local";
                if ("Calcutta".equals(place) || "Kolkata".equals(place)) place = "India";
            }
            c.drawText(place, w * 0.05f, base - h * 0.245f, p);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.055f);
            p.setColor(0x99FFFFFF);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(dEEEEdMMMM, w * 0.955f, base - h * 0.02f, p);
            p.setTextAlign(Paint.Align.LEFT);
        }

        private float[] here() {
            String id = TimeZone.getDefault().getID();
            if (id.equals("Asia/Kolkata") || id.equals("Asia/Calcutta")) return new float[]{23f, 78f};
            float lon = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3600000f * 15f;
            return new float[]{25f, Math.max(-179, Math.min(179, lon))};
        }

        // ---------------------------------------------------- Solar

        private void solar(Canvas c, float w, float h, Date now) {
            float hr = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f + cal.get(Calendar.SECOND) / 3600f;
            // dawn / dusk blend across an hour so the sky changes colour gently, never with a jump
            float dayF;
            if (hr < 5.5f || hr >= 19f) dayF = 0f;
            else if (hr < 6.5f) dayF = smooth(hr - 5.5f);
            else if (hr < 18f) dayF = 1f;
            else dayF = 1f - smooth(hr - 18f);
            float f = clamp01((hr - 6f) / 12.5f);
            float sxDay = w * (0.12f + 0.76f * f);
            float sx = w * 0.5f + (sxDay - w * 0.5f) * dayF;
            float lift = (float) Math.sin(Math.PI * f) * dayF;
            float sy = h * (1.02f - 0.25f * lift), rad = h * 0.95f;

            int[] dayC = {0xFFFFF6DC, 0xFFFFD66B, 0xFFFF9F0A, 0x99FF453A, 0x00FF453A};
            int[] nightC = {0xFFC7C5FF, 0xFF7C79F5, 0xCC3A2F9E, 0x661C1640, 0x001C1640};
            int[] cols = new int[5];
            for (int i = 0; i < 5; i++) cols[i] = mixColor(nightC[i], dayC[i], dayF);

            // deep sky base for depth, then faint stars at night
            reset();
            if (!sceneLive) {
                p.setShader(new LinearGradient(0, 0, 0, h, mixColor(0xFF07081A, 0xFF0A0E20, dayF),
                        mixColor(0xFF17143A, 0xFF2A1418, dayF), Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            }
            if (dayF < 0.92f && !sceneLive) {
                reset();
                float sa = 1f - dayF;
                for (int i = 0; i < 34; i++) {
                    float rx = (float) ((Math.sin(i * 12.9898 + 4.1) * 43758.5453) % 1.0);
                    float ry = (float) ((Math.sin(i * 78.233 + 1.7) * 24634.6345) % 1.0);
                    if (rx < 0) rx = -rx;
                    if (ry < 0) ry = -ry;
                    float sz = i % 5 == 0 ? h * 0.0032f : h * 0.0018f;
                    int a = Math.round(sa * (0.25f + 0.55f * (((i * 37) % 10) / 10f)) * 255f);
                    p.setColor((a << 24) | 0xD8E4FF);
                    c.drawCircle(w * (0.04f + rx * 0.92f), h * (0.05f + ry * 0.58f), sz, p);
                }
            }

            // glowing sky around the sun / moon
            reset();
            p.setShader(new RadialGradient(sx, sy, rad, cols, new float[]{0f, 0.12f, 0.32f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);

            // crisp soft orb sitting in the glow
            reset();
            int core = mixColor(0xFFF2F0FF, 0xFFFFFBF0, dayF), mid = mixColor(0xFFB9B6FF, 0xFFFFE08A, dayF);
            float orbR = h * 0.16f;
            p.setShader(new RadialGradient(sx, sy, orbR, new int[]{core, mid, alpha(mid, 0f)}, new float[]{0f, 0.38f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(sx, sy, orbR, p);

            reset();
            p.setTypeface(Ui.D_MED);
            p.setTextSize(h * 0.36f);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(h * 0.03f, 0, 0, 0x40000000);
            float base = h * 0.48f, cap = capH();
            p.setShader(gSolarTime.get(0, base - cap, 0, base, 0xFFFFFFFF, 0xCCFFFFFF));
            big(c, time(now), w * 0.05f, base);
            reset();
            infoLine(c, w * 0.055f, h * 0.13f, h * 0.065f, 0xE6FFFFFF, now);
        }

        // ---------------------------------------------------- Float

        private void floatFace(Canvas c, float w, float h, Date now) {
            int col = accent(style);
            long key = now.getTime() / 60000L;
            if (key != floatKey) {
                floatKey = key;
                String hh = fmt(is24 ? "H" : "h", now, null), mm = fmt("mm", now, null);
                floatHh = hh;
                floatDigits = hh + mm;
            }
            String digits = floatDigits;
            int n = digits.length();
            reset();
            rounded(h * 0.98f);
            float dw = p.measureText("0"), step = dw * 0.70f, total = step * (n - 1) + dw + step * 0.25f;
            if (total > w * 0.96f) { float sc = w * 0.96f / total; p.setTextSize(p.getTextSize() * sc); p.setStrokeWidth(p.getTextSize() * 0.045f); dw *= sc; step *= sc; total *= sc; }
            float cap = capH(), x = (w - total) / 2f, base = (h + cap) / 2f;
            double t = SystemClock.uptimeMillis() / 1000.0;
            int[] shades = {Icons.lighten(col, 0.52f), Icons.lighten(col, 0.22f), col, darken(col, 0.22f)};
            for (int i = 0; i < n; i++) {
                if (i == floatHh.length()) x += step * 0.25f;
                float ph = (float) t * 0.8f + i * 1.28f;
                float bob = (float) (Math.sin(ph) + 0.32 * Math.sin(ph * 0.47f + 1.1f)) * h * 0.0115f;
                float rot = (float) Math.sin(t * 0.52 + i * 2.1) * 3.1f + (float) Math.sin(t * 0.27 + i * 0.9) * 1.1f + (i % 2 == 0 ? -3.6f : 3.6f);
                float sc = 1f + 0.022f * (float) Math.sin(t * 0.63 + i * 1.6);
                float cxd = x + dw / 2f, cyd = base - cap / 2f + bob;
                c.save();
                c.translate(cxd, cyd);
                c.rotate(rot);
                c.scale(sc, sc);
                c.translate(-cxd, -cyd);
                p.setShader(null);
                p.setColor((shades[i % shades.length] & 0x00FFFFFF) | 0xEE000000);
                big(c, DIGIT[digits.charAt(i) - '0'], x, base + bob);
                c.restore();
                x += step;
            }
        }

        // ---------------------------------------------------- Black: pure black, thin grey time, as little light as possible

        private void blackFace(Canvas c, float w, float h, Date now) {
            int grey = BLACK_LEVELS[get(style, "level")];
            float[] sizes = {0.22f, 0.32f, 0.44f};
            // glide a little every minute so the same pixels are never lit for hours (and it never jumps at :00)
            float step = cal.get(Calendar.HOUR_OF_DAY) * 60f + cal.get(Calendar.MINUTE) + cal.get(Calendar.SECOND) / 60f;
            float dx = (float) Math.sin(step * 0.7) * w * 0.06f, dy = (float) Math.cos(step * 0.45) * h * 0.06f;
            reset();
            p.setTypeface(Ui.D_LIGHT);                      // thin strokes vanish on this dim panel; light stays readable
            p.setTextSize(h * sizes[get(style, "size")]);
            p.setColor(grey);
            String t = time(now);
            boolean date = get(style, "date") == 0;
            float cap = capH(), tw = p.measureText(t);
            float base = h / 2f + cap / 2f + dy - (date ? h * 0.03f : 0);
            p.setShader(gBlackTime.get(0, base - cap, 0, base, grey, darken(grey, 0.22f)));
            big(c, t, (w - tw) / 2f + dx, base);
            reset();
            if (date) {
                reset();
                p.setTypeface(Ui.REG);
                p.setTextSize(h * 0.038f);
                p.setColor(grey);
                p.setAlpha(165);
                p.setLetterSpacing(0.16f);
                center(c, dEEEdMMM, w / 2f + dx, base + h * 0.09f);
            }
        }

        // ---------------------------------------------------- Music: pitch black, plain time left, Apple Music style player right

        private final RectF[] hit = {new RectF(), new RectF(), new RectF()};
        private final RectF volBar = new RectF(), seekBar = new RectF();
        private float volShown = -1f, seekShown = -1f;
        private long volHoldUntil;
        // touch feedback on drawn player controls: squeeze + glow on buttons, thicker track + bigger thumb on sliders
        private int pressIdx = -1, releaseIdx = -1;
        private long pressDownAt, pressUpAt;
        private int activeBar;                              // 0 none, 1 volume, 2 timeline

        private void bar(Canvas c, RectF r, float f, int track, int fill) {
            reset();
            boolean active = (r == volBar && activeBar == 1) || (r == seekBar && activeBar == 2);
            float cy = r.centerY(), hh = r.height() * (active ? 1.55f : 1f), rad = hh / 2f;
            p.setColor(track);
            barFill.set(r.left, cy - hh / 2f, r.right, cy + hh / 2f);
            c.drawRoundRect(barFill, rad, rad, p);
            float ff = clamp01(f);
            if (ff > 0) {
                p.setColor(fill);
                barFill.set(r.left, cy - hh / 2f, r.left + r.width() * ff, cy + hh / 2f);
                c.drawRoundRect(barFill, rad, rad, p);
            }
            // round thumb handle at the position: easier to read and nicer to drag; grows and glows while held
            float tr = Math.max(r.height() * 1.35f, Ui.dp(2.5f)) * (active ? 1.32f : 1f);
            float tx = r.left + r.width() * ff, ty = cy;
            reset();
            if (active) {
                p.setColor(0x3DFFFFFF);
                c.drawCircle(tx, ty, tr * 1.85f, p);
            }
            p.setColor(0x3D000000);
            c.drawCircle(tx, ty, tr * 1.35f, p);
            p.setColor(fill);
            c.drawCircle(tx, ty, tr, p);
            reset();
        }

        /** Press amount of button i: quick squeeze while held, soft spring release with a tiny overshoot. */
        private float pressK(int i, long now) {
            if (pressIdx == i) {
                float t = Math.min(1f, (now - pressDownAt) / 80f);
                return 1f - (1f - t) * (1f - t);
            }
            if (releaseIdx == i) {
                float t = (now - pressUpAt) / 300f;
                if (t >= 1f) { releaseIdx = -1; return 0f; }
                return (float) (Math.exp(-3.8 * t) * Math.cos(t * Math.PI * 1.5));
            }
            return 0f;
        }

        void pressDown(float x, float y) {
            if (!player() || data == null) return;
            for (int i = 0; i < 3; i++) if (hit[i].contains(x, y)) {
                releaseIdx = -1;
                pressIdx = i;
                pressDownAt = SystemClock.uptimeMillis();
                invalidate();
                return;
            }
        }

        void pressUp() {
            if (pressIdx < 0) return;
            releaseIdx = pressIdx;
            pressUpAt = SystemClock.uptimeMillis();
            pressIdx = -1;
            invalidate();
            postInvalidateOnAnimation();
        }

        void cancelTouch() {
            activeBar = 0;
            pressIdx = -1;
            releaseIdx = -1;
            invalidate();
        }

        /** One transport button with the shared press squeeze + soft halo (used by every player face). */
        private void playerButton(Canvas c, int i, float cx, float cy, float sz, int glyph, int color, float backRad) {
            long now = SystemClock.uptimeMillis();
            float k = pressK(i, now);
            float sq = 1f - 0.15f * k;
            float glowR = Math.max(backRad, sz * 0.78f) * sq;
            if (Math.abs(k) > 0.015f) {
                reset();
                p.setStyle(Paint.Style.FILL);
                p.setColor(alpha(0xFFFFFFFF, Math.min(0.24f, 0.18f * k)));
                c.drawCircle(cx, cy, glowR, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.5f, sz * 0.04f));
                p.setColor(alpha(0xFFFFFFFF, Math.min(0.72f, 0.62f * k)));
                c.drawCircle(cx, cy, glowR, p);
                reset();
            }
            if (backRad > 0) playBack(c, cx, cy, backRad * sq, k);
            c.save();
            c.scale(sq, sq, cx, cy);
            Glyphs.draw(c, glyph, cx - sz / 2f, cy - sz / 2f, sz, color);
            c.restore();
            reset();
        }

        private final Mesh mesh = new Mesh();

        private void musicFace(Canvas c, float w, float h, Date now) {
            final int white = 0xFFFFFFFF, soft = 0xB3FFFFFF, faint = 0x99FFFFFF, track = 0x40FFFFFF, fill = 0xF2FFFFFF;
            Bitmap art = data == null ? null : data.songArt();
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            boolean has = title != null && !title.isEmpty();

            // Apple Music's living background in the cover's colours, kept dim: it's a screensaver
            if (!sceneLive) {
                mesh.setArt(has ? art : null);
                mesh.drawFast(c, w, h, 0.62f);
            }
            // soft dark side scrim keeps the time crisp over bright covers
            reset();
            p.setShader(gMusicScrim.get(0, 0, w * 0.55f, 0, 0x59000000, 0x00000000));
            c.drawRect(0, 0, w * 0.55f, h, p);
            reset();

            // left half: the time, softly graded white
            reset();
            p.setTypeface(Ui.D_MED);
            p.setColor(0xF2FFFFFF);
            p.setTextSize(h * 0.30f);
            String t = time(now);
            fitWidth(t, w * 0.42f);
            float cap = capH(), lx = w * 0.27f;
            float tBase = h * 0.5f + cap / 2f - h * 0.04f;
            p.setShader(gMusicTime.get(0, tBase - cap, 0, tBase, 0xF2FFFFFF, 0xC4FFFFFF));
            p.setTextAlign(Paint.Align.CENTER);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), lx, tBase, textPath);
            c.drawPath(textPath, p);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.045f);
            p.setColor(soft);
            center(c, dEEEEdMMMM, lx, h * 0.5f + cap / 2f + h * 0.06f);

            // right half, Apple Music order: cover, title, timeline, controls, volume
            float rx = w * 0.73f, half = w * 0.19f, as = Math.min(h * (navShowing() ? 0.26f : 0.42f), half * 2f), top = navShowing() ? h * 0.205f : h * 0.045f;   // room for directions
            RectF ar = new RectF(rx - as / 2f, top, rx + as / 2f, top + as);
            Bitmap pic = has ? art : null;
            float rad = as * 0.07f;
            // breathing glow in the cover's own colour
            reset();
            float breathe = 0.72f + 0.28f * (float) Math.sin(SystemClock.uptimeMillis() / 1000.0 * 0.85);
            p.setShader(rMusicGlow.get(rx, ar.centerY(), as * 1.28f, alpha(mesh.cols[1], 0.40f), 0x00000000));
            p.setAlpha(Math.round(255 * breathe));
            c.drawCircle(rx, ar.centerY(), as * 1.28f, p);
            reset();
            cover(c, ar, rad, pic, gMusicArtSheen, 0x26FFFFFF);

            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(h * 0.048f);
            p.setColor(white);
            center(c, ellipsize(has ? title : "Not Playing", half * 2), rx, ar.bottom + h * 0.06f);
            p.setTypeface(Ui.MED);
            p.setTextSize(h * 0.037f);
            p.setColor(soft);
            center(c, ellipsize(has && artist != null ? artist : "", half * 2), rx, ar.bottom + h * 0.11f);

            // timeline
            long dur = data == null ? 0 : data.duration(), pos = data == null ? 0 : data.position();
            float sy = ar.bottom + h * 0.17f, th = h * 0.009f;
            seekBar.set(rx - half, sy - th / 2f, rx + half, sy + th / 2f);
            float fr = seekShown >= 0 ? seekShown : dur > 0 ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
            bar(c, seekBar, fr, track, fill);
            if (dur > 0) {
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(h * 0.028f);
                p.setColor(faint);
                long at = seekShown >= 0 ? (long) (seekShown * dur) : pos;
                c.drawText(MusicUi.time(at), seekBar.left, sy + h * 0.045f, p);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText("-" + MusicUi.time(Math.max(0, dur - at)), seekBar.right, sy + h * 0.045f, p);
            }

            // controls
            float cy = sy + h * 0.14f, g = h * 0.07f, gap = h * 0.17f;
            boolean playing = data != null && data.playing();
            int[] glyphs = {Glyphs.PREV, playing ? Glyphs.PAUSE : Glyphs.PLAY, Glyphs.NEXT};
            for (int i = 0; i < 3; i++) {
                float cx = rx + (i - 1) * gap, sz = i == 1 ? g * 1.25f : g;
                playerButton(c, i, cx, cy, sz, glyphs[i], white, i == 1 ? sz * 0.92f : 0f);
                hit[i].set(cx - gap / 2f, cy - h * 0.065f, cx + gap / 2f, cy + h * 0.065f);   // big, easy to hit while driving
            }

            // volume, with a small and a big speaker either side
            float vy = h * 0.91f, sp = h * 0.04f;
            volBar.set(rx - half + sp * 1.6f, vy - th / 2f, rx + half - sp * 1.8f, vy + th / 2f);
            if (SystemClock.uptimeMillis() > volHoldUntil) volShown = -1f;
            float vol = volShown >= 0 ? volShown : data == null ? 0 : data.volume();
            bar(c, volBar, vol, track, fill);
            Glyphs.draw(c, Glyphs.SPEAKER, rx - half, vy - sp * 0.4f, sp * 0.8f, faint);
            Glyphs.draw(c, Glyphs.SPEAKER, rx + half - sp * 1.2f, vy - sp * 0.6f, sp * 1.2f, faint);
        }

        /** Faces with a music player on them. */
        private boolean player() { return style == MUSIC || style == LOCK || style == LOCK_ART || style == WIDGETS || style == LYRICS; }

        // ---------------------------------------------------- Lyrics: time on top, the song's words big and live, small player on the right

        private String lyKey;
        private List<Lyrics.Line> lyLines;
        private boolean lySynced;
        private String lyMsg = "";
        private final List<android.text.StaticLayout> lyLayouts = new ArrayList<>();
        private final List<Float> lyTop = new ArrayList<>();
        private float lyLayoutW = -1, lyLayoutSize = -1, lyScroll = Float.NaN;
        private List<Lyrics.Line> lyLaidOut;
        private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);

        private void wantLyrics(String title, String artist, long dur) {
            if (title == null || title.isEmpty()) { lyKey = null; lyLines = null; lyMsg = "Play a song to see its lyrics"; return; }
            final String key = Lyrics.keyFor(getContext(), ArtCache.key(title, artist == null ? "" : artist));
            long now = SystemClock.uptimeMillis();
            // same song: ask again only if nothing came back (e.g. no internet yet), every 30 s
            if (key.equals(lyKey) && (lyLines != null || now - lyAskedAt < 30000)) return;
            boolean retry = key.equals(lyKey);
            lyAskedAt = now;
            lyKey = key;
            if (retry) { Lyrics.fetch(getContext(), key, title, artist == null ? "" : artist, dur, lyCb); return; }
            lyLines = null;
            lyScroll = Float.NaN;
            lyMsg = "Looking for lyrics\u2026";
            Lyrics.fetch(getContext(), key, title, artist == null ? "" : artist, dur, lyCb);
        }

        private long lyAskedAt, lyFrame;
        private final Lyrics.Callback lyCb = new Lyrics.Callback() {
            @Override public void onLyrics(String k, List<Lyrics.Line> lines, boolean synced) {
                if (!k.equals(lyKey)) return;
                lyLines = lines == null || lines.isEmpty() ? null : lines;
                lySynced = synced;
                lyMsg = lyLines == null ? "No lyrics found for this song" : "";
                invalidate();
            }
        };

        private void layoutLyrics(float width, float size) {
            if (lyLines == lyLaidOut && width == lyLayoutW && size == lyLayoutSize) return;
            lyLaidOut = lyLines;
            lyLayoutW = width;
            lyLayoutSize = size;
            lyLayouts.clear();
            lyTop.clear();
            if (lyLines == null) return;
            tp.setTypeface(Ui.D_BOLD);
            tp.setTextSize(size);
            float y = 0;
            for (Lyrics.Line l : lyLines) {
                String t = l.text == null || l.text.trim().isEmpty() ? "\u266A" : l.text;     // instrumental gap: a note
                android.text.StaticLayout sl = new android.text.StaticLayout(t, tp, (int) width, android.text.Layout.Alignment.ALIGN_NORMAL, 1.0f, 0f, false);
                lyLayouts.add(sl);
                lyTop.add(y);
                y += sl.getHeight() + size * 0.55f;
            }
        }

        private void lyricsFace(Canvas c, float w, float h, Date now) {
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            long dur = data == null ? 0 : data.duration(), pos = data == null ? 0 : data.position();
            wantLyrics(title, artist, dur);

            // time on top, iOS style: date, then the time (heavy, softly graded white)
            float side = w * 0.05f;
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.036f);
            p.setColor(0x99FFFFFF);
            center(c, dEEEEdMMMM, w / 2f, h * 0.06f);
            reset();
            p.setTypeface(Ui.D_BOLD);
            p.setTextSize(h * 0.15f);
            String t = time(now);
            float cap = capH(), base = h * 0.095f + cap;
            p.setShader(gLyricsTime.get(0, base - cap, 0, base, 0xE6FFFFFF, 0x8CFFFFFF));
            p.setTextAlign(Paint.Align.CENTER);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), w / 2f, base, textPath);
            c.drawPath(textPath, p);

            // the small player on the right
            float top = base + h * 0.07f;
            RectF card = new RectF(w * 0.69f, h * (navShowing() ? 0.285f : 0.115f), w - side, h * 0.96f);     // (from under the Lock button down: room for a big cover)
            miniPlayer(c, card, h, title, artist, pos, dur);

            // the lyrics: big, left; the sung line bright, the rest dim, scrolling smoothly
            RectF area = new RectF(side, top, card.left - w * 0.04f, h * 0.97f);
            float size = h * 0.062f;
            if (lyLines == null) {
                reset();
                p.setTypeface(Ui.D_BOLD);
                p.setTextSize(size * 0.8f);
                p.setColor(0x66FFFFFF);
                c.drawText(lyMsg, area.left, area.top + area.height() * 0.4f, p);
                return;
            }
            layoutLyrics(area.width(), size);
            int cur = 0;
            if (lySynced) {
                for (int i = 0; i < lyLines.size(); i++) if (lyLines.get(i).t >= 0 && lyLines.get(i).t <= pos + 250) cur = i;
            } else if (dur > 0) cur = Math.min(lyLines.size() - 1, (int) (lyLines.size() * (pos / (float) dur)));
            float want = lyTop.get(cur);
            if (Float.isNaN(lyScroll) || Math.abs(want - lyScroll) > h * 3) lyScroll = want;
            else {                                                           // ease towards the sung line, frame-rate independent
                long nf = SystemClock.uptimeMillis();
                float dt = lyFrame == 0 ? 0.016f : Math.min(0.1f, (nf - lyFrame) / 1000f);
                lyScroll += (want - lyScroll) * (1f - (float) Math.pow(0.84, dt / 0.05));
            }
            lyFrame = SystemClock.uptimeMillis();
            float focus = area.top + area.height() * 0.30f;
            float curH = lyLayouts.get(cur).getHeight();
            float curCenter = focus + lyTop.get(cur) - lyScroll + curH * 0.5f;
            float pitch = Math.max(size, curH + size * 0.55f);

            // soft accent bar gliding beside the sung line (liquid-glass blue, draws the eye without shouting)
            float barW = Math.max(3f, w * 0.0045f), barX = area.left - w * 0.024f;
            float barH = Math.min(curH, h * 0.22f), barY = curCenter - barH * 0.5f;
            barY = Math.max(area.top + barW, Math.min(area.bottom - barH - barW, barY));
            int accentCol = 0xFF5AB0FF;
            reset();
            tmp.set(barX - barW, barY - barW * 0.6f, barX + barW * 2f, barY + barH + barW * 0.6f);
            p.setColor(alpha(accentCol, 0.16f));
            c.drawRoundRect(tmp, barW * 1.5f, barW * 1.5f, p);
            tmp.set(barX, barY, barX + barW, barY + barH);
            p.setColor(alpha(accentCol, 0.88f));
            c.drawRoundRect(tmp, barW / 2f, barW / 2f, p);

            c.save();
            c.clipRect(area.left - side * 0.5f, area.top, area.right, area.bottom);
            for (int i = 0; i < lyLayouts.size(); i++) {
                float y = focus + lyTop.get(i) - lyScroll;
                android.text.StaticLayout sl = lyLayouts.get(i);
                if (y + sl.getHeight() < area.top || y > area.bottom) continue;
                // smooth distance-based fade: lines brighten and dim continuously as the scroll glides, never snapping
                float lineCenter = y + sl.getHeight() * 0.5f;
                float d = Math.abs(lineCenter - curCenter) / pitch;
                float al;
                if (lySynced) al = d < 1f ? mix(255f, 118f, d) : mix(118f, 62f, clamp01((d - 1f) / 1.7f));
                else al = mix(205f, 100f, clamp01(d));
                float edge = Math.min(1f, Math.min((y + sl.getHeight() - area.top) / (h * 0.10f), (area.bottom - y) / (h * 0.14f)));
                al *= smooth(clamp01(edge));
                tp.setColor(0xFFFFFF | (Math.round(al) << 24));
                c.save();
                c.translate(area.left, y);
                sl.draw(c);
                c.restore();
            }
            c.restore();
        }

        /** Compact Now Playing card: cover, title, artist, timeline, buttons, volume. */
        private void miniPlayer(Canvas c, RectF card, float h, String title, String artist, long pos, long dur) {
            boolean has = title != null && !title.isEmpty();
            Bitmap art = data == null ? null : data.songArt();
            float cr = h * 0.045f;
            // liquid-glass card: soft vertical gradient, gloss on top, hairline rim
            reset();
            p.setShader(gMiniCard.get(0, card.top, 0, card.bottom, 0xFF1E1E22, 0xFF131315));
            c.drawRoundRect(card, cr, cr, p);
            sheen(c, gMiniSheen, card, cr, 0x0FFFFFFF, 0.46f);
            rim(c, card, cr, 0x24FFFFFF, Math.max(1f, h * 0.0015f));

            // the cover as wide as the card, unless the rest needs the room; what is left over goes between the rows
            float pad = h * 0.03f, rest = h * 0.32f, room = card.height() - pad * 2.4f - rest;
            float as = Math.max(h * 0.16f, Math.min(card.width() - pad * 2, room)), gapY = Math.max(0f, room - as) / 3f;
            RectF ar = new RectF(card.centerX() - as / 2f, card.top + pad, card.centerX() + as / 2f, card.top + pad + as);
            cover(c, ar, as * 0.07f, has ? art : null, gArtSheen, 0x24FFFFFF);

            float tw = card.width() - pad * 2;
            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(h * 0.034f);
            p.setColor(0xFFFFFFFF);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(ellipsize(has ? title : "Not Playing", tw), card.centerX(), ar.bottom + gapY + h * 0.055f, p);
            p.setTypeface(Ui.MED);
            p.setTextSize(h * 0.027f);
            p.setColor(0xB3FFFFFF);
            c.drawText(ellipsize(has && artist != null ? artist : "", tw), card.centerX(), ar.bottom + gapY + h * 0.095f, p);

            float sy = ar.bottom + gapY * 1.6f + h * 0.14f, th = h * 0.008f;
            seekBar.set(card.left + pad, sy - th / 2f, card.right - pad, sy + th / 2f);
            float fr = seekShown >= 0 ? seekShown : dur > 0 ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
            bar(c, seekBar, fr, 0x40FFFFFF, 0xF2FFFFFF);
            if (dur > 0) {
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(h * 0.022f);
                p.setColor(0x99FFFFFF);
                long at = seekShown >= 0 ? (long) (seekShown * dur) : pos;
                c.drawText(MusicUi.time(at), seekBar.left, sy + h * 0.035f, p);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText("-" + MusicUi.time(Math.max(0, dur - at)), seekBar.right, sy + h * 0.035f, p);
            }

            float cy = sy + gapY * 0.7f + h * 0.095f, g = h * 0.05f, gap = card.width() * 0.3f;
            boolean playing = data != null && data.playing();
            int[] glyphs = {Glyphs.PREV, playing ? Glyphs.PAUSE : Glyphs.PLAY, Glyphs.NEXT};
            for (int i = 0; i < 3; i++) {
                float bx = card.centerX() + (i - 1) * gap, sz = i == 1 ? g * 1.25f : g;
                playerButton(c, i, bx, cy, sz, glyphs[i], 0xFFFFFFFF, i == 1 ? sz * 0.95f : 0f);
                hit[i].set(bx - gap / 2f, cy - h * 0.05f, bx + gap / 2f, cy + h * 0.05f);
            }

            float vy = Math.min(card.bottom - pad * 1.3f, cy + gapY * 0.7f + h * 0.085f), sp = h * 0.03f;
            volBar.set(card.left + pad + sp * 1.5f, vy - th / 2f, card.right - pad - sp * 1.7f, vy + th / 2f);
            if (SystemClock.uptimeMillis() > volHoldUntil) volShown = -1f;
            float vol = volShown >= 0 ? volShown : data == null ? 0 : data.volume();
            bar(c, volBar, vol, 0x40FFFFFF, 0xF2FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, card.left + pad, vy - sp * 0.4f, sp * 0.8f, 0x99FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, card.right - pad - sp * 1.2f, vy - sp * 0.6f, sp * 1.2f, 0x99FFFFFF);
        }

        // ---------------------------------------------------- Lock Screen: like macOS — date, huge time, music player card

        private void lockFace(Canvas c, float w, float h, Date now, boolean artBg) {
            Bitmap art = data == null ? null : data.songArt();
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            boolean has = title != null && !title.isEmpty();
            // date, then the big time (macOS 26 style: heavy, glassy white)
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.045f);
            p.setColor(artBg ? 0xE6FFFFFF : 0xB3FFFFFF);
            center(c, dEEEEdMMMM, w / 2f, h * 0.09f);
            reset();
            p.setTypeface(Ui.D_BOLD);
            p.setTextSize(h * 0.30f);
            String t = time(now);
            fitWidth(t, w * (navShowing() ? 0.37f : 0.6f));                       // four digits must not reach the directions
            float cap = capH(), base = h * 0.13f + cap + h * 0.03f;
            p.setShader(artBg ? gLockTimeArt.get(0, base - cap, 0, base, 0xF2FFFFFF, 0xB3FFFFFF)
                    : gLockTimeBlk.get(0, base - cap, 0, base, 0xE6FFFFFF, 0x99FFFFFF));
            p.setTextAlign(Paint.Align.CENTER);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), w / 2f, base, textPath);
            c.drawPath(textPath, p);

            // the music card (macOS Now Playing widget): liquid glass over the cover, soft dark glass on black
            float cw = Math.min(w * 0.5f, h * 0.95f), ch = h * 0.42f, cx = w / 2f, top = base + h * 0.06f;
            RectF card = new RectF(cx - cw / 2f, top, cx + cw / 2f, Math.min(h * 0.97f, top + ch));
            float cr = h * 0.05f;
            reset();
            if (artBg) {
                tmp.set(card);
                tmp.offset(0, h * 0.012f);
                p.setColor(0x26000000);
                c.drawRoundRect(tmp, cr, cr, p);
                reset();
                p.setShader(gLockCardArt.get(0, card.top, 0, card.bottom, 0x4AFFFFFF, 0x22FFFFFF));
                c.drawRoundRect(card, cr, cr, p);
                sheen(c, gLockCardBlkSheen, card, cr, 0x1FFFFFFF, 0.42f);
                rim(c, card, cr, 0x4DFFFFFF, Math.max(1f, h * 0.0018f));
            } else {
                p.setShader(gLockCardBlk.get(0, card.top, 0, card.bottom, 0xFF202024, 0xFF121214));
                c.drawRoundRect(card, cr, cr, p);
                sheen(c, gLockCardBlkSheen, card, cr, 0x10FFFFFF, 0.46f);
                rim(c, card, cr, 0x1FFFFFFF, Math.max(1f, h * 0.0015f));
            }

            float pad = h * 0.035f, as = h * 0.11f;
            RectF ar = new RectF(card.left + pad, card.top + pad, card.left + pad + as, card.top + pad + as);
            cover(c, ar, as * 0.14f, has ? art : null, gArtSheen, 0x26FFFFFF);
            float tx = ar.right + pad * 0.7f, tw = card.right - pad - tx;
            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(h * 0.04f);
            p.setColor(0xFFFFFFFF);
            c.drawText(ellipsize(has ? title : "Not Playing", tw), tx, ar.top + as * 0.45f, p);
            p.setTypeface(Ui.MED);
            p.setTextSize(h * 0.032f);
            p.setColor(0xB3FFFFFF);
            c.drawText(ellipsize(has && artist != null ? artist : "", tw), tx, ar.top + as * 0.85f, p);

            // timeline
            long dur = data == null ? 0 : data.duration(), pos = data == null ? 0 : data.position();
            float sy = ar.bottom + h * 0.05f, th = h * 0.009f;
            seekBar.set(card.left + pad, sy - th / 2f, card.right - pad, sy + th / 2f);
            float fr = seekShown >= 0 ? seekShown : dur > 0 ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
            bar(c, seekBar, fr, 0x40FFFFFF, 0xF2FFFFFF);
            if (dur > 0) {
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(h * 0.026f);
                p.setColor(0x99FFFFFF);
                long at = seekShown >= 0 ? (long) (seekShown * dur) : pos;
                c.drawText(MusicUi.time(at), seekBar.left, sy + h * 0.04f, p);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText("-" + MusicUi.time(Math.max(0, dur - at)), seekBar.right, sy + h * 0.04f, p);
            }

            // controls
            float cy = sy + h * 0.105f, g = h * 0.06f, gap = h * 0.15f;
            boolean playing = data != null && data.playing();
            int[] glyphs = {Glyphs.PREV, playing ? Glyphs.PAUSE : Glyphs.PLAY, Glyphs.NEXT};
            for (int i = 0; i < 3; i++) {
                float bx = cx + (i - 1) * gap, sz = i == 1 ? g * 1.25f : g;
                playerButton(c, i, bx, cy, sz, glyphs[i], 0xFFFFFFFF, i == 1 ? sz * 0.95f : 0f);
                hit[i].set(bx - gap / 2f, cy - h * 0.05f, bx + gap / 2f, cy + h * 0.05f);
            }

            // volume at the bottom of the card
            float vy = Math.min(card.bottom - pad * 0.9f, cy + h * 0.09f), sp = h * 0.034f;
            volBar.set(card.left + pad + sp * 1.5f, vy - th / 2f, card.right - pad - sp * 1.7f, vy + th / 2f);
            if (SystemClock.uptimeMillis() > volHoldUntil) volShown = -1f;
            float vol = volShown >= 0 ? volShown : data == null ? 0 : data.volume();
            bar(c, volBar, vol, 0x40FFFFFF, 0xF2FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, card.left + pad, vy - sp * 0.4f, sp * 0.8f, 0x99FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, card.right - pad - sp * 1.2f, vy - sp * 0.6f, sp * 1.2f, 0x99FFFFFF);
        }

        /** Where a finger landed on a player face: 1 = volume, 2 = timeline, 0 = elsewhere. */
        int dragZone(float x, float y) {
            if (!player() || data == null) return 0;
            float pad = getHeight() * 0.05f;
            if (x >= volBar.left - pad && x <= volBar.right + pad && Math.abs(y - volBar.centerY()) < pad) return 1;
            if (x >= seekBar.left - pad && x <= seekBar.right + pad && Math.abs(y - seekBar.centerY()) < pad && data.duration() > 0) return 2;
            return 0;
        }

        void drag(int zone, float x, boolean done) {
            activeBar = done ? 0 : zone;
            RectF r = zone == 1 ? volBar : seekBar;
            float f = Math.max(0f, Math.min(1f, (x - r.left) / Math.max(1f, r.width())));
            if (zone == 1) {
                volShown = f;
                volHoldUntil = SystemClock.uptimeMillis() + 1500;
                data.setVolume(f);
                if (done) data.volumeDone();
            } else {
                seekShown = done ? -1f : f;
                if (done) data.seek(f);
            }
            invalidate();
        }

        /** A tap on the Music face's buttons; true if it was used (then the screensaver stays). */
        boolean tap(float x, float y) {
            if (!player() || data == null) return false;
            for (int i = 0; i < 3; i++) if (hit[i].contains(x, y)) {
                data.media(i);
                postDelayed(new Runnable() { @Override public void run() { invalidate(); } }, 600);
                postDelayed(new Runnable() { @Override public void run() { invalidate(); } }, 2000);
                return true;
            }
            int z = dragZone(x, y);
            if (z != 0) { drag(z, x, true); return true; }
            return false;
        }

        private static int darken(int c, float f) {
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            return 0xFF000000 | (Math.round(r * (1 - f)) << 16) | (Math.round(g * (1 - f)) << 8) | Math.round(b * (1 - f));
        }

        // ---------------------------------------------------- Photos

        /** Draws one photo with the gentle Ken Burns move: a slow push-in and drift, always covering the screen. */
        private void drawKen(Canvas c, Bitmap b, float w, float h, float zoom, float panX, float panY, int alpha) {
            reset();
            p.setAlpha(alpha);
            p.setFilterBitmap(true);
            c.save();
            c.translate(w / 2f + panX, h / 2f + panY);
            c.scale(zoom, zoom);
            c.drawBitmap(b, -b.getWidth() / 2f, -b.getHeight() / 2f, p);
            c.restore();
            reset();
        }

        private void photos(Canvas c, float w, float h, Date now) {
            long t = SystemClock.uptimeMillis();
            if (sceneLive) {
                // the photo is behind the window, with the weather over it
            } else if (photo != null) {
                float elapsed = Math.max(0f, (t - photoAt) / 1000f);
                float travel = smooth(clamp01(elapsed / 20f));
                float zoom = 1.055f + 0.085f * travel;
                float panX = (float) Math.sin(elapsed * 0.16f) * w * 0.012f + (travel - 0.5f) * w * 0.010f;
                float panY = (float) Math.cos(elapsed * 0.13f) * h * 0.009f;
                float a = smooth(clamp01((t - photoAt) / 1100f));
                if (a < 1f && photoPrev != null) drawKen(c, photoPrev, w, h, 1.06f, 0f, 0f, 255);
                drawKen(c, photo, w, h, zoom, panX, panY, Math.round(a * 255f));
            } else {
                reset();
                p.setShader(gPhotoEmpty.get(0, 0, w, h, 0xFF22344A, 0xFF3E7E8C));
                c.drawRect(0, 0, w, h, p);
                reset();
                p.setShader(new RadialGradient(w * 0.5f, h * 0.42f, Math.max(w, h) * 0.62f,
                        0x334CA1AF, 0x00000000, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                reset();
                p.setTypeface(Ui.MED);
                p.setTextSize(h * 0.04f);
                p.setColor(0xB3FFFFFF);
                center(c, "Add photos to the GlassHome/photos folder", w / 2f, h * 0.9f);
            }
            // soft top and bottom vignettes: the clock sits in the dark part, the picture keeps its depth
            reset();
            p.setShader(gPhotoTop.get(0, 0, 0, h * 0.48f, 0x80000000, 0x00000000));
            c.drawRect(0, 0, w, h * 0.48f, p);
            reset();
            p.setShader(gPhotoBottom.get(0, h * 0.58f, 0, h, 0x00000000, 0x66000000));
            c.drawRect(0, h * 0.58f, w, h, p);

            reset();
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.058f);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(h * 0.014f, 0, h * 0.004f, 0x8C000000);
            p.setLetterSpacing(0.01f);
            c.drawText(dEEEEdMMMM, w * 0.95f, h * 0.12f, p);
            reset();
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(h * 0.26f);
            String tm = time(now);
            float cap = capH(), base = h * 0.36f;
            p.setShader(gPhotoTime.get(0, base - cap, 0, base, 0xFFFFFFFF, 0xD6FFFFFF));
            p.setShadowLayer(h * 0.022f, 0, h * 0.006f, 0x80000000);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(tm, w * 0.955f, base, p);
            reset();
        }

        // ---------------------------------------------------- Widgets

        /**
         * Four widgets, never stretched: clock, calendar and weather as equal squares on top; the music player
         * runs the full width underneath. Centred on any screen.
         */
        private void widgets(Canvas c, float w, float h, Date now) {
            boolean nav = navShowing();                                            // leave a clean strip on top for directions
            float g = Math.min(w, h) * (nav ? 0.030f : 0.035f);
            float topPad = nav ? h * 0.205f : 0f, bottomPad = nav ? h * 0.025f : 0f;
            float availH = h - topPad - bottomPad;
            float sz = Math.min((w * 0.94f - 2 * g) / 3f, ((nav ? availH : h * 0.9f) - g) / 1.6f);   // square side; music is 0.6 of it tall
            float total = 3 * sz + 2 * g, mh = sz * 0.6f;
            float x0 = (w - total) / 2f, y0 = nav ? topPad + (availH - (sz + g + mh)) / 2f : (h - (sz + g + mh)) / 2f;
            cornerR = Math.min(sz, mh) * 0.2f;                                   // one corner radius for every widget, like iOS
            RectF clock = new RectF(x0, y0, x0 + sz, y0 + sz);
            RectF cal = new RectF(clock.right + g, y0, clock.right + g + sz, y0 + sz);
            RectF wx = new RectF(cal.right + g, y0, cal.right + g + sz, y0 + sz);
            RectF music = new RectF(x0, y0 + sz + g, x0 + total, y0 + sz + g + mh);
            clockWidget(c, clock, now);
            calendarWidget(c, cal, now);
            weatherWidget(c, wx);
            musicBar(c, music);
        }

        /** Full-width music player: cover, title and timeline | buttons | volume — all usable on the screensaver. */
        private void musicBar(Canvas c, RectF r) {
            Bitmap art = data == null ? null : data.songArt();
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            boolean has = title != null && !title.isEmpty();
            card(c, r, 0xFF1C1C1E);
            float H = r.height(), pad = H * 0.13f, as = H - 2 * pad;
            RectF ar = new RectF(r.left + pad, r.top + pad, r.left + pad + as, r.top + pad + as);
            // soft drop shadow under the cover, then the art itself
            reset();
            tmp.set(ar);
            tmp.offset(0, H * 0.035f);
            p.setColor(0x33000000);
            float rad = coverCorner(has ? art : null, as, as * 0.12f);
            c.drawRoundRect(tmp, rad, rad, p);
            cover(c, ar, as * 0.12f, has ? art : null, gArtSheen, 0x24FFFFFF);

            float inner = r.right - pad - (ar.right + pad);                  // width right of the cover
            float tx = ar.right + pad, tw = inner * 0.40f;                     // title + timeline block
            float bx0 = tx + tw + pad, bw = inner * 0.30f - pad;               // buttons block
            float vx0 = bx0 + bw + pad, vx1 = r.right - pad;                   // volume block

            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(H * 0.17f);
            p.setColor(0xFFFFFFFF);
            c.drawText(ellipsize(has ? title : "Not Playing", tw), tx, r.top + pad + H * 0.15f, p);
            p.setTypeface(Ui.MED);
            p.setTextSize(H * 0.13f);
            p.setColor(0x99FFFFFF);
            c.drawText(ellipsize(has && artist != null ? artist : "Music", tw), tx, r.top + pad + H * 0.33f, p);

            long dur = data == null ? 0 : data.duration(), pos = data == null ? 0 : data.position();
            float sy = r.top + H * 0.70f, th = Math.max(2f, H * 0.03f);
            seekBar.set(tx, sy - th / 2f, tx + tw, sy + th / 2f);
            float fr = seekShown >= 0 ? seekShown : dur > 0 ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
            bar(c, seekBar, fr, 0x40FFFFFF, 0xF2FFFFFF);
            if (dur > 0) {
                reset();
                p.setTypeface(Ui.SEMI);
                p.setTextSize(H * 0.09f);
                p.setColor(0x99FFFFFF);
                long at = seekShown >= 0 ? (long) (seekShown * dur) : pos;
                c.drawText(MusicUi.time(at), tx, sy + H * 0.16f, p);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText("-" + MusicUi.time(Math.max(0, dur - at)), tx + tw, sy + H * 0.16f, p);
            }

            float cy = r.centerY(), gl = H * 0.2f, gap = Math.min(bw / 3f, H * 0.6f), cx = bx0 + bw / 2f;
            boolean playing = data != null && data.playing();
            int[] glyphs = {Glyphs.PREV, playing ? Glyphs.PAUSE : Glyphs.PLAY, Glyphs.NEXT};
            for (int i = 0; i < 3; i++) {
                float x = cx + (i - 1) * gap, sz = i == 1 ? gl * 1.3f : gl;
                playerButton(c, i, x, cy, sz, glyphs[i], 0xFFFFFFFF, i == 1 ? sz * 0.86f : 0f);
                hit[i].set(x - gap / 2f, cy - H * 0.3f, x + gap / 2f, cy + H * 0.3f);
            }

            float sp = H * 0.13f;
            volBar.set(vx0 + sp * 1.5f, cy - th / 2f, vx1 - sp * 1.7f, cy + th / 2f);
            if (SystemClock.uptimeMillis() > volHoldUntil) volShown = -1f;
            float vol = volShown >= 0 ? volShown : data == null ? 0 : data.volume();
            bar(c, volBar, vol, 0x40FFFFFF, 0xF2FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, vx0, cy - sp * 0.4f, sp * 0.8f, 0x99FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, vx1 - sp * 1.2f, cy - sp * 0.6f, sp * 1.2f, 0x99FFFFFF);
        }

        /** Wide music widget: cover left; title, artist, timeline, buttons and volume right (all work on the screensaver). */
        private void musicWide(Canvas c, RectF r) {
            Bitmap art = data == null ? null : data.songArt();
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            boolean has = title != null && !title.isEmpty();
            card(c, r, 0xFF1C1C1E);
            float H = r.height(), pad = H * 0.09f, as = Math.min(H - 2 * pad, r.width() * 0.36f);
            RectF ar = new RectF(r.left + pad, r.centerY() - as / 2f, r.left + pad + as, r.centerY() + as / 2f);
            cover(c, ar, as * 0.1f, has ? art : null, null, 0);

            float tx = ar.right + pad, tw = r.right - pad - tx;
            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(H * 0.105f);
            p.setColor(0xFFFFFFFF);
            c.drawText(ellipsize(has ? title : "Not Playing", tw), tx, r.top + pad + H * 0.09f, p);
            p.setTypeface(Ui.MED);
            p.setTextSize(H * 0.08f);
            p.setColor(0x99FFFFFF);
            c.drawText(ellipsize(has && artist != null ? artist : "Music", tw), tx, r.top + pad + H * 0.2f, p);

            // timeline (drag to move in the song)
            long dur = data == null ? 0 : data.duration(), pos = data == null ? 0 : data.position();
            float sy = r.top + H * 0.43f, th = Math.max(2f, H * 0.02f);
            seekBar.set(tx, sy - th / 2f, r.right - pad, sy + th / 2f);
            float fr = seekShown >= 0 ? seekShown : dur > 0 ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
            bar(c, seekBar, fr, 0x40FFFFFF, 0xF2FFFFFF);

            // buttons
            float cy = r.top + H * 0.63f, g = H * 0.12f, gap = Math.min(tw / 3f, H * 0.38f), cx = tx + tw / 2f;
            boolean playing = data != null && data.playing();
            int[] glyphs = {Glyphs.PREV, playing ? Glyphs.PAUSE : Glyphs.PLAY, Glyphs.NEXT};
            for (int i = 0; i < 3; i++) {
                float bx = cx + (i - 1) * gap, sz = i == 1 ? g * 1.25f : g;
                playerButton(c, i, bx, cy, sz, glyphs[i], 0xFFFFFFFF, 0f);
                hit[i].set(bx - gap / 2f, cy - H * 0.11f, bx + gap / 2f, cy + H * 0.11f);
            }

            // volume, small and big speaker either side
            float vy = r.bottom - pad - H * 0.03f, sp = H * 0.075f;
            volBar.set(tx + sp * 1.5f, vy - th / 2f, r.right - pad - sp * 1.7f, vy + th / 2f);
            if (SystemClock.uptimeMillis() > volHoldUntil) volShown = -1f;
            float vol = volShown >= 0 ? volShown : data == null ? 0 : data.volume();
            bar(c, volBar, vol, 0x40FFFFFF, 0xF2FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, tx, vy - sp * 0.4f, sp * 0.8f, 0x99FFFFFF);
            Glyphs.draw(c, Glyphs.SPEAKER, r.right - pad - sp * 1.2f, vy - sp * 0.6f, sp * 1.2f, 0x99FFFFFF);
        }

        private float cornerR;

        private void card(Canvas c, RectF r, int color) {
            float rad = cornerR > 0 ? cornerR : r.height() * 0.11f;
            boolean wide = r.width() > r.height() * 1.25f;
            reset();
            p.setShader((wide ? gCardWide : gCardSq).get(0, r.top, 0, r.bottom, Icons.lighten(color, 0.075f), color));
            c.drawRoundRect(r, rad, rad, p);
            sheen(c, wide ? gCardWideSheen : gCardSqSheen, r, rad, 0x12FFFFFF, 0.48f);
            rim(c, r, rad, 0x1FFFFFFF, Math.max(1f, r.height() * 0.007f));
        }

        private void clockWidget(Canvas c, RectF r, Date now) {
            card(c, r, 0xFF1C1C1E);
            float cx = r.centerX(), cy = r.centerY(), rad = Math.min(r.width(), r.height()) * 0.42f;
            // soft orange halo and a subtle dial bowl give the small clock depth
            reset();
            p.setShader(rWidgetBg.get(cx, cy, rad * 1.42f, 0x2EFF9F0A, 0x00000000));
            c.drawCircle(cx, cy, rad * 1.42f, p);
            reset();
            p.setShader(rWidgetDial.get(cx, cy, rad * 1.03f, 0xFF18181B, 0xFF050506));
            c.drawCircle(cx, cy, rad * 1.03f, p);
            reset();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(rad * 0.007f);
            p.setColor(0x26FFFFFF);
            c.drawCircle(cx, cy, rad * 1.01f, p);
            for (int i = 0; i < 60; i++) {
                if (i % 5 == 0) continue;
                double a = Math.PI * 2 * i / 60;
                p.setColor(0x47FFFFFF);
                p.setStrokeWidth(rad * 0.011f);
                c.drawLine(cx + (float) Math.sin(a) * rad * 0.905f, cy - (float) Math.cos(a) * rad * 0.905f,
                        cx + (float) Math.sin(a) * rad * 0.955f, cy - (float) Math.cos(a) * rad * 0.955f, p);
            }
            for (int i = 0; i < 12; i++) {
                double a = Math.PI * 2 * i / 12;
                p.setColor(0xD9FFFFFF);
                p.setStrokeWidth(rad * 0.019f);
                c.drawLine(cx + (float) Math.sin(a) * rad * 0.88f, cy - (float) Math.cos(a) * rad * 0.88f,
                        cx + (float) Math.sin(a) * rad * 0.955f, cy - (float) Math.cos(a) * rad * 0.955f, p);
            }
            reset();
            p.setTypeface(Ui.D_MED);
            p.setTextSize(rad * 0.2f);
            p.setColor(0xFFFFFFFF);
            for (int i = 1; i <= 12; i++) {
                double a = Math.PI * 2 * i / 12;
                center(c, String.valueOf(i), cx + (float) Math.sin(a) * rad * 0.75f, cy - (float) Math.cos(a) * rad * 0.75f);
            }
            // seconds with their fraction: the second hand sweeps smoothly like the iPhone, no tick
            float s = cal.get(Calendar.SECOND) + cal.get(Calendar.MILLISECOND) / 1000f, m = cal.get(Calendar.MINUTE) + s / 60f, hr = cal.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, hr / 12f, rad * 0.48f, rad * 0.06f, 0xFFFFFFFF, true);
            hand(c, cx, cy, m / 60f, rad * 0.76f, rad * 0.045f, 0xFFFFFFFF, true);
            hand(c, cx, cy, s / 60f, rad * 0.84f, rad * 0.016f, 0xFFFF9F0A, false);
            double sa = Math.PI * 2 * (s / 60f);
            float tipX = cx + (float) Math.sin(sa) * rad * 0.84f, tipY = cy - (float) Math.cos(sa) * rad * 0.84f;
            reset();
            p.setColor(0x29FF9F0A); c.drawCircle(tipX, tipY, rad * 0.06f, p);
            p.setColor(0x59FF9F0A); c.drawCircle(tipX, tipY, rad * 0.034f, p);
            p.setColor(0xFFFF9F0A); c.drawCircle(tipX, tipY, rad * 0.018f, p);
            reset();
            p.setColor(0xFFFF9F0A);
            c.drawCircle(cx, cy, rad * 0.04f, p);
            p.setColor(0xFF000000);
            c.drawCircle(cx, cy, rad * 0.016f, p);
        }

        private void calendarWidget(Canvas c, RectF r, Date now) {
            card(c, r, 0xFF1C1C1E);
            float pad = r.width() * 0.08f;
            RectF in = new RectF(r.left + pad, r.top + pad, r.right - pad, r.bottom - pad * 0.8f);
            int today = cal.get(Calendar.DAY_OF_MONTH);
            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(in.height() * 0.075f);
            p.setColor(0xFFFF453A);
            p.setLetterSpacing(0.035f);
            c.drawText(dMonthUp, in.left, in.top + in.height() * 0.07f, p);
            String[] wd = {"S", "M", "T", "W", "T", "F", "S"};
            float cell = in.width() / 7f, y0 = in.top + in.height() * 0.21f;
            Calendar k = Calendar.getInstance();
            k.setTime(now);
            k.set(Calendar.DAY_OF_MONTH, 1);
            int first = k.get(Calendar.DAY_OF_WEEK) - 1, days = k.getActualMaximum(Calendar.DAY_OF_MONTH);
            int weeks = (first + days + 6) / 7;
            float row = (in.bottom - y0) / (weeks + 0.4f);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(in.height() * 0.055f);
            p.setColor(0x8CFFFFFF);
            for (int i = 0; i < 7; i++) center(c, wd[i], in.left + cell * (i + 0.5f), y0);
            float cellR = Math.min(cell, row);
            for (int d = 1; d <= days; d++) {
                int idx = first + d - 1;
                float cx = in.left + cell * (idx % 7 + 0.5f), cy = y0 + row * (idx / 7 + 1);
                if (d == today) {
                    float rr = cellR * 0.46f;
                    reset();
                    p.setShader(rTodayGlow.get(cx, cy, cellR * 0.88f, 0x66FF453A, 0x00FF453A));
                    c.drawCircle(cx, cy, cellR * 0.88f, p);
                    reset();
                    p.setShader(gCalToday.get(cx, cy - rr, cx, cy + rr, 0xFFFF6B5F, 0xFFE4332A));
                    c.drawCircle(cx, cy, rr, p);
                    reset();
                    p.setTextSize(in.height() * 0.068f);
                    p.setTypeface(Ui.BOLD);
                    p.setColor(0xFFFFFFFF);
                } else {
                    p.setTypeface(Ui.SEMI);
                    p.setColor(idx % 7 == 0 || idx % 7 == 6 ? 0x8CFFFFFF : 0xFFFFFFFF);
                }
                center(c, String.valueOf(d), cx, cy);
            }
        }

        /** Live animated sky and precipitation behind the screensaver Weather widget. */
        private final LiveWeather.Scene weatherScene = new LiveWeather.Scene();

        private void weatherWidget(Canvas c, RectF r) {
            float rad = cornerR > 0 ? cornerR : r.height() * 0.11f;
            boolean known = !wxTemp.isEmpty();
            int glyph = known ? wxGlyph : Glyphs.CLOUD;
            reset();
            weatherScene.draw(c, r, rad, known ? glyph : Glyphs.CLOUD, !weatherOn(style));
            // faint glass darkening at the foot of the card so the condition text always reads
            reset();
            p.setShader(gWxScrim.get(0, r.top, 0, r.bottom, 0x00000000, 0x40000000));
            c.drawRoundRect(r, rad, rad, p);
            reset();
            rim(c, r, rad, 0x33FFFFFF, Math.max(1f, r.height() * 0.006f));
            float pad = r.width() * 0.08f;
            String place = data == null ? "" : data.place();
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(r.height() * 0.068f);
            p.setColor(0xE6FFFFFF);
            c.drawText(place == null || place.isEmpty() ? "My Location" : place, r.left + pad, r.top + pad + r.height() * 0.05f, p);
            // temperature and the glass condition pill cross-fade when the weather changes
            long ms = SystemClock.uptimeMillis();
            float f = wxAnim(ms);
            if (f < 1f) {
                drawWxWidgetInfo(c, r, pad, 1f - f, -r.height() * 0.024f * f, wxPrevTemp, wxPrevLabel, wxPrevGlyph);
            }
            drawWxWidgetInfo(c, r, pad, f, r.height() * 0.024f * (1f - f), wxTemp, wxLabel, wxGlyph);
            reset();
        }

        private void drawWxWidgetInfo(Canvas c, RectF r, float pad, float alpha, float dy, String temp, String label, int glyph) {
            if (alpha <= 0.004f) return;
            reset();
            boolean known = temp != null && !temp.isEmpty();
            String tv = known ? temp.replace("C", "").replace("°°", "°") : "--";
            p.setTypeface(Ui.D_LIGHT);
            p.setTextSize(r.height() * 0.30f);
            p.setColor(alpha(0xFFFFFFFF, alpha));
            c.drawText(tv, r.left + pad * 0.85f, r.top + pad + r.height() * 0.36f + dy, p);
            // Liquid Glass pill around the condition label (and its glyph)
            String lab = known ? (label == null ? "" : label) : "Weather unavailable";
            float pillH = r.height() * 0.135f;
            float gp = known && !lab.isEmpty() ? r.height() * 0.060f : 0f;
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(r.height() * 0.058f);
            float tw = p.measureText(lab);
            float padX = pillH * 0.40f, gap = gp > 0 ? pillH * 0.20f : 0f;
            float pw = padX * 2f + (gp > 0 ? gp + gap : 0f) + tw;
            float px = r.left + pad * 0.85f, py = r.bottom - pad - pillH + dy * 0.5f, prad = pillH / 2f;
            reset();
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(alpha * 0.17f));
            tmp.set(px, py, px + pw, py + pillH);
            c.drawRoundRect(tmp, prad, prad, p);
            reset();
            p.setStyle(Paint.Style.STROKE);
            float sw = Math.max(1f, r.height() * 0.0038f);
            p.setStrokeWidth(sw);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(alpha * 0.30f));
            float in = sw / 2f;
            tmp.set(px + in, py + in, px + pw - in, py + pillH - in);
            c.drawRoundRect(tmp, Math.max(0f, prad - in), Math.max(0f, prad - in), p);
            float x = px + padX;
            if (gp > 0) {
                Glyphs.draw(c, glyph, x, py + (pillH - gp) * 0.5f, gp, alpha(0xF4F8FF, alpha));
                x += gp + gap;
            }
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(r.height() * 0.058f);
            p.setColor(alpha(0xFFFFFFFF, alpha));
            p.getFontMetrics(fm);
            c.drawText(lab, x, py + pillH / 2f - (fm.ascent + fm.descent) / 2f, p);
            reset();
        }

        private String condition(int g) {
            switch (g) {
                case Glyphs.SUN: return "Sunny";
                case Glyphs.MOON: return "Clear";
                case Glyphs.SUN_CLOUD:
                case Glyphs.MOON_CLOUD: return "Partly Cloudy";
                case Glyphs.RAIN: return "Rain";
                case Glyphs.DRIZZLE: return "Drizzle";
                case Glyphs.SNOW: return "Snow";
                case Glyphs.STORM: return "Thunderstorms";
                case Glyphs.FOG: return "Foggy";
                default: return "Cloudy";
            }
        }

        private void musicWidget(Canvas c, RectF r) {
            Bitmap art = data == null ? null : data.songArt();
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            boolean has = title != null && !title.isEmpty();
            card(c, r, 0xFF1C1C1E);
            float pad = r.width() * 0.08f, as = r.height() * 0.46f;
            RectF ar = new RectF(r.left + pad, r.top + pad, r.left + pad + as, r.top + pad + as);
            cover(c, ar, as * 0.12f, has ? art : null, null, 0);
            // playing bars, top-right like iOS
            if (has && data.playing()) {
                reset();
                p.setColor(0xFFFF375F);
                float bw = r.width() * 0.018f, bx = r.right - pad - bw * 7, by = r.top + pad + r.height() * 0.08f;
                double t = SystemClock.uptimeMillis() / 180.0;
                for (int i = 0; i < 4; i++) {
                    float bh = r.height() * (0.03f + 0.05f * (float) Math.abs(Math.sin(t + i * 1.7)));
                    c.drawRoundRect(new RectF(bx + i * bw * 1.8f, by - bh, bx + i * bw * 1.8f + bw, by), bw / 2, bw / 2, p);
                }
                postInvalidateDelayed(120);
            }
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(r.height() * 0.075f);
            p.setColor(0xFFFFFFFF);
            String tt = has ? title : "Not Playing";
            fitWidth(tt, r.width() - 2 * pad);
            c.drawText(ellipsize(tt, r.width() - 2 * pad), r.left + pad, r.bottom - pad - r.height() * 0.11f, p);
            p.setTypeface(Ui.MED);
            p.setTextSize(r.height() * 0.06f);
            p.setColor(0x99FFFFFF);
            String sub = has ? (artist == null ? "" : artist) : "Music";
            c.drawText(ellipsize(sub, r.width() - 2 * pad), r.left + pad, r.bottom - pad - r.height() * 0.02f, p);
        }

        private String ellipsize(String t, float max) {
            if (p.measureText(t) <= max) return t;
            while (t.length() > 1 && p.measureText(t + "…") > max) t = t.substring(0, t.length() - 1);
            return t + "…";
        }
    }
}
