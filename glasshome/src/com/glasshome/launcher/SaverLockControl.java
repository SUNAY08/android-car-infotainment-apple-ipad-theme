package com.glasshome.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Glass lock control for the running Screen Saver, top-right.
 *   - unlocked: a compact glass "Lock" pill; a clean tap locks the screensaver.
 *   - just locked: it becomes a minimal round badge with the padlock closing and a soft ring pulse,
 *     stays for about 4.5 seconds, then fades and scales away so the face is completely clean.
 *   - locked and clean: tapping anywhere (or trying to swipe away) reveals a subtle glass hint with the
 *     lock icon, "Screensaver Locked", an animated arrow pointing at the lock, and a pulsing, glowing
 *     lock button. Only a clean tap on that lock button unlocks, with the shackle opening and a ring fade.
 *   - swipes never unlock and never change the face; unlocking keeps the face that is on screen.
 */
final class SaverLockControl extends View {
    interface Listener { void onLockChanged(boolean locked); }

    private static final int ACCENT = 0xFF5AB0FF;         // light of the app's blue, easy to read on dark glass
    private static final int MODE_UNLOCKED = 0, MODE_BADGE = 1, MODE_HINT = 2, MODE_UNLOCKING = 3;

    private final Listener listener;
    private boolean locked;
    private int mode;
    private int unlockFrom = MODE_BADGE;
    private boolean hidden;                               // locked chrome faded away; face is clean
    private float lockT;                                  // 0 = open shackle, 1 = closed (animated)
    private float presence = 1f;                          // 0..1 chrome presence (fade / scale)
    private float pressK;                                 // 0..1 pressed squeeze

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shackle = new Path(), arrowPath = new Path(), clip = new Path();

    private final float margin, padH, gap, iconSize, radius;
    private final float hUnlocked, hHint, lockD, badgeD, arrowW, wUnlocked, wHint, slop;
    private final RectF pill = new RectF(), btn = new RectF(), tmp = new RectF();

    private ValueAnimator animLock, animPresence, animPress;
    private long pulseAt = -1, ringAt = -1;
    private int ringColor = ACCENT;
    private boolean pressed, dragging;
    private float downX, downY;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable badgeTimeout = new Runnable() {
        @Override public void run() {
            if (!locked || hidden || mode != MODE_BADGE) return;
            hideChrome();
        }
    };
    private final Runnable hintTimeout = new Runnable() {
        @Override public void run() {
            if (!locked || hidden || mode != MODE_HINT) return;
            hideChrome();
        }
    };
    private final Runnable unlockDone = new Runnable() {
        @Override public void run() {
            if (locked || mode != MODE_UNLOCKING) return;
            if (animLock != null) { animLock.cancel(); animLock = null; }
            lockT = 0f;
            mode = MODE_UNLOCKED;
            unlockFrom = MODE_UNLOCKED;
            presence = 0.56f;
            animatePresence(1f, 270, new OvershootInterpolator(1.35f), null);
            pulseAt = SystemClock.uptimeMillis();
            ringAt = pulseAt;
            ringColor = ACCENT;
            updateDescription();
            invalidate();
        }
    };

    SaverLockControl(Context c, boolean locked, Listener l) {
        super(c);
        listener = l;
        this.locked = locked;
        mode = locked ? MODE_BADGE : MODE_UNLOCKED;
        lockT = locked ? 1f : 0f;
        presence = 1f;

        margin = Ui.dp(5f);
        padH = Ui.dp(14f);
        gap = Ui.dp(9f);
        iconSize = Ui.dp(17f);
        radius = Ui.dp(24f);
        hUnlocked = Ui.dp(42f);
        hHint = Ui.dp(60f);
        lockD = Ui.dp(42f);
        badgeD = Ui.dp(50f);
        arrowW = Ui.dp(22f);
        slop = Ui.dp(8f);

        iconStroke.setStyle(Paint.Style.STROKE);
        iconStroke.setStrokeCap(Paint.Cap.ROUND);
        iconStroke.setStrokeJoin(Paint.Join.ROUND);
        rim.setStyle(Paint.Style.STROKE);
        glow.setStyle(Paint.Style.STROKE);
        arrow.setStyle(Paint.Style.STROKE);
        arrow.setStrokeCap(Paint.Cap.ROUND);
        arrow.setStrokeJoin(Paint.Join.ROUND);

        title.setTypeface(Ui.SEMI);
        title.setTextSize(Ui.sp(15f));
        title.setColor(0xFFFFFFFF);
        sub.setTypeface(Ui.REG);
        sub.setTextSize(Ui.sp(11.5f));

        Paint open = new Paint(Paint.ANTI_ALIAS_FLAG);
        open.setTypeface(Ui.MED);
        open.setTextSize(Ui.sp(15f));
        wUnlocked = padH * 2 + iconSize + gap + open.measureText("Lock");
        float textW = Math.max(title.measureText("Screensaver Locked"), sub.measureText("Tap the lock to unlock"));
        wHint = padH * 2 + textW + Ui.dp(8f) + arrowW + Ui.dp(8f) + lockD;

        setClickable(true);
        setFocusable(true);
        updateDescription();
    }

