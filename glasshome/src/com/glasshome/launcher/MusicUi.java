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

    /** Made covers are remembered (up to ~2 MB): a song change used to draw one per Up Next row, 70 at a time. */
    private static final android.util.LruCache<String, Bitmap> ARTS = new android.util.LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };

    /** The one stand-in for songs without a cover: the bundled music-placeholder.png, whichever app plays them. */
    static Bitmap art(String seed, int size) {
        String key = "none|" + size;
        Bitmap hit = ARTS.get(key);
        if (hit != null && !hit.isRecycled()) return hit;
        hit = Icons.darkNoteTile(size);
        ARTS.put(key, hit);
        return hit;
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
        private final Ui.Swap swap = new Ui.Swap();
        void set(boolean on) { if (on != playing) { swap.from(playing ? Glyphs.PAUSE : Glyphs.PLAY, this); playing = on; invalidate(); } }
        @Override public CharSequence getContentDescription() { return playing ? "Pause" : "Play"; }
        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            p.setColor(0xFFFFFFFF);
            c.drawCircle(getWidth() / 2f, getHeight() / 2f, s / 2f, p);
            float g = s * 0.42f;
            float dx = playing ? 0 : s * 0.03f;
            swap.draw(c, this, playing ? Glyphs.PAUSE : Glyphs.PLAY, getWidth() / 2f + dx, getHeight() / 2f, g, 0xFF1C1C1E);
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
            setContentDescription(Glyphs.name(glyph));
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

    /** Apple Music play / pause matching the Screen Saver player: a 63dp glyph inside a 116dp glass circle. */
    static final class PlainPlay extends View {
        private boolean playing;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        PlainPlay(Context c) {
            super(c);
            setClickable(true);
            Ui.pressable(this);
            t.setColor(0x2E000000);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(0x42FFFFFF);
        }
        private final Ui.Swap swap = new Ui.Swap();
        void set(boolean on) { if (on != playing) { swap.from(playing ? Glyphs.PAUSE : Glyphs.PLAY, this); playing = on; invalidate(); } }
        @Override public CharSequence getContentDescription() { return playing ? "Pause" : "Play"; }
        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            // at a 128dp box: glyph 63dp, glass circle radius 58dp = Screen Saver's playBack(sz * 0.92)
            float g = s * 0.492f, rad = g * 0.92f, cx = getWidth() / 2f, cy = getHeight() / 2f;
            c.drawCircle(cx, cy, rad, t);
            p.setStrokeWidth(Math.max(1f, rad * 0.055f));
            c.drawCircle(cx, cy, rad, p);
            swap.draw(c, this, playing ? Glyphs.PAUSE : Glyphs.PLAY, cx, cy, g, 0xFFFFFFFF);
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

    /**
     * The volume / brightness slider, everywhere: an iPhone-style capsule that fills up, or (horizontal) a thin line
     * between a small and a big symbol. What it shows glides to its level: closely behind the finger while it is held,
     * calmly when the level changes elsewhere or when you tap far away, so it never jumps.
     */
    static final class VolumeSlider extends View {
        interface Listener { void onLevel(float f); void onRelease(); }
        /** Levels the finger can tell apart: a finger resting on the glass doesn't send the same level again and again. */
        private static final int STEPS = 100;
        private float level = 0.5f;
        private final Motion.Ease shown = new Motion.Ease(), grow = new Motion.Ease();
        private boolean drawn, dragging;
        private int sent = -1;
        private Listener listener;
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF box = new android.graphics.RectF();
        private static final int TRACK = 0x33FFFFFF, FILLED = 0xF7FFFFFF;
        /** Track above, fill below, one pixel of blend between them; moved to the level by its matrix. */
        private final android.graphics.LinearGradient split = new android.graphics.LinearGradient(0, -0.5f, 0, 0.5f,
                TRACK, FILLED, android.graphics.Shader.TileMode.CLAMP);
        private final android.graphics.Matrix at = new android.graphics.Matrix();

        VolumeSlider(Context c) {
            super(c);
            rim.setStyle(Paint.Style.STROKE);
            rim.setColor(0x33FFFFFF);
        }
        /** Apple Music style: a thin line between a small and a big speaker, drag left / right. */
        boolean horizontal;
        /** Music page: exact Screen Saver sizes (6.5dp bar, 8.75dp thumb, 23dp / 34.6dp speakers). */
        boolean saverStyle;
        /** saverStyle: dp beside the track, where the speakers stand (the seek bar next to it uses the same). */
        static final float SAVER_LEFT = 56f, SAVER_RIGHT = 66f;
        /** Drive view: a thick line with a large grip, and this many dp beside it on both ends. */
        boolean big;
        static final float BIG_EDGE = 92f, BIG_THIN = 16f, BIG_THICK = 22f;
        int glyph = Glyphs.SPEAKER;                 // SUN for the brightness slider
        int tint;                                   // Control Center: the symbol's own colour (yellow sun, blue speaker); 0 = grey/white
        View zoomView;                              // what grows while dragged (the glass capsule around it); null = the slider itself
        /** Told when the level was changed from elsewhere (the car's keys, another slider). */
        Listener outside;
        void setListener(Listener l) { listener = l; }
        /** Other sliders that show the same level (the home card, home widgets, the Dock's pop-up). */
        private final java.util.ArrayList<VolumeSlider> followers = new java.util.ArrayList<>();
        void addFollower(VolumeSlider s) {
            if (s == null || s == this || followers.contains(s)) return;
            followers.add(s);
        }
        void removeFollower(VolumeSlider s) { followers.remove(s); }
        void set(float f) {
            if (!dragging && level != clamp(f)) {
                level = clamp(f);
                invalidate();
                if (outside != null) outside.onLevel(level);
            }
            for (int i = 0; i < followers.size(); i++) {
                VolumeSlider s = followers.get(i);
                if (s != null && s != this) s.set(f);
            }
        }
        boolean isDragging() { return dragging; }
        float level() { return level; }
        private float barLeft() { return horizontal && big ? Ui.dp(BIG_EDGE) : horizontal && saverStyle ? Ui.dp(SAVER_LEFT) : getHeight() * 1.1f; }
        private float barRight() { return horizontal && big ? getWidth() - Ui.dp(BIG_EDGE) : horizontal && saverStyle ? getWidth() - Ui.dp(SAVER_RIGHT) : getWidth() - getHeight() * 1.2f; }
        private static float clamp(float f) { return Math.max(0f, Math.min(1f, f)); }

        /** The user's own change: tells the listener once per step. */
        private void move(float f) {
            level = clamp(f);
            invalidate();
            int step = Math.round(level * STEPS);
            if (step == sent) return;
            sent = step;
            if (listener != null) listener.onLevel(level);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                dragging = true;
                sent = -1;
                getParent().requestDisallowInterceptTouchEvent(true);
                Ui.grab(this, zoomView, true, horizontal ? 1.06f : 1.08f);   // grows under the finger
            }
            if (a == android.view.MotionEvent.ACTION_DOWN || a == android.view.MotionEvent.ACTION_MOVE) {
                move(horizontal ? (e.getX() - barLeft()) / Math.max(1f, barRight() - barLeft()) : 1f - e.getY() / getHeight());
            } else if (dragging && (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL)) {
                dragging = false;
                Ui.grab(this, zoomView, false, 1f);
                invalidate();
                if (listener != null) listener.onRelease();
            }
            return true;
        }

        private final Runnable wheelDone = new Runnable() { @Override public void run() { if (listener != null) listener.onRelease(); } };

        /** A mouse wheel over the slider: 5% a notch. */
        @Override public boolean onGenericMotionEvent(android.view.MotionEvent e) {
            if (e.getActionMasked() != android.view.MotionEvent.ACTION_SCROLL || dragging) return super.onGenericMotionEvent(e);
            move(level + 0.05f * e.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL));
            removeCallbacks(wheelDone);
            postDelayed(wheelDone, 300);
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            shown.to = level;
            if (!drawn) { shown.snap(level); drawn = true; }
            grow.to = dragging ? 1f : 0f;
            boolean more = shown.step(dragging ? 38f : 13f);
            more |= grow.step(20f);
            if (more) postInvalidateOnAnimation();
            if (horizontal) line(c); else capsule(c);
        }

        private void line(Canvas c) {
            float h = getHeight(), l = barLeft(), r = barRight(), s1, s2, gap1, gap2, thin, thick;
            if (big) {
                thin = Ui.dp(BIG_THIN); thick = Ui.dp(BIG_THICK);
                s1 = Ui.dp(30); s2 = Ui.dp(38); gap1 = Ui.dp(32); gap2 = gap1;
            } else if (saverStyle) {
                thin = Ui.dp(6.5f); thick = Ui.dp(9.5f);
                s1 = Ui.dp(23.04f); s2 = Ui.dp(34.56f); gap1 = Ui.dp(14f); gap2 = gap1;
            } else {
                thin = Math.max(2, Math.round(h * 0.18f)); thick = h * 0.30f;
                s1 = h * 0.5f; s2 = h * 0.72f; gap1 = h * 0.35f; gap2 = h * 0.3f;
            }
            float cy = track(box, l, r, h, thin, thick, grow.v), t = box.height(), x = l + (r - l) * shown.v;
            bg.setColor(0x40FFFFFF);
            c.drawRoundRect(box, t / 2f, t / 2f, bg);
            fill.setColor(Motion.mix(saverStyle ? 0xF2FFFFFF : 0xE6FFFFFF, 0xFFFFFFFF, grow.v));
            if (shown.v > 0f) {
                box.right = Math.max(l + t, x);
                c.drawRoundRect(box, t / 2f, t / 2f, fill);
            }
            if (saverStyle || big) thumb(c, fill, x, cy, t);
            Glyphs.draw(c, glyph, l - gap1 - s1, cy - s1 / 2f, s1, 0x99FFFFFF);
            Glyphs.draw(c, glyph, r + gap2, cy - s2 / 2f, s2, 0x99FFFFFF);
        }

        /** Control Center's capsule: one smooth-edged shape, with the symbol dark on the fill and white above it. */
        private void capsule(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) * 0.5f, y = Math.round(h * (1 - shown.v) * 2f) / 2f;
            box.set(0, 0, w, h);
            at.setTranslate(0, y);
            split.setLocalMatrix(at);
            fill.setColor(0xFFFFFFFF);
            fill.setShader(split);
            c.drawRoundRect(box, r, r, fill);
            fill.setShader(null);
            if (zoomView == null) {                                      // on its own (not inside a glass capsule): its own rim
                float line = Math.max(1f, Ui.density);
                rim.setStrokeWidth(line);
                box.inset(line / 2f, line / 2f);
                c.drawRoundRect(box, r - line / 2f, r - line / 2f, rim);
            }
            float g = w * 0.46f, gx = (w - g) / 2f, gy = h - g - w * 0.25f;
            if (tint != 0) { Glyphs.draw(c, glyph, gx, gy, g, tint); return; }
            if (y > gy) {
                c.save();
                c.clipRect(0, 0, w, y);
                Glyphs.draw(c, glyph, gx, gy, g, 0xFFFFFFFF);
                c.restore();
            }
            if (y < gy + g) {
                c.save();
                c.clipRect(0, y, w, h);
                Glyphs.draw(c, glyph, gx, gy, g, 0xFF3A3A3C);
                c.restore();
            }
        }
    }

    /**
     * The line of a horizontal slider or seek bar in a view {@code h} high. At rest it stands on whole pixels (a line of
     * 7 px centred on 34 had two blurred edges); {@code k} = 1 is its thicker, held shape. Returns the centre line.
     */
    static float track(android.graphics.RectF out, float l, float r, float h, float thin, float thick, float k) {
        float t = thin + (thick - thin) * k, y = (h - t) / 2f;
        if (k == 0f) y = Math.round(y);
        out.set(l, y, r, y + t);
        return y + t / 2f;
    }

    /** The round grip on a line of thickness t, with a soft shadow. */
    static void thumb(Canvas c, Paint p, float x, float cy, float t) {
        float r = Math.max(t * 1.35f, Ui.dp(2.5f));
        p.setColor(0x3D000000);
        c.drawCircle(x, cy, r * 1.35f, p);
        p.setColor(0xF7FFFFFF);
        c.drawCircle(x, cy, r, p);
    }
}
