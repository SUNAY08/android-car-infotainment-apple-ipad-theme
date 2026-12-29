package com.glasshome.launcher;

import java.util.ArrayList;
import java.util.List;

/**
 * The weather as it stands right now, shared by the home screen, the Screen Saver and the GPU effects.
 *
 * Open-Meteo's WMO weather code decides what falls (nothing / rain / snow) and how hard (drizzle, slight,
 * moderate, heavy, thunderstorm); the measured precipitation, snowfall, CAPE and lightning potential refine that
 * when they are available. Every effect takes its automatic intensity from this one state, so there are no manual
 * intensity controls, and lightning only ever appears while a real thunderstorm is reported.
 */
final class WeatherNow {
    private WeatherNow() {}

    static final int NONE = 0, RAIN = 1, SNOW = 2;
    static final int G_DRY = 0, G_DRIZZLE = 1, G_LIGHT = 2, G_MODERATE = 3, G_HEAVY = 4, G_STORM = 5;
    /** Value for an optional Open-Meteo number that was not sent (or was null). */
    static final float MISSING = -999f;

    /** One reading from Open-Meteo: the code and day/night, plus optional measured amounts. */
    static final class Sample {
        final int code;
        final boolean day;
        float precip = MISSING, rain = MISSING, showers = MISSING, snow = MISSING, cape = MISSING, lightning = MISSING;
        /** Share of the sky covered by clouds, in percent. Rain amounts are mm per hour, snow is cm per hour. */
        float cloud = MISSING;
        /** Wind 10 m up, km/h: it drives the clouds. */
        float wind = MISSING;

        Sample(int code, boolean day) { this.code = code; this.day = day; }
    }

    /** Derived, immutable weather condition. */
    static final class State {
        final int code;
        final boolean day;
        /** {@link #NONE}, {@link #RAIN} or {@link #SNOW}. */
        final int kind;
        /** {@link #G_DRY} .. {@link #G_STORM}. */
        final int grade;
        /** Automatic precipitation strength 0..1: drizzle ~0.15, light ~0.4, moderate ~0.6, heavy ~0.9. */
        final float strength;
        /** Thunderstorm power 0..1, driving lightning frequency and brightness; 0 unless a thunderstorm. */
        final float stormPower;
        final float rain, snow, cape, lightning;
        /** Clouds, 0 (clear) .. 1 (overcast): measured, kept in step with what the code calls the sky. */
        final float cover;
        /** Wind in km/h (a light breeze when not measured). */
        final float wind;
        /** False only until the first reading arrives: nothing may be shown as weather then. */
        final boolean known;

        State(int code, boolean day, int kind, int grade, float strength, float storm,
              float rain, float snow, float cape, float lightning, float cover, float wind, boolean known) {
            this.code = code; this.day = day; this.kind = kind; this.grade = grade;
            this.strength = strength; this.stormPower = storm;
            this.rain = rain; this.snow = snow; this.cape = cape; this.lightning = lightning;
            this.cover = cover; this.wind = wind; this.known = known;
        }

        boolean storm() { return grade == G_STORM; }
        boolean wet() { return kind == RAIN; }
        boolean snowy() { return kind == SNOW; }
    }

    /** The last real reading, and a picked test weather that stands in front of it (never saved, never mixed with it). */
    private static volatile State now = from(new Sample(0, true), false);
    private static volatile State preview;

    /** The current weather (never null; see {@link State#known}). */
    static State current() { State p = preview; return p != null ? p : now; }

    /** A reading older than this no longer says what it is like outside: the effects stop instead of guessing. */
    private static final long MAX_AGE_MS = 2 * 3600_000L;
    private static volatile long readAt;

    /** The reading just published was already this old (the one saved before the start). */
    static void age(long ms) { readAt -= Math.max(0, ms); }

    /** There is a reading, and it is recent enough to show as weather. */
    static boolean usable() {
        return preview != null || now.known && android.os.SystemClock.elapsedRealtime() - readAt < MAX_AGE_MS;
    }

    /** Shows a test weather everywhere until the next {@link #publish} or preview(null), which bring the real one back. */
    static State preview(Sample s) {
        State old = current();
        preview = s == null ? null : from(s);
        changed(old);
        return current();
    }

