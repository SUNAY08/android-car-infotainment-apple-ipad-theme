package com.glasshome.launcher;

import java.util.Random;

/**
 * Water on one icon, worked out once from the icon's own picture and then only laid over it (two still pictures, so it
 * costs next to nothing while it shows). Plain numbers in and out: no Android classes, any thread.
 *
 *   film      a thin sheet of water: the icon a little darker, a clear coat that mirrors the sky on its upper half,
 *             broken up where the water has gathered (its roughness)
 *   beads     hundreds of drops from pin-pricks to a few heavy ones, never a grid. Each is a small lens: it shows the icon
 *             upside down, dark towards the light, bright on the far side, with a sharp glint and a shadow under it
 *   runs      one or two tracks where a heavy drop ran down and took the small ones with it
 */
final class WetIcon {
    private WetIcon() {}

    /** The water over the icon, and only the glints on it (what a lightning flash lights up). Both ARGB, not premultiplied. */
    static final class Water {
        final int size;
        final int[] over, glint;
        /** Where the heavy drops ran: x at the top, sway, phase, where the track begins and where it ends (fractions of the icon). */
        final float[][] runs;
        Water(int s, float[][] runs) { size = s; over = new int[s * s]; glint = new int[s * s]; this.runs = runs; }
    }

    /** How far a run has swayed sideways at this height (all fractions of the icon). */
    static float runX(float[] run, float y) {
        return run[0] + run[1] * (float) (Math.sin(y * 7f + run[2]) * 0.6 + Math.sin(y * 17f + run[2] * 2.3f) * 0.4);
    }

    private static float[][] room;
    /** The icons are dry: give the memory back. */
    static synchronized void done() { room = null; }

    /** src: the icon, s x s, ARGB. amount 0..1: drizzle .. pouring. */
    static synchronized Water make(int[] src, int s, float amount, long seed) {
        Random r = new Random(seed);
        int nRuns = amount < 0.25f ? 0 : r.nextFloat() < 0.35f + 0.5f * amount ? 2 : 1;
        float[][] runs = new float[nRuns][];
        for (int i = 0; i < nRuns; i++)
runs[i] = new float[]{(nRuns == 1 ? 0.22f + 0.56f * r.nextFloat() : 0.18f + 0.46f * i + 0.18f * r.nextFloat()), 0.016f + 0.022f * r.nextFloat(), r.nextFloat() * 6.28f,
                    0.05f + 0.35f * r.nextFloat(), 0.62f + 0.36f * r.nextFloat()};
        Water w = new Water(s, runs);
        if (room == null || room[0].length < s * s) room = new float[5][s * s];                 // kept: no garbage piles up while it rains
        for (float[] f : room) java.util.Arrays.fill(f, 0f);
        float[] a = room[0], cr = room[1], cg = room[2], cb = room[3], gl = room[4];
        film(w, src, a, cr, cg, cb, gl, amount, r);
        beads(w, src, a, cr, cg, cb, gl, amount, r);
        for (int i = 0; i < s * s; i++) {
            float in = (src[i] >>> 24) / 255f;                       // never outside the icon's own shape
            w.over[i] = argb(a[i] * in, cr[i], cg[i], cb[i]);
            w.glint[i] = argb(Math.min(1f, gl[i]) * in, 0.93f, 0.96f, 1f);
        }
        return w;
    }

    private static int argb(float a, float r, float g, float b) { return b8(a) << 24 | b8(r) << 16 | b8(g) << 8 | b8(b); }
    private static int b8(float v) { return v <= 0f ? 0 : v >= 1f ? 255 : (int) (v * 255f + 0.5f); }
    private static float cl(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }
    private static float st(float a, float b, float x) { x = cl((x - a) / (b - a)); return x * x * (3f - 2f * x); }

    /** Lays a colour over what is there already. */
    private static void put(float[] a, float[] cr, float[] cg, float[] cb, int i, float r, float g, float b, float k) {
        if (k <= 0f) return;
        if (k > 1f) k = 1f;
        float na = k + a[i] * (1f - k), o = a[i] * (1f - k) / na, n = k / na;
        cr[i] = cr[i] * o + r * n; cg[i] = cg[i] * o + g * n; cb[i] = cb[i] * o + b * n;
        a[i] = na;
    }

