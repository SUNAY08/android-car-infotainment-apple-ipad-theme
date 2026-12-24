package com.glasshome.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Unified screen brightness for Glass Home.
 *
 * One logical level runs from -39 (lowest safe setting) through 1..100 (real Android/MCU system brightness)
 * and on to 125 (theme brightening above the normal range):
 *
 *  - Below 1%: system/MCU brightness stays at its minimum (raw 1, never 0) and the theme's RGB output is
 *    dimmed smoothly with a colour matrix down to a safe 60% floor. Nothing is painted on top, so text, icons,
 *    buttons, maps and brightness controls keep their contrast and stay reachable.
 *  - 1%..100%: the slider drives real system brightness: Android's Settings.System.SCREEN_BRIGHTNESS from
 *    raw 1 up to the maximum the unit supports, or the Topway MCU's 1..10 backlight steps. Hardware step 0
 *    is never written.
 *  - Above 100%: the panel stays at its maximum and the theme's RGB output is scaled smoothly from 100% up
 *    to 125%, brightening backgrounds, icons and UI without an overlay or a sudden jump at 100%.
 *
 * Day and night can each keep their own level. "Night brightness (after sunset)" and optional
 * headlight-linked brightness (using the vehicle's real MCU headlight/night signal only, never a clock or
 * light-sensor guess) select the night level through the same mechanism.
 *
 * Any external change (Android Settings, a brightness widget, the factory knob/MCU) is observed so every
 * Glass Home brightness indicator stays in sync.
 */
final class NightDim {
    private static final String TAG = "GlassHome";
    private static final String PREF = "nightdim";
    static final String DAY_NIGHT = "cn.cardoor.variety.intent.action.DAY_NIGHT_RECEIVE";

    /** Logical slider range: below 1% safely dims the theme; above 100% safely brightens the theme. */
    static final int MIN_LEVEL = -39;
    static final int NORMAL_MIN = 1;
    static final int NORMAL_MAX = 100;
    static final int MAX_LEVEL = 125;

    /** Theme RGB output range: 60% safe floor below 1%, 100% in the normal range, 125% maximum above 100%. */
    static final float MIN_THEME_FACTOR = 0.60f;
    static final float MAX_THEME_FACTOR = 1.25f;

    /** System/MCU brightness never goes below raw 1 (absolute 0 can blank the panel). */
    private static final int MIN_RAW = 1;
    private static final int FALLBACK_MAX_RAW = 255;
    private static final int MAX_SANE_RAW = 65535;
    private static final int UNIT_SCALE_LIMIT = 10;
    private static final int MIN_UNIT_STEP = 1;

    private static final int ANIM_SLIDER_MS = 110;
    private static final int ANIM_SWITCH_MS = 480;

    private static final String HL_NIGHT = "net.easyconn.navi.night";
    private static final String HL_DAYTIME = "net.easyconn.navi.daytime";
    private static final String HL_CHECK = "net.easyconn.navi.checkstatus";

    /** Clamp a logical brightness level to the full unified range. */
    static int clampLevel(int level) { return Math.max(MIN_LEVEL, Math.min(MAX_LEVEL, level)); }

    /** Slider position 0..1 for a logical brightness level (left end = MIN_LEVEL). */
    static float sliderValue(int level) {
        int l = clampLevel(level);
        return (l - MIN_LEVEL) / (float) (MAX_LEVEL - MIN_LEVEL);
    }

    /** Logical brightness level for a slider position 0..1 (right end = MAX_LEVEL). */
    static int levelFromSlider(float f) {
        float x = Float.isNaN(f) ? 0f : Math.max(0f, Math.min(1f, f));
        return clampLevel(Math.round(MIN_LEVEL + x * (MAX_LEVEL - MIN_LEVEL)));
    }

    /** Text shown by brightness readouts: actual percentage, or the theme output in the safe dim zone. */
    static String label(int level) {
        int l = clampLevel(level);
        if (l >= NORMAL_MIN) return l + "%";
        return "Dim " + Math.round(themeFactorFor(l) * 100f) + "%";
    }

    /** Real system/MCU percentage for a logical level: 1..100, fixed at the ends outside the normal range. */
    static int systemPercentFor(int level) {
        int l = clampLevel(level);
        if (l <= NORMAL_MIN) return NORMAL_MIN;
        if (l >= NORMAL_MAX) return NORMAL_MAX;
        return l;
    }

    /** Theme RGB factor for a logical level: 0.60..1.00 below 1%, 1.00 in 1..100%, 1.00..1.25 above 100%. */
    static float themeFactorFor(int level) {
        int l = clampLevel(level);
        if (l < NORMAL_MIN) {
            float t = (l - MIN_LEVEL) / (float) (NORMAL_MIN - MIN_LEVEL);
            return MIN_THEME_FACTOR + t * (1f - MIN_THEME_FACTOR);
        }
        if (l > NORMAL_MAX) {
            return 1f + (l - NORMAL_MAX) * (MAX_THEME_FACTOR - 1f) / (MAX_LEVEL - NORMAL_MAX);
        }
        return 1f;
    }

