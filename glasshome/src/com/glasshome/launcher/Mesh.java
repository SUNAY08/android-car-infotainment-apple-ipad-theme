package com.glasshome.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;

/**
 * Apple Music's "living" Now Playing background: soft blobs in the cover's own colours, drifting slowly
 * over a deep base. Shared by the Music screen and the Music screensaver.
 */
final class Mesh {
    /** Apple Music's own red/purple when there's no cover. */
    private static final int[] DEFAULT = {0xFF5B1A2E, 0xFFB0213F, 0xFF3A1F6B, 0xFF7A2D5A};
    int[] cols = DEFAULT.clone();
    private Bitmap src;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    void setArt(Bitmap b) {
        if (b == src) return;
        src = b;
        cols = b == null ? DEFAULT.clone() : palette(b);
    }

    /** Four colours from the cover: its corners and centre, made richer and darker so white text stays readable. */
    private static int[] palette(Bitmap b) {
        try {
            Bitmap s = Bitmap.createScaledBitmap(b, 4, 4, true);
            int[] at = {s.getPixel(0, 0), s.getPixel(3, 1), s.getPixel(1, 3), s.getPixel(2, 2)};
            if (s != b) s.recycle();
            int[] out = new int[4];
            float[] hsv = new float[3];
            for (int i = 0; i < 4; i++) {
                Color.colorToHSV(at[i], hsv);
                hsv[1] = Math.min(1f, hsv[1] * 1.35f + 0.08f);
                hsv[2] = Math.max(0.22f, Math.min(0.72f, hsv[2] * 0.9f));
                out[i] = Color.HSVToColor(hsv);
            }
            return out;
        } catch (Throwable t) {
            return DEFAULT.clone();
        }
    }

    private Bitmap small;
    private Canvas smallC;
    private long smallAt;
    private float smallDim = -1;
    private int[] smallCols;
    private final Paint blit = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Rect dst = new android.graphics.Rect();

    /**
     * Same picture as draw(), but painted into a 1/8-size bitmap at most 5 times a second and stretched
     * (the blobs are soft and move slowly, so it looks the same). Saves the slow GPU ~6 full-screen fills a frame.
     */
    void drawFast(Canvas c, float w, float h, float dim) {
        int sw = Math.max(16, Math.round(w / 8f)), sh = Math.max(9, Math.round(h / 8f));
        long now = SystemClock.uptimeMillis();
        if (small == null || small.getWidth() != sw || small.getHeight() != sh) {
            small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            smallC = new Canvas(small);
            smallAt = 0;
        }
        if (now - smallAt >= 50 || dim != smallDim || smallCols != cols) {
            smallAt = now;
            smallDim = dim;
            smallCols = cols;
            draw(smallC, sw, sh, dim);
        }
        dst.set(0, 0, Math.round(w), Math.round(h));
        c.drawBitmap(small, null, dst, blit);
    }

    private final RadialGradient[] blob = new RadialGradient[4];
    private final int[] blobCol = new int[4];
    private final float[] blobR = new float[4];
    private final android.graphics.Matrix blobM = new android.graphics.Matrix();

    /** dim: 1 = full colour, 0.5 = half as bright (screensaver / night). */
    void draw(Canvas c, float w, float h, float dim) {
        double t = SystemClock.uptimeMillis() / 1000.0;
        p.setShader(null);
        p.setColor(scale(cols[0], 0.45f * dim));
        c.drawRect(0, 0, w, h, p);
        float r = Math.max(w, h) * 0.62f;
        for (int i = 0; i < 4; i++) {
            double ph = i * 1.7;
            float cx = w * (0.5f + 0.42f * (float) Math.sin(t * 0.045 + ph));
            float cy = h * (0.5f + 0.38f * (float) Math.cos(t * 0.037 + ph * 1.3));
            int col = scale(cols[i], dim);
            if (blobCol[i] != col || blobR[i] != r) {        // a new gradient only when the colour or size changes
                blobCol[i] = col;
                blobR[i] = r;
                blob[i] = new RadialGradient(0, 0, r, (0xB0 << 24) | (col & 0xFFFFFF), col & 0x00FFFFFF, Shader.TileMode.CLAMP);
            }
            blobM.setTranslate(cx, cy);
            blob[i].setLocalMatrix(blobM);
            p.setShader(blob[i]);
            c.drawRect(0, 0, w, h, p);
        }
        p.setShader(null);
        p.setColor(0x33000000);                    // keeps white text crisp on bright covers
        c.drawRect(0, 0, w, h, p);
    }

    private static int scale(int c, float f) {
        return 0xFF000000 | (Math.round(((c >> 16) & 255) * f) << 16) | (Math.round(((c >> 8) & 255) * f) << 8) | Math.round((c & 255) * f);
    }

