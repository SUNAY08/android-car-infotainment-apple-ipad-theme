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
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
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
 *   Home  [your apps ...]  |  Dark Mode  Screensaver  Brightness  Volume  Apps
 *
 * The left part is yours: add apps from the Apps screen (long-press an app), remove one by
 * long-pressing it here. Navigation, Music and Phone start there and can be removed too.
 */
final class Dock extends FrameLayout {
    interface Listener {
        void pick(String key);
        void hold(String key);        // long-press on a fixed item (Dark Mode, Screensaver)
    }

    static final String HOME = "home", NAV = "sys:nav", MUSIC = "sys:music", PHONE = "sys:phone",
            DARK = "dark", STANDBY = "standby", BRIGHT = "bright", VOLUME = "volume", EQ = "eq", APPS = "apps", APP = "app:";
    /** Screen x (centre) of the item last tapped, so a pop-up can open right above it. */
    static float lastX;
    private static final String PREF = "dock", KEY = "items", DEFAULT = NAV + "," + MUSIC + "," + PHONE;
    private static final String OLD_CARPLAY = "carplay";     // CarPlay was removed: docks saved with it drop it
    /** One frame-aligned pop: 10 frames at 60 Hz. */
    private static final int POP_MS = 167;
    private static final android.view.animation.Interpolator EASE = new android.view.animation.DecelerateInterpolator(1.8f);
    static final int MAX_PINNED = 8;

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

    static List<String> pinned(Context c) {
        String s = c.getSharedPreferences(PREF, 0).getString(KEY, DEFAULT);
        List<String> l = new ArrayList<>();
        for (String k : s.split(",")) if (!k.isEmpty() && !l.contains(k) && !OLD_CARPLAY.equals(k)) l.add(k);
        return l;
    }