    static boolean previewing() { return preview != null; }

    // main-thread listeners: the running Screen Saver follows weather updates live
    private static final List<Runnable> listeners = new ArrayList<>();

    static void listen(Runnable r) {
        synchronized (listeners) { if (r != null && !listeners.contains(r)) listeners.add(r); }
    }

    static void unlisten(Runnable r) {
        synchronized (listeners) { listeners.remove(r); }
    }

    /** Publishes a new reading and tells the listeners (call on the main thread). */
    static State publish(Sample s) {
        State old = current();
        now = from(s);
        readAt = android.os.SystemClock.elapsedRealtime();
        preview = null;
        changed(old);
        return now;
    }

    /** Tells the listeners, unless the weather is the same as before (then only its details were refreshed). */
    private static void changed(State old) {
        State st = current();
        if (old.known == st.known && old.code == st.code && old.day == st.day && old.kind == st.kind && old.grade == st.grade
                && Math.abs(old.strength - st.strength) < 0.01f && Math.abs(old.stormPower - st.stormPower) < 0.01f
                && Math.abs(old.cover - st.cover) < 0.04f && Math.abs(old.wind - st.wind) < 4f) return;
        Runnable[] ls;
        synchronized (listeners) { ls = listeners.toArray(new Runnable[0]); }
        for (Runnable r : ls) {
            try { r.run(); } catch (Throwable t) { android.util.Log.w("GlassHome", "weather listener: " + t); }
        }
    }

    static State publish(int code, boolean day) { return publish(new Sample(code, day)); }

