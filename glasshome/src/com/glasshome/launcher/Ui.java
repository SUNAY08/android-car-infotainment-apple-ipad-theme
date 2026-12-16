package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

/** Glass drawable, wallpaper, glyph view and text helpers. */
final class Ui {
    private Ui() {}

    static float density = 1f;

    static int dp(float v) { return Math.round(v * density); }
    /** Text size in pixels. Not left to Android's "sp": from Android 14 that ignores the limit Fit puts on the font size. */
    static float sp(float v) { return v * density * Fit.font; }

    // iPhone-like type: Inter (an open lookalike of Apple's SF Pro, which may only ship on Apple devices).
    // Text sizes use Inter; big numbers use Inter Display, like SF Pro Display. System fonts until fonts() runs.
    static Typeface THIN = Typeface.create("sans-serif-thin", Typeface.NORMAL);
    static Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);
    static Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL);
    static Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static Typeface SEMI = MED, BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    static Typeface D_THIN = THIN, D_LIGHT = LIGHT, D_MED = MED, D_SEMI = MED, D_BOLD = BOLD, D_BLACK = BOLD;

    private static Typeface asset(Context c, String name, Typeface fallback) {
        try { return Typeface.createFromAsset(c.getAssets(), "fonts/" + name + ".ttf"); } catch (Exception e) { return fallback; }
    }

    /** Loads the bundled fonts; call once before any view is built. */
    static void fonts(Context c) {
        D_THIN = asset(c, "interdisplay_thin", D_THIN);
        D_LIGHT = asset(c, "interdisplay_light", D_LIGHT);
        D_MED = asset(c, "interdisplay_medium", D_MED);
        D_SEMI = asset(c, "interdisplay_semibold", D_SEMI);
        D_BOLD = asset(c, "interdisplay_bold", D_BOLD);
        D_BLACK = asset(c, "interdisplay_black", D_BLACK);
        THIN = D_THIN;                                   // only used for large numbers
        LIGHT = D_LIGHT;
        REG = asset(c, "inter_regular", REG);
        MED = asset(c, "inter_medium", MED);
        SEMI = asset(c, "inter_semibold", SEMI);
        BOLD = asset(c, "inter_bold", BOLD);
    }
    static final int WHITE = 0xFFFFFFFF;
    static final int DIM = 0xB3FFFFFF;

    static TextView text(Context c, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp(sp));
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setShadowLayer(dp(3), 0, dp(1), 0x40000000);
        return t;
    }

    /**
     * Liquid-glass card: translucent fill, a soft light sheen across the top half, a bright rim along the top
     * edge and a faint dark line along the bottom, so the card reads as a raised pane of glass.
     * (Real blur is too heavy for this unit.) Pair with {@link #lift} for the shadow underneath.
     */
    static final class Glass extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG),
                top = new Paint(Paint.ANTI_ALIAS_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG),
                foot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float r;
        private final int base;
        private boolean selected;
        private int shadeKey = Integer.MIN_VALUE;
        private final RectF b = new RectF();

        Glass(float radius, int fillColor) {
            r = radius;
            base = fillColor;
            fill.setColor(fillColor);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1, dp(1)));
            edge.setColor(0x38FFFFFF);
            top.setStyle(Paint.Style.STROKE);
            top.setStrokeWidth(Math.max(1, dp(1.5f)));
            top.setColor(0x80FFFFFF);
            foot.setStyle(Paint.Style.STROKE);
            foot.setStrokeWidth(Math.max(1, dp(1.5f)));
            foot.setColor(0x24000000);
        }

        Glass(float radius) { this(radius, 0x2EFFFFFF); }

        void setSelected(boolean s) { selected = s; fill.setColor(s ? 0x4DFFFFFF : base); invalidateSelf(); }

        /** Nearly opaque: a real shadow under it looks right. See-through glass would show the shadow inside it. */
        boolean solid() { return (base >>> 24) >= 0xD0; }

        @Override public void draw(Canvas c) {
            b.set(getBounds());
            float inset = Math.max(top.getStrokeWidth(), foot.getStrokeWidth()) / 2f;
            b.inset(inset, inset);
            float rad = Math.min(r, Math.min(b.width(), b.height()) / 2f);
            int key = (Math.round(b.width()) * 31) ^ (Math.round(b.height()) * 17) ^ Math.round(b.top);
            if (key != shadeKey) {
                shadeKey = key;
                sheen.setShader(new LinearGradient(0, b.top, 0, b.top + b.height() * 0.42f,
                        0x14FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                // the rim follows the whole corner, then fades down the side: a clip used to slice
                // that curve into a floating half-circle
                float fade = Math.min(b.height() * 0.38f, rad + dp(8));
                top.setColor(0xFFFFFFFF);
                top.setShader(new LinearGradient(0, b.top, 0, b.top + fade, 0x8CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                foot.setColor(0xFFFFFFFF);
                foot.setShader(new LinearGradient(0, b.bottom - fade * 0.55f, 0, b.bottom, 0x00000000, 0x22000000, Shader.TileMode.CLAMP));
            }
            c.drawRoundRect(b, rad, rad, fill);
            c.drawRoundRect(b, rad, rad, sheen);
            c.drawRoundRect(b, rad, rad, top);
        }

        /** The real rounded shape: anything clipped to this view follows the curve, never the rectangle. */
        @Override public void getOutline(android.graphics.Outline o) {
            android.graphics.Rect b = getBounds();
            o.setRoundRect(b.left, b.top, b.right, b.bottom, Math.min(r, Math.min(b.width(), b.height()) / 2f));
            o.setAlpha(0.55f);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * Light on a glass icon: a soft shine over the top half, a bright rim along the top edge and a little shade
     * at the foot, so every icon reads as a raised, glossy tile (the depth of the spatial design). Static: drawn
     * only when the icon itself is drawn.
     */
    static final class Gloss extends Drawable {
        private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG),
                shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int builtH = -1;
        private final float corner;

        Gloss(float cornerFraction) {
            corner = cornerFraction;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1, dp(1.2f)));
        }

        @Override public void draw(Canvas c) {
            r.set(getBounds());
            float h = r.height(), rad = r.width() * corner;
            if (h != builtH) {
                builtH = Math.round(h);
                shine.setShader(new LinearGradient(0, r.top, 0, r.top + h * 0.5f, 0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(0, r.top, 0, r.top + h * 0.35f, 0x8CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                shade.setShader(new LinearGradient(0, r.top + h * 0.7f, 0, r.bottom, 0x00000000, 0x2E000000, Shader.TileMode.CLAMP));
            }
            c.drawRoundRect(r, rad, rad, shine);
            c.drawRoundRect(r, rad, rad, shade);
            r.inset(rim.getStrokeWidth() / 2f, rim.getStrokeWidth() / 2f);
            c.drawRoundRect(r, rad, rad, rim);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------ icons with depth, cut to their own shape

    private static final java.util.WeakHashMap<Bitmap, Object[]> DEPTH = new java.util.WeakHashMap<>();

    /**
     * {glossy copy, soft shadow, shadow margin} for an icon picture. The shine and the shadow are made from the
     * icon's own pixels (its alpha), so a round or oddly-shaped icon gets a round / odd shadow: never a box behind it.
     * Made once per picture (software, small), then reused.
     */
    static Object[] depth(Bitmap b) {
        if (b == null) return null;
        Object[] d = DEPTH.get(b);
        if (d != null) return d;
        int w = b.getWidth(), h = b.getHeight();
        Bitmap g = b.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(g);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP));   // only on the icon's pixels
        p.setShader(new LinearGradient(0, 0, 0, h * 0.16f, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.16f, p);                   // a short light on the crown, not a white cap over the top half
        p.setShader(new LinearGradient(0, h * 0.78f, 0, h, 0x00000000, 0x24000000, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.78f, w, h, p);                   // a little shade at the foot
        Bitmap shadow = null;
        int margin = 0;
        try {
            Paint blur = new Paint();
            blur.setMaskFilter(new android.graphics.BlurMaskFilter(Math.max(2f, w * 0.07f), android.graphics.BlurMaskFilter.Blur.NORMAL));
            int[] off = new int[2];
            shadow = b.extractAlpha(blur, off);
            margin = -off[0];
        } catch (Throwable ignored) {}
        d = new Object[]{g, shadow, margin};
        DEPTH.put(b, d);
        return d;
    }

    /** Draws an icon picture with depth into r: its soft shadow below, then the glossy icon. */
    static void drawDepth(Canvas c, Bitmap b, RectF r, Paint bmp, Paint shadowPaint) {
        Object[] d = depth(b);
        if (d == null) return;
        Bitmap g = (Bitmap) d[0], s = (Bitmap) d[1];
        if (s != null) {
            float k = r.width() / b.getWidth(), m = (Integer) d[2] * k, dy = r.width() * 0.06f;
            c.drawBitmap(s, null, new RectF(r.left - m, r.top - m + dy, r.left - m + s.getWidth() * k, r.top - m + dy + s.getHeight() * k), shadowPaint);
        }
        c.drawBitmap(g, null, r, bmp);
    }

    /** An app icon with depth: shine and a soft shadow that follow its real shape. Its parent must not clip it. */
    static final class DepthIcon extends View {
        private Bitmap icon;
        private final RectF r = new RectF();
        private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), shade = new Paint(Paint.FILTER_BITMAP_FLAG);

        DepthIcon(Context c) { super(c); shade.setColor(0x8C000000); }

        void setIcon(Bitmap b) { icon = b; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            if (icon == null) return;
            r.set(0, 0, getWidth(), getHeight());
            drawDepth(c, icon, r, bmp, shade);
        }
    }

    /** Glossy, raised icon: shine on top, clipped to its rounded shape, with a deep soft shadow under it. */
    static void gloss(View v, final float cornerFraction, float elevationDp) {
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View x, android.graphics.Outline o) {
                o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), x.getWidth() * cornerFraction);
            }
        });
        v.setClipToOutline(true);
        v.setElevation(dp(elevationDp));
        if (android.os.Build.VERSION.SDK_INT >= 23) v.setForeground(new Gloss(cornerFraction));
    }

    /**
     * Raises a view off the wallpaper: a real Android shadow under a rounded outline of the given corner
     * radius. The shadow is drawn by the GPU (no extra bitmaps), so it costs nothing per frame.
     */
    static void lift(View v, final float radius, float elevationDp) {
        android.graphics.drawable.Drawable bg = v.getBackground();
        boolean seeThrough = bg == null || (bg instanceof Glass && !((Glass) bg).solid());
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View x, android.graphics.Outline o) {
                o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Math.min(radius, Math.min(x.getWidth(), x.getHeight()) / 2f));
                o.setAlpha(0.55f);
            }
        });
        // the rounded outline always (clipping follows the curve); a shadow only under solid things: see-through
        // glass would show Android's shadow inside itself as a box
        v.setElevation(seeThrough ? 0 : dp(elevationDp));
    }

    // ------------------------------------------------------------ wallpapers (chosen in Appearance)

    /** The picture inside the APK that a fresh install starts with (style 0). Without it, style 0 is WallArt's Classic. */
    private static final String DEFAULT_WALL = "wallpaper-default.jpg";

    /** The six offered in Appearance: the default, then the next five of the collection (Glass Walls has all of them). */
    static final String[] WALL_NAMES = {"Default", WallArt.ALL[1].name, WallArt.ALL[2].name,
            WallArt.ALL[3].name, WallArt.ALL[4].name, WallArt.ALL[5].name};

    static int wallStyle(android.content.Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("look", 0);
        if (p.contains("wall")) return p.getInt("wall", 0);
        return hasCustomWallpaper(c) ? WALL_PHOTO : 0;
    }

    static boolean hasCustomWallpaper(android.content.Context ctx) {
        java.io.File[] dirs = {new java.io.File(android.os.Environment.getExternalStorageDirectory(), "GlassHome"), ctx.getExternalFilesDir(null)};
        for (java.io.File dir : dirs) for (String n : new String[]{"wallpaper.jpg", "wallpaper.jpeg", "wallpaper.png", "wallpaper.webp"})
            if (dir != null && new java.io.File(dir, n).exists()) return true;
        return false;
    }
    static void setWallStyle(android.content.Context c, int s) { c.getSharedPreferences("look", 0).edit().putInt("wall", s).apply(); }
    /** The photo at .../GlassHome/wallpaper.jpg is used only while "Photo" is the chosen wallpaper. */
    static final int WALL_PHOTO = 99;

    static Bitmap wallpaper(android.content.Context c, int w, int h, int style) {
        if (style == 0) {
            Bitmap b = defaultWallpaper(c, w, h);
            if (b != null) return b;
        }
        return WallArt.render(WallArt.ALL[Math.max(0, Math.min(WALL_NAMES.length - 1, style))], w, h);
    }

    /** The picture from the APK's assets, cropped to fill w x h; null if this build has none. */
    private static Bitmap defaultWallpaper(android.content.Context c, int w, int h) {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (java.io.InputStream in = c.getAssets().open(DEFAULT_WALL)) {
            android.graphics.BitmapFactory.decodeStream(in, null, o);
        } catch (java.io.IOException e) { return null; }
        int sample = sampleFor(o, w, h);
        o = new android.graphics.BitmapFactory.Options();
        o.inSampleSize = sample;
        try (java.io.InputStream in = c.getAssets().open(DEFAULT_WALL)) {
            Bitmap src = android.graphics.BitmapFactory.decodeStream(in, null, o);
            return src == null ? null : fill(src, w, h);
        } catch (java.io.IOException e) { return null; }
    }

    /** How far a picture can be shrunk while loading and still cover w x h. */
    private static int sampleFor(android.graphics.BitmapFactory.Options o, int w, int h) {
        int sample = 1;
        while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
        return sample;
    }

    /** Scales and centre-crops src to exactly w x h. Recycles src. */
    private static Bitmap fill(Bitmap src, int w, int h) {
        float sc = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.translate((w - src.getWidth() * sc) / 2f, (h - src.getHeight() * sc) / 2f);
        c.scale(sc, sc);
        c.drawBitmap(src, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        src.recycle();
        return out;
    }

    /** iOS-style background from album art: the cover blurred into soft colour fields, darkened for readable text. */
    /**
     * The song's colours as a soft background. Made at a quarter of the screen size (it is a wide blur, so the
     * wallpaper view stretching it back up looks the same) and safe to call off the main thread: ~230 KB instead
     * of a full-screen 3.7 MB picture, so changing songs no longer makes the screen (and the rain) stop for a moment.
     */
    static Bitmap artBackground(Bitmap art, int w, int h) {
        if (art == null || w <= 0 || h <= 0 || art.isRecycled()) return null;
        w = Math.max(16, w / 4);
        h = Math.max(9, h / 4);
        int side = Math.min(art.getWidth(), art.getHeight());
        Bitmap mid = Bitmap.createBitmap(24, 14, Bitmap.Config.ARGB_8888);      // shrinking twice = a very wide, smooth blur
        int l = (art.getWidth() - side) / 2, t = (art.getHeight() - side) / 2;
        new Canvas(mid).drawBitmap(art, new android.graphics.Rect(l, t, l + side, t + side), new RectF(0, 0, 24, 14),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        Bitmap sq = mid;
        Bitmap tiny = Bitmap.createScaledBitmap(mid, 6, 4, true);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(1.7f);
        android.graphics.ColorMatrix bright = new android.graphics.ColorMatrix();
        bright.setScale(1.25f, 1.25f, 1.25f, 1f);
        cm.postConcat(bright);
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        c.drawBitmap(tiny, null, new RectF(-w * 0.1f, -h * 0.1f, w * 1.1f, h * 1.1f), p);
        Paint d = new Paint();
        d.setShader(new LinearGradient(0, 0, 0, h, 0x20000000, 0x66000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, d);
        if (tiny != sq) tiny.recycle();
        sq.recycle();
        return out;
    }

    /** The user's own picture, if they put one at .../files/wallpaper.jpg (or .png); cropped to fill the screen. */
    static Bitmap customWallpaper(android.content.Context ctx, int w, int h) {
        java.io.File[] dirs = {new java.io.File(android.os.Environment.getExternalStorageDirectory(), "GlassHome"),
                ctx.getExternalFilesDir(null)};
        for (java.io.File dir : dirs) for (String n : new String[]{"wallpaper.jpg", "wallpaper.jpeg", "wallpaper.png", "wallpaper.webp"}) {
            if (dir == null) continue;
            java.io.File f = new java.io.File(dir, n);
            if (!f.exists()) continue;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
            int sample = sampleFor(o, w, h);
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap src = android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
            if (src == null) continue;
            Bitmap out = fill(src, w, h);
            Canvas c = new Canvas(out);
            Paint dim = new Paint();
            dim.setShader(new LinearGradient(0, 0, 0, h, 0x26000000, 0x73000000, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, dim);   // keeps white text readable on bright photos
            return out;
        }
        return null;
    }

    private static void blob(Canvas c, Paint p, float x, float y, float r, int color) {
        p.setShader(new RadialGradient(x, y, r, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, p);
    }

    /** Draws one glyph, centred. */
    static class GlyphView extends View {
        int glyph, color;
        float scale = 1f;

        GlyphView(Context c, int glyph, int color) { super(c); this.glyph = glyph; this.color = color; }

        void set(int g) { if (g != glyph) { glyph = g; invalidate(); } }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) * scale;
            Glyphs.draw(c, glyph, (getWidth() - s) / 2f, (getHeight() - s) / 2f, s, color);
        }
    }

    private static final android.view.animation.Interpolator SPRING = new android.view.animation.OvershootInterpolator(2.6f);

    /**
     * Touch feedback, like iOS 26: the button grows a little as the finger lands (you feel you are holding it),
     * then springs back to its size when the finger lifts. Animated on the GPU, so it stays smooth on this unit.
     */
    static void pressable(View v) {
        // Android 8+ paints the old theme's yellow selector on a tapped/focused view; we have our own press effect
        if (android.os.Build.VERSION.SDK_INT >= 26) v.setDefaultFocusHighlightEnabled(false);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) zoom(view, true, 1.18f);
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) zoom(view, false, 1f);
                return false;
            }
        });
    }

    /** Grows a view while it is held or dragged (k = how much), or springs it back to its size (on = false). */
    static void zoom(final View v, boolean on, float k) {
        if (v == null) return;
        v.animate().cancel();
        v.animate().setListener(null);
        if (on) {
            unclip(v);
            v.animate().scaleX(k).scaleY(k).setDuration(130)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        } else {
            v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320).setInterpolator(SPRING)
                    .setListener(new android.animation.AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(android.animation.Animator a) {
                            v.animate().setListener(null);
                            reclip(v);
                        }
                    }).start();
        }
    }

    /**
     * While a button grows, nothing around it may cut it: every parent up to the screen stops clipping its
     * children and its padding, and a parent clipped to its rounded outline lets go of it. Each parent's own
     * setting is kept on the button and put back once it has sprung back to its size. A scrolling list still
     * keeps its edge (its other rows would spill out).
     */
    private static void unclip(View v) {
        if (v.getTag(R_CLIP) != null) return;               // already lifted (a second finger, a quick re-press)
        java.util.ArrayList<Object[]> saved = new java.util.ArrayList<>();
        android.view.ViewParent p = v.getParent();
        while (p instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) p;
            if (g instanceof android.widget.ScrollView || g instanceof android.widget.HorizontalScrollView
                    || g instanceof android.widget.AdapterView) break;
            saved.add(new Object[]{g, g.getClipChildren(), g.getClipToPadding(), g.getClipToOutline()});
            g.setClipChildren(false);
            g.setClipToPadding(false);
            p = g.getParent();
        }
        v.setTag(R_CLIP, saved);
    }

    @SuppressWarnings("unchecked")
    private static void reclip(View v) {
        Object t = v.getTag(R_CLIP);
        v.setTag(R_CLIP, null);
        if (!(t instanceof java.util.ArrayList)) return;
        for (Object[] s : (java.util.ArrayList<Object[]>) t) {
            android.view.ViewGroup g = (android.view.ViewGroup) s[0];
            g.setClipChildren((Boolean) s[1]);
            g.setClipToPadding((Boolean) s[2]);
        }
    }

    /** View tag key for the parents' clipping kept while a button is held. */
    private static final int R_CLIP = 0x7f0c5e01;
}
