package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.util.Locale;

/** Pieces for the Now Playing screen: generated cover art, title cleanup, play button, equalizer bars. */
final class MusicUi {
    /** A round "refresh" arrow (a circle with a gap and an arrow head); turns once when tapped. */
    static final class RefreshIcon extends android.view.View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();
        private final android.graphics.Path head = new android.graphics.Path();
        RefreshIcon(android.content.Context c) {
            super(c);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            p.setColor(0xFFFFFFFF);
        }
        void spin() { animate().cancel(); setRotation(0); animate().rotation(360).setDuration(650).start(); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float s = Math.min(getWidth(), getHeight()), cx = getWidth() / 2f, cy = getHeight() / 2f, rad = s * 0.22f;
            p.setStrokeWidth(Math.max(2f, s * 0.065f));
            r.set(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(r, -60, 290, false, p);
            double a = Math.toRadians(-60);
            float ex = cx + (float) (rad * Math.cos(a)), ey = cy + (float) (rad * Math.sin(a)), hl = s * 0.11f;
            head.reset();
            head.moveTo(ex - hl, ey - hl * 0.15f);
            head.lineTo(ex, ey);
            head.lineTo(ex - hl * 0.15f, ey + hl);
            c.drawPath(head, p);
        }
    }

    private MusicUi() {}

    private static final int[][] PALETTE = {
            {0xFFFF5E62, 0xFFFF9966}, {0xFF7F7FD5, 0xFF86A8E7}, {0xFFEE0979, 0xFFFF6A00}, {0xFF11998E, 0xFF38EF7D},
            {0xFFFC466B, 0xFF3F5EFB}, {0xFF8E2DE2, 0xFF4A00E0}, {0xFFF7971E, 0xFFFFD200}, {0xFF00B4DB, 0xFF0083B0},
            {0xFFDA4453, 0xFF89216B}, {0xFF2193B0, 0xFF6DD5ED},
    };

    static int[] colors(String seed) {
        return PALETTE[Math.abs((seed == null ? "" : seed).hashCode()) % PALETTE.length];
    }

