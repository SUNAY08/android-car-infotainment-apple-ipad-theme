package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.location.Location;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The nav page's map, Apple Maps style: every road (OpenStreetMap), dark at night and soft in the day, turned so the
 * way you're going is up, you as a blue puck with a heading beam, and -- when a destination was picked in
 * "Where to?" -- the route ahead as a thick blue line to a red pin, with you snapped onto it like Google does.
 * Google Maps doesn't share its own route or traffic, so the route here is Glass Home's (OSRM), and there's no traffic.
 * Pinch to zoom (double-tap: back to the automatic zoom); other ways to go show as grey lines with "+12 min" -- tap to take one.
 */
final class LiveMap extends View {
    // ---------------------------------------------------------------- where we are (fed by MainActivity's GPS)

    private static Location last;

    private static float lastBearing = -1;
    private static long bearingAt;

    /** Which way the car faces, 0-359 -- from the GPS while moving, remembered for 15 min after stopping. -1 = unknown. */
    static int facing() {
        if (lastBearing < 0 || SystemClock.elapsedRealtime() - bearingAt > 15 * 60_000L) return -1;
        return Math.round(lastBearing) % 360;
    }

    static void feed(Location l) {
        if (l == null) return;
        last = l;
        if (l.hasBearing() && l.hasSpeed() && l.getSpeed() > 2.5f) { lastBearing = l.getBearing(); bearingAt = SystemClock.elapsedRealtime(); }
        RouteHub.follow(l);
    }

    static Location lastLocation() { return last; }

    /** Kept for NavHub: a new Google route started (nothing to reset here any more). */
    static void newTrip() {}

    // ---------------------------------------------------------------- map tiles (OpenStreetMap)

    private static final int TILE = 256;
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static final Set<String> loading = new HashSet<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static long failedUntil;
    private static boolean cleaned;

    // ---- Google's map with live traffic (when a key is set): kept in memory only, refreshed every 4 min for traffic
    private static final java.util.Map<String, Long> G_AT = new java.util.concurrent.ConcurrentHashMap<>();

