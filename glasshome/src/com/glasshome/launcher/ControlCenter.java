package com.glasshome.launcher;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * iOS 26-style Control Center, pulled down from the top edge of the screen (swipe down; tap the blurred
 * background or swipe up to close). The screen behind is heavily blurred and dimmed, like iOS. Landscape layout
 * on a 6 x 4 grid of 112dp cells:
 *
 *   ( Wi-Fi  iPhone   ) [ Now Playing  ] (Bright) (Vol)
 *   ( Bluetooth  On   ) [ prev play next] (ness ) (ume)
 *   ( Location  On    ) (Dark) (StandBy) (Night) (EQ)
 *   ( Phone           ) (Lyrics) (Settings) ( Navigation )
 *
 * Capsules for the switches with a name, circles for the one-tap buttons, capsule sliders; a switch that is on
 * turns white with a coloured symbol. Everything sinks in and springs back when touched.
 * Long-press Wi-Fi / Bluetooth for their full sheets, long-press EQ for the equalizer.
 */
final class ControlCenter {
    interface Host {
        void media(int which);
        void setVolume(float f);
        float volume();
        void volumeDone();
        void wifiSheet();
        void btSheet();
        void standBy();
        void eqSheet();
        void lyrics();
        void settings();
        void nav();
        void exitTheme();         // switch iPad Theme off and go back to the unit's own launcher
        void apps();
        void phone();
        CharSequence title();
        CharSequence artist();
        Bitmap art();
        boolean playing();
        long position();          // ms into the song
        long duration();          // song length in ms, 0 = not known
        void seek(float f);       // 0..1 of the song
        String source();          // where the sound comes from: "Bluetooth", "YouTube Music", ...
    }

    private static final int U = 112, GAP = 20;
    private static final int GLASS = 0x38FFFFFF;          // frosted pane over the blurred screen (fallback)

    private final Context ctx;
    private final FrameLayout parent;
    private final Host host;
    private FrameLayout veil;
    private GridLayout grid;
    private Pill wifi, bt, gps, cp;
    private Circle dark, night, eq;
    private ImageView art;
    private TextView title, artist;
    private Ui.GlyphView play;
    private MusicUi.VolumeSlider bright, vol, volLine;
    private long brightToastAt;
    private MusicUi.EqBars wave;
    private SongLine line;
    private TextView elapsed, remain, outName;
    private Ui.GlyphView outIcon;
    private Bitmap blurBmp, frostBmp;

    ControlCenter(Context c, FrameLayout parent, Host h) { ctx = c; this.parent = parent; host = h; }

    boolean showing() { return veil != null; }

