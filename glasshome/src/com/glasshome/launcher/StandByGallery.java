package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.os.SystemClock;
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
    private SaverLockControl lockControl;
    private TextView exitHint;
    private long swipedAt;
    private float savedBrightness = -1f;

    /** The real weather on the running face, while its Weather Effects are on. */
    private SaverWeather live;
    /** Under "Weather Effects" in the open panel: what it is showing right now. */
    private TextView wxNote;
    private int wxNoteStyle;
    private int wxSeq;
    private FrameLayout customOverlay;
    private LinearLayout customRows;
    /** One lightning bolt for the running Screen Saver: fed by the real storm, shared by scene, overlay and clock. */
    private final LiveWeather.Bolt wxBolt = new LiveWeather.Bolt();
    /** Weather updates arrive live: the running rain / snow eases to the new automatic intensity. */
    private final Runnable wxListener = new Runnable() {
        @Override public void run() {
            if (full != null && fullFace != null) {
                if (live != null) live.update();
                fullFace.weatherChanged();
            } else if (preview != null) preview.weatherChanged();
            noteWeather();
        }
    };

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
        WeatherNow.listen(wxListener);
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

    void open() { index = StandBy.defaultStyle(); preview.setStyle(index); panel.setVisibility(View.GONE); dots.snapTo(index); refresh(); }

    private void refresh() {
        boolean isDef = index == StandBy.defaultStyle();
        name.setText(StandBy.NAMES[index]);
        badge.setVisibility(isDef ? View.VISIBLE : View.GONE);
        Ui.enable(setDefault, !isDef);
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
            if (StandBy.WX.equals(o.key)) { addWeatherRow(panelRows, o, index, false); continue; }
            if (StandBy.NAV.equals(o.key)) { addNavRow(panelRows, o, index, false); continue; }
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

    /** "Weather Effects": one switch. Which weather appears, and how strong, is never a choice here: the real weather decides. */
    private void addWeatherRow(LinearLayout parent, final StandBy.Opt o, final int st, final boolean running) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView l = Ui.text(a, 16, running ? 0xE6FFFFFF : Ui.WHITE, Ui.REG);
        l.setText(o.label);
        words.addView(l);
        wxNote = Ui.text(a, 13, 0x99FFFFFF, Ui.REG);
        wxNote.setSingleLine(true);
        wxNote.setEllipsize(android.text.TextUtils.TruncateAt.END);
        wxNoteStyle = st;
        words.addView(wxNote);
        r.addView(words, MainActivity.lp(0, -2, 1));
        Toggle t = new Toggle(a, StandBy.weatherOn(st), o.label).onChange(new Toggle.Changed() {
            @Override public void to(boolean on) {
                StandBy.set(st, o.key, on ? 1 : 0);
                noteWeather();
                if (running) onWeatherOption(o.key); else preview.invalidate();
            }
        });
        t.setPadding(Ui.dp(14), Ui.dp(7), 0, Ui.dp(7));                 // switch 58x34, finger area 72x48
        r.addView(t, MainActivity.sized(72, 48));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = Ui.dp(running ? 10 : 12);
        parent.addView(r, rp);
        noteWeather();
    }

    private void noteWeather() {
        if (wxNote == null) return;
        wxNote.setText(!StandBy.weatherOn(wxNoteStyle) ? "No weather animations" : !WeatherNow.usable() ? "Waiting for live weather"
                : "Live  \u00B7  " + WeatherNow.label(WeatherNow.current().code));
    }

    /** "Navigation Information": the same kind of row as Weather Effects, one switch for every Screen Saver. */
    private void addNavRow(LinearLayout parent, final StandBy.Opt o, final int st, boolean running) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView l = Ui.text(a, 16, running ? 0xE6FFFFFF : Ui.WHITE, Ui.REG);
        l.setText(o.label);
        words.addView(l);
        final TextView note = Ui.text(a, 13, 0x99FFFFFF, Ui.REG);
        note.setSingleLine(true);
        note.setEllipsize(android.text.TextUtils.TruncateAt.END);
        note.setText(navNote(st));
        words.addView(note);
        r.addView(words, MainActivity.lp(0, -2, 1));
        Toggle t = new Toggle(a, StandBy.navOn(st), o.label).onChange(new Toggle.Changed() {
            @Override public void to(boolean on) {
                StandBy.set(st, o.key, on ? 1 : 0);
                note.setText(navNote(st));
                navChanged();
            }
        });
        t.setPadding(Ui.dp(14), Ui.dp(7), 0, Ui.dp(7));
        r.addView(t, MainActivity.sized(72, 48));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = Ui.dp(running ? 10 : 12);
        parent.addView(r, rp);
    }

    private static String navNote(int st) {
        return StandBy.navOn(st) ? "Next turn, while Maps is guiding" : "No directions on Screen Savers";
    }

    /** New directions, the end of the route, or the switch: still faces must not wait for their next second. */
    void navChanged() {
        if (fullFace != null) fullFace.invalidate();
        if (preview != null) preview.invalidate();
    }

    /** Animates to the next / previous face: old one slides and fades out, new one glides in from the same side. */
    private void go(final int dir) {
        final float w = Math.max(1f, frame.getWidth());
        preview.animate().cancel();
        preview.animate().translationX(-dir * w * 0.58f).alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(165)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(new Runnable() {
                    @Override public void run() {
                        index = (index + dir + StandBy.COUNT) % StandBy.COUNT;
                        preview.setStyle(index);
                        refresh();
                        preview.setTranslationX(dir * w * 0.42f);
                        preview.setScaleX(0.96f); preview.setScaleY(0.96f);
                        preview.animate().translationX(0).alpha(1f).scaleX(1f).scaleY(1f).setDuration(280)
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
                    preview.setScaleX(0.985f);                  // gentle sink under the finger before any drag
                    preview.setScaleY(0.985f);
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

    /** iOS page dots: a white pill glides to the current face while the rest stay small and still. */
    private final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float pos = -1f;
        private long lastT;
        Dots(Context c) { super(c); }
        void snapTo(int at) { pos = at; lastT = 0; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            if (pos < 0f) pos = index;
            float r = Ui.dp(4), gap = Ui.dp(14), total = gap * (StandBy.COUNT - 1), x = getWidth() / 2f - total / 2f, y = getHeight() / 2f;
            if (Math.abs(pos - index) > 0.004f) {
                long now = SystemClock.uptimeMillis();
                float dt = lastT == 0 ? 0.016f : Math.min(0.05f, (now - lastT) / 1000f);
                lastT = now;
                pos += (index - pos) * (1f - (float) Math.pow(0.00002, dt));
                if (Math.abs(pos - index) < 0.01f) { pos = index; lastT = 0; }
                postInvalidateOnAnimation();
            } else { pos = index; lastT = 0; }
            p.setColor(0x59FFFFFF);
            for (int i = 0; i < StandBy.COUNT; i++) c.drawCircle(x + i * gap, y, r, p);
            float ax = x + pos * gap, pw = r * 2.55f, ph = r * 1.06f;
            p.setColor(0x2EFFFFFF);
            c.drawRoundRect(ax - pw - Ui.dp(1.6f), y - ph - Ui.dp(1.6f), ax + pw + Ui.dp(1.6f), y + ph + Ui.dp(1.6f), ph + Ui.dp(1.6f), ph + Ui.dp(1.6f), p);
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(ax - pw, y - ph, ax + pw, y + ph, ph, ph, p);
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
        applyWeather(style);
    }

    /** The user leaves the Screen Saver (tap or Back). Locked: only a tap on the lock indicator unlocks it. */
    void leave() {
        if (customOverlay != null) { closeCustom(); return; }
        if (lockControl != null && lockControl.isLocked()) { lockControl.pulse(); return; }
        stop();
        a.leftScreenSaver();
    }

    /** Back closes the customize panel first (true when it did). */
    boolean back() {
        if (customOverlay != null) { closeCustom(); return true; }
        return false;
    }

    private boolean locked() { return lockControl != null && lockControl.isLocked(); }

    /** Shows the right bottom hint for the current lock state, without fighting the gesture hints. */
    private void showUnlockedChrome() {
        if (full == null || fullFace == null || locked()) return;
        if (fullFace.style == StandBy.BLANK) return;              // blank stays blank, not even the hint
        if (SaverGuide.wanted(a)) {
            if (exitHint != null) { exitHint.animate().cancel(); exitHint.setVisibility(View.GONE); }
            SaverGuide.show(full, fullFace.style);
            return;
        }
        if (exitHint == null || exitHint.getParent() != full) return;
        exitHint.animate().cancel();
        exitHint.setVisibility(View.VISIBLE);
        exitHint.setAlpha(0f);
        exitHint.animate().alpha(1f).setDuration(220).withEndAction(new Runnable() {
            @Override public void run() {
                if (exitHint != null) exitHint.animate().alpha(0f).setStartDelay(3500).setDuration(800).start();
            }
        }).start();
    }

    /** Lock toggled on the pill: freeze the face in place and swap the hints for the lock indicator. */
    private void onLockChanged(boolean locked) {
        if (full == null) return;
        if (locked) {
            if (customOverlay != null) closeCustom();
            SaverGuide.hideNow();
            if (exitHint != null) { exitHint.animate().cancel(); exitHint.setVisibility(View.GONE); }
            if (nameTag != null && nameTag.getParent() == full) { nameTag.animate().cancel(); nameTag.setVisibility(View.GONE); }
            if (fullFace != null) {                              // stop a half-done swipe: keep the face that is showing
                fullFace.animate().cancel();
                fullFace.setTranslationX(0); fullFace.setTranslationY(0);
                fullFace.setScaleX(1f); fullFace.setScaleY(1f);
                fullFace.setAlpha(1f);
            }
        } else {
            // let the shackle-open / ring-fade unlocking animation play before the normal hints return
            if (full != null) full.postDelayed(new Runnable() {
                @Override public void run() {
                    if (full != null && !locked()) showUnlockedChrome();
                }
            }, 300);
        }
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
        cv.setBolt(wxBolt);
        fullFace = cv;
        if (StandBy.isClock(style)) StandBy.setLastClock(style);
        full.addView(cv, new FrameLayout.LayoutParams(-1, -1));
        final boolean lockedNow = StandBy.locked();
        TextView exit = Ui.text(a, 15, 0x59FFFFFF, Ui.MED);
        exit.setShadowLayer(0, 0, 0, 0);
        exit.setText("Swipe to explore  \u00B7  Tap to exit");
        if (style == StandBy.BLANK || lockedNow) exit.setVisibility(View.GONE);   // blank shows nothing; locked hides the swipe hint
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        el.bottomMargin = Ui.dp(14);
        full.addView(exit, el);
        exitHint = exit;
        if (!lockedNow && style != StandBy.BLANK) exit.animate().alpha(0f).setStartDelay(3500).setDuration(800).start();
        final SaverLockControl lock = new SaverLockControl(a, lockedNow, new SaverLockControl.Listener() {
            @Override public void onLockChanged(boolean l) {
                StandBy.setLocked(l);
                StandByGallery.this.onLockChanged(l);
            }
        });
        lockControl = lock;
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        ll.topMargin = Ui.dp(6);
        ll.rightMargin = Ui.dp(6);
        full.addView(lock, ll);
        full.setOnTouchListener(new FullSwipe(cv));
        full.setAlpha(0f);
        root.addView(full, new FrameLayout.LayoutParams(-1, -1));
        full.animate().alpha(1f).setDuration(300).start();
        scheduleWeather(330);                     // live weather arrives once the fade-in is over
        // what the swipes do: a finger with arrows plays over the Screen Saver itself, twice, then fades
        if (!lockedNow && style != StandBy.BLANK && SaverGuide.wanted(a)) {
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
        private boolean moved, pulsed;
        private boolean pressing, longFired;
        private int zone;                       // Music face: 1 = dragging volume, 2 = dragging the timeline
        FullSwipe(StandBy.ClockView v) { cv = v; }

        /** A still press for about half a second opens this face's customize panel (swipes and music sliders win). */
        private final Runnable press = new Runnable() {
            @Override public void run() {
                if (!pressing || moved || customOverlay != null) return;
                pressing = false;
                longFired = true;
                cv.animate().cancel();
                cv.setTranslationX(0); cv.setTranslationY(0);
                if (locked()) { warnLocked(); return; }
                openCustom();
            }
        };

        private void cancelPress(View v) {
            if (!pressing) return;
            pressing = false;
            v.removeCallbacks(press);
        }

        /** A real swipe in either direction? (Same 1.4x dominance and 12% travel as the unlocked navigation.) */
        private boolean swipeLike(float dx, float dy, float w, float h) {
            float ax = Math.abs(dx), ay = Math.abs(dy);
            return (ax > ay * 1.4f && ax > w * 0.12f) || (ay > ax * 1.4f && ay > h * 0.12f);
        }

        private void warnLocked() {
            if (pulsed) return;
            pulsed = true;
            if (lockControl != null) lockControl.pulse();
        }

        @Override public boolean onTouch(View v, MotionEvent e) {
            float slop = Ui.dp(12);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = e.getX(); y0 = e.getY(); moved = false; pulsed = false; longFired = false;
                    zone = cv.dragZone(x0, y0);
                    if (zone == 0) {
                        pressing = true;
                        v.postDelayed(press, 520);
                        cv.pressDown(x0, y0);                       // immediate squeeze/glow on the drawn button
                    } else cv.drag(zone, x0, false);                // slider: thumb grows + track thickens at once
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (longFired) return true;
                    if (zone != 0) { cv.drag(zone, e.getX(), false); return true; }
                    float dx = e.getX() - x0, dy = e.getY() - y0;
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) { moved = true; cancelPress(v); cv.pressUp(); }
                    if (locked()) {                                  // locked: the face stays completely still
                        if (swipeLike(dx, dy, v.getWidth(), v.getHeight())) warnLocked();
                        return true;
                    }
                    if (Math.abs(dx) > Math.abs(dy)) { cv.setTranslationX(dx * 0.6f); cv.setTranslationY(0); }
                    else { cv.setTranslationY(dy * 0.4f); cv.setTranslationX(0); }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    cancelPress(v);
                    if (longFired) { longFired = false; cv.pressUp(); return true; }
                    if (zone != 0) { cv.drag(zone, e.getX(), true); zone = 0; return true; }
                    float dx = e.getX() - x0, dy = e.getY() - y0, w = v.getWidth(), h = v.getHeight();
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {      // Android took the touch away (edge swipe): not a tap
                        cv.cancelTouch();
                        cv.animate().translationX(0).translationY(0).setDuration(180).start();
                        return true;
                    }
                    // a quick flick can arrive as just down + up on this slow unit: it is still a swipe, never a tap
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
                    if (moved) swipedAt = e.getEventTime();
                    else if (e.getEventTime() - swipedAt < 400) { cv.pressUp(); return true; }     // the finger bouncing after a swipe
                    if (locked()) {
                        cv.setTranslationX(0); cv.setTranslationY(0);
                        if (!moved) {
                            // player buttons and sliders still work; anywhere else reveals the lock hint, never leaves
                            boolean used = cv.tap(e.getX(), e.getY());
                            cv.pressUp();
                            if (!used) warnLocked();
                        } else {
                            cv.pressUp();
                            if (swipeLike(dx, dy, w, h)) warnLocked();
                        }
                        return true;
                    }
                    if (!moved) {
                        cv.setTranslationX(0); cv.setTranslationY(0);
                        boolean used = cv.tap(e.getX(), e.getY());
                        cv.pressUp();                                 // spring the button back
                        if (!used) leave();                           // music buttons work; anywhere else leaves
                        return true;
                    }
                    cv.pressUp();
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
                    applyWeather(s);                    // the running screensaver's weather follows the face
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
            nameTag = Ui.text(a, 17, 0xF2FFFFFF, Ui.MED);
            nameTag.setPadding(Ui.dp(18), Ui.dp(8), Ui.dp(18), Ui.dp(8));
            nameTag.setBackground(new Ui.Glass(Ui.dp(21), 0x33FFFFFF));   // Liquid Glass capsule, no dark box
            FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            l.topMargin = Ui.dp(18);
            full.addView(nameTag, l);
        }
        nameTag.setVisibility(View.VISIBLE);
        nameTag.setText(s);
        nameTag.animate().cancel();
        nameTag.setAlpha(0f);
        final TextView tag = nameTag;                             // the Screen Saver may close (nameTag = null) before this ends
        tag.animate().alpha(1f).setDuration(180).withEndAction(new Runnable() {
            @Override public void run() { tag.animate().alpha(0f).setStartDelay(1300).setDuration(400).start(); }
        }).start();
    }

    // ------------------------------------------------------------ weather on the running Screen Saver

    /** Tears down the live weather surfaces (their GL threads stop); the weather faces fall back to their painted scene. */
    private void removeWeather() {
        if (live != null) live.stop();
        live = null;
        wxBolt.setStorm(0f);
    }

    /** The home screen has another background: the weather on a running face goes on over that one. */
    void wallpaperChanged() {
        if (live != null) live.update();
        else if (fullFace != null) fullFace.invalidate();
        if (preview != null) preview.invalidate();
    }

    /** Starts the real weather on a face whose Weather Effects are on, or clears it away. */
    private void applyWeather(int style) {
        wxSeq++;
        if (full == null || fullFace == null) return;
        removeWeather();
        if (!StandBy.weatherOn(style)) return;
        live = new SaverWeather(a, full, fullFace, wxBolt);
        live.freeze(customOverlay != null);
        live.start();
    }

    /** The theme's brightness changed. */
    void themeDimmed() { if (live != null) live.dim(); }

    /** Attaches live weather after the fade-in, so the screensaver still fades in over the home screen. */
    private void scheduleWeather(int delay) {
        final FrameLayout ff = full;
        final int seq = ++wxSeq;
        if (ff == null) return;
        ff.postDelayed(new Runnable() { @Override public void run() {
            if (full != ff || seq != wxSeq || fullFace == null) return;
            applyWeather(fullFace.style);
        }}, delay);
    }

    /** Live parameter change from the customize panel: weather effect / night dim (intensity is automatic). */
    private void onWeatherOption(String key) {
        if (fullFace == null) return;
        int st = fullFace.style;
        if (StandBy.WX.equals(key)) {
            applyWeather(st);
        } else if ("night".equals(key)) {
            if (live != null) live.dim();
        }
        applyBrightness(st);
        fullFace.invalidate();
    }

    // ------------------------------------------------------------ long-press customization

    private TextView customPill(String label) {
        TextView t = Ui.text(a, 15, Ui.WHITE, Ui.MED);
        t.setGravity(Gravity.CENTER);
        t.setText(label);
        t.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(8));
        t.setBackground(new Ui.Glass(Ui.dp(20), 0x40FFFFFF));
        t.setClickable(true);
        Ui.pressable(t);
        return t;
    }

    /** In-place customization over the running Screen Saver: every option of that face, applied live. */
    private void openCustom() {
        if (full == null || fullFace == null || customOverlay != null) return;
        if (locked()) { if (lockControl != null) lockControl.pulse(); return; }
        // pause falling weather over the face so the panel reads cleanly (scene weather keeps playing behind)
        if (live != null) live.freeze(true);
        if (exitHint != null) { exitHint.animate().cancel(); exitHint.setVisibility(View.GONE); }
        if (nameTag != null) { nameTag.animate().cancel(); nameTag.setVisibility(View.GONE); }
        SaverGuide.hideNow();

        final FrameLayout over = new FrameLayout(a);
        over.setBackgroundColor(0xCC000000);
        over.setClickable(true);
        over.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeCustom(); } });
        full.addView(over, new FrameLayout.LayoutParams(-1, -1));
        customOverlay = over;

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new Ui.Glass(Ui.dp(28), 0x801C1C22));   // frosted dark glass: lifts cleanly over the dimmed face
        card.setPadding(Ui.dp(22), Ui.dp(22), Ui.dp(22), Ui.dp(22));
        Ui.lift(card, Ui.dp(28), 16);
        card.setClickable(true);                              // taps on the card never dismiss
        TextView title = Ui.text(a, 21, Ui.WHITE, Ui.MED);
        title.setText(StandBy.NAMES[fullFace.style]);
        card.addView(title);
        TextView hint = Ui.text(a, 13, 0x99FFFFFF, Ui.REG);
        hint.setText("Customize  \u00B7  changes apply live");
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
        hl.topMargin = Ui.dp(2);
        hl.bottomMargin = Ui.dp(4);
        card.addView(hint, hl);
        customRows = new LinearLayout(a);
        customRows.setOrientation(LinearLayout.VERTICAL);
        card.addView(customRows, new LinearLayout.LayoutParams(-1, -2));
        fillCustomRows();
        TextView done = customPill("Done");
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeCustom(); } });
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, -2);
        dl.topMargin = Ui.dp(18);
        card.addView(done, dl);
        over.addView(card, new FrameLayout.LayoutParams(Ui.dp(460), -2, Gravity.CENTER));
    }

    private void fillCustomRows() {
        if (customRows == null || fullFace == null) return;
        final int st = fullFace.style;
        customRows.removeAllViews();
        for (final StandBy.Opt o : StandBy.options(st)) {
            if (StandBy.WX.equals(o.key)) { addWeatherRow(customRows, o, st, true); continue; }
            if (StandBy.NAV.equals(o.key)) { addNavRow(customRows, o, st, true); continue; }
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView l = Ui.text(a, 16, 0xE6FFFFFF, Ui.REG);
            l.setText(o.label);
            r.addView(l, MainActivity.lp(0, -2, 1));
            final TextView v = customPill(o.values[StandBy.get(st, o.key)] + "  \u203A");
            v.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) {
                    int now = fullFace.style;
                    StandBy.cycle(now, o);
                    onWeatherOption(o.key);
                    v.setText(o.values[StandBy.get(now, o.key)] + "  \u203A");
                }
            });
            r.addView(v);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = Ui.dp(12);
            customRows.addView(r, rp);
        }
    }

    private void closeCustom() {
        if (customOverlay == null) return;
        FrameLayout over = customOverlay;
        customOverlay = null;
        customRows = null;
        if (full != null && over.getParent() == full) full.removeView(over);
        if (live != null) live.freeze(false);
        if (full != null) showUnlockedChrome();
    }

    void stop() {
        if (full == null) return;
        a.weatherPause(false);
        wxSeq++;
        customOverlay = null; customRows = null;
        removeWeather();
        final FrameLayout f = full;
        full = null;
        fullFace = null;
        lockControl = null;
        exitHint = null;
        nameTag = null;
        SaverGuide.hideNow();
        f.animate().alpha(0f).setDuration(220).withEndAction(new Runnable() {
            @Override public void run() { a.overlayRoot().removeView(f); }
        }).start();
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = savedBrightness;
        a.getWindow().setAttributes(lp);
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
