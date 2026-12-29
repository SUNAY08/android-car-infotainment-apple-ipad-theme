package com.glasshome.launcher;

import android.graphics.Bitmap;

/** Latest Google Maps turn-by-turn info, read from its navigation notification, shared with the home screen. */
final class NavHub {
    interface Listener { void onNav(Info info); }

    static final class Info {
        final String distance, road, eta;
        final Bitmap arrow;
        // Google Maps puts the trip summary in the notification's sub-text, e.g.
        // "10 hr 23 min · 375 km · 11:12 PM ETA".  Keep each live field apart so the
        // navigation page can show all of them (and any delay Google reports).
        final String remainingTime, remainingDistance, arrive, delay;
        final long updatedAt;
        Info(String d, String r, String e, Bitmap a) {
            this(d, r, e, a, android.os.SystemClock.elapsedRealtime());
        }
        Info(String d, String r, String e, Bitmap a, long at) {
            distance = d; road = r; eta = e; arrow = a; updatedAt = at;
            String t = null, dist = null, arr = null, dly = null;
            if (e != null) {
                for (String part : e.split("\\s*[\u00B7\u2022|]\\s*")) {
                    String p = part.trim();
                    if (p.isEmpty()) continue;
                    String low = p.toLowerCase(java.util.Locale.ROOT);
                    // Google puts the arrival clock in subText as "... 2:29 AM ETA" (12 or 24 hour, any digit count)
                    if (low.matches(".*\\beta\\b.*") || p.matches(".*\\d{1,2}:\\d{2}.*")) {
                        if (arr == null) arr = p.replaceAll("(?i)\\s*\\bETA\\b\\s*", " ").trim();
                    } else if (low.contains("delay") || low.contains("traffic") || low.contains("slow")) {
                        if (dly == null) dly = p;
                    } else if (low.matches(".*\\b(?:hr|hrs|hour|hours|min|mins|minute|minutes|day|days|d)\\b.*")) {
                        // includes standalone days ("1 d 15 hr", "2 days"), which come before any distance in the trip
                        if (t == null) t = p; else if (dly == null) dly = p;
                    } else if (low.matches(".*\\b(?:km|m|mi|ft|yd|meters?|metres?|kilometers?|kilometres?|miles?|feet)\\b.*")) {
                        if (dist == null) dist = p;
                    }
                }
            }
            remainingTime = t; remainingDistance = dist; arrive = arr; delay = dly;
        }
    }

    static Info current;          // null = not navigating
    static Listener listener;

    private NavHub() {}

