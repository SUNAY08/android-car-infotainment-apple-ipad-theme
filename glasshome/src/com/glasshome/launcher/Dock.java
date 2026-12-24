package com.glasshome.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * macOS-style dock across the bottom of the screen. Slide a finger along it and the icons swell
 * under it with the name above, like the Mac; a dot marks the screen you are on.
 *
 *   Home  Navigation  Music  Phone  |  Dark Mode  Screensaver  Brightness  Volume  Equalizer  Apps
 *
 * That is how it starts. All of it can be changed while the home screen is edited (hold a finger on it): drag an icon to
 * move it, press its minus to take it off; "+ Add" there has everything that can be on it. Only Home always stays, as it
 * is the way back on units without a Home button.
 */
final class Dock extends FrameLayout {
    interface Listener {
        void pick(String key);
        void hold(String key);        // long-press on Dark Mode or Screensaver: their own page
        void edit();                  // long-press on anything else
    }

    static final String HOME = "home", NAV = "sys:nav", MUSIC = "sys:music", PHONE = "sys:phone",
            DARK = "dark", STANDBY = "standby", BRIGHT = "bright", VOLUME = "volume", EQ = "eq", APPS = "apps", AA = "androidauto", CARPLAY = "applecarplay", APP = "app:";
    /** Screen x (centre) of the item last tapped, so a pop-up can open right above it. */
    static float lastX;
    /** The line between two parts of the dock: it has a place in the order like the icons. */
    /** The Updates app: always on the home screen, never on the Dock, cannot be removed. */
    static final String UPDATES = "updates";
    /** Start Screen: pick your car (its badge or video plays when the car starts) or your own start video. */
    static final String STARTUP = "startscreen";
    private static final String LINE = "-";
    private static final String PREF = "dock", KEY = "order", DEFAULT_PINNED = NAV + "," + MUSIC + "," + PHONE;
    /** Until version 1.4 only the apps on the left were yours and saved. */
    private static final String OLD_KEY = "items", OLD_FIXED = DARK + "," + STANDBY + "," + BRIGHT + "," + VOLUME + "," + EQ + "," + APPS;
    private static final String OLD_CARPLAY = "carplay";     // CarPlay was removed: docks saved with it drop it
    /** One frame-aligned pop: 10 frames at 60 Hz. */
    private static final int POP_MS = 167;
    private static final android.view.animation.Interpolator EASE = new android.view.animation.DecelerateInterpolator(1.8f);
    private static final android.view.animation.Interpolator BACK = new android.view.animation.OvershootInterpolator(0.9f);
    private static final int MAX_ICONS = 15;

    /** Tile size: 90 px on the 1280 x 720 unit, scaled like everything else (see Fit), so a full dock fits any screen. */
    static int tilePx() { return Ui.dp(90); }
    /** With many apps pinned a place can be narrower than a tile: the tile gets smaller instead of running into its neighbour. */
    static float tileIn(int placeW) { return Math.min(tilePx(), placeW - Ui.dp(6)); }
    /** Top of a tile of size t inside its place: smaller ones sit in the middle of the row. */
    static float tileTop(float t) { return Ui.dp(2) + (tilePx() - t) / 2f; }
    static int heightPx() { return tilePx() + Ui.dp(40); }

    private static final float MAX = 0.42f;   // extra size right under the finger
    private static final float HI = 1.5f;     // tiles are drawn this much larger so magnified icons stay sharp
    private static final List<WeakReference<Dock>> ALL = new ArrayList<>();

    private final List<Item> items = new ArrayList<>();
    private final LinearLayout shelf;
    private final TextView tip;
    private final Listener listener;
    private final String selected;
    private final float tileW;

