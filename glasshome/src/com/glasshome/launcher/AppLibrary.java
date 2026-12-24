package com.glasshome.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * iPad-style home screen pages (landscape): 6 x 4 big icons with names, each app on its own.
 * Swipe left / right between pages. Under the grid sits the iOS "Search" capsule; while you swipe
 * it turns into the page dots, then back into "Search".
 */
final class AppLibrary {
    interface Host {
        void launch(ComponentName cn);
        void menu(View anchor, ComponentName cn);
        void search();
    }

    private static final int COLS = 6, ROWS = 4, PER = COLS * ROWS;
    private static final String PREF = "library", RECENT = "recent";

    final LinearLayout view;
    private final Context ctx;
    private final Host host;
    private final Pager pager;
    private final LinearLayout strip;
    private final Dots dots;
    private final LinearLayout capsule;
    private final Runnable backToSearch = new Runnable() {
        @Override public void run() {
            dots.animate().alpha(0f).setDuration(200).start();
            capsule.animate().alpha(1f).setDuration(200).start();
        }
    };

    /** Page dots appear in place of the Search capsule for a moment (only when there's more than one page). */
    private void flashDots() {
        if (dots.count < 2) return;
        capsule.animate().alpha(0f).setDuration(120).start();
        dots.animate().alpha(1f).setDuration(120).start();
        view.removeCallbacks(backToSearch);
        view.postDelayed(backToSearch, 1400);
    }
    private List<MainActivity.App> apps = new ArrayList<>();
    private boolean dirty = true;

