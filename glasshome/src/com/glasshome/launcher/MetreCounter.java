package com.glasshome.launcher;

import android.os.SystemClock;

/**
 * Counts the distance to the turn down one metre after the other: 5, 4, 3, 2, 1.
 *
 * <p>GPS comes once a second and Google Maps speaks in steps of 50 m, so the real number moves in jumps. This one
 * follows it at the car's own speed and closes a jump by counting through it. It stands still when the car does, and
 * it tells the screen when the next number is due, so nothing is redrawn in between.
 */
final class MetreCounter {
    /** Shortest time between two numbers: beyond about 90 km/h a metre may be passed over rather than redraw more often. */
    private static final long MIN_MS = 40, IDLE_MS = 1000;
    /** A new turn or another route: no counting through that. */
    private static final double JUMP_M = 150, BACK_M = 15;

    private double shown = -1, rate;
    private long at;

    /** The metres to show now. {@code target}: the best known distance, or below 0 for none. {@code speed}: metres per second. */
    double step(double target, double speed) {
        long now = SystemClock.elapsedRealtime();
        double dt = (now - at) / 1000.0;
        at = now;
        if (target < 0) { shown = -1; rate = 0; return -1; }
        double gap = shown - target;
        if (shown < 0 || dt > 2.5 || gap > JUMP_M || gap < -BACK_M) { shown = target; rate = speed; return shown; }
        if (gap <= 0) { rate = speed; return shown; }              // never back up for a small correction: it waits
        // screens that were resting look in once a second; they start counting from here, not with a leap
        rate = Math.max(speed, Math.max(2, Math.min(25, gap / 1.2)));
        shown = Math.max(target, shown - rate * Math.min(dt, 0.1));
        return shown;
    }

    /** Milliseconds until the number on the screen changes. */
    long next() {
        if (shown < 0 || rate < 0.3) return IDLE_MS;
        double unit = shown < 1000 ? 1 : shown < 10_000 ? 10 : 100;      // "647 m", "1.24 km", "12.4 km"
        double edge = (Math.ceil(shown / unit - 0.5) - 0.5) * unit;
        return Math.max(MIN_MS, Math.min(IDLE_MS, Math.round((shown - edge) / rate * 1000) + 2));
    }
}