    /** As a view background: redraws about 12 times a second while its view is on screen. */
    static final class Bg extends Drawable {
        final Mesh mesh = new Mesh();
        // A song with a real cover: the page is that cover, soft and dark, drifting slowly like a quiet video. With no
        // lyrics and nothing up next the whole cover floats on it as well. Without a real cover: the colours above.
        private static final float FADE = 600f;
        private Bitmap back, oldBack;                        // the soft pictures (made from the covers)
        private Bitmap backOf;
        private Bitmap face, oldFace;                        // the sharp cover, or null
        private long backAt, faceAt;
        private boolean live;
        private float phase, pace;                           // seconds of movement so far; 0 = standing .. 1 = full speed
        private long stepAt;

        private final Choreographer frames = Choreographer.getInstance();
        private boolean posted;
        private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
            @Override public void doFrame(long t) {
                posted = false;
                invalidateSelf();
            }
        };

        /** cover = the song's real cover (null: none); sharp = the picture to show whole on the page (null: don't). */
        void setCover(Bitmap cover, Bitmap sharp) {
            long now = SystemClock.uptimeMillis();
            boolean changed = false;
            if (cover != backOf) {
                backOf = cover;
                oldBack = back;
                back = cover == null || cover.isRecycled() ? null : soften(cover);
                backAt = now;
                changed = true;
            }
            if (sharp != face) { oldFace = face; face = sharp; faceAt = now; changed = true; }
            if (changed) invalidateSelf();
        }

        /** Moves only while the song plays and the car stands; it glides to a stop, never jumps. */
        void setLive(boolean on) {
            if (on == live) return;
            live = on;
            invalidateSelf();
        }

        /** Where the whole cover may sit, in px: from top to bottom, at most maxW wide, centred. */
        void setHeroBox(float top, float bottom, float maxW) {
            if (top == boxT && bottom == boxB && maxW == boxW) return;
            boxT = top; boxB = bottom; boxW = maxW;
            invalidateSelf();
        }
        private float boxT, boxB, boxW;

