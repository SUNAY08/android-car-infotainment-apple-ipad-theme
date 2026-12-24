package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * Nokia N8 / Cover Flow style album strip: the playing song big in the middle, earlier songs to the left
 * and upcoming songs to the right, tilted in 3D with a reflection underneath.
 * Swipe left = next song, swipe right = previous, tap the middle = play / pause, tap a side cover = jump to it.
 */
final class CoverFlow extends View {
    interface Listener {
        void onNext();
        void onPrev();
        void onPlayPause();
        /** A side cover was tapped: {@code steps} > 0 is to the right (upcoming), < 0 to the left (earlier). */
        void onPick(Item item, int steps);
    }

    static final class Item {
        final String key, title;
        final Bitmap art;
        final long queueId;      // -1 if not from the app's queue
        final boolean ghost;     // "Next" placeholder when the source doesn't share its queue
        Item(String key, String title, Bitmap art, long queueId, boolean ghost) {
            this.key = key; this.title = title; this.art = art; this.queueId = queueId; this.ghost = ghost;
        }
    }

    private final List<Item> items = new ArrayList<>();
    /** {cover, reflection} per song + picture; survives list updates so nothing is redrawn needlessly. */
    private final java.util.HashMap<String, Bitmap[]> tiles = new java.util.HashMap<>();
    private int center;
    private float offset;          // in tiles; + means the strip is pulled toward the next song
    private Listener listener;
    private final Camera camera = new Camera();
    private final Matrix m = new Matrix();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Handler h = new Handler(Looper.getMainLooper());
    private final int touchSlop;
    private int size;              // cover size in px

    CoverFlow(Context c) {
        super(c);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
    }

    void setListener(Listener l) { listener = l; }

    /** Replaces the strip. Keeps the motion smooth: a pending swipe animation finishes on the new data. */
    void setItems(List<Item> list, int currentIndex) {
        boolean sameKeys = list.size() == items.size();
        for (int i = 0; sameKeys && i < list.size(); i++) sameKeys = list.get(i).key.equals(items.get(i).key);
        String oldKey = center < items.size() ? items.get(center).key : null;
        items.clear();
        items.addAll(list);
        pruneTiles();
        int newCenter = Math.max(0, Math.min(currentIndex, items.size() - 1));
        if (sameKeys && newCenter == center) { pruneTiles(); invalidate(); return; }   // only pictures arrived: no movement
        center = newCenter;
        pruneTiles();
        // keep the covers where the eye already sees them, then glide to the new song in the middle
        if (!dragging && oldKey != null && !items.isEmpty()) {
            int k = -1;
            for (int i = 0; i < items.size(); i++) if (items.get(i).key.equals(oldKey)) { k = i; break; }
            float o = k >= 0 ? (k - center) + offset : (Math.abs(offset) > 0.5f ? offset - Math.signum(offset) : 0f);
            offset = Math.max(-2f, Math.min(2f, o));
            h.removeCallbacks(settle);
        }
        if (!dragging) animateTo(0f);
        invalidate();
    }

    private static String tileKey(Item it) { return it.key + "#" + (it.art == null ? 0 : System.identityHashCode(it.art)) + (it.ghost ? "g" : ""); }

    private void pruneTiles() {
        java.util.HashSet<String> keep = new java.util.HashSet<>();
        for (int i = Math.max(0, center - 6); i < Math.min(items.size(), center + 7); i++) keep.add(tileKey(items.get(i)));
        java.util.Iterator<java.util.Map.Entry<String, Bitmap[]>> i = tiles.entrySet().iterator();
        while (i.hasNext()) if (!keep.contains(i.next().getKey())) i.remove();
    }

    // ---------------------------------------------------------------- drawing

