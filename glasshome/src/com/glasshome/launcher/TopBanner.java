package com.glasshome.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The iPhone-style banner at the top of the screen, for calls and for the volume.
 *
 * The unit shows its own call bar and volume box in the same place. This banner sits exactly on top of them, so they
 * are never seen. Calls drop in like the Dynamic Island: black, flat against the top edge, round at the bottom.
 * Volume is an iOS-style glass capsule in the very place and size of the unit's box.
 */
final class TopBanner {
    interface Actions { void answer(); void hangUp(); void openPhone(); void volume(float f); void volumeDone();
        /**
         * Paints what the theme shows (screen coordinates), dimmed as it looks under a window put up at 'since'.
         * views = everything, else just the wallpaper. False when another app is in front: nobody can see its picture.
         */
        boolean behind(Canvas c, boolean views, long since); }

    /** The Bluetooth app's call bar is 800 x 90 at x 240..1040 (measured on the car); ours just covers it. */
    static final int W = 808, H_CALL = 100;
    /**
     * Volume: exactly the box you see from the unit (com.tw.service). Its window is 721 x 158 at x 279, y 0 (or right
     * below the status bar, in apps that show it), but the
     * picture in it (panel_background2) has see-through edges: the box itself is x 292..988, y 14..141 with corners
     * of 8. A capsule leaves that box's corners open, so {@link Glass} fills them with the theme's own picture from behind.
     * Over another app that picture can't be had: there the card takes the box's outline, or the old box would show.
     */
    static final int W_VOL = 696, H_VOL = 127, Y_VOL = 14, R_VOL = 8;
    private static final int R = 20;
    private int sheetH = H_CALL - 6;

    /** A size in banner pixels (1280 x 720 screen) on this screen. */
    private static int px(int v) { return Math.round(v * Fit.scale); }

    private final Context ctx;
    private final WindowManager wm;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Actions actions;
    private final DimLayout root;
    private final FrameLayout body;
    private final Sheet sheet;
    private final LinearLayout callRow, volRow;
    private final TextView avatar, name, sub;
    private final Speaker volIcon;
    private final Glass glass;
    private final View decline, accept;
    private final VolBar volBar;
    private WindowManager.LayoutParams lp;
    private boolean added, callUp, volUp, shown, hiding, glassLast = true;
    private boolean dead;
    private long addedAt;
    private int callState = -1;
    private long activeSince;

