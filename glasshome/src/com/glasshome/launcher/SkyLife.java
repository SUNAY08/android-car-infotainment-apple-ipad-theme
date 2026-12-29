package com.glasshome.launcher;

import android.opengl.GLES20;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Random;

/**
 * What lives in the sky over the wallpaper ({@link RainGL}), drawn before wet glass blurs and refracts it:
 * the stars with real constellations (the Big Dipper, Orion, Cassiopeia, Leo, the Pleiades), shooting stars, and the
 * lightning of a reported thunderstorm. Everything hides behind the drifting clouds. GL thread only.
 */
final class SkyLife {

    /**
     * The clouds, shared by the sky, the stars and the lightning: x = how much they hide, y = sunlight on them, z = light
     * from the rest of the sky that reaches in between them (their own shading: ambient occlusion). The pictures in
     * assets/sky are real volumes of cloud, ray-marched once (light scattered and absorbed inside them) and wrapped around
     * the horizon, so here they only drift by, slowly change shape and take on the light of the hour.
     */
    static final String GLSL_CLOUD =
            "uniform sampler2D uNoise, uS1, uS2; uniform vec2 uC1, uC2, uK1, uK2; uniform float uCover, uClouds, uAspect, uSMix;\n" +
            "vec3 deck(sampler2D s, vec2 p, vec2 k){ vec3 c = texture2D(s, p).rgb; return vec3(c.b, c.r * c.r * k.x, c.g * c.g * k.y); }\n" +
            "vec3 cloud(vec2 uv){\n" +
            " if (uClouds < 0.01) return vec3(0.0);\n" +
            " vec2 q = vec2((uv.x - 0.5) * uAspect, uv.y);\n" +
            " vec2 w = vec2(texture2D(uNoise, q * vec2(0.42, 0.66) + uC2).r, texture2D(uNoise, q * vec2(0.55, 0.80) - uC2.yx).r) - 0.5;\n" +   // they billow
            " vec2 p = vec2(q.x * 0.2252, 1.0 - uv.y * 0.90) + w * vec2(0.012, 0.040) * uv.y;\n" +
            " vec3 c = deck(uS1, p + vec2(uC1.x, 0.0), uK1);\n" +
            " if (uSMix > 0.0) c = mix(c, deck(uS2, p + vec2(uC1.x + 0.37, 0.0), uK2), uSMix);\n" +
            " float gap = 1.0 - smoothstep(0.12, 0.70, uCover);\n" +             // fewer of them while the sky is mostly clear
            " if (gap > 0.0) { float h = mix(0.66, 0.16, gap); c.x *= 1.0 - smoothstep(h, h + 0.20, texture2D(uNoise, vec2(p.x + uC1.x, 0.3 + p.y * 0.35)).r); }\n" +
            " return vec3(c.x * uClouds, c.yz); }\n";

    // ------------------------------------------------------------ the stars