    boolean isLocked() { return locked; }

    private void updateDescription() {
        setContentDescription(locked ? "Screensaver locked. Tap the lock to unlock." : "Lock screensaver");
    }

    /** A clean tap on the active lock target: locks when unlocked, unlocks when locked. */
    @Override public boolean performClick() {
        super.performClick();
        if (!locked && mode == MODE_UNLOCKED) lock();
        else if (locked && (mode == MODE_BADGE || mode == MODE_HINT)) unlock();
        return true;
    }

    private void lock() {
        if (locked) return;
        locked = true;
        mode = MODE_BADGE;
        unlockFrom = MODE_BADGE;
        hidden = false;
        setVisibility(VISIBLE);
        removeCallbacks(hintTimeout);
        removeCallbacks(unlockDone);
        animateLockT(1f, 320, new DecelerateInterpolator(1.6f));
        presence = 0.72f;
        animatePresence(1f, 300, new OvershootInterpolator(1.3f), null);
        long now = SystemClock.uptimeMillis();
        ringAt = now;
        ringColor = ACCENT;
        pulseAt = now;
        scheduleBadgeHide();
        updateDescription();
        if (listener != null) listener.onLockChanged(true);
        invalidate();
    }

    private void unlock() {
        if (!locked || mode == MODE_UNLOCKING) return;
        unlockFrom = mode == MODE_HINT ? MODE_HINT : MODE_BADGE;
        locked = false;
        mode = MODE_UNLOCKING;
        hidden = false;
        removeCallbacks(badgeTimeout);
        removeCallbacks(hintTimeout);
        removeCallbacks(unlockDone);
        long now = SystemClock.uptimeMillis();
        ringAt = now;
        ringColor = 0xFFFFFFFF;
        pulseAt = now;
        animateLockT(0f, 300, new DecelerateInterpolator(1.5f));       // shackle swings open
        animatePresence(0.42f, 200, new DecelerateInterpolator(1.4f), null);
        handler.postDelayed(unlockDone, 280);
        updateDescription();
        if (listener != null) listener.onLockChanged(false);
        invalidate();
    }

    /** Shows the locked hint (or keeps it up with a fresh pulse). Called on any tap while locked, or a blocked swipe. */
    void reveal() {
        if (mode == MODE_UNLOCKING) return;
        if (!locked) { pulseVisual(); return; }
        if (mode == MODE_HINT && !hidden) {
            pulseVisual();
            scheduleHintHide();
            return;
        }
        removeCallbacks(badgeTimeout);
        removeCallbacks(hintTimeout);
        boolean wasHidden = hidden;
        hidden = false;
        mode = MODE_HINT;
        setVisibility(VISIBLE);
        long now = SystemClock.uptimeMillis();
        pulseAt = now;
        ringAt = now;
        ringColor = ACCENT;
        if (wasHidden) presence = 0f;
        else if (presence > 0.92f) presence = 0.86f;
        animatePresence(1f, wasHidden ? 250 : 190, wasHidden ? new OvershootInterpolator(1.2f) : new DecelerateInterpolator(1.5f), null);
        lockT = 1f;
        scheduleHintHide();
        updateDescription();
        invalidate();
    }