    interface Listener { void onBrightness(int level); }
    interface DimListener { void onThemeDim(float factor); }

    private static NightDim one;

    private final Context ctx;
    private final SharedPreferences p;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final List<WeakReference<Listener>> listeners = new ArrayList<>();
    private final List<WeakReference<DimListener>> dimListeners = new ArrayList<>();
    private boolean dark;                       // automatic time / UI / sensor night (separate from headlights)
    private Boolean sensorDark, broadcastDark;
    private long sensorSince;
    private boolean sensorWant;
    private int maxRaw = FALLBACK_MAX_RAW;      // real maximum SCREEN_BRIGHTNESS supported by this unit
    private int cachedRaw = -1;                 // last known raw setting (1..maxRaw)
    private int cachedSysPct = 100;             // actual system/MCU brightness percentage last applied/known
    private int logicalLevel = 100;             // current logical level (MIN_LEVEL..MAX_LEVEL)
    private float themeFactorCurrent = 1f, themeFactorTarget = 1f;
    private android.animation.ValueAnimator themeAnim;

    // Headlight signal (Topway MCU frame 516 -> com.tw.service.xt broadcasts). Real vehicle signal only.
    private boolean headlightSeen;              // true once the vendor service has reported a state
    private boolean headlightNight;             // true = parking/headlights ON (night), false = daytime
    private boolean hasTwService;
    private int headlightAttempts;

    // The unit's own brightness service (Topway MCU models): see UnitLight.java.
    private final UnitLight unit;
    private boolean unitMcu;                    // confirmed: the panel is driven by the MCU, steps 1..unitMax
    private int unitMax = 10;
    private int unitValue = -1;                 // last MCU step we sent or heard
    private long unitWriteAt;
    private int unitWriteStep = -1;
    /**
     * The MCU processes brightness frames one at a time and echoes each one back up to a second or more later.
     * A fast slider drag can queue a dozen steps, so remember every sent step until its echo arrives (or expires)
     * and only query the hardware once the echo stream has gone quiet.
     */
    private static final int SENT_HISTORY = 32;
    private static final long MCU_ECHO_WINDOW_MS = 60000;
    private static final long MCU_QUIET_MS = 3200;
    private static final class SentStep {
        final int step;
        final long at;
        boolean echoed;
        SentStep(int step, long at) { this.step = step; this.at = at; }
    }
    private final List<SentStep> sentSteps = new ArrayList<>();
    private long lastUnitEventAt;
    private int unitVerifyAttempts;
    private boolean unitRefreshPending;
    private int lastRefreshStep = -1;
    private String lastError;                   // why the last brightness write failed ("unit-brightness" / "settings")

    static synchronized void start(Context c) {
        if (one != null) return;
        one = new NightDim(c.getApplicationContext());
    }

    static NightDim get(Context c) { start(c); return one; }

    private NightDim(Context c) {
        ctx = c;
        p = c.getSharedPreferences(PREF, 0);
        unit = new UnitLight(ctx, new UnitLight.Callback() {
            @Override public void onUnitLight(int value, int max) { onUnitLightEvent(value, max); }
        });
        boolean unitService = unit.start();
        try {
            ctx.getPackageManager().getPackageInfo("com.tw.service.xt", 0);
            hasTwService = true;
        } catch (Throwable ignored) { hasTwService = false; }

        // Ask Android for the real brightness ceiling when the platform exposes it (Android 9+); fall back
        // to the 0..255 scale used by older units, or to an already higher stored value on custom ROMs.
        int initialObserved = readRawSetting();
        int discovered = discoverMaxRaw();
        maxRaw = (initialObserved > discovered && initialObserved <= MAX_SANE_RAW) ? initialObserved : discovered;

        if (p.getBoolean("applied", false)) {             // an old version changed Android's brightness: put it back
            try {
                int restore = clampRaw(p.getInt("day", maxRaw));
                Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, restore);
            } catch (Throwable ignored) {}
            p.edit().putBoolean("applied", false).apply();
        }

        int observedRaw = readRawSetting();
        int curRaw = clampRaw(observedRaw);
        int curPct = rawToSystemPercent(curRaw);
        cachedRaw = curRaw;
        cachedSysPct = curPct;
        dark = Theme.autoDark(System.currentTimeMillis()) || uiNight();

        // Migrate the old "dim" (amount darker, 0..100) night preference to a full-range night brightness.
        if (!p.contains("nightBright")) {
            int oldDim = Math.max(0, Math.min(100, p.getInt("dim", 60)));
            p.edit().putInt("nightBright", clampLevel(100 - oldDim)).apply();
        }
        int last = p.getInt("lastSys", -1);
        if (!p.contains("dayBright")) {
            p.edit().putInt("dayBright", curPct).apply();
        } else if (last >= 0 && last != curPct) {
            // changed outside Glass Home while it wasn't running: adopt the current system level
            if (dark && enabled()) p.edit().putInt("nightBright", curPct).apply();
            else p.edit().putInt("dayBright", curPct).apply();
        }
        // keep saved values inside the full logical range
        p.edit().putInt("dayBright", clampLevel(p.getInt("dayBright", curPct)))
                .putInt("nightBright", clampLevel(p.getInt("nightBright", 40)))
                .putInt("lastSys", curPct).apply();

