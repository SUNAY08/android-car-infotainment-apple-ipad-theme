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
 * The unit's own Bluetooth app shows its volume box and its call bar in the same place (800 x 90 at the top
 * middle; volume 721 x 158). This banner matches that footprint and sits above it, so the unit's box is never
 * seen. Calls drop in like the Dynamic Island: black, flat against the top edge, round at the bottom. Volume
 * uses a Tahoe glass card a little lower inside a square cover plate so the TW panel cannot leak through the
 * rounded corners.
 */
final class TopBanner {
    interface Actions { void answer(); void hangUp(); void openPhone(); void volume(float f); void volumeDone(); }

    /**
     * Sizes measured on the car: the Bluetooth app's call bar is 800 x 90 at x 240..1040, the unit's volume box
     * (com.tw.service) is 721 x 158 at x 279..1000. The banner matches that footprint so it hides the unit's own
     * without taking extra screen.
     */
    static final int W = 808, H_CALL = 100;
    /**
     * Volume: macOS Tahoe glass over the unit's box (721 x 158 on screen). The window stays pinned to y = 0 and
     * a little taller than that box so the TW panel never peeks out; the glass card itself sits {@link #VOL_DROP}
     * down inside it (rounded corners no longer cut holes over the unit's square top edge).
     */
    static final int W_VOL = 721, H_NATIVE = 158, VOL_DROP = 10, H_VOL = H_NATIVE + VOL_DROP + 4;
    private static final int R = 20;
    private int sheetH = H_CALL - 6;

    /** A size in banner pixels (1280 x 720 screen) on this screen. */
    private static int px(int v) { return Math.round(v * Fit.scale); }

    private final Context ctx;
    private final WindowManager wm;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Actions actions;
    private final FrameLayout root, body;
    private final Sheet sheet;
    private final LinearLayout callRow, volRow;
    private final TextView avatar, name, sub;
    private final Speaker volIcon;
    private final Glass glass;
    private final View decline, accept;
    private final VolBar volBar;
    private WindowManager.LayoutParams lp;
    private boolean added, callUp, volUp;
    private int callState = -1;
    private long activeSince;