    /** Kept for callers that nudge the lock: wakes the hint if it had faded away, otherwise pulses it. */
    void pulse() {
        if (locked && (hidden || mode == MODE_BADGE)) { reveal(); return; }
        pulseVisual();
        if (locked && mode == MODE_HINT && !hidden) scheduleHintHide();
    }

    private void pulseVisual() {
        pulseAt = SystemClock.uptimeMillis();
        ringAt = pulseAt;
        ringColor = ACCENT;
        invalidate();
    }

    private void scheduleBadgeHide() {
        handler.removeCallbacks(badgeTimeout);
        handler.postDelayed(badgeTimeout, 4500);                      // minimal badge lingers ~4.5 s, then face is clean
    }

    private void scheduleHintHide() {
        handler.removeCallbacks(hintTimeout);
        handler.postDelayed(hintTimeout, 4500);
    }

    private void hideChrome() {
        handler.removeCallbacks(badgeTimeout);
        handler.removeCallbacks(hintTimeout);
        if (hidden || mode == MODE_UNLOCKING) return;
        animatePresence(0f, 280, new DecelerateInterpolator(1.5f), new Runnable() {
            @Override public void run() {
                if (locked && mode != MODE_UNLOCKING && presence <= 0.02f) {
                    hidden = true;
                    setVisibility(INVISIBLE);
                    invalidate();
                }
            }
        });
    }

    private void animateLockT(float target, long dur, Interpolator interp) {
        if (animLock != null) animLock.cancel();
        animLock = ValueAnimator.ofFloat(lockT, target);
        animLock.setDuration(dur);
        animLock.setInterpolator(interp);
        animLock.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                lockT = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        animLock.start();
    }