    private static boolean valid(float v) { return v > -900f && !Float.isNaN(v); }

    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }
    private static float unit(float v) { return v <= 0f ? 0f : v >= 1f ? 1f : v; }

    /** Turns a WMO weather code (and measured amounts, when present) into kind, grade, strength and storm power. */
    static State from(Sample s) { return from(s, true); }

    /** Rain in mm per hour (light under 2.5, heavy from 7.6) as a strength 0..1. */
    private static float rainStrength(float mm) {
        return mm < 2.5f ? 0.30f + 0.20f * mm / 2.5f : mm < 7.6f ? 0.50f + 0.28f * (mm - 2.5f) / 5.1f
                : Math.min(1f, 0.78f + 0.22f * (mm - 7.6f) / 12.4f);
    }

    /** Snow in cm per hour (light under 1, heavy from 2.5) as a strength 0..1. */
    private static float snowStrength(float cm) {
        return cm < 1f ? 0.28f + 0.22f * cm : cm < 2.5f ? 0.50f + 0.28f * (cm - 1f) / 1.5f : Math.min(1f, 0.78f + 0.22f * (cm - 2.5f) / 2.5f);
    }

    /** The measured cloud cover, held inside what the code already says ("Clear" never fills up with clouds). */
    private static float cover(int code, float percent) {
        float lo = code == 0 ? 0f : code == 1 ? 0.10f : code == 2 ? 0.30f : 0.80f;
        float hi = code == 0 ? 0.12f : code == 1 ? 0.35f : code == 2 ? 0.68f : 1f;
        return valid(percent) ? clamp(percent / 100f, lo, hi) : code == 0 ? 0f : (lo + hi) / 2f;
    }

    private static State from(Sample s, boolean known) {
        int code = s.code, kind = NONE, grade = G_DRY;
        float strength = 0f;
        if (code >= 51 && code <= 57) {                     // drizzle and freezing drizzle
            kind = RAIN; grade = G_DRIZZLE;
            strength = code == 51 ? 0.14f : code == 53 ? 0.20f : code == 55 ? 0.30f : code == 56 ? 0.16f : 0.32f;
        } else if (code == 61 || code == 66) {              // slight rain / slight freezing rain
            kind = RAIN; grade = G_LIGHT; strength = 0.40f;
        } else if (code == 63) {                            // moderate rain
            kind = RAIN; grade = G_MODERATE; strength = 0.62f;
        } else if (code == 65 || code == 67) {              // heavy rain / heavy freezing rain
            kind = RAIN; grade = G_HEAVY; strength = 0.86f;
        } else if (code == 80) {                            // slight rain showers
            kind = RAIN; grade = G_LIGHT; strength = 0.42f;
        } else if (code == 81) {                            // moderate rain showers
            kind = RAIN; grade = G_MODERATE; strength = 0.66f;
        } else if (code == 82) {                            // violent rain showers
            kind = RAIN; grade = G_HEAVY; strength = 0.92f;
        } else if (code >= 95) {                            // thunderstorm (95 slight/moderate, 96/99 with hail)
            kind = RAIN; grade = G_STORM; strength = 0.88f;
        } else if (code == 71 || code == 77) {              // slight snow / snow grains
            kind = SNOW; grade = G_LIGHT; strength = 0.36f;
        } else if (code == 73) {                            // moderate snow
            kind = SNOW; grade = G_MODERATE; strength = 0.60f;
        } else if (code == 75) {                            // heavy snow
            kind = SNOW; grade = G_HEAVY; strength = 0.88f;
        } else if (code == 85) {                            // slight snow showers
            kind = SNOW; grade = G_LIGHT; strength = 0.42f;
        } else if (code == 86) {                            // heavy snow showers
            kind = SNOW; grade = G_HEAVY; strength = 0.92f;
        }

        float precip = valid(s.precip) ? Math.max(0f, s.precip) : 0f;
        float rain = valid(s.rain) ? Math.max(0f, s.rain) : 0f;
        float showers = valid(s.showers) ? Math.max(0f, s.showers) : 0f;
        float rainMm = Math.max(precip, rain + showers);
        float snowCm = valid(s.snow) ? Math.max(0f, s.snow) : 0f;
        float cape = valid(s.cape) ? Math.max(0f, s.cape) : 0f;
        float lp = valid(s.lightning) ? Math.max(0f, s.lightning) : 0f;

        // the measured amount per hour counts as much as the code's own grade
        if (kind == RAIN && grade != G_STORM && grade != G_DRIZZLE && rainMm > 0f)
            strength = clamp((strength + rainStrength(rainMm)) / 2f, 0.10f, 1f);
        if (kind == SNOW && snowCm > 0f) strength = clamp((strength + snowStrength(snowCm)) / 2f, 0.10f, 1f);

        float storm = 0f;
        if (grade == G_STORM) {
            // a stronger reported storm, more instability (CAPE), more lightning potential and heavier rain mean more power
            float base = code == 95 ? 0.42f : code == 96 ? 0.72f : 1.0f;
            storm = clamp(base + 0.14f * unit(cape / 2500f) + 0.18f * unit(lp / 2500f) + 0.08f * unit(rainMm / 12f), 0.25f, 1f);
            strength = clamp(0.84f + 0.16f * storm, 0.84f, 1f);
        }
        return new State(code, s.day, kind, grade, strength, storm, rainMm, snowCm, cape, lp, cover(code, s.cloud), valid(s.wind) ? clamp(s.wind, 0f, 90f) : grade == G_STORM ? 35f : 12f, known);
    }

    /** A short, iOS-like condition label for the weather text. */
    static String label(int code) {
        switch (code) {
            case 0: return "Clear";
            case 1: return "Mostly Clear";
            case 2: return "Partly Cloudy";
            case 3: return "Overcast";
            case 45: case 48: return "Fog";
            case 51: return "Light Drizzle";
            case 53: return "Drizzle";
            case 55: return "Heavy Drizzle";
            case 56: case 57: return "Freezing Drizzle";
            case 61: return "Light Rain";
            case 63: return "Rain";
            case 65: return "Heavy Rain";
            case 66: return "Freezing Rain";
            case 67: return "Heavy Freezing Rain";
            case 71: case 77: return "Light Snow";
            case 73: return "Snow";
            case 75: return "Heavy Snow";
            case 80: return "Light Showers";
            case 81: return "Showers";
            case 82: return "Heavy Showers";
            case 85: return "Snow Showers";
            case 86: return "Heavy Snow Showers";
            case 95: return "Thunderstorm";
            case 96: return "Thunderstorm, Hail";
            case 99: return "Severe Thunderstorm";
            default: return "Cloudy";
        }
    }
}
