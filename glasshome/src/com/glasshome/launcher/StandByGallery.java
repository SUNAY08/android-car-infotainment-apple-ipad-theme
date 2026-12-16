package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Screensaver Gallery (swipe through StandBy faces, customise, set default) and the full-screen screensaver itself. */
final class StandByGallery {
    final LinearLayout view;
    private final MainActivity a;
    private final StandBy.ClockView preview;
    private final FrameLayout frame;
    private final Dots dots;
    private final TextView name, badge, setDefault, customizeBtn;
    private final LinearLayout panel, panelRows;
    private int index;

    private FrameLayout full;
    private float savedBrightness = -1f;

    StandByGallery(MainActivity act) {
        a = act;
        StandBy.init(a);
        index = StandBy.defaultStyle();
        view = new LinearLayout(a);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setClickable(true);
        view.setBackgroundColor(0x8C000000);

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(40), 0, Ui.dp(40), 0);
        TextView title = Ui.text(a, 28, Ui.WHITE, Ui.MED);
        title.setText("StandBy");
        head.addView(title);
        head.addView(new View(a), MainActivity.lp(0, 1, 1));
        TextView hint = Ui.text(a, 16, Ui.DIM, Ui.REG);
        hint.setText("Swipe to browse");
        head.addView(hint);
        view.addView(head, new LinearLayout.LayoutParams(-1, Ui.dp(64)));

        LinearLayout content = new LinearLayout(a);
        content.setPadding(Ui.dp(40), 0, Ui.dp(40), 0);
        view.addView(content, MainActivity.lp(-1, 0, 1));