    TopBanner(Context c, Actions a) {
        ctx = c;
        actions = a;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        root = new DimLayout(c);
        // The banner is drawn at its 1280 x 720 size and scaled to the screen (see Fit).
        body = new FrameLayout(c);
        body.setPivotX(0);
        body.setPivotY(0);
        body.setScaleX(Fit.scale);
        body.setScaleY(Fit.scale);
        root.addView(body, new FrameLayout.LayoutParams(Math.max(W, W_VOL), H_VOL));
        sheet = new Sheet(c);
        sheet.height(H_CALL - 6);
        body.addView(sheet, new FrameLayout.LayoutParams(W, H_CALL));

        // ---- call
        callRow = new LinearLayout(c);
        callRow.setOrientation(LinearLayout.HORIZONTAL);
        callRow.setGravity(Gravity.CENTER_VERTICAL);
        callRow.setPadding(26, 0, 22, 6);
        avatar = new TextView(c);
        avatar.setGravity(Gravity.CENTER);
        avatar.setTextColor(0xFFFFFFFF);
        avatar.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 24);
        avatar.setTypeface(Ui.SEMI);
        avatar.setBackground(circle(0xFF9A9AA2, 0xFF6C6C74));
        callRow.addView(avatar, new LinearLayout.LayoutParams(62, 62));
        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setPadding(18, 0, 12, 0);
        sub = new TextView(c);
        sub.setTextColor(0xFFA1A1AA);
        sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 17);
        sub.setTypeface(Ui.REG);
        sub.setSingleLine();
        name = new TextView(c);
        name.setTextColor(0xFFFFFFFF);
        name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 27);
        name.setTypeface(Ui.SEMI);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(sub);
        text.addView(name);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        callRow.addView(text, tl);
        decline = button(c, 0xFFFF3B30, true);
        accept = button(c, 0xFF34C759, false);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(66, 66);
        bl.leftMargin = 20;
        callRow.addView(decline, bl);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(66, 66);
        al.leftMargin = 22;
        callRow.addView(accept, al);
        decline.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { actions.hangUp(); } });
        accept.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { actions.answer(); } });
        Ui.pressable(decline);
        Ui.pressable(accept);
        callRow.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { actions.openPhone(); } });
        Ui.pressable(callRow, 0.985f);
        body.addView(callRow, new FrameLayout.LayoutParams(W, H_CALL - 6));

        // ---- volume: the glass card fills its window
        glass = new Glass(c);
        body.addView(glass, new FrameLayout.LayoutParams(W_VOL, H_VOL));
        volRow = new LinearLayout(c);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        volRow.setPadding(44, 0, 54, 0);
        volIcon = new Speaker(c);
        volRow.addView(volIcon, new LinearLayout.LayoutParams(56, 56));
        volBar = new VolBar(c);
        volBar.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                float f = Math.max(0f, Math.min(1f, e.getX() / Math.max(1, v.getWidth())));
                if (a == android.view.MotionEvent.ACTION_DOWN || a == android.view.MotionEvent.ACTION_MOVE) {
                    dragging = true;
                    volBar.setActive(true);
                    volBar.to(f);
                    volIcon.level(f);
                    actions.volume(f);
                    ui.removeCallbacks(volGone);
                } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                    dragging = false;
                    volBar.setActive(false);
                    actions.volumeDone();
                    ui.removeCallbacks(volGone);
                    ui.postDelayed(volGone, HOLD);
                }
                return true;
            }
        });
        LinearLayout.LayoutParams vb = new LinearLayout.LayoutParams(0, 48, 1f);
        vb.leftMargin = 18;
        volRow.addView(volBar, vb);
        body.addView(volRow, new FrameLayout.LayoutParams(W_VOL, H_VOL));
        content(true);
        ui.postDelayed(rest, 1500);                             // made ready ahead of time, once the theme is up
    }

    // ---------------------------------------------------------------- call

    /** state: Tw.INCOMING / DIALING / ALERTING / ACTIVE / HELD / TERMINATED. */
    void call(int state, String who, String number) {
        if (state == Tw.TERMINATED || state < 0) {
            if (!callUp) return;
            callUp = false;
            callState = -1;
            ui.removeCallbacks(tick);
            sub.setText("Call ended");
            ui.postDelayed(new Runnable() { @Override public void run() { if (!callUp) refresh(); } }, 1200);
            return;
        }
        boolean wasActive = callState == Tw.ACTIVE;
        callState = state;
        String label = !TextUtils.isEmpty(who) ? who : !TextUtils.isEmpty(number) ? number : "Unknown";
        name.setText(label);
        avatar.setText(initials(who, number));
        boolean ringing = state == Tw.INCOMING || state == Tw.WAITING;
        accept.setVisibility(ringing ? View.VISIBLE : View.GONE);
        decline.setVisibility(View.VISIBLE);
        if (state == Tw.ACTIVE && !wasActive) activeSince = SystemClock.elapsedRealtime();
        ui.removeCallbacks(tick);
        if (ringing) sub.setText("Incoming call" + (TextUtils.isEmpty(who) || TextUtils.isEmpty(number) ? "" : "  ·  " + number));
        else if (state == Tw.DIALING || state == Tw.ALERTING) sub.setText("Calling…");
        else if (state == Tw.HELD) sub.setText("On hold");
        else tick.run();
        callUp = true;
        refresh();
    }

    boolean callShowing() { return callUp; }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (callState != Tw.ACTIVE) return;
            sub.setText(MusicUi.time(SystemClock.elapsedRealtime() - activeSince));
            ui.postDelayed(this, 1000);
        }
    };

    // ---------------------------------------------------------------- volume

    private android.graphics.Bitmap wall;

    /** The wallpaper on screen: the glass shows it, blurred, as if you were looking through it. Prepared ahead of time. */
    void wallpaper(android.graphics.Bitmap b) {
        if (b == wall) return;
        wall = b;
        ui.removeCallbacks(blurWall);
        ui.post(blurWall);
    }

    private final Runnable blurWall = new Runnable() {
        @Override public void run() { glass.backdrop(wall, (ctx.getResources().getDisplayMetrics().widthPixels - px(W_VOL)) / 2, px(Y_VOL)); }
    };

    private int volMax = 40;
    private boolean dragging;
    /**
     * The unit takes its own box away 2.5 s after the last volume message (com.tw.service). Ours goes right after it:
     * a moment earlier and the old box would be left standing there.
     */
    private static final long HOLD = 2650;

    /** Any volume message, a repeated one too, makes the unit's box stay another 2.5 s: so does ours. */
    void keep() {
        if (!volUp || dragging) return;
        ui.removeCallbacks(volGone);
        ui.postDelayed(volGone, HOLD);
    }

    /** The unit's volume changed: show it for a moment. Calls win: their banner stays. */
    void volume(int value, int max) {
        if (max > 0) volMax = max;
        float f = Math.max(0f, Math.min(1f, value / (float) volMax));
        if (!dragging) { if (shown) volBar.to(f); else volBar.snap(f); volIcon.level(f); }
        volUp = true;
        ui.removeCallbacks(volGone);
        if (!dragging) ui.postDelayed(volGone, HOLD);
        refresh();
    }

    private final Runnable volGone = new Runnable() { @Override public void run() { volUp = false; refresh(); } };

    // ---------------------------------------------------------------- window

    /*
     * The window is made once and then stays, invisible (window alpha 0, no touches): making it at the first key press
     * took longer than the unit needs to show its box, so that one flashed up first. Now showing is one small change.
     */

    private void refresh() {
        if (!callUp && !volUp) { hide(); return; }
        boolean vol = !callUp;
        content(vol);
        if (vol) {
            if (!shown || !glassLast) {
                lookBehind(false);                     // the wallpaper is quick; the icons and text follow once the capsule is up
                ui.removeCallbacks(fullScene);
                if (glass.capsule()) ui.post(fullScene);
            }
            glass.theme();
        }
        glassLast = vol;
        show();
    }

    private void content(boolean vol) {
        callRow.setVisibility(vol ? View.GONE : View.VISIBLE);
        sheet.setVisibility(vol ? View.GONE : View.VISIBLE);
        volRow.setVisibility(vol ? View.VISIBLE : View.GONE);
        glass.setVisibility(vol ? View.VISIBLE : View.GONE);
    }

    /** Another app came in front (or the theme came back) while the volume is up. */
    void sceneChanged() { if (shown && glassLast && volUp) lookBehind(false); }

    private final Runnable fullScene = new Runnable() { @Override public void run() { if (shown && glassLast) lookBehind(true); } };

    private android.graphics.Bitmap scene;
    private int slowScenes;

    /** Fetches what lies behind the capsule's corners. Too slow three times: from then on only the wallpaper. */
    private void lookBehind(boolean all) {
        if (all && slowScenes >= 3) return;
        long t0 = SystemClock.elapsedRealtime();
        boolean ok = false;
        try {
            int w = px(W_VOL), h = px(H_VOL);
            if (scene == null || scene.getWidth() != w || scene.getHeight() != h) scene = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(scene);
            c.translate(-(ctx.getResources().getDisplayMetrics().widthPixels - w) / 2, -px(Y_VOL));
            ok = actions.behind(c, all, addedAt);
        } catch (Throwable t) { android.util.Log.w("GlassHome", "volume capsule: " + t); }
        glass.behind(ok ? scene : null);
        long ms = SystemClock.elapsedRealtime() - t0;
        if (all) slowScenes = ms > 120 ? slowScenes + 1 : 0;
        android.util.Log.i("GlassHome", "volume capsule " + (ok ? all ? "over the theme" : "over the wallpaper" : "over another app") + ", " + ms + " ms");
    }

    private static final int FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
    /**
     * Calls count from the top of the screen. The volume must not: the unit's box moves down by the status bar's height
     * in apps that show it (YouTube) and up again where it is hidden (the theme). Without this flag Android moves ours
     * the same way, also while it is up.
     */
    private static final int FROM_SCREEN_TOP = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;

    private boolean attach() {
        if (dead) return false;
        if (added) return true;
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) return false;
        lp = new WindowManager.LayoutParams(1, 1,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                FLAGS, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.windowAnimations = 0;
        lp.setTitle("GlassHome banner");
        place(true, false);
        try {
            wm.addView(root, lp);
            added = true;
            addedAt = SystemClock.elapsedRealtime();
        } catch (Throwable t) {
            android.util.Log.w("GlassHome", "top banner: " + t);
        }
        return added;
    }

    /** Where the window is and whether it can be seen and touched. True if anything changed. */
    private boolean place(boolean vol, boolean visible) {
        int w = px(vol ? W_VOL : W), h = px(vol ? H_VOL : H_CALL), y = vol ? px(Y_VOL) : 0;
        int x = (ctx.getResources().getDisplayMetrics().widthPixels - w) / 2;           // centred over the unit's box
        int fl = (vol ? FLAGS : FLAGS | FROM_SCREEN_TOP) | (visible ? 0 : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        float al = visible ? 1f : 0f;
        if (lp.width == w && lp.height == h && lp.x == x && lp.y == y && lp.flags == fl && lp.alpha == al) return false;
        lp.width = w; lp.height = h; lp.x = x; lp.y = y; lp.flags = fl; lp.alpha = al;
        return true;
    }

    private void put(boolean vol, boolean visible) {
        if (added && place(vol, visible)) try { wm.updateViewLayout(root, lp); } catch (Throwable ignored) {}
    }

    private void show() {
        if (!attach()) return;
        ui.removeCallbacks(rest);
        boolean standing = shown && !hiding, first = !shown;
        hiding = false;
        shown = true;
        if (!standing) {
            root.animate().cancel();
            root.setTranslationY(0);
            root.setAlpha(1f);
        }
        if (first && callUp) {                                     // calls drop in; the volume is simply there
            root.setTranslationY(-px(H_CALL));
            root.animate().translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
        put(!callUp, true);
    }

    private void hide() {
        if (!shown || hiding) return;
        hiding = true;
        android.view.ViewPropertyAnimator out = root.animate();
        if (glassLast) out.alpha(0f).setDuration(120); else out.translationY(-px(H_CALL)).setDuration(220);
        out.withEndAction(new Runnable() {
            @Override public void run() {
                hiding = false;
                shown = false;
                put(glassLast, false);
                ui.postDelayed(rest, 300);
            }
        }).start();
    }

    /** Out of sight: gets the volume capsule ready for the next key press. */
    private final Runnable rest = new Runnable() {
        @Override public void run() {
            if (shown || !attach()) return;
            glassLast = true;
            content(true);
            lookBehind(false);
            put(true, false);
            root.setTranslationY(0);
            root.setAlpha(1f);
        }
    };

    /** Same theme dim/brighten factor as the launcher root, applied once to the whole banner window. */
    void setThemeDim(float f) { root.setThemeDim(f); }

    void destroy() {
        dead = true;                                            // a late volume message must not put the window up again
        callUp = volUp = shown = false;
        ui.removeCallbacksAndMessages(null);
        root.animate().cancel();
        if (added) try { wm.removeView(root); } catch (Throwable ignored) {}
        added = false;
    }

    // ---------------------------------------------------------------- drawing

    private static String initials(String who, String number) {
        if (TextUtils.isEmpty(who)) return "";
        StringBuilder b = new StringBuilder();
        for (String w : who.trim().split("\\s+")) {
            if (w.isEmpty() || !Character.isLetter(w.charAt(0))) continue;
            b.append(Character.toUpperCase(w.charAt(0)));
            if (b.length() == 2) break;
        }
        return b.toString();
    }

    private static android.graphics.drawable.Drawable circle(final int top, final int bottom) {
        return new android.graphics.drawable.Drawable() {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(Canvas c) {
                float w = getBounds().width(), h = getBounds().height();
                p.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
                c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, p);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(android.graphics.ColorFilter f) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }

    /** Round red / green button with the phone receiver (turned down for "end"). */
    private static View button(Context c, final int color, final boolean down) {
        return new View(c) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas cv) {
                float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f;
                p.setColor(color);
                cv.drawCircle(w / 2f, h / 2f, r, p);
                float s = r * 1.05f;
                cv.save();
                cv.rotate(down ? 135 : 0, w / 2f, h / 2f);
                Glyphs.draw(cv, Glyphs.PHONE, (w - s) / 2f, (h - s) / 2f, s, 0xFFFFFFFF);
                cv.restore();
            }
        };
    }

    /** Black, flat on top, round at the bottom, with a faint edge light: the Dynamic Island, grown. */
    private static final class Sheet extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG),
                shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        private int sh = H_CALL - 6;

        void height(int h) { if (h != sh) { sh = h; build(getWidth()); invalidate(); } }

        Sheet(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);           // for the soft shadow (drawn once per show)
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(1.2f);
            edge.setColor(0x2EFFFFFF);
            shadow.setColor(0x66000000);
            shadow.setMaskFilter(new android.graphics.BlurMaskFilter(6, android.graphics.BlurMaskFilter.Blur.NORMAL));
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { build(w); }

        private void build(int w) {
            if (w <= 0) return;
            int SHEET_H = sh;
            path.reset();
            path.moveTo(0, -1);
            path.lineTo(w, -1);
            path.lineTo(w, SHEET_H - R);
            path.arcTo(new RectF(w - 2 * R, SHEET_H - 2 * R, w, SHEET_H), 0, 90);
            path.lineTo(R, SHEET_H);
            path.arcTo(new RectF(0, SHEET_H - 2 * R, 2 * R, SHEET_H), 90, 90);
            path.close();
            fill.setShader(new LinearGradient(0, 0, 0, SHEET_H, 0xFF0A0A0C, 0xFF1C1C21, Shader.TileMode.CLAMP));
        }

        @Override protected void onDraw(Canvas c) {
            c.save();
            c.translate(0, 3);
            c.drawPath(path, shadow);
            c.restore();
            c.drawPath(path, fill);
            c.drawPath(path, edge);
        }
    }

    /** The iOS volume bar: a thick rounded track, filled white, the fill glides to its new level. */
    private static final class VolBar extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Motion.Ease shown = new Motion.Ease(), grow = new Motion.Ease();
        private boolean active;

        VolBar(Context c) {
            super(c);
            track.setColor(0x40FFFFFF);
            fill.setColor(0xFFFFFFFF);
        }

        void setActive(boolean on) {
            if (active == on) return;
            active = on;
            grow.to = on ? 1f : 0f;
            invalidate();
        }

        /** Straight there, for a banner that is only just coming up. */
        void snap(float f) { shown.snap(f); invalidate(); }

        /** Glides there; right behind the finger while it is dragged. */
        void to(float f) { shown.to = f; invalidate(); }

        /** Tahoe's slider: one thin rounded track, the level filled in, ends round. */
        @Override protected void onDraw(Canvas c) {
            boolean more = shown.step(active ? 38f : 14f);
            more |= grow.step(20f);
            if (more) postInvalidateOnAnimation();
            boolean dark = Theme.dark;
            float k = grow.v;
            track.setColor(dark ? Motion.mix(0x3DFFFFFF, 0x66FFFFFF, k) : Motion.mix(0x2E000000, 0x52000000, k));
            fill.setColor(dark ? 0xFFFFFFFF : 0xFF1D1D1F);
            float h = 16 + 6 * k, y = (getHeight() - h) / 2f, w = getWidth();
            r.set(0, y, w, y + h);
            c.drawRoundRect(r, h / 2f, h / 2f, track);
            if (shown.v <= 0.001f) return;
            float end = Math.max(h, w * shown.v);
            r.set(0, y, end, y + h);
            c.drawRoundRect(r, h / 2f, h / 2f, fill);
            if (k > 0f) {                                      // bright thumb + soft halo while dragging
                float cx = Math.min(w - h / 2f, Math.max(h / 2f, end - h / 2f)), cy = getHeight() / 2f, tr = h * (0.5f + 0.32f * k);
                glow.setColor(dark ? 0x40FFFFFF : 0x33000000);
                c.drawCircle(cx, cy, tr * (1f + 0.55f * k), glow);
                glow.setColor(fill.getColor());
                c.drawCircle(cx, cy, tr, glow);
            }
        }
    }

    /**
     * macOS Tahoe's glass: the wallpaper behind, blurred and brightened, a tint, a light along the top edge and a
     * thin rim that is bright above and fades below. Opaque, so the unit's own box never shows through.
     */
    private static final class Glass extends View {
        private float gr = R_VOL;
        private android.graphics.Bitmap scene;
        private boolean drawnDark;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG),
                rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF card = new RectF();
        private final Path clip = new Path();
        private android.graphics.Bitmap blurred, from;
        private int fromX, fromY;

        Glass(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.6f);
        }

        /** The picture around the capsule; null = not to be had, then the card has the unit's own outline. */
        void behind(android.graphics.Bitmap b) {
            scene = b;
            gr = b == null ? R_VOL : H_VOL / 2f;
            invalidate();
        }

        boolean capsule() { return scene != null; }

        void theme() { if (drawnDark != Theme.dark) invalidate(); }

        /** Cuts the part of the wallpaper under the card (screen x, y) and blurs it, once per wallpaper. */
        void backdrop(android.graphics.Bitmap w, int x, int y) {
            if (w == from && x == fromX && y == fromY && blurred != null) return;
            from = w; fromX = x; fromY = y;
            blurred = null;
            if (w != null && !w.isRecycled()) try {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                float sw = dm.widthPixels, sh = dm.heightPixels;
                float k = Math.max(sw / w.getWidth(), sh / w.getHeight());          // the wallpaper fills the screen
                float ox = (w.getWidth() * k - sw) / 2f, oy = (w.getHeight() * k - sh) / 2f;
                int bw = W_VOL / 10, bh = Math.max(1, H_VOL / 10);
                android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(small);
                float cardH = H_VOL * Fit.scale;
                c.scale(bw / (W_VOL * Fit.scale), bh / Math.max(1f, cardH));
                c.translate(-x - ox, -y - oy);
                c.scale(k, k);
                Paint fp = new Paint(Paint.FILTER_BITMAP_FLAG);
                if (android.os.Build.VERSION.SDK_INT >= 26 && w.getConfig() == android.graphics.Bitmap.Config.HARDWARE)
                    w = w.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                c.drawBitmap(w, 0, 0, fp);
                // twice down and up again: a wide, soft blur for almost nothing
                android.graphics.Bitmap s2 = android.graphics.Bitmap.createScaledBitmap(small, Math.max(2, bw / 3), Math.max(2, bh / 3), true);
                blurred = android.graphics.Bitmap.createScaledBitmap(s2, bw, bh, true);
                s2.recycle();
                small.recycle();
                android.util.Log.i("GlassHome", "glass backdrop " + w.getWidth() + "x" + w.getHeight() + " " + w.getConfig()
                        + " alpha@centre " + Integer.toHexString(blurred.getPixel(bw / 2, bh / 2)));
            } catch (Throwable t) { blurred = null; android.util.Log.w("GlassHome", "glass backdrop: " + t); }
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            boolean dark = drawnDark = Theme.dark;
            float top = 0;
            card.set(0, 0, w, h);                       // no shadow: nothing outside the unit's own outline
            p.setShader(null);
            p.setColor(0xFF000000);                     // a bitmap takes the paint's alpha: it must be full
            if (scene != null) c.drawBitmap(scene, null, card, p);
            clip.reset();
            clip.addRoundRect(card, gr, gr, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            p.setColor(dark ? 0xFF2A2A30 : 0xFFC9CCD3);                  // solid base: nothing ever shows through
            c.drawRect(card, p);
            if (blurred != null) {
                p.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{   // a little brighter, more colour
                        1.25f, 0, 0, 0, 14,   0, 1.25f, 0, 0, 14,   0, 0, 1.25f, 0, 14,   0, 0, 0, 1, 0}));
                c.drawBitmap(blurred, null, card, p);
                p.setColorFilter(null);
            } else {
                p.setColor(dark ? 0xFF2A2A30 : 0xFFD8DAE0);
                c.drawRect(card, p);
            }
            p.setShader(null);
            p.setColor(dark ? 0x8C16161A : 0x99F4F5F8);                  // the frosted tint
            c.drawRect(card, p);
            float cardH = h - top;
            p.setShader(new LinearGradient(0, top, 0, top + cardH * 0.55f, dark ? 0x33FFFFFF : 0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(card, p);                                            // light from above
            p.setShader(null);
            c.restore();
            card.inset(0.8f, 0.8f);
            rim.setShader(new LinearGradient(0, top, 0, h, dark ? 0x80FFFFFF : 0xE6FFFFFF, dark ? 0x14FFFFFF : 0x40FFFFFF, Shader.TileMode.CLAMP));
            c.drawRoundRect(card, gr - 1, gr - 1, rim);
        }
    }

    /** The speaker: its sound waves come and go with the level (none, 1, 2, 3), a slash at zero - as on the Mac. */
    private static final class Speaker extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path body = new Path();
        private final float[] waves = new float[3];     // shown amount of each wave, animated
        private float level = -1;
        private ValueAnimator anim;

        Speaker(Context c) { super(c); p.setStrokeCap(Paint.Cap.ROUND); }

        void level(float f) {
            if (f == level) return;
            level = f;
            final float[] from = waves.clone();
            final float[] to = new float[3];
            int n = f <= 0f ? 0 : f < 0.34f ? 1 : f < 0.67f ? 2 : 3;
            for (int i = 0; i < 3; i++) to[i] = i < n ? 1f : 0f;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(180);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    float t = (float) a.getAnimatedValue();
                    for (int i = 0; i < 3; i++) waves[i] = from[i] + (to[i] - from[i]) * t;
                    invalidate();
                }
            });
            anim.start();
        }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()), ox = (getWidth() - s) / 2f, oy = (getHeight() - s) / 2f;
            int col = Theme.dark ? 0xFFFFFFFF : 0xFF1D1D1F;
            p.setColor(col);
            p.setStyle(Paint.Style.FILL);
            float cy = oy + s / 2f, x0 = ox + s * 0.06f;
            body.reset();                                   // box + cone, rounded like SF Symbols' speaker.fill
            body.addRoundRect(new RectF(x0, cy - s * 0.12f, x0 + s * 0.16f, cy + s * 0.12f), s * 0.03f, s * 0.03f, Path.Direction.CW);
            body.moveTo(x0 + s * 0.13f, cy - s * 0.12f);
            body.lineTo(x0 + s * 0.33f, cy - s * 0.29f);
            body.quadTo(x0 + s * 0.37f, cy - s * 0.31f, x0 + s * 0.37f, cy - s * 0.26f);
            body.lineTo(x0 + s * 0.37f, cy + s * 0.26f);
            body.quadTo(x0 + s * 0.37f, cy + s * 0.31f, x0 + s * 0.33f, cy + s * 0.29f);
            body.lineTo(x0 + s * 0.13f, cy + s * 0.12f);
            body.close();
            c.drawPath(body, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s * 0.065f);
            float cx = x0 + s * 0.30f;
            for (int i = 0; i < 3; i++) {
                if (waves[i] <= 0.01f) continue;
                float r = s * (0.17f + 0.15f * i);
                p.setAlpha(Math.round(255 * waves[i]));
                c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -42, 84, false, p);
            }
            p.setAlpha(255);
            if (level == 0f) {                               // muted: a slash across
                p.setStrokeWidth(s * 0.06f);
                c.drawLine(ox + s * 0.10f, oy + s * 0.18f, ox + s * 0.80f, oy + s * 0.84f, p);
            }
        }
    }
}