    // ---- live traffic overlay (TomTom, free key): memory only, refreshed every 5 min
    private final Paint trafficPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private Bitmap ttile(final int z, final int x, final int y, final boolean night) {
        final String key = "t_" + z + "_" + x + "_" + y;
        Bitmap b = MEM.get(key);
        Long at = G_AT.get(key);
        if (b != null && at != null && SystemClock.elapsedRealtime() - at < 5 * 60_000L) return b;
        if (!Traffic.usable(getContext())) return b;
        synchronized (loading) { if (loading.size() > 12 || !loading.add(key)) return b; }
        POOL.execute(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(Traffic.url(z, x, y)).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    int code = c.getResponseCode();
                    if (code != 200) { Traffic.failed(code); return; }
                    InputStream in = c.getInputStream();
                    Bitmap bm = BitmapFactory.decodeStream(in);           // ARGB: see-through where there's no jam
                    in.close();
                    if (bm != null) { MEM.put(key, bm); G_AT.put(key, SystemClock.elapsedRealtime()); }
                    postInvalidate();
                } catch (Throwable t) {
                    Traffic.failed(0);
                } finally {
                    synchronized (loading) { loading.remove(key); }
                }
            }
        });
        return b;
    }

    private Bitmap gtile(final int z, final int x, final int y, final boolean night) {
        final String key = (night ? "g1_" : "g0_") + z + "_" + x + "_" + y;
        Bitmap b = MEM.get(key);
        Long at = G_AT.get(key);
        boolean stale = b == null || at == null || SystemClock.elapsedRealtime() - at > 4 * 60_000L;
        if (!stale) return b;
        if (SystemClock.elapsedRealtime() < failedUntil) return b;
        synchronized (loading) { if (loading.size() > 12 || !loading.add(key)) return b; }
        POOL.execute(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(GoogleTiles.url(z, x, y, night)).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    GoogleTiles.sign(c);
                    int code = c.getResponseCode();
                    if (code != 200) { GoogleTiles.failed(code); throw new java.io.IOException("google tile " + code); }
                    InputStream in = c.getInputStream();
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap bm = BitmapFactory.decodeStream(in, null, o);
                    in.close();
                    if (bm != null) { MEM.put(key, bm); G_AT.put(key, SystemClock.elapsedRealtime()); }
                    postInvalidate();
                } catch (Throwable t) {
                    if (!(t instanceof java.io.IOException && String.valueOf(t.getMessage()).startsWith("google tile 4")))
                        failedUntil = SystemClock.elapsedRealtime() + 10_000;
                } finally {
                    synchronized (loading) { loading.remove(key); }
                }
            }
        });
        return b;
    }

    private Bitmap tile(final int z, final int x, final int y) {
        final String key = z + "_" + x + "_" + y;
        Bitmap b = MEM.get(key);
        if (b != null) return b;
        if (SystemClock.elapsedRealtime() < failedUntil) return null;
        synchronized (loading) { if (loading.size() > 12 || !loading.add(key)) return null; }
        final File dir = new File(getContext().getApplicationContext().getCacheDir(), "osmtiles");
        POOL.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, key + ".png");
                    if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 30L * 86_400_000L) {
                        HttpURLConnection c = (HttpURLConnection) new URL("https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png").openConnection();
                        c.setConnectTimeout(8000);
                        c.setReadTimeout(8000);
                        c.setRequestProperty("User-Agent", "GlassHome/1.0 (personal car head unit launcher)");
                        if (c.getResponseCode() != 200) throw new java.io.IOException("tile " + c.getResponseCode());
                        File tmp = new File(dir, key + ".tmp");
                        InputStream in = c.getInputStream();
                        OutputStream out = new FileOutputStream(tmp);
                        byte[] buf = new byte[16384];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                        out.close();
                        in.close();
                        tmp.renameTo(f);
                        trimDisk(dir);
                    }
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap bm = BitmapFactory.decodeFile(f.getPath(), o);
                    if (bm != null) MEM.put(key, bm); else f.delete();
                    postInvalidate();
                } catch (Throwable t) {
                    failedUntil = SystemClock.elapsedRealtime() + 10_000;      // offline: try again a bit later
                } finally {
                    synchronized (loading) { loading.remove(key); }
                }
            }
        });
        return null;
    }

    private static long lastTrim;

    /** Keeps the saved map under ~60 MB (oldest first), so roads you drive often need no data. */
    private static void trimDisk(File dir) {
        long now = System.currentTimeMillis();
        if (now - lastTrim < 60_000) return;
        lastTrim = now;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        long total = 0;
        for (File f : fs) total += f.length();
        if (total < 60L * 1024 * 1024) return;
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); }
        });
        for (File f : fs) { if (total < 45L * 1024 * 1024) break; total -= f.length(); f.delete(); }
    }

    // OpenStreetMap's colours recoloured. Night: roads (white/yellow/orange) are the brightest red-channel parts,
    // so red alone, stretched, gives light-grey roads on a charcoal ground, buildings and parks darker (Apple's dark map).
    private static final ColorMatrixColorFilter NIGHT = new ColorMatrixColorFilter(new float[]{
            2.6f, 0, 0, 0, -585,
            2.6f, 0, 0, 0, -582,
            2.6f, 0, 0, 0, -572,
            0, 0, 0, 1, 0});
    private static final ColorMatrixColorFilter DAY;
    static {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0.45f);                                  // Apple's soft, muted day map
        ColorMatrix lift = new ColorMatrix(new float[]{
                0.95f, 0, 0, 0, 8,
                0, 0.95f, 0, 0, 8,
                0, 0, 0.95f, 0, 12,
                0, 0, 0, 1, 0});
        m.postConcat(lift);
        DAY = new ColorMatrixColorFilter(m);
    }

    // ---------------------------------------------------------------- drawing

    private final Paint tp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint casing = new Paint(Paint.ANTI_ALIAS_FLAG), route = new Paint(Paint.ANTI_ALIAS_FLAG),
            dot = new Paint(Paint.ANTI_ALIAS_FLAG), beam = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();
    private final android.graphics.Rect src = new android.graphics.Rect();
    private float shownBearing = Float.NaN;
    private double showLat = Double.NaN, showLon;
    private float beamX = -1, beamY = -1;
    private float panX, panY;                    // dragged offset from the followed position (double-tap re-centres)
    private RouteHub.Place seenDest;
    private boolean seenRoute;

    // ---------------------------------------------------------------- pinch zoom, taps

    private float userZoom = Float.NaN;          // NaN = automatic (closer when slow, wider when fast)
    private float shownZ = Float.NaN;
    private long zoomAt;
    private final float[] altX = new float[4], altY = new float[4];
    private final int[] altIdx = new int[4];
    private int altShown;
    private ScaleGestureDetector pinch;
    private GestureDetector taps;
    // quick touch ripple: confirms a tap/press on the map even before a route bubble reacts
    private float rippleX, rippleY;
    private long rippleAt;
    private boolean rippleMoved;
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private void touchSetup(Context c) {
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float base = Float.isNaN(userZoom) ? (Float.isNaN(shownZ) ? 16 : shownZ) : userZoom;
                userZoom = Math.max(5f, Math.min(18.5f, base + (float) (Math.log(d.getScaleFactor()) / Math.log(2))));
                shownZ = userZoom;
                zoomAt = SystemClock.elapsedRealtime();
                invalidate();
                return true;
            }
        });
        taps = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (pinch != null && pinch.isInProgress()) return false;
                panX -= distanceX;
                panY -= distanceY;
                int w = getWidth(), h = getHeight();
                if (w > 0) panX = Math.max(-w, Math.min(w, panX));
                if (h > 0) panY = Math.max(-h, Math.min(h, panY));
                invalidate();
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                userZoom = Float.NaN;
                panX = 0f; panY = 0f;
                invalidate();
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                for (int i = 0; i < altShown; i++) {                 // a "+12 min" bubble: take that route
                    if (Math.abs(e.getX() - altX[i]) < Ui.dp(60) && Math.abs(e.getY() - altY[i]) < Ui.dp(30)) {
                        RouteHub.choose(altIdx[i]);
                        return true;
                    }
                }
                return false;
            }
        });
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            rippleX = e.getX(); rippleY = e.getY();
            rippleAt = SystemClock.uptimeMillis();
            rippleMoved = false;
            invalidate();
            postInvalidateOnAnimation();
        } else if (act == MotionEvent.ACTION_MOVE && !rippleMoved && e.getPointerCount() == 1
                && Math.abs(e.getX() - rippleX) + Math.abs(e.getY() - rippleY) > Ui.dp(12)) {
            rippleMoved = true;
        } else if (act == MotionEvent.ACTION_POINTER_DOWN) {
            rippleMoved = true;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            if (e.getPointerCount() == 1 && Math.abs(e.getX() - rippleX) + Math.abs(e.getY() - rippleY) > Ui.dp(12)) rippleMoved = true;
        }
        if (act == MotionEvent.ACTION_DOWN && getParent() != null)
            getParent().requestDisallowInterceptTouchEvent(true);      // dragging the map is not a page swipe
        if (act == MotionEvent.ACTION_POINTER_DOWN && getParent() != null)
            getParent().requestDisallowInterceptTouchEvent(true);      // two fingers: it's a zoom, not a swipe
        pinch.onTouchEvent(e);
        taps.onTouchEvent(e);
        return true;
    }

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (rippleAt <= 0 || rippleMoved) return;
        long now = SystemClock.uptimeMillis();
        float k = (now - rippleAt) / 340f;
        if (k >= 1f) { rippleAt = 0; return; }
        float e = 1f - (1f - k) * (1f - k);
        float rr = Ui.dp(12) + Ui.dp(38) * e;
        ripplePaint.setStyle(Paint.Style.FILL);
        ripplePaint.setColor(0xFFFFFF | (Math.round(0x33 * (1f - k)) << 24));
        c.drawCircle(rippleX, rippleY, rr, ripplePaint);
        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setStrokeWidth(Ui.dp(2));
        ripplePaint.setColor(0xFFFFFF | (Math.round(0x80 * (1f - k)) << 24));
        c.drawCircle(rippleX, rippleY, rr, ripplePaint);
        postInvalidateOnAnimation();
    }

    LiveMap(Context c) {
        super(c);
        touchSetup(c);
        for (Paint p : new Paint[]{casing, route}) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
        casing.setStrokeWidth(Ui.dp(13));
        route.setStrokeWidth(Ui.dp(8));
        text.setTextSize(Ui.dp(10));
        if (!cleaned) {                                      // the old "API key required" pictures: delete them
            cleaned = true;
            final File old = new File(c.getCacheDir(), "maptiles");
            new Thread(new Runnable() {
                @Override public void run() {
                    File[] fs = old.listFiles();
                    if (fs != null) for (File f : fs) f.delete();
                    old.delete();
                }
            }).start();
        }
    }

    private static double wx(double lon, int z) { return (lon + 180) / 360 * TILE * (1 << z); }

    private static double wy(double lat, int z) {
        double s = Math.sin(Math.toRadians(Math.max(-85, Math.min(85, lat))));
        return (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * TILE * (1 << z);
    }

    // ---- the route line, only the part near the screen
    // Android's GPU drawing silently skips any line bigger than ~4096 px, and a 260 km route at this zoom is
    // hundreds of thousands of px long -- so the whole blue line used to vanish. Now each segment is clipped
    // to a box around the screen, and the map positions of the points are worked out once per route.
    private static final IdentityHashMap<List<double[]>, double[]> WORLD = new IdentityHashMap<>();
    private static int worldZ = -1;
    private float lastX, lastY;
    private boolean penDown;

    private static double[] world(List<double[]> pts, int z) {
        if (worldZ != z || WORLD.size() > 8) { WORLD.clear(); worldZ = z; }
        double[] a = WORLD.get(pts);
        if (a == null || a.length != pts.size() * 2) {
            a = new double[pts.size() * 2];
            for (int i = 0; i < pts.size(); i++) { double[] p = pts.get(i); a[2 * i] = wx(p[1], z); a[2 * i + 1] = wy(p[0], z); }
            WORLD.put(pts, a);
        }
        return a;
    }

    /** Adds points i0..i1 (screen-relative, clipped to +-R) to the path; starts at (sx,sy) if given. Returns how many segments were drawn. */
    private int trace(Path path, List<double[]> pts, int z, double px, double py, int i0, int i1, float R, float sx, float sy) {
        double[] w = world(pts, z);
        int n = Math.min(i1, pts.size() - 1);
        penDown = false;
        int drawn = 0;
        float x0, y0;
        if (!Float.isNaN(sx)) { x0 = sx; y0 = sy; }
        else { if (i0 > n) return -1; x0 = (float) (w[2 * i0] - px); y0 = (float) (w[2 * i0 + 1] - py); i0++; }
        for (int i = i0; i <= n; i++) {
            float x1 = (float) (w[2 * i] - px), y1 = (float) (w[2 * i + 1] - py);
            if (lineClip(path, x0, y0, x1, y1, R, false)) drawn++;
            x0 = x1; y0 = y1;
        }
        lastX = x0; lastY = y0;
        return drawn;
    }

    /** Liang-Barsky: the piece of segment (x0,y0)-(x1,y1) inside the box +-R, joined to the previous piece when it touches. */
    private boolean lineClip(Path path, float x0, float y0, float x1, float y1, float R, boolean join) {
        float dx = x1 - x0, dy = y1 - y0, t0 = 0, t1 = 1;
        float[] pp = {-dx, dx, -dy, dy}, qq = {x0 + R, R - x0, y0 + R, R - y0};
        for (int k = 0; k < 4; k++) {
            if (pp[k] == 0) { if (qq[k] < 0) { penDown = false; return false; } continue; }
            float t = qq[k] / pp[k];
            if (pp[k] < 0) { if (t > t1) { penDown = false; return false; } if (t > t0) t0 = t; }
            else { if (t < t0) { penDown = false; return false; } if (t < t1) t1 = t; }
        }
        float ax = x0 + t0 * dx, ay = y0 + t0 * dy, bx = x0 + t1 * dx, by = y0 + t1 * dy;
        if (!(penDown || join) || t0 > 0) path.moveTo(ax, ay);
        path.lineTo(bx, by);
        penDown = t1 >= 1;
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        boolean night = Theme.dark;
        c.drawColor(night ? 0xFF1E2126 : 0xFFE9E7E2);
        Location l = last;
        RouteHub.Place destNow = RouteHub.dest;
        boolean routeOn = RouteHub.active();
        if (l == null && destNow == null) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(Ui.dp(15));
            text.setColor(night ? 0x99FFFFFF : 0x99000000);
            c.drawText("Waiting for GPS\u2026", w / 2f, h * 0.55f, text);
            text.setTextSize(Ui.dp(10));
            postInvalidateDelayed(1000);
            return;
        }
        if (destNow != seenDest || routeOn != seenRoute) {
            seenDest = destNow;
            seenRoute = routeOn;
            panX = 0f; panY = 0f;
            showLat = Double.NaN;
            if (routeOn) userZoom = Float.NaN;
        }
        float speed = l != null && l.hasSpeed() ? l.getSpeed() : 0f;

        // a picked destination is shown right away, even while the route loads or GPS is missing;
        // once the route is ready the map follows the car along it
        boolean focusDest = destNow != null && !routeOn;
        // where to show you: on the route when you're on it (like Google), else the GPS -- eased, so it glides
        double tLat, tLon;
        if ((focusDest || l == null) && destNow != null) { tLat = destNow.lat; tLon = destNow.lon; }
        else {
            tLat = l.getLatitude(); tLon = l.getLongitude();
            double[] nsn = RouteHub.snapped;
            if (nsn != null) { tLat = nsn[0]; tLon = nsn[1]; }
        }
        double[] sn = focusDest || l == null ? null : RouteHub.snapped;
        if (Double.isNaN(showLat) || Math.abs(tLat - showLat) > 0.01 || Math.abs(tLon - showLon) > 0.01) { showLat = tLat; showLon = tLon; }
        else { showLat += (tLat - showLat) * 0.12; showLon += (tLon - showLon) * 0.12; }

        // heading: the road's own direction on a route (steady), else the GPS course while moving
        float target = Float.NaN;
        List<double[]> pts = RouteHub.pts;
        if (sn != null && RouteHub.seg + 1 < pts.size()) {
            double[] a = pts.get(RouteHub.seg), b = pts.get(RouteHub.seg + 1);
            target = (float) Math.toDegrees(Math.atan2((b[1] - a[1]) * Math.cos(Math.toRadians(a[0])), b[0] - a[0]));
        } else if (!focusDest && l != null && l.hasBearing() && speed > 1.5f) target = l.getBearing();
        if (focusDest) { shownBearing = 0f; target = 0f; }          // destination view stays north-up
        if (!Float.isNaN(target)) {
            if (Float.isNaN(shownBearing)) shownBearing = target;
            float diff = ((target - shownBearing + 540) % 360) - 180;
            shownBearing = (shownBearing + diff * 0.10f + 360) % 360;
        }
        float bearing = Float.isNaN(shownBearing) ? 0 : shownBearing;

        // zoom: yours after a pinch (back to automatic 30 s later once you're driving), else closer when slow
        if (!Float.isNaN(userZoom) && speed > 3 && SystemClock.elapsedRealtime() - zoomAt > 30_000) userZoom = Float.NaN;
        float autoZ = focusDest || l == null ? 14.6f : speed > 22 ? 15.77f : speed > 10 ? 16f : 16.32f;
        float wantZ = Float.isNaN(userZoom) ? autoZ : userZoom;
        if (Float.isNaN(shownZ) || !Float.isNaN(userZoom)) shownZ = wantZ;
        else shownZ += (wantZ - shownZ) * 0.12f;                            // glide back to the auto zoom
        int z = Math.max(3, Math.min(18, (int) Math.floor(shownZ + 0.25f)));
        float scale = (float) Math.pow(2, shownZ - z);
        double px = wx(showLon, z), py = wy(showLat, z);
        float ax = w / 2f + panX, ay = (focusDest ? h * 0.45f : h * 0.68f) + panY;

        c.save();
        c.translate(ax, ay);
        c.rotate(-bearing);
        c.scale(scale, scale);
        double rad = Math.hypot(Math.max(ax, w - ax), Math.max(ay, h - ay)) / scale + 2;
        int n = 1 << z;
        int x0 = (int) Math.floor((px - rad) / TILE), x1 = (int) Math.floor((px + rad) / TILE);
        int y0 = (int) Math.floor((py - rad) / TILE), y1 = (int) Math.floor((py + rad) / TILE);
        boolean google = GoogleTiles.usable(getContext());
        String pre = google ? (night ? "g1_" : "g0_") : "";
        tp.setColorFilter(google ? null : night ? NIGHT : DAY);              // Google's map is styled already
        if (google) GoogleTiles.refreshCopyright(showLat, showLon, z, night);
        for (int ty = Math.max(0, y0); ty <= Math.min(n - 1, y1); ty++) {
            for (int tx = x0; tx <= x1; tx++) {
                int wxT = ((tx % n) + n) % n;
                Bitmap b = google ? gtile(z, wxT, ty, night) : tile(z, wxT, ty);
                float left = (float) (tx * TILE - px), top = (float) (ty * TILE - py);
                r.set(left, top, left + TILE + 0.6f, top + TILE + 0.6f);    // +0.6: no seams between tiles
                if (b != null) { c.drawBitmap(b, null, r, tp); continue; }
                for (int d = 1; d <= 4 && z - d >= 0; d++) {             // still loading: the bigger tile, blurry, meanwhile
                    Bitmap pb = MEM.get(pre + (z - d) + "_" + (wxT >> d) + "_" + (ty >> d));
                    if (pb == null) continue;
                    int sz = TILE >> d, sx = (wxT - ((wxT >> d) << d)) * sz, sy = (ty - ((ty >> d) << d)) * sz;
                    src.set(sx, sy, sx + sz, sy + sz);
                    c.drawBitmap(pb, src, r, tp);
                    break;
                }
            }
        }

        // the other ways to go: grey-blue, under the chosen one
        List<RouteHub.Route> alts = RouteHub.active() ? RouteHub.alts : java.util.Collections.<RouteHub.Route>emptyList();
        for (RouteHub.Route alt : alts) {
            path.reset();
            trace(path, alt.pts, z, px, py, 0, alt.pts.size() - 1, (float) rad * 1.3f, Float.NaN, Float.NaN);
            casing.setStrokeWidth(Ui.dp(11) / scale);
            route.setStrokeWidth(Ui.dp(7) / scale);
            casing.setColor(night ? 0xFF3A4A63 : 0xFF7F95B5);
            route.setColor(night ? 0xFF6D86AD : 0xFFAFC3E3);
            c.drawPath(path, casing);
            c.drawPath(path, route);
        }

        // the route ahead (Glass Home's), from you to the destination
        if (RouteHub.active() && sn != null && RouteHub.seg < pts.size()) {
            // the part already driven: grey (like Google), ending where you are
            path.reset();
            float R = (float) rad * 1.3f;
            int a0 = trace(path, pts, z, px, py, 0, RouteHub.seg, R, Float.NaN, Float.NaN);
            if (a0 >= 0) lineClip(path, lastX, lastY, 0, 0, R, false);
            casing.setStrokeWidth(Ui.dp(11) / scale);
            casing.setColor(night ? 0xFF55595F : 0xFF9A9EA6);
            c.drawPath(path, casing);
        }
        if (RouteHub.active()) {
            path.reset();
            int from = sn != null ? RouteHub.seg + 1 : 0;
            trace(path, pts, z, px, py, from, pts.size() - 1, (float) rad * 1.3f,
                    sn != null ? 0f : Float.NaN, sn != null ? 0f : Float.NaN);
            casing.setStrokeWidth(Ui.dp(13) / scale);
            route.setStrokeWidth(Ui.dp(8) / scale);
            casing.setColor(night ? 0xFF0B3D91 : 0xFF0A5BD6);
            route.setColor(night ? 0xFF2F8CFF : 0xFF1E88FF);
            c.drawPath(path, casing);
            c.drawPath(path, route);
            // the stop on the way (orange pin)
            RouteHub.Place st = RouteHub.stop;
            if (st != null) {
                float sx = (float) (wx(st.lon, z) - px), sy = (float) (wy(st.lat, z) - py);
                c.save();
                c.translate(sx, sy);
                c.rotate(bearing);
                c.scale(1 / scale, 1 / scale);
                dot.setColor(0x55000000);
                c.drawCircle(0, Ui.dp(2), Ui.dp(12), dot);
                dot.setColor(0xFFFFFFFF);
                c.drawCircle(0, 0, Ui.dp(11), dot);
                dot.setColor(0xFFFF9F0A);
                c.drawCircle(0, 0, Ui.dp(8.5f), dot);
                c.restore();
            }
        }
        // destination pin (route or not: a picked destination is always marked, with its name)
        if (destNow != null) {
            float dx = (float) (wx(destNow.lon, z) - px), dy = (float) (wy(destNow.lat, z) - py);
            c.save();
            c.translate(dx, dy);
            c.rotate(bearing);                                   // keep the pin upright
            c.scale(1 / scale, 1 / scale);
            dot.setColor(0x55000000);
            c.drawCircle(0, Ui.dp(2), Ui.dp(13), dot);
            dot.setColor(0xFFFFFFFF);
            c.drawCircle(0, 0, Ui.dp(12), dot);
            dot.setColor(0xFFFF3B30);
            c.drawCircle(0, 0, Ui.dp(9.5f), dot);
            dot.setColor(0xFFFFFFFF);
            c.drawCircle(0, 0, Ui.dp(3.5f), dot);
            String label = destNow.name == null ? "" : destNow.name.trim();
            if (!label.isEmpty()) {
                text.setTextAlign(Paint.Align.LEFT);
                text.setTextSize(Ui.dp(13));
                float maxW = Ui.dp(190);
                String shown = label;
                if (text.measureText(shown) > maxW) {
                    while (shown.length() > 1 && text.measureText(shown + "\u2026") > maxW)
                        shown = shown.substring(0, shown.length() - 1);
                    shown += "\u2026";
                }
                float tw = text.measureText(shown), pad = Ui.dp(8);
                r.set(-tw / 2f - pad, -Ui.dp(56), tw / 2f + pad, -Ui.dp(28));
                dot.setColor(night ? 0xE61C1C1E : 0xE6FFFFFF);
                c.drawRoundRect(r, Ui.dp(10), Ui.dp(10), dot);
                text.setColor(night ? 0xFFFFFFFF : 0xFF111111);
                c.drawText(shown, -tw / 2f, -Ui.dp(38), text);
            }
            c.restore();
        }
        // live traffic (TomTom, free): only the slow and jammed stretches, orange / red, on top -- like Google's route
        if (Traffic.usable(getContext())) {
            for (int ty = Math.max(0, y0); ty <= Math.min(n - 1, y1); ty++) {
                for (int tx = x0; tx <= x1; tx++) {
                    Bitmap tb = ttile(z, ((tx % n) + n) % n, ty, night);
                    if (tb == null) continue;
                    float left = (float) (tx * TILE - px), top = (float) (ty * TILE - py);
                    r.set(left, top, left + TILE, top + TILE);
                    c.drawBitmap(tb, null, r, trafficPaint);
                }
            }
        }
        c.restore();

        // "+12 min" bubbles on the other routes (on screen, upright); tap one to take that way
        altShown = 0;
        double cosB = Math.cos(Math.toRadians(-bearing)), sinB = Math.sin(Math.toRadians(-bearing));
        for (int i = 0; i < alts.size() && i < altX.length; i++) {
            RouteHub.Route alt = alts.get(i);
            if (alt.label == null) continue;
            double lx = (wx(alt.label[1], z) - px) * scale, ly = (wy(alt.label[0], z) - py) * scale;
            float sx = (float) (ax + lx * cosB - ly * sinB), sy = (float) (ay + lx * sinB + ly * cosB);
            sx = Math.max(Ui.dp(60), Math.min(w - Ui.dp(60), sx));          // off screen: pinned to the edge
            sy = Math.max(Ui.dp(90), Math.min(h - Ui.dp(70), sy));
            long dm = RouteHub.minutesVs(alt);
            String t = dm == 0 ? "Same time" : (dm > 0 ? "+" : "\u2212") + Math.abs(dm) + " min";
            text.setTextSize(Ui.dp(15));
            text.setTextAlign(Paint.Align.CENTER);
            float tw = text.measureText(t) / 2 + Ui.dp(12);
            r.set(sx - tw, sy - Ui.dp(17), sx + tw, sy + Ui.dp(17));
            dot.setColor(0x66000000);
            c.drawRoundRect(r.left, r.top + Ui.dp(2), r.right, r.bottom + Ui.dp(2), Ui.dp(17), Ui.dp(17), dot);
            dot.setColor(night ? 0xF2262A31 : 0xF2FFFFFF);
            c.drawRoundRect(r, Ui.dp(17), Ui.dp(17), dot);
            text.setColor(dm > 0 ? 0xFFFF9F0A : 0xFF30D158);
            c.drawText(t, sx, sy + Ui.dp(5), text);
            text.setTextSize(Ui.dp(10));
            altX[altShown] = sx; altY[altShown] = sy; altIdx[altShown] = i; altShown++;
        }

        // you, driving: Apple's navigation arrow (the map turns, so it always points up: the way you're heading)
        if (l != null && !focusDest && (RouteHub.active() || speed > 1.5f)) {
            float k = Ui.dp(17);
            Path ar = path;
            ar.reset();
            ar.moveTo(ax, ay - k * 1.15f);
            ar.lineTo(ax + k * 0.9f, ay + k * 0.85f);
            ar.lineTo(ax, ay + k * 0.4f);
            ar.lineTo(ax - k * 0.9f, ay + k * 0.85f);
            ar.close();
            dot.setColor(0x55000000);
            c.save(); c.translate(0, Ui.dp(2.5f)); c.drawPath(ar, dot); c.restore();
            dot.setColor(0xFFFFFFFF);
            dot.setStyle(Paint.Style.STROKE);
            dot.setStrokeJoin(Paint.Join.ROUND);
            dot.setStrokeWidth(Ui.dp(5));
            c.drawPath(ar, dot);
            dot.setStyle(Paint.Style.FILL);
            dot.setColor(0xFF0A84FF);
            c.drawPath(ar, dot);
            text.setTextAlign(Paint.Align.RIGHT);
            text.setColor(night ? 0x80FFFFFF : 0x99000000);
            c.drawText(credit(), w - Ui.dp(10), h - Ui.dp(8), text);
            if (isShown()) postInvalidateDelayed(33);
            return;
        }
        // you, parked: Apple's puck -- a heading beam, white ring, blue dot
        if (l != null) {
            float puckX = ax, puckY = ay;
            if (focusDest) {                                     // map is centred on the destination: place you where you really are
                double lx = (wx(l.getLongitude(), z) - px) * scale, ly = (wy(l.getLatitude(), z) - py) * scale;
                double cosB0 = Math.cos(Math.toRadians(-bearing)), sinB0 = Math.sin(Math.toRadians(-bearing));
                puckX = (float) (ax + lx * cosB0 - ly * sinB0);
                puckY = (float) (ay + lx * sinB0 + ly * cosB0);
            }
            if (puckX > -Ui.dp(80) && puckX < w + Ui.dp(80) && puckY > -Ui.dp(80) && puckY < h + Ui.dp(80)) {
                float s = Ui.dp(11);
                if (beamX != puckX || beamY != puckY) {            // made once per size, not every frame
                    beamX = puckX; beamY = puckY;
                    beam.setShader(new RadialGradient(puckX, puckY, Ui.dp(60), 0x660A84FF, 0x000A84FF, Shader.TileMode.CLAMP));
                }
                r.set(puckX - Ui.dp(60), puckY - Ui.dp(60), puckX + Ui.dp(60), puckY + Ui.dp(60));
                c.drawArc(r, -90 - 32, 64, true, beam);
                dot.setColor(0x40000000);
                c.drawCircle(puckX, puckY + Ui.dp(1.5f), s + Ui.dp(4), dot);
                dot.setColor(0xFFFFFFFF);
                c.drawCircle(puckX, puckY, s + Ui.dp(3.5f), dot);
                dot.setColor(0xFF0A84FF);
                c.drawCircle(puckX, puckY, s, dot);
            }
        }
        if (l == null) {                                          // destination is shown, waiting for a GPS fix
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(Ui.dp(13));
            String msg = "Waiting for GPS\u2026";
            float tw = text.measureText(msg);
            r.set(w / 2f - tw / 2f - Ui.dp(12), h - Ui.dp(94), w / 2f + tw / 2f + Ui.dp(12), h - Ui.dp(64));
            dot.setColor(night ? 0xCC1C1C1E : 0xCCFFFFFF);
            c.drawRoundRect(r, Ui.dp(14), Ui.dp(14), dot);
            text.setColor(night ? 0xCCFFFFFF : 0xCC111111);
            c.drawText(msg, w / 2f, h - Ui.dp(72), text);
        }

        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(night ? 0x80FFFFFF : 0x99000000);
        c.drawText(credit(), w - Ui.dp(10), h - Ui.dp(8), text);

        if (isShown()) postInvalidateDelayed(speed > 1.0f || RouteHub.busy ? 33 : 250);
    }

    private String credit() {
        String base = GoogleTiles.usable(getContext()) ? GoogleTiles.copyright : "\u00A9 OpenStreetMap";
        return Traffic.usable(getContext()) ? base + "  \u00B7  Traffic \u00A9 TomTom" : base;
    }

    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v == VISIBLE) invalidate();
    }
}