    TopBanner(Context c, Actions a) {
        ctx = c;
        actions = a;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        root = new FrameLayout(c);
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
        body.addView(callRow, new FrameLayout.LayoutParams(W, H_CALL - 6));

        // ---- volume: glass card (the card is drawn by Glass, the row sits in its visible part)
        glass = new Glass(c);
        body.addView(glass, new FrameLayout.LayoutParams(W_VOL, H_VOL));
        volRow = new LinearLayout(c);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        // Same drop as the glass face so the icon and slider stay centred in the visible card.
        volRow.setPadding(36, VOL_DROP, 40, 8);
        volIcon = new Speaker(c);
        volRow.addView(volIcon, new LinearLayout.LayoutParams(56, 56));
        volBar = new VolBar(c);
        volBar.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                float f = Math.max(0f, Math.min(1f, e.getX() / Math.max(1, v.getWidth())));
                if (a == android.view.MotionEvent.ACTION_DOWN || a == android.view.MotionEvent.ACTION_MOVE) {
                    dragging = true;
                    volBar.snap(f);
                    volIcon.level(f);
                    actions.volume(f);
                    ui.removeCallbacks(volGone);
                } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                    dragging = false;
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

    /** The wallpaper on screen: the glass shows it, blurred, as if you were looking through it. */
    void wallpaper(android.graphics.Bitmap b) { wall = b; }

    private int volMax = 40;
    private boolean dragging;
    /** The unit's own volume box stays about 3 s after the last change: ours stays a bit longer, on top of it. */
    private static final long HOLD = 5200;

    /** The unit's volume changed: show it for a moment. Calls win: their banner stays. */
    void volume(int value, int max) {
        if (max > 0) volMax = max;
        float f = Math.max(0f, Math.min(1f, value / (float) volMax));
        if (!dragging) { volBar.to(f); volIcon.level(f); }
        volUp = true;
        ui.removeCallbacks(volGone);
        if (!dragging) ui.postDelayed(volGone, HOLD);
        refresh();
    }

    private final Runnable volGone = new Runnable() { @Override public void run() { volUp = false; refresh(); } };

    // ---------------------------------------------------------------- window

    private void refresh() {
        boolean want = callUp || volUp;
        boolean vol = !callUp && volUp;
        callRow.setVisibility(callUp ? View.VISIBLE : View.GONE);
        sheet.setVisibility(callUp ? View.VISIBLE : View.GONE);
        volRow.setVisibility(vol ? View.VISIBLE : View.GONE);
        glass.setVisibility(vol ? View.VISIBLE : View.GONE);
        if (want) {
            int h = px(callUp ? H_CALL : H_VOL), w = px(callUp ? W : W_VOL), y = 0;
            if (vol) glass.backdrop(wall, (ctx.getResources().getDisplayMetrics().widthPixels - w) / 2, y);
            if (added && lp != null && (lp.height != h || lp.width != w || lp.y != y)) {
                lp.height = h;
                lp.width = w;
                lp.y = y;
                lp.x = (ctx.getResources().getDisplayMetrics().widthPixels - w) / 2;
                try { wm.updateViewLayout(root, lp); } catch (Throwable ignored) {}
            }
            show();
        } else hide();
    }

    private void show() {
        if (added) return;
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) return;
        lp = new WindowManager.LayoutParams(px(callUp ? W : W_VOL), px(callUp ? H_CALL : H_VOL),
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        int sw = ctx.getResources().getDisplayMetrics().widthPixels;
        lp.x = (sw - lp.width) / 2;                            // centred over the unit's box
        lp.y = 0;                                              // flush with the top: covers the TW box from y = 0
        lp.windowAnimations = 0;
        try {
            wm.addView(root, lp);
            added = true;
            root.setTranslationY(-lp.height);
            root.setAlpha(1f);
            root.animate().translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        } catch (Throwable t) {
            android.util.Log.w("GlassHome", "top banner: " + t);
        }
    }

    private void hide() {
        if (!added) return;
        root.animate().translationY(-(lp == null ? px(H_VOL) : lp.height)).setDuration(220).withEndAction(new Runnable() {
            @Override public void run() {
                if (callUp || volUp) { root.setTranslationY(0); return; }       // came back meanwhile
                try { wm.removeView(root); } catch (Throwable ignored) {}
                added = false;
            }
        }).start();
    }

    void destroy() {
        callUp = volUp = false;
        ui.removeCallbacksAndMessages(null);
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
        private float level, shown;
        private ValueAnimator anim;

        VolBar(Context c) {
            super(c);
            track.setColor(0x40FFFFFF);
            fill.setColor(0xFFFFFFFF);
        }

        void snap(float f) {
            if (anim != null) anim.cancel();
            level = shown = f;
            invalidate();
        }

        void to(float f) {
            level = f;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(shown, f);
            anim.setDuration(160);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) { shown = (float) a.getAnimatedValue(); invalidate(); }
            });
            anim.start();
        }

        /** Tahoe's slider: one thin rounded track, the level filled in, ends round. */
        @Override protected void onDraw(Canvas c) {
            boolean dark = Theme.dark;
            track.setColor(dark ? 0x3DFFFFFF : 0x2E000000);
            fill.setColor(dark ? 0xFFFFFFFF : 0xFF1D1D1F);
            float h = 14, y = (getHeight() - h) / 2f, w = getWidth();
            r.set(0, y, w, y + h);
            c.drawRoundRect(r, h / 2f, h / 2f, track);
            if (shown <= 0.001f) return;
            r.set(0, y, Math.max(h, w * shown), y + h);
            c.drawRoundRect(r, h / 2f, h / 2f, fill);
        }
    }

    /**
     * macOS Tahoe's glass: the wallpaper behind, blurred and brightened, a tint, a light along the top edge and a
     * thin rim that is bright above and fades below. Opaque, so the unit's own box never shows through.
     */
    private static final class Glass extends View {
        private static final float GR = 28;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG),
                rim = new Paint(Paint.ANTI_ALIAS_FLAG), shadow = new Paint(Paint.ANTI_ALIAS_FLAG),
                plate = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF card = new RectF();
        private final Path clip = new Path();
        private android.graphics.Bitmap blurred, from;
        private int fromX, fromY;
        private boolean darkFor;

        Glass(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.6f);
            shadow.setColor(0x55000000);
            shadow.setMaskFilter(new android.graphics.BlurMaskFilter(7, android.graphics.BlurMaskFilter.Blur.NORMAL));
        }

        /** Cuts the part of the wallpaper under the card (screen x, y) and blurs it, once per wallpaper. */
        void backdrop(android.graphics.Bitmap w, int x, int y) {
            if (w == from && x == fromX && y == fromY && blurred != null && darkFor == Theme.dark) return;
            from = w; fromX = x; fromY = y; darkFor = Theme.dark;
            blurred = null;
            if (w != null && !w.isRecycled()) try {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                float sw = dm.widthPixels, sh = dm.heightPixels;
                float k = Math.max(sw / w.getWidth(), sh / w.getHeight());          // the wallpaper fills the screen
                float ox = (w.getWidth() * k - sw) / 2f, oy = (w.getHeight() * k - sh) / 2f;
                int bw = W_VOL / 10, bh = Math.max(1, (H_VOL - VOL_DROP) / 10);
                android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(small);
                float cardH = (H_VOL - VOL_DROP) * Fit.scale;
                c.scale(bw / (W_VOL * Fit.scale), bh / Math.max(1f, cardH));
                c.translate(-x - ox, -(y + VOL_DROP * Fit.scale) - oy);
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
            boolean dark = Theme.dark;
            // Square plate over the TW volume box (y = 0 .. H_NATIVE). Rounded glass alone left its corner
            // cut-outs and a short bottom edge open, so the unit's icons/border showed through.
            plate.setColor(dark ? 0xFF2A2A30 : 0xFFC9CCD3);
            c.drawRect(0, 0, w, Math.min(h, H_NATIVE), plate);

            float top = Math.min(h, VOL_DROP);
            card.set(0, top, w, h);
            c.save();
            c.translate(0, 4);
            c.drawRoundRect(card, GR, GR, shadow);
            c.restore();
            clip.reset();
            clip.addRoundRect(card, GR, GR, Path.Direction.CW);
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
            c.drawRoundRect(card, GR - 1, GR - 1, rim);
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