    /** Builds Info from the fields Google Maps puts in its navigation notification. */
    static Info parse(String distance, String road, String summary, Bitmap arrow) {
        return new Info(distance, road, summary, arrow);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /**
     * Stores the latest Maps guidance. Maps re-posts its navigation notification constantly and some of those posts
     * leave fields out (the turn distance is often empty while the summary is fresh). A missing field keeps its
     * previous value, so the turn distance never blinks out and the countdown anchor is not lost; identical posts
     * are dropped so the page and the parser don't redo work for nothing.
     */
    static void post(Info i) {
        if (i == null) {
            if (current == null && anchorText == null) return;
            current = null;
            anchor(null);
            if (listener != null) listener.onNav(null);
            return;
        }
        Info p = current;
        if (p != null) {
            String d = i.distance != null ? i.distance : p.distance;
            String r = i.road != null ? i.road : p.road;
            String e = i.eta != null ? i.eta : p.eta;
            Bitmap a = i.arrow != null ? i.arrow : p.arrow;
            if (eq(d, p.distance) && eq(r, p.road) && eq(e, p.eta) && a == p.arrow) return;
            i = new Info(d, r, e, a);
        } else {
            LiveMap.newTrip();                                  // a new route: start a fresh trail
        }
        current = i;
        anchor(i.distance);
        if (listener != null) listener.onNav(i);
    }

    // ------------------------------------------------------------ distance that counts down metre by metre

    // Maps only updates "650 m" every 50 m. Between its updates we count down with the car's GPS speed, staying
    // inside the range Maps' rounded number allows, so the next update continues smoothly instead of jumping.
    private static final java.util.regex.Pattern NUM =
            java.util.regex.Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(km|m)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static String anchorText, prefix, suffix;
    private static double anchorM = -1, startM, halfStep;
    private static long anchorAt;
    private static volatile float speedMps;
    private static volatile long speedAt;

    static void speed(android.location.Location l) {
        speedMps = l != null && l.hasSpeed() ? l.getSpeed() : 0f;
        speedAt = android.os.SystemClock.elapsedRealtime();
    }

    private static void anchor(String d) {
        if (d == null) { anchorText = null; anchorM = -1; return; }
        if (d.equals(anchorText)) return;                        // same number re-posted with other changes
        java.util.regex.Matcher m = NUM.matcher(d);
        if (!m.find()) { anchorText = d; anchorM = -1; return; }
        double v = Double.parseDouble(m.group(1).replace(',', '.'));
        boolean km = m.group(2).equalsIgnoreCase("km");
        double meters = km ? v * 1000 : v;
        double step = km ? (v >= 10 ? 1000 : 100) : (meters < 100 ? 10 : 50);
        double shown = live();
        anchorText = d;
        prefix = d.substring(0, m.start());
        suffix = d.substring(m.end());
        halfStep = step / 2;
        startM = meters + halfStep;
        // keep counting from where we are if that's still inside the new number's range (no jump back up)
        if (anchorM >= 0 && shown >= meters - halfStep && shown < startM) startM = shown;
        anchorM = meters;
        anchorAt = android.os.SystemClock.elapsedRealtime();
    }

    /** Metres left to the turn right now (estimated), or -1. */
    private static double live() {
        if (anchorM < 0) return -1;
        long now = android.os.SystemClock.elapsedRealtime();
        double sp = speedNow();
        double est = startM - sp * (now - anchorAt) / 1000.0;
        return Math.max(0, Math.max(est, anchorM - halfStep));
    }

    private static final MetreCounter counter = new MetreCounter();

    /** The car's speed in metres per second, 0 when GPS has been silent. */
    static double speedNow() { return android.os.SystemClock.elapsedRealtime() - speedAt < 4000 ? speedMps : 0; }

    /** Milliseconds until {@link #liveDistance} reads differently: when to look again. */
    static long nextChange() { return counter.next(); }

    /** Google's live distance to its next turn in metres, or -1. */
    static double liveMeters() { return current == null ? -1 : live(); }

    /** The distance text for the screen: "647 m", "1.24 km"... or Maps' own text when it isn't a distance. */
    static String liveDistance() {
        Info i = current;
        if (i == null) return null;
        double m = counter.step(live(), speedNow());
        if (m < 0) return i.distance;
        String v = m < 1000 ? Math.round(m) + " m"
                : m < 10_000 ? String.format(java.util.Locale.US, "%.2f km", m / 1000)
                : String.format(java.util.Locale.US, "%.1f km", m / 1000);
        return (prefix == null ? "" : prefix) + v + (suffix == null ? "" : suffix);
    }

    // ------------------------------------------------------------ sharp turn arrow

    /**
     * Maps sends the turn arrow as a small picture; stretched to 190dp it went soft. This scales it up smoothly
     * and then re-sharpens only the edges of its shape (alpha), so it looks drawn at full size.
     */
    static Bitmap crisp(Bitmap src, int size) {
        if (src == null) return null;
        float sc = size / (float) Math.max(src.getWidth(), src.getHeight());
        if (sc <= 1.1f) return src;
        int w = Math.max(1, Math.round(src.getWidth() * sc)), h = Math.max(1, Math.round(src.getHeight() * sc));
        Bitmap up = Bitmap.createScaledBitmap(src, w, h, true);
        int[] px = new int[w * h];
        up.getPixels(px, 0, w, 0, 0, w, h);
        int[] a = new int[w * h];
        for (int i = 0; i < px.length; i++) a[i] = px[i] >>> 24;
        int[] blur = boxBlur(boxBlur(a, w, h, Math.max(1, Math.round(sc * 0.5f)), true), w, h, Math.max(1, Math.round(sc * 0.5f)), false);
        for (int i = 0; i < px.length; i++) {
            if (a[i] == 0) continue;
            int na = Math.round(a[i] + 1.8f * (a[i] - blur[i]));
            na = Math.max(0, Math.min(255, na));
            px[i] = (na << 24) | (px[i] & 0xFFFFFF);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        if (up != src) up.recycle();
        return out;
    }

    private static int[] boxBlur(int[] in, int w, int h, int r, boolean horizontal) {
        int[] out = new int[in.length];
        int span = 2 * r + 1;
        if (horizontal) {
            for (int y = 0; y < h; y++) {
                int sum = 0, row = y * w;
                for (int x = -r; x <= r; x++) sum += in[row + Math.max(0, Math.min(w - 1, x))];
                for (int x = 0; x < w; x++) {
                    out[row + x] = sum / span;
                    sum += in[row + Math.min(w - 1, x + r + 1)] - in[row + Math.max(0, x - r)];
                }
            }
        } else {
            for (int x = 0; x < w; x++) {
                int sum = 0;
                for (int y = -r; y <= r; y++) sum += in[Math.max(0, Math.min(h - 1, y)) * w + x];
                for (int y = 0; y < h; y++) {
                    out[y * w + x] = sum / span;
                    sum += in[Math.min(h - 1, y + r + 1) * w + x] - in[Math.max(0, y - r) * w + x];
                }
            }
        }
        return out;
    }
}
