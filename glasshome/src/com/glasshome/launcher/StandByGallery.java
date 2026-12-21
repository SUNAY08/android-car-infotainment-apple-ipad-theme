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
    private StandBy.ClockView fullFace;
    private long swipedAt;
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
        TextView tips = pill("Gesture Tips", false);           // shows the swipe hints again, on the Screen Saver
        tips.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { SaverGuide.reset(a); start(index); }
        });
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = Ui.dp(12);
        bottom.addView(tips, tl);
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

    /** The face on screen now (only while showing). */
    int style() { return fullFace == null ? StandBy.defaultStyle() : fullFace.style; }

    /** The same Screen Saver carried on in a new window: there at once, no fade over the home screen. */
    void resume(int style) {
        start(style);
        full.animate().cancel();
        full.setAlpha(1f);
    }

    /** The user leaves the Screen Saver (tap or Back). */
    void leave() {
        stop();
        a.leftScreenSaver();
    }

    /**
     * Opens StandBy full screen over everything (music, Bluetooth and Maps keep running underneath).
     * Swipe up for the next Screen Saver and down for the previous one (StandBy.ORDER); swipe left / right for the
     * variations of the one on screen (its colour, digit brightness, lyrics script; on Photos the next photo). Tap to leave.
     */
    void start(int style) {
        if (full != null) stop();
        a.weatherPause(true);                      // nothing animates behind the screensaver
        FrameLayout root = a.overlayRoot();
        full = new FrameLayout(a);
        full.setBackgroundColor(0xFF000000);
        final StandBy.ClockView cv = new StandBy.ClockView(a, style);
        fullFace = cv;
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
        // what the swipes do: a finger with arrows plays over the Screen Saver itself, twice, then fades
        if (style != StandBy.BLANK && SaverGuide.wanted(a)) {
            exit.setVisibility(View.GONE);                 // the hints sit where this line would be
            SaverGuide.show(full, style);
        }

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
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {      // Android took the touch away (edge swipe): not a tap
                        cv.animate().translationX(0).translationY(0).setDuration(180).start();
                        return true;
                    }
                    // a quick flick can arrive as just down + up on this slow unit: it is still a swipe, never a tap
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
                    if (moved) swipedAt = e.getEventTime();
                    else if (e.getEventTime() - swipedAt < 400) return true;     // the finger bouncing after a swipe
                    if (!moved) {
                        cv.setTranslationX(0); cv.setTranslationY(0);
                        if (!cv.tap(e.getX(), e.getY())) leave();    // music buttons work; anywhere else leaves
                        return true;
                    }
                    // top to bottom: the next Screen Saver (Widgets too), bottom to top: the previous; left / right: a variation
                    // the main direction has to clearly win (1.4x), so a slanted swipe can't do the wrong one
                    float ax = Math.abs(dx), ay = Math.abs(dy);
                    if (ax > ay * 1.4f && ax > w * 0.12f) vary(dx < 0 ? 1 : -1, w);
                    else if (ay > ax * 1.4f && ay > h * 0.12f) change(dy > 0 ? 1 : -1, h);
                    else cv.animate().translationX(0).translationY(0).setDuration(180).start();
                    return true;
                }
            }
            return false;
        }

        /** Down: the next Screen Saver in StandBy.ORDER, up: the previous; it slides the way the finger went. */
        private void change(final int dir, final float h) {
            final int f = dir;                                 // +1: the finger went down
            SaverGuide.learned(a, true);
            int at = StandBy.orderIndex(cv.style);
            final int n = StandBy.ORDER.length;
            final int ni = at < 0 ? 0 : ((at + dir) % n + n) % n;
            cv.animate().translationY(f * h * 0.5f).alpha(0f).setDuration(170).withEndAction(new Runnable() {
                @Override public void run() {
                    int s = StandBy.ORDER[ni];
                    cv.setStyle(s);
                    if (StandBy.isClock(s)) StandBy.setLastClock(s);
                    applyBrightness(s);
                    if (s != StandBy.BLANK) cv.showDots(1, ni, n);   // Blank stays fully black: nothing drawn on it
                    cv.setTranslationY(-f * h * 0.3f);
                    cv.animate().translationY(0).alpha(1f).setDuration(280).setInterpolator(new DecelerateInterpolator()).start();
                    if (s != StandBy.BLANK) name(StandBy.NAMES[s]);
                    else if (nameTag != null) { nameTag.animate().cancel(); nameTag.setAlpha(0f); }
                }
            }).start();
        }

        /** Left / right: the next variation of this face (Photos: the next photo). A face without any just nudges back. */
        private void vary(final int dir, final float w) {
            if (cv.style == StandBy.PHOTOS) {
                SaverGuide.learned(a, false);
                cv.animate().translationX(-dir * w * 0.4f).alpha(0f).setDuration(160).withEndAction(new Runnable() {
                    @Override public void run() {
                        StandBy.nextPhoto(cv, dir, cv.getWidth(), cv.getHeight());
                        cv.setTranslationX(dir * w * 0.25f);
                        cv.animate().translationX(0).alpha(1f).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
                    }
                }).start();
                return;
            }
            final StandBy.Opt o = StandBy.variation(cv.style);
            if (o == null) {                                   // nothing to vary: a small elastic nudge says so
                cv.animate().translationX(-dir * w * 0.03f).setDuration(110).withEndAction(new Runnable() {
                    @Override public void run() { cv.animate().translationX(0).setDuration(220).setInterpolator(new DecelerateInterpolator()).start(); }
                }).start();
                return;
            }
            SaverGuide.learned(a, false);
            final int n = o.values.length, v = ((StandBy.get(cv.style, o.key) + dir) % n + n) % n;
            cv.animate().translationX(-dir * w * 0.4f).alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override public void run() {
                    StandBy.set(cv.style, o.key, v);
                    cv.setStyle(cv.style);
                    cv.showDots(0, v, n);
                    cv.setTranslationX(dir * w * 0.25f);
                    cv.animate().translationX(0).alpha(1f).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
                    name(o.label + "  \u00b7  " + o.values[v]);
                }
            }).start();
        }
    }

    private TextView nameTag;

    /** The new face's (or variation's) name, for a moment, at the top. */
    private void name(String s) {
        if (full == null) return;
        if (nameTag == null || nameTag.getParent() != full) {
            nameTag = Ui.text(a, 17, 0xE6FFFFFF, Ui.MED);
            nameTag.setPadding(Ui.dp(18), Ui.dp(7), Ui.dp(18), Ui.dp(7));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0x66000000);
            bg.setStroke(Math.max(1, Ui.dp(1)), 0x26FFFFFF);
            bg.setCornerRadius(Ui.dp(20));
            nameTag.setBackground(bg);
            FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            l.topMargin = Ui.dp(18);
            full.addView(nameTag, l);
        }
        nameTag.setText(s);
        nameTag.animate().cancel();
        nameTag.setAlpha(0f);
        nameTag.animate().alpha(1f).setDuration(180).withEndAction(new Runnable() {
            @Override public void run() { nameTag.animate().alpha(0f).setStartDelay(1300).setDuration(400).start(); }
        }).start();
    }

    void stop() {
        if (full == null) return;
        a.weatherPause(false);
        final FrameLayout f = full;
        full = null;
        fullFace = null;
        f.animate().alpha(0f).setDuration(220).withEndAction(new Runnable() {
            @Override public void run() { a.overlayRoot().removeView(f); }
        }).start();
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = savedBrightness;
        a.getWindow().setAttributes(lp);
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
