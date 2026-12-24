package com.glasshome.launcher;

import android.view.animation.AnimationUtils;

/** Small per-frame helpers for controls that draw themselves: a value that glides, and which of several buttons is held. */
final class Motion {
    private Motion() {}

    /** A value on its way to another one: quick at first, then settling, at the same pace on every frame rate. */
    static final class Ease {
        float v, to;
        private long last;

        Ease() {}
        Ease(float start) { snap(start); }

        void snap(float x) { v = to = x; last = 0; }

        /**
         * Call once per drawn frame. {@code rate}: how fast (10 = calm, 20 = control feedback, 40 = follows a finger).
         * True while it is still moving: draw another frame.
         */
        boolean step(float rate) {
            if (v == to) { last = 0; return false; }
            long now = AnimationUtils.currentAnimationTimeMillis();
            float dt = last == 0 ? 0.016f : Math.max(0f, Math.min(0.05f, (now - last) / 1000f));
            last = now;
            v += (to - v) * (1f - (float) Math.exp(-dt * rate));
            if (Math.abs(to - v) > 0.0015f) return true;
            v = to;
            last = 0;
            return false;
        }
    }

    /** The press of one of several buttons drawn in the same view: sinks quickly, comes back softly. */
    static final class Press {
        private int at = Integer.MIN_VALUE;
        private final Ease k = new Ease();

        void down(int which) { at = which; k.snap(0.35f); k.to = 1f; }
        void up() { k.to = 0f; }
        float of(int which) { return which == at ? k.v : 0f; }
        boolean step() { return k.step(k.to > 0f ? 30f : 13f); }
    }

    static int mix(int a, int b, float t) {
        t = t < 0f ? 0f : t > 1f ? 1f : t;
        int o = 0;
        for (int s = 0; s < 32; s += 8) {
            int x = (a >>> s) & 255, y = (b >>> s) & 255;
            o |= Math.round(x + (y - x) * t) << s;
        }
        return o;
    }
}
