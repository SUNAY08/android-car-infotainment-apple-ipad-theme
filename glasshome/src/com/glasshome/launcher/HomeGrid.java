package com.glasshome.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * The middle of the home screen: app icons and widgets, each in its own place and size, on one or more pages.
 * Hold a finger on it and it can be changed, like on an iPad: everything wiggles, drag a thing to move it (the others make
 * room), pull its corner to resize it, press the minus to remove it. What is where is worked out by {@link HomeLayout}.
 */
final class HomeGrid extends ViewGroup {
    interface Host {
        /** The view of an icon or widget of w x h squares; width and height are its size in pixels. */
        View make(String key, int w, int h, int width, int height);
        /** The sizes {w, h} this thing can have. */
        int[][] sizes(String key);
        /** Taken off the home screen. */
        void removed(String key);
        /** Put somewhere else, resized, added or removed: worth saving. */
        void changed();
        void editing(boolean on);
        /** Pages were added or removed, or another one is showing. */
        void paged();
        /** Something moves every frame (or stopped moving). */
        void lively(boolean on);
        /** The touch starts on a slider, which is held and dragged by itself. */
        boolean slider(MotionEvent e);
    }

    private static final long HOLD_MS = 550, EDGE_MS = 650, WIGGLE_FRAME_MS = 33;
    private static final int NONE = 0, MOVE = 1, SIZE = 2, REMOVE = 3, PAN = 4;

    private final Host host;
    private List<HomeLayout.Item> items = new ArrayList<>();
    private final HashMap<String, Cell> cells = new HashMap<>();
    private boolean editing;

    HomeGrid(Context c, Host h) {
        super(c);
        host = h;
        setClipChildren(false);
        setClipToPadding(false);
    }

    // ------------------------------------------------------------ what's on it

    List<HomeLayout.Item> items() { return items; }
    boolean has(String key) { HomeLayout.Item i = HomeLayout.find(items, key); return i != null && !i.gone; }
    boolean editing() { return editing; }

    /** Shows this layout. Every icon and widget is made anew (another theme, apps installed or removed). */
    void set(List<HomeLayout.Item> l) {
        dropHeld();
        items = l;
        saved = HomeLayout.write(l);
        for (Cell c : cells.values()) c.stale = true;
        sync(false);
    }

    /** The layout as it was last shown or saved. */
    private String saved = "";

    private void save() {
        String now = HomeLayout.write(items);
        if (now.equals(saved)) return;
        saved = now;
        host.changed();
    }

    void add(HomeLayout.Item it) {
        if (!HomeLayout.add(items, it, page)) throw new IllegalStateException("no room");   // callers ask room() first
        sync(true);
        save();
        flipTo(it.page);
    }

    /** Is there a place of w x h on any page? */
    boolean room(int w, int h) {
        for (int p = 0; p < HomeLayout.MAX_PAGES; p++) if (HomeLayout.spot(items, p, w, h, 0, 0) != null) return true;
        return false;
    }

    void remove(String key) {
        if (Dock.UPDATES.equals(key)) return;                     // the Updates app always stays
        HomeLayout.Item i = HomeLayout.find(items, key);
        if (i == null) return;
        items.remove(i);
        if (!editing) HomeLayout.closeGaps(items);
        sync(true);
        host.removed(key);
        save();
        if (page >= pages()) flipTo(pages() - 1);
    }

    /** One view per thing that can be shown, the right size; new ones pop up in place. */
    private void sync(boolean animate) {
        for (String k : new ArrayList<>(cells.keySet())) {
            HomeLayout.Item i = HomeLayout.find(items, k);
            if (i == null || i.gone) { removeView(cells.get(k)); cells.remove(k); }
        }
        for (HomeLayout.Item i : items) {
            if (i.gone) continue;
            Cell c = cells.get(i.key);
            boolean fresh = c == null;
            if (fresh) {
                c = new Cell(getContext(), i.key);
                cells.put(i.key, c);
                addView(c);
            }
            c.item = i;
            if (c != held && (fresh || !animate)) { c.x = left(i); c.y = top(i); }
            c.fit();
            if (fresh && animate) {
                c.setAlpha(0f);
                c.animate().alpha(1f).setDuration(200).start();
            }
        }
        if (animate) settle(); else arrange();
        requestLayout();
        host.paged();
    }