        logicalLevel = targetLogical();
        themeFactorTarget = themeFactorFor(logicalLevel);
        themeFactorCurrent = themeFactorTarget;

        try {
            ctx.getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, brightnessObserver);
        } catch (Throwable t) { Log.w(TAG, "brightness observer: " + t); }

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

        // Real vehicle headlight/parking-light signal: com.tw.service.xt receives MCU frame 516 and broadcasts
        // net.easyconn.navi.night / daytime. There is no sticky broadcast, so ask the running service for the
        // current state when we start (it answers with the same broadcast).
        try {
            IntentFilter hf = new IntentFilter(HL_NIGHT);
            hf.addAction(HL_DAYTIME);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context x, Intent i) {
                    String a = i == null ? null : i.getAction();
                    if (HL_NIGHT.equals(a)) onHeadlightSignal(true);
                    else if (HL_DAYTIME.equals(a)) onHeadlightSignal(false);
                }
            }, hf);
            Log.i(TAG, "headlight: listening for " + HL_NIGHT + " / " + HL_DAYTIME);
        } catch (Throwable t) { Log.w(TAG, "headlight receiver: " + t); }
        if (!hasTwService) Log.i(TAG, "headlight: com.tw.service.xt not installed; vehicle signal unavailable");
        h.postDelayed(headlightAsk, 600);
        h.postDelayed(headlightAsk, 2200);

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

        // Apply saved target promptly when there is no MCU service; on MCU units the first UnitLight
        // callback (below) reconciles with the hardware level first.
        if (!unitService) h.post(new Runnable() {
            @Override public void run() { if (!unitMcu) applyTarget("startup", false); }
        });
        // safety net: re-check every few seconds (missed broadcasts, time passing into night / day)
        h.post(new Runnable() {
            @Override public void run() {
                try {
                    evaluate(null);
                    if (hasTwService && !headlightSeen && headlightAttempts < 6) {
                        headlightAttempts++;
                        headlightAsk.run();
                    }
                } catch (Throwable t) { Log.i(TAG, "night: " + t); }
                h.postDelayed(this, 5000);
            }
        });
        Log.i(TAG, "brightness: started, system=" + observedRaw + " (clamped " + curRaw + ", " + curPct
                + "%), maxRaw=" + maxRaw + ", logical=" + logicalLevel + " (" + label(logicalLevel)
                + "), theme=" + themeFactorCurrent + ", can write=" + canWrite() + ", headlight="
                + (hasTwService ? "checking" : "unavailable"));
    }

    private int discoverMaxRaw() {
        int max = 0;
        try {
            Object pm = ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                Method m = pm.getClass().getMethod("getMaximumScreenBrightnessSetting");
                Object v = m.invoke(pm);
                if (v instanceof Integer) max = (Integer) v;
            }
        } catch (Throwable ignored) {}
        if (max < MIN_RAW) {
            try {
                int id = ctx.getResources().getIdentifier(
                        "config_screenBrightnessSettingMaximum", "integer", "android");
                if (id > 0) max = ctx.getResources().getInteger(id);
            } catch (Throwable ignored) {}
        }
        if (max < MIN_RAW) max = FALLBACK_MAX_RAW;
        return Math.min(MAX_SANE_RAW, max);
    }

    private final Runnable headlightAsk = new Runnable() {
        @Override public void run() {
            if (!hasTwService) return;
            try {
                ctx.sendBroadcast(new Intent(HL_CHECK));
                Log.i(TAG, "headlight: asked " + "com.tw.service.xt for current state");
            } catch (Throwable t) { Log.w(TAG, "headlight query: " + t); }
        }
    };

    private final ContentObserver brightnessObserver = new ContentObserver(h) {
        @Override public void onChange(boolean selfChange) { onChange(selfChange, null); }
        @Override public void onChange(boolean selfChange, Uri uri) {
            int observed = readRawSetting();
            int raw = clampRaw(observed);
            if (raw == cachedRaw && observed == raw) return;
            boolean unsafe = observed < MIN_RAW || observed > maxRaw;
            cachedRaw = raw;
            int pct = rawToSystemPercent(raw);
            int logical = unsafe && observed < MIN_RAW ? NORMAL_MIN : clampLevel(pct);
            saveLogical(logical);
            Log.i(TAG, "brightness: system changed externally -> raw " + observed + " (using " + raw + ", " + pct
                    + "%), logical " + logical + " (" + label(logical) + ")"
                    + (unsafe ? " [restoring safe range]" : "") + (unitMcu ? " (unit)" : ""));
            applyLogical(logical, "system-external", ANIM_SLIDER_MS);
        }
    };

    /** Saves the active day/night logical level (and puts the day/night label into the right slot). */
    private void saveLogical(int level) {
        level = clampLevel(level);
        if (nightActive()) p.edit().putInt("nightBright", level).apply();
        else p.edit().putInt("dayBright", level).apply();
        p.edit().putInt("lastSys", systemPercentFor(level)).apply();
    }

    // ------------------------------------------------------------ the unit's own MCU brightness

    /** MCU steps are 1..unitMax; step 0 can blank this panel and is never sent or kept. */
    private int stepForSystemPercent(int pct) {
        int max = Math.max(MIN_UNIT_STEP, unitMax);
        int p = Math.max(NORMAL_MIN, Math.min(NORMAL_MAX, pct));
        int step = Math.round(p * max / 100f);
        return Math.max(MIN_UNIT_STEP, Math.min(max, step));
    }

    private int systemPercentForStep(int step) {
        int max = Math.max(MIN_UNIT_STEP, unitMax);
        int s = Math.max(MIN_UNIT_STEP, Math.min(max, step));
        return Math.max(NORMAL_MIN, Math.min(NORMAL_MAX, Math.round(s * 100f / max)));
    }

    /** A raw Settings mirror for an MCU step, kept at least at the raw value for MCU step 1. */
    private int mirrorRawFor(int sysPct) {
        int raw = systemPercentToRaw(sysPct);
        int minForStep = (int) Math.ceil(maxRaw / (double) Math.max(MIN_UNIT_STEP, unitMax));
        return Math.max(MIN_RAW, Math.min(maxRaw, Math.max(raw, minForStep)));
    }

    private boolean sendMcu(int step) {
        step = Math.max(MIN_UNIT_STEP, Math.min(Math.max(MIN_UNIT_STEP, unitMax), step));
        long now = SystemClock.elapsedRealtime();
        unitWriteAt = now;
        unitWriteStep = step;
        boolean sent = unit != null && unit.set(step);
        unitValue = sent ? step : -1;
        if (sent) {
            pruneEchoes(now);
            if (sentSteps.size() >= SENT_HISTORY) sentSteps.remove(0);
            sentSteps.add(new SentStep(step, now));
            unitVerifyAttempts = 0;
            lastRefreshStep = -1;
            scheduleUnitVerify();
        }
        Log.i(TAG, "brightness: unit MCU -> step " + step + "/" + unitMax + (sent ? "" : " (not sent)"));
        if (!sent) {
            lastError = "unit-brightness";
            if (unit != null) unit.start();
        }
        return sent;
    }

    private void pruneEchoes(long now) {
        for (Iterator<SentStep> it = sentSteps.iterator(); it.hasNext(); ) {
            if (now - it.next().at > MCU_ECHO_WINDOW_MS) it.remove();
        }
    }

    /** True when step matches a still-pending MCU command we sent (and marks that echo as received). */
    private boolean consumeEcho(int step, long now) {
        pruneEchoes(now);
        int idx = -1;
        for (int i = 0; i < sentSteps.size(); i++) {
            SentStep s = sentSteps.get(i);
            if (!s.echoed && s.step == step) { idx = i; break; }
        }
        if (idx < 0) return false;
        // The vendor service processes our commands in order. Once an echo for a newer command arrives, any
        // older command that never echoed was coalesced or dropped by the service and will not answer; mark it
        // answered too so one missing intermediate echo can't hold the queue open through all retry cycles.
        for (int i = 0; i <= idx; i++) sentSteps.get(i).echoed = true;
        return true;
    }

    private int pendingEchoCount(long now) {
        pruneEchoes(now);
        int n = 0;
        for (SentStep s : sentSteps) if (!s.echoed) n++;
        return n;
    }

    /** True when step was one of our commands recently (even if its first echo already arrived). */
    private boolean wasRecentlySent(int step, long now) {
        pruneEchoes(now);
        for (SentStep s : sentSteps) if (s.step == step) return true;
        return false;
    }

    /** Asks the unit for its real brightness once no command echo has arrived for a while. */
    private void scheduleUnitVerify() {
        h.removeCallbacks(unitRecheck);
        h.postDelayed(unitRecheck, MCU_QUIET_MS);
    }

    /**
     * Mirrors a raw Android brightness value so Android's own slider, settings and other apps stay in step with
     * the MCU. Writes only when the value really differs: an unnecessary Settings write makes the vendor lights
     * HAL touch /sys/class/backlight/tw and can bounce another MCU event straight back at us.
     */
    private boolean writeSettingMirror(int raw) {
        raw = clampRaw(raw);
        try {
            int observed = readRawSetting();
            boolean manual = Settings.System.getInt(ctx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL;
            if (observed == raw && manual) {
                cachedRaw = raw;
                return true;
            }
            if (!manual) {
                Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            }
            boolean ok = observed == raw || Settings.System.putInt(ctx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, raw);
            int now = readRawSetting();
            cachedRaw = clampRaw(now);                     // our own observer must not treat this as an external change
            return ok && now >= MIN_RAW;
        } catch (Throwable e) {
            Log.w(TAG, "brightness: can't mirror system brightness: " + e);
            return false;
        }
    }

    private boolean writeMcuPercent(int sysPct) {
        sysPct = Math.max(NORMAL_MIN, Math.min(NORMAL_MAX, sysPct));
        int step = stepForSystemPercent(sysPct);
        int actual = systemPercentForStep(step);
        boolean sent = unitValue == step || sendMcu(step);
        boolean mirror = false;
        if (canWrite()) mirror = writeSettingMirror(mirrorRawFor(actual));
        cachedSysPct = actual;
        cachedRaw = clampRaw(readRawSetting());
        p.edit().putInt("lastSys", actual).apply();
        Log.i(TAG, "brightness: unit -> " + actual + "% (step " + step + "/" + unitMax + "), system=" + cachedRaw
                + ", sent=" + sent + ", mirror=" + mirror);
        if (sent) lastError = null;
        return sent;
    }

    private final Runnable unitRecheck = new Runnable() {
        @Override public void run() {
            if (!unitMcu || unit == null) return;
            long now = SystemClock.elapsedRealtime();
            long left = Math.max(unitWriteAt, lastUnitEventAt) + MCU_QUIET_MS - now;
            if (left > 0) {
                h.postDelayed(this, left + 30);
                return;
            }
            if (unitVerifyAttempts >= 10) {                // queue still stuck: accept the service's last snapshot
                int snapshot = lastRefreshStep;
                sentSteps.clear();
                unitRefreshPending = false;
                unitVerifyAttempts = 0;
                if (snapshot >= 0 && snapshot != unitValue) adoptUnitHardware(snapshot, unitMax);
                return;
            }
            unitVerifyAttempts++;
            unitRefreshPending = true;
            unit.refresh();                                // ask again even if the vendor service thinks nothing changed
        }
    };

    /** The unit's service reported its current brightness (max=10 means the MCU backlight steps 0..10). */
    private void onUnitLightEvent(int value, int max) {
        if (max <= 0 || value < 0) return;
        if (max > UNIT_SCALE_LIMIT) {                       // not an MCU unit: Settings.System is the real path
            if (unitMcu) Log.i(TAG, "brightness: unit reports Android scale max=" + max + "; back to system brightness");
            unitMcu = false;
            applyTarget("unit-android-scale", false);
            return;
        }
        boolean first = !unitMcu;
        unitMax = Math.max(MIN_UNIT_STEP, max);
        unitMcu = true;
        int clamped = Math.max(0, Math.min(unitMax, value));
        if (first) {
            // The unit's real brightness wins at start-up, but a dim or boosted saved theme level is kept when
            // the hardware is already at the matching system target step. Never keep or send step 0.
            int savedLogical = targetLogical();
            int targetStep = stepForSystemPercent(systemPercentFor(savedLogical));
            int logical;
            boolean adopted = false;
            if (clamped < MIN_UNIT_STEP) {
                logical = savedLogical;                    // unsafe hardware step: restore the saved safe target
            } else if (clamped != targetStep) {
                logical = systemPercentForStep(clamped);   // hardware changed while we were not running
                saveLogical(logical);
                adopted = true;
            } else {
                logical = savedLogical;                    // same system target: keep saved theme dim/boost
            }
            unitValue = clamped;
            logicalLevel = clampLevel(logical);
            themeFactorTarget = themeFactorFor(logicalLevel);
            themeFactorCurrent = themeFactorTarget;
            boolean ok = applySystemPercent(systemPercentFor(logicalLevel), "unit-ready");
            cachedRaw = clampRaw(readRawSetting());
            Log.i(TAG, "brightness: MCU ready at " + clamped + "/" + max + " -> logical " + logicalLevel
                    + " (" + label(logicalLevel) + ", system " + cachedSysPct + "%)"
                    + (adopted ? " [adopted hardware]" : " [kept saved level]")
                    + (clamped < MIN_UNIT_STEP ? " [restoring safe step]" : "") + (ok ? "" : " [write failed]"));
            if (!ok) Log.w(TAG, "brightness: unit-ready write failed: " + lastError);
            notifyBrightness();
            notifyThemeDim();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        lastUnitEventAt = now;
        boolean refreshAnswer = unitRefreshPending;
        unitRefreshPending = false;
        if (clamped >= MIN_UNIT_STEP && consumeEcho(clamped, now)) {
            // Our own command echoed back (the MCU answers a burst of slider moves one by one, potentially many
            // seconds later): keep the level the user chose and verify the real hardware after the stream stops.
            Log.i(TAG, "brightness: unit echo step " + clamped + "/" + unitMax + " (our command; keeping logical "
                    + logicalLevel + ", pending " + pendingEchoCount(now) + ")");
            unitVerifyAttempts = 0;
            scheduleUnitVerify();
            return;
        }
        int pending = pendingEchoCount(now);
        if (pending == 0 && clamped == unitValue && clamped >= MIN_UNIT_STEP) {    // hardware confirmed the step we last sent
            if (!sentSteps.isEmpty()) sentSteps.clear();
            h.removeCallbacks(unitRecheck);
            unitVerifyAttempts = 0;
            return;
        }
        if (clamped >= MIN_UNIT_STEP && wasRecentlySent(clamped, now)) {
            // A duplicate/late echo of one of our commands, or a refresh snapshot taken while our burst of
            // commands is still draining. Never treat it as an external change or clear the pending queue early.
            if (refreshAnswer) lastRefreshStep = clamped;
            Log.i(TAG, "brightness: unit stale state " + clamped + "/" + unitMax + " (our command; logical "
                    + logicalLevel + ", pending " + pending + ")");
            scheduleUnitVerify();
            return;
        }
        // A real change from the unit itself (panel/knob/another vendor app), including unsafe step 0.
        h.removeCallbacks(unitRecheck);
        sentSteps.clear();
        unitVerifyAttempts = 0;
        lastRefreshStep = -1;
        adoptUnitHardware(clamped, max);
    }

    /** Applies a real hardware brightness report from the unit (called only after our own echoes are ruled out). */
    private void adoptUnitHardware(int clamped, int max) {
        unitValue = clamped;
        if (clamped < MIN_UNIT_STEP) {
            Log.w(TAG, "brightness: unit hardware below safe step (" + clamped + "/" + max
                    + "); using minimum system brightness and restoring safe step");
            saveLogical(NORMAL_MIN);
            applyLogical(NORMAL_MIN, "unit-hardware-floor", ANIM_SWITCH_MS);
            return;
        }
        int logical = systemPercentForStep(clamped);
        Log.i(TAG, "brightness: unit hardware changed -> " + clamped + "/" + max + " (" + logical + "%)");
        saveLogical(logical);
        applyLogical(logical, "unit-hardware", ANIM_SWITCH_MS);
    }

    // ------------------------------------------------------------ listeners

    void addListener(Listener l) {
        if (l == null) return;
        removeListener(l);
        listeners.add(new WeakReference<>(l));
    }

    void removeListener(Listener l) {
        if (l == null) return;
        for (Iterator<WeakReference<Listener>> it = listeners.iterator(); it.hasNext(); ) {
            Listener x = it.next().get();
            if (x == null || x == l) it.remove();
        }
    }

    void addDimListener(DimListener l) {
        if (l == null) return;
        removeDimListener(l);
        dimListeners.add(new WeakReference<>(l));
    }

    void removeDimListener(DimListener l) {
        if (l == null) return;
        for (Iterator<WeakReference<DimListener>> it = dimListeners.iterator(); it.hasNext(); ) {
            DimListener x = it.next().get();
            if (x == null || x == l) it.remove();
        }
    }

    private void notifyBrightness() {
        final int level = brightness();
        Runnable r = new Runnable() {
            @Override public void run() {
                List<Listener> copy = new ArrayList<>();
                for (Iterator<WeakReference<Listener>> it = listeners.iterator(); it.hasNext(); ) {
                    Listener x = it.next().get();
                    if (x == null) it.remove(); else copy.add(x);
                }
                for (Listener l : copy) {
                    try { l.onBrightness(level); } catch (Throwable ignored) {}
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else h.post(r);
    }

    private void notifyThemeDim() {
        final float factor = themeFactor();
        Runnable r = new Runnable() {
            @Override public void run() {
                List<DimListener> copy = new ArrayList<>();
                for (Iterator<WeakReference<DimListener>> it = dimListeners.iterator(); it.hasNext(); ) {
                    DimListener x = it.next().get();
                    if (x == null) it.remove(); else copy.add(x);
                }
                for (DimListener l : copy) {
                    try { l.onThemeDim(factor); } catch (Throwable ignored) {}
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else h.post(r);
    }

    // ------------------------------------------------------------ settings

    boolean enabled() { return p.getBoolean("on", true); }
    void setEnabled(boolean on) { p.edit().putBoolean("on", on).apply(); evaluate("setting"); }

    /** Night brightness level (full unified range; inverse of the old "amount darker" setting). */
    int nightBrightness() { return clampLevel(p.getInt("nightBright", 40)); }
    void setNightBrightness(int level) {
        p.edit().putInt("nightBright", clampLevel(level)).apply();
        evaluate("night-level");
    }

    /** Day brightness level (full unified range). */
    int dayBrightness() { return clampLevel(p.getInt("dayBright", NORMAL_MAX)); }
    void setDayBrightness(int level) {
        p.edit().putInt("dayBright", clampLevel(level)).apply();
        evaluate("day-level");
    }

    /** Enable/disable headlight-linked night brightness (uses the real vehicle headlight signal only). */
    boolean headlightEnabled() { return p.getBoolean("headlight", false); }
    void setHeadlightEnabled(boolean on) {
        p.edit().putBoolean("headlight", on).apply();
        evaluate("headlight-setting");
    }
    /** True once the unit's vehicle service has reported a headlight/parking-light state. */
    boolean headlightAvailable() { return headlightSeen; }
    /** True when the vehicle reports parking/headlights ON (night); false for daytime/off/unknown. */
    boolean headlightNight() { return headlightSeen && headlightNight; }

    /** Current logical brightness level (-39..125; 1..100 is real system brightness). */
    int brightness() { return clampLevel(logicalLevel); }

    /** Current theme-level RGB factor: 0.60..1.25 (1.0 = unchanged). */
    float themeFactor() { return themeFactorCurrent; }
    float targetThemeFactor() { return themeFactorTarget; }

    /** Sets the logical brightness level. Returns false if the real hardware/system write failed. */
    boolean setBrightness(int level) {
        level = clampLevel(level);
        saveLogical(level);
        return applyLogical(level, "slider", ANIM_SLIDER_MS);
    }

    /** A user-facing explanation for the last failed brightness write. */
    String failureMessage() {
        if ("unit-brightness".equals(lastError)) return "Unit brightness service didn\u2019t answer \u2014 brightness wasn\u2019t changed";
        return "Allow \u201CModify system settings\u201D to change screen brightness";
    }

    /** True when the panel is known to be driven by the unit's MCU service (not Android's brightness setting). */
    boolean usesUnitMcu() { return unitMcu; }

    boolean isDark() { return dark; }

    /** True when the night level is currently selected by automatic night and/or headlights. */
    boolean nightActive() {
        return (dark && enabled()) || (headlightEnabled() && headlightNight);
    }

    /**
     * Kept for TopBanner. Theme brightening/dimming is done by the root colour matrix (and the rain shader),
     * never by an overlay, so there is nothing to paint over text or controls here.
     */
    float under(long since) { return 0f; }

    /** Named for older callers. Brightness needs Android's "Modify system settings" permission. */
    boolean canWrite() {
        return Build.VERSION.SDK_INT < 23 || Settings.System.canWrite(ctx);
    }

    // ------------------------------------------------------------ stage logic

    private int targetLogical() {
        return clampLevel(nightActive() ? nightBrightness() : dayBrightness());
    }

    /** Applies the target logical level for the current night/day state with a smooth transition. */
    private void applyTarget(String why, boolean animate) {
        int level = targetLogical();
        int prev = logicalLevel;
        boolean changed = level != prev || systemPercentFor(level) != cachedSysPct;
        logicalLevel = level;
        boolean ok = applySystemPercent(systemPercentFor(level), why);
        animateThemeFactor(themeFactorFor(level), animate ? ANIM_SWITCH_MS : 0);
        if (level != prev) Log.i(TAG, "brightness: level " + prev + " -> " + level + " (" + label(level)
                + ", system " + cachedSysPct + "%, theme " + themeFactorFor(level) + ", why=" + why + ")");
        if (changed || !ok) notifyBrightness();
    }

    /** Applies a logical level now: system brightness, theme transition, and UI notification. */
    private boolean applyLogical(int level, String why, int animMs) {
        level = clampLevel(level);
        int prev = logicalLevel;
        logicalLevel = level;
        boolean ok = applySystemPercent(systemPercentFor(level), why);
        animateThemeFactor(themeFactorFor(level), animMs);
        if (level != prev && (!"slider".equals(why) || zoneOf(prev) != zoneOf(level)))
            Log.i(TAG, "brightness: level " + prev + " -> " + level + " (" + label(level)
                    + ", system " + cachedSysPct + "%, theme " + themeFactorFor(level) + ", why=" + why + ")");
        notifyBrightness();
        return ok;
    }

    private static int zoneOf(int level) {
        return level < NORMAL_MIN ? -1 : level > NORMAL_MAX ? 1 : 0;
    }

    /** Drives real system/MCU brightness to sysPct (1..100, never raw 0). */
    private boolean applySystemPercent(int sysPct, String why) {
        sysPct = Math.max(NORMAL_MIN, Math.min(NORMAL_MAX, sysPct));
        if (unitMcu) {
            int step = stepForSystemPercent(sysPct);
            int actual = systemPercentForStep(step);
            if (unitValue == step) {
                cachedSysPct = actual;
                p.edit().putInt("lastSys", actual).apply();
                if (canWrite()) {
                    int mirror = mirrorRawFor(actual);
                    if (readRawSetting() != mirror) writeSettingMirror(mirror);
                }
                cachedRaw = clampRaw(readRawSetting());
                lastError = null;
                return true;
            }
            boolean ok = writeMcuPercent(sysPct);
            cachedSysPct = actual;
            return ok;
        }
        int observed = readRawSetting();
        int raw = clampRaw(observed);
        boolean inRange = observed >= MIN_RAW && observed <= maxRaw;
        boolean edgeOk = (sysPct == NORMAL_MIN || sysPct == NORMAL_MAX)
                ? (sysPct == NORMAL_MIN ? observed == MIN_RAW : observed == maxRaw)
                : true;
        if (inRange && edgeOk && rawToSystemPercent(raw) == sysPct) {
            cachedRaw = raw;
            cachedSysPct = sysPct;
            p.edit().putInt("lastSys", sysPct).apply();
            lastError = null;
            return true;
        }
        if (!canWrite()) {
            Log.w(TAG, "brightness: WRITE_SETTINGS not granted");
            lastError = "settings";
            return false;
        }
        int targetRaw = systemPercentToRaw(sysPct);
        boolean ok = writeRaw(targetRaw);
        if (ok) {
            cachedSysPct = rawToSystemPercent(cachedRaw);
            p.edit().putInt("lastSys", cachedSysPct).apply();
            lastError = null;
        }
        return ok;
    }

    private void animateThemeFactor(float target, int durationMs) {
        target = Float.isNaN(target) ? 1f : Math.max(MIN_THEME_FACTOR, Math.min(MAX_THEME_FACTOR, target));
        if (themeAnim != null) {
            android.animation.ValueAnimator old = themeAnim;
            themeAnim = null;
            old.removeAllUpdateListeners();
            old.removeAllListeners();
            old.cancel();
        }
        themeFactorTarget = target;
        float start = themeFactorCurrent;
        if (durationMs <= 0 || Math.abs(target - start) < 0.0005f) {
            if (Math.abs(target - themeFactorCurrent) > 0.00001f) {
                themeFactorCurrent = target;
                notifyThemeDim();
            }
            return;
        }
        themeAnim = android.animation.ValueAnimator.ofFloat(start, target);
        themeAnim.setDuration(durationMs);
        themeAnim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f));
        themeAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                themeFactorCurrent = (Float) a.getAnimatedValue();
                notifyThemeDim();
            }
        });
        themeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (themeAnim != a) return;
                themeAnim = null;
                if (Math.abs(themeFactorCurrent - themeFactorTarget) > 0.0001f) {
                    themeFactorCurrent = themeFactorTarget;
                    notifyThemeDim();
                }
            }
        });
        themeAnim.start();
    }

    // ------------------------------------------------------------ signals

    private void onHeadlightSignal(boolean night) {
        boolean first = !headlightSeen;
        boolean changed = first || headlightNight != night;
        headlightSeen = true;
        headlightNight = night;
        if (!changed) return;
        Log.i(TAG, "headlight: vehicle signal " + (night ? "night / parking lights ON" : "daytime / lights OFF")
                + (headlightEnabled() ? " -> night brightness" : " (headlight dimming off)"));
        evaluate("headlight");
        notifyBrightness();                               // also refreshes the Appearance headlight status
    }

    private long lastLog;

    private void onLux(float lux) {
        long t = System.currentTimeMillis();
        if (t - lastLog > 3000) { lastLog = t; Log.i(TAG, "night: lux " + lux); }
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
            String s = String.valueOf(v).toLowerCase(Locale.ROOT);
            String key = k.toLowerCase(Locale.ROOT);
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
        applyTarget(why, true);
    }

    private int readRawSetting() {
        try {
            int v = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS,
                    maxRaw > 0 ? maxRaw : FALLBACK_MAX_RAW);
            return v;
        } catch (Exception e) { return maxRaw > 0 ? maxRaw : FALLBACK_MAX_RAW; }
    }

    private int clampRaw(int raw) {
        return Math.max(MIN_RAW, Math.min(maxRaw, raw));
    }

    private int currentRaw() {
        return clampRaw(readRawSetting());
    }

    private int rawToSystemPercent(int raw) {
        if (raw <= MIN_RAW) return NORMAL_MIN;
        if (raw >= maxRaw) return NORMAL_MAX;
        return Math.max(NORMAL_MIN, Math.min(NORMAL_MAX, Math.round(raw * 100f / maxRaw)));
    }

    private int systemPercentToRaw(int pct) {
        int p = Math.max(NORMAL_MIN, Math.min(NORMAL_MAX, pct));
        if (p <= NORMAL_MIN) return MIN_RAW;
        return Math.max(MIN_RAW, Math.min(maxRaw, Math.round(p * maxRaw / 100f)));
    }

    private boolean writeRaw(int raw) {
        raw = clampRaw(raw);
        if (unitMcu) return writeMcuPercent(rawToSystemPercent(raw));
        try {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            boolean ok = Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, raw);
            int observed = readRawSetting();
            if (!ok || observed != raw) {                    // blocked or refused/clamped by the system: never keep 0
                Log.w(TAG, "brightness: system did not accept " + raw + " (ok=" + ok + ", now=" + observed + ")");
                return false;
            }
            cachedRaw = clampRaw(observed);
            cachedSysPct = rawToSystemPercent(cachedRaw);
            p.edit().putInt("lastSys", cachedSysPct).apply();
            Log.i(TAG, "brightness: system -> raw " + observed + " (" + cachedSysPct + "%, max " + maxRaw + ")");
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "brightness: can't set system brightness: " + e);
            return false;
        }
    }
}
