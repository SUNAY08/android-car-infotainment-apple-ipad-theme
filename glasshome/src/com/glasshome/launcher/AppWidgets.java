package com.glasshome.launcher;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Intent;
import android.content.res.Resources;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Widgets that come with other apps (Spotify, YouTube Music, Google...) on the home screen. Android first asks once whether
 * iPad Theme may show them; some then open their own settings page before they can be added.
 */
final class AppWidgets {
    static final String KEY = "aw:";
    static final int ASK = 4712, SET_UP = 4713;
    private static final int HOST = 0x6148;

    interface Added { void add(String key, AppWidgetProviderInfo info); }

    private final Activity a;
    private final Added added;
    private final AppWidgetManager manager;       // null: this unit has no app widgets
    private AppWidgetHost host;
    private boolean listening;

    AppWidgets(Activity a, Added added) {
        this.a = a;
        this.added = added;
        manager = AppWidgetManager.getInstance(a.getApplicationContext());
    }

    private AppWidgetHost host() {
        if (host == null) host = new AppWidgetHost(a.getApplicationContext(), HOST);
        return host;
    }

    static int id(String key) {
        try { return Integer.parseInt(key.substring(KEY.length())); } catch (RuntimeException e) { return AppWidgetManager.INVALID_APPWIDGET_ID; }
    }

    AppWidgetProviderInfo info(int id) {
        try { return manager == null ? null : manager.getAppWidgetInfo(id); } catch (RuntimeException e) { return null; }
    }

    String label(AppWidgetProviderInfo i) { return String.valueOf(i.loadLabel(a.getPackageManager())); }

    /** Every widget the apps on this unit offer, A to Z. */
    List<AppWidgetProviderInfo> offered() {
        List<AppWidgetProviderInfo> l = new ArrayList<>();
        try { if (manager != null) l.addAll(manager.getInstalledProviders()); } catch (RuntimeException ignored) {}
        final Collator col = Collator.getInstance();
        Collections.sort(l, new Comparator<AppWidgetProviderInfo>() {
            @Override public int compare(AppWidgetProviderInfo x, AppWidgetProviderInfo y) { return col.compare(label(x), label(y)); }
        });
        return l;
    }

    /** Updates arrive only while the home screen shows, and only if there is such a widget on it. */
    void listen(boolean on) {
        if (on == listening || manager == null) return;
        try {
            if (on) host().startListening(); else host().stopListening();
            listening = on;
        } catch (RuntimeException e) {                  // Android gives up on very large widget pictures
            android.util.Log.w("GlassHome", "widgets: " + e);
        }
    }

    // ------------------------------------------------------------ adding one: allowed? then its settings, then on the screen

    void pick(AppWidgetProviderInfo i) {
        int id = host().allocateAppWidgetId();
        boolean allowed = false;
        try { allowed = manager.bindAppWidgetIdIfAllowed(id, i.provider); } catch (RuntimeException ignored) {}
        if (allowed) { setUp(id); return; }
        Intent ask = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, i.provider);
        try {
            a.startActivityForResult(ask, ASK);
            pending = id;
        } catch (RuntimeException e) {                   // a unit without Android's "allow widgets" question
            forget(id);
            Toast.makeText(a, "This unit doesn't allow widgets from other apps", Toast.LENGTH_LONG).show();
        }
    }

    private int pending = AppWidgetManager.INVALID_APPWIDGET_ID;

    private void setUp(int id) {
        AppWidgetProviderInfo i = info(id);
        if (i == null) { forget(id); return; }
        if (i.configure == null) { added.add(KEY + id, i); return; }
        try {
            host().startAppWidgetConfigureActivityForResult(a, id, 0, SET_UP, null);
            pending = id;
        } catch (RuntimeException e) {
            forget(id);
            Toast.makeText(a, "This widget's settings page doesn't open", Toast.LENGTH_LONG).show();
        }
    }

    /** True if the answer was for a widget. */
    boolean onResult(int req, int res, Intent data) {
        if (req != ASK && req != SET_UP) return false;
        int id = data == null ? pending : data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pending);
        pending = AppWidgetManager.INVALID_APPWIDGET_ID;
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return true;
        if (res != Activity.RESULT_OK) forget(id);
        else if (req == ASK) setUp(id);
        else {
            AppWidgetProviderInfo i = info(id);
            if (i == null) forget(id); else added.add(KEY + id, i);
        }
        return true;
    }

    void forget(int id) {
        try { host().deleteAppWidgetId(id); } catch (RuntimeException ignored) {}
    }

    // ------------------------------------------------------------ showing one

    View make(String key, int pw, int ph) {
        int id = id(key), in = HomeWidgets.inset();
        FrameLayout f = new FrameLayout(a);
        AppWidgetProviderInfo i = info(id);
        View v = null;
        try {
            if (i != null) {
                AppWidgetHostView hv = host().createView(a.getApplicationContext(), id, i);
                // widgets lay themselves out in Android's own dp, not the theme's (see Fit)
                float d = Resources.getSystem().getDisplayMetrics().density;
                int w = Math.round((pw - 2 * in) / d), h = Math.round((ph - 2 * in) / d);
                hv.updateAppWidgetSize(null, w, h, w, h);
                v = hv;
            }
        } catch (RuntimeException e) {
            android.util.Log.w("GlassHome", "widget " + key + ": " + e);
        }
        if (v == null) {
            TextView t = Ui.text(a, 16, Ui.DIM, Ui.REG);
            t.setText("Widget not available");
            t.setGravity(Gravity.CENTER);
            t.setBackground(new Ui.Glass(Ui.dp(20)));
            v = t;
        }
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-1, -1);
        l.setMargins(in, in, in, in);
        f.addView(v, l);
        return f;
    }

    /** Any size from 2 x 1 up. */
    static int[][] sizes() {
        List<int[]> l = new ArrayList<>();
        for (int h = 1; h <= HomeLayout.ROWS; h++) for (int w = 2; w <= HomeLayout.COLS; w++) l.add(new int[]{w, h});
        return l.toArray(new int[0][]);
    }

    /** The size the app asks for, in squares of cw x ch pixels. */
    static int[] size(AppWidgetProviderInfo i, float cw, float ch) {
        int w = (int) Math.ceil(i.minWidth / Math.max(1f, cw)), h = (int) Math.ceil(i.minHeight / Math.max(1f, ch));
        return new int[]{Math.max(2, Math.min(HomeLayout.COLS, w)), Math.max(1, Math.min(HomeLayout.ROWS, h))};
    }
}
