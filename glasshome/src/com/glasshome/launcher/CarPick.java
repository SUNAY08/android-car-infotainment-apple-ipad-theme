package com.glasshome.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * "Which car do you drive?": asked once when the theme is put on (after the Gearware page), and again from
 * Appearance. The answer picks the car-start screen: Honda City plays the built-in City video, every other car
 * shows its maker's badge glowing on black. A video in "GlassHome/Startup Video" still beats both.
 *
 * <p>Badges are pictures in assets/brands/&lt;id&gt;.webp (transparent, lossless WebP, white or chrome badge). The app draws no
 * badge itself: with no picture for a maker, its name is shown in letter-spaced chrome with the maker's glow colour.
 *
 * <p>One canvas laid out on 1280 x 720 and scaled to the screen, like the Gearware page.
 */
final class CarPick {
    private CarPick() {}

    private static final String TAG = "GlassHome";
    private static final String PREFS = "car", KEY_BRAND = "brand", KEY_MODEL = "model", KEY_ASKED = "asked";

    /** A maker sold in India: id (also its picture's name), name, glow colour, models. */
    static final class Brand {
        final String id, name;
        final int glow;
        final String[] models;
        Brand(String id, String name, int glow, String... models) { this.id = id; this.name = name; this.glow = glow; this.models = models; }
    }

    /** In A-Z order. Only Honda asks for the model (Honda City gets the City start video); the rest show their badge. */
    static final Brand[] BRANDS = {
            new Brand("byd", "BYD", 0xFF3A86FF),
            new Brand("citroen", "Citro\u00ebn", 0xFFDA291C),
            new Brand("force", "Force Motors", 0xFFE53935),
            new Brand("honda", "Honda", 0xFFE4002B, "City", "Amaze", "Elevate", "City e:HEV", "Jazz", "WR-V", "Civic", "CR-V", "Brio", "Mobilio"),
            new Brand("hyundai", "Hyundai", 0xFF2E6BD6),
            new Brand("isuzu", "Isuzu", 0xFFE0242B),
            new Brand("jeep", "Jeep", 0xFFB8C4D6),
            new Brand("kia", "Kia", 0xFF9FB4D8),
            new Brand("mahindra", "Mahindra", 0xFFDD1F26),
            new Brand("suzuki", "Maruti Suzuki", 0xFFE30613),
            new Brand("mg", "MG", 0xFFD32F2F),
            new Brand("nissan", "Nissan", 0xFFC3002F),
            new Brand("renault", "Renault", 0xFFFFCC33),
            new Brand("skoda", "\u0160koda", 0xFF4BA82E),
            new Brand("tata", "Tata Motors", 0xFF2D7BE5),
            new Brand("toyota", "Toyota", 0xFFEB0A1E),
            new Brand("volkswagen", "Volkswagen", 0xFF2F7DE1),
            new Brand("volvo", "Volvo", 0xFF2D6FB7),
    };

    static final String OTHER_MODEL = "Other";

    // ------------------------------------------------------------ the answer

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static Brand brand(Context c) {
        String id = prefs(c).getString(KEY_BRAND, null);
        if (id == null) return null;
        for (Brand b : BRANDS) if (b.id.equals(id)) return b;
        return null;
    }

    static String model(Context c) { return prefs(c).getString(KEY_MODEL, null); }

    /** Asked already (answered or skipped): not asked again by itself. */
    static boolean asked(Context c) { return prefs(c).getBoolean(KEY_ASKED, false); }

    /**
     * For the anonymous daily count (Ping): only the car picked here, from this fixed list. "suzuki", "honda:city",
     * "none" (skipped or not asked yet). Never a name, an ID or anything typed.
     */
    static String countValue(Context c) {
        Brand b = brand(c);
        if (b == null) return "none";
        String m = model(c);
        if (m == null || OTHER_MODEL.equals(m)) return b.id;
        String slug = m.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return slug.isEmpty() ? b.id : b.id + ":" + slug.substring(0, Math.min(24, slug.length()));
    }

    static boolean isHondaCity(Context c) {
        Brand b = brand(c);
        String m = model(c);
        return b != null && "honda".equals(b.id) && m != null && m.startsWith("City");
    }