    private Bitmap[] tile(int i) {
        if (size <= 0) return null;
        Item it = items.get(i);
        String tk = tileKey(it);
        Bitmap[] t = tiles.get(tk);
        if (t != null && t[0].getWidth() == size) return t;
        Bitmap cover = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(cover);
        float r = size * 0.06f;
        RectF all = new RectF(0, 0, size, size);
        if (it.ghost) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x26FFFFFF);
            c.drawRoundRect(all, r, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1, size / 120f));
            p.setColor(0x4DFFFFFF);
            c.drawRoundRect(all, r, r, p);
            float g = size * 0.3f;
            Glyphs.draw(c, Glyphs.NEXT, (size - g) / 2f, (size - g) / 2f - size * 0.06f, g, 0xCCFFFFFF);
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(0xCCFFFFFF);
            tp.setTextSize(size * 0.09f);
            tp.setTextAlign(Paint.Align.CENTER);
            c.drawText("Next", size / 2f, size * 0.74f, tp);
        } else {
            Bitmap src = it.art != null ? it.art : MusicUi.art(it.title, size);   // bundled placeholder until the picture arrives
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            BitmapShader bs = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix sm = new Matrix();
            float sc = Math.max(size / (float) src.getWidth(), size / (float) src.getHeight());
            sm.setScale(sc, sc);
            sm.postTranslate((size - src.getWidth() * sc) / 2f, (size - src.getHeight() * sc) / 2f);
            bs.setLocalMatrix(sm);
            p.setShader(bs);
            c.drawRoundRect(all, r, r, p);
        }
        // reflection: the bottom third flipped, fading out
        int rh = Math.round(size * REFL);
        Bitmap refl = Bitmap.createBitmap(size, rh, Bitmap.Config.ARGB_8888);
        Canvas rc = new Canvas(refl);
        rc.save();
        rc.scale(1, -1, 0, rh / 2f);
        rc.drawBitmap(cover, 0, rh - size, null);
        rc.restore();
        Paint fade = new Paint();
        fade.setShader(new LinearGradient(0, 0, 0, rh, 0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        fade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        rc.drawRect(0, 0, size, rh, fade);
        t = new Bitmap[]{cover, refl};
        tiles.put(tk, t);
        return t;
    }

    @Override protected void onSizeChanged(int w, int hh, int ow, int oh) {
        size = Math.round(Math.min(hh / (1f + GAP + REFL + 0.04f), w * 0.30f));
        tiles.clear();
    }

    private static final float REFL = 0.26f, GAP = 0.02f, ANGLE = 52f, SIDE_SCALE = 0.84f;
    private final android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();

    /** Gap from the middle to the first side cover, then the step between stacked side covers. */
    private float near() { return size * 0.86f; }
    private float far() { return size * 0.27f; }

    /** Horizontal position of a cover that sits {@code p} places from the middle (p can be fractional). */
    private float xFor(float p) {
        float a = Math.abs(p);
        float d = a <= 1 ? a * near() : near() + (a - 1) * far();
        return Math.signum(p) * d;
    }

    @Override protected void onDraw(Canvas c) {
        if (items.isEmpty() || size <= 0) return;
        float cx = getWidth() / 2f, top = (getHeight() - size * (1f + GAP + REFL)) / 2f;
        // far ones first, the middle one last
        Integer[] order = new Integer[items.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        final float off = offset;
        java.util.Arrays.sort(order, new java.util.Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) {
                return Float.compare(Math.abs(b - center - off), Math.abs(a - center - off));
            }
        });
        // camera far away = gentle perspective: side covers never look bigger than the middle one
        camera.setLocation(0, 0, -size * 7f / 72f);
        for (int i : order) {
            float p = i - center - offset;
            if (Math.abs(p) > 4.6f) continue;
            Bitmap[] t = tile(i);
            if (t == null) continue;
            float a = Math.min(1f, Math.abs(p));
            float angle = -Math.signum(p) * a * ANGLE;
            boolean isPress = pressing && i == pressed;
            float scale = (1f - a * (1f - SIDE_SCALE)) * (isPress ? 0.95f : 1f);
            float x = cx + xFor(p);
            float fade = Math.abs(p) > 3.4f ? Math.max(0f, (4.6f - Math.abs(p)) / 1.2f) : 1f;
            m.reset();
            camera.save();
            camera.rotateY(angle);
            camera.getMatrix(m);
            camera.restore();
            m.preTranslate(-size / 2f, -size / 2f);
            m.postScale(scale, scale);
            m.postTranslate(x, top + size / 2f + size * (1f - scale) * 0.5f);   // side covers sit on the same floor
            float dim = 1f - 0.32f * a;                                          // side covers a little darker, like iOS
            cm.setScale(dim, dim, dim, 1f);
            paint.setColorFilter(a > 0.01f ? new android.graphics.ColorMatrixColorFilter(cm) : null);
            paint.setAlpha(Math.round(255 * fade));
            c.save();
            c.concat(m);
            c.drawBitmap(t[0], 0, 0, paint);
            if (isPress) {                                                      // soft glass highlight on the held cover
                pressPaint.setColor(0x33FFFFFF);
                c.drawRoundRect(0, 0, size, size, size * 0.06f, size * 0.06f, pressPaint);
            }
            c.drawBitmap(t[1], 0, size * (1f + GAP), paint);
            c.restore();
        }
        paint.setColorFilter(null);
    }

    // ---------------------------------------------------------------- touch

    private float downX, startOffset;
    private long downAt;
    private boolean dragging;
    // press feedback: the touched cover sinks slightly and lights up until the finger lifts
    private int pressed = -1;
    private boolean pressing;
    private final Paint pressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Which cover sits under x (nearest centre), or -1. */
    private int coverAt(float x) {
        if (items.isEmpty() || size <= 0) return -1;
        float cx = getWidth() / 2f;
        if (Math.abs(x - cx) < size * 0.5f) return center;
        int best = center;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < items.size(); i++) {
            float d = Math.abs(cx + xFor(i - center - offset) - x);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (items.isEmpty() || size <= 0) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downAt = SystemClock.uptimeMillis();
                startOffset = offset;
                h.removeCallbacks(anim);
                getParent().requestDisallowInterceptTouchEvent(true);
                pressing = true;
                pressed = coverAt(downX);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                if (!dragging && Math.abs(dx) > touchSlop) {
                    dragging = true;
                    pressing = false;
                    pressed = -1;
                    invalidate();
                }
                if (dragging) {
                    offset = startOffset - dx / near();
                    // resist pulling past the ends
                    float min = -center - 0.35f, max = items.size() - 1 - center + 0.35f;
                    offset = Math.max(min, Math.min(max, offset));
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                float dx = e.getX() - downX;
                long dt = SystemClock.uptimeMillis() - downAt;
                pressing = false;
                pressed = -1;
                invalidate();
                if (!dragging) { tap(e.getX()); return true; }
                dragging = false;
                float speed = dx / Math.max(1, dt);          // px per ms; a quick flick counts too
                if (offset > 0.35f || speed < -0.6f) { animateTo(1f); if (listener != null) listener.onNext(); }
                else if (offset < -0.35f || speed > 0.6f) { animateTo(-1f); if (listener != null) listener.onPrev(); }
                else animateTo(0f);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                pressing = false;
                pressed = -1;
                invalidate();
                animateTo(0f);
                return true;
        }
        return false;
    }

    private void tap(float x) {
        float cx = getWidth() / 2f;
        if (Math.abs(x - cx) < size * 0.5f) { if (listener != null) listener.onPlayPause(); return; }
        int best = center;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < items.size(); i++) {
            float d = Math.abs(cx + xFor(i - center - offset) - x);
            if (d < bestD) { bestD = d; best = i; }
        }
        int steps = best - center;
        if (steps == 0) { if (listener != null) listener.onPlayPause(); return; }
        animateTo(Math.signum(steps));
        if (listener != null) listener.onPick(items.get(best), steps);
    }

    // ---------------------------------------------------------------- motion (own timer: the unit has system animations off)

    private float from, to;
    private long animStart;
    private static final long DURATION = 260;

    private void animateTo(float target) {
        from = offset;
        to = target;
        animStart = SystemClock.uptimeMillis();
        h.removeCallbacks(anim);
        Choreographer.getInstance().removeFrameCallback(animFrame);
        Choreographer.getInstance().postFrameCallback(animFrame);
    }

    private final Choreographer.FrameCallback animFrame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long now) {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - animStart) / (float) DURATION);
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            offset = from + (to - from) * ease;
            invalidate();
            if (t < 1f) Choreographer.getInstance().postFrameCallback(this);
            else if (to != 0f) h.postDelayed(settle, 2500);
        }
    };

    private final Runnable anim = new Runnable() {
        @Override public void run() { Choreographer.getInstance().postFrameCallback(animFrame); }
    };

    private final Runnable settle = new Runnable() {
        @Override public void run() { if (!dragging && offset != 0f) animateTo(0f); }
    };

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacks(anim);
        h.removeCallbacks(settle);
    }
}