    /** A cover for songs that come without artwork: gradient, record grooves and a note, coloured per song. */
    /** Made covers are remembered (up to ~2 MB): a song change used to draw one per Up Next row, 70 at a time. */
    private static final android.util.LruCache<String, Bitmap> ARTS = new android.util.LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };

    static Bitmap art(String seed, int size) {
        String key = seed + "|" + size;
        Bitmap hit = ARTS.get(key);
        if (hit != null && !hit.isRecycled()) return hit;
        hit = makeArt(seed, size);
        ARTS.put(key, hit);
        return hit;
    }

    private static Bitmap makeArt(String seed, int size) {
        int[] c = colors(seed);
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, size, size, c[0], c[1], Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, size, size, p);
        p.setShader(new RadialGradient(size * 0.25f, size * 0.2f, size * 0.8f, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, size, size, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1, size / 200f));
        p.setColor(0x1FFFFFFF);
        for (float r = size * 0.16f; r < size * 0.75f; r += size * 0.045f) cv.drawCircle(size * 0.5f, size * 0.5f, r, p);
        float g = size * 0.36f;
        Glyphs.draw(cv, Glyphs.MUSIC, (size - g) / 2f, (size - g) / 2f, g, 0xE6FFFFFF);
        return b;
    }

    /** "UFF Full Video | BANG BANG! | Hrithik ..." -> {"UFF", "BANG BANG! · Hrithik ..."} */
    static String[] clean(String title) {
        if (title == null) return new String[]{null, null};
        String t = title.replaceAll("(?i)\\b(full|official|lyrical|lyric|audio|video|song|hd|4k|8k|1080p|remastered|music)\\b", " ")
                .replaceAll("(?i)\\((\\s*)\\)|\\[(\\s*)\\]", " ")
                .replaceAll("\\s{2,}", " ").trim();
        String[] parts = t.split("\\s*[|｜]\\s*");
        String main = parts[0].replaceAll("^[\\-:–\\s]+|[\\-:–\\s]+$", "").trim();
        if (main.isEmpty()) main = title.trim();
        StringBuilder rest = new StringBuilder();
        for (int i = 1; i < parts.length && i < 3; i++) {
            String x = parts[i].trim();
            if (x.isEmpty()) continue;
            if (rest.length() > 0) rest.append(" · ");
            rest.append(x);
        }
        return new String[]{main, rest.length() == 0 ? null : rest.toString()};
    }

    static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /** Big white round play / pause button. */
    static final class PlayButton extends View {
        private boolean playing;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        PlayButton(Context c) { super(c); setClickable(true); Ui.pressable(this); }
        void set(boolean on) { if (on != playing) { playing = on; invalidate(); } }
        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            p.setColor(0xFFFFFFFF);
            c.drawCircle(getWidth() / 2f, getHeight() / 2f, s / 2f, p);
            float g = s * 0.42f;
            float dx = playing ? 0 : s * 0.03f;
            Glyphs.draw(c, playing ? Glyphs.PAUSE : Glyphs.PLAY, (getWidth() - g) / 2f + dx, (getHeight() - g) / 2f, g, 0xFF1C1C1E);
        }
    }

    /** Round glass button with a glyph (previous / next). */
    static final class RoundGlyph extends View {
        private final int glyph;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), e = new Paint(Paint.ANTI_ALIAS_FLAG);
        RoundGlyph(Context c, int glyph) {
            super(c);
            this.glyph = glyph;
            setClickable(true);
            Ui.pressable(this);
            p.setColor(0x26FFFFFF);
            e.setStyle(Paint.Style.STROKE);
            e.setStrokeWidth(Math.max(1, Ui.dp(1)));
            e.setColor(0x33FFFFFF);
        }
        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()), cx = getWidth() / 2f, cy = getHeight() / 2f;
            c.drawCircle(cx, cy, s / 2f - 1, p);
            c.drawCircle(cx, cy, s / 2f - 1, e);
            float g = s * 0.4f;
            Glyphs.draw(c, glyph, cx - g / 2f, cy - g / 2f, g, 0xFFFFFFFF);
        }
    }

    /** Small animated equalizer bars shown while music plays. */
    static final class EqBars extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler h = new Handler(Looper.getMainLooper());
        private boolean on;
        private long t;
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                t++;
                invalidate();
                if (on && isShown() && getWindowVisibility() == VISIBLE) h.postDelayed(this, 140);   // paused while hidden
            }
        };
        EqBars(Context c) { super(c); p.setColor(0xFFFFFFFF); }
        void set(boolean playing) {
            if (playing == on) return;
            on = playing;
            h.removeCallbacks(tick);
            if (on) h.post(tick); else invalidate();
        }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); h.removeCallbacks(tick); }
        @Override protected void onWindowVisibilityChanged(int v) {
            super.onWindowVisibilityChanged(v);
            h.removeCallbacks(tick);
            if (on && v == VISIBLE) h.post(tick);
        }
        @Override protected void onVisibilityChanged(View changed, int v) {
            super.onVisibilityChanged(changed, v);
            h.removeCallbacks(tick);
            if (on && isShown()) h.post(tick);
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), hh = getHeight(), bw = w / 5f;
            double[] ph = {0.0, 1.7, 3.1};
            for (int i = 0; i < 3; i++) {
                float f = on ? (float) (0.35 + 0.65 * Math.abs(Math.sin(t * 0.55 + ph[i]))) : 0.3f;
                float x = i * bw * 2;
                c.drawRoundRect(x, hh * (1 - f), x + bw, hh, bw / 2f, bw / 2f, p);
            }
        }
    }

    /** Apple Music's play / pause: a plain white glyph, no circle. */
    static final class PlainPlay extends View {
        private boolean playing;
        PlainPlay(Context c) { super(c); setClickable(true); Ui.pressable(this); }
        void set(boolean on) { if (on != playing) { playing = on; invalidate(); } }
        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) * 0.62f;
            Glyphs.draw(c, playing ? Glyphs.PAUSE : Glyphs.PLAY, (getWidth() - s) / 2f, (getHeight() - s) / 2f, s, 0xFFFFFFFF);
        }
    }

    /** A list that scrolls under the finger even inside swipeable screens (no parent can take the gesture away). */
    static final class TouchScroll extends android.widget.ScrollView {
        TouchScroll(Context c) { super(c); setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS); }
        @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && getParent() != null)
                getParent().requestDisallowInterceptTouchEvent(true);
            return super.onInterceptTouchEvent(e);
        }
    }

    /** A cover that is always square, as tall as the space it gets. */
    static final class SquareImage extends android.widget.ImageView {
        SquareImage(Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) { super.onMeasure(h, h); }
    }

    /** iPhone-style vertical volume pill: drag up / down. Uses the music volume. */
    static final class VolumeSlider extends View {
        interface Listener { void onLevel(float f); void onRelease(); }
        private float level = 0.5f;
        private Listener listener;
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path clip = new android.graphics.Path();
        VolumeSlider(Context c) {
            super(c);
            bg.setColor(0x33FFFFFF);
            fill.setColor(0xF2FFFFFF);
        }
        /** Apple Music style: a thin line between a small and a big speaker, drag left / right. */
        boolean horizontal;
        int glyph = Glyphs.SPEAKER;                 // SUN for the brightness slider
        int tint;                                   // Control Center: the symbol's own colour (yellow sun, blue speaker); 0 = grey/white
        View zoomView;                              // what grows while dragged (the glass capsule around it); null = the slider itself
        void setListener(Listener l) { listener = l; }
        /** Another volume slider that shows the same level (the home card's line follows the music screen's). */
        VolumeSlider follower;
        void set(float f) {
            if (!dragging) { level = clamp(f); invalidate(); }
            if (follower != null && follower != this) follower.set(f);
        }
        float level() { return level; }
        private float barLeft() { return getHeight() * 1.1f; }
        private float barRight() { return getWidth() - getHeight() * 1.2f; }
        private boolean dragging;
        private static float clamp(float f) { return Math.max(0f, Math.min(1f, f)); }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                Ui.zoom(zoomView != null ? zoomView : this, true, horizontal ? 1.10f : 1.14f);   // grows under the finger
            }
            if (a == android.view.MotionEvent.ACTION_DOWN || a == android.view.MotionEvent.ACTION_MOVE) {
                level = horizontal ? clamp((e.getX() - barLeft()) / Math.max(1f, barRight() - barLeft()))
                        : clamp(1f - e.getY() / getHeight());
                invalidate();
                if (listener != null) listener.onLevel(level);
                return true;
            }
            if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                dragging = false;
                Ui.zoom(zoomView != null ? zoomView : this, false, 1f);
                invalidate();
                if (listener != null) listener.onRelease();
                return true;
            }
            return true;
        }
        @Override protected void onDraw(Canvas c) {
            if (horizontal) {
                float h = getHeight(), l = barLeft(), r = barRight(), cy = h / 2f, t = dragging ? h * 0.30f : h * 0.18f;
                bg.setColor(0x40FFFFFF);
                fill.setColor(dragging ? 0xFFFFFFFF : 0xD9FFFFFF);
                c.drawRoundRect(new android.graphics.RectF(l, cy - t / 2f, r, cy + t / 2f), t / 2f, t / 2f, bg);
                if (level > 0) c.drawRoundRect(new android.graphics.RectF(l, cy - t / 2f, l + (r - l) * level, cy + t / 2f), t / 2f, t / 2f, fill);
                float s1 = h * 0.5f, s2 = h * 0.72f;
                Glyphs.draw(c, glyph, l - h * 0.85f, cy - s1 / 2f, s1, 0x99FFFFFF);
                Glyphs.draw(c, glyph, r + h * 0.3f, cy - s2 / 2f, s2, 0x99FFFFFF);
                return;
            }
            float w = getWidth(), h = getHeight(), r = w * 0.5f;            // capsule: fully round ends, like iOS
            clip.reset();
            clip.addRoundRect(new android.graphics.RectF(0, 0, w, h), r, r, android.graphics.Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.drawRect(0, 0, w, h, bg);
            c.drawRect(0, h * (1 - level), w, h, fill);
            c.restore();
            float g = w * 0.46f;
            int col = tint != 0 ? tint : level > 0.12f ? 0xFF3A3A3C : 0xFFFFFFFF;
            Glyphs.draw(c, glyph, (w - g) / 2f, h - g - w * 0.25f, g, col);
        }
    }
}