    AppLibrary(Context c, Host h) {
        ctx = c;
        host = h;
        view = new LinearLayout(c);
        view.setOrientation(LinearLayout.VERTICAL);
        pager = new Pager(c);
        strip = new LinearLayout(c);
        pager.addView(strip, new FrameLayout.LayoutParams(-2, -1));
        view.addView(pager, new LinearLayout.LayoutParams(-1, 0, 1));
        // iOS "Search" capsule; the page dots take its place while swiping
        FrameLayout bottom = new FrameLayout(c);
        capsule = new LinearLayout(c);
        capsule.setGravity(Gravity.CENTER);
        capsule.setBackground(new Ui.Glass(Ui.dp(18), 0x33FFFFFF));
        capsule.setPadding(Ui.dp(16), 0, Ui.dp(18), 0);
        capsule.addView(new Ui.GlyphView(c, Glyphs.SEARCH, 0xFFFFFFFF), new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        TextView st = Ui.text(c, 15, 0xFFFFFFFF, Ui.MED);
        st.setText("Search");
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(-2, -2);
        stl.leftMargin = Ui.dp(7);
        capsule.addView(st, stl);
        capsule.setClickable(true);
        Ui.pressable(capsule);
        capsule.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { host.search(); }
        });
        FrameLayout.LayoutParams cpl = new FrameLayout.LayoutParams(-2, Ui.dp(36));
        cpl.gravity = Gravity.CENTER;
        bottom.addView(capsule, cpl);
        dots = new Dots(c);
        dots.setAlpha(0f);
        bottom.addView(dots, new FrameLayout.LayoutParams(-1, Ui.dp(32), Gravity.CENTER));
        view.addView(bottom, new LinearLayout.LayoutParams(-1, Ui.dp(36)));
    }

    void setApps(List<MainActivity.App> all) { apps = new ArrayList<>(all); dirty = true; if (view.isShown()) build(); }
    void invalidate() { dirty = true; if (view.isShown()) build(); }

    void showing() {
        if (dirty || pager.getWidth() != builtW) build();
        pager.scrollTo(0, 0);
        dots.set(0);
    }

    boolean back() {
        if (pager.page != 0) { pager.go(0); return true; }
        return false;
    }

    static void noteLaunch(Context c, String pkg) {
        SharedPreferences p = c.getSharedPreferences(PREF, 0);
        List<String> l = new ArrayList<>();
        l.add(pkg);
        for (String s : p.getString(RECENT, "").split(",")) if (!s.isEmpty() && !s.equals(pkg) && l.size() < 12) l.add(s);
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append(','); b.append(s); }
        p.edit().putString(RECENT, b.toString()).apply();
    }

    private int builtW;

    private void build() {
        final int w = pager.getWidth(), hh = pager.getHeight();
        if (w == 0 || hh == 0) {                       // not laid out yet: try again once it is
            pager.post(new Runnable() { @Override public void run() { if (pager.getWidth() > 0 && pager.getHeight() > 0) build(); } });
            return;
        }
        dirty = false;
        builtW = w;
        strip.removeAllViews();
        // icon size from the space there is: one row = icon + name + breathing room
        int rowH = (hh - Ui.dp(10)) / ROWS;
        icon = Math.max(Ui.dp(60), Math.min(Ui.dp(112), Math.min(rowH - Ui.dp(36), (w - Ui.dp(56)) / COLS - Ui.dp(40))));
        int pages = Math.max(1, (apps.size() + PER - 1) / PER);
        for (int pg = 0; pg < pages; pg++) {
            LinearLayout page = new LinearLayout(ctx);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setPadding(Ui.dp(28), Ui.dp(6), Ui.dp(28), Ui.dp(4));
            for (int r = 0; r < ROWS; r++) {
                LinearLayout row = new LinearLayout(ctx);
                for (int k = 0; k < COLS; k++) {
                    int i = pg * PER + r * COLS + k;
                    if (i < apps.size()) row.addView(tile(apps.get(i)), new LinearLayout.LayoutParams(0, -2, 1));
                    else row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
                }
                page.addView(row, new LinearLayout.LayoutParams(-1, 0, 1));
            }
            strip.addView(page, new LinearLayout.LayoutParams(w, -1));
        }
        pager.count = pages;
        dots.count = pages;
        dots.set(Math.min(pager.page, pages - 1));
    }

    private int icon = Ui.dp(92);

    private View tile(final MainActivity.App a) {
        LinearLayout t = new LinearLayout(ctx);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        Ui.DepthIcon iv = new Ui.DepthIcon(ctx);        // shine and shadow cut to the icon's own shape: no box behind it
        iv.setIcon(Icons.get(ctx, a.cn, Ui.dp(96)));     // the same copy the search list uses: one set in memory
        iv.setTag("wx");                                // rain splashes / snow settles on it
        t.setClipChildren(false);                       // the shadow falls a little below the icon
        t.addView(iv, new LinearLayout.LayoutParams(icon, icon));
        TextView l = Ui.text(ctx, icon > Ui.dp(84) ? 16 : 14, 0xFFFFFFFF, Ui.MED);
        l.setText(a.label);
        l.setGravity(Gravity.CENTER);
        l.setSingleLine(true);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);
        l.setShadowLayer(Ui.dp(3), 0, Ui.dp(1), 0x66000000);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.topMargin = Ui.dp(7);
        ll.leftMargin = Ui.dp(4);
        ll.rightMargin = Ui.dp(4);
        t.addView(l, ll);
        t.setClickable(true);
        Ui.pressable(t);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { host.launch(a.cn); }
        });
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { v.animate().cancel(); v.setScaleX(1f); v.setScaleY(1f); v.setAlpha(1f); host.menu(v, a.cn); return true; }
        });
        return t;
    }

    /** Horizontal scroller that always comes to rest on a whole page, like the iPhone springboard. */
    private final class Pager extends HorizontalScrollView {
        int page, count = 1;
        private float downX;
        private long downT;

        Pager(Context c) {
            super(c);
            setHorizontalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setFillViewport(true);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downT = e.getEventTime(); }
            return super.onInterceptTouchEvent(e);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { downX = e.getX(); downT = e.getEventTime(); }
            if (a == MotionEvent.ACTION_MOVE) flashDots();
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                float dx = e.getX() - downX;
                boolean flick = Math.abs(dx) > Ui.dp(40) && e.getEventTime() - downT < 350;
                int target = flick ? page + (dx < 0 ? 1 : -1) : Math.round(getScrollX() / (float) Math.max(1, getWidth()));
                go(target);
                return true;
            }
            return super.onTouchEvent(e);
        }

        @Override public void fling(int v) {}       // paging is handled in onTouchEvent

        void go(int p) {
            page = Math.max(0, Math.min(count - 1, p));
            smoothScrollTo(page * getWidth(), 0);
            dots.set(page);
            flashDots();
        }
    }

    /** Page dots under the grid. */
    private static final class Dots extends View {
        int count = 1, at;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dots(Context c) { super(c); }

        void set(int i) { at = i; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            if (count < 2) return;
            float r = Ui.dp(3.5f), gap = Ui.dp(14), x0 = getWidth() / 2f - (count - 1) * gap / 2f, y = getHeight() / 2f;
            for (int i = 0; i < count; i++) {
                p.setColor(i == at ? 0xF2FFFFFF : 0x66FFFFFF);
                c.drawCircle(x0 + i * gap, y, r, p);
            }
        }
    }
}