    /** "Honda City", "Maruti Suzuki", or null. */
    static String label(Context c) {
        Brand b = brand(c);
        if (b == null) return null;
        String m = model(c);
        return m == null || OTHER_MODEL.equals(m) ? b.name : b.name + " " + m;
    }

    private static void save(Context c, Brand b, String model) {
        prefs(c).edit().putString(KEY_BRAND, b == null ? null : b.id).putString(KEY_MODEL, model).putBoolean(KEY_ASKED, true).apply();
        Log.i(TAG, "car: " + (b == null ? "none" : b.id + " / " + model));
    }

    private static final Map<String, Bitmap> BADGES = new HashMap<>();
    private static final Map<String, Boolean> MISSING = new HashMap<>();

    /** The maker's badge from assets/brands/<id>.webp, or null when there is none in this build. */
    static Bitmap badge(Context c, Brand b) {
        if (b == null) return null;
        Bitmap bm = BADGES.get(b.id);
        if (bm != null || MISSING.containsKey(b.id)) return bm;
        try (java.io.InputStream in = c.getAssets().open("brands/" + b.id + ".webp")) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bm = BitmapFactory.decodeStream(in, null, o);
        } catch (Throwable ignored) {}
        if (bm == null) MISSING.put(b.id, true); else BADGES.put(b.id, bm);
        return bm;
    }

    /**
     * The badge (or the name in chrome) with its glow, centred in box. a = 0..1 visibility, shine = position of the light
     * streak across it (0..1, outside = none). Used by the picker tiles and the car-start screen.
     */
    static void drawBadge(Canvas c, Context ctx, Brand b, RectF box, float a, float shine, Paint p) {
        Bitmap bm = badge(ctx, b);
        float cx = box.centerX(), cy = box.centerY();
        // the glow behind: the maker's colour
        p.setShader(new RadialGradient(cx, cy, Math.max(1f, Math.max(box.width(), box.height()) * 0.62f),
                new int[]{withAlpha(b.glow, 0x70), withAlpha(b.glow, 0x1C), 0x00000000}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        p.setAlpha(Math.round(255 * a));
        c.drawRect(box.left - box.width() * 0.3f, box.top - box.height() * 0.3f, box.right + box.width() * 0.3f, box.bottom + box.height() * 0.3f, p);
        p.setShader(null);
        RectF r = new RectF();
        if (bm != null) {
            float k = Math.min(box.width() / bm.getWidth(), box.height() / bm.getHeight());
            float bw = bm.getWidth() * k, bh = bm.getHeight() * k;
            r.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f);
            // a soft halo in the badge's own shape
            Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            halo.setColorFilter(new android.graphics.PorterDuffColorFilter(b.glow, android.graphics.PorterDuff.Mode.SRC_IN));
            halo.setMaskFilter(new BlurMaskFilter(Math.max(2f, bh * 0.12f), BlurMaskFilter.Blur.NORMAL));
            halo.setAlpha(Math.round(200 * a));
            c.drawBitmap(bm, null, r, halo);
            c.saveLayer(r.left - 2, r.top - 2, r.right + 2, r.bottom + 2, null);
            p.setAlpha(Math.round(255 * a));
            c.drawBitmap(bm, null, r, p);
        } else {
            String word = b.name.toUpperCase(Locale.ROOT);
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            q.setTypeface(Ui.D_BOLD);
            q.setTextAlign(Paint.Align.CENTER);
            q.setLetterSpacing(0.18f);
            float size = box.height() * 0.42f;
            q.setTextSize(size);
            float tw = q.measureText(word);
            if (tw > box.width()) { size *= box.width() / tw; q.setTextSize(size); tw = q.measureText(word); }
            float base = cy + size * 0.36f;
            q.setColor(b.glow);
            q.setAlpha(Math.round(190 * a));
            q.setMaskFilter(new BlurMaskFilter(Math.max(2f, size * 0.22f), BlurMaskFilter.Blur.NORMAL));
            c.drawText(word, cx, base, q);
            q.setMaskFilter(null);
            r.set(cx - tw / 2f - size * 0.3f, base - size * 1.1f, cx + tw / 2f + size * 0.3f, base + size * 0.35f);
            c.saveLayer(r.left, r.top, r.right, r.bottom, null);
            q.setShader(new LinearGradient(0, base - size * 0.75f, 0, base, new int[]{0xFFFFFFFF, 0xFFE3E6EA, 0xFF8E949C, 0xFFF4F5F7},
                    new float[]{0f, 0.46f, 0.54f, 1f}, Shader.TileMode.CLAMP));
            q.setAlpha(Math.round(255 * a));
            c.drawText(word, cx, base, q);
        }
        if (shine > 0f && shine < 1f) {                      // light sliding over polished metal, kept inside the badge
            float x = r.left - r.width() * 0.35f + r.width() * 1.7f * shine;
            p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP));
            p.setAlpha(255);
            c.save();
            c.rotate(-18, x, cy);
            float wide = Math.max(8f, r.width() * 0.22f);      // a broad soft sheen...
            p.setShader(new LinearGradient(x - wide, 0, x + wide, 0, new int[]{0x00FFFFFF, 0x55FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(x - wide, r.top - r.height(), x + wide, r.bottom + r.height(), p);
            float thin = Math.max(3f, r.width() * 0.045f);     // ...with a sharp bright edge in it
            p.setShader(new LinearGradient(x - thin, 0, x + thin, 0, new int[]{0x00FFFFFF, 0xF5FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(x - thin, r.top - r.height(), x + thin, r.bottom + r.height(), p);
            float x2 = x - wide * 1.2f, t2 = thin * 0.6f;      // and a fainter second edge behind, like a real reflection
            p.setShader(new LinearGradient(x2 - t2, 0, x2 + t2, 0, new int[]{0x00FFFFFF, 0x80FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(x2 - t2, r.top - r.height(), x2 + t2, r.bottom + r.height(), p);
            c.restore();
            p.setXfermode(null);
            p.setShader(null);
        }
        c.restore();
        p.setAlpha(255);
    }

    static int withAlpha(int color, int alpha) { return (color & 0x00FFFFFF) | (alpha << 24); }

    // ------------------------------------------------------------ the page

    private static Page showing;

    static boolean showing() { return showing != null; }

    /** then runs once the page is closed (answer, skip or Back); may be null. */
    static void show(MainActivity a, Runnable then) { show(a, then, false); }

    /** The Start Screen page (Start Screen app, Appearance): the same makers, plus your own video and a preview. */
    static void showSettings(MainActivity a) { show(a, null, true); }

    static void refresh() { if (showing != null) { showing.state(); showing.invalidate(); } }

    /** The activity ends (restart, theme change): drop its page, or showing() would stay true and block Back and Home. */
    static void hideFrom(MainActivity a) { if (showing != null && showing.a == a) hide(); }

    /** What plays when the car starts, in a few words. */
    static String now(Context c) {
        java.io.File v = Welcome.userVideo();
        if (v != null) return "Your video: " + v.getName().replaceAll("\\.[^.]+$", "");
        Brand b = brand(c);
        if (b == null) return "Gearware Auto logo";
        if (isHondaCity(c)) return label(c) + " \u00b7 video";
        return b.name + (hasVideo(c, b) ? " \u00b7 video" : " \u00b7 badge");
    }

    static boolean hasVideo(Context c, Brand b) {
        try { c.getAssets().open("brands/" + b.id + ".mp4").close(); return true; } catch (Throwable t) { return false; }
    }

    static void show(MainActivity a, Runnable then, boolean settings) {
        hide();
        showing = new Page(a, then, settings);
        a.rootView().addView(showing, new FrameLayout.LayoutParams(-1, -1));
        Log.i(TAG, "car: picker up");
    }

    static void hide() {
        Page p = showing;
        showing = null;
        if (p != null && p.getParent() != null) ((ViewGroup) p.getParent()).removeView(p);
    }

    /** Back: from the models to the makers, from there out (counts as skipped). */
    static void back() {
        Page p = showing;
        if (p == null) return;
        if (p.brand != null) { p.brand = null; p.invalidate(); }
        else p.finish(null, null, false);
    }

    private static final class Page extends android.view.View {
        final MainActivity a;
        private final Runnable then;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF[] tiles = new RectF[BRANDS.length];
        private final RectF skip = new RectF(), backBox = new RectF(), mine = new RectF(), builtIn = new RectF(), play = new RectF();
        final boolean settings;
        private RectF[] modelBoxes = new RectF[0];
        Brand brand;
        private int pressed = -1;                    // tile / model index; -2 skip, -3 back
        private final Motion.Press press = new Motion.Press();
        private final long t0 = SystemClock.uptimeMillis();
        private boolean done;
        /** Read once (and on refresh), not on every frame: they look at files. */
        private boolean ownVideo;
        private String nowText = "";

        void state() {
            ownVideo = Welcome.userVideo() != null;
            nowText = now(a);
        }

        Page(MainActivity a, Runnable then, boolean settings) {
            super(a);
            this.a = a;
            this.then = then;
            this.settings = settings;
            setClickable(true);
            setBackgroundColor(0xFF000000);
            for (int i = 0; i < tiles.length; i++) tiles[i] = new RectF();
            Brand now = CarPick.brand(a);
            setContentDescription("Which car do you drive?" + (now == null ? "" : " Now: " + CarPick.label(a)));
            if (settings) state();
        }

        void finish(Brand b, String model, boolean answered) {
            if (done) return;
            done = true;
            if (answered) save(a, b, model);
            else if (!asked(a)) prefs(a).edit().putBoolean(KEY_ASKED, true).apply();
            hide();
            if (showing == null && getParent() != null) ((ViewGroup) getParent()).removeView(this);
            if (then != null) then.run();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w < 2 || h < 2) return;
            float u = Math.min(w / Fit.BASE_W, h / Fit.BASE_H);
            float left = (w - Fit.BASE_W * u) / 2f, top = (h - Fit.BASE_H * u) / 2f;
            float t = (SystemClock.uptimeMillis() - t0) / 1000f;
            if (press.step() | t < 3f) postInvalidateOnAnimation();
            float in = Math.min(1f, t / 0.5f);

            String title = brand == null ? (settings ? "Start Screen" : "Which car do you drive?") : brand.name;
            String sub = brand == null ? "Your car's badge lights up every time you start the car."
                    : "Pick your model. Honda City gets the City start video.";
            if (settings && brand == null) {
                sub = "Now: " + nowText;
                if (ownVideo) sub += "   (your video plays first; remove it to use your car's)";
            }
            text(c, title, left + 640 * u, top + 70 * u, 38 * u, Ui.D_BOLD, 0xFFFFFFFF, Paint.Align.CENTER, in);
            text(c, sub, left + 640 * u, top + 108 * u, 18 * u, Ui.REG, 0xFF9AA3B2, Paint.Align.CENTER, in);

            // top corners: Back (models only) and Skip
            skip.set(left + 1110 * u, top + 26 * u, left + 1250 * u, top + 70 * u);
            pill(c, skip, settings ? "Done" : "Skip", press.of(-2), u, settings ? 0xFF0A66FF : 0xFF2A2D33);
            if (settings && brand == null) {                 // your own video, and a look at it
                boolean own = ownVideo;
                float y0 = top + 650 * u, y1 = top + 700 * u, bw = 260 * u, g = 16 * u;
                float total = own ? bw * 3 + g * 2 : bw * 2 + g, x0 = left + (Fit.BASE_W * u - total) / 2f;
                mine.set(x0, y0, x0 + bw, y1);
                pill(c, mine, own ? "Change My Video\u2026" : "Use My Own Video\u2026", press.of(-4), u, 0xFF2A2D33);
                if (own) { builtIn.set(mine.right + g, y0, mine.right + g + bw, y1); pill(c, builtIn, "Remove My Video", press.of(-5), u, 0xFF2A2D33); }
                else builtIn.setEmpty();
                float px = (own ? builtIn.right : mine.right) + g;
                play.set(px, y0, px + bw, y1);
                pill(c, play, "\u25B6  Preview", press.of(-6), u, 0xFF0A66FF);
            } else { mine.setEmpty(); builtIn.setEmpty(); play.setEmpty(); }
            if (brand != null) {
                backBox.set(left + 30 * u, top + 26 * u, left + 170 * u, top + 70 * u);
                pill(c, backBox, "\u2039  Makers", press.of(-3), u, 0xFF2A2D33);
            } else backBox.setEmpty();

            if (brand == null) drawMakers(c, left, top, u, t);
            else drawModels(c, left, top, u);
        }

        private void drawMakers(Canvas c, float left, float top, float u, float t) {
            int cols = 6, rows = (tiles.length + cols - 1) / cols;
            float gap = 14 * u, gx = 40 * u, gw = (Fit.BASE_W * u - gx * 2 - gap * (cols - 1)) / cols;
            float areaTop = top + 140 * u, areaH = (Fit.BASE_H - (settings ? 240 : 160)) * u;
            float th = Math.min(gw * 0.85f, (areaH - gap * (rows - 1)) / rows);
            Brand now = CarPick.brand(a);
            for (int i = 0; i < tiles.length; i++) {
                int r = i / cols, col = i % cols;
                int inRow = Math.min(cols, tiles.length - r * cols);
                float rowLeft = left + (Fit.BASE_W * u - (gw * inRow + gap * (inRow - 1))) / 2f;
                RectF box = tiles[i];
                box.set(rowLeft + col * (gw + gap), areaTop + r * (th + gap), rowLeft + col * (gw + gap) + gw, areaTop + r * (th + gap) + th);
                float appear = Math.max(0f, Math.min(1f, (t - 0.05f * i) / 0.4f));
                tile(c, box, BRANDS[i], appear, press.of(i), BRANDS[i] == now, u, t - 0.05f * i);
            }
        }

        private void tile(Canvas c, RectF box, Brand b, float a, float down, boolean current, float u, float t) {
            float rad = 18 * u, lit = current ? 1f : down;
            c.save();
            c.scale(1f - 0.05f * down, 1f - 0.05f * down, box.centerX(), box.centerY());
            p.setShader(new LinearGradient(0, box.top, 0, box.bottom, 0xFF15171B, 0xFF0B0C0E, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round(255 * a));
            c.drawRoundRect(box, rad, rad, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, (1f + 1.5f * lit) * u));
            p.setColor(Motion.mix(0xFFFFFFFF, b.glow | 0xFF000000, lit));
            p.setAlpha(Math.round((60 + 195 * lit) * a));
            c.drawRoundRect(box, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            c.save();
            c.clipRect(box);
            RectF badge = new RectF(box.left + box.width() * 0.16f, box.top + box.height() * 0.14f, box.right - box.width() * 0.16f, box.top + box.height() * 0.68f);
            float shine = (t - 0.4f) / 0.9f;
            drawBadge(c, getContext(), b, badge, a, shine, p);
            c.restore();
            text(c, b.name, box.centerX(), box.bottom - box.height() * 0.1f, 14 * u, Ui.MED, 0xFFC7CDD6, Paint.Align.CENTER, a);
            c.restore();
        }

        private void drawModels(Canvas c, float left, float top, float u) {
            int n = brand.models.length + 1, cols = 5, rows = (n + cols - 1) / cols;
            float gap = 12 * u, bw = 220 * u, bh = Math.min(64 * u, ((Fit.BASE_H - 300) * u - gap * (rows - 1)) / rows);
            RectF big = new RectF(left + 440 * u, top + 128 * u, left + 840 * u, top + 228 * u);
            drawBadge(c, getContext(), brand, big, 1f, -1f, p);
            if (modelBoxes.length != n) { modelBoxes = new RectF[n]; for (int i = 0; i < n; i++) modelBoxes[i] = new RectF(); }
            String current = brand == CarPick.brand(a) ? model(a) : null;
            float areaTop = top + 260 * u;
            for (int i = 0; i < n; i++) {
                int r = i / cols, col = i % cols, inRow = Math.min(cols, n - r * cols);
                float rowLeft = left + (Fit.BASE_W * u - (bw * inRow + gap * (inRow - 1))) / 2f;
                RectF box = modelBoxes[i];
                box.set(rowLeft + col * (bw + gap), areaTop + r * (bh + gap), rowLeft + col * (bw + gap) + bw, areaTop + r * (bh + gap) + bh);
                String m = i < brand.models.length ? brand.models[i] : OTHER_MODEL;
                boolean on = m.equals(current);
                pill(c, box, i < brand.models.length ? m : "Other / not listed", press.of(i), u, on ? CarPick.withAlpha(brand.glow, 0xCC) : 0xFF1C1F24);
            }
        }

        private void pill(Canvas c, RectF box, String label, float down, float u, int fill) {
            float rad = box.height() / 2f;
            c.save();
            c.scale(1f - 0.05f * down, 1f - 0.05f * down, box.centerX(), box.centerY());
            p.setShader(null);
            p.setColor(Motion.mix(fill, Icons.lighten(fill, 0.18f), down));
            c.drawRoundRect(box, rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, u));
            p.setColor(0x22FFFFFF);
            c.drawRoundRect(box, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
            float size = Math.min(19 * u, box.height() * 0.36f);
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            q.setTypeface(Ui.MED);
            q.setTextSize(size);
            while (q.measureText(label) > box.width() - 20 * u && size > 8) { size -= 1; q.setTextSize(size); }
            text(c, label, box.centerX(), box.centerY() + size * 0.36f, size, Ui.MED, 0xFFFFFFFF, Paint.Align.CENTER, 1f);
            c.restore();
        }

        private void text(Canvas c, String s, float x, float y, float size, android.graphics.Typeface f, int color, Paint.Align al, float a) {
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            q.setTypeface(f);
            q.setTextSize(size);
            q.setTextAlign(al);
            q.setColor(color);
            q.setAlpha(Math.round(Color.alpha(color) * a));
            c.drawText(s, x, y, q);
        }

        private int hit(float x, float y) {
            if (skip.contains(x, y)) return -2;
            if (!mine.isEmpty() && mine.contains(x, y)) return -4;
            if (!builtIn.isEmpty() && builtIn.contains(x, y)) return -5;
            if (!play.isEmpty() && play.contains(x, y)) return -6;
            if (!backBox.isEmpty() && backBox.contains(x, y)) return -3;
            if (brand == null) { for (int i = 0; i < tiles.length; i++) if (tiles[i].contains(x, y)) return i; }
            else for (int i = 0; i < modelBoxes.length; i++) if (modelBoxes[i].contains(x, y)) return i;
            return -1;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int h = hit(e.getX(), e.getY());
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: pressed = h; if (h != -1) press.down(h); invalidate(); return true;
                case MotionEvent.ACTION_MOVE: if (h != pressed && pressed != -1) { pressed = -1; press.up(); invalidate(); } return true;
                case MotionEvent.ACTION_CANCEL: pressed = -1; press.up(); invalidate(); return true;
                case MotionEvent.ACTION_UP:
                    int was = pressed;
                    pressed = -1;
                    press.up();
                    if (was != -1 && was == h) tap(was);
                    invalidate();
                    return true;
            }
            return true;
        }

        private void tap(int i) {
            if (i == -2) { finish(null, null, false); return; }
            if (i == -3) { brand = null; return; }
            if (i == -4) { a.chooseStartVideo(); return; }
            if (i == -5) { a.resetStartVideo(); return; }
            if (i == -6) { a.previewStart(); return; }
            if (brand == null) {
                if (BRANDS[i].models.length == 0) {          // just the badge
                    if (settings) { save(a, BRANDS[i], null); state(); } else finish(BRANDS[i], null, true);
                    return;
                }
                brand = BRANDS[i]; modelBoxes = new RectF[0]; return;
            }
            String m = i < brand.models.length ? brand.models[i] : OTHER_MODEL;
            if (settings) { save(a, brand, m); brand = null; state(); return; }
            finish(brand, m, true);
        }
    }

    private static final class Color { static int alpha(int c) { return c >>> 24; } }
}
