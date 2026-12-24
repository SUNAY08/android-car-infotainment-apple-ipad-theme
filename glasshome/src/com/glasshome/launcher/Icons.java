package com.glasshome.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.util.HashMap;
import java.util.Locale;

/** iOS-style rounded-square icons: the app's own art for normal apps, a gradient tile with a white glyph for the unit's built-in apps. */
final class Icons {
    private static final HashMap<String, Bitmap> CACHE = new HashMap<>();
    /** Bundled fallback album art (square PNG). Loaded once from assets. */
    private static Bitmap PLACEHOLDER_SRC;
    private static final HashMap<Integer, Bitmap> PLACEHOLDER_SIZES = new HashMap<>();

    private Icons() {}

    /** iOS app-icon shape: a superellipse (continuous corners), not a plain rounded rectangle. */
    static Path squircle(float l, float t, float s) {
        Path p = new Path();
        float r = s / 2f, cx = l + r, cy = t + r;
        final int n = 120;
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n, co = Math.cos(a), si = Math.sin(a);
            float x = cx + (float) (r * Math.signum(co) * Math.pow(Math.abs(co), 2 / 5.0));
            float y = cy + (float) (r * Math.signum(si) * Math.pow(Math.abs(si), 2 / 5.0));
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        return p;
    }

    /** Apple-style tiles for system apps whatever company made them: 1 = Calendar, 2 = Clock, else a {glyph, colour} tile. */
    private static int systemKind(String pkg, String cls) {
        String k = (pkg + "/" + cls).toLowerCase(Locale.ROOT);
        if (k.contains("calendar")) return 1;
        if (k.contains("deskclock") || k.endsWith(".clock") || k.contains("/com.android.alarmclock")) return 2;
        return 0;
    }

    /** {glyph, colour} for a built-in app, or null to use the app's own icon. */
    static int[] builtIn(String pkg, String cls) {
        String low = pkg.toLowerCase(Locale.ROOT);
        if (low.endsWith(".settings") || low.equals("com.android.settings")) return new int[]{Glyphs.GEAR, 0xFF8E8E93};
        if (low.contains("camera")) return new int[]{Glyphs.CAMERA, 0xFF3A3A3C};
        if (low.contains("gallery") || low.endsWith(".photos")) return new int[]{Glyphs.PHOTO, 0xFF64D2FF};
        boolean unitApp = pkg.startsWith("com.tw.") || pkg.startsWith("com.dofun.") || pkg.startsWith("com.sprd")
                || pkg.startsWith("com.spreadtrum") || pkg.startsWith("com.android.");
        if (!unitApp || pkg.equals("com.android.chrome") || pkg.equals("com.android.vending")) return null;
        String k = (pkg + "/" + cls).toLowerCase(Locale.ROOT);
        if (k.contains("radio")) return new int[]{Glyphs.ANTENNA, 0xFFFF7A00};
        if (k.contains("com.tw.bt") || k.contains("phone") || k.contains("dial") || k.contains("call")) return new int[]{Glyphs.PHONE, 0xFF30D158};
        if (k.contains("com.tw.eq") || k.contains("equaliz") || k.contains("sound")) return new int[]{Glyphs.EQ, 0xFFFF453A};
        if (k.contains("video") || k.contains("movie")) return new int[]{Glyphs.VIDEO, 0xFF2C2C2E};
        if (k.contains("music") || k.contains("audio") || k.contains("media")) return new int[]{Glyphs.MUSIC, 0xFFFF375F};
        if (k.contains("photo") || k.contains("picture") || k.contains("gallery") || k.contains("image")) return new int[]{Glyphs.PHOTO, 0xFF64D2FF};
        if (k.contains("file") || k.contains("document")) return new int[]{Glyphs.FOLDER, 0xFF0A84FF};
        if (k.contains("aux")) return new int[]{Glyphs.AUX, 0xFF5E5CE6};
        if (k.contains("market") || k.contains("store")) return new int[]{Glyphs.BAG, 0xFF0A84FF};
        if (k.contains("camera") || k.contains("dvr") || k.contains("reverse")) return new int[]{Glyphs.CAMERA, 0xFF3A3A3C};
        if (k.contains("nav") || k.contains("gps")) return new int[]{Glyphs.NAV, 0xFF0A84FF};
        if (k.contains("car")) return new int[]{Glyphs.CAR, 0xFF1C2A3A};
        if (k.contains("setting")) return new int[]{Glyphs.GEAR, 0xFF8E8E93};
        return new int[]{Glyphs.APPS4, 0xFF48484A};
    }

