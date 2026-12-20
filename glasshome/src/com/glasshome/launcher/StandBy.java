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
import android.graphics.RadialGradient;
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
            LOCK = 9, LOCK_ART = 10, BLANK = 11, LYRICS = 12, COUNT = 13;
    static final String[] NAMES = {"Widgets", "Photos", "Digital", "Analog", "World", "Solar", "Float", "Black", "Music",
            "Lock Screen (Black)", "Lock Screen (Album)", "Blank", "Lyrics"};
    static final int CLOCKS = 11;

    static boolean isClock(int s) { return s >= DIGITAL; }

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
    static final String[] BRIGHT = {"Minimum", "Low", "Medium", "Unchanged"};
    /** Lowest step stays above 0: on this unit a near-zero value turns the backlight fully off (a "dead" screen). */
    // Floor above ~0 so head-unit firmware does not treat the panel as "off" and yank the launcher away.
    static final float[] BRIGHT_VALUES = {0.06f, 0.12f, 0.35f, -1f};
    static final String[] BLACK_LEVEL_NAMES = {"Barely visible", "Dim", "Soft", "Clear"};
    /** Plain greys only, no colour at all. */
    static final int[] BLACK_LEVELS = {0xFF303033, 0xFF48484C, 0xFF66666B, 0xFF9A9AA0};
    /** No red any more: at night the faces just get dimmer, following Glass Home's Dark mode. */
    static final String[] NIGHT = {"Off", "With Dark mode", "Always"};

    static Opt[] options(int style) {
        Opt bright = new Opt("bright", "Screen brightness", 3, BRIGHT);
        Opt night = new Opt("night", "Dim at night", 1, NIGHT);
        switch (style) {
            case DIGITAL: return new Opt[]{new Opt("color", "Colour", 0, COLOR_NAMES), night, bright};
            case ANALOG: return new Opt[]{new Opt("color", "Accent", 1, COLOR_NAMES), night, bright};
            case FLOAT: return new Opt[]{new Opt("color", "Colour", 3, COLOR_NAMES), night, bright};
            case BLACK: return new Opt[]{new Opt("level", "Digit brightness", 2, BLACK_LEVEL_NAMES),
                    new Opt("date", "Date", 0, "On", "Off"),
                    new Opt("size", "Size", 1, "Small", "Medium", "Large"),
                    new Opt("bright", "Screen brightness", 0, BRIGHT)};
            case MUSIC:
            case LOCK_ART: return new Opt[]{night, new Opt("bright", "Screen brightness", 1, BRIGHT)};
            // the black lock screen keeps the screen lit enough to read: at "Minimum" this panel's backlight is all but off
            case LOCK: return new Opt[]{new Opt("night", "Dim at night", 0, NIGHT), new Opt("bright", "Screen brightness", 1, BRIGHT)};
            case BLANK: return new Opt[]{new Opt("bright", "Screen brightness", 0, BRIGHT)};
            // dark like the black lock screen, screen dimmed ("Low") but the words easy to read
            case LYRICS: return new Opt[]{new Opt("script", "Lyrics in", 0, Lyrics.SCRIPT_NAMES),
                    new Opt("night", "Dim at night", 0, NIGHT), new Opt("bright", "Screen brightness", 1, BRIGHT)};
            default: return new Opt[]{night, bright};
        }
    }

    private static SharedPreferences prefs;

    static void init(Context c) {
        if (prefs == null) prefs = c.getApplicationContext().getSharedPreferences("standby2", Context.MODE_PRIVATE);
    }

    static int defaultStyle() { int s = prefs.getInt("default", DIGITAL); return s >= 0 && s < COUNT ? s : DIGITAL; }
    static void setDefault(int s) { prefs.edit().putInt("default", s).apply(); }
    static int lastClock() { int s = prefs.getInt("clock", DIGITAL); return isClock(s) ? s : DIGITAL; }
    static void setLastClock(int s) { if (isClock(s)) prefs.edit().putInt("clock", s).apply(); }
    static int widget(int side) { return prefs.getInt("w" + side, 0); }
    static void setWidget(int side, int v) { prefs.edit().putInt("w" + side, v).apply(); }

    /** Black's first version saved too-dark choices; its settings start fresh under new names. */
    private static String pref(int style, String key) {
        return style == BLACK ? style + ".v3." + key : style == LOCK ? style + ".v2." + key : style + "." + key;
    }

    static int get(int style, String key) {
        for (Opt o : options(style)) if (o.key.equals(key)) return prefs.getInt(pref(style, key), o.def);
        return 0;
    }

    static void cycle(int style, Opt o) {
        prefs.edit().putInt(pref(style, o.key), (get(style, o.key) + 1) % o.values.length).apply();
    }

    static void set(int style, String key, int v) { prefs.edit().putInt(pref(style, key), v).apply(); }

    /**
     * The Screen Saver's order for swiping down (next) and up (previous): the clocks first, then the rest, and last
     * Blank: a completely black screen with nothing on it at all (no name, no dots, no hints).
     */
    static final int[] ORDER = {DIGITAL, ANALOG, WORLD, SOLAR, FLOAT, BLACK, LYRICS, MUSIC, LOCK, LOCK_ART, PHOTOS, WIDGETS, BLANK};

    static int orderIndex(int style) { for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == style) return i; return -1; }

    /** What swiping left / right changes on this face (its colour, digit brightness, lyrics script), or null. */
    static Opt variation(int style) {
        for (Opt o : options(style)) if ("color".equals(o.key) || "level".equals(o.key) || "script".equals(o.key)) return o;
        return null;
    }

    static float brightness(int style) { return BRIGHT_VALUES[get(style, "bright")]; }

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

    static final class ClockView extends View {
        int style;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint redLayer = new Paint();
        private final boolean is24;
        /** Small vertical page dots (iOS shows them while you flip faces / widgets): which, how many, until when. */
        private int dotsSide = -1, dotsIdx, dotsCount;
        private long dotsUntil;
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (!isShown() || style == BLANK) { postDelayed(this, 1000); return; }
                invalidate();
                boolean sweep = (style == ANALOG && get(ANALOG, "sec") == 0) || style == WIDGETS;
                // moving faces at 60 fps (next screen refresh); still clocks only once a second
                long d = sweep || style == FLOAT || style == LYRICS ? 16 : style == MUSIC || style == LOCK_ART ? 33 : 1000 - System.currentTimeMillis() % 1000 + 5;
                if (style == PHOTOS && SystemClock.uptimeMillis() - photoAt > 20000) nextPhoto(ClockView.this, 1, getWidth(), getHeight());
                postDelayed(this, d);
            }
        };

        ClockView(Context c, int style) {
            super(c);
            this.style = style;
            is24 = android.text.format.DateFormat.is24HourFormat(c);
            ColorMatrix m = new ColorMatrix();
            m.setScale(0.55f, 0.55f, 0.55f, 1f);              // same colours, just darker (no red)
            redLayer.setColorFilter(new ColorMatrixColorFilter(m));
        }

        void setStyle(int s) { style = s; if (s == PHOTOS) ensurePhoto(); invalidate(); }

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
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick); }

        private String fmt(String pattern, Date d, TimeZone z) {
            SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.ENGLISH);
            if (z != null) f.setTimeZone(z);
            return f.format(d);
        }

        private String time(Date d) { return fmt(is24 ? "H:mm" : "h:mm", d, null); }

        private void reset() {
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setStrokeWidth(0);
            p.setShadowLayer(0, 0, 0, 0);
            p.setTextAlign(Paint.Align.LEFT);
            p.setLetterSpacing(0);
            p.setAlpha(255);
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
            Paint.FontMetrics m = p.getFontMetrics();
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(t, cx, cy - (m.ascent + m.descent) / 2f, p);
            p.setTextAlign(Paint.Align.LEFT);
        }

        /** Height of digits (cap height) for the current paint. */
        private float capH() {
            android.graphics.Rect r = new android.graphics.Rect();
            p.getTextBounds("0", 0, 1, r);
            return r.height();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            Date now = new Date();
            boolean red = night(style);
            if (red) c.saveLayer(0, 0, w, h, redLayer);
            reset();
            p.setColor(0xFF000000);
            c.drawRect(0, 0, w, h, p);
            switch (style) {
                case WIDGETS: widgets(c, w, h, now); break;
                case PHOTOS: photos(c, w, h, now); break;
                case DIGITAL: digital(c, w, h, now); break;
                case ANALOG: analogFace(c, w, h, now); break;
                case WORLD: world(c, w, h, now); break;
                case SOLAR: solar(c, w, h, now); break;
                case FLOAT: floatFace(c, w, h, now); break;
                case BLACK: blackFace(c, w, h, now); break;
                case MUSIC: musicFace(c, w, h, now); break;
                case LOCK: lockFace(c, w, h, now, false); break;
                case LOCK_ART: lockFace(c, w, h, now, true); break;
                case BLANK: break;                                   // nothing at all: a plain black screen
                case LYRICS: lyricsFace(c, w, h, now); break;
            }
            dots(c, w, h);
            if (red) c.restore();
        }

        // ---------------------------------------------------- small shared bits

        /** "Mon 23" + weather, the line iOS puts above the big clock. */
        private void infoLine(Canvas c, float x, float y, float size, int color, Date now) {
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(size);
            p.setColor(color);
            String d = fmt("EEE d", now, null);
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

        // ---------------------------------------------------- Digital

        private void digital(Canvas c, float w, float h, Date now) {
            int col = accent(style);
            String t = time(now);
            rounded(h * 0.80f);
            fitWidth(t, w * 0.92f);
            float cap = capH();
            float base = h * 0.90f, top = base - cap;
            p.setShader(new LinearGradient(0, top, 0, base, Icons.lighten(col, 0.30f), col, Shader.TileMode.CLAMP));
            p.setColor(col);
            float tw = p.measureText(t), x = (w - tw) / 2f;
            big(c, t, x, base);
            infoLine(c, x + h * 0.01f, Math.max(h * 0.12f, top - h * 0.05f), h * 0.068f, (col & 0x00FFFFFF) | 0xE6000000, now);
        }

        // ---------------------------------------------------- Analog

        private void analogFace(Canvas c, float w, float h, Date now) {
            int col = accent(style);
            float cx = w / 2f, cy = h / 2f, r = h * 0.47f;
            reset();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 60; i++) {
                if (i % 5 == 0) continue;
                double a = Math.PI * 2 * i / 60;
                p.setColor(0x55FFFFFF);
                p.setStrokeWidth(r * 0.012f);
                c.drawLine(cx + (float) Math.sin(a) * r * 0.93f, cy - (float) Math.cos(a) * r * 0.93f,
                        cx + (float) Math.sin(a) * r * 0.98f, cy - (float) Math.cos(a) * r * 0.98f, p);
            }
            reset();
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(r * 0.2f);
            p.setColor(0xFFFFFFFF);
            for (int i = 1; i <= 12; i++) {
                double a = Math.PI * 2 * i / 12;
                center(c, String.valueOf(i), cx + (float) Math.sin(a) * r * 0.80f, cy - (float) Math.cos(a) * r * 0.80f);
            }
            Calendar k = Calendar.getInstance();
            k.setTime(now);
            // seconds with their fraction: the second hand sweeps smoothly like the iPhone, no tick
            float s = k.get(Calendar.SECOND) + k.get(Calendar.MILLISECOND) / 1000f, m = k.get(Calendar.MINUTE) + s / 60f, hr = k.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, hr / 12f, r * 0.50f, r * 0.055f, 0xFFFFFFFF, true);
            hand(c, cx, cy, m / 60f, r * 0.80f, r * 0.04f, 0xFFFFFFFF, true);
            hand(c, cx, cy, s / 60f, r * 0.88f, r * 0.014f, col, false);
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
            p.setColor(col);
            c.drawText(fmt("EEE", now, null).toUpperCase(Locale.ENGLISH), w * 0.05f, h * 0.13f, p);
            p.setColor(0xFFFFFFFF);
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(h * 0.11f);
            c.drawText(fmt("d", now, null), w * 0.05f, h * 0.25f, p);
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
                    p.setColor(cos > 0.05 ? 0xFF8E8E93 : cos > -0.05 ? 0xFF5A5A5E : 0xFF3A3A3C);
                    c.drawCircle(m.left + (i + 0.5f) * cw, m.top + (j + 0.5f) * ch, dr, p);
                }
            }
            // where we are (from the time zone; the car has no fixed home)
            float[] ll = here();
            float px = m.left + (ll[1] + 180f) / 360f * m.width(), py = m.top + (80f - ll[0]) / 138f * m.height();
            p.setShader(new RadialGradient(px, py, dr * 7, 0x99FF9F0A, 0x00FF9F0A, Shader.TileMode.CLAMP));
            c.drawCircle(px, py, dr * 7, p);
            p.setShader(null);
            p.setColor(0xFFFF9F0A);
            c.drawCircle(px, py, dr * 1.8f, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(px, py, dr * 0.8f, p);
            // big time bottom-left, place above it
            reset();
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(h * 0.30f);
            p.setColor(0xFFFFFFFF);
            float base = h * 0.95f;
            big(c, time(now), w * 0.045f, base);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.055f);
            p.setColor(0xFFFF9F0A);
            String place = data == null ? "" : data.place();
            if (place == null || place.isEmpty()) {
                String id = TimeZone.getDefault().getID();
                place = id.contains("/") ? id.substring(id.lastIndexOf('/') + 1).replace('_', ' ') : "Local";
                if ("Calcutta".equals(place) || "Kolkata".equals(place)) place = "India";
            }
            c.drawText(place, w * 0.05f, base - h * 0.245f, p);
            p.setColor(0x99FFFFFF);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(fmt("EEEE, d MMMM", now, null), w * 0.955f, base - h * 0.02f, p);
        }

        private float[] here() {
            String id = TimeZone.getDefault().getID();
            if (id.equals("Asia/Kolkata") || id.equals("Asia/Calcutta")) return new float[]{23f, 78f};
            float lon = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3600000f * 15f;
            return new float[]{25f, Math.max(-179, Math.min(179, lon))};
        }

        // ---------------------------------------------------- Solar

        private void solar(Canvas c, float w, float h, Date now) {
            Calendar k = Calendar.getInstance();
            k.setTime(now);
            float hr = k.get(Calendar.HOUR_OF_DAY) + k.get(Calendar.MINUTE) / 60f;
            boolean day = hr >= 6 && hr < 18.5f;
            float f = day ? (hr - 6) / 12.5f : 0.5f;
            float sx = w * (0.12f + 0.76f * f);
            float lift = day ? (float) Math.sin(Math.PI * f) : 0f;
            float sy = h * (1.02f - 0.25f * lift), rad = h * 0.95f;
            int[] cols = day
                    ? new int[]{0xFFFFF4D6, 0xFFFFD66B, 0xFFFF9F0A, 0x99FF453A, 0x00FF453A}
                    : new int[]{0xFFB7B5FF, 0xFF6E6BF0, 0xCC3A2F9E, 0x661C1640, 0x001C1640};
            reset();
            p.setShader(new RadialGradient(sx, sy, rad, cols, new float[]{0f, 0.12f, 0.32f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            reset();
            p.setTypeface(Ui.D_MED);
            p.setTextSize(h * 0.36f);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(h * 0.03f, 0, 0, 0x40000000);
            big(c, time(now), w * 0.05f, h * 0.48f);
            infoLine(c, w * 0.055f, h * 0.13f, h * 0.065f, 0xE6FFFFFF, now);
        }

        // ---------------------------------------------------- Float

        private void floatFace(Canvas c, float w, float h, Date now) {
            int col = accent(style);
            String hh = fmt(is24 ? "H" : "h", now, null), mm = fmt("mm", now, null);
            String digits = hh + mm;
            int n = digits.length();
            rounded(h * 0.98f);
            float dw = p.measureText("0"), step = dw * 0.70f, total = step * (n - 1) + dw + step * 0.25f;
            if (total > w * 0.96f) { float sc = w * 0.96f / total; p.setTextSize(p.getTextSize() * sc); p.setStrokeWidth(p.getTextSize() * 0.045f); dw *= sc; step *= sc; total *= sc; }
            float cap = capH(), x = (w - total) / 2f, base = (h + cap) / 2f;
            double t = SystemClock.uptimeMillis() / 1000.0;
            int[] shades = {Icons.lighten(col, 0.45f), Icons.lighten(col, 0.15f), col, darken(col, 0.25f)};
            for (int i = 0; i < n; i++) {
                if (i == hh.length()) x += step * 0.25f;
                float bob = (float) Math.sin(t * 0.8 + i * 1.3) * h * 0.012f;
                float rot = (float) Math.sin(t * 0.5 + i * 2.1) * 3f + (i % 2 == 0 ? -4f : 4f);
                c.save();
                c.rotate(rot, x + dw / 2f, base - cap / 2f);
                p.setShader(null);
                p.setColor((shades[i % shades.length] & 0x00FFFFFF) | 0xEE000000);
                big(c, String.valueOf(digits.charAt(i)), x, base + bob);
                c.restore();
                x += step;
            }
        }

        // ---------------------------------------------------- Black: pure black, thin grey time, as little light as possible

        private void blackFace(Canvas c, float w, float h, Date now) {
            int grey = BLACK_LEVELS[get(style, "level")];
            float[] sizes = {0.22f, 0.32f, 0.44f};
            Calendar k = Calendar.getInstance();
            k.setTime(now);
            // drift a little every minute so the same pixels are never lit for hours
            int step = k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE);
            float dx = (float) Math.sin(step * 0.7) * w * 0.06f, dy = (float) Math.cos(step * 0.45) * h * 0.06f;
            reset();
            p.setTypeface(Ui.D_LIGHT);                      // thin strokes vanish on this dim panel; light stays readable
            p.setTextSize(h * sizes[get(style, "size")]);
            p.setColor(grey);
            String t = time(now);
            boolean date = get(style, "date") == 0;
            float cap = capH(), tw = p.measureText(t);
            float base = h / 2f + cap / 2f + dy - (date ? h * 0.03f : 0);
            big(c, t, (w - tw) / 2f + dx, base);
            if (date) {
                reset();
                p.setTypeface(Ui.REG);
                p.setTextSize(h * 0.04f);
                p.setColor(grey);
                p.setAlpha(170);
                center(c, fmt("EEE d MMM", now, null).toUpperCase(Locale.ENGLISH), w / 2f + dx, base + h * 0.09f);
            }
        }

        // ---------------------------------------------------- Music: pitch black, plain time left, Apple Music style player right

        private final RectF[] hit = {new RectF(), new RectF(), new RectF()};
        private final RectF volBar = new RectF(), seekBar = new RectF();
        private float volShown = -1f, seekShown = -1f;
        private long volHoldUntil;

        private void bar(Canvas c, RectF r, float f, int track, int fill) {
            reset();
            float rad = r.height() / 2f;
            p.setColor(track);
            c.drawRoundRect(r, rad, rad, p);
            if (f > 0) {
                p.setColor(fill);
                c.drawRoundRect(new RectF(r.left, r.top, r.left + r.width() * Math.min(1f, f), r.bottom), rad, rad, p);
            }
        }

        private final Mesh mesh = new Mesh();

        private void musicFace(Canvas c, float w, float h, Date now) {
            final int white = 0xFFFFFFFF, soft = 0xB3FFFFFF, faint = 0x99FFFFFF, track = 0x40FFFFFF, fill = 0xF2FFFFFF;
            Bitmap art = data == null ? null : data.songArt();
            String title = data == null ? "" : data.songTitle(), artist = data == null ? "" : data.songArtist();
            boolean has = title != null && !title.isEmpty();

            // Apple Music's living background in the cover's colours, kept dim: it's a screensaver
            mesh.setArt(has ? art : null);
            mesh.drawFast(c, w, h, 0.62f);

            // left half: the time, plain
            reset();
            p.setTypeface(Ui.D_MED);
            p.setColor(0xF2FFFFFF);
            p.setTextSize(h * 0.30f);
            String t = time(now);
            fitWidth(t, w * 0.42f);
            float cap = capH(), lx = w * 0.27f;
            p.setTextAlign(Paint.Align.CENTER);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), lx, h * 0.5f + cap / 2f - h * 0.04f, textPath);
            c.drawPath(textPath, p);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.045f);
            p.setColor(soft);
            center(c, fmt("EEEE, d MMMM", now, null), lx, h * 0.5f + cap / 2f + h * 0.06f);

            // right half, Apple Music order: cover, title, timeline, controls, volume
            float rx = w * 0.73f, half = w * 0.19f, as = h * 0.33f, top = h * 0.06f;
            RectF ar = new RectF(rx - as / 2f, top, rx + as / 2f, top + as);
            float rad = as * 0.07f;
            reset();
            for (int i = 3; i >= 1; i--) {                      // soft shadow under the cover
                p.setColor((0x14 << 24));
                float g = i * h * 0.01f;
                c.drawRoundRect(new RectF(ar.left - g, ar.top + g * 1.6f - g, ar.right + g, ar.bottom + g * 1.6f), rad + g, rad + g, p);
            }
            if (has && art != null) {
                android.graphics.BitmapShader sh = new android.graphics.BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix mx = new Matrix();
                float sc = Math.max(as / art.getWidth(), as / art.getHeight());
                mx.setScale(sc, sc);
                mx.postTranslate(ar.left - (art.getWidth() * sc - as) / 2f, ar.top - (art.getHeight() * sc - as) / 2f);
                sh.setLocalMatrix(mx);
                p.setShader(sh);
            } else p.setColor(0x33FFFFFF);
            c.drawRoundRect(ar, rad, rad, p);
            if (!has || art == null) { float g = as * 0.4f; Glyphs.draw(c, Glyphs.MUSIC, rx - g / 2f, ar.centerY() - g / 2f, g, 0x99FFFFFF); }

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
                Glyphs.draw(c, glyphs[i], cx - sz / 2f, cy - sz / 2f, sz, white);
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
            center(c, fmt("EEEE, d MMMM", now, null), w / 2f, h * 0.06f);
            reset();
            p.setTypeface(Ui.D_BOLD);
            p.setTextSize(h * 0.15f);
            String t = time(now);
            float cap = capH(), base = h * 0.095f + cap;
            p.setShader(new LinearGradient(0, base - cap, 0, base, 0xE6FFFFFF, 0x8CFFFFFF, Shader.TileMode.CLAMP));
            p.setTextAlign(Paint.Align.CENTER);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), w / 2f, base, textPath);
            c.drawPath(textPath, p);

            // the small player on the right
            float top = base + h * 0.07f;
            RectF card = new RectF(w * 0.69f, top, w - side, h * 0.96f);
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
            c.save();
            c.clipRect(area.left - side * 0.5f, area.top, area.right, area.bottom);
            for (int i = 0; i < lyLayouts.size(); i++) {
                float y = focus + lyTop.get(i) - lyScroll;
                android.text.StaticLayout sl = lyLayouts.get(i);
                if (y + sl.getHeight() < area.top || y > area.bottom) continue;
                int d = Math.abs(i - cur);
                int alpha = !lySynced ? (d == 0 ? 200 : 110) : d == 0 ? 255 : d == 1 ? 105 : d == 2 ? 75 : 55;
                float edge = Math.min(1f, Math.min((y + sl.getHeight() - area.top) / (h * 0.08f), (area.bottom - y) / (h * 0.12f)));
                tp.setColor(0xFFFFFF | (Math.round(alpha * Math.max(0f, edge)) << 24));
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
            reset();
            p.setColor(0xFF161618);
            float cr = h * 0.045f;
            c.drawRoundRect(card, cr, cr, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, h * 0.0015f));
            p.setColor(0x1FFFFFFF);
            c.drawRoundRect(card, cr, cr, p);

            float pad = h * 0.03f, as = Math.min(card.width() - pad * 2, h * 0.26f);
            RectF ar = new RectF(card.centerX() - as / 2f, card.top + pad, card.centerX() + as / 2f, card.top + pad + as);
            reset();
            if (has && art != null) {
                BitmapShader sh = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix mx = new Matrix();
                float sc = Math.max(as / art.getWidth(), as / art.getHeight());
                mx.setScale(sc, sc);
                mx.postTranslate(ar.left - (art.getWidth() * sc - as) / 2f, ar.top - (art.getHeight() * sc - as) / 2f);
                sh.setLocalMatrix(mx);
                p.setShader(sh);
            } else p.setColor(0x33FFFFFF);
            c.drawRoundRect(ar, as * 0.08f, as * 0.08f, p);
            if (!has || art == null) { float g = as * 0.4f; Glyphs.draw(c, Glyphs.MUSIC, ar.centerX() - g / 2f, ar.centerY() - g / 2f, g, 0x99FFFFFF); }

            float tw = card.width() - pad * 2;
            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(h * 0.034f);
            p.setColor(0xFFFFFFFF);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(ellipsize(has ? title : "Not Playing", tw), card.centerX(), ar.bottom + h * 0.055f, p);
            p.setTypeface(Ui.MED);
            p.setTextSize(h * 0.027f);
            p.setColor(0xB3FFFFFF);
            c.drawText(ellipsize(has && artist != null ? artist : "", tw), card.centerX(), ar.bottom + h * 0.095f, p);

            float sy = ar.bottom + h * 0.14f, th = h * 0.008f;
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

            float cy = sy + h * 0.095f, g = h * 0.05f, gap = card.width() * 0.3f;
            boolean playing = data != null && data.playing();
            int[] glyphs = {Glyphs.PREV, playing ? Glyphs.PAUSE : Glyphs.PLAY, Glyphs.NEXT};
            for (int i = 0; i < 3; i++) {
                float bx = card.centerX() + (i - 1) * gap, sz = i == 1 ? g * 1.25f : g;
                Glyphs.draw(c, glyphs[i], bx - sz / 2f, cy - sz / 2f, sz, 0xFFFFFFFF);
                hit[i].set(bx - gap / 2f, cy - h * 0.05f, bx + gap / 2f, cy + h * 0.05f);
            }

            float vy = Math.min(card.bottom - pad, cy + h * 0.085f), sp = h * 0.03f;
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
            if (artBg) { mesh.setArt(has ? art : null); mesh.drawFast(c, w, h, 0.8f); }        // else: pitch black (cleared already)

            // date, then the big time (macOS 26 style: heavy, glassy white)
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.045f);
            p.setColor(artBg ? 0xE6FFFFFF : 0xB3FFFFFF);
            center(c, fmt("EEEE, d MMMM", now, null), w / 2f, h * 0.09f);
            reset();
            p.setTypeface(Ui.D_BOLD);
            p.setTextSize(h * 0.30f);
            String t = time(now);
            fitWidth(t, w * 0.6f);
            float cap = capH(), base = h * 0.13f + cap + h * 0.03f;
            p.setShader(new LinearGradient(0, base - cap, 0, base, artBg ? 0xF2FFFFFF : 0xE6FFFFFF, artBg ? 0xB3FFFFFF : 0x99FFFFFF, Shader.TileMode.CLAMP));
            p.setTextAlign(Paint.Align.CENTER);
            textPath.reset();
            p.getTextPath(t, 0, t.length(), w / 2f, base, textPath);
            c.drawPath(textPath, p);

            // the music card (macOS Now Playing widget)
            float cw = Math.min(w * 0.5f, h * 0.95f), ch = h * 0.42f, cx = w / 2f, top = base + h * 0.06f;
            RectF card = new RectF(cx - cw / 2f, top, cx + cw / 2f, Math.min(h * 0.97f, top + ch));
            reset();
            p.setColor(artBg ? 0x38FFFFFF : 0xFF161618);
            float cr = h * 0.05f;
            c.drawRoundRect(card, cr, cr, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, h * 0.0015f));
            p.setColor(artBg ? 0x40FFFFFF : 0x1FFFFFFF);
            c.drawRoundRect(card, cr, cr, p);

            float pad = h * 0.035f, as = h * 0.11f;
            RectF ar = new RectF(card.left + pad, card.top + pad, card.left + pad + as, card.top + pad + as);
            reset();
            if (has && art != null) {
                android.graphics.BitmapShader sh = new android.graphics.BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix mx = new Matrix();
                float sc = Math.max(as / art.getWidth(), as / art.getHeight());
                mx.setScale(sc, sc);
                mx.postTranslate(ar.left - (art.getWidth() * sc - as) / 2f, ar.top - (art.getHeight() * sc - as) / 2f);
                sh.setLocalMatrix(mx);
                p.setShader(sh);
            } else p.setColor(0x33FFFFFF);
            c.drawRoundRect(ar, as * 0.14f, as * 0.14f, p);
            if (!has || art == null) { float g = as * 0.45f; Glyphs.draw(c, Glyphs.MUSIC, ar.centerX() - g / 2f, ar.centerY() - g / 2f, g, 0x99FFFFFF); }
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
                Glyphs.draw(c, glyphs[i], bx - sz / 2f, cy - sz / 2f, sz, 0xFFFFFFFF);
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

        private void photos(Canvas c, float w, float h, Date now) {
            reset();
            if (photo != null) {
                float a = Math.min(1f, (SystemClock.uptimeMillis() - photoAt) / 900f);
                if (a < 1f && photoPrev != null) { c.drawBitmap(photoPrev, 0, 0, null); postInvalidateOnAnimation(); }
                p.setAlpha(Math.round(a * 255));
                c.drawBitmap(photo, 0, 0, p);
                p.setAlpha(255);
            } else {
                p.setShader(new LinearGradient(0, 0, w, h, 0xFF2C3E50, 0xFF4CA1AF, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                reset();
                p.setTypeface(Ui.MED);
                p.setTextSize(h * 0.04f);
                p.setColor(0xB3FFFFFF);
                center(c, "Add photos to the GlassHome/photos folder", w / 2f, h * 0.9f);
            }
            reset();
            p.setShader(new LinearGradient(0, 0, 0, h * 0.5f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.5f, p);
            reset();
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTypeface(Ui.SEMI);
            p.setTextSize(h * 0.06f);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(h * 0.01f, 0, h * 0.003f, 0x66000000);
            c.drawText(fmt("EEEE, d MMMM", now, null), w * 0.95f, h * 0.12f, p);
            p.setTypeface(Ui.D_SEMI);
            p.setTextSize(h * 0.26f);
            c.drawText(time(now), w * 0.955f, h * 0.36f, p);
        }

        // ---------------------------------------------------- Widgets

        /**
         * Four widgets, never stretched: clock, calendar and weather as equal squares on top; the music player
         * runs the full width underneath. Centred on any screen.
         */
        private void widgets(Canvas c, float w, float h, Date now) {
            float g = Math.min(w, h) * 0.035f;
            float sz = Math.min((w * 0.94f - 2 * g) / 3f, (h * 0.9f - g) / 1.6f);     // square side; music is 0.6 of it tall
            float total = 3 * sz + 2 * g, mh = sz * 0.6f;
            float x0 = (w - total) / 2f, y0 = (h - (sz + g + mh)) / 2f;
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
            reset();
            if (has && art != null) {
                android.graphics.BitmapShader sh = new android.graphics.BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix mx = new Matrix();
                float sc = Math.max(as / art.getWidth(), as / art.getHeight());
                mx.setScale(sc, sc);
                mx.postTranslate(ar.left - (art.getWidth() * sc - as) / 2f, ar.top - (art.getHeight() * sc - as) / 2f);
                sh.setLocalMatrix(mx);
                p.setShader(sh);
            } else p.setShader(new LinearGradient(0, ar.top, 0, ar.bottom, 0xFFFB5C74, 0xFFFA233B, Shader.TileMode.CLAMP));
            c.drawRoundRect(ar, as * 0.12f, as * 0.12f, p);
            if (!has || art == null) { float gl = as * 0.45f; Glyphs.draw(c, Glyphs.MUSIC, ar.centerX() - gl / 2f, ar.centerY() - gl / 2f, gl, 0xFFFFFFFF); }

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
                Glyphs.draw(c, glyphs[i], x - sz / 2f, cy - sz / 2f, sz, 0xFFFFFFFF);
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
            reset();
            if (has && art != null) {
                android.graphics.BitmapShader sh = new android.graphics.BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix mx = new Matrix();
                float sc = Math.max(as / art.getWidth(), as / art.getHeight());
                mx.setScale(sc, sc);
                mx.postTranslate(ar.left - (art.getWidth() * sc - as) / 2f, ar.top - (art.getHeight() * sc - as) / 2f);
                sh.setLocalMatrix(mx);
                p.setShader(sh);
            } else p.setShader(new LinearGradient(0, ar.top, 0, ar.bottom, 0xFFFB5C74, 0xFFFA233B, Shader.TileMode.CLAMP));
            c.drawRoundRect(ar, as * 0.1f, as * 0.1f, p);
            if (!has || art == null) { float g = as * 0.45f; Glyphs.draw(c, Glyphs.MUSIC, ar.centerX() - g / 2f, ar.centerY() - g / 2f, g, 0xFFFFFFFF); }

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
                Glyphs.draw(c, glyphs[i], bx - sz / 2f, cy - sz / 2f, sz, 0xFFFFFFFF);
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
            reset();
            p.setColor(color);
            float rad = cornerR > 0 ? cornerR : r.height() * 0.11f;
            c.drawRoundRect(r, rad, rad, p);
        }

        private void clockWidget(Canvas c, RectF r, Date now) {
            card(c, r, 0xFF1C1C1E);
            float cx = r.centerX(), cy = r.centerY(), rad = Math.min(r.width(), r.height()) * 0.42f;
            reset();
            p.setColor(0xFF000000);
            c.drawCircle(cx, cy, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 60; i++) {
                if (i % 5 == 0) continue;
                double a = Math.PI * 2 * i / 60;
                p.setColor(0x4DFFFFFF);
                p.setStrokeWidth(rad * 0.012f);
                c.drawLine(cx + (float) Math.sin(a) * rad * 0.90f, cy - (float) Math.cos(a) * rad * 0.90f,
                        cx + (float) Math.sin(a) * rad * 0.95f, cy - (float) Math.cos(a) * rad * 0.95f, p);
            }
            reset();
            p.setTypeface(Ui.D_MED);
            p.setTextSize(rad * 0.2f);
            p.setColor(0xFFFFFFFF);
            for (int i = 1; i <= 12; i++) {
                double a = Math.PI * 2 * i / 12;
                center(c, String.valueOf(i), cx + (float) Math.sin(a) * rad * 0.76f, cy - (float) Math.cos(a) * rad * 0.76f);
            }
            Calendar k = Calendar.getInstance();
            k.setTime(now);
            // seconds with their fraction: the second hand sweeps smoothly like the iPhone, no tick
            float s = k.get(Calendar.SECOND) + k.get(Calendar.MILLISECOND) / 1000f, m = k.get(Calendar.MINUTE) + s / 60f, hr = k.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, hr / 12f, rad * 0.48f, rad * 0.06f, 0xFFFFFFFF, true);
            hand(c, cx, cy, m / 60f, rad * 0.76f, rad * 0.045f, 0xFFFFFFFF, true);
            hand(c, cx, cy, s / 60f, rad * 0.84f, rad * 0.016f, 0xFFFF9F0A, false);
            reset();
            p.setColor(0xFFFF9F0A);
            c.drawCircle(cx, cy, rad * 0.035f, p);
            p.setColor(0xFF000000);
            c.drawCircle(cx, cy, rad * 0.014f, p);
        }

        private void calendarWidget(Canvas c, RectF r, Date now) {
            card(c, r, 0xFF1C1C1E);
            float pad = r.width() * 0.08f;
            RectF in = new RectF(r.left + pad, r.top + pad, r.right - pad, r.bottom - pad * 0.8f);
            Calendar k = Calendar.getInstance();
            int today = k.get(Calendar.DAY_OF_MONTH);
            reset();
            p.setTypeface(Ui.BOLD);
            p.setTextSize(in.height() * 0.075f);
            p.setColor(0xFFFF453A);
            p.setLetterSpacing(0.02f);
            c.drawText(new SimpleDateFormat("MMMM", Locale.ENGLISH).format(k.getTime()).toUpperCase(Locale.ENGLISH), in.left, in.top + in.height() * 0.07f, p);
            String[] wd = {"S", "M", "T", "W", "T", "F", "S"};
            float cell = in.width() / 7f, y0 = in.top + in.height() * 0.21f;
            k.set(Calendar.DAY_OF_MONTH, 1);
            int first = k.get(Calendar.DAY_OF_WEEK) - 1, days = k.getActualMaximum(Calendar.DAY_OF_MONTH);
            int weeks = (first + days + 6) / 7;
            float row = (in.bottom - y0) / (weeks + 0.4f);
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(in.height() * 0.055f);
            p.setColor(0x8CFFFFFF);
            for (int i = 0; i < 7; i++) center(c, wd[i], in.left + cell * (i + 0.5f), y0);
            p.setTextSize(in.height() * 0.068f);
            for (int d = 1; d <= days; d++) {
                int idx = first + d - 1;
                float cx = in.left + cell * (idx % 7 + 0.5f), cy = y0 + row * (idx / 7 + 1);
                if (d == today) {
                    p.setColor(0xFFFF453A);
                    c.drawCircle(cx, cy, Math.min(cell, row) * 0.46f, p);
                    p.setTypeface(Ui.BOLD);
                    p.setColor(0xFFFFFFFF);
                } else {
                    p.setTypeface(Ui.SEMI);
                    p.setColor(idx % 7 == 0 || idx % 7 == 6 ? 0x8CFFFFFF : 0xFFFFFFFF);
                }
                center(c, String.valueOf(d), cx, cy);
            }
        }

        private void weatherWidget(Canvas c, RectF r) {
            float rad = cornerR > 0 ? cornerR : r.height() * 0.11f;
            reset();
            weatherScene.draw(c, r, rad, data == null || data.temp() == null || data.temp().isEmpty() ? Glyphs.CLOUD : data.weatherGlyph());
            float pad = r.width() * 0.08f;
            String temp = data == null ? "" : data.temp(), place = data == null ? "" : data.place();
            boolean known = temp != null && !temp.isEmpty();
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(r.height() * 0.07f);
            p.setColor(0xFFFFFFFF);
            c.drawText(place == null || place.isEmpty() ? "My Location" : place, r.left + pad, r.top + pad + r.height() * 0.05f, p);
            p.setTypeface(Ui.D_LIGHT);
            p.setTextSize(r.height() * 0.30f);
            c.drawText(known ? temp.replace("C", "").replace("°°", "°") : "--", r.left + pad * 0.85f, r.top + pad + r.height() * 0.36f, p);
            if (known) {
                float g = r.height() * 0.13f;
                Glyphs.draw(c, data.weatherGlyph(), r.left + pad, r.bottom - pad - g * 1.6f, g, 0xFFFFFFFF);
            }
            reset();
            p.setTypeface(Ui.SEMI);
            p.setTextSize(r.height() * 0.065f);
            p.setColor(0xFFFFFFFF);
            c.drawText(known ? condition(data.weatherGlyph()) : "Weather unavailable", r.left + pad, r.bottom - pad, p);
        }

        private final LiveWeather.Scene weatherScene = new LiveWeather.Scene();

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
            reset();
            if (has && art != null) {
                BitmapShader sh = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix mx = new Matrix();
                float sc = Math.max(as / art.getWidth(), as / art.getHeight());
                mx.setScale(sc, sc);
                mx.postTranslate(ar.left, ar.top);
                sh.setLocalMatrix(mx);
                p.setShader(sh);
            } else {
                p.setShader(new LinearGradient(0, ar.top, 0, ar.bottom, 0xFFFB5C74, 0xFFFA233B, Shader.TileMode.CLAMP));
            }
            c.drawRoundRect(ar, as * 0.12f, as * 0.12f, p);
            if (!has || art == null) { float g = as * 0.5f; Glyphs.draw(c, Glyphs.MUSIC, ar.centerX() - g / 2f, ar.centerY() - g / 2f, g, 0xFFFFFFFF); }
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
