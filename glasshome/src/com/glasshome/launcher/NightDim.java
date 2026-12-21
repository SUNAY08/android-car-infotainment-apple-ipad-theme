package com.glasshome.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

/**
 * Dims the whole screen (over every app, Maps included) when it's dark outside.
 *
 * What diag-night.sh / diag-night2.sh showed on this unit: the light sensor sends apps nothing, and
 * Android's brightness setting doesn't reach the panel (the TW service drives the backlight itself).
 * So the dimming is a see-through black layer over everything that ignores touches, and "dark" is
 * sunset to sunrise (Glass Home's Automatic schedule), plus Android night mode / DAY_NIGHT / a light
 * sensor should any of them ever speak up.
 *
 * Safety: the layer is only shown while Glass Home KNOWS the reverse camera is off; the moment it is
 * on (or can't be told), the layer goes away so the camera picture is never darkened.
 */
final class NightDim {
    private static final String TAG = "GlassHome";
    private static final String PREF = "nightdim";
    static final String DAY_NIGHT = "cn.cardoor.variety.intent.action.DAY_NIGHT_RECEIVE";

    private static NightDim one;

    private final Context ctx;
    private final SharedPreferences p;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean dark, applied, reverseBoost;
    private View layer;
    private Boolean sensorDark, broadcastDark;
    private long sensorSince;
    private boolean sensorWant;

    static synchronized void start(Context c) {
        if (one != null) return;
        one = new NightDim(c.getApplicationContext());
    }

    static NightDim get(Context c) { start(c); return one; }