        frame = new FrameLayout(a);
        content.addView(frame, MainActivity.lp(0, -1, 1));
        preview = new StandBy.ClockView(a, index);
        preview.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(28)); }
        });
        preview.setClipToOutline(true);
        preview.setElevation(Ui.dp(10));
        frame.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        frame.setOnTouchListener(new Swipe());

        panel = a.card(LinearLayout.VERTICAL, 22);
        LinearLayout.LayoutParams pl = MainActivity.sized(360, -1);
        pl.leftMargin = Ui.dp(20);
        content.addView(panel, pl);
        TextView ph = Ui.text(a, 22, Ui.WHITE, Ui.MED);
        ph.setText("Customize");
        panel.addView(ph);
        panelRows = new LinearLayout(a);
        panelRows.setOrientation(LinearLayout.VERTICAL);
        panel.addView(panelRows, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView done = pill("Done", false);
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { panel.setVisibility(View.GONE); } });
        panel.addView(done, new LinearLayout.LayoutParams(-1, -2));
        panel.setVisibility(View.GONE);

        dots = new Dots(a);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, Ui.dp(26));
        dl.topMargin = Ui.dp(8);
        view.addView(dots, dl);

        LinearLayout bottom = new LinearLayout(a);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(Ui.dp(40), 0, Ui.dp(40), 0);
        name = Ui.text(a, 22, Ui.WHITE, Ui.MED);
        bottom.addView(name);
        badge = Ui.text(a, 14, Ui.WHITE, Ui.MED);
        badge.setText("\u2713  Default");
        badge.setBackground(new Ui.Glass(Ui.dp(14), 0x40FFFFFF));
        badge.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
        bl.leftMargin = Ui.dp(14);
        bottom.addView(badge, bl);
        bottom.addView(new View(a), MainActivity.lp(0, 1, 1));
        customizeBtn = pill("Customize", false);
        customizeBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleCustomize(); } });
        bottom.addView(customizeBtn);
        setDefault = pill("Set as Default", false);
        setDefault.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { StandBy.setDefault(index); refresh(); }
        });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.leftMargin = Ui.dp(12);
        bottom.addView(setDefault, sl);
        TextView start = pill("Start Screensaver", true);
        start.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { start(index); } });
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(-2, -2);
        stl.leftMargin = Ui.dp(12);
        bottom.addView(start, stl);
        LinearLayout.LayoutParams bol = new LinearLayout.LayoutParams(-1, Ui.dp(64));
        bol.bottomMargin = Ui.dp(4);
        view.addView(bottom, bol);

        a.addDock(view, -1);
        refresh();
    }

    private TextView pill(String label, boolean primary) {
        TextView t = Ui.text(a, 17, Ui.WHITE, Ui.MED);
        t.setGravity(Gravity.CENTER);
        t.setText(label);
        t.setPadding(Ui.dp(22), Ui.dp(12), Ui.dp(22), Ui.dp(12));
        if (primary) {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(0xFF0A84FF);
            g.setCornerRadius(Ui.dp(22));
            t.setBackground(g);
        } else t.setBackground(new Ui.Glass(Ui.dp(22), 0x40FFFFFF));
        t.setClickable(true);
        Ui.pressable(t);
        return t;
    }

    void open() { index = StandBy.defaultStyle(); preview.setStyle(index); panel.setVisibility(View.GONE); refresh(); }

    private void refresh() {
        boolean isDef = index == StandBy.defaultStyle();
        name.setText(StandBy.NAMES[index]);
        badge.setVisibility(isDef ? View.VISIBLE : View.GONE);
        setDefault.setAlpha(isDef ? 0.45f : 1f);
        setDefault.setEnabled(!isDef);
        dots.invalidate();
        if (panel.getVisibility() == View.VISIBLE) fillPanel();
    }

    private void toggleCustomize() {
        if (panel.getVisibility() == View.VISIBLE) { panel.setVisibility(View.GONE); return; }
        fillPanel();
        panel.setVisibility(View.VISIBLE);
    }

    private void fillPanel() {
        panelRows.removeAllViews();
        for (final StandBy.Opt o : StandBy.options(index)) {
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView l = Ui.text(a, 16, Ui.WHITE, Ui.REG);
            l.setText(o.label);
            r.addView(l, MainActivity.lp(0, -2, 1));
            final TextView v = pill(o.values[StandBy.get(index, o.key)] + "  \u203A", false);
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(15));
            v.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(14), Ui.dp(8));
            v.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) {
                    StandBy.cycle(index, o);
                    v.setText(o.values[StandBy.get(index, o.key)] + "  \u203A");
                    preview.invalidate();
                }
            });
            r.addView(v);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = Ui.dp(14);
            panelRows.addView(r, rp);
        }
    }

    /** Animates to the next / previous face: old one slides and fades out, new one scales in. */
    private void go(final int dir) {
        final float w = frame.getWidth();
        preview.animate().translationX(-dir * w * 0.6f).alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(170)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(new Runnable() {
                    @Override public void run() {
                        index = (index + dir + StandBy.COUNT) % StandBy.COUNT;
                        preview.setStyle(index);
                        refresh();
                        preview.setTranslationX(dir * w * 0.4f);
                        preview.animate().translationX(0).alpha(1f).scaleX(1f).scaleY(1f).setDuration(240)
                                .setInterpolator(new DecelerateInterpolator()).start();
                    }
                }).start();
    }

    /** Finger-follow swipe with snapping. */
    private final class Swipe implements View.OnTouchListener {
        private float x0;
        private VelocityTracker vt;
        @Override public boolean onTouch(View v, MotionEvent e) {
            float w = Math.max(1, frame.getWidth());
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = e.getRawX();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    preview.animate().cancel();
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) vt.addMovement(e);
                    float dx = e.getRawX() - x0, f = Math.min(1f, Math.abs(dx) / w);
                    preview.setTranslationX(dx);
                    preview.setAlpha(1f - f * 0.5f);
                    preview.setScaleX(1f - f * 0.08f);
                    preview.setScaleY(1f - f * 0.08f);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dx = e.getRawX() - x0, vx = 0;
                    if (vt != null) { vt.addMovement(e); vt.computeCurrentVelocity(1000); vx = vt.getXVelocity(); vt.recycle(); vt = null; }
                    if (dx < -w * 0.18f || vx < -1200) go(1);
                    else if (dx > w * 0.18f || vx > 1200) go(-1);
                    else {
                        preview.animate().translationX(0).alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start();
                    }
                    return true;
                }
            }
            return false;
        }
    }

    /** iOS page dots. */
    private final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Dots(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            float r = Ui.dp(4), gap = Ui.dp(14), total = gap * (StandBy.COUNT - 1), x = getWidth() / 2f - total / 2f, y = getHeight() / 2f;
            for (int i = 0; i < StandBy.COUNT; i++) {
                p.setColor(i == index ? 0xFFFFFFFF : 0x59FFFFFF);
                c.drawCircle(x + i * gap, y, r, p);
            }
        }
    }

    // ------------------------------------------------------------ full-screen screensaver

    boolean showing() { return full != null; }

    /**
     * Opens StandBy full screen over everything (music, Bluetooth and Maps keep running underneath).
     * Like the iPhone: swipe left / right between Widgets, Photos and Clock; swipe up / down to change the clock face,
     * the widget under your finger, or the photo. Tap to leave.
     */
    void start(int style) {
        if (full != null) stop();
        a.weatherPause(true);                      // nothing animates behind the screensaver
        FrameLayout root = a.overlayRoot();
        full = new FrameLayout(a);
        full.setBackgroundColor(0xFF000000);
        final StandBy.ClockView cv = new StandBy.ClockView(a, style);
        if (StandBy.isClock(style)) StandBy.setLastClock(style);
        full.addView(cv, new FrameLayout.LayoutParams(-1, -1));
        TextView exit = Ui.text(a, 15, 0x59FFFFFF, Ui.MED);
        exit.setShadowLayer(0, 0, 0, 0);
        exit.setText("Swipe to explore  \u00B7  Tap to exit");
        if (style == StandBy.BLANK) exit.setVisibility(View.GONE);       // the blank one shows nothing, not even this
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        el.bottomMargin = Ui.dp(14);
        full.addView(exit, el);
        exit.animate().alpha(0f).setStartDelay(3500).setDuration(800).start();
        full.setOnTouchListener(new FullSwipe(cv));
        full.setAlpha(0f);
        root.addView(full, new FrameLayout.LayoutParams(-1, -1));
        full.animate().alpha(1f).setDuration(300).start();

        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        savedBrightness = lp.screenBrightness;
        applyBrightness(style);
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void applyBrightness(int style) {
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        float b = StandBy.brightness(style);
        lp.screenBrightness = b >= 0 ? b : savedBrightness;
        a.getWindow().setAttributes(lp);
    }

    /** Gestures on the full-screen StandBy. */
    private final class FullSwipe implements View.OnTouchListener {
        private final StandBy.ClockView cv;
        private float x0, y0;
        private boolean moved;
        private int zone;                       // Music face: 1 = dragging volume, 2 = dragging the timeline
        FullSwipe(StandBy.ClockView v) { cv = v; }

        @Override public boolean onTouch(View v, MotionEvent e) {
            float slop = Ui.dp(12);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = e.getX(); y0 = e.getY(); moved = false;
                    zone = cv.dragZone(x0, y0);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (zone != 0) { cv.drag(zone, e.getX(), false); return true; }
                    float dx = e.getX() - x0, dy = e.getY() - y0;
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
                    if (Math.abs(dx) > Math.abs(dy)) { cv.setTranslationX(dx * 0.6f); cv.setTranslationY(0); }
                    else { cv.setTranslationY(dy * 0.4f); cv.setTranslationX(0); }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (zone != 0) { cv.drag(zone, e.getX(), true); zone = 0; return true; }
                    float dx = e.getX() - x0, dy = e.getY() - y0, w = v.getWidth(), h = v.getHeight();
                    if (!moved) {
                        cv.setTranslationX(0); cv.setTranslationY(0);
                        if (!cv.tap(e.getX(), e.getY())) stop();     // music buttons work; anywhere else leaves
                        return true;
                    }
                    if (Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > w * 0.12f) page(dx < 0 ? 1 : -1, w);
                    else if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > h * 0.12f) flip(dy < 0 ? 1 : -1, x0 < w / 2f ? 0 : 1, h);
                    else cv.animate().translationX(0).translationY(0).setDuration(180).start();
                    return true;
                }
            }
            return false;
        }

        /** Widgets <-> Photos <-> Clock. */
        private void page(final int dir, final float w) {
            int pg = cv.style == StandBy.WIDGETS ? 0 : cv.style == StandBy.PHOTOS ? 1 : 2;
            final int np = pg + dir;
            if (np < 0 || np > 2) { cv.animate().translationX(0).setDuration(180).start(); return; }
            cv.animate().translationX(-dir * w).alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override public void run() {
                    int s = np == 0 ? StandBy.WIDGETS : np == 1 ? StandBy.PHOTOS : StandBy.lastClock();
                    cv.setStyle(s);
                    applyBrightness(s);
                    cv.setTranslationX(dir * w * 0.5f);
                    cv.animate().translationX(0).alpha(1f).setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
                }
            }).start();
        }

        /** Up / down: next clock face, the widget under the finger, or the next photo. */
        private void flip(final int dir, final int side, final float h) {
            if (cv.style == StandBy.PHOTOS) {
                cv.animate().translationY(0).setDuration(180).start();
                StandBy.nextPhoto(cv, dir, cv.getWidth(), cv.getHeight());
                return;
            }
            if (cv.style == StandBy.WIDGETS) {                 // all four widgets are already on screen
                cv.animate().translationY(0).setDuration(200).start();
                return;
            }
            cv.animate().translationY(-dir * h * 0.5f).alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override public void run() {
                    int i = cv.style - StandBy.DIGITAL;
                    int s = StandBy.DIGITAL + ((i + dir) % StandBy.CLOCKS + StandBy.CLOCKS) % StandBy.CLOCKS;
                    cv.setStyle(s);
                    StandBy.setLastClock(s);
                    applyBrightness(s);
                    cv.showDots(1, s - StandBy.DIGITAL, StandBy.CLOCKS);
                    cv.setTranslationY(dir * h * 0.3f);
                    cv.animate().translationY(0).alpha(1f).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
                }
            }).start();
        }
    }

    void stop() {
        if (full == null) return;
        a.weatherPause(false);
        final FrameLayout f = full;
        full = null;
        f.animate().alpha(0f).setDuration(220).withEndAction(new Runnable() {
            @Override public void run() { a.overlayRoot().removeView(f); }
        }).start();
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = savedBrightness;
        a.getWindow().setAttributes(lp);
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