    /** Low on memory: forget cached icons (screens keep the ones they show; the rest are made again on demand). */
    static void trim() { CACHE.clear(); PLACEHOLDER_SIZES.clear(); }

    static Bitmap get(Context ctx, ComponentName cn, int size) {
        boolean dark = Theme.dark;
        String key = cn.flattenToShortString() + "@" + size + (dark ? "@dark" : "")
                + (systemKind(cn.getPackageName(), cn.getClassName()) == 1 ? "@" + java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR) : "");
        Bitmap b = CACHE.get(key);
        if (b == null) {
            b = make(ctx, cn, size, dark);
            CACHE.put(key, b);
        }
        return b;
    }

    static int lighten(int c, float f) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        r = Math.min(255, Math.round(r + (255 - r) * f));
        g = Math.min(255, Math.round(g + (255 - g) * f));
        b = Math.min(255, Math.round(b + (255 - b) * f));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static Bitmap glyphTile(int glyph, int color, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(0, 0, 0, size, lighten(color, 0.22f), color, Shader.TileMode.CLAMP));
        c.drawPath(squircle(0, 0, size), bg);
        float g = size * 0.54f;
        Glyphs.draw(c, glyph, (size - g) / 2f, (size - g) / 2f, g, 0xFFFFFFFF, color);
        return b;
    }

    /** Loads the fallback album artwork from assets. Call once at startup. */
    static void loadPlaceholder(Context ctx) {
        if (PLACEHOLDER_SRC != null && !PLACEHOLDER_SRC.isRecycled()) return;
        try {
            java.io.InputStream in = ctx.getAssets().open("music-placeholder.png");
            try {
                PLACEHOLDER_SRC = BitmapFactory.decodeStream(in);
            } finally {
                in.close();
            }
            PLACEHOLDER_SIZES.clear();
        } catch (Exception ignored) {
            PLACEHOLDER_SRC = null;
        }
    }

    /**
     * Stand-in cover when a song has no artwork: the bundled music-placeholder.png,
     * scaled uniformly into a size×size bitmap (no stretch or crop).
     */
    static Bitmap darkNoteTile(int size) {
        if (size <= 0) size = 1;
        Bitmap hit = PLACEHOLDER_SIZES.get(size);
        if (hit != null && !hit.isRecycled()) return hit;
        if (PLACEHOLDER_SRC != null && !PLACEHOLDER_SRC.isRecycled()) {
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            // Square source into square dest: uniform scale, full image visible, centred.
            c.drawBitmap(PLACEHOLDER_SRC, null, new Rect(0, 0, size, size), p);
            PLACEHOLDER_SIZES.put(size, b);
            NOTE_TILES.put(b, true);
            return b;
        }
        // No picture bundled (the shared build never has one): the theme's own drawn tile.
        Bitmap b = drawnNoteTile(size);
        PLACEHOLDER_SIZES.put(size, b);
        NOTE_TILES.put(b, true);
        return b;
    }

    /** Is this the stand-in for a song without a picture, not a cover? */
    static boolean isNoteTile(Bitmap b) { return b != null && NOTE_TILES.containsKey(b); }
    /** Every tile handed out and still in use, also after {@link #trim}. */
    private static final java.util.Map<Bitmap, Boolean> NOTE_TILES = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Bitmap, Boolean>());

    /** The theme's own stand-in cover: a dark tile, its note in a pink-to-red glow with a white sheen on top. */
    private static Bitmap drawnNoteTile(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path tile = squircle(0, 0, size);
        p.setShader(new LinearGradient(0, 0, 0, size, 0xFF323236, 0xFF0E0E10, Shader.TileMode.CLAMP));
        c.drawPath(tile, p);
        p.setStyle(Paint.Style.STROKE);                 // a thin light rim along the tile's edge
        p.setStrokeWidth(Math.max(1f, size * 0.008f));
        p.setShader(new LinearGradient(0, 0, 0, size, 0x40FFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP));
        c.drawPath(tile, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);

        float g = size * 0.6f, o = (size - g) / 2f;
        Bitmap note = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas n = new Canvas(note);
        Glyphs.draw(n, Glyphs.MUSIC, o, o + size * 0.01f, g, 0xFFFFFFFF, 0x00000000);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        fill.setShader(new LinearGradient(0, o, 0, o + g, 0xFFFF4F8E, 0xFFE8113A, Shader.TileMode.CLAMP));
        n.drawRect(0, 0, size, size, fill);
        fill.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
        fill.setShader(new LinearGradient(0, o, 0, o + g * 0.45f, 0x8CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        n.drawRect(0, 0, size, size, fill);           // the white sheen across the top of the note

        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setMaskFilter(new BlurMaskFilter(size * 0.05f, BlurMaskFilter.Blur.NORMAL));
        int[] at = new int[2];
        Bitmap halo = note.extractAlpha(glow, at);
        glow.setMaskFilter(null);
        glow.setColor(0x99FF2D55);
        c.drawBitmap(halo, at[0], at[1] + size * 0.012f, glow);
        halo.recycle();
        c.drawBitmap(note, 0, 0, null);
        note.recycle();
        return b;
    }

    /** iOS Calendar: white tile, red weekday, today's date. */
    static Bitmap calendarTile(int size) { return calendarTile(size, false); }

    static Bitmap calendarTile(int size, boolean dark) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(dark ? 0xFF1C1C1E : 0xFFFFFFFF);
        c.drawPath(squircle(0, 0, size), p);
        java.util.Date now = new java.util.Date();
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xFFFF3B30);
        p.setTypeface(Ui.MED);
        p.setTextSize(size * 0.17f);
        c.drawText(new java.text.SimpleDateFormat("EEE", Locale.ENGLISH).format(now).toUpperCase(Locale.ROOT), size / 2f, size * 0.29f, p);
        p.setColor(dark ? 0xFFFFFFFF : 0xFF1C1C1E);
        p.setTypeface(Ui.LIGHT);
        p.setTextSize(size * 0.52f);
        c.drawText(new java.text.SimpleDateFormat("d", Locale.ENGLISH).format(now), size / 2f, size * 0.80f, p);
        return b;
    }

    /** iOS Clock: black tile, white face, black hands and an orange second hand. */
    static Bitmap clockTile(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF1C1C1E);
        c.drawPath(squircle(0, 0, size), p);
        float cx = size / 2f, r = size * 0.4f;
        p.setColor(0xFFFFFFFF);
        c.drawCircle(cx, cx, r, p);
        p.setColor(0xFF1C1C1E);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 12; i++) {
            double a = Math.PI * 2 * i / 12;
            p.setStrokeWidth(size * (i % 3 == 0 ? 0.022f : 0.012f));
            c.drawLine(cx + (float) Math.sin(a) * r * 0.80f, cx - (float) Math.cos(a) * r * 0.80f,
                    cx + (float) Math.sin(a) * r * 0.92f, cx - (float) Math.cos(a) * r * 0.92f, p);
        }
        p.setStrokeWidth(size * 0.035f);
        c.drawLine(cx, cx, cx - r * 0.38f, cx - r * 0.30f, p);            // hour hand (10)
        p.setStrokeWidth(size * 0.025f);
        c.drawLine(cx, cx, cx + r * 0.55f, cx - r * 0.48f, p);            // minute hand (10:10)
        p.setColor(0xFFFF9500);
        p.setStrokeWidth(size * 0.012f);
        c.drawLine(cx, cx + r * 0.18f, cx, cx - r * 0.78f, p);
        c.drawCircle(cx, cx, size * 0.025f, p);
        return b;
    }

    private static Bitmap make(Context ctx, ComponentName cn, int size, boolean dark) {
        String own = Dock.system(cn);
        if (own != null) return Dock.sysTile(own, size);                     // Screen Saver, Dark Mode...: the theme's own
        int kind = systemKind(cn.getPackageName(), cn.getClassName());
        if (kind == 1) return calendarTile(size, dark);
        if (kind == 2) return clockTile(size);
        int[] bi = builtIn(cn.getPackageName(), cn.getClassName());
        if (bi != null) return dark ? darkTile(bi[0], bi[1], size) : iosTile(bi[0], bi[1], size);
        Bitmap icon = appIcon(ctx, cn, size);
        return dark ? darkify(icon) : icon;
    }

    // ------------------------------------------------------------ iOS dark icons

    private static final int DARK_TOP = 0xFF2C2C2E, DARK_BOTTOM = 0xFF111113;

    /** Built-in apps in dark mode, like iOS: near-black tile, the symbol in the app's own colour. */
    static Bitmap darkTile(int glyph, int color, int size) {
        switch (glyph) {
            case Glyphs.GEAR: return settingsTile(size, true);
            case Glyphs.PHONE: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF34D058, size, 0.62f);
            case Glyphs.ANTENNA: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFFF9F0A, size, 0.64f);
            case Glyphs.MUSIC: return musicTile(size, true);
            case Glyphs.EQ: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFFF4F6E, size, 0.56f);
            case Glyphs.FOLDER: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF1A8CFF, size, 0.58f);
            case Glyphs.PHOTO: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFFF9F0A, size, 0.58f);
            case Glyphs.CAMERA: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFD1D1D6, size, 0.58f);
            case Glyphs.VIDEO: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFF2F2F7, size, 0.50f);
            case Glyphs.NAV: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF0A84FF, size, 0.54f);
            case Glyphs.BAG: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF0A84FF, size, 0.54f);
            case Glyphs.AUX: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF7D7AFF, size, 0.56f);
            case Glyphs.CAR: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF64D2FF, size, 0.58f);
            case Glyphs.HOME: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF64D2FF, size, 0.50f);
            case Glyphs.PLAY: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF4ADE80, size, 0.50f);
            case Glyphs.CRESCENT: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFE5E5EA, size, 0.50f);
            case Glyphs.SUN: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFFFFD60A, size, 0.48f);
            case Glyphs.SPEAKER: return tile(glyph, DARK_TOP, DARK_BOTTOM, 0xFF64D2FF, size, 0.50f);
            case Glyphs.APPS4: return appsTile(size);
            default: return tile(glyph, DARK_TOP, DARK_BOTTOM, lighten(color, 0.35f), size, 0.56f);
        }
    }

    /**
     * Any other app's icon in dark mode, the way iOS draws dark icons: its background (white, or one strong colour)
     * becomes near-black; a white symbol on a coloured tile takes that colour; everything else keeps its colours.
     * Icons that are already dark (Spotify) stay as they are.
     */
    static Bitmap darkify(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int in = Math.round(w * 0.16f);
        int[] corners = {src.getPixel(in, in), src.getPixel(w - in, in), src.getPixel(in, h - in), src.getPixel(w - in, h - in)};
        int r = 0, g = 0, b = 0, bgMin = 0;
        for (int c : corners) {
            int cr = (c >> 16) & 255, cg = (c >> 8) & 255, cb = c & 255;
            r += cr; g += cg; b += cb;
            bgMin = Math.max(bgMin, Math.min(cr, Math.min(cg, cb)));
        }
        int bg = 0xFF000000 | ((r / 4) << 16) | ((g / 4) << 8) | (b / 4);
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(bg, hsv);
        if (hsv[2] < 0.22f) return src;                                   // already a dark icon (Spotify)
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);

        if (hsv[1] > 0.35f) {
            // white symbol on a coloured (often gradient) tile, e.g. Apple Music: how white a pixel is decides
            // symbol vs tile, so the soft edges blend into black instead of leaving a light rim
            int tint = android.graphics.Color.HSVToColor(new float[]{hsv[0], Math.min(1f, hsv[1] * 1.1f), Math.max(0.85f, hsv[2])});
            int lo = Math.min(240, bgMin + 15);
            for (int y = 0; y < h; y++) {
                int dark = mix(DARK_TOP, DARK_BOTTOM, y / (float) h);
                for (int x = 0; x < w; x++) {
                    int i = y * w + x, p = px[i], a = p >>> 24;
                    if (a == 0) continue;
                    int mn = Math.min((p >> 16) & 255, Math.min((p >> 8) & 255, p & 255));
                    float al = Math.max(0f, Math.min(1f, (mn - lo) / (float) (255 - lo)));
                    px[i] = (a << 24) | (mix(dark, tint, al) & 0xFFFFFF);
                }
            }
        } else {
            // white tile: the background is what joins the edge; around it, white is taken out of each pixel
            // ("colour to alpha") so the logo's soft edge sits on black with no white halo
            int bR = (bg >> 16) & 255, bG = (bg >> 8) & 255, bB = bg & 255;
            boolean[] back = new boolean[w * h];
            int[] queue = new int[w * h];
            int qh = 0, qt = 0;
            for (int x = 0; x < w; x++) { queue[qt++] = x; queue[qt++] = (h - 1) * w + x; }
            for (int y = 1; y < h - 1; y++) { queue[qt++] = y * w; queue[qt++] = y * w + w - 1; }
            for (int i = 0; i < qt; i++) back[queue[i]] = true;
            while (qh < qt) {
                int i = queue[qh++], x = i % w, y = i / w;
                int[] nb = {x > 0 ? i - 1 : -1, x < w - 1 ? i + 1 : -1, y > 0 ? i - w : -1, y < h - 1 ? i + w : -1};
                for (int n : nb) {
                    if (n < 0 || back[n]) continue;
                    int p = px[n];
                    boolean pass = (p >>> 24) < 16;
                    if (!pass) {
                        int dr = ((p >> 16) & 255) - bR, dg = ((p >> 8) & 255) - bG, db = (p & 255) - bB;
                        pass = dr * dr + dg * dg + db * db < 70 * 70;
                    }
                    if (pass) { back[n] = true; queue[qt++] = n; }
                }
            }
            boolean[] band = back.clone();                                   // the background plus a 3 px rim
            for (int k = 0; k < 3; k++) {
                boolean[] nb2 = band.clone();
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (band[i]) continue;
                    if ((x > 0 && band[i - 1]) || (x < w - 1 && band[i + 1]) || (y > 0 && band[i - w]) || (y < h - 1 && band[i + w])) nb2[i] = true;
                }
                band = nb2;
            }
            for (int y = 0; y < h; y++) {
                int dark = mix(DARK_TOP, DARK_BOTTOM, y / (float) h);
                for (int x = 0; x < w; x++) {
                    int i = y * w + x, p = px[i], a = p >>> 24;
                    if (a == 0 || !band[i]) continue;
                    int pr = (p >> 16) & 255, pg = (p >> 8) & 255, pb = p & 255;
                    float al = Math.max(255 - pr, Math.max(255 - pg, 255 - pb)) / 255f;
                    int out;
                    if (al < 0.02f) out = dark;
                    else {
                        int fr = clamp((pr - 255 * (1 - al)) / al), fg = clamp((pg - 255 * (1 - al)) / al), fb = clamp((pb - 255 * (1 - al)) / al);
                        out = mix(dark, 0xFF000000 | (fr << 16) | (fg << 8) | fb, al);
                    }
                    px[i] = (a << 24) | (out & 0xFFFFFF);
                }
            }
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    private static int clamp(float v) { return v < 0 ? 0 : v > 255 ? 255 : Math.round(v); }

    private static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bgc = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | (Math.round(ar + (br - ar) * t) << 16) | (Math.round(ag + (bgc - ag) * t) << 8) | Math.round(ab + (bb - ab) * t);
    }

    /** The app's own icon on the iOS squircle. */
    private static Bitmap appIcon(Context ctx, ComponentName cn, int size) {
        Drawable d = hiRes(ctx, cn);
        if (d == null) {
            try {
                d = ctx.getPackageManager().getActivityIcon(cn);
            } catch (PackageManager.NameNotFoundException e) {
                return glyphTile(Glyphs.APPS4, 0xFF48484A, size);
            }
        }
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.save();
        if (Build.VERSION.SDK_INT >= 26 && d instanceof android.graphics.drawable.AdaptiveIconDrawable) {
            android.graphics.drawable.AdaptiveIconDrawable a = (android.graphics.drawable.AdaptiveIconDrawable) d;
            int o = size / 4;
            Drawable bg = a.getBackground(), fg = a.getForeground();
            if (bg != null) { bg.setBounds(-o, -o, size + o, size + o); bg.draw(c); }
            if (fg != null) { fg.setBounds(-o, -o, size + o, size + o); fg.draw(c); }
        } else {
            Bitmap raw = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas rc = new Canvas(raw);
            d.setBounds(0, 0, size, size);
            d.draw(rc);
            boolean fullBleed = opaque(raw, 3, 3) && opaque(raw, size - 4, 3) && opaque(raw, 3, size - 4) && opaque(raw, size - 4, size - 4);
            if (fullBleed) {
                c.drawBitmap(raw, 0, 0, null);
            } else {
                Paint white = new Paint();
                white.setColor(0xFFFFFFFF);
                c.drawRect(0, 0, size, size, white);
                int in = Math.round(size * 0.12f);
                d.setBounds(in, in, size - in, size - in);
                d.draw(c);
            }
            raw.recycle();
        }
        c.restore();
        // PorterDuff masks are ignored on this head unit's bitmap canvas, so full-bleed icons
        // (YouTube, YouTube Music, Chrome) stayed squares. Multiply each pixel by the squircle.
        Bitmap shape = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setColor(0xFFFFFFFF);
        new Canvas(shape).drawPath(squircle(0, 0, size), edge);
        int n = size * size;
        int[] px = new int[n], cover = new int[n];
        b.getPixels(px, 0, size, 0, 0, size, size);
        shape.getPixels(cover, 0, size, 0, 0, size, size);
        for (int i = 0; i < n; i++) {
            int a = ((cover[i] >>> 24) * (px[i] >>> 24)) / 255;
            px[i] = (a << 24) | (px[i] & 0x00FFFFFF);
        }
        b.setPixels(px, 0, size, 0, 0, size, size);
        shape.recycle();
        return b;
    }

    /**
     * The sharpest copy of the app's icon. On this 160-dpi screen Android hands out the small mdpi
     * (48 px) icon, which looks blurry blown up to 96 px; ask the app for its xxxhdpi one instead.
     */
    private static Drawable hiRes(Context ctx, ComponentName cn) {
        try {
            PackageManager pm = ctx.getPackageManager();
            android.content.pm.ActivityInfo ai = pm.getActivityInfo(cn, 0);
            int res = ai.getIconResource();
            if (res == 0) return null;
            android.content.res.Resources r = pm.getResourcesForApplication(ai.applicationInfo);
            return r.getDrawableForDensity(res, android.util.DisplayMetrics.DENSITY_XXXHIGH, null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Tile for a built-in app, drawn the way the matching iPhone app looks. */
    static Bitmap iosTile(int glyph, int color, int size) {
        switch (glyph) {
            case Glyphs.GEAR: return settingsTile(size);
            case Glyphs.PHONE: return tile(glyph, 0xFF5CF777, 0xFF0BBE2E, 0xFFFFFFFF, size, 0.62f);
            case Glyphs.ANTENNA: return tile(glyph, 0xFFFFB340, 0xFFFF6A00, 0xFFFFFFFF, size, 0.64f);
            case Glyphs.MUSIC: return musicTile(size, false);
            case Glyphs.EQ: return tile(glyph, 0xFFFF6482, 0xFFE8264F, 0xFFFFFFFF, size, 0.56f);
            case Glyphs.FOLDER: return tile(glyph, 0xFFFFFFFF, 0xFFEDEDF2, 0xFF1A8CFF, size, 0.58f);
            case Glyphs.PHOTO: return tile(glyph, 0xFFFFFFFF, 0xFFEDEDF2, 0xFFFF9F0A, size, 0.58f);
            case Glyphs.CAMERA: return tile(glyph, 0xFFE9E9EE, 0xFFA5A5AC, 0xFF1C1C1E, size, 0.58f);
            case Glyphs.VIDEO: return tile(glyph, 0xFF3A3A3C, 0xFF000000, 0xFFFFFFFF, size, 0.50f);
            case Glyphs.NAV: return tile(glyph, 0xFF6DD3FF, 0xFF0A84FF, 0xFFFFFFFF, size, 0.54f);
            case Glyphs.BAG: return tile(glyph, 0xFF1AC4FF, 0xFF1873EB, 0xFFFFFFFF, size, 0.54f);
            case Glyphs.AUX: return tile(glyph, 0xFF8E8CF8, 0xFF5856D6, 0xFFFFFFFF, size, 0.56f);
            case Glyphs.CAR: return tile(glyph, 0xFF3D5A80, 0xFF1C2A3A, 0xFFFFFFFF, size, 0.58f);
            case Glyphs.HOME: return tile(glyph, 0xFF64D2FF, 0xFF0A84FF, 0xFFFFFFFF, size, 0.50f);
            case Glyphs.PLAY: return tile(glyph, 0xFF6BEB8E, 0xFF28B84A, 0xFFFFFFFF, size, 0.50f);
            case Glyphs.CRESCENT: return tile(glyph, 0xFF3A3A6C, 0xFF0B0B1E, 0xFFF2F2F7, size, 0.50f);
            case Glyphs.SUN: return tile(glyph, 0xFFFFE14A, 0xFFFF9500, 0xFFFFFFFF, size, 0.48f);
            case Glyphs.SPEAKER: return tile(glyph, 0xFF64D2FF, 0xFF0A84FF, 0xFFFFFFFF, size, 0.50f);
            case Glyphs.APPS4: return appsTile(size);
            default: return tile(glyph, lighten(color, 0.25f), color, 0xFFFFFFFF, size, 0.56f);
        }
    }

    private static Bitmap tile(int glyph, int top, int bottom, int fg, int size, float scale) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(0, 0, 0, size, top, bottom, Shader.TileMode.CLAMP));
        c.drawPath(squircle(0, 0, size), bg);
        float g = size * scale;
        Glyphs.draw(c, glyph, (size - g) / 2f, (size - g) / 2f, g, fg, fg == 0xFFFFFFFF ? bottom : (top & 0xFFFFFFFF) == 0xFFFFFFFF ? 0xFFFFFFFF : 0xFFC8C8CE);
        return b;
    }

    private static Path toothed(float cx, float cy, float outer, float inner, int teeth, double start) {
        Path g = new Path();
        int n = teeth * 4;
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n + start;
            float rad = (i % 4 == 1 || i % 4 == 2) ? outer : inner;
            float x = cx + (float) (rad * Math.cos(a)), y = cy + (float) (rad * Math.sin(a));
            if (i == 0) g.moveTo(x, y); else g.lineTo(x, y);
        }
        g.close();
        return g;
    }

    /** Apple Music logo: pink tile and the white beamed note. Dark mode keeps the same note in pink on black. */
    static Bitmap musicTile(int size, boolean dark) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (dark) p.setShader(new LinearGradient(0, 0, 0, size, DARK_TOP, DARK_BOTTOM, Shader.TileMode.CLAMP));
        else p.setShader(new LinearGradient(0, 0, 0, size, 0xFFFF6E8C, 0xFFFF2D55, Shader.TileMode.CLAMP));
        c.drawPath(squircle(0, 0, size), p);
        p.setShader(null);
        p.setColor(dark ? 0xFFFF375F : 0xFFFFFFFF);
        float s = size, w = s * 0.078f;
        float x1 = s * 0.40f, x2 = s * 0.75f;
        float y1 = s * 0.31f, y2 = s * 0.185f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(w);
        c.drawLine(x1, s * 0.70f, x1, y1, p);
        c.drawLine(x2, s * 0.60f, x2, y2, p);
        c.drawLine(x1, y1, x2, y2, p);
        p.setStyle(Paint.Style.FILL);
        noteHead(c, p, s * 0.31f, s * 0.755f, s * 0.112f, s * 0.090f);
        noteHead(c, p, s * 0.66f, s * 0.655f, s * 0.112f, s * 0.090f);
        return b;
    }

    private static void noteHead(Canvas c, Paint p, float cx, float cy, float rx, float ry) {
        c.save();
        c.rotate(-22, cx, cy);
        c.drawOval(new RectF(cx - rx, cy - ry, cx + rx, cy + ry), p);
        c.restore();
    }

    /** macOS Launchpad / iOS Apps: a light tile with the nine coloured app squares. */
    static Bitmap appsTile(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, size, 0xFFFBFBFD, 0xFFE4E4E8, Shader.TileMode.CLAMP));
        c.drawPath(squircle(0, 0, size), p);
        p.setShader(null);
        int[] colors = {
                0xFF64D2FF, 0xFFFFD60A, 0xFFFF453A,
                0xFF30D158, 0xFF0A84FF, 0xFFBF5AF2,
                0xFFFF9F0A, 0xFFFF375F, 0xFF5E5CE6
        };
        float pad = size * 0.155f, gap = size * 0.042f;
        float cell = (size - pad * 2f - gap * 2f) / 3f;
        for (int i = 0; i < 9; i++) {
            float l = pad + (i % 3) * (cell + gap);
            float t = pad + (i / 3) * (cell + gap);
            p.setColor(colors[i]);
            c.drawPath(squircle(l, t, cell), p);
        }
        return b;
    }

    /** iPhone Settings: silver tile, dark toothed gear, lighter inner ring with three spokes and a small hub gear. */
    /**
     * The Updates app: an iOS-style blue tile with depth (light from the top, a glossy upper half, a darker rim at
     * the bottom) and a raised white "download" arrow in a ring, with its own soft shadow.
     */
    static Bitmap updatesTile(int s) {
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path shape = squircle(0, 0, s);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s, new int[]{0xFF7FD8FF, 0xFF1E8BFF, 0xFF0A4FD6}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(shape, p);
        c.save();
        c.clipPath(shape);
        p.setShader(new android.graphics.RadialGradient(s * 0.5f, s * 0.05f, s * 0.75f, 0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, p);                                         // gloss, strongest at the top
        p.setShader(new LinearGradient(0, s * 0.8f, 0, s, 0x00000000, 0x33001850, Shader.TileMode.CLAMP));
        c.drawRect(0, s * 0.8f, s, s, p);                                  // the rim turns away from the light
        c.restore();
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, s * 0.012f));
        p.setColor(0x40FFFFFF);
        c.drawPath(shape, p);                                              // a thin bright edge
        // one white glyph, no offset copy under it: that faint second arrow read as the arrow jumping up and down
        float cx = Math.round(s * 0.5f), cy = Math.round(s * 0.49f), r = Math.round(s * 0.29f), w = Math.max(2f, Math.round(s * 0.072f));
        for (int pass = 1; pass < 2; pass++) {
            float dy = 0;
            p.setColor(0xFFFFFFFF);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(w);
            c.drawCircle(cx, cy + dy, r, p);
            c.drawLine(cx, cy - r * 0.52f + dy, cx, cy + r * 0.42f + dy, p);
            Path head = new Path();
            head.moveTo(cx - r * 0.42f, cy + r * 0.02f + dy);
            head.lineTo(cx, cy + r * 0.46f + dy);
            head.lineTo(cx + r * 0.42f, cy + r * 0.02f + dy);
            c.drawPath(head, p);
        }
        return b;
    }

    static Bitmap settingsTile(int size) { return settingsTile(size, false); }

    /** iOS dark Settings: black tile, light grey gear (the light one swaps the two). */
    static Bitmap settingsTile(int size, boolean darkMode) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, size, darkMode ? DARK_TOP : 0xFFD3D6DB, darkMode ? DARK_BOTTOM : 0xFF8A8E96, Shader.TileMode.CLAMP));
        c.drawPath(squircle(0, 0, size), p);
        float cx = size / 2f;
        final int dark = darkMode ? 0xFFAEAEB2 : 0xFF3A3B40;
        Paint d = new Paint(Paint.ANTI_ALIAS_FLAG);
        d.setColor(dark);
        c.drawPath(toothed(cx, cx, size * 0.42f, size * 0.385f, 32, -Math.PI / 2), d);
        p.setShader(new LinearGradient(0, cx - size * 0.33f, 0, cx + size * 0.33f, darkMode ? 0xFF1C1C1E : 0xFF9A9EA6, darkMode ? 0xFF3A3A3C : 0xFFD9DCE0, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cx, size * 0.325f, p);
        c.drawCircle(cx, cx, size * 0.29f, d);
        p.setShader(new LinearGradient(0, cx - size * 0.28f, 0, cx + size * 0.28f, darkMode ? 0xFF2C2C2E : 0xFFC9CCD1, darkMode ? 0xFF161618 : 0xFF8F939B, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cx, size * 0.265f, p);
        Paint sp = new Paint(d);
        sp.setStyle(Paint.Style.STROKE);
        sp.setStrokeCap(Paint.Cap.ROUND);
        sp.setStrokeWidth(size * 0.055f);
        for (int k = 0; k < 3; k++) {
            double a = Math.toRadians(-90 + k * 120);
            c.drawLine(cx, cx, cx + (float) (size * 0.27f * Math.cos(a)), cx + (float) (size * 0.27f * Math.sin(a)), sp);
        }
        c.drawPath(toothed(cx, cx, size * 0.15f, size * 0.12f, 10, 0), d);
        c.drawCircle(cx, cx, size * 0.06f, p);
        return b;
    }

    private static boolean opaque(Bitmap b, int x, int y) {
        return (b.getPixel(x, y) >>> 24) > 200;
    }
}