    /** Right ascension (hours), declination (degrees), magnitude, colour (0 white, 1 blue, 2 orange). */
    private static final float[][] DIPPER = {{11.062f, 61.75f, 1.8f, 2}, {11.031f, 56.38f, 2.3f, 0}, {11.897f, 53.69f, 2.4f, 0},
            {12.257f, 57.03f, 3.0f, 0}, {12.900f, 55.96f, 1.7f, 0}, {13.399f, 54.93f, 2.1f, 0}, {13.792f, 49.31f, 1.8f, 1}};
    private static final int[] DIPPER_L = {0, 1, 1, 2, 2, 3, 3, 0, 3, 4, 4, 5, 5, 6};
    private static final float[][] ORION = {{5.919f, 7.41f, 0.5f, 2}, {5.419f, 6.35f, 1.6f, 1}, {5.679f, -1.94f, 1.7f, 1},
            {5.604f, -1.20f, 1.7f, 1}, {5.533f, -0.30f, 2.1f, 1}, {5.796f, -9.67f, 2.0f, 1}, {5.242f, -8.20f, 0.2f, 1}, {5.586f, 9.93f, 3.3f, 0},
            {5.588f, -5.39f, 3.6f, 1}, {5.590f, -4.84f, 4.3f, 1}};
    private static final int[] ORION_L = {0, 1, 0, 2, 1, 4, 2, 3, 3, 4, 2, 5, 4, 6, 7, 0, 7, 1};
    private static final float[][] CASSIOPEIA = {{0.153f, 59.15f, 2.2f, 0}, {0.675f, 56.54f, 2.2f, 2}, {0.945f, 60.72f, 2.2f, 1},
            {1.430f, 60.24f, 2.7f, 0}, {1.906f, 63.67f, 3.3f, 1}};
    private static final int[] CASSIOPEIA_L = {0, 1, 1, 2, 2, 3, 3, 4};
    private static final float[][] LEO = {{10.140f, 11.97f, 1.3f, 1}, {10.122f, 16.76f, 3.4f, 0}, {10.333f, 19.84f, 2.0f, 2}, {10.278f, 23.42f, 3.4f, 0},
            {9.879f, 26.01f, 3.8f, 2}, {9.764f, 23.77f, 2.9f, 0}, {11.818f, 14.57f, 2.1f, 0}, {11.235f, 20.52f, 2.5f, 0}, {11.237f, 15.43f, 3.3f, 0}};
    private static final int[] LEO_L = {0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 2, 7, 7, 6, 6, 8, 8, 0, 7, 8};
    private static final float[][] PLEIADES = {{3.791f, 24.11f, 2.9f, 1}, {3.819f, 24.05f, 3.5f, 1}, {3.748f, 24.11f, 3.6f, 1}, {3.764f, 24.37f, 3.7f, 1},
            {3.772f, 23.95f, 4.0f, 1}, {3.754f, 24.47f, 4.1f, 1}, {3.820f, 24.14f, 4.6f, 1}};
    private static final int[] NONE = {};

    private static final int S = 9;                      // floats per star corner: x, y, u, v, bright, twinkle, r, g, b
    private float[] star = new float[6 * S * 420];
    private int nStar;
    /** Lines of each constellation, as x0, y0, x1, y1 (y up, x times aspect). */
    private final float[][] lines = new float[4][];

    /** Lays a constellation out in its true shape (north up, east to the left, as in the sky) around cx, cy; width in screen heights. */
    private float[] place(float[][] stars, int[] pairs, float cx, float cy, float width, float turn, float aspect) {
        double ra0 = 0, de0 = 0;
        for (float[] s : stars) { ra0 += s[0] / stars.length; de0 += s[1] / stars.length; }
        double d0 = Math.toRadians(de0), ct = Math.cos(Math.toRadians(turn)), st = Math.sin(Math.toRadians(turn));
        float[][] at = new float[stars.length][2];
        float lo = 9, hi = -9, low = 9, high = -9;
        for (int i = 0; i < stars.length; i++) {
            double a = Math.toRadians((stars[i][0] - ra0) * 15), d = Math.toRadians(stars[i][1]);
            double k = Math.sin(d0) * Math.sin(d) + Math.cos(d0) * Math.cos(d) * Math.cos(a);
            double x = -Math.cos(d) * Math.sin(a) / k, y = (Math.cos(d0) * Math.sin(d) - Math.sin(d0) * Math.cos(d) * Math.cos(a)) / k;
            at[i][0] = (float) (x * ct - y * st);
            at[i][1] = (float) (x * st + y * ct);
            lo = Math.min(lo, at[i][0]); hi = Math.max(hi, at[i][0]);
            low = Math.min(low, at[i][1]); high = Math.max(high, at[i][1]);
        }
        float k = width / Math.max(hi - lo, high - low), mx = (lo + hi) / 2f, my = (low + high) / 2f;
        for (int i = 0; i < stars.length; i++) {
            at[i][0] = cx * aspect + (at[i][0] - mx) * k;
            at[i][1] = cy + (at[i][1] - my) * k;
            float m = stars[i][2];
            add(at[i][0], at[i][1], 0.0115f + 0.0032f * Math.max(0f, 4f - m), Math.min(1f, 0.42f + 0.17f * (4.2f - m)), i * 2.1f + cx * 9f, (int) stars[i][3]);
        }
        float[] l = new float[pairs.length * 2];
        for (int i = 0; i < pairs.length; i++) { l[i * 2] = at[pairs[i]][0]; l[i * 2 + 1] = at[pairs[i]][1]; }
        return l;
    }