    private void animatePresence(float target, long dur, Interpolator interp, final Runnable end) {
        if (animPresence != null) animPresence.cancel();
        ValueAnimator a = ValueAnimator.ofFloat(presence, target);
        a.setDuration(dur);
        a.setInterpolator(interp);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator v) {
                presence = (Float) v.getAnimatedValue();
                invalidate();
            }
        });
        if (end != null) a.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;
            @Override public void onAnimationCancel(Animator x) { canceled = true; }
            @Override public void onAnimationEnd(Animator x) { if (!canceled) end.run(); }
        });
        animPresence = a;
        a.start();
    }

    private void animatePress(final boolean down) {
        if (animPress != null) animPress.cancel();
        animPress = ValueAnimator.ofFloat(pressK, down ? 1f : 0f);
        animPress.setDuration(down ? 70 : 250);
        animPress.setInterpolator(down ? new DecelerateInterpolator(1.6f) : new OvershootInterpolator(1.15f));
        animPress.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                pressK = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        animPress.start();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (locked && mode == MODE_BADGE && !hidden) scheduleBadgeHide();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacks(badgeTimeout);
        handler.removeCallbacks(hintTimeout);
        handler.removeCallbacks(unlockDone);
        if (animLock != null) { animLock.cancel(); animLock = null; }
        if (animPresence != null) { animPresence.cancel(); animPresence = null; }
        if (animPress != null) { animPress.cancel(); animPress = null; }
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(Math.round(margin * 2 + wHint), Math.round(margin * 2 + hHint));
    }

    private void unlockedRect(RectF out) {
        float cy = getHeight() / 2f, right = getWidth() - margin;
        out.set(right - wUnlocked, cy - hUnlocked / 2f, right, cy + hUnlocked / 2f);
    }
    private void badgeRect(RectF out) {
        float cy = getHeight() / 2f, right = getWidth() - margin;
        out.set(right - badgeD, cy - badgeD / 2f, right, cy + badgeD / 2f);
    }
    private void hintRect(RectF out) {
        float cy = getHeight() / 2f;
        out.set(margin, cy - hHint / 2f, getWidth() - margin, cy + hHint / 2f);
    }
    private void lockButtonRect(RectF out) {
        hintRect(pill);
        float cx = pill.right - padH - lockD / 2f, cy = getHeight() / 2f;
        out.set(cx - lockD / 2f, cy - lockD / 2f, cx + lockD / 2f, cy + lockD / 2f);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            if (mode == MODE_UNLOCKING) return true;            // swallow the unlocking animation's own taps
            if (hidden) return false;
            float x = e.getX(), y = e.getY();
            boolean hit = false;
            if (mode == MODE_UNLOCKED) {
                unlockedRect(tmp); tmp.inset(-Ui.dp(2f), -Ui.dp(2f)); hit = tmp.contains(x, y);
            } else if (mode == MODE_BADGE) {
                badgeRect(tmp); tmp.inset(-Ui.dp(4f), -Ui.dp(4f)); hit = tmp.contains(x, y);
            } else {                                            // locked hint: only the lock button is tappable
                lockButtonRect(tmp); tmp.inset(-Ui.dp(6f), -Ui.dp(6f)); hit = tmp.contains(x, y);
            }
            if (!hit) return false;                             // elsewhere: let the screen saver handle the touch
            downX = x; downY = y;
            pressed = true;
            dragging = false;
            animatePress(true);
            return true;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            if (!pressed && !dragging) return true;
            if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) {
                dragging = true;
                if (pressed) { pressed = false; animatePress(false); }
            }
            return true;
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            if (!pressed && !dragging) return true;
            boolean clean = pressed && !dragging && a == MotionEvent.ACTION_UP;
            pressed = false;
            dragging = false;
            animatePress(false);
            if (clean) {
                if (mode == MODE_UNLOCKED) {
                    performClick();
                } else if (locked && (mode == MODE_BADGE || mode == MODE_HINT)) {
                    boolean onTarget;
                    if (mode == MODE_BADGE) {
                        badgeRect(tmp); tmp.inset(-Ui.dp(4f), -Ui.dp(4f)); onTarget = tmp.contains(e.getX(), e.getY());
                    } else {
                        lockButtonRect(tmp); tmp.inset(-Ui.dp(6f), -Ui.dp(6f)); onTarget = tmp.contains(e.getX(), e.getY());
                    }
                    if (onTarget) unlock();
                }
            }
            return true;
        }
        return true;
    }

    private static float clamp(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    private static int mixColor(int a, int b, float t) {
        int aa = Math.round(mix((a >>> 24) & 255, (b >>> 24) & 255, t));
        int rr = Math.round(mix((a >> 16) & 255, (b >> 16) & 255, t));
        int gg = Math.round(mix((a >> 8) & 255, (b >> 8) & 255, t));
        int bb = Math.round(mix(a & 255, b & 255, t));
        return (aa << 24) | (rr << 16) | (gg << 8) | bb;
    }
    /** Same colour with its alpha multiplied by f (0..1). */
    private static int alpha(int color, float f) {
        int a = Math.round(((color >>> 24) & 255) * clamp(f));
        return (a << 24) | (color & 0x00FFFFFF);
    }
    private static int lerpColor(int a, int b, float t) { return mixColor(a, b, clamp(t)); }

    @Override protected void onDraw(Canvas c) {
        if (hidden || getWidth() <= 0 || getHeight() <= 0) return;
        long now = SystemClock.uptimeMillis();
        int drawMode = mode == MODE_UNLOCKING ? unlockFrom : mode;
        float ga = clamp(presence);
        if (ga <= 0.002f) return;

        // tap / blocked-attempt bump
        float bump = 0f;
        if (pulseAt >= 0) {
            float k = (now - pulseAt) / 360f;
            if (k >= 1f) pulseAt = -1;
            else { float p = 1f - k; bump = 0.048f * p * (float) Math.sin(p * Math.PI * 0.5f + 0.35f); }
        }

        float cx, cy;
        if (drawMode == MODE_UNLOCKED) { unlockedRect(pill); cx = pill.centerX(); cy = pill.centerY(); }
        else if (drawMode == MODE_BADGE) { badgeRect(pill); cx = pill.centerX(); cy = pill.centerY(); }
        else { hintRect(pill); cx = pill.centerX(); cy = pill.centerY(); }

        float sc = (0.80f + 0.20f * presence) * (1f + bump);
        c.save();
        c.scale(sc, sc, cx, cy);
        drawRing(c, drawMode, now, ga);
        if (drawMode == MODE_UNLOCKED) drawUnlocked(c, now, ga);
        else if (drawMode == MODE_BADGE) drawBadge(c, now, ga);
        else drawHint(c, now, ga);
        c.restore();

        boolean ringActive = ringAt >= 0 && now - ringAt < 600;
        if (ringActive) { if (now - ringAt >= 600) ringAt = -1; }
        if (pulseAt >= 0 || ringActive) postInvalidateOnAnimation();
        else if (drawMode != MODE_UNLOCKED) postInvalidateDelayed(50);     // breathing glow on badge / hint
        else if (mode == MODE_UNLOCKING) postInvalidateOnAnimation();
    }

    /** Expanding soft ring around the lock: the "locking / unlocking" pulse. */
    private void drawRing(Canvas c, int drawMode, long now, float ga) {
        if (ringAt < 0) return;
        float k = (now - ringAt) / 560f;
        if (k >= 1f) return;
        float cx, cy, baseR;
        if (drawMode == MODE_UNLOCKED) { unlockedRect(pill); cx = pill.centerX(); cy = pill.centerY(); baseR = pill.height() * 0.5f; }
        else if (drawMode == MODE_BADGE) { badgeRect(pill); cx = pill.centerX(); cy = pill.centerY(); baseR = pill.width() * 0.5f; }
        else { lockButtonRect(tmp); cx = tmp.centerX(); cy = tmp.centerY(); baseR = tmp.width() * 0.5f; }
        float e = 1f - (1f - k) * (1f - k);
        float r = baseR + Ui.dp(22f) * e;
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeWidth(Ui.dp(2.4f) * (1f - 0.45f * k));
        glow.setColor(alpha(ringColor, (1f - k) * 0.62f * ga));
        c.drawCircle(cx, cy, r, glow);
    }

    private void drawUnlocked(Canvas c, long now, float ga) {
        unlockedRect(pill);
        float rad = Math.min(pill.height() / 2f, radius);
        float ps = 1f - 0.09f * pressK;
        c.save();
        c.scale(ps, ps, pill.centerX(), pill.centerY());
        fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                alpha(0xE61E1E22, ga), alpha(0xCC0A0A0C, ga), Shader.TileMode.CLAMP));
        c.drawRoundRect(pill, rad, rad, fill);
        fill.setShader(null);
        sheen.setShader(new LinearGradient(0, pill.top, 0, pill.top + pill.height() * 0.52f,
                alpha(0x24FFFFFF, ga), 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(pill, rad, rad, sheen);
        sheen.setShader(null);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, Ui.dp(1.1f)));
        rim.setColor(alpha(0x47FFFFFF, ga));
        tmp.set(pill);
        tmp.inset(rim.getStrokeWidth() / 2f, rim.getStrokeWidth() / 2f);
        float rr = Math.max(0, rad - rim.getStrokeWidth() / 2f);
        c.drawRoundRect(tmp, rr, rr, rim);

        float cy = pill.centerY();
        float ix = pill.left + padH, iy = cy - iconSize / 2f;
        drawLock(c, ix, iy, iconSize, lockT, alpha(0xE6FFFFFF, ga));
        title.setTypeface(Ui.MED);
        title.setTextSize(Ui.sp(15f));
        title.setTextAlign(Paint.Align.LEFT);
        title.setColor(alpha(0xFFFFFFFF, 0.96f * ga));
        Paint.FontMetrics fm = title.getFontMetrics();
        c.drawText("Lock", ix + iconSize + gap, cy - (fm.ascent + fm.descent) / 2f, title);
        if (pressK > 0.01f) {
            fill.setColor(alpha(0xFFFFFFFF, 0.12f * pressK * ga));
            c.drawRoundRect(pill, rad, rad, fill);
        }
        c.restore();
    }

    private void drawBadge(Canvas c, long now, float ga) {
        badgeRect(pill);
        float rad = pill.width() / 2f;
        float cx = pill.centerX(), cy = pill.centerY();
        float ps = 1f - 0.09f * pressK;
        c.save();
        c.scale(ps, ps, cx, cy);
        float wave = 0.5f + 0.5f * (float) Math.sin(now / 1500.0 * Math.PI * 2.0);
        fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                alpha(0xEB15202E, ga), alpha(0xE00A0F17, ga), Shader.TileMode.CLAMP));
        c.drawRoundRect(pill, rad, rad, fill);
        fill.setShader(null);
        sheen.setShader(new LinearGradient(0, pill.top, 0, pill.top + pill.height() * 0.52f,
                alpha(0x24FFFFFF, ga), 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(pill, rad, rad, sheen);
        sheen.setShader(null);
        // breathing blue glow inside the rim
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeWidth(Ui.dp(4.2f));
        glow.setColor(alpha(ACCENT, (0.14f + 0.13f * wave) * ga));
        c.drawCircle(cx, cy, Math.max(1f, rad - Ui.dp(2.4f)), glow);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, Ui.dp(1.2f)));
        rim.setColor(alpha(lerpColor(0x55FFFFFF, ACCENT, 0.55f + 0.30f * wave), ga));
        c.drawCircle(cx, cy, Math.max(1f, rad - rim.getStrokeWidth() / 2f), rim);

        // the minimal padlock: no text, just the closing shackle
        float is = Ui.dp(24f);
        drawLock(c, cx - is / 2f, cy - is / 2f, is, lockT, alpha(ACCENT, ga));
        if (pressK > 0.01f) {
            fill.setColor(alpha(0xFFFFFFFF, 0.14f * pressK * ga));
            c.drawCircle(cx, cy, rad, fill);
        }
        c.restore();
    }

    private void drawHint(Canvas c, long now, float ga) {
        hintRect(pill);
        float rad = Math.min(pill.height() / 2f, Ui.dp(30f));
        fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                alpha(0xEE182636, ga), alpha(0xE00A0F17, ga), Shader.TileMode.CLAMP));
        c.drawRoundRect(pill, rad, rad, fill);
        fill.setShader(null);
        sheen.setShader(new LinearGradient(0, pill.top, 0, pill.top + pill.height() * 0.52f,
                alpha(0x26FFFFFF, ga), 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(pill, rad, rad, sheen);
        sheen.setShader(null);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, Ui.dp(1.1f)));
        float wave = 0.5f + 0.5f * (float) Math.sin(now / 1100.0 * Math.PI * 2.0);
        rim.setColor(alpha(lerpColor(0x66FFFFFF, ACCENT, 0.35f + 0.25f * wave), ga));
        tmp.set(pill);
        tmp.inset(rim.getStrokeWidth() / 2f, rim.getStrokeWidth() / 2f);
        float rr = Math.max(0, rad - rim.getStrokeWidth() / 2f);
        c.drawRoundRect(tmp, rr, rr, rim);

        lockButtonRect(btn);
        float bRad = btn.width() / 2f, bx = btn.centerX(), by = btn.centerY();

        // pulsing glow halo around the tappable lock
        float pulse = 0.5f + 0.5f * (float) Math.sin(now / 850.0 * Math.PI * 2.0);
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeWidth(Ui.dp(5.5f));
        glow.setColor(alpha(ACCENT, (0.16f + 0.26f * pulse) * ga));
        c.drawCircle(bx, by, bRad + Ui.dp(2.5f), glow);
        glow.setStyle(Paint.Style.FILL);
        glow.setColor(alpha(ACCENT, (0.10f + 0.12f * pulse) * ga));
        c.drawCircle(bx, by, bRad + Ui.dp(7f), glow);

        // lock button: blue-tinted glass circle
        float ps = 1f - 0.10f * pressK;
        c.save();
        c.scale(ps, ps, bx, by);
        fill.setColor(alpha(0xE61C3654, ga));
        c.drawCircle(bx, by, bRad, fill);
        rim.setStrokeWidth(Math.max(1f, Ui.dp(1.7f)));
        rim.setColor(alpha(lerpColor(ACCENT, 0xFFFFFFFF, 0.25f + 0.35f * pulse), ga));
        c.drawCircle(bx, by, Math.max(1f, bRad - rim.getStrokeWidth() / 2f), rim);
        float is = Ui.dp(22f);
        drawLock(c, bx - is / 2f, by - is / 2f, is, lockT, alpha(0xFFFFFFFF, ga));
        if (pressK > 0.01f) {
            fill.setColor(alpha(0xFFFFFFFF, 0.20f * pressK * ga));
            c.drawCircle(bx, by, bRad, fill);
        }
        c.restore();

        // labels on the left
        float cy = pill.centerY(), tx = pill.left + padH;
        title.setTypeface(Ui.SEMI);
        title.setTextSize(Ui.sp(15f));
        title.setTextAlign(Paint.Align.LEFT);
        Paint.FontMetrics tf = title.getFontMetrics(), sf = sub.getFontMetrics();
        float th = tf.descent - tf.ascent, sh = sf.descent - sf.ascent, gap2 = Ui.dp(2f);
        float total = th + gap2 + sh, topY = cy - total / 2f;
        title.setColor(alpha(0xFFFFFFFF, 0.97f * ga));
        c.drawText("Screensaver Locked", tx, topY - tf.ascent, title);
        sub.setColor(alpha(0xFFFFFFFF, 0.67f * ga));
        c.drawText("Tap the lock to unlock", tx, topY + th + gap2 - sf.ascent, sub);

        // animated arrow / tap indicator pointing at the glowing lock button
        float textW = Math.max(title.measureText("Screensaver Locked"), sub.measureText("Tap the lock to unlock"));
        float acx = tx + textW + Ui.dp(8f) + arrowW / 2f;
        float slide = ((now % 1300) / 1300f);
        float aWave = (float) Math.sin(slide * Math.PI);
        for (int i = 0; i < 2; i++) {
            float x = acx - Ui.dp(6f) + i * Ui.dp(7f) + Ui.dp(3f) * slide;
            float a = (0.30f + 0.62f * aWave) * (i == 0 ? 0.62f : 1f) * ga;
            chevron(c, x, cy, Ui.dp(5f), a);
        }
    }

    private void chevron(Canvas c, float x, float y, float s, float a) {
        if (a <= 0.01f) return;
        arrowPath.reset();
        arrowPath.moveTo(x - s * 0.55f, y - s);
        arrowPath.lineTo(x + s * 0.45f, y);
        arrowPath.lineTo(x - s * 0.55f, y + s);
        arrow.setStrokeWidth(Ui.dp(2.2f));
        arrow.setColor(alpha(ACCENT, a));
        c.drawPath(arrowPath, arrow);
    }

    /** Padlock drawn in a square at (x, y) of side s. t = 0 open shackle, 1 closed. */
    private void drawLock(Canvas c, float x, float y, float s, float t, int color) {
        float bodyL = x + s * 0.09f, bodyR = x + s * 0.91f;
        float bodyT = y + s * 0.43f, bodyB = y + s * 0.98f;
        float legL = x + s * 0.27f, legR = x + s * 0.73f;
        float arcCy = y + s * 0.31f, arcR = s * 0.23f;

        shackle.reset();
        shackle.moveTo(legL, bodyT + s * 0.06f);
        shackle.lineTo(legL, arcCy);
        shackle.arcTo(new RectF(legL, arcCy - arcR, legR, arcCy + arcR), 180f, 180f, false);
        shackle.lineTo(legR, bodyT + s * 0.06f);
        iconStroke.setStrokeWidth(s * 0.135f);
        iconStroke.setColor(color);
        c.save();
        if (t < 0.999f) {
            float open = 1f - clamp(t);
            c.rotate(-32f * open, legR, bodyT + s * 0.02f);
            c.translate(s * 0.02f * open, -s * 0.10f * open);
        }
        c.drawPath(shackle, iconStroke);
        c.restore();

        iconFill.setColor(color);
        float r = s * 0.17f;
        c.drawRoundRect(new RectF(bodyL, bodyT, bodyR, bodyB), r, r, iconFill);
        // keyhole, cut out in the dark glass tone
        iconFill.setColor(alpha(0xE612151A, 1f));
        c.drawCircle((bodyL + bodyR) / 2f, bodyT + (bodyB - bodyT) * 0.42f, s * 0.065f, iconFill);
        c.drawRoundRect(new RectF((bodyL + bodyR) / 2f - s * 0.03f, bodyT + (bodyB - bodyT) * 0.5f,
                (bodyL + bodyR) / 2f + s * 0.03f, bodyT + (bodyB - bodyT) * 0.78f), s * 0.03f, s * 0.03f, iconFill);
    }
}