    private static void save(Context c, List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String k : l) { if (b.length() > 0) b.append(','); b.append(k); }
        c.getSharedPreferences(PREF, 0).edit().putString(KEY, b.toString()).apply();
        refreshAll();
    }

    static String appKey(ComponentName cn) { return APP + cn.flattenToShortString(); }
    static boolean has(Context c, ComponentName cn) { return pinned(c).contains(appKey(cn)); }

    static boolean add(Context c, ComponentName cn) {
        List<String> l = pinned(c);
        if (l.contains(appKey(cn))) return true;
        if (l.size() >= MAX_PINNED) {
            Toast.makeText(c, "The Dock is full: remove an app first (long-press it)", Toast.LENGTH_LONG).show();
            return false;
        }
        l.add(appKey(cn));
        save(c, l);
        return true;
    }

    static void remove(Context c, String key) {
        List<String> l = pinned(c);
        if (l.remove(key)) save(c, l);
    }

    static void reset(Context c) {
        c.getSharedPreferences(PREF, 0).edit().remove(KEY).remove("carplay_off").apply();
        refreshAll();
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
        shelf.removeAllViews();
        items.clear();
        // Latest Mac dock: a thin glass pill. Fill stays very light so the wallpaper reads through.
        shelf.setBackground(new Ui.Glass(Ui.dp(40), Theme.dark ? 0x1C000000 : 0x1EFFFFFF));
        List<String> keys = new ArrayList<>();
        keys.add(HOME);
        keys.addAll(pinned(c));
        keys.add(null);                                   // divider
        AudioFx.load(c);
        keys.addAll(Arrays.asList(DARK, STANDBY, BRIGHT, VOLUME, EQ, APPS));
        PackageManager pm = c.getPackageManager();
        int s = Math.round(tileW * HI);
        for (String k : keys) {
            if (k == null) {
                View d = new View(c);
                d.setBackgroundColor(Theme.dark ? 0x33FFFFFF : 0x4DFFFFFF);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Math.max(1, Ui.dp(1)), (int) tileW - Ui.dp(8));
                dl.leftMargin = Ui.dp(10);
                dl.rightMargin = Ui.dp(10);
                dl.bottomMargin = Ui.dp(16);
                shelf.addView(d, dl);
                continue;
            }
            Bitmap bmp;
            String name;
            if (k.startsWith(APP)) {
                ComponentName cn = ComponentName.unflattenFromString(k.substring(APP.length()));
                if (cn == null) continue;
                try { name = String.valueOf(pm.getActivityInfo(cn, 0).loadLabel(pm)); }
                catch (Exception e) { continue; }                 // uninstalled: just skip it
                bmp = Icons.get(c, cn, s);
            } else {
                bmp = sysTile(k, s);
                name = sysName(k);
                if (bmp == null) continue;
            }
            // Mac dock dot under the icon: the screen you're on, or a switch that is On (Equalizer, Night)
            boolean on = (EQ.equals(k) && AudioFx.on) || (DARK.equals(k) && Theme.dark);
            Item it = new Item(c, k, name, bmp, k.equals(selected) || on);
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
            case STANDBY: return "Screensaver";
            case BRIGHT: return "Brightness";
            case VOLUME: return "Volume";
            case EQ: return AudioFx.on ? "Equalizer: " + AudioFx.presetName() : "Equalizer: Off";
            case APPS: return "Apps";
        }
        return k;
    }

    /** Every dock glyph is an iOS app icon, including Home, Night and Brightness. */
    private static Bitmap sysTile(String k, int s) {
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
            case STANDBY: return standbyTile(s);
        }
        return null;
    }

    private static Bitmap app(int glyph, int color, int s) {
        return Theme.dark ? Icons.darkTile(glyph, color, s) : Icons.iosTile(glyph, color, s);
    }

    /** Screensaver: a small white clock on the same dark squircle as the iOS Clock icon. */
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
                if (at >= 0 && !away) {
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

    private void hold(final Item it) {
        if (it.key.equals(DARK) || it.key.equals(STANDBY)) { listener.hold(it.key); return; }
        if (it.key.equals(BRIGHT) || it.key.equals(VOLUME) || it.key.equals(EQ)) return;
        final Context c = getContext();
        PopupMenu m = new PopupMenu(c, it, Gravity.TOP);
        final boolean removable = !it.key.equals(HOME) && !it.key.equals(APPS) && !it.key.equals(BRIGHT) && !it.key.equals(VOLUME) && !it.key.equals(EQ);
        if (removable) m.getMenu().add(Menu.NONE, 1, 1, "Remove “" + it.name + "” from Dock");
        m.getMenu().add(Menu.NONE, 3, 2, "Add apps… (long-press an app in Apps)");
        List<String> now = pinned(c);
        for (String k : new String[]{NAV, MUSIC, PHONE}) if (!now.contains(k)) m.getMenu().add(Menu.NONE, 10 + Arrays.asList(NAV, MUSIC, PHONE).indexOf(k), 3, "Add " + sysName(k));
        m.getMenu().add(Menu.NONE, 2, 9, "Reset Dock");
        m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(MenuItem mi) {
                int id = mi.getItemId();
                if (id == 1) remove(c, it.key);
                else if (id == 2) reset(c);
                else if (id == 3) listener.pick(APPS);
                else if (id >= 10 && id <= 12) {
                    List<String> l = pinned(c);
                    if (l.size() >= MAX_PINNED) Toast.makeText(c, "The Dock is full", Toast.LENGTH_SHORT).show();
                    else { l.add(new String[]{NAV, MUSIC, PHONE}[id - 10]); save(c, l); }
                }
                return true;
            }
        });
        m.show();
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
        if (at != hover) {
            for (int i = 0; i < items.size(); i++) {
                float s = i == at ? 1f + MAX : 1f;
                items.get(i).animate().scaleX(s).scaleY(s).setDuration(POP_MS).setInterpolator(EASE).withLayer().start();
            }
        }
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
        for (Item it : items) it.animate().scaleX(1f).scaleY(1f).setDuration(POP_MS).setInterpolator(EASE).withLayer().start();
    }

    // ------------------------------------------------------------ one tile

    private static final class Item extends View {
        final String key, name;
        private final Bitmap bmp;
        private final boolean active;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();

        Item(Context c, String key, String name, Bitmap b, boolean active) {
            super(c);
            this.key = key;
            this.name = name;
            bmp = b;
            this.active = active;
            dot.setColor(Theme.dark ? 0xCCFFFFFF : 0xE6FFFFFF);
            setContentDescription(name);
            setTag("wx-dock");                          // the weather finds its tile: splashes, snow, lightning
        }

        private android.graphics.Path shape;
        private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shade = new Paint(Paint.FILTER_BITMAP_FLAG);
        { shade.setColor(0x8C000000); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            setPivotX(w / 2f);
            setPivotY(tilePx() + Ui.dp(2));             // grow upwards from the tile's foot
            float t = tileIn(w), x = (w - t) / 2f, y = tileTop(t);
            shape = Icons.squircle(x, y, t);              // the tile's own outline, for its shine
            shine.setShader(new LinearGradient(0, y, 0, y + t * 0.5f, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1, Ui.dp(1.2f)));
            rim.setShader(new LinearGradient(0, y, 0, y + t * 0.35f, 0x8CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }

        @Override protected void onDraw(Canvas c) {
            float t = tileIn(getWidth()), x = (getWidth() - t) / 2f, y = tileTop(t);
            dst.set(x, y, x + t, y + t);
            Ui.drawDepth(c, bmp, dst, p, shade);         // shine and a soft shadow in the tile's own shape
            if (active) c.drawCircle(getWidth() / 2f, y + t + Ui.dp(7), Ui.dp(2.4f), dot);
        }
    }

    static void addTo(ViewGroup screen, String selected, Listener l) {
        if (screen instanceof LinearLayout) {
            ((LinearLayout) screen).setClipChildren(false);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, heightPx());
            p.bottomMargin = Ui.dp(8);
            screen.addView(new Dock(screen.getContext(), selected, l), p);
        }
    }
}
