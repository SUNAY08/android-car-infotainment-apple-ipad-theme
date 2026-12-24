package com.glasshome.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.IOException;
import java.io.InputStream;

/**
 * Gearware Auto, the YouTube channel the theme comes from: its logo, and the page with a QR code that opens the
 * channel on a phone, and from there a second page with pictures of what the theme can do.
 *
 * <p>The page comes up whenever the theme is put on: the first time it is opened after an install or an update, and when
 * it is switched on again after "Exit Theme". It comes before the Home picker and the set-up list. "Install Theme" makes the theme the Home screen. It also closes with Back, or by itself when nobody
 * touches it for a while, so it can never keep a driver from the home screen. Appearance > "Gearware Auto" opens it again.
 */
final class Gearware {
    /** Keep in step with assets/gearware/qr.png, which holds https://www.youtube.com/@GearwareAuto */
    static final String NAME = "Gearware Auto", LINK = "youtube.com/@GearwareAuto";

    private static final String TAG = "GlassHome";
    private static final String PREFS = "gearware", KEY_SEEN_INSTALL = "seen_install";
    /** Without a touch, the page closes by itself after this long; the features take longer to read. */
    private static final long CLOSES_AFTER_MS = 45_000, FEATURES_CLOSE_AFTER_MS = 120_000;

    /** Picture (assets/gearware), what it is, one short line about it. */
    private static final String[][] FEATURES = {
            {"weather.jpg", "Live weather", "Rain, snow and fog move on your screen"},
            {"music.jpg", "Music with lyrics", "Album art and words, in time with the song"},
            {"control.jpg", "Control Center", "Swipe down from the top edge"},
            {"calls.jpg", "Call banner", "Small, at the top (Topway / TW units)"},
            {"look.jpg", "Light and Dark Mode", "Wallpapers, and it dims after sunset"},
            {"clock.jpg", "StandBy clock", "Big clock faces when you are parked"},
    };

    private static Page showing;

    private Gearware() {}

    /** True until the page was closed once since this copy was installed, or since "Exit Theme". */
    static boolean pending(Context c) {
        return prefs(c).getLong(KEY_SEEN_INSTALL, -1) != installedAt(c);
    }

    /** "Exit Theme": the page comes again when the theme is switched back on. Written at once, as the process ends next. */
    static void showAgain(Context c) {
        prefs(c).edit().remove(KEY_SEEN_INSTALL).commit();
    }