    private static void film(Water w, int[] src, float[] a, float[] cr, float[] cg, float[] cb, float[] gl, float amount, Random r) {
        int s = w.size, n = 9;
        float[] g = new float[(n + 1) * (n + 1)];
        for (int i = 0; i < g.length; i++) g[i] = r.nextFloat();
        float tilt = (r.nextFloat() - 0.5f) * 0.16f;
        for (int y = 0; y < s; y++) for (int x = 0; x < s; x++) {
            int i = y * s + x;
            if (src[i] >>> 24 == 0) continue;
            float u = (x + 0.5f) / s, v = (y + 0.5f) / s;
            float fx = u * (n - 1), fy = v * (n - 1);
            int X = (int) fx, Y = (int) fy;
            fx -= X; fy -= Y; fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy);
            float rough = (g[Y * n + X] * (1 - fx) + g[Y * n + X + 1] * fx) * (1 - fy) + (g[Y * n + n + X] * (1 - fx) + g[Y * n + n + X + 1] * fx) * fy;
            put(a, cr, cg, cb, i, 0.02f, 0.04f, 0.07f, (0.10f + 0.09f * amount) * (0.75f + 0.5f * rough));      // wet is darker
            float edge = 0.40f + tilt * (u - 0.5f) + 0.055f * (float) Math.sin(u * 5f + rough * 2.4f);          // the sky in it ends in a soft, wavy line
            float sky = (1f - st(edge - 0.10f, edge + 0.03f, v)) * (0.55f + 0.45f * (1f - v / 0.42f)) * (0.55f + 0.75f * rough);
            put(a, cr, cg, cb, i, 0.86f, 0.92f, 1f, sky * (0.10f + 0.10f * amount));
            gl[i] = sky * 0.30f;
            float e = Math.min(Math.min(u, 1 - u), Math.min(v, 1 - v));                                          // the water stands thicker along the rim
            float rim = in(src, s, x, y - 2) == 0 ? 1f : in(src, s, x, y - 3) == 0 ? 0.5f : 0f;
            put(a, cr, cg, cb, i, 1f, 1f, 1f, rim * 0.34f * (0.4f + rough));
            gl[i] = Math.max(gl[i], rim * 0.8f);
            float low = in(src, s, x, y + 2) == 0 ? 1f : in(src, s, x, y + 4) == 0 ? 0.45f : 0f;
            put(a, cr, cg, cb, i, 0.95f, 0.97f, 1f, low * 0.22f * (0.3f + rough));
            if (e < 0) return;
        }
    }

    private static int in(int[] src, int s, int x, int y) { return x < 0 || y < 0 || x >= s || y >= s || (src[y * s + x] >>> 24) < 128 ? 0 : 1; }

    private static void beads(Water w, int[] src, float[] a, float[] cr, float[] cg, float[] cb, float[] gl, float amount, Random r) {
        int s = w.size, max = Math.round(200 + 170 * amount), n = 0;
        float[] bx = new float[max], by = new float[max], br = new float[max];
        float big = s * (0.030f + 0.020f * amount);
        for (int k = 0; k < max * 5 && n < max; k++) {
            // a few heavy ones first, then ever smaller ones in the gaps between them
            float f = n / (float) max, rad = Math.max(0.55f, big * (float) Math.pow(1f - f, 5.5) * (0.65f + 0.7f * r.nextFloat()) + s * 0.0052f * (0.5f + 1.3f * r.nextFloat()));
            float x = r.nextFloat() * s, y = (float) Math.pow(r.nextFloat(), 0.92) * s;
            if (in(src, s, (int) x, (int) y) == 0) continue;
            float mx = (x / s - 0.5f) / 0.30f, my = (y / s - 0.5f) / 0.27f;                 // the icon's sign stays easy to read: only fine drops on it
            float mid = 1f - st(0.75f, 1.35f, (float) Math.sqrt(mx * mx + my * my));
            if (mid > 0f) { if (rad > s * 0.012f && r.nextFloat() < mid * 0.75f) continue; rad = Math.min(rad, s * (0.050f - 0.030f * mid)); }
            boolean ok = true;
            for (int j = 0; j < n && ok; j++) {
                float dx = bx[j] - x, dy = by[j] - y, d = br[j] * 1.12f + rad * 1.15f + 0.4f;
                ok = dx * dx + dy * dy > d * d;
            }
            for (float[] run : w.runs) {                             // the runs took the small ones with them
                if (y / s < run[3] || y / s > run[4]) continue;
                float d = Math.abs(runX(run, y / s) * s - x);
                if (d < s * 0.022f && rad > s * 0.006f || d < s * 0.030f && rad > s * 0.012f) ok = false;
            }
            if (!ok) continue;
            bx[n] = x; by[n] = y; br[n++] = rad;
        }
        for (float[] run : w.runs) bead(src, s, a, cr, cg, cb, gl, runX(run, run[4]) * s, run[4] * s, s * 0.030f, r);
        for (float[] run : w.runs) track(w, run, a, cr, cg, cb, gl);
        for (int k = 0; k < n; k++) bead(src, s, a, cr, cg, cb, gl, bx[k], by[k], br[k], r);
    }

    /** The clean, glossy track of a run: a bright edge on one side, a darker one on the other. */
    private static void track(Water w, float[] run, float[] a, float[] cr, float[] cg, float[] cb, float[] gl) {
        int s = w.size;
        for (int y = 0; y < s; y++) {
            float v = y / (float) s, there = st(run[3], run[3] + 0.16f, v) * (1f - st(run[4] - 0.03f, run[4], v));
            if (there <= 0f) continue;
            float half = s * (0.013f + 0.005f * (float) Math.sin(v * 23f + run[2]));     // it was never the same width all the way
            there *= 0.55f + 0.45f * (float) Math.sin(v * 31f + run[2] * 3f);
            float c = runX(run, y / (float) s) * s;
            for (int x = Math.max(0, (int) (c - half * 1.6f)); x <= Math.min(s - 1, (int) (c + half * 1.6f)); x++) {
                float d = (x + 0.5f - c) / half, e = Math.abs(d);
                float line = there * st(0.45f, 0.95f, e) * (1f - st(0.95f, 1.35f, e));
                int i = y * s + x;
                if (d < 0) put(a, cr, cg, cb, i, 1f, 1f, 1f, line * 0.22f); else put(a, cr, cg, cb, i, 0f, 0.02f, 0.05f, line * 0.20f);
                gl[i] = Math.max(gl[i], d < 0 ? line * 0.55f : 0f);
            }
        }
    }

    private static void bead(int[] src, int s, float[] a, float[] cr, float[] cg, float[] cb, float[] gl, float x0, float y0, float rad, Random r) {
        float sag = 1f + Math.min(0.30f, rad / s * 3.2f), wob = rad > 2.5f ? 0.07f : 0f, ph = r.nextFloat() * 6.28f;   // heavy drops hang down a little
        float strong = st(0.6f, 2.4f, rad);
        int R = (int) Math.ceil(rad * sag * 1.55f + 1.5f);
        float gx = -0.34f, gy = -0.46f;
        for (int y = Math.max(0, (int) y0 - R); y <= Math.min(s - 1, (int) y0 + R); y++) for (int x = Math.max(0, (int) x0 - R); x <= Math.min(s - 1, (int) x0 + R); x++) {
            int i = y * s + x;
            float dx = (x + 0.5f - x0) / rad, dy = (y + 0.5f - y0) / (rad * (y > y0 ? sag : 1f));
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            if (wob > 0f && d < 1.4f) d *= 1f + wob * (float) Math.sin(3 * Math.atan2(dy, dx) + ph);
            float aa = cl((1f - d) * rad + 0.5f);
            // the shadow under it, with the light it focuses in the middle
            if (aa < 1f) {
                float sx = dx - 0.10f, sy = dy - 0.30f, q = (float) Math.sqrt(sx * sx + sy * sy);
                put(a, cr, cg, cb, i, 0f, 0.01f, 0.03f, (1f - st(0.72f, 1.28f, q)) * (0.16f + 0.26f * strong) * (1f - aa));
            }
            if (aa <= 0f) continue;
            float lift = (float) Math.sqrt(Math.max(0f, 1f - d * d));
            // a lens: the icon upside down and small, squeezed towards the edge
            float k = 1.5f + 1.6f * d * d;
            float u = x0 - dx * rad * k - 0.5f, v = y0 - dy * rad * k - 0.5f;
            int U = (int) Math.floor(u), V = (int) Math.floor(v);
            float fu = u - U, fv = v - V, cR = 0f, cG = 0f, cB = 0f, sum = 0f;
            for (int m = 0; m < 4; m++) {
                int c = src[clamp(V + (m >> 1), s) * s + clamp(U + (m & 1), s)];
                if (c >>> 24 < 250) continue;                        // (past the icon's edge)
                float q = ((m & 1) == 0 ? 1f - fu : fu) * (m < 2 ? 1f - fv : fv);
                cR += (c >> 16 & 255) * q; cG += (c >> 8 & 255) * q; cB += (c & 255) * q; sum += q;
            }
            if (sum < 0.05f) { int c = src[clamp((int) (s * 0.5f + (x0 - s * 0.5f) * 0.8f), s) + s * clamp((int) (s * 0.5f + (y0 - s * 0.5f) * 0.8f), s)]; cR = c >> 16 & 255; cG = c >> 8 & 255; cB = c & 255; sum = 1f; }
            sum *= 255f; cR /= sum; cG /= sum; cB /= sum;
            float light = 0.60f + 0.62f * st(-0.9f, 0.95f, dy * 0.92f + dx * 0.38f);                 // lit from above: the far side glows
            float rim = st(0.70f, 1f, d);
            light *= 1f - 0.42f * rim * (dy < 0.35f ? 1f : 0.25f);
            float add = 0.13f * st(0.15f, 0.85f, dy) * (1f - rim * 0.5f);
            put(a, cr, cg, cb, i, cR * light + add, cG * light + add, cB * light + add * 1.05f, aa * (0.45f + 0.50f * strong));
            // the sky in it: one sharp glint, and a softer sliver opposite
            float hx = dx - gx, hy = dy - gy, h = (float) Math.sqrt(hx * hx + hy * hy * 1.7f);
            float spot = (1f - st(0.10f, 0.30f + 0.25f / Math.max(1f, rad), h)) * aa;
            put(a, cr, cg, cb, i, 1f, 1f, 1f, spot * (0.42f + 0.52f * strong));
            float sliver = st(0.72f, 0.86f, d) * (1f - st(0.88f, 1f, d)) * st(0.35f, 0.9f, dy * 0.85f + dx * 0.45f) * strong;
            put(a, cr, cg, cb, i, 1f, 1f, 1f, sliver * 0.40f);
            gl[i] = Math.max(gl[i], Math.max(spot, Math.max(sliver * 0.8f, 0.20f * lift * strong)));
        }
    }

    private static int clamp(int v, int s) { return v < 0 ? 0 : v >= s ? s - 1 : v; }
}