        private final android.graphics.RectF card = new android.graphics.RectF(), ring = new android.graphics.RectF();
        private final android.graphics.Matrix hm = new android.graphics.Matrix();
        private final Paint hp = new Paint(Paint.FILTER_BITMAP_FLAG), sp = new Paint(Paint.ANTI_ALIAS_FLAG),
                cp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), shade = new Paint(Paint.DITHER_FLAG),
                out = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final android.graphics.Rect all = new android.graphics.Rect();
        private Bitmap page;                                 // the moving page at a fifth of the size, stretched when drawn
        private Canvas pageC;

        private static float wave(float t, float seconds, float shift) { return (float) Math.sin(t * 2 * Math.PI / seconds + shift); }

        /** One soft picture over the small page: larger than it, so its edges never show while it moves. */
        private void drift(Canvas c, Bitmap b, float w, float h, float alpha, float zoom, float t, float dir) {
            if (b == null || alpha <= 0f) return;
            float s = Math.max(w, h) / b.getWidth() * (zoom + 0.09f * wave(t, 19, dir));
            hm.setTranslate(-b.getWidth() / 2f, -b.getHeight() / 2f);
            hm.postScale(s * (dir > 1 ? -1 : 1), s);         // the second one is mirrored and goes the other way
            hm.postRotate(4f * wave(t, 31, dir * 2));
            hm.postTranslate(w * (0.5f + 0.07f * wave(t, 23, dir)), h * (0.5f + 0.11f * wave(t, 17, dir + 1)));
            hp.setAlpha(Math.round(255 * alpha));
            c.drawBitmap(b, hm, hp);
        }

        private void place(Bitmap b) {
            float w = getBounds().width(), bh = boxB - boxT;
            // (a small picture is never stretched: it would look coarse). It breathes a little and stays whole.
            float s = Math.min(1.2f, Math.min(bh / b.getHeight(), boxW / b.getWidth())) * (0.97f + 0.03f * wave(phase, 9, 0));
            float cw = b.getWidth() * s, ch = b.getHeight() * s;
            float x = (w - cw) / 2f + Ui.dp(4) * wave(phase, 13, 0.6f), y = boxT + (bh - ch) / 2f;
            card.set(x, y, x + cw, y + ch);
        }

        private void sharp(Canvas c, Bitmap b, float alpha) {
            if (b == null || b.isRecycled() || alpha <= 0f || boxB <= boxT) return;
            place(b);
            float r = Ui.dp(20), s = card.width() / b.getWidth();
            android.graphics.BitmapShader bs = new android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            hm.setScale(s, s);
            hm.postTranslate(card.left, card.top);
            bs.setLocalMatrix(hm);
            cp.setShader(bs);
            cp.setAlpha(Math.round(255 * alpha));
            c.drawRoundRect(card, r, r, cp);
        }

        /** The soft shadow under the cover, painted into the small page. */
        private void shadow(Canvas c, Bitmap b, float alpha, float k) {
            if (b == null || b.isRecycled() || alpha <= 0f || boxB <= boxT) return;
            place(b);
            sp.setColor(Math.round(15 * alpha) << 24);
            for (int i = 6; i > 0; i--) {
                float g = Ui.dp(4) * i, r = (Ui.dp(20) + g) / k;
                ring.set((card.left - g) / k, (card.top - g + Ui.dp(5)) / k, (card.right + g) / k, (card.bottom + g + Ui.dp(5)) / k);
                c.drawRoundRect(ring, r, r, sp);
            }
        }

        /** The picture at 64 x 64, a little blurred and never brighter than white text can stand on. Made once per cover. */
        private static Bitmap soften(Bitmap b) {
            try {
                final int n = 64;
                Bitmap m = b;
                while (Math.min(m.getWidth(), m.getHeight()) > n * 2) m = Bitmap.createScaledBitmap(m, m.getWidth() / 2, m.getHeight() / 2, true);
                m = Bitmap.createScaledBitmap(m, n, n, true);
                int[] a = new int[n * n], d = new int[n * n];
                m.getPixels(a, 0, n, 0, 0, n, n);
                for (int pass = 0; pass < 4; pass++) {               // along the rows, then turned: rows and columns twice
                    for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                        int R = 0, G = 0, B = 0;
                        for (int k = -2; k <= 2; k++) { int q = a[y * n + Math.max(0, Math.min(n - 1, x + k))]; R += (q >> 16) & 255; G += (q >> 8) & 255; B += q & 255; }
                        d[x * n + y] = 0xFF000000 | (R / 5) << 16 | (G / 5) << 8 | B / 5;
                    }
                    int[] z = a; a = d; d = z;
                }
                for (int i = 0; i < a.length; i++) {
                    int R = (a[i] >> 16) & 255, G = (a[i] >> 8) & 255, B = a[i] & 255;
                    float l = 0.3f * R + 0.59f * G + 0.11f * B, f = l > 90 ? (90 + (l - 90) * 0.35f) / l : 1f;
                    a[i] = 0xFF000000 | Math.round(R * f) << 16 | Math.round(G * f) << 8 | Math.round(B * f);
                }
                return Bitmap.createBitmap(a, n, n, Bitmap.Config.ARGB_8888);
            } catch (Throwable e) { return null; }
        }

        @Override public void draw(Canvas c) {
            int w = getBounds().width(), h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            long now = SystemClock.uptimeMillis();
            float dt = stepAt == 0 ? 0 : Math.min(0.1f, (now - stepAt) / 1000f);
            stepAt = now;
            pace += Math.max(-dt / 1.5f, Math.min(dt / 1.5f, (live ? 1f : 0f) - pace));
            phase += dt * pace;
            float f = Math.min(1f, (now - backAt) / FADE), g = Math.min(1f, (now - faceAt) / FADE);
            if (f >= 1f) oldBack = null;
            if (g >= 1f) oldFace = null;
            boolean fading = (f < 1f && (back != null || oldBack != null)) || (g < 1f && (face != null || oldFace != null));
            boolean plain = back == null && oldBack == null;
            if (back == null || (f < 1f && oldBack == null)) mesh.drawFast(c, w, h, 1f);      // no cover: the drifting colours
            if (!plain) {
                float k = Math.max(1f, w / 256f);
                int pw = Math.round(w / k), ph = Math.max(1, Math.round(h / k));
                if (page == null || page.getWidth() != pw || page.getHeight() != ph) {
                    page = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
                    pageC = new Canvas(page);
                    shade.setShader(new android.graphics.LinearGradient(0, 0, 0, ph, new int[]{0x66000000, 0x33000000, 0x33000000, 0x80000000, 0xA6000000},
                            new float[]{0f, 0.2f, 0.45f, 0.7f, 1f}, Shader.TileMode.CLAMP));
                }
                Bitmap under = oldBack;
                float top = back == null ? 0f : oldBack == null ? 1f : f;
                if (under != null) { drift(pageC, under, pw, ph, 1f, 1.45f, phase, 0); drift(pageC, under, pw, ph, 0.38f, 1.75f, phase, 2.4f); }
                if (back != null) { drift(pageC, back, pw, ph, top, 1.45f, phase, 0); drift(pageC, back, pw, ph, 0.38f * top, 1.75f, phase, 2.4f); }
                pageC.drawRect(0, 0, pw, ph, shade);
                shadow(pageC, face != null ? face : oldFace, face != null ? (oldFace != null ? 1f : g) : 1f - g, k);
                out.setAlpha(Math.round(255 * (back == null ? 1f - f : oldBack == null ? f : 1f)));
                all.set(0, 0, w, h);
                c.drawBitmap(page, null, all, out);
            }
            sharp(c, oldFace, face == null ? 1f - g : 1f);
            sharp(c, face, g);
            boolean moving = back == null || live || pace > 0.001f;
            if (!fading && !moving) { stepAt = 0; return; }              // standing still: nothing to redraw
            Callback cb = getCallback();
            if (!posted && cb instanceof View && ((View) cb).isShown() && ((View) cb).getWindowVisibility() == View.VISIBLE) {
                posted = true;
                frames.postFrameCallbackDelayed(frame, fading ? 0 : 50);     // 20 pictures a second is enough for something this slow
            }
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