    void show() {
        if (veil != null) { refresh(); return; }
        veil = new FrameLayout(ctx);
        Bitmap bg = blurredScreen();
        if (bg != null) {
            BitmapDrawable d = new BitmapDrawable(ctx.getResources(), bg);
            d.setFilterBitmap(true);
            veil.setBackground(d);
        } else veil.setBackgroundColor(0xD9101418);      // no snapshot (out of memory): a solid dark veil instead
        veil.setClickable(true);
        veil.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hide(); } });
        veil.setOnTouchListener(new View.OnTouchListener() {   // swipe up anywhere on the blurred part: close
            float y0;
            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    y0 = e.getRawY();
                    v.animate().cancel();
                    v.animate().alpha(0.92f).setDuration(110).start();      // soft press feedback on the dimmed backdrop
                } else if (a == MotionEvent.ACTION_MOVE && y0 - e.getRawY() > Ui.dp(70)) { hide(); return true; }
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) v.animate().alpha(1f).setDuration(160).start();
                return false;
            }
        });

        grid = new GridLayout(ctx);
        grid.setColumnCount(6);
        grid.setRowCount(4);
        grid.setUseDefaultMargins(false);
        grid.setClickable(true);                        // taps between modules don't close it
        grid.setClipChildren(false);
        veil.setClipChildren(false);                    // a slider in the top row grows past the grid's edge: don't cut its head
        build();
        FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(6 * Ui.dp(U) + 5 * Ui.dp(GAP), 4 * Ui.dp(U) + 3 * Ui.dp(GAP),
                Gravity.CENTER);
        veil.addView(grid, gl);
        TextView about = Ui.text(ctx, 15, 0xB3FFFFFF, Ui.MED);   // which version is running; tap for Updates
        about.setText("iPad Theme " + version() + "  ·  Updates");
        about.setGravity(Gravity.CENTER);
        about.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(18), Ui.dp(10));
        about.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hide(); host.settings(); } });
        Ui.pressable(about);
        FrameLayout.LayoutParams al = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        al.bottomMargin = Ui.dp(8);
        veil.addView(about, al);
        parent.addView(veil, new FrameLayout.LayoutParams(-1, -1));

        refresh();
        veil.post(tick);
        veil.setAlpha(0f);
        veil.animate().alpha(1f).setDuration(200).start();
        grid.setTranslationY(-Ui.dp(50));
        grid.setScaleX(0.94f);
        grid.setScaleY(0.94f);
        grid.animate().translationY(0).scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(new OvershootInterpolator(1.1f)).start();
    }

    private String version() {
        try { return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    void hide() {
        final FrameLayout v = veil;
        if (v == null) return;
        veil = null;
        grid.animate().translationY(-Ui.dp(40)).scaleX(0.96f).scaleY(0.96f).alpha(0f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
        v.animate().alpha(0f).setDuration(220).withEndAction(new Runnable() {
            @Override public void run() {
                parent.removeView(v);
                if (veil == null) {                          // give the memory back at once
                    if (blurBmp != null) { blurBmp.recycle(); blurBmp = null; }
                    if (frostBmp != null) { frostBmp.recycle(); frostBmp = null; }
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ the iOS blur behind it

    /**
     * The screen as it is now, shrunk to 1/6 size. Two copies, like iPadOS 26: a lightly blurred, dimmed one
     * stretched behind everything (the wallpaper stays recognisable), and a heavily blurred, brighter one that
     * only shows through the glass panels (frosted glass). About 213 x 120 px each, ~100 KB each, made once on opening.
     */
    private Bitmap blurredScreen() {
        int w = parent.getWidth(), h = parent.getHeight();
        if (w <= 0 || h <= 0) return null;
        int sw = Math.max(16, w / 6), sh = Math.max(9, h / 6);
        try {
            Bitmap b = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.scale(sw / (float) w, sh / (float) h);
            parent.draw(c);
            int[] px = new int[sw * sh];
            b.getPixels(px, 0, sw, 0, 0, sw, sh);
            int[] fr = px.clone();
            for (int i = 0; i < 2; i++) boxBlur(px, sw, sh, 1);
            tone(px, 115, 72);                              // background: light blur, 28% darker
            b.setPixels(px, 0, sw, 0, 0, sw, sh);
            blurBmp = b;
            try {
                for (int i = 0; i < 3; i++) boxBlur(fr, sw, sh, 5);
                tone(fr, 125, 88);                          // panels: heavy blur, only a little darker
                Bitmap f = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
                f.setPixels(fr, 0, sw, 0, 0, sw, sh);
                frostBmp = f;
            } catch (Throwable t) { frostBmp = null; }       // panels fall back to plain glass
            return b;
        } catch (Throwable t) {
            android.util.Log.w("GlassHome", "control center blur", t);
            return null;
        }
    }

    /** Saturation (100 = same) and brightness (100 = same) in percent, in place. */
    private static void tone(int[] px, int sat, int bright) {
        for (int i = 0; i < px.length; i++) {
            int p = px[i], r = (p >> 16) & 255, g = (p >> 8) & 255, bl = p & 255;
            int l = (r * 3 + g * 6 + bl) / 10;
            r = clamp((l + (r - l) * sat / 100) * bright / 100);
            g = clamp((l + (g - l) * sat / 100) * bright / 100);
            bl = clamp((l + (bl - l) * sat / 100) * bright / 100);
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | bl;
        }
    }

    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    /** Horizontal then vertical running-average blur of radius r, in place. */
    private static void boxBlur(int[] px, int w, int h, int r) {
        int[] tmp = new int[Math.max(w, h)];
        int div = r * 2 + 1;
        for (int pass = 0; pass < 2; pass++) {
            int lines = pass == 0 ? h : w, len = pass == 0 ? w : h;
            for (int ln = 0; ln < lines; ln++) {
                int sa = 0, sr = 0, sg = 0, sb = 0;
                for (int k = -r; k <= r; k++) {
                    int p = px[idx(pass, ln, Math.max(0, Math.min(len - 1, k)), w)];
                    sr += (p >> 16) & 255; sg += (p >> 8) & 255; sb += p & 255;
                }
                for (int i = 0; i < len; i++) {
                    tmp[i] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                    int out = px[idx(pass, ln, Math.max(0, i - r), w)], in = px[idx(pass, ln, Math.min(len - 1, i + r + 1), w)];
                    sr += ((in >> 16) & 255) - ((out >> 16) & 255);
                    sg += ((in >> 8) & 255) - ((out >> 8) & 255);
                    sb += (in & 255) - (out & 255);
                }
                for (int i = 0; i < len; i++) px[idx(pass, ln, i, w)] = tmp[i];
            }
        }
    }

    private static int idx(int pass, int line, int i, int w) { return pass == 0 ? line * w + i : i * w + line; }

    // ------------------------------------------------------------ state

    /** Music changed while the Control Center is open. */
    void brightness(float f) {
        if (bright != null) bright.set(f);
    }

    void music() {
        if (veil == null) return;
        CharSequence t = host.title(), a = host.artist();
        title.setText(t == null || t.length() == 0 ? "Not Playing" : t);
        artist.setText(a == null ? "" : a);
        Bitmap b = host.art();
        if (b != null) art.setImageBitmap(b); else art.setImageBitmap(Icons.darkNoteTile(Ui.dp(64)));
        play.set(host.playing() ? Glyphs.PAUSE : Glyphs.PLAY);
        wave.set(host.playing());
        wave.setVisibility(t == null || t.length() == 0 ? View.INVISIBLE : View.VISIBLE);
        String src = host.source();
        boolean bt = src == null || "Bluetooth".equals(src);
        outIcon.set(bt ? Glyphs.BT : Glyphs.SPEAKER);
        outName.setText(src == null || src.isEmpty() ? "Car Speakers" : src);
        time();
        art.animate().scaleX(host.playing() ? 1f : 0.86f).scaleY(host.playing() ? 1f : 0.86f)
                .setDuration(420).setInterpolator(new OvershootInterpolator(1.4f)).start();
    }

    private void refresh() {
        Connectivity.State s = Connectivity.read(ctx);
        wifi.set(s.wifi != Connectivity.OFF, s.wifi == Connectivity.CONNECTED ? (s.ssid != null ? s.ssid : "Connected")
                : s.wifi == Connectivity.ON ? "Not Connected" : "Off");
        bt.set(s.bt != Connectivity.OFF, s.bt == Connectivity.CONNECTED ? (s.btName != null ? s.btName : "Connected")
                : s.bt == Connectivity.ON ? "Not Connected" : "Off");
        boolean g = gpsOn();
        gps.set(g, g ? "Always On" : "Off");
        cp.set(false, "Calls & Contacts");
        dark.on(Theme.dark);
        night.on(NightDim.get(ctx).enabled());
        eq.on(AudioFx.on);
        bright.set(NightDim.sliderValue(NightDim.get(ctx).brightness()));
        vol.set(host.volume());
        volLine.set(host.volume());
        music();
    }

    // ------------------------------------------------------------ layout

    private void build() {
        wifi = new Pill(Glyphs.WIFI, 0xFF0A84FF, "Wi-Fi");
        bt = new Pill(Glyphs.BT, 0xFF0A84FF, "Bluetooth");
        gps = new Pill(Glyphs.NAV, 0xFF30D158, "Location");
        cp = new Pill(Glyphs.PHONE, 0xFF30D158, "Phone");
        wifi.tap(new Runnable() { @Override public void run() { setWifi(!wifiOn()); } }, new Runnable() { @Override public void run() { hide(); host.wifiSheet(); } });
        bt.tap(new Runnable() { @Override public void run() { setBt(!btOn()); } }, new Runnable() { @Override public void run() { hide(); host.btSheet(); } });
        gps.tap(new Runnable() { @Override public void run() { GpsGuard.ensureOn(ctx); boolean g = gpsOn(); gps.set(g, g ? "Always On" : "Off"); } }, null);
        cp.tap(new Runnable() { @Override public void run() { hide(); host.phone(); } }, null);
        place(wifi.view, 0, 0, 2, 1);
        place(bt.view, 1, 0, 2, 1);
        place(gps.view, 2, 0, 2, 1);
        place(cp.view, 3, 0, 2, 1);

        place(nowPlaying(), 0, 2, 2, 2);

        bright = slider(Glyphs.SUN, 0xFFFFC21A, new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) {
                if (!NightDim.get(ctx).setBrightness(NightDim.levelFromSlider(f))) {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - brightToastAt > 3000) {
                        brightToastAt = now;
                        Toast.makeText(ctx, NightDim.get(ctx).failureMessage(), Toast.LENGTH_LONG).show();
                    }
                }
            }
            @Override public void onRelease() { bright.set(NightDim.sliderValue(NightDim.get(ctx).brightness())); }
        });
        place(capsule(bright), 0, 4, 1, 2);
        vol = slider(Glyphs.SPEAKER, 0xFF0A84FF, new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { host.setVolume(f); volLine.set(f); }
            @Override public void onRelease() { host.volumeDone(); }
        });
        place(capsule(vol), 0, 5, 1, 2);

        dark = new Circle(Glyphs.CRESCENT, 0xFF5E5CE6, "Dark Mode");
        dark.tap(new Runnable() { @Override public void run() { Theme.toggle(); dark.on(Theme.dark); } }, null);
        Circle standby = new Circle(Glyphs.MOON, 0xFFFF9F0A, "StandBy");
        standby.tap(new Runnable() { @Override public void run() { hide(); host.standBy(); } }, null);
        night = new Circle(Glyphs.SUN_CLOUD, 0xFFFF9F0A, "Auto Night");
        night.tap(new Runnable() { @Override public void run() { NightDim n = NightDim.get(ctx); n.setEnabled(!n.enabled()); night.on(n.enabled()); } }, null);
        eq = new Circle(Glyphs.EQ, 0xFFFF375F, "Equalizer");
        eq.tap(new Runnable() { @Override public void run() { AudioFx.setOn(!AudioFx.on); eq.on(AudioFx.on); Dock.refreshAll(); } },
                new Runnable() { @Override public void run() { hide(); host.eqSheet(); } });
        place(dark.view, 2, 2, 1, 1);
        place(standby.view, 2, 3, 1, 1);
        place(night.view, 2, 4, 1, 1);
        place(eq.view, 2, 5, 1, 1);

        Circle lyrics = new Circle(Glyphs.QUOTE, 0xFF0A84FF, "Lyrics");
        lyrics.tap(new Runnable() { @Override public void run() { hide(); host.lyrics(); } }, null);
        Circle settings = new Circle(Glyphs.GEAR, 0xFF8E8E93, "Settings");
        settings.tap(new Runnable() { @Override public void run() { hide(); host.settings(); } }, null);
        place(lyrics.view, 3, 2, 1, 1);
        place(settings.view, 3, 3, 1, 1);
        Circle nav = new Circle(Glyphs.NAV, 0xFF0A84FF, "Navigation");
        nav.tap(new Runnable() { @Override public void run() { hide(); host.nav(); } }, null);
        place(nav.view, 3, 4, 1, 1);
        place(exitButton().view, 3, 5, 1, 1);
    }

    /** Within this time a second tap on "Exit Theme" confirms it. */
    private static final long EXIT_CONFIRM_MS = 3000;

    /** "Exit Theme": the first tap asks, a second tap within 3 s goes back to the unit's own launcher. */
    private Circle exitButton() {
        final Circle exit = new Circle(Glyphs.EXIT, 0xFFFF453A, "Exit Theme");
        final long[] armedAt = {0};
        final Runnable disarm = new Runnable() { @Override public void run() { armedAt[0] = 0; exit.on(false); } };
        exit.tap(new Runnable() {
            @Override public void run() {
                long now = android.os.SystemClock.elapsedRealtime();
                if (armedAt[0] != 0 && now - armedAt[0] < 400) return;      // a bouncing finger isn't the second, confirming tap
                if (armedAt[0] != 0 && now - armedAt[0] <= EXIT_CONFIRM_MS) {
                    exit.view.removeCallbacks(disarm);
                    hide();
                    host.exitTheme();
                    return;
                }
                armedAt[0] = now;
                exit.on(true);
                android.widget.Toast.makeText(ctx, "Tap again to go back to the original home screen", android.widget.Toast.LENGTH_SHORT).show();
                exit.view.removeCallbacks(disarm);
                exit.view.postDelayed(disarm, EXIT_CONFIRM_MS);
            }
        }, null);
        return exit;
    }

    private void place(View v, int row, int col, int cols, int rows) {
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(GridLayout.spec(row, rows), GridLayout.spec(col, cols));
        p.width = cols * Ui.dp(U) + (cols - 1) * Ui.dp(GAP);
        p.height = rows * Ui.dp(U) + (rows - 1) * Ui.dp(GAP);
        p.rightMargin = col + cols < 6 ? Ui.dp(GAP) : 0;
        p.bottomMargin = row + rows < 4 ? Ui.dp(GAP) : 0;
        grid.addView(v, p);
    }

    /** Frosted liquid glass with a soft shadow; radius U/2 makes capsules and circles, like iOS 26. */
    private void glass(View v, float radius) {
        if (frostBmp != null && !frostBmp.isRecycled()) {
            v.setBackground(new Frost(v, radius));
            Ui.lift(v, radius, 8);
        } else {
            v.setBackground(new Ui.Glass(radius, GLASS));
            Ui.lift(v, radius, 10);
        }
    }

    /**
     * iPadOS 26 liquid glass: the heavily blurred screen exactly behind the panel (so each panel is frosted,
     * while the background around it stays sharper), a milky white tint, a soft light across the top and a
     * bright rim that catches the light at the top-left and bottom-right corners. All of it is drawn only when
     * the panel itself is drawn: no per-frame cost.
     */
    private final class Frost extends android.graphics.drawable.Drawable implements Ui.RoundRadius {
        public float radius() { return r; }
        private final View owner;
        private final float r;
        private final Paint img = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG),
                tint = new Paint(Paint.ANTI_ALIAS_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG),
                rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Matrix m = new android.graphics.Matrix();
        private final android.graphics.RectF b = new android.graphics.RectF();
        private android.graphics.BitmapShader shader;
        private Bitmap shaderOf;
        private int builtW = -1, builtH = -1;

        Frost(View owner, float radius) {
            this.owner = owner;
            r = radius;
            tint.setColor(0x2EFFFFFF);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1, Ui.dp(1.4f)));
        }

        @Override public void draw(Canvas c) {
            b.set(getBounds());
            float rad = Math.min(r, Math.min(b.width(), b.height()) / 2f);
            Bitmap f = frostBmp;
            if (f != null && !f.isRecycled()) {
                if (shaderOf != f) {
                    shader = new android.graphics.BitmapShader(f, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
                    shaderOf = f;
                }
                // where this panel rests on the screen (its layout position, so the open animation doesn't shift it)
                float ox = 0, oy = 0;
                View x = owner;
                while (x != null && x != parent) {
                    ox += x.getLeft();
                    oy += x.getTop();
                    android.view.ViewParent vp = x.getParent();
                    x = vp instanceof View ? (View) vp : null;
                }
                float sx = parent.getWidth() / (float) f.getWidth(), sy = parent.getHeight() / (float) f.getHeight();
                m.setScale(sx, sy);
                m.postTranslate(-ox, -oy);
                shader.setLocalMatrix(m);
                img.setShader(shader);
                c.drawRoundRect(b, rad, rad, img);
            } else {
                tint.setColor(GLASS);
            }
            int w = Math.round(b.width()), h = Math.round(b.height());
            if (w != builtW || h != builtH) {
                builtW = w; builtH = h;
                sheen.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.top + b.height() * 0.5f,
                        0x1FFFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
                rim.setShader(new android.graphics.LinearGradient(b.left, b.top, b.right, b.bottom,
                        new int[]{0xC0FFFFFF, 0x26FFFFFF, 0x14FFFFFF, 0x26FFFFFF, 0x8CFFFFFF},
                        new float[]{0f, 0.3f, 0.5f, 0.7f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            }
            c.drawRoundRect(b, rad, rad, tint);
            c.drawRoundRect(b, rad, rad, sheen);
            float in = rim.getStrokeWidth() / 2f;
            b.inset(in, in);
            c.drawRoundRect(b, rad - in, rad - in, rim);
        }

        @Override public void getOutline(android.graphics.Outline o) {
            android.graphics.Rect bb = getBounds();
            o.setRoundRect(bb.left, bb.top, bb.right, bb.bottom, Math.min(r, Math.min(bb.width(), bb.height()) / 2f));
            o.setAlpha(0.5f);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private static GradientDrawable white(float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xF7FFFFFF);
        d.setCornerRadius(radius);
        return d;
    }

    /**
     * Now Playing, like iPadOS 26's expanded music module: cover, title, artist and a little waveform; the song's
     * progress with time played and time left (drag to seek); big previous / play / next; a volume line between a
     * small and a big speaker; and a pill naming where the sound comes from (Bluetooth, YouTube Music...).
     */
    private View nowPlaying() {
        LinearLayout m = new LinearLayout(ctx);
        m.setOrientation(LinearLayout.VERTICAL);
        m.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(12));
        glass(m, Ui.dp(40));
        m.setClickable(true);
        m.setClipChildren(false);                       // buttons and lines grow past their rows while touched
        m.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hide(); host.lyrics(); } });
        Ui.pressable(m, 0.96f);                         // empty parts of the card tap through to Lyrics with feedback

        LinearLayout top = new LinearLayout(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);
        art = new ImageView(ctx);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(10)); }
        });
        art.setClipToOutline(true);
        art.setElevation(Ui.dp(4));
        top.addView(art, new LinearLayout.LayoutParams(Ui.dp(52), Ui.dp(52)));
        LinearLayout t = new LinearLayout(ctx);
        t.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1);
        tl.leftMargin = Ui.dp(12);
        tl.rightMargin = Ui.dp(8);
        top.addView(t, tl);
        title = Ui.text(ctx, 15, 0xFFFFFFFF, Ui.SEMI);
        t.addView(title);
        artist = Ui.text(ctx, 13, 0xBFFFFFFF, Ui.REG);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(3);
        t.addView(artist, al);
        wave = new MusicUi.EqBars(ctx);
        wave.setAlpha(0.85f);
        top.addView(wave, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(13)));
        m.addView(top);

        m.addView(new View(ctx), new LinearLayout.LayoutParams(-1, 0, 1));
        line = new SongLine(ctx);
        m.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(14)));
        LinearLayout times = new LinearLayout(ctx);
        elapsed = Ui.text(ctx, 11, 0xBFFFFFFF, Ui.SEMI);
        remain = Ui.text(ctx, 11, 0xBFFFFFFF, Ui.SEMI);
        times.addView(elapsed);
        times.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
        times.addView(remain);
        LinearLayout.LayoutParams tml = new LinearLayout.LayoutParams(-1, -2);
        tml.topMargin = Ui.dp(2);
        m.addView(times, tml);

        LinearLayout ctr = new LinearLayout(ctx);
        ctr.setGravity(Gravity.CENTER_VERTICAL);
        ctr.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        Ui.GlyphView prev = control(Glyphs.PREV), next = control(Glyphs.NEXT);
        play = control(Glyphs.PLAY);
        play.scale = 0.74f;
        ctr.setClipChildren(false);
        ctr.addView(prev, new LinearLayout.LayoutParams(0, Ui.dp(42), 1));
        ctr.addView(play, new LinearLayout.LayoutParams(0, Ui.dp(42), 1));
        ctr.addView(next, new LinearLayout.LayoutParams(0, Ui.dp(42), 1));
        prev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.media(0); } });
        play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.media(1); } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { host.media(2); } });
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = Ui.dp(2);
        m.addView(ctr, cl);

        volLine = new MusicUi.VolumeSlider(ctx);
        volLine.horizontal = true;
        volLine.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { host.setVolume(f); if (vol != null) vol.set(f); }
            @Override public void onRelease() { host.volumeDone(); }
        });
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, Ui.dp(22));
        vl.topMargin = Ui.dp(2);
        m.addView(volLine, vl);

        LinearLayout out = new LinearLayout(ctx);
        out.setGravity(Gravity.CENTER_VERTICAL);
        out.setPadding(Ui.dp(10), 0, Ui.dp(14), 0);
        GradientDrawable ob = new GradientDrawable();
        ob.setColor(0x2EFFFFFF);
        ob.setCornerRadius(Ui.dp(13));
        ob.setStroke(Math.max(1, Ui.dp(1)), 0x26FFFFFF);
        out.setBackground(ob);
        outIcon = new Ui.GlyphView(ctx, Glyphs.BT, 0xFFFFFFFF);
        outIcon.scale = 0.8f;
        out.addView(outIcon, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        outName = Ui.text(ctx, 12, 0xFFFFFFFF, Ui.SEMI);
        outName.setShadowLayer(0, 0, 0, 0);
        outName.setMaxWidth(Ui.dp(150));
        LinearLayout.LayoutParams onl = new LinearLayout.LayoutParams(-2, -2);
        onl.leftMargin = Ui.dp(6);
        out.addView(outName, onl);
        taps(out, new Runnable() { @Override public void run() { hide(); host.btSheet(); } }, null);
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-2, Ui.dp(26));
        ol.gravity = Gravity.CENTER_HORIZONTAL;
        ol.topMargin = Ui.dp(6);
        m.addView(out, ol);
        Ui.reach(out, m, 7);
        return m;
    }

    /** Time played / time left and the progress line, once a second while the Control Center is open. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (veil == null) return;
            time();
            veil.postDelayed(this, 1000);
        }
    };

    private void time() {
        if (line == null) return;
        boolean song = host.title() != null && host.title().length() > 0;
        long dur = song ? host.duration() : 0, pos = song ? host.position() : 0;
        if (dur > 0) {
            if (pos > dur) pos = dur;
            line.set(pos / (float) dur);
            elapsed.setText(MusicUi.time(pos));
            remain.setText("-" + MusicUi.time(dur - pos));
        } else {
            line.set(0);
            elapsed.setText(song ? MusicUi.time(pos) : "0:00");
            remain.setText(song ? "--:--" : "-0:00");
        }
    }

    /** The song's progress: a thick white line on a faint track; thicker while dragged, seeks on release. */
    private final class SongLine extends View {
        private float f;
        private boolean drag, drawn;
        private final Motion.Ease shown = new Motion.Ease(), grow = new Motion.Ease();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();

        SongLine(Context c) { super(c); bg.setColor(0x40FFFFFF); fg.setColor(0xF2FFFFFF); }

        void set(float v) { if (!drag && Math.abs(v - f) > 0.001f) { f = v; invalidate(); } }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (host.duration() <= 0) return false;
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                drag = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                Ui.grab(this, null, true, 1.05f);
            }
            f = Math.max(0f, Math.min(1f, e.getX() / Math.max(1, getWidth())));
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                drag = false;
                Ui.grab(this, null, false, 1f);
                if (a == MotionEvent.ACTION_UP) host.seek(f);
            }
            invalidate();
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            shown.to = Math.max(0f, Math.min(1f, f));
            if (!drawn) { shown.snap(shown.to); drawn = true; }
            grow.to = drag ? 1f : 0f;
            boolean more = shown.step(drag ? 38f : 11f);
            more |= grow.step(20f);
            if (more) postInvalidateOnAnimation();
            float w = getWidth(), cy = MusicUi.track(r, 0, w, getHeight(), Ui.dp(7), Ui.dp(10), grow.v), h = r.height(), rad = h / 2f;
            c.drawRoundRect(r, rad, rad, bg);
            float x = w * shown.v;
            fg.setColor(0xF2FFFFFF);
            if (shown.v > 0f) {
                r.right = Math.max(h, x);
                c.drawRoundRect(r, rad, rad, fg);
            }
            MusicUi.thumb(c, fg, Math.max(rad, Math.min(w - rad, x)), cy, h * 0.75f);
        }
    }

    private Ui.GlyphView control(int g) {
        Ui.GlyphView v = new Ui.GlyphView(ctx, g, 0xFFFFFFFF);
        v.scale = 0.52f;
        v.setClickable(true);
        Ui.pressable(v);
        return v;
    }

    /** iOS slider: white fill rising in a capsule, its coloured symbol near the foot. */
    private MusicUi.VolumeSlider slider(int glyph, int tint, MusicUi.VolumeSlider.Listener l) {
        MusicUi.VolumeSlider s = new MusicUi.VolumeSlider(ctx);
        s.glyph = glyph;
        s.tint = tint;
        s.setListener(l);
        return s;
    }

    private View capsule(MusicUi.VolumeSlider s) {
        FrameLayout f = new FrameLayout(ctx);
        s.zoomView = f;                                 // the whole glass capsule grows while you drag it
        glass(f, Ui.dp(U) / 2f);
        f.setClipToOutline(true);                       // the fill follows the capsule's round ends
        f.addView(s, new FrameLayout.LayoutParams(-1, -1));
        return f;
    }

    // ------------------------------------------------------------ switches

    private boolean wifiOn() {
        try { WifiManager w = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE); return w != null && w.isWifiEnabled(); }
        catch (Exception e) { return false; }
    }

    private void setWifi(boolean on) {
        try { ((WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE)).setWifiEnabled(on); } catch (Exception ignored) {}
        wifi.set(on, on ? "Turning On…" : "Off");
        wifi.view.postDelayed(new Runnable() { @Override public void run() { if (veil != null) refresh(); } }, 2500);
    }

    private boolean btOn() {
        try { BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter(); return a != null && a.isEnabled(); } catch (Exception e) { return false; }
    }

    private void setBt(boolean on) {
        try { BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter(); if (a != null) { if (on) a.enable(); else a.disable(); } } catch (Exception ignored) {}
        bt.set(on, on ? "Turning On…" : "Off");
        bt.view.postDelayed(new Runnable() { @Override public void run() { if (veil != null) refresh(); } }, 2500);
    }

    private boolean gpsOn() {
        try { LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE); return lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER); }
        catch (Exception e) { return false; }
    }

    /** Tap and long-press with the shared sink-and-spring feedback. */
    private static void taps(View v, final Runnable tap, final Runnable hold) {
        v.setClickable(true);
        Ui.pressable(v);
        v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { tap.run(); } });
        if (hold != null) v.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View x) { hold.run(); return true; }
        });
    }

    /** A frosted button that turns white when it is on: the white fades in over the glass, its symbol and words with it. */
    private final class Lit {
        /** 0 = off (glass), 1 = on (white). */
        float k;
        private final View view;
        private final Runnable paint;
        private final GradientDrawable white = white(Ui.dp(U) / 2f);
        private boolean on;
        private android.animation.ValueAnimator anim;

        Lit(View v, Runnable paint) {
            view = v;
            this.paint = paint;
            glass(v, Ui.dp(U) / 2f);
            white.setAlpha(0);
            v.setBackground(new LitGlass(v.getBackground(), white, Ui.dp(U) / 2f));
        }

        void set(boolean v) {
            if (v == on) return;
            on = v;
            if (anim != null) anim.cancel();
            if (!view.isAttachedToWindow()) { at(v ? 1f : 0f); return; }     // the panel isn't open yet: no show
            anim = android.animation.ValueAnimator.ofFloat(k, v ? 1f : 0f);
            anim.setDuration(200);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(android.animation.ValueAnimator a) { at((Float) a.getAnimatedValue()); }
            });
            anim.start();
        }

        private void at(float f) {
            k = f;
            white.setAlpha(Math.round(255 * f));
            paint.run();
        }
    }

    private static final class LitGlass extends android.graphics.drawable.LayerDrawable implements Ui.RoundRadius {
        private final float r;
        LitGlass(android.graphics.drawable.Drawable glass, android.graphics.drawable.Drawable white, float radius) {
            super(new android.graphics.drawable.Drawable[]{glass, white});
            r = radius;
        }
        @Override public float radius() { return r; }
    }

    /** iOS capsule switch: symbol, name and status ("Wi-Fi / iPhone"). White with a coloured symbol when on. */
    private final class Pill {
        final LinearLayout view = new LinearLayout(ctx);
        private final Ui.GlyphView icon;
        private final TextView name, status;
        private final int tint;
        private final Lit lit;

        Pill(int glyph, int tint, String label) {
            this.tint = tint;
            lit = new Lit(view, new Runnable() { @Override public void run() { paint(); } });
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(Ui.dp(28), 0, Ui.dp(22), 0);
            view.setContentDescription(label);
            icon = new Ui.GlyphView(ctx, glyph, 0xFFFFFFFF);
            icon.scale = 0.9f;
            view.addView(icon, new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40)));
            LinearLayout t = new LinearLayout(ctx);
            t.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1);
            tl.leftMargin = Ui.dp(18);
            view.addView(t, tl);
            name = Ui.text(ctx, 19, 0xFFFFFFFF, Ui.SEMI);
            name.setText(label);
            name.setShadowLayer(0, 0, 0, 0);
            t.addView(name);
            status = Ui.text(ctx, 16, 0xB3FFFFFF, Ui.REG);
            status.setShadowLayer(0, 0, 0, 0);
            t.addView(status);
            set(false, "");
        }

        void tap(Runnable t, Runnable hold) { taps(view, t, hold); }

        void set(boolean on, String what) {
            lit.set(on);
            status.setText(what);
            status.setVisibility(what == null || what.isEmpty() ? View.GONE : View.VISIBLE);
        }

        private void paint() {
            icon.color = Motion.mix(0xFFFFFFFF, tint, lit.k);
            icon.invalidate();
            name.setTextColor(Motion.mix(0xFFFFFFFF, 0xFF1C1C1E, lit.k));
            status.setTextColor(Motion.mix(0xB3FFFFFF, 0x991C1C1E, lit.k));
        }
    }

    /** iOS round button: frosted circle with a white symbol; white with a coloured symbol when on. */
    private final class Circle {
        final View view;
        private final Lit lit;

        Circle(final int glyph, final int tint, String name) {
            view = new View(ctx) {
                @Override protected void onDraw(Canvas c) {
                    float g = getWidth() * 0.38f;
                    Glyphs.draw(c, glyph, (getWidth() - g) / 2f, (getHeight() - g) / 2f, g, Motion.mix(0xFFFFFFFF, tint, lit.k));
                }
            };
            view.setContentDescription(name);
            lit = new Lit(view, new Runnable() { @Override public void run() { view.invalidate(); } });
        }

        void tap(Runnable t, Runnable hold) { taps(view, t, hold); }

        void on(boolean v) { lit.set(v); }
    }
}
