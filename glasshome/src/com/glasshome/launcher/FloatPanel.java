package com.glasshome.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Music panel that floats on the right of Google Maps (or any app). Maps keeps the whole screen underneath;
 * this only draws on top, so the unit's multi-window code is never touched.
 * Drag the grip on its left edge to make it wider or narrower; drag it far right to shrink it to a small tile.
 */
final class FloatPanel {
    interface Host { void media(int which); void volume(float f); void volumeDone(); void openMusic(); void goHome(); }

    private final Context ctx;
    private final WindowManager wm;
    private final Host host;
    private final SharedPreferences prefs;
    private final int screenW, screenH;

    private final FrameLayout root;
    private final LinearLayout big;
    private final FrameLayout mini;
    private final WindowManager.LayoutParams lp;
    private final ImageView art, miniArt;
    private final TextView title, artist;
    private final MusicUi.PlayButton play;
    private final MusicUi.VolumeSlider vol;
    private final MusicUi.EqBars eq;
    private boolean shown, small, suspended;
    // Google's next turn (from its notification), like the green card on Glass Home's nav page
    private final LinearLayout turn;
    private final ImageView tArrow;
    private final TextView tDist, tRoad;
    private final Runnable liveDist = new Runnable() {
        @Override public void run() {
            h.removeCallbacks(this);
            if (!shown || NavHub.current == null) return;
            String d = NavHub.liveDistance();
            if (d != null && !d.contentEquals(tDist.getText())) tDist.setText(d);
            h.postDelayed(this, NavHub.nextChange());
        }
    };
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    /** Checks four times a second: the camera screen opens on top of Maps, and this panel must never cover it. */
    private final Runnable guard = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            boolean ok = Safety.clear(ctx);
            if (!ok && !suspended) { suspended = true; try { wm.removeView(root); } catch (Exception ignored) {} }
            else if (ok && suspended) { suspended = false; try { wm.addView(root, lp); } catch (Exception ignored) {} }
            h.postDelayed(this, 250);
        }
    };

    FloatPanel(Context c, Host h) {
        ctx = c.getApplicationContext();
        host = h;
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        prefs = ctx.getSharedPreferences("floatpanel", Context.MODE_PRIVATE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        screenW = Math.max(dm.widthPixels, dm.heightPixels);
        screenH = Math.min(dm.widthPixels, dm.heightPixels);

        root = new FrameLayout(ctx);

        // ---------------- expanded: two cards, like Glass Home's nav page -- the next turn (green), then the music
        big = new LinearLayout(ctx);
        big.setOrientation(LinearLayout.VERTICAL);
        LinearLayout col = big;

        // card 1: Google Maps' next turn (from its notification); "Following Google Maps" when it isn't guiding
        turn = new LinearLayout(ctx);
        turn.setOrientation(LinearLayout.VERTICAL);
        turn.setPadding(Ui.dp(22), Ui.dp(16), Ui.dp(22), Ui.dp(18));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF34C759, 0xFF28A745});
        g.setCornerRadius(Ui.dp(26));
        turn.setBackground(g);
        turn.setElevation(Ui.dp(10));
        LinearLayout trow = new LinearLayout(ctx);
        trow.setGravity(Gravity.CENTER_VERTICAL);
        tArrow = new ImageView(ctx);
        tArrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
        trow.addView(tArrow, new LinearLayout.LayoutParams(Ui.dp(104), Ui.dp(104)));
        tDist = Ui.text(ctx, 46, Ui.WHITE, Ui.D_SEMI);
        tDist.setEllipsize(null);
        LinearLayout.LayoutParams tdl = new LinearLayout.LayoutParams(0, -2, 1);
        tdl.leftMargin = Ui.dp(16);
        trow.addView(tDist, tdl);
        turn.addView(trow, new LinearLayout.LayoutParams(-1, 0, 1));
        tRoad = Ui.text(ctx, 22, Ui.WHITE, Ui.SEMI);
        tRoad.setSingleLine(false);
        tRoad.setMaxLines(2);
        turn.addView(tRoad, new LinearLayout.LayoutParams(-1, -2));
        col.addView(turn, new LinearLayout.LayoutParams(-1, 0, 1.25f));

        // card 2: the music (cover, song, controls) + Home / make-small buttons
        LinearLayout music = new LinearLayout(ctx);
        music.setOrientation(LinearLayout.VERTICAL);
        music.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        music.setBackground(new Ui.Glass(Ui.dp(26), 0xEB1C1C1E));
        music.setElevation(Ui.dp(10));
        LinearLayout.LayoutParams mul = new LinearLayout.LayoutParams(-1, -2);
        mul.topMargin = Ui.dp(12);
        col.addView(music, mul);

        LinearLayout top = new LinearLayout(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);
        art = new ImageView(ctx);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        round(art, Ui.dp(12));
        android.graphics.drawable.GradientDrawable artBg = new android.graphics.drawable.GradientDrawable();
        artBg.setColor(0);
        artBg.setCornerRadius(Ui.dp(12));
        art.setBackground(artBg);
        art.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.openMusic(); } });
        Ui.pressable(art);
        top.addView(art, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(64)));
        LinearLayout words = new LinearLayout(ctx);
        words.setOrientation(LinearLayout.VERTICAL);
        title = Ui.text(ctx, 19, Ui.WHITE, Ui.SEMI);
        artist = Ui.text(ctx, 15, Ui.DIM, Ui.REG);
        words.addView(title);
        words.addView(artist);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(0, -2, 1);
        wl.leftMargin = Ui.dp(12);
        top.addView(words, wl);
        eq = new MusicUi.EqBars(ctx);
        top.addView(eq, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(16)));
        music.addView(top, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout ctr = new LinearLayout(ctx);
        ctr.setGravity(Gravity.CENTER_VERTICAL);
        View home = button(Glyphs.HOME, new Runnable() { @Override public void run() { hide(); host.goHome(); } });
        ((LinearLayout.LayoutParams) home.getLayoutParams()).leftMargin = 0;
        ctr.addView(home);
        View gap1 = new View(ctx);
        ctr.addView(gap1, new LinearLayout.LayoutParams(0, 1, 1));
        MusicUi.RoundGlyph prev = new MusicUi.RoundGlyph(ctx, Glyphs.PREV);
        play = new MusicUi.PlayButton(ctx);
        MusicUi.RoundGlyph next = new MusicUi.RoundGlyph(ctx, Glyphs.NEXT);
        ctr.addView(prev, new LinearLayout.LayoutParams(Ui.dp(50), Ui.dp(50)));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(Ui.dp(60), Ui.dp(60));
        pl.leftMargin = Ui.dp(14); pl.rightMargin = Ui.dp(14);
        ctr.addView(play, pl);
        ctr.addView(next, new LinearLayout.LayoutParams(Ui.dp(50), Ui.dp(50)));
        View gap2 = new View(ctx);
        ctr.addView(gap2, new LinearLayout.LayoutParams(0, 1, 1));
        ctr.addView(button(Glyphs.BACK, new Runnable() { @Override public void run() { setSmall(true); } }));
        prev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.media(0); } });
        play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.media(1); } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.media(2); } });
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = Ui.dp(10);
        music.addView(ctr, cl);
        vol = new MusicUi.VolumeSlider(ctx);            // the volume stays on the car's own keys here
        vol.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { host.volume(f); }
            @Override public void onRelease() { host.volumeDone(); }
        });
        root.addView(big, new FrameLayout.LayoutParams(-1, -1));

        // ---------------- small tile: album art; tap to open the panel again, long-press to close
        mini = new FrameLayout(ctx);
        mini.setBackground(new Ui.Glass(Ui.dp(22), 0xE0141418));
        mini.setElevation(Ui.dp(12));
        miniArt = new ImageView(ctx);
        miniArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        round(miniArt, Ui.dp(16));
        FrameLayout.LayoutParams mal = new FrameLayout.LayoutParams(-1, -1);
        mal.setMargins(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        mini.addView(miniArt, mal);
        mini.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setSmall(false); } });
        mini.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { hide(); return true; } });
        Ui.pressable(mini, 0.96f);
        root.addView(mini, new FrameLayout.LayoutParams(-1, -1));

        lp = new WindowManager.LayoutParams(
                width(), screenH - Ui.dp(24),
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        lp.x = Ui.dp(12);
        small = prefs.getBoolean("small", false);
        applySmall();
    }

    static boolean allowed(Context c) { return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c); }
    boolean showing() { return shown; }

    private int width() {
        int w = prefs.getInt("w2", Math.round(screenW * 0.37f));
        return Math.max(Math.round(screenW * 0.24f), Math.min(Math.round(screenW * 0.55f), w));
    }

    void show() {
        if (shown || !allowed(ctx)) return;
        if (!Safety.clear(ctx)) return;            // reversing, or can't tell: no panel
        try {
            wm.addView(root, lp);
            shown = true;
            suspended = false;
            h.removeCallbacks(guard);
            h.postDelayed(guard, 250);
            root.setAlpha(0f);
            root.setTranslationX(Ui.dp(60));
            root.animate().alpha(1f).translationX(0).setDuration(260).start();
            nav(NavHub.current);
        } catch (Exception ignored) {}
    }

    void hide() {
        if (!shown) return;
        shown = false;
        h.removeCallbacks(guard);
        if (!suspended) try { wm.removeView(root); } catch (Exception ignored) {}
        suspended = false;
    }

    private void setSmall(boolean s) {
        small = s;
        prefs.edit().putBoolean("small", s).apply();
        applySmall();
        if (shown && !suspended) try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
    }

    private void applySmall() {
        big.setVisibility(small ? View.GONE : View.VISIBLE);
        mini.setVisibility(small ? View.VISIBLE : View.GONE);
        lp.width = small ? Ui.dp(96) : width();
        lp.height = small ? Ui.dp(96) : screenH - Ui.dp(28);
        lp.gravity = small ? Gravity.RIGHT | Gravity.BOTTOM : Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        lp.y = small ? Ui.dp(110) : 0;
    }

    void update(String t, String sub, Bitmap a, boolean playing) {
        title.setText(t == null ? "Not Playing" : t);
        artist.setText(sub == null ? "" : sub);
        if (a != null) { art.setImageBitmap(a); miniArt.setImageBitmap(a); }
        play.set(playing);
        eq.set(playing);
    }

    void setVolume(float f) { vol.set(f); }

    /** Google Maps' next turn (null = not guiding): the green card on top, the cover smaller under it. */
    void nav(NavHub.Info i) {
        boolean on = i != null;
        if (!on) {                                       // not guiding yet: the card says so, quietly
            tArrow.setImageDrawable(null);
            tDist.setText("Google Maps");
            tRoad.setText("Directions show here when you start a route");
            return;
        }
        String live = NavHub.liveDistance();
        tDist.setText(live != null ? live : i.distance == null ? "" : i.distance);
        tRoad.setText(i.road == null ? "" : i.road);
        if (i.arrow != null) tArrow.setImageBitmap(i.arrow);
        h.removeCallbacks(liveDist);
        h.post(liveDist);
    }

    private View button(int glyph, final Runnable r) {
        Ui.GlyphView g = new Ui.GlyphView(ctx, glyph, Ui.WHITE);
        g.scale = 0.5f;
        g.setBackground(new Ui.Glass(Ui.dp(18), 0x26FFFFFF));
        g.setClickable(true);
        Ui.pressable(g);
        g.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { r.run(); } });
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(36));
        l.leftMargin = Ui.dp(8);
        g.setLayoutParams(l);
        return g;
    }

    private static void round(View v, final int r) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), r); }
        });
        v.setClipToOutline(true);
    }

    /** Dragging the grip: left = wider, right = narrower; far right shrinks to the small tile. */
    private final class Resize implements View.OnTouchListener {
        private float x0;
        private int w0;
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = e.getRawX(); w0 = lp.width;
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int w = Math.round(w0 - (e.getRawX() - x0));
                    lp.width = Math.max(Math.round(screenW * 0.18f), Math.min(Math.round(screenW * 0.55f), w));
                    try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    if (lp.width < screenW * 0.22f) { setSmall(true); return true; }
                    prefs.edit().putInt("w2", lp.width).apply();
                    return true;
            }
            return false;
        }
    }

    /** The little vertical handle iOS uses between split apps. */
    private static final class Grip extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Grip(Context c) { super(c); }
        @Override public void setPressed(boolean pr) { super.setPressed(pr); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), gw = Ui.dp(6), gh = Ui.dp(isPressed() ? 90 : 64);
            if (isPressed()) {
                float ggw = gw * 2.6f;
                p.setColor(0x38FFFFFF);
                c.drawRoundRect(new RectF((w - ggw) / 2f, (h - gh) / 2f - Ui.dp(8), (w + ggw) / 2f, (h + gh) / 2f + Ui.dp(8)), ggw / 2, ggw / 2, p);
            }
            p.setColor(isPressed() ? 0xFFFFFFFF : 0x99FFFFFF);
            c.drawRoundRect(new RectF((w - gw) / 2f, (h - gh) / 2f, (w + gw) / 2f, (h + gh) / 2f), gw / 2, gw / 2, p);
        }
    }
}