    private NightDim(Context c) {
        ctx = c;
        p = c.getSharedPreferences(PREF, 0);
        if (p.getBoolean("applied", false)) {             // the first version changed Android's brightness: put it back
            write(p.getInt("day", 255));
            p.edit().putBoolean("applied", false).apply();
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED);
        f.addAction(DAY_NIGHT);
        c.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                if (DAY_NIGHT.equals(i.getAction())) {
                    Log.i(TAG, "night: DAY_NIGHT broadcast " + dump(i.getExtras()));
                    Boolean d = readDayNight(i.getExtras());
                    if (d != null) broadcastDark = d;
                }
                evaluate("broadcast");
            }
        }, f);
        // the light sensor is a dummy on this unit; talk to it on a side thread so it can never freeze the screen
        final android.os.HandlerThread ht = new android.os.HandlerThread("glass-light");
        ht.start();
        new Handler(ht.getLooper()).post(new Runnable() {
            @Override public void run() {
                try {
                    SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
                    Sensor light = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_LIGHT);
                    Log.i(TAG, "night: light sensor " + (light == null ? "none" : light.getName()));
                    if (light != null) sm.registerListener(new SensorEventListener() {
                        @Override public void onSensorChanged(final SensorEvent e) {
                            final float lux = e.values[0];
                            h.post(new Runnable() { @Override public void run() { onLux(lux); } });
                        }
                        @Override public void onAccuracyChanged(Sensor x, int a) {}
                    }, light, SensorManager.SENSOR_DELAY_NORMAL, new Handler(ht.getLooper()));
                } catch (Throwable e) { Log.i(TAG, "night: sensor " + e); }
            }
        });
        // safety net: re-check every few seconds (reverse camera, missed broadcasts)
        h.post(new Runnable() {
            @Override public void run() {
                try { evaluate(null); } catch (Throwable t) { Log.i(TAG, "night: " + t); }
                h.postDelayed(this, applied ? 500 : 5000);      // fast while dimmed: reverse camera
            }
        });
        Log.i(TAG, "night: started, overlay allowed = " + canWrite());
    }

    // ------------------------------------------------------------ settings

    boolean enabled() { return p.getBoolean("on", true); }
    void setEnabled(boolean on) { p.edit().putBoolean("on", on).apply(); evaluate("setting"); }

    /** How much darker at night, in percent (85 % at most, so the screen never goes black). */
    int level() { return p.getInt("dim", 60); }
    void setLevel(int v) {
        p.edit().putInt("dim", Math.max(10, Math.min(85, v))).apply();
        evaluate("setting");
    }

    // ---- brightness slider (Home screen). The panel's real backlight belongs to the TW service and
    // ignores Android's brightness, so "brightness" here is how much of the see-through black layer is
    // taken away: 100 % = no layer. Day and night each remember their own value.

    /** 15..100 for the current time of day. */
    int brightness() {
        return dark && enabled() ? 100 - level() : p.getInt("dayBright", 100);
    }

    void setBrightness(int v) {
        v = Math.max(15, Math.min(100, v));
        if (dark && enabled()) p.edit().putInt("dim", Math.max(0, 100 - v)).apply();
        else p.edit().putInt("dayBright", v).apply();
        evaluate("slider");
    }

    /** How dark the layer should be now, 0..0.85. */
    private float alpha() {
        int dim = dark && enabled() ? level() : 100 - p.getInt("dayBright", 100);
        return Math.max(0f, Math.min(85, dim)) / 100f;
    }

    boolean isDark() { return dark; }

    private long shownAt;

    /** How dark (0..0.85) the layer makes what is under a window that was put up at 'since': 0 when the layer lies over it. */
    float under(long since) { return applied && shownAt < since ? alpha() : 0f; }

    boolean canWrite() { return android.os.Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx); }

    // ------------------------------------------------------------ signals

    private long lastLog;

    private void onLux(float lux) {
        long t = System.currentTimeMillis();
        if (t - lastLog > 3000) { lastLog = t; Log.i(TAG, "night: lux " + lux); }    // diag-night.sh reads these
        boolean want = sensorDark == null ? lux < 8 : sensorDark ? lux < 30 : lux < 8;   // hysteresis
        long now = System.currentTimeMillis();
        if (sensorDark == null) { sensorDark = want; evaluate("sensor"); return; }
        if (want != sensorWant) { sensorWant = want; sensorSince = now; return; }
        if (want != sensorDark && now - sensorSince > 4000) {           // must hold for 4 s (bridges, trees)
            sensorDark = want;
            Log.i(TAG, "night: light sensor " + lux + " lux -> " + (want ? "dark" : "light"));
            evaluate("sensor");
        }
    }

    private boolean uiNight() {
        int m = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return m == Configuration.UI_MODE_NIGHT_YES;
    }

    private static Boolean readDayNight(Bundle b) {
        if (b == null) return null;
        for (String k : b.keySet()) {
            Object v = b.get(k);
            String s = String.valueOf(v).toLowerCase(java.util.Locale.ROOT);
            String key = k.toLowerCase(java.util.Locale.ROOT);
            if (s.contains("night")) return true;
            if (s.contains("day")) return false;
            if (v instanceof Boolean) return key.contains("day") ? !(Boolean) v : (Boolean) v;
            if (v instanceof Integer) {
                int n = (Integer) v;
                if (key.contains("day")) return n == 0;
                return n != 0;
            }
        }
        return null;
    }

    private static String dump(Bundle b) {
        if (b == null) return "{}";
        StringBuilder s = new StringBuilder("{");
        for (String k : b.keySet()) s.append(k).append('=').append(b.get(k)).append(' ');
        return s.append('}').toString();
    }

    // ------------------------------------------------------------ the decision

    private void evaluate(String why) {
        boolean d = Theme.autoDark(System.currentTimeMillis()) || uiNight() || Boolean.TRUE.equals(broadcastDark) || Boolean.TRUE.equals(sensorDark);
        if (d != dark && why != null) Log.i(TAG, "night: " + (d ? "dark" : "light") + " (" + why + ", uiMode night=" + uiNight()
                + ", broadcast=" + broadcastDark + ", sensor=" + sensorDark + ")");
        dark = d;
        boolean safe = Safety.clear(ctx);                 // reverse camera known to be off
        // Android refuses taps on its own permission pop-ups ("Allow USB debugging?", app permissions) while
        // anything is drawn over them: step aside whenever one of those is in front
        String fg = Safety.lastForeground();
        boolean sysDialog = fg != null && (fg.equals("com.android.systemui") || fg.equals("com.android.packageinstaller")
                || fg.equals("com.google.android.packageinstaller") || fg.equals("com.android.permissioncontroller")      // Android 10+
                || fg.equals("com.google.android.permissioncontroller") || fg.equals("com.android.settings") || fg.equals("android"));
        boolean want = safe && !sysDialog && alpha() > 0.005f;
        if (want != applied) {
            applied = want;
            if (want) showLayer(); else hideLayer();
        } else if (want && layer != null) updateDim();
    }

    /**
     * Android 12+ throws away taps that go through another app's layer, unless the layer's WINDOW is at most 80 %
     * opaque (how see-through the view inside it is doesn't count). There the window carries the dimming.
     */
    private static final boolean WINDOW_DIMS = android.os.Build.VERSION.SDK_INT >= 31;
    private static final float MAX_WINDOW_ALPHA = 0.8f;

    private float windowAlpha() { return WINDOW_DIMS ? Math.min(MAX_WINDOW_ALPHA, alpha()) : 1f; }

    private void updateDim() {
        if (!WINDOW_DIMS) { layer.setAlpha(alpha()); return; }
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) layer.getLayoutParams();
        if (layer.getParent() == null || lp == null || lp.alpha == windowAlpha()) return;
        lp.alpha = windowAlpha();
        ((WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).updateViewLayout(layer, lp);
    }

    private void showLayer() {
        try {
            if (layer == null) {
                layer = new View(ctx);
                layer.setBackgroundColor(0xFF000000);
            }
            layer.setAlpha(WINDOW_DIMS ? 1f : alpha());
            if (layer.getParent() != null) return;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    android.os.Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.alpha = windowAlpha();
            lp.setTitle("GlassHome night dim");
            ((WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).addView(layer, lp);
            shownAt = android.os.SystemClock.elapsedRealtime();
            Log.i(TAG, "night: dim layer on (" + Math.round(alpha() * 100) + "%)");
        } catch (Exception e) {
            Log.i(TAG, "night: can't show dim layer (run install-test.sh once): " + e);
            applied = false;
        }
    }

    private void hideLayer() {
        try {
            if (layer != null && layer.getParent() != null) {
                ((WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).removeView(layer);
                Log.i(TAG, "night: dim layer off");
            }
        } catch (Exception ignored) {}
    }

    private int current() {
        try { return Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS); }
        catch (Exception e) { return -1; }
    }

    private void write(int v) {
        try {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, v);
            Log.i(TAG, "night: brightness -> " + v);
        } catch (Exception e) {
            Log.i(TAG, "night: can't set brightness (run install-test.sh once): " + e);
        }
    }
}