    Dock(Context c, String selected, Listener l) {
        super(c);
        listener = l;
        this.selected = selected;
        setClipChildren(false);
        setClipToPadding(false);
        tileW = tilePx();

        shelf = new LinearLayout(c);
        shelf.setOrientation(LinearLayout.HORIZONTAL);
        shelf.setGravity(Gravity.BOTTOM);
        shelf.setClipChildren(false);
        shelf.setClipToPadding(false);
        shelf.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), Ui.dp(2));
        Ui.lift(shelf, Ui.dp(40), 16);                     // the glass bar floats over the wallpaper
        LayoutParams sl = new LayoutParams(-1, -2);       // spans the whole bottom of the screen
        sl.gravity = Gravity.BOTTOM;
        sl.leftMargin = Ui.dp(10);                         // edge to edge: the whole width of the screen
        sl.rightMargin = Ui.dp(10);
        addView(shelf, sl);
        shelf.addOnLayoutChangeListener(moved);

        tip = Ui.text(c, 16, 0xFFFFFFFF, Ui.MED);
        tip.setBackground(new Ui.Glass(Ui.dp(10), 0x662C2C2E));
        tip.setPadding(Ui.dp(12), Ui.dp(4), Ui.dp(12), Ui.dp(5));
        tip.setAlpha(0f);
        tip.setElevation(0);
        addView(tip, new LayoutParams(-2, -2));

        populate();
        ALL.add(new WeakReference<>(this));
    }

    // ------------------------------------------------------------ what's on the dock

    /** The theme's own things that can be on the dock and, except Home, be taken off it. */
    static final String[] SYSTEM = {NAV, MUSIC, PHONE, AA, CARPLAY, APPS, STANDBY, DARK, BRIGHT, VOLUME, EQ};
    /** Those that are also "apps": in the App Library, and on the home screen if you want them there. */
    static final String[] SYSTEM_APPS = {AA, CARPLAY, STANDBY, DARK, BRIGHT, VOLUME, EQ, UPDATES, STARTUP};

    /** The "app" of one of the theme's own things. Not a real activity: MainActivity opens it itself. */
    static ComponentName systemApp(Context c, String key) { return new ComponentName(c.getPackageName(), key); }

    /** Which of the theme's own things this "app" is, or null for a real app. */
    static String system(ComponentName cn) {
        for (String k : SYSTEM_APPS) if (k.equals(cn.getClassName())) return k;
        return null;
    }

    static boolean isSystem(String key) { return Arrays.asList(SYSTEM).contains(key) || UPDATES.equals(key) || STARTUP.equals(key); }

    private static List<String> order(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences(PREF, 0);
        String s = p.getString(KEY, null);
        if (s == null) s = HOME + "," + p.getString(OLD_KEY, DEFAULT_PINNED) + "," + LINE + "," + OLD_FIXED;
        List<String> l = new ArrayList<>();
        for (String k : s.split(",")) if (!k.isEmpty() && !l.contains(k) && !OLD_CARPLAY.equals(k)) l.add(k);
        if (!l.contains(HOME)) l.add(0, HOME);
        return l;
    }

    private static void save(Context c, List<String> l) {
        write(c, l);
        refreshAll();
    }

    private static void write(Context c, List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String k : l) { if (b.length() > 0) b.append(','); b.append(k); }
        c.getSharedPreferences(PREF, 0).edit().putString(KEY, b.toString()).apply();
    }

    /** What an app is called in the saved dock and home screen. */
    static String appKey(ComponentName cn) {
        String k = system(cn);
        return k != null ? k : APP + cn.flattenToShortString();
    }

    static boolean has(Context c, String key) { return order(c).contains(key); }

    static boolean add(Context c, String key) {
        List<String> l = order(c);
        if (l.contains(key)) return true;
        int icons = 0;
        for (String k : l) if (!LINE.equals(k) && shown(c, k)) icons++;
        if (icons >= MAX_ICONS) {
            Toast.makeText(c, "The Dock is full: remove something from it first", Toast.LENGTH_LONG).show();
            return false;
        }
        int line = l.indexOf(LINE), last = l.indexOf(APPS) == l.size() - 1 ? l.size() - 1 : l.size();
        boolean control = !key.startsWith(APP) && !NAV.equals(key) && !MUSIC.equals(key) && !PHONE.equals(key);
        l.add(line < 0 || control ? last : line, key);       // apps before the line, the controls after it
        save(c, l);
        return true;
    }

    static void remove(Context c, String key) {
        List<String> l = order(c);
        if (!HOME.equals(key) && l.remove(key)) save(c, l);
    }

    static void reset(Context c) {
        c.getSharedPreferences(PREF, 0).edit().remove(KEY).remove(OLD_KEY).apply();
        refreshAll();
    }

    /** False for an app that isn't on the unit (any more): it keeps its place in case it comes back. */
    private static boolean shown(Context c, String key) {
        if (!key.startsWith(APP)) return true;
        try { c.getPackageManager().getActivityInfo(ComponentName.unflattenFromString(key.substring(APP.length())), 0); return true; }
        catch (Exception e) { return false; }
    }

    static void refreshAll() {
        for (int i = ALL.size() - 1; i >= 0; i--) {
            Dock d = ALL.get(i).get();
            if (d == null) ALL.remove(i); else d.populate();
        }
    }

    /** Dark mode switched: every dock redraws its tiles and glass. */
    static void rethemeAll() { refreshAll(); }

    private void populate() {
        Context c = getContext();
        drag = null;
        shelf.removeAllViews();
        items.clear();
        // Latest Mac dock: a thin glass pill. Fill stays very light so the wallpaper reads through.
        shelf.setBackground(new Ui.Glass(Ui.dp(40), Theme.dark ? 0x1C000000 : 0x1EFFFFFF));
        List<String> keys = new ArrayList<>();
        for (String k : order(c)) if (shown(c, k)) keys.add(k);
        AudioFx.load(c);
        PackageManager pm = c.getPackageManager();
        for (String k : keys) {
            if (LINE.equals(k)) {
                int at = keys.indexOf(k);
                if (at == 0 || at == keys.size() - 1) continue;       // nothing to divide
                View d = new View(c);
                d.setTag(LINE);
                d.setBackgroundColor(Theme.dark ? 0x33FFFFFF : 0x4DFFFFFF);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Math.max(1, Ui.dp(1)), (int) tileW - Ui.dp(8));
                dl.leftMargin = Ui.dp(10);
                dl.rightMargin = Ui.dp(10);
                dl.bottomMargin = Ui.dp(16);
                shelf.addView(d, dl);
                continue;
            }
            ComponentName cn = null;
            String name;
            if (k.startsWith(APP)) {
                cn = ComponentName.unflattenFromString(k.substring(APP.length()));
                if (cn == null) continue;
                try { name = String.valueOf(pm.getActivityInfo(cn, 0).loadLabel(pm)); }
                catch (Exception e) { continue; }                 // uninstalled: just skip it
            } else {
                if (!isSystem(k) && !HOME.equals(k)) continue;
                name = sysName(k);
            }
            // Mac dock dot under the icon: the screen you're on, or a switch that is On (Equalizer, Night)
            boolean on = (EQ.equals(k) && AudioFx.on) || (DARK.equals(k) && Theme.dark);
            Item it = new Item(c, k, cn, name, k.equals(selected) || on);
            it.open = k.equals(opened);
            it.badge = editing && !HOME.equals(k);
            items.add(it);
            shelf.addView(it, new LinearLayout.LayoutParams(0, (int) tileW + Ui.dp(16), 1));
        }
    }

    private static String sysName(String k) {
        switch (k) {
            case HOME: return "Home";
            case NAV: return "Navigation";
            case MUSIC: return "Music";
            case PHONE: return "Phone";
            case DARK: return Theme.dark ? "Dark Mode: On" : "Dark Mode: Off";
            case AA: return "Android Auto";
            case CARPLAY: return "CarPlay";
            case STANDBY: return "Screen Saver";
            case BRIGHT: return "Brightness";
            case VOLUME: return "Volume";
            case EQ: return AudioFx.on ? "Equalizer: " + AudioFx.presetName() : "Equalizer: Off";
            case APPS: return "Apps";
            case UPDATES: return "Updates";
            case STARTUP: return "Start Screen";
        }
        return k;
    }

    /** The plain name, without whether it is on. */
    static String name(String k) { return DARK.equals(k) ? "Dark Mode" : EQ.equals(k) ? "Equalizer" : sysName(k); }

    /** The theme's own tiles, once per size and appearance: all six docks share them (each used to paint and keep its own). */
    private static final java.util.HashMap<String, Bitmap> TILES = new java.util.HashMap<>();

    private static Bitmap tile(Context c, String k, ComponentName cn, int s) {
        if (cn != null) return Icons.get(c, cn, s);
        String key = k + "@" + s + Theme.dark;
        Bitmap b = TILES.get(key);
        if (b == null) TILES.put(key, b = sysTile(k, s));
        return b;
    }

    /** What is open above a dock icon right now (the volume or brightness slider): the icon is marked on every dock. */
    private static String opened;

    static void open(String key, boolean on) {
        opened = on ? key : null;
        for (WeakReference<Dock> r : ALL) {
            Dock d = r.get();
            if (d != null) for (Item it : d.items) if (it.key.equals(key)) { it.open = on; it.invalidate(); }
        }
    }

    /** Every dock glyph is an iOS app icon, including Home, Night and Brightness. */
    static Bitmap sysTile(String k, int s) {
        switch (k) {
            case NAV: return app(Glyphs.NAV, 0xFF0A84FF, s);
            case MUSIC: return app(Glyphs.MUSIC, 0xFFFA233B, s);
            case PHONE: return app(Glyphs.PHONE, 0xFF34C759, s);
            case HOME: return app(Glyphs.HOME, 0xFF007AFF, s);
            case APPS: return app(Glyphs.APPS4, 0xFF8E8E93, s);
            case DARK: return app(Glyphs.CRESCENT, 0xFF1C1C3A, s);
            case BRIGHT: return app(Glyphs.SUN, 0xFFFF9F0A, s);
            case VOLUME: return app(Glyphs.SPEAKER, 0xFF0A84FF, s);
            case EQ: return app(Glyphs.EQ, 0xFFFF453A, s);
            case AA: return aaTile(s);
            case CARPLAY: return cpTile(s);
            case STANDBY: return standbyTile(s);
            case UPDATES: return Icons.updatesTile(s);
            case STARTUP: return app(Glyphs.CAR, 0xFF5E5CE6, s);
        }
        return null;
    }

    private static Bitmap app(int glyph, int color, int s) {
        return Theme.dark ? Icons.darkTile(glyph, color, s) : Icons.iosTile(glyph, color, s);
    }

    /** Screensaver: a small white clock on the same dark squircle as the iOS Clock icon. */
    /** The Android Auto logo: a blue tent-triangle with a white navigation arrow (bare, no tile). */
    private static Bitmap aaTile(int s) {
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(s * 0.5f, s * 0.12f);
        tri.lineTo(s * 0.11f, s * 0.90f);
        tri.lineTo(s * 0.89f, s * 0.90f);
        tri.close();
        p.setShader(new LinearGradient(0, 0, s, 0, 0xFF177DE0, 0xFF54C7F5, Shader.TileMode.CLAMP));
        c.drawPath(tri, p);
        p.setShader(null);
        p.setColor(0xFFF5F6F8);
        android.graphics.Path arrow = new android.graphics.Path();
        arrow.moveTo(s * 0.5f, s * 0.40f);
        arrow.lineTo(s * 0.715f, s * 0.90f);
        arrow.lineTo(s * 0.5f, s * 0.75f);
        arrow.lineTo(s * 0.285f, s * 0.90f);
        arrow.close();
        c.drawPath(arrow, p);
        return b;
    }

    /** The CarPlay logo the user chose: a white open "C" and a play triangle on a green tile. */
    private static Bitmap cpTile(int s) {
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s, 0xFF57DE4E, 0xFF2EB42B, Shader.TileMode.CLAMP));
        c.drawPath(Icons.squircle(0, 0, s), p);
        p.setShader(null);
        p.setColor(0xFFF8F9FA);
        float cx = s * 0.455f, cy = s * 0.5f, r = s * 0.275f, sw = s * 0.085f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(sw);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), 40, 280, false, p);   // open C, facing right
        p.setStyle(Paint.Style.FILL);
        android.graphics.Path play = new android.graphics.Path();
        play.moveTo(s * 0.55f, s * 0.355f);
        play.lineTo(s * 0.55f, s * 0.645f);
        play.lineTo(s * 0.80f, s * 0.5f);
        play.close();
        c.drawPath(play, p);
        return b;
    }

    private static Bitmap standbyTile(int s) {
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s, 0xFF3A3A3C, 0xFF1C1C1E, Shader.TileMode.CLAMP));
        c.drawPath(Icons.squircle(0, 0, s), p);
        p.setShader(null);
        p.setColor(0xFFFFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(s * 0.055f);
        float cx = s / 2f, r = s * 0.24f;
        c.drawCircle(cx, cx, r, p);
        c.drawLine(cx, cx, cx, cx - r * 0.62f, p);
        c.drawLine(cx, cx, cx + r * 0.46f, cx + r * 0.2f, p);
        return b;
    }

    // ------------------------------------------------------------ touch: magnify, tap, long-press

    private int hover = -1, pressed = -1;
    private float downX, downY;
    private boolean held;
    /** A bouncing finger: the same icon again within this time is one tap, not two (open and shut, dark and light). */
    private static final long DOUBLE_MS = 280;
    private static String lastKey;
    private static long lastAt;

    private final Runnable holdCheck = new Runnable() {
        @Override public void run() {
            if (pressed < 0 || pressed >= items.size()) return;
            held = true;
            settle();
            hold(items.get(pressed));
        }
    };

    @Override public boolean onInterceptTouchEvent(MotionEvent e) { return true; }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (editing) { editTouch(e.getActionMasked(), x, y); return true; }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!overShelf(x, y)) return false;
                downX = x;
                downY = y;
                held = false;
                pressed = itemAt(x);
                getParent().requestDisallowInterceptTouchEvent(true);
                magnify(x);
                if (pressed >= 0) postDelayed(holdCheck, 550);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (held) return true;
                if (Math.abs(x - downX) > Ui.dp(14) || Math.abs(y - downY) > Ui.dp(14)) removeCallbacks(holdCheck);
                magnify(x);
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(holdCheck);
                if (held) return true;
                int at = itemAt(x);
                boolean away = y < -Ui.dp(120);           // dragged far up: cancel, like letting go off the Dock
                settle();
                long now = android.os.SystemClock.uptimeMillis();
                boolean twice = at >= 0 && items.get(at).key.equals(lastKey) && now - lastAt < DOUBLE_MS;
                if (at >= 0 && !away && !twice) {
                    lastKey = items.get(at).key;
                    lastAt = now;
                    int[] loc = new int[2];
                    getLocationOnScreen(loc);
                    lastX = loc[0] + centerOf(at);
                    listener.pick(items.get(at).key);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(holdCheck);
                settle();
                return true;
        }
        return true;
    }

    private void hold(Item it) {
        if (it.key.equals(DARK) || it.key.equals(STANDBY)) listener.hold(it.key);
        else listener.edit();
    }

    // ------------------------------------------------------------ changing it, while the home screen is edited

    private boolean editing;
    private Item drag;
    /** The finger went down on this icon's minus. */
    private Item removing;
    private float grab, dragX;
    /** Where the others were before the dragged icon changed places: they glide from there. */
    private java.util.HashMap<View, Integer> wasAt;

    void edit(boolean on) {
        if (editing == on) return;
        editing = on;
        removing = null;
        if (drag != null) { drag = null; save(getContext(), orderNow()); }
        settle();
        for (Item it : items) { it.badge = on && !HOME.equals(it.key); it.setRotation(0); it.invalidate(); }
        removeCallbacks(wiggle);
        if (on) post(wiggle);
    }

    private final Runnable wiggle = new Runnable() {
        @Override public void run() {
            if (!editing) return;
            double t = android.os.SystemClock.uptimeMillis() / 1000.0;
            for (int i = 0; i < items.size(); i++)
                items.get(i).setRotation(items.get(i) == drag ? 0 : (float) (Math.sin(t * 15 + i * 1.9) * 1.1));
            postDelayed(this, 33);
        }
    };

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(wiggle);
        removeCallbacks(holdCheck);
    }

    private void editTouch(int action, float x, float y) {
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                int at = overShelf(x, y) ? itemAt(x) : -1;
                if (at < 0) return;
                Item it = items.get(at);
                float left = shelf.getLeft() + it.getLeft(), t = tileIn(it.getWidth()), reach = Math.min(Ui.dp(32), t * 0.42f);
                boolean minus = it.badge && Math.abs(x - left - (it.getWidth() - t) / 2f - Ui.dp(6)) < reach
                        && Math.abs(y - shelf.getTop() - it.getTop() - tileTop(t) - Ui.dp(6)) < reach;
                downX = dragX = x;
                downY = y;
                if (minus) {
                    removing = it;
                    it.minusDown = true;
                    it.invalidate();
                    return;
                }
                drag = it;
                grab = x - left;
                it.setTranslationZ(Ui.dp(4));                    // over its neighbours
                it.animate().scaleX(1.12f).scaleY(1.12f).setDuration(POP_MS).start();
                break;
            }
            case MotionEvent.ACTION_MOVE:
                dragX = x;
                if (removing != null && (Math.abs(x - downX) > Ui.dp(16) || Math.abs(y - downY) > Ui.dp(16))) {
                    removing.minusDown = false;
                    removing.invalidate();
                }
                if (drag != null) follow();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                final Item it = removing, d = drag;
                removing = null;
                drag = null;
                if (it != null) { it.minusDown = false; it.invalidate(); }
                if (it != null && action == MotionEvent.ACTION_UP && Math.abs(x - downX) < Ui.dp(20) && Math.abs(y - downY) < Ui.dp(20))
                    remove(getContext(), it.key);
                if (d == null) return;
                write(getContext(), orderNow());
                d.animate().translationX(0).scaleX(1f).scaleY(1f).setDuration(180).withEndAction(new Runnable() {
                    @Override public void run() { if (drag == null) refreshAll(); }       // the docks of the other screens too
                }).start();
                break;
            }
        }
    }

    /** Puts the dragged icon under the finger; past the middle of its neighbour the two change places. */
    private void follow() {
        float left = dragX - grab - shelf.getLeft(), mid = left + drag.getWidth() / 2f;
        drag.setTranslationX(left - drag.getLeft());
        if (wasAt != null) return;                                // the last change isn't laid out yet
        int at = shelf.indexOfChild(drag), to = at;
        if (at + 1 < shelf.getChildCount() && mid > middle(shelf.getChildAt(at + 1))) to = at + 1;
        else if (at > 0 && mid < middle(shelf.getChildAt(at - 1))) to = at - 1;
        if (to == at) return;
        wasAt = new java.util.HashMap<>();
        for (int i = 0; i < shelf.getChildCount(); i++) wasAt.put(shelf.getChildAt(i), shelf.getChildAt(i).getLeft());
        ViewGroup.LayoutParams p = drag.getLayoutParams();
        shelf.removeViewAt(at);
        shelf.addView(drag, to, p);
    }

    private static float middle(View v) { return v.getLeft() + v.getWidth() / 2f; }

    private final OnLayoutChangeListener moved = new OnLayoutChangeListener() {
        @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (wasAt == null) return;
            for (int i = 0; i < shelf.getChildCount(); i++) {
                View c = shelf.getChildAt(i);
                Integer was = wasAt.get(c);
                if (c == drag || was == null || was == c.getLeft()) continue;
                c.setTranslationX(was - c.getLeft());
                c.animate().translationX(0).setDuration(180).setInterpolator(EASE).start();
            }
            wasAt = null;
            if (drag != null) drag.setTranslationX(dragX - grab - shelf.getLeft() - drag.getLeft());
        }
    };

    /** The order on screen, with the apps that aren't on the unit now kept where they were. */
    private List<String> orderNow() {
        List<String> now = new ArrayList<>(), old = order(getContext());
        for (int i = 0; i < shelf.getChildCount(); i++) {
            View v = shelf.getChildAt(i);
            now.add(v instanceof Item ? ((Item) v).key : LINE);
        }
        for (int i = 0; i < old.size(); i++) if (!now.contains(old.get(i))) now.add(Math.min(i, now.size()), old.get(i));
        items.clear();
        for (int i = 0; i < shelf.getChildCount(); i++) if (shelf.getChildAt(i) instanceof Item) items.add((Item) shelf.getChildAt(i));
        return now;
    }

    private boolean overShelf(float x, float y) {
        return x >= shelf.getLeft() - Ui.dp(10) && x <= shelf.getRight() + Ui.dp(10) && y >= shelf.getTop() - Ui.dp(10);
    }

    private float centerOf(int i) { Item it = items.get(i); return shelf.getLeft() + it.getLeft() + it.getWidth() / 2f; }

    private int itemAt(float x) {
        int best = -1;
        float bd = Float.MAX_VALUE;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float d = Math.abs(x - centerOf(i));
            if (d < bd && d <= it.getWidth() / 2f + Ui.dp(10)) { bd = d; best = i; }
        }
        return best;
    }

    /** Only the icon under the finger grows (its neighbours stay as they are), with a quick smooth pop. */
    private void magnify(float x) {
        int at = itemAt(x);
        float sAt = at >= 0 ? 1f + MAX : 1f;
        // no hardware layer here: it froze the icon at its small size and stretched that, so a pressed icon went blurry
        // and snapped back to sharp when it had settled
        if (at != hover) for (int i = 0; i < items.size(); i++) items.get(i).grow(i == at);
        if (at != hover) {
            hover = at;
            if (at < 0) tip.animate().alpha(0f).setDuration(100).start();
            else {
                tip.setText(items.get(at).name);
                tip.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
                tip.animate().alpha(1f).setDuration(120).start();
            }
        }
        if (at >= 0) {
            float cx = centerOf(at);
            float tx = Math.max(0, Math.min(getWidth() - tip.getMeasuredWidth(), cx - tip.getMeasuredWidth() / 2f));
            tip.setX(tx);
            tip.setY(shelf.getTop() - tileW * (sAt - 1f) - tip.getMeasuredHeight() - Ui.dp(14));
        }
    }

    private void settle() {
        hover = -1;
        tip.animate().alpha(0f).setDuration(120).start();
        for (Item it : items) it.grow(false);
    }

    // ------------------------------------------------------------ one tile

    private static final class Item extends View {
        final String key, name;
        private final ComponentName cn;
        private final boolean active;
        /** Something it opened is showing above it. */
        boolean open;
        /** Being edited: shows the minus that takes it off. */
        boolean badge;
        /** Finger is on this tile's minus: draw it lit and pressed. */
        boolean minusDown;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), light = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shade = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF dst = new RectF();
        /** The picture in exactly the size it has on screen (nothing is resampled), and a bigger one for while it is grown. */
        private Bitmap still, large;
        private boolean grown;
        private int size;
        private android.graphics.Path shape;
        private final Motion.Ease glow = new Motion.Ease(), mark = new Motion.Ease(), minus = new Motion.Ease();

        Item(Context c, String key, ComponentName cn, String name, boolean active) {
            super(c);
            this.key = key;
            this.cn = cn;
            this.name = name;
            this.active = active;
            shade.setColor(0x8C000000);
            light.setColor(0xFFFFFFFF);
            dot.setColor(Theme.dark ? 0xCCFFFFFF : 0xE6FFFFFF);
            mark.snap(active ? 1f : 0f);
            setContentDescription(name);
            setTag("wx-dock");                          // the weather finds its tile: splashes, snow, lightning
        }

        private float left() { return Math.round((getWidth() - size) / 2f); }

        private final Runnable loadLarge = new Runnable() {
            @Override public void run() { if (size > 0) large = tile(getContext(), key, cn, Math.round(size * HI)); }
        };

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            setPivotX(w / 2f);
            setPivotY(tilePx() + Ui.dp(2));             // grow upwards from the tile's foot
            size = Math.max(1, Math.round(tileIn(w)));
            still = tile(getContext(), key, cn, size);
            shape = Icons.squircle(left(), Math.round(tileTop(size)), size);
            removeCallbacks(loadLarge);
            postDelayed(loadLarge, 300);                // ready before the first touch, without slowing the page's opening
        }

        /** Swells under the finger and lights up; springs back when let go. */
        void grow(boolean on) {
            if (on == grown && !on) return;
            glow.to = on ? 1f : 0f;
            if (on) {
                grown = true;
                if (large == null) loadLarge.run();
                animate().scaleX(1f + MAX).scaleY(1f + MAX).setDuration(POP_MS).setInterpolator(EASE).withEndAction(null).start();
            } else {
                animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(BACK).withEndAction(new Runnable() {
                    @Override public void run() { if (glow.to == 0f) { grown = false; invalidate(); } }
                }).start();
            }
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            if (still == null) return;
            mark.to = active || open ? 1f : 0f;
            minus.to = minusDown ? 1f : 0f;
            boolean more = glow.step(glow.to > 0f ? 30f : 12f);
            more |= mark.step(14f);
            more |= minus.step(24f);
            if (more) postInvalidateOnAnimation();
            float x = left(), y = Math.round(tileTop(size));
            dst.set(x, y, x + size, y + size);
            Ui.drawDepth(c, grown && large != null ? large : still, dst, p, shade);   // shine and a soft shadow in the tile's own shape
            if (glow.v > 0f) {
                light.setAlpha(Math.round(46 * glow.v));
                c.drawPath(shape, light);
            }
            if (mark.v > 0f) c.drawCircle(getWidth() / 2f, y + size + Ui.dp(7), Ui.dp(2.4f) * mark.v, dot);
            if (badge) HomeGrid.minus(c, x + Ui.dp(6), y + Ui.dp(6), minus.v);
        }
    }

    static Dock addTo(LinearLayout screen, String selected, Listener l) {
        screen.setClipChildren(false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, heightPx());
        p.bottomMargin = Ui.dp(8);
        Dock d = new Dock(screen.getContext(), selected, l);
        screen.addView(d, p);
        return d;
    }
}