    private void add(float x, float y, float r, float bright, float phase, int colour) {
        if ((nStar + 1) * 6 * S > star.length) return;
        float cr = colour == 1 ? 0.74f : 1f, cg = colour == 2 ? 0.80f : colour == 1 ? 0.86f : 0.97f, cb = colour == 2 ? 0.58f : 1f;
        float[] c = {-1, -1, 1, -1, -1, 1, 1, -1, 1, 1, -1, 1};
        int o = nStar++ * 6 * S;
        for (int i = 0; i < 6; i++, o += S) {
            star[o] = x + c[i * 2] * r; star[o + 1] = y + c[i * 2 + 1] * r;
            star[o + 2] = c[i * 2]; star[o + 3] = c[i * 2 + 1];
            star[o + 4] = bright; star[o + 5] = phase;
            star[o + 6] = cr; star[o + 7] = cg; star[o + 8] = cb;
        }
    }

    private void buildStars(float aspect) {
        nStar = 0;
        lines[0] = place(DIPPER, DIPPER_L, 0.235f, 0.800f, 0.50f, -8f, aspect);
        lines[1] = place(ORION, ORION_L, 0.905f, 0.640f, 0.34f, 10f, aspect);
        lines[2] = place(CASSIOPEIA, CASSIOPEIA_L, 0.545f, 0.880f, 0.19f, 12f, aspect);
        lines[3] = place(LEO, LEO_L, 0.500f, 0.625f, 0.36f, 4f, aspect);
        place(PLEIADES, NONE, 0.690f, 0.655f, 0.050f, 0f, aspect);
        Random r = new Random(1604);                         // the many faint ones between them
        for (int i = 0; i < 370; i++) {
            float k = r.nextFloat();
            k = k * k * k;
            add(r.nextFloat() * aspect, 0.04f + r.nextFloat() * 0.95f, 0.0055f + 0.0050f * k, 0.16f + 0.42f * k, r.nextFloat() * 6.28f, r.nextInt(6) == 0 ? 2 : r.nextInt(3) == 0 ? 1 : 0);
        }
    }

    // ------------------------------------------------------------ glowing lines: constellations, shooting stars, lightning

    private static final int L = 7;                      // floats per corner: x, y, along, across, length, radius, bright
    private final FloatBuffer seg = floats(L * 6 * 900);
    private int nSeg;

    /** One glowing line with round ends; r is how far its light reaches, b0 / b1 how bright each end is. */
    private void line(float x0, float y0, float x1, float y1, float r, float b0, float b1) {
        if (nSeg >= 900) return;
        nSeg++;
        float dx = x1 - x0, dy = y1 - y0, len = (float) Math.sqrt(dx * dx + dy * dy) + 1e-6f;
        dx /= len; dy /= len;
        for (int i = 0; i < 6; i++) {
            boolean end = i == 1 || i == 3 || i == 4, up = i == 2 || i == 4 || i == 5;
            float a = end ? len + r : -r, s = up ? r : -r;
            seg.put(x0 + dx * a - dy * s).put(y0 + dy * a + dx * s).put(a).put(s).put(len).put(r).put(end ? b1 : b0);
        }
    }