    // ------------------------------------------------------------ sizes and places in pixels

    private float cellW() { return getWidth() / (float) HomeLayout.COLS; }
    private float cellH() { return getHeight() / (float) HomeLayout.ROWS; }
    private float left(HomeLayout.Item i) { return i.x * cellW(); }
    private float top(HomeLayout.Item i) { return i.y * cellH(); }
    /** From one page to the next: the whole screen, so nothing of the next page peeks in. */
    private float stride() { return Math.max(getWidth(), getRootView().getWidth()); }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        setMeasuredDimension(w, h);
        for (Cell c : cells.values())
            c.measure(MeasureSpec.makeMeasureSpec(Math.round(c.item.w * w / (float) HomeLayout.COLS), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.round(c.item.h * h / (float) HomeLayout.ROWS), MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        for (Cell c : cells.values()) c.layout(0, 0, c.getMeasuredWidth(), c.getMeasuredHeight());
        if (changed) post(new Runnable() { @Override public void run() {        // first time, or another screen size
            for (Cell c : cells.values()) { c.x = left(c.item); c.y = top(c.item); c.fit(); }
            arrange();
        } });
    }

    /** Puts every view where it belongs right now: its place, its page, and the finger that holds it. */
    private void arrange() {
        float stride = stride();
        for (Cell c : cells.values()) {
            float off = c == held ? 0 : c.item.page - scroll;
            c.setVisibility(Math.abs(off) < 0.999f ? VISIBLE : INVISIBLE);
            // whole pixels: at a fractional place the icon's thin white lines (the Updates arrow most of all) land
            // between pixels and shift by one when the page switches between its GPU layer and normal drawing
            c.setTranslationX(Math.round(c.x + off * stride));
            c.setTranslationY(Math.round(c.y));
        }
    }

    private ValueAnimator settling;

    /** Everything glides from where it is to its place. */
    private void settle() {
        if (settling != null) settling.cancel();
        final List<Cell> all = new ArrayList<>(cells.values());
        final float[] fx = new float[all.size()], fy = new float[all.size()];
        for (int i = 0; i < fx.length; i++) { fx[i] = all.get(i).x; fy[i] = all.get(i).y; }
        settling = ValueAnimator.ofFloat(0f, 1f).setDuration(220);
        settling.setInterpolator(new DecelerateInterpolator(1.6f));
        settling.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float f = (Float) a.getAnimatedValue();
                for (int i = 0; i < fx.length; i++) {
                    Cell c = all.get(i);
                    if (c == held) continue;
                    c.x = fx[i] + (left(c.item) - fx[i]) * f;
                    c.y = fy[i] + (top(c.item) - fy[i]) * f;
                }
                arrange();
            }
        });
        settling.start();
    }

    // ------------------------------------------------------------ pages

    private int page;
    private float scroll;                 // the page in view; between two pages while it slides
    private ValueAnimator sliding;

    int page() { return page; }
    /** While editing there is always one empty page more, to put things on. */
    int pages() {
        int n = HomeLayout.pages(items);
        return editing ? Math.min(HomeLayout.MAX_PAGES, n + 1) : n;
    }

    /** One page on (+1) or back (-1). False if there is none. */
    boolean flip(int by) {
        if (page + by < 0 || page + by >= pages()) return false;
        flipTo(page + by);
        return true;
    }

    /** At once, without the slide (the home screen isn't showing). */
    void jumpTo(int p) {
        if (sliding != null) sliding.cancel();
        page = Math.max(0, Math.min(pages() - 1, p));
        scroll = page;
        arrange();
        host.paged();
    }

    void flipTo(int p) {
        p = Math.max(0, Math.min(pages() - 1, p));
        if (sliding != null) sliding.cancel();
        page = p;
        host.paged();
        if (scroll == p) return;
        if (!isShown()) { scroll = p; arrange(); return; }
        host.lively(true);
        sliding = ValueAnimator.ofFloat(scroll, p).setDuration(300);
        sliding.setInterpolator(new DecelerateInterpolator(1.5f));
        sliding.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) { scroll = (Float) a.getAnimatedValue(); arrange(); }
        });
        sliding.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { if (!editing) host.lively(false); }
        });
        sliding.start();
    }

    // ------------------------------------------------------------ holding a finger down starts it

    private float downX, downY;
    /** The finger that started the editing is still down: its moves are ours. */
    private boolean taken;

    private final Runnable hold = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0);
            HomeGrid.super.dispatchTouchEvent(cancel);               // the button under the finger isn't pressed any more
            cancel.recycle();
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            edit(true);
            taken = true;
            grab(downX, downY, true);
        }
    };

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) taken = false;
        if (editing && (taken || a == MotionEvent.ACTION_DOWN)) {
            taken = a != MotionEvent.ACTION_UP && a != MotionEvent.ACTION_CANCEL;
            onEdit(e, a);
            return true;
        }
        if (a == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            removeCallbacks(hold);
            if (!host.slider(e)) postDelayed(hold, HOLD_MS);
        } else if (a != MotionEvent.ACTION_MOVE || Math.abs(e.getX() - downX) > Ui.dp(14) || Math.abs(e.getY() - downY) > Ui.dp(14)) {
            removeCallbacks(hold);
        }
        super.dispatchTouchEvent(e);
        return true;                                                  // also between the icons: a finger held there edits too
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(hold);
        removeCallbacks(wiggle);
        removeCallbacks(nextPage);
    }

    void edit(boolean on) {
        removeCallbacks(hold);
        if (editing == on) return;
        dropHeld();
        editing = on;
        if (!on) HomeLayout.closeGaps(items);
        for (Cell c : cells.values()) { if (!on) c.setRotation(0); c.invalidate(); }
        removeCallbacks(wiggle);
        if (on) post(wiggle);
        host.lively(on);
        host.editing(on);
        if (!on) { save(); settle(); flipTo(page); }
        host.paged();
    }

    /** The wiggle, as on an iPad: big things turn less, or their edges would swing far out. */
    private final Runnable wiggle = new Runnable() {
        @Override public void run() {
            if (!editing) return;
            double t = SystemClock.uptimeMillis() / 1000.0;
            for (Cell c : cells.values()) {
                if (c.getVisibility() != VISIBLE) continue;
                c.setRotation(c == held ? 0 : (float) (Math.sin(t * 15 + c.phase) * 2.6 / Math.max(c.item.w, c.item.h)));
            }
            postDelayed(this, WIGGLE_FRAME_MS);
        }
    };

    // ------------------------------------------------------------ moving, resizing, removing

    private Cell held;
    private int doing = NONE;
    private float grabX, grabY, lastX;
    /** The layout before this drag; every step is worked out from it, so things go back when the finger moves on. */
    private List<HomeLayout.Item> before;
    private int wantPage, wantX, wantY, wantW, wantH;

    private Cell cellAt(float x, float y) {
        for (int i = getChildCount() - 1; i >= 0; i--) {
            View v = getChildAt(i);
            if (v instanceof Cell && cells.get(((Cell) v).key) == v && v.getVisibility() == VISIBLE
                    && x >= v.getTranslationX() && x < v.getTranslationX() + v.getWidth()
                    && y >= v.getTranslationY() && y < v.getTranslationY() + v.getHeight()) return (Cell) v;
        }
        return null;
    }

    private void grab(float x, float y, boolean moveOnly) {
        downX = lastX = x;
        downY = y;
        Cell c = cellAt(x, y);
        if (c == null) { doing = PAN; return; }
        RectF f = c.face();
        float cx = x - c.getTranslationX(), cy = y - c.getTranslationY(), reach = Math.min(Ui.dp(34), f.width() * 0.45f);
        doing = MOVE;
        if (!moveOnly && Math.abs(cx - f.left) < reach && Math.abs(cy - f.top) < reach) {
            doing = REMOVE;
            held = c;
            c.bringToFront();
            c.animate().scaleX(0.92f).scaleY(0.92f).alpha(0.82f).setDuration(90).start();   // minus press squeeze
            c.invalidate();
            return;
        }
        if (!moveOnly && host.sizes(c.key).length > 1 && Math.abs(cx - f.right) < reach && Math.abs(cy - f.bottom) < reach) doing = SIZE;
        held = c;
        before = HomeLayout.copy(items);
        wantPage = c.item.page; wantX = c.item.x; wantY = c.item.y; wantW = c.item.w; wantH = c.item.h;
        grabX = cx;
        grabY = cy;
        c.bringToFront();
        if (doing == MOVE) c.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.9f).setDuration(120).start();
    }

    private void onEdit(MotionEvent e, int a) {
        float x = e.getX(), y = e.getY();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                grab(x, y, false);
                break;
            case MotionEvent.ACTION_MOVE:
                lastX = x;
                if (doing == MOVE && held != null) drag(x, y);
                else if (doing == SIZE && held != null) resize(x, y);
                break;
            case MotionEvent.ACTION_UP: {
                Cell c = held;
                int was = doing;
                boolean still = Math.abs(x - downX) < Ui.dp(14) && Math.abs(y - downY) < Ui.dp(14);
                dropHeld();
                if (was == REMOVE) { c = cellAt(downX, downY); if (still && c != null) remove(c.key); }
                else if (was == PAN) {
                    if (Math.abs(x - downX) > Ui.dp(60)) flip(x < downX ? 1 : -1);
                    else if (still && e.getEventTime() - e.getDownTime() < 400) edit(false);    // a tap beside the icons: done
                } else if (c != null) save();
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                if (before != null) items = before;
                dropHeld();
                sync(true);
                break;
        }
    }

    /** Lets go of what the finger holds: it glides to its place. */
    private void dropHeld() {
        removeCallbacks(nextPage);
        Cell c = held;
        held = null;
        doing = NONE;
        before = null;
        if (c == null) return;
        c.animate().cancel();
        c.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(160).start();
        if (c.item.page != page) c.x += (page - c.item.page) * stride();     // it went back to the page it came from
        c.fit();
        settle();
        requestLayout();
    }

    private void drag(float x, float y) {
        held.x = x - grabX;
        held.y = Math.max(-Ui.dp(20), Math.min(getHeight() - held.getHeight() + Ui.dp(20), y - grabY));
        arrange();
        want(page, HomeLayout.snap(held.x / cellW(), held.item.w, HomeLayout.COLS),
                HomeLayout.snap(held.y / cellH(), held.item.h, HomeLayout.ROWS), held.item.w, held.item.h);
        boolean edge = x < Ui.dp(24) || x > getWidth() - Ui.dp(24);
        if (!edge) { removeCallbacks(nextPage); waiting = false; }
        else if (!waiting) { waiting = true; postDelayed(nextPage, EDGE_MS); }
    }

    private boolean waiting;
    /** Held at the side of the screen for a moment: on to the next page, with the thing still in the hand. */
    private final Runnable nextPage = new Runnable() {
        @Override public void run() {
            waiting = false;
            if (held == null || doing != MOVE) return;
            if (flip(lastX < getWidth() / 2f ? -1 : 1))
                want(page, HomeLayout.snap(held.x / cellW(), held.item.w, HomeLayout.COLS),
                        HomeLayout.snap(held.y / cellH(), held.item.h, HomeLayout.ROWS), held.item.w, held.item.h);
        }
    };

    private void resize(float x, float y) {
        HomeLayout.Item from = HomeLayout.find(before, held.key);
        float w = from.w + (x - downX) / cellW(), h = from.h + (y - downY) / cellH();
        int[] best = null;
        float bestD = Float.MAX_VALUE;
        for (int[] s : host.sizes(held.key)) {
            float d = (s[0] - w) * (s[0] - w) + (s[1] - h) * (s[1] - h);
            if (d < bestD) { bestD = d; best = s; }
        }
        if (best == null) return;
        // grows to the right and down; at the edge of the screen it moves back to stay on it
        want(from.page, Math.min(from.x, HomeLayout.COLS - best[0]), Math.min(from.y, HomeLayout.ROWS - best[1]), best[0], best[1]);
    }

    /** Tries the held thing at this place and size. If the others can't make room, everything stays as it was. */
    private void want(int p, int x, int y, int w, int h) {
        if (p == wantPage && x == wantX && y == wantY && w == wantW && h == wantH) return;
        wantPage = p; wantX = x; wantY = y; wantW = w; wantH = h;
        List<HomeLayout.Item> l = HomeLayout.place(before, held.key, p, x, y, w, h);
        if (l == null) return;
        items = l;
        if (doing == SIZE) {                    // its place follows the new size, not the finger
            HomeLayout.Item i = HomeLayout.find(l, held.key);
            held.x = left(i);
            held.y = top(i);
        }
        sync(true);
    }

    // ------------------------------------------------------------ one icon or widget

    private static final Paint BADGE = new Paint(Paint.ANTI_ALIAS_FLAG), LINE = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** The round minus that removes a thing (also on the Dock's icons); k = press strength (0 idle, 1 held). */
    static void minus(Canvas c, float x, float y) { minus(c, x, y, 0f); }

    static void minus(Canvas c, float x, float y, float k) {
        float d = Ui.dp(6) * (1f + 0.18f * k), rad = Ui.dp(14) * (1f - 0.08f * k);
        if (k > 0.01f) {                                        // soft halo + bright white cap makes the press obvious
            BADGE.setColor(0xFFFFFF | (Math.round(0x59 * k) << 24));
            c.drawCircle(x, y, Ui.dp(14) + Ui.dp(5) * k, BADGE);
        }
        BADGE.setColor(k > 0.01f ? 0xFFFFFFFF : 0xF2E5E5EA);
        c.drawCircle(x, y, rad, BADGE);
        LINE.setStyle(Paint.Style.STROKE);
        LINE.setStrokeCap(Paint.Cap.ROUND);
        LINE.setStrokeWidth(Ui.dp(3) * (1f + 0.15f * k));
        LINE.setColor(0xFF1C1C1E);
        c.drawLine(x - d, y, x + d, y, LINE);
    }

    private final class Cell extends FrameLayout {
        final String key;
        final double phase = Math.random() * Math.PI * 2;
        HomeLayout.Item item;
        float x, y;
        boolean stale;
        private int madeW, madeH, madePx;
        private final RectF face = new RectF();

        Cell(Context c, String key) {
            super(c);
            this.key = key;
            setClipChildren(false);
            setClipToPadding(false);
        }

        /** Makes the content for the size it has now, if that isn't what it shows already. */
        void fit() {
            int pw = Math.round(item.w * cellW()), ph = Math.round(item.h * cellH());
            if (pw <= 0 || ph <= 0 || (!stale && madeW == item.w && madeH == item.h && madePx == pw)) return;
            stale = false;
            madeW = item.w;
            madeH = item.h;
            madePx = pw;
            View v = host.make(key, item.w, item.h, pw, ph);
            if (v.getParent() == this) return;                       // the same view, which fits itself to the new size
            removeAllViews();
            if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
            addView(v, new LayoutParams(-1, -1));
        }

        /** What you see of it: the icon without its name, or the widget's card. The badges sit on its corners. */
        RectF face() {
            View icon = findViewWithTag("wx");
            if (icon == null || icon.getWidth() == 0) {
                int in = HomeWidgets.inset();
                face.set(in, in, getWidth() - in, getHeight() - in);
            } else {
                float l = 0, t = 0;
                for (View v = icon; v != this; v = (View) v.getParent()) { l += v.getLeft(); t += v.getTop(); }
                face.set(l, t, l + icon.getWidth(), t + icon.getHeight());
            }
            return face;
        }

        @Override protected void dispatchDraw(Canvas c) {
            super.dispatchDraw(c);
            if (!editing) return;
            RectF f = face();
            if (!Dock.UPDATES.equals(key)) minus(c, f.left + Ui.dp(4), f.top + Ui.dp(4),
                    doing == REMOVE && held == this ? 1f : 0f);
            // a thick arc round the bottom right corner: pull it to resize
            if (host.sizes(key).length < 2) return;
            float q = Ui.dp(20);
            RectF arc = new RectF(f.right - 2 * q + Ui.dp(4), f.bottom - 2 * q + Ui.dp(4), f.right + Ui.dp(4), f.bottom + Ui.dp(4));
            LINE.setStrokeWidth(Ui.dp(9));
            LINE.setColor(0x80000000);
            c.drawArc(arc, 8, 74, false, LINE);
            LINE.setStrokeWidth(Ui.dp(6));
            LINE.setColor(0xFFFFFFFF);
            c.drawArc(arc, 8, 74, false, LINE);
        }
    }
}