    /** When this copy of the app was installed or last updated. */
    private static long installedAt(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;                                            // can't happen for our own package
        }
    }

    static boolean showing() {
        return showing != null;
    }

    /** The logo (gear, name) on a transparent background, or null if it can't be read. */
    static Bitmap logo(Context c) {
        return picture(c, "gearware/logo.webp");
    }

    /** Puts the page on top of everything, but under the car-start hello if that is playing. */
    static void show(MainActivity a) {
        hide();
        FrameLayout root = a.rootView();
        showing = new Page(a);
        int at = Welcome.showing() ? Math.max(0, root.getChildCount() - 1) : root.getChildCount();
        root.addView(showing, at, new FrameLayout.LayoutParams(-1, -1));
        Log.i(TAG, "gearware: page up" + (pending(a) ? ", theme put on" : ""));
    }

    /** Takes the page away without counting it as seen (another screen was asked for, or the activity ends). */
    static void hide() {
        Page p = showing;
        showing = null;
        if (p != null && p.getParent() != null) ((ViewGroup) p.getParent()).removeView(p);
    }

    /** The activity ends: takes the page away if it is on that one. */
    static void hideFrom(MainActivity a) {
        if (showing != null && showing.a == a) hide();
    }

    /** Back: from the features to the first page, from there out. */
    static void back(MainActivity a) {
        if (showing != null && showing.features) showing.open(false);
        else close(a, false);
    }

    /** install = "Install Theme" was pressed: also ask to make the theme the Home screen. */
    private static void close(MainActivity a, boolean install) {
        if (showing == null) return;
        boolean first = pending(a);
        prefs(a).edit().putLong(KEY_SEEN_INSTALL, installedAt(a)).apply();
        hide();
        if (!first) return;
        final boolean ask = install;
        // which car: once, right after the theme is put on (its badge / video is the car-start screen)
        if (!CarPick.asked(a)) CarPick.show(a, new Runnable() { @Override public void run() { a.afterGearware(ask); } });
        else a.afterGearware(install);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Bitmap picture(Context c, String asset) {
        try (InputStream in = c.getAssets().open(asset)) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException e) {
            Log.w(TAG, "gearware: no " + asset, e);
            return null;
        }
    }

    /** A button, drawn by the page: where it is, what it says and what it does. */
    private static final class Button {
        final RectF box = new RectF();
        final String label;
        final boolean main;
        final Runnable action;

        Button(String label, boolean main, Runnable action) {
            this.label = label;
            this.main = main;
            this.action = action;
        }
    }

    /** The page itself. Drawn in one view, so Light Mode and the weather never touch it; still once the fade-in is over. */
    private static final class Page extends FrameLayout {
        private static final int BLUE = 0xFF0A66FF, GREY = 0xFFA9B8CE, INK = 0xFF0A1224;
        private static final float FADE_S = 0.5f;

        private final MainActivity a;
        private final Bitmap logo, qr;
        private final boolean first;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF r = new RectF();
        private final Path clip = new Path();
        private final Button go, see, back;
        private final Bitmap[] pictures = new Bitmap[FEATURES.length];
        private Button pressed;
        private final Motion.Press press = new Motion.Press();
        private long shownAt;
        /** The second page, with the features. */
        boolean features;

        private final Runnable timeUp = new Runnable() {
            @Override public void run() {
                if (a.uiResumed()) close(a, false);
                else postDelayed(this, 5000);                    // another app is in front: the Home picker mustn't open over it
            }
        };

        Page(MainActivity act) {
            super(act);
            setWillNotDraw(false);
            a = act;
            first = pending(act);
            logo = Gearware.logo(act);
            Bitmap code = picture(act, "gearware/qr.png");       // one pixel per square: enlarged here, as newer Android smooths it
            qr = code == null ? null : Bitmap.createScaledBitmap(code, code.getWidth() * 20, code.getHeight() * 20, false);
            setClickable(true);                                  // nothing underneath gets a touch
            go = new Button(first ? "Install Theme" : "Done", true, new Runnable() { @Override public void run() { close(a, first); } });
            see = new Button("See Features", false, new Runnable() { @Override public void run() { open(true); } });
            back = new Button("Back", false, new Runnable() { @Override public void run() { open(false); } });
            describe();
        }

        /** Switches between the two pages. */
        void open(boolean showFeatures) {
            features = showFeatures;
            if (showFeatures)
                for (int i = 0; i < pictures.length; i++)
                    if (pictures[i] == null) pictures[i] = picture(a, "gearware/" + FEATURES[i][0]);
            shownAt = SystemClock.uptimeMillis();                // fades in again
            describe();
            restartTimer();
            invalidate();
        }

        private void describe() {
            StringBuilder s = new StringBuilder(features ? "What this theme does." : NAME + " on YouTube: " + LINK + ".");
            if (features) for (String[] f : FEATURES) s.append(' ').append(f[1]).append(": ").append(f[2]).append('.');
            setContentDescription(s.append(' ').append(go.label));
        }

        private void restartTimer() {
            removeCallbacks(timeUp);
            if (first) postDelayed(timeUp, features ? FEATURES_CLOSE_AFTER_MS : CLOSES_AFTER_MS);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            removeCallbacks(timeUp);
        }

        @Override protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            if (shownAt == 0) {                                  // counts from the first frame: a cold start takes a while
                shownAt = now;
                restartTimer();
            }
            draw(c, getWidth(), getHeight(), Math.min(1f, (now - shownAt) / 1000f / FADE_S));
            if (press.step() | now - shownAt < FADE_S * 1000) postInvalidateOnAnimation();
        }

        /** Laid out on 1280 x 720 and centred, so every screen shape shows the same page. */
        private void draw(Canvas c, float w, float h, float fade) {
            float u = Math.min(w / Fit.BASE_W, h / Fit.BASE_H);
            float left = (w - Fit.BASE_W * u) / 2f, top = (h - Fit.BASE_H * u) / 2f;

            background(c, w, h, p);
            if (features) features(c, left, top, u, fade);
            else channel(c, left, top, u, fade);
        }

        private void channel(Canvas c, float left, float top, float u, float fade) {
            float x = left + 96 * u;
            if (logo != null) {
                float lw = 560 * u, lh = lw * logo.getHeight() / logo.getWidth();
                r.set(x, top + 150 * u, x + lw, top + 150 * u + lh);
                p.setAlpha(Math.round(255 * fade));
                c.drawBitmap(logo, null, r, p);
                p.setAlpha(255);
            }
            text(c, "Free themes for your car's screen", x, top + 382 * u, 30 * u, Ui.D_BOLD, 0xFFFFFFFF, Paint.Align.LEFT);
            text(c, "New themes, updates and how-to videos", x, top + 424 * u, 22 * u, Ui.REG, GREY, Paint.Align.LEFT);
            text(c, "are on our YouTube channel.", x, top + 455 * u, 22 * u, Ui.REG, GREY, Paint.Align.LEFT);

            go.box.set(x, top + 506 * u, x + 230 * u, top + 570 * u);
            see.box.set(x + 248 * u, top + 506 * u, x + 478 * u, top + 570 * u);
            button(c, go, u);
            button(c, see, u);

            // the QR code on white, with the empty margin phones need around it
            float cw = 372 * u, cx = left + 988 * u;
            r.set(cx - cw / 2f, top + 122 * u, cx + cw / 2f, top + 598 * u);
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(r, 32 * u, 32 * u, p);
            if (qr != null) {
                float q = 292 * u, qt = top + 162 * u;
                r.set(cx - q / 2f, qt, cx + q / 2f, qt + q);
                c.drawBitmap(qr, null, r, p);
            }
            text(c, "Scan with your phone", cx, top + 514 * u, 25 * u, Ui.D_BOLD, INK, Paint.Align.CENTER);
            text(c, LINK, cx, top + 550 * u, 20 * u, Ui.MED, BLUE, Paint.Align.CENTER);
        }

        /** Six pictures with a line each, then how to get the old screen back: nobody has to guess what will change. */
        private void features(Canvas c, float left, float top, float u, float fade) {
            float x0 = left + 88 * u, cw = 352 * u, ph = 184 * u;
            text(c, "What this theme does", x0, top + 62 * u, 34 * u, Ui.D_BOLD, 0xFFFFFFFF, Paint.Align.LEFT);
            for (int i = 0; i < FEATURES.length; i++) {
                float x = x0 + (i % 3) * 376 * u, y = top + (90 + (i / 3) * 268) * u;
                r.set(x, y, x + cw, y + ph);
                if (pictures[i] != null) {
                    clip.reset();
                    clip.addRoundRect(r, 18 * u, 18 * u, Path.Direction.CW);
                    c.save();
                    c.clipPath(clip);
                    p.setColor(0xFFFFFFFF);
                    p.setAlpha(Math.round(255 * fade));
                    c.drawBitmap(pictures[i], null, r, p);
                    c.restore();
                }
                text(c, FEATURES[i][1], x + 4 * u, y + ph + 29 * u, 21 * u, Ui.D_BOLD, 0xFFFFFFFF, Paint.Align.LEFT);
                text(c, FEATURES[i][2], x + 4 * u, y + ph + 54 * u, 17 * u, Ui.REG, GREY, Paint.Align.LEFT);
            }
            text(c, "Want your old screen back?", x0 + 4 * u, top + 659 * u, 19 * u, Ui.MED, 0xFFFFFFFF, Paint.Align.LEFT);
            text(c, "Open Control Center and press Exit Theme.", x0 + 4 * u, top + 685 * u, 17 * u, Ui.REG, GREY, Paint.Align.LEFT);
            float right = x0 + 1104 * u;
            go.box.set(right - 230 * u, top + 634 * u, right, top + 694 * u);
            back.box.set(right - 388 * u, top + 634 * u, right - 248 * u, top + 694 * u);
            button(c, back, u);
            button(c, go, u);
        }

        private void button(Canvas c, Button b, float u) {
            float down = press.of(b.hashCode());
            c.save();
            c.scale(1f - 0.05f * down, 1f - 0.05f * down, b.box.centerX(), b.box.centerY());
            p.setColor(b.main ? Motion.mix(BLUE, 0xFF084FC4, down) : Motion.mix(0x2EFFFFFF, 0x59FFFFFF, down));
            float round = (b.box.bottom - b.box.top) / 2f;
            c.drawRoundRect(b.box, round, round, p);
            text(c, b.label, b.box.centerX(), b.box.top + round + 8 * u, 23 * u, Ui.MED, 0xFFFFFFFF, Paint.Align.CENTER);
            c.restore();
        }

        private void text(Canvas c, String s, float x, float y, float size, android.graphics.Typeface f, int color, Paint.Align align) {
            p.setTypeface(f);
            p.setTextSize(size);
            p.setTextAlign(align);
            p.setColor(color);
            c.drawText(s, x, y, p);
        }

        private Button at(MotionEvent e) {
            for (Button b : features ? new Button[]{go, back} : new Button[]{go, see})
                if (b.box.contains(e.getX(), e.getY())) return b;
            return null;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    restartTimer();                              // somebody is here: start counting again
                    press(at(e));
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (pressed != null && at(e) != pressed) press(null);
                    break;
                case MotionEvent.ACTION_UP:
                    Button b = pressed;
                    press(null);
                    if (b != null) {
                        playSoundEffect(SoundEffectConstants.CLICK);
                        b.action.run();
                    }
                    break;
                case MotionEvent.ACTION_CANCEL: press(null); break;
                default: break;
            }
            return true;
        }

        private void press(Button b) {
            if (pressed == b) return;
            pressed = b;
            if (b != null) press.down(b.hashCode()); else press.up();
            invalidate();
        }

        /** Enter on a keyboard or knob, or a screen reader: the main button. */
        @Override public boolean performClick() {
            super.performClick();
            go.action.run();
            return true;
        }
    }

    /** The channel's dark blue. The same colours as res/drawable/start_screen.xml, so one runs into the other. */
    static void background(Canvas c, float w, float h, Paint p) {
        p.setAlpha(255);
        p.setShader(new LinearGradient(0, 0, w, h, 0xFF12305E, 0xFF070B16, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    /** The logo in the middle of the car-start screen: fades in and settles. t = seconds since the start. */
    static void startLogo(Canvas c, Bitmap logo, float w, float h, float t, Paint p) {
        float in = Math.max(0f, Math.min(1f, t / 0.6f));
        in = 1f - (1f - in) * (1f - in) * (1f - in);
        float lw = Math.min(w * 0.5f, h * 0.9f) * (0.94f + 0.06f * in), lh = lw * logo.getHeight() / logo.getWidth();
        float cx = w / 2f, cy = h * 0.44f;
        p.setShader(new RadialGradient(cx, cy, h * 0.6f, 0x552E8BFF, 0x002E8BFF, Shader.TileMode.CLAMP));
        p.setAlpha(Math.round(255 * in));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        c.drawBitmap(logo, null, new RectF(cx - lw / 2f, cy - lh / 2f, cx + lw / 2f, cy + lh / 2f), p);
        p.setAlpha(255);
    }
}