    private void drawLines(float cr, float cg, float cb, float core, float glow, float veil) {
        if (nSeg == 0) return;
        GLES20.glUniform3f(loc(pLine, "uColor"), cr, cg, cb);
        GLES20.glUniform2f(loc(pLine, "uShape"), core, glow);
        GLES20.glUniform1f(loc(pLine, "uVeil"), veil);
        seg.position(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        seg.position(0); GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, L * 4, seg);
        seg.position(2); GLES20.glVertexAttribPointer(1, 4, GLES20.GL_FLOAT, false, L * 4, seg);
        seg.position(6); GLES20.glVertexAttribPointer(2, 1, GLES20.GL_FLOAT, false, L * 4, seg);
        for (int i = 0; i < 3; i++) GLES20.glEnableVertexAttribArray(i);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, nSeg * 6);
        for (int i = 0; i < 3; i++) GLES20.glDisableVertexAttribArray(i);
        seg.clear();
        nSeg = 0;
    }

    private static final String HIGHP = "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n";

    static final String VS_LINE =
            "attribute vec2 aPos; attribute vec4 aSeg; attribute float aB; uniform float uAsp;\n" +
            "varying vec2 vUV; varying vec4 vSeg; varying float vB;\n" +
            "void main(){ vUV = vec2(aPos.x / uAsp, aPos.y); vSeg = aSeg; vB = aB; gl_Position = vec4(vUV * 2.0 - 1.0, 0.0, 1.0); }";
    static final String FS_LINE = HIGHP + GLSL_CLOUD +
            "varying vec2 vUV; varying vec4 vSeg; varying float vB; uniform vec3 uColor; uniform vec2 uShape; uniform float uVeil;\n" +
            "void main(){\n" +
            " float d = length(vec2(vSeg.x - clamp(vSeg.x, 0.0, vSeg.z), vSeg.y)) / vSeg.w;\n" +
            " float out1 = max(0.0, 1.0 - d);\n" +
            " float k = 1.0 - smoothstep(uShape.x * 0.35, uShape.x, d);\n" +
            " float hide = uVeil > 0.0 ? 1.0 - uVeil * cloud(vUV).x : 1.0;\n" +
            " vec3 c = mix(uColor, vec3(1.0), k * 0.85) * (k + uShape.y * out1 * out1 * out1) * vB * hide;\n" +
            " gl_FragColor = vec4(min(c, 1.0), 1.0); }";
    static final String VS_STAR =
            "attribute vec2 aPos; attribute vec4 aStar; attribute vec3 aCol; uniform float uAsp;\n" +
            "varying vec2 vUV; varying vec4 vS; varying vec3 vC;\n" +
            "void main(){ vUV = vec2(aPos.x / uAsp, aPos.y); vS = aStar; vC = aCol; gl_Position = vec4(vUV * 2.0 - 1.0, 0.0, 1.0); }";
    static final String FS_STAR = HIGHP + GLSL_CLOUD +
            "varying vec2 vUV; varying vec4 vS; varying vec3 vC; uniform float uAmt, uTime;\n" +
            "void main(){\n" +
            " float d = length(vS.xy);\n" +
            " if (d > 1.0) discard;\n" +
            // low down there is more air to look through: they flicker more and are fainter
            " float low = 1.0 - smoothstep(0.10, 0.55, vUV.y);\n" +
            " float tw = 1.0 - (0.16 + 0.26 * low) * (0.5 + 0.5 * sin(uTime * (1.3 + fract(vS.w * 0.37) * 2.4) + vS.w * 5.0));\n" +
            " float k = 1.0 - smoothstep(0.16, 0.42, d);\n" +
            " float g = (1.0 - d) * (1.0 - d);\n" +
            " float b = vS.z * tw * uAmt * (1.0 - cloud(vUV).x) * smoothstep(0.02, 0.30, vUV.y);\n" +
            " gl_FragColor = vec4(min((mix(vC, vec3(1.0), k * 0.6) * k * 1.25 + vC * g * 0.42) * b, 1.0), 1.0); }";

    private int pLine, pStar, starBuf;
    private float starAspect;
    private final HashMap<Integer, HashMap<String, Integer>> locs = new HashMap<>();

    void setup() {
        locs.clear();
        pLine = program(VS_LINE, FS_LINE, "aPos", "aSeg", "aB");
        pStar = program(VS_STAR, FS_STAR, "aPos", "aStar", "aCol");
        starBuf = 0;
        starAspect = 0;
        shownId = -1;
    }

    /** The drifting clouds as they are now, for whichever program is in use. */
    interface Clouds { void set(int program); }

    // ------------------------------------------------------------ shooting stars

    private final Random rnd = new Random();
    private float meteorAt = -1f, meteorIn = 3f, meteorLife, mx, my, mdx, mdy, mBright;

    private void meteors(float dt, float aspect, float amount) {
        if (meteorAt < 0f) {
            meteorIn -= dt;
            if (meteorIn > 0f) return;
            boolean right = rnd.nextBoolean();
            boolean big = rnd.nextFloat() < 0.22f;                // now and then a really bright one
            double a = Math.toRadians(16 + rnd.nextFloat() * 32);
            float speed = 0.75f + rnd.nextFloat() * 0.65f;
            meteorLife = (big ? 0.95f : 0.55f) + rnd.nextFloat() * 0.35f;
            mBright = big ? 1f : 0.55f + rnd.nextFloat() * 0.3f;
            mx = aspect * (right ? 0.05f + rnd.nextFloat() * 0.5f : 0.45f + rnd.nextFloat() * 0.5f);
            my = 0.74f + rnd.nextFloat() * 0.24f;
            mdx = (float) Math.cos(a) * speed * (right ? 1 : -1);
            mdy = -(float) Math.sin(a) * speed;
            meteorAt = 0f;
        }
        meteorAt += dt;
        float f = meteorAt / meteorLife;
        if (f >= 1f) { meteorAt = -1f; meteorIn = 5f + rnd.nextFloat() * 13f; return; }
        float b = mBright * amount * (f < 0.15f ? f / 0.15f : 1f - (f - 0.15f) / 0.85f * (f - 0.15f) / 0.85f);
        float x = mx + mdx * meteorAt, y = my + mdy * meteorAt, tail = Math.min(meteorAt, 0.30f) * (0.6f + 0.5f * mBright);
        for (int i = 0; i < 6; i++) {                             // the tail thins out and fades behind the head
            float a0 = tail * i / 6f, a1 = tail * (i + 1) / 6f, k0 = 1f - i / 6f, k1 = 1f - (i + 1) / 6f;
            line(x - mdx * a1, y - mdy * a1, x - mdx * a0, y - mdy * a0, 0.0045f + 0.0085f * k0, b * k1 * k1, b * k0 * k0);
        }
        line(x, y, x + mdx * 0.002f, y + mdy * 0.002f, 0.020f, b * 0.9f, b * 0.9f);
    }

    /** Stars, constellations and shooting stars, for a night this clear (0..1). Blending must be on. */
    void night(float amount, float time, float dt, float aspect, Clouds clouds) {
        if (amount < 0.01f) { meteorAt = -1f; return; }
        if (starAspect != aspect) {
            buildStars(aspect);
            FloatBuffer f = floats(nStar * 6 * S);
            f.put(star, 0, nStar * 6 * S).position(0);
            int[] b = {starBuf};
            if (starBuf == 0) GLES20.glGenBuffers(1, b, 0);
            starBuf = b[0];
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, starBuf);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, nStar * 6 * S * 4, f, GLES20.GL_STATIC_DRAW);
            starAspect = aspect;
        }
        GLES20.glUseProgram(pStar);
        clouds.set(pStar);
        GLES20.glUniform1f(loc(pStar, "uAsp"), aspect);
        GLES20.glUniform1f(loc(pStar, "uAmt"), amount);
        GLES20.glUniform1f(loc(pStar, "uTime"), time);
        GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_COLOR, GLES20.GL_ZERO, GLES20.GL_ONE);   // light only: hides nothing
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, starBuf);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, S * 4, 0);
        GLES20.glVertexAttribPointer(1, 4, GLES20.GL_FLOAT, false, S * 4, 8);
        GLES20.glVertexAttribPointer(2, 3, GLES20.GL_FLOAT, false, S * 4, 24);
        for (int i = 0; i < 3; i++) GLES20.glEnableVertexAttribArray(i);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, nStar * 6);
        for (int i = 0; i < 3; i++) GLES20.glDisableVertexAttribArray(i);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);

        GLES20.glUseProgram(pLine);
        clouds.set(pLine);
        GLES20.glUniform1f(loc(pLine, "uAsp"), aspect);
        // one constellation after the other is traced by faint lines, then left to the eye again
        float turn = time / 13f;
        int which = (int) turn % lines.length;
        float f = turn - (int) turn, show = smooth(f / 0.22f) * (1f - smooth((f - 0.66f) / 0.24f));
        if (show > 0.01f) {
            float[] l = lines[which];
            for (int i = 0; i + 3 < l.length; i += 4) {           // the lines stop short of the stars
                float dx = l[i + 2] - l[i], dy = l[i + 3] - l[i + 1], len = (float) Math.sqrt(dx * dx + dy * dy), cut = Math.min(0.3f, 0.013f / len);
                line(l[i] + dx * cut, l[i + 1] + dy * cut, l[i + 2] - dx * cut, l[i + 3] - dy * cut, 0.0055f, 0.30f * show * amount, 0.30f * show * amount);
            }
            drawLines(0.62f, 0.76f, 1f, 0.42f, 0.25f, 1f);
        }
        meteors(dt, aspect, amount);
        drawLines(0.66f, 0.82f, 1f, 0.34f, 0.55f, 1f);
    }

    private static float smooth(float x) { x = x < 0f ? 0f : x > 1f ? 1f : x; return x * x * (3f - 2f * x); }

    // ------------------------------------------------------------ lightning

    private static final int MAX = 700;
    /** The channel and its branches: x0, y0, x1, y1, thickness, how far down from the cloud (0..1), 1 = main channel. */
    private final float[] bolt = new float[MAX * 7];
    private int nBolt, shownId = -1;
    /** Where it leaves the cloud (0..1 from the left / from the bottom). */
    float boltX = 0.5f, boltY = 0.86f;

    /** A new strike: a leader that feels its way down in short, crooked steps, throwing off branches that die out in the air. */
    private void grow(LiveWeather.Bolt from, float aspect) {
        shownId = from.id;
        Random r = new Random(from.id * 7919L + 17);
        boltX = from.x;
        boltY = 0.80f + r.nextFloat() * 0.10f;
        nBolt = 0;
        if (from.sheet()) return;
        float ground = -0.02f;                                     // (down past the bottom of the screen)
        branch(r, boltX * aspect, boltY, (r.nextFloat() - 0.5f) * 0.5f, 1f, ground, 0, 0f);
        if (r.nextFloat() < 0.28f)                                 // sometimes a second channel from the same cloud
            branch(r, boltX * aspect + (r.nextFloat() - 0.5f) * 0.10f, boltY, (r.nextFloat() - 0.5f) * 1.1f, 0.62f, ground, 0, 0f);
    }

    private void branch(Random r, float x, float y, float lean, float thick, float end, int depth, float down) {
        float dir = lean, left = depth == 0 ? 9f : (depth == 1 ? 0.10f + r.nextFloat() * 0.20f : 0.04f + r.nextFloat() * 0.09f), total = left;
        float span = Math.max(0.05f, y - end);
        while (y > end && left > 0f && nBolt < MAX) {
            float step = (depth == 0 ? 0.008f : 0.006f) + r.nextFloat() * (depth == 0 ? 0.017f : 0.012f);
            dir += (float) r.nextGaussian() * 0.42f + (lean - dir) * 0.34f;       // crooked, but it comes back to its way
            if (r.nextFloat() < 0.07f) dir += (r.nextBoolean() ? 1 : -1) * (0.5f + r.nextFloat() * 0.5f);
            dir = Math.max(-1.45f, Math.min(1.45f, dir));
            float nx = x + (float) Math.sin(dir) * step, ny = y - (float) Math.cos(dir) * step;
            float fade = depth == 0 ? 1f : Math.max(0f, left / total);
            int o = nBolt++ * 7;
            bolt[o] = x; bolt[o + 1] = y; bolt[o + 2] = nx; bolt[o + 3] = ny;
            bolt[o + 4] = thick * (depth == 0 ? 1f : 0.35f + 0.65f * fade);
            bolt[o + 5] = depth == 0 ? 1f - (ny - end) / span : down;
            bolt[o + 6] = depth == 0 ? 1f : 0f;
            x = nx; y = ny;
            left -= step;
            down = bolt[o + 5] + (depth == 0 ? 0f : 0.02f);
            float chance = depth == 0 ? 0.13f * (1.15f - bolt[o + 5]) : depth == 1 ? 0.07f : 0f;
            if (r.nextFloat() < chance)
                branch(r, x, y, dir + (r.nextBoolean() ? 1 : -1) * (0.45f + r.nextFloat() * 0.65f), thick * (depth == 0 ? 0.46f : 0.55f), end, depth + 1, bolt[o + 5]);
        }
    }

    /** Makes sure the strike that is going on has its shape (and {@link #boltX} its place). */
    void look(LiveWeather.Bolt from, float aspect) { if (from.id != shownId) grow(from, aspect); }

    /** Draws the strike that is going on. part 1: in the sky, half hidden by cloud; part < 1: a crisp share of it over the glass. */
    void lightning(LiveWeather.Bolt from, float aspect, float part, Clouds clouds) {
        if (from == null || !from.active()) return;
        if (from.id != shownId) grow(from, aspect);
        long age = from.age();
        if (nBolt == 0 || age < 0) return;
        float on = from.level(), lead = age / (float) LiveWeather.Bolt.LEADER_MS;
        if (on < 0.01f && lead > 1f) return;
        GLES20.glUseProgram(pLine);
        clouds.set(pLine);
        GLES20.glUniform1f(loc(pLine, "uAsp"), aspect);
        GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_COLOR, GLES20.GL_ZERO, GLES20.GL_ONE);   // light only: hides nothing
        // first the faint leader grows down out of the cloud, then the whole channel lights up; between the strokes
        // and in the afterglow only the main channel is still there
        float all = Math.min(1f, on * 1.25f), side = Math.min(1f, on * on * 1.35f);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < nBolt; i++) {
                int o = i * 7;
                float b = lead < 1f ? (bolt[o + 5] < lead ? 0.20f + 0.35f * smooth(1f - (lead - bolt[o + 5]) * 5f) : 0f) : bolt[o + 6] > 0f ? all : side;
                if (b < 0.02f) continue;
                float t = bolt[o + 4];
                b *= part * (0.35f + 0.65f * t);
                if (pass == 0) { if (lead < 1f || t < 0.2f) continue; line(bolt[o], bolt[o + 1], bolt[o + 2], bolt[o + 3], 0.030f + 0.050f * t, b * 0.16f, b * 0.16f); }
                else line(bolt[o], bolt[o + 1], bolt[o + 2], bolt[o + 3], 0.0055f + 0.0085f * t, b, b);
            }
            if (pass == 0) drawLines(0.50f, 0.58f, 1f, 0.001f, 1f, 0.35f); else drawLines(0.68f, 0.76f, 1f, 0.40f, 0.50f, 0.55f);
        }
    }

    // ------------------------------------------------------------ small GL helpers

    private static FloatBuffer floats(int n) { return ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(); }

    private int loc(int prog, String name) {
        HashMap<String, Integer> m = locs.get(prog);
        if (m == null) locs.put(prog, m = new HashMap<>());
        Integer l = m.get(name);
        if (l == null) m.put(name, l = GLES20.glGetUniformLocation(prog, name));
        return l;
    }

    private static int program(String vs, String fs, String... attributes) {
        int p = GLES20.glCreateProgram();
        for (int k = 0; k < 2; k++) {
            int s = GLES20.glCreateShader(k == 0 ? GLES20.GL_VERTEX_SHADER : GLES20.GL_FRAGMENT_SHADER);
            GLES20.glShaderSource(s, k == 0 ? vs : fs);
            GLES20.glCompileShader(s);
            int[] ok = new int[1];
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
            if (ok[0] == 0) throw new RuntimeException("sky shader: " + GLES20.glGetShaderInfoLog(s));
            GLES20.glAttachShader(p, s);
        }
        for (int i = 0; i < attributes.length; i++) GLES20.glBindAttribLocation(p, i, attributes[i]);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("sky link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }
}
