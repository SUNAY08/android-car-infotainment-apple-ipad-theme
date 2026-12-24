package com.glasshome.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.location.Location;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Glass Home's own route to a destination picked in "Where to?": fetched from OSRM (free OpenStreetMap routing),
 * followed as you drive (your position snapped onto the route, the part driven dropped, a new route if you leave it),
 * and handed to Google Maps too, so its voice and the green turn card guide you to the same place.
 */
final class RouteHub {
    interface Listener { void onRoute(); }

    static final class Place {
        final String name, detail;
        final double lat, lon;
        double ahead = -1;                     // nearby results along the route: metres ahead of you on it
        Place(String n, String d, double la, double lo) { name = n; detail = d; lat = la; lon = lo; }
    }

    // the route: points {lat, lon}, distance from the start to each point (m)
    static Place dest;
    static List<double[]> pts = new ArrayList<>();
    static double[] cum = new double[0];
    static double totalM, totalS;
    // progress
    static int seg = 0;                    // the route segment you're on
    static double doneM;                   // metres of the route already driven
    static double[] snapped;               // you, on the route (null = off it / no route)
    static boolean busy;
    static String problem;

    static Listener listener;
    /** Set by MainActivity: shows the music + turn panel over Google Maps (Google Maps mode). */
    static Runnable googleStarted;
    private static Context app;

    /**
     * Opening Google Maps can make the unit (1 GB) close Glass Home in the background: the route was only in memory
     * and vanished. It's saved now and comes back by itself when Glass Home starts again.
     */
    static void restore(Context c) {
        app = c.getApplicationContext();
        if (dest != null) return;
        try {
            String s = prefs(c).getString("active", null);
            if (s == null) return;
            JSONObject o = new JSONObject(s);
            if (System.currentTimeMillis() - o.optLong("at") > 6 * 3600_000L) { saveActive(null); return; }   // an old trip
            dest = new Place(o.getString("n"), o.optString("d"), o.getDouble("la"), o.getDouble("lo"));
            if (o.has("sn")) stop = new Place(o.getString("sn"), o.optString("sd"), o.getDouble("sla"), o.getDouble("slo"));
            android.util.Log.i("GlassRoute", "restored route to " + dest.name);
            if (!loadRoute()) fetch(LiveMap.lastLocation());
        } catch (Throwable ignored) {}
    }

    private static void saveActive(Place p) {
        if (app == null) return;
        try {
            if (p == null) { prefs(app).edit().remove("active").apply(); return; }
            JSONObject o = new JSONObject();
            o.put("n", p.name); o.put("d", p.detail); o.put("la", p.lat); o.put("lo", p.lon); o.put("at", System.currentTimeMillis());
            if (stop != null) { o.put("sn", stop.name); o.put("sd", stop.detail); o.put("sla", stop.lat); o.put("slo", stop.lon); }
            prefs(app).edit().putString("active", o.toString()).apply();
        } catch (Throwable ignored) {}
    }
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService NET = Executors.newSingleThreadExecutor();      // route fetch / save
    private static final ExecutorService SEARCH = Executors.newFixedThreadPool(3);       // search never waits behind routing
    private static int offCount;
    private static long lastFetch;

    static boolean active() { return dest != null && pts.size() > 1; }

    /** One turn of Glass Home's own route (from OSRM). */
    static final class Step {
        final double at;                       // metres from the route's start
        final String type, modifier, road;
        final int exit;
        boolean atStop;                        // "arrive" at the stop on the way, not the destination
        /** Lanes at this turn, left to right: what each one allows ("left", "straight;right"...), "+" first if it's yours. */
        String[] lanes;
        Step(double at, String type, String modifier, String road, int exit) {
            this.at = at; this.type = type; this.modifier = modifier; this.road = road; this.exit = exit;
        }
        /** "Turn right onto Pili Kothi Road" */
        String say() {
            String turn;
            if ("arrive".equals(type)) return "Arrive at " + (atStop ? (stop != null ? stop.name : "your stop") : dest != null ? dest.name : "destination");
            if ("roundabout".equals(type) || "rotary".equals(type)) turn = exit > 0 ? "Take exit " + exit : "Take the roundabout";
            else if ("fork".equals(type)) turn = "Keep " + (modifier.contains("left") ? "left" : "right");
            else if ("merge".equals(type)) turn = "Merge";
            else if (modifier.startsWith("uturn")) turn = "Make a U-turn";
            else if (modifier.equals("straight")) turn = "Continue straight";
            else if (modifier.isEmpty()) turn = "Continue";
            else turn = (modifier.startsWith("slight") ? "Bear " : modifier.startsWith("sharp") ? "Sharp " : "Turn ")
                    + modifier.replace("slight ", "").replace("sharp ", "");
            return road.isEmpty() ? turn : turn + " onto " + road;
        }
    }

    static List<Step> steps = new ArrayList<>();
    static String via = "";                // the main roads of the route you're on ("NH109, NH9")
    /** A stop on the way (petrol, food...), picked from "Nearby"; null = straight to the destination. */
    static Place stop;
    /** Speed limit of each route segment (km/h); 0 = not known for that road. */
    static int[] limits = new int[0];
    private static boolean noAnno;           // the routing server refused speed limits once: don't ask again

    /** The speed limit where you are now, km/h, or 0. */
    static int limitNow() { return snapped != null && seg < limits.length ? limits[seg] : 0; }

    /** One whole route as OSRM gives it: the line, its turns, length and time, and its main roads. */
    static final class Route {
        final List<double[]> pts = new ArrayList<>();
        final List<Step> steps = new ArrayList<>();
        double dist, dur;
        String via = "";
        int[] limits = new int[0];
        double[] label;                    // a point where it runs apart from the chosen route (for "+12 min" on the map)
    }

    /** The other ways to go (like Google's grey routes). Tap one to take it. Dropped once you're well on your way. */
    static List<Route> alts = new ArrayList<>();
    /** You picked another route than Google's: Glass Home's turn card guides, not Google's. */
    static boolean ownLead;

    /** The next turn ahead of you, or null. */
    static Step nextStep() {
        if (!active()) return null;
        for (Step s : steps) if (s.at > doneM + 8 && !"depart".equals(s.type)) return s;
        return null;
    }

    static double remainingM() { return Math.max(0, totalM - doneM); }

    /** Seconds left, from OSRM's time for the whole route scaled by what's left. */
    static double remainingS() { return totalM > 0 ? totalS * remainingM() / totalM : 0; }

    // ------------------------------------------------------------ start / stop

    static void go(final Context c, Place p, boolean alsoGoogle) {
        android.util.Log.i("GlassRoute", "go to " + p.name + " " + p.lat + "," + p.lon);
        app = c.getApplicationContext();
        dest = p;
        saveActive(p);
        pts = new ArrayList<>();
        cum = new double[0];
        seg = 0; doneM = 0; snapped = null; problem = null; offCount = 0;
        alts = new ArrayList<>(); ownLead = false; via = ""; stop = null; limits = new int[0];
        remember(c, p);
        fetch(LiveMap.lastLocation());
        if (alsoGoogle) startGoogle(c, p);
        changed();
    }

    static void end() {
        steps = new ArrayList<>();
        alts = new ArrayList<>(); ownLead = false; stop = null; limits = new int[0];
        dest = null;
        saveActive(null);
        if (app != null) new java.io.File(app.getFilesDir(), "route.json").delete();
        pts = new ArrayList<>();
        cum = new double[0];
        snapped = null;
        changed();
    }

    /** A stop on the way (from "Nearby"): the route goes through it, Google guides to it first, then on to the destination. */
    static void addStop(Context c, Place s) {
        if (dest == null) return;
        android.util.Log.i("GlassRoute", "stop at " + s.name);
        app = c.getApplicationContext();
        stop = s;
        saveActive(dest);
        alts = new ArrayList<>();
        ownLead = false;
        fetch(LiveMap.lastLocation());
        startGoogle(c, s);
        changed();
    }

    /** Google Maps' own voice guidance to the same place; then Glass Home comes back with the map and the turn card. */
    static void startGoogle(final Context c, Place p) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + p.lat + "," + p.lon + "&mode=d"));
            i.setPackage("com.google.android.apps.maps");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            android.os.Bundle full = MapsWindow.fullScreen(c);
            MapsWindow.shown = false;
            if (full != null) c.startActivity(i, full); else c.startActivity(i);
            if (MapsWindow.on(c)) {                           // Google Maps mode: stay in Maps (Glass Home's panel beside it)
                if (googleStarted != null) UI.postDelayed(googleStarted, 1200);
                return;
            }
            UI.postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        // Bring the singleTask launcher back over Google Maps. Start from the application context
                        // (no Activity caller token): from the stopped Activity itself Android only queues a pending
                        // new intent into its background task instead of moving that task to the foreground.
                        Intent back = new Intent(c, MainActivity.class);
                        back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        back.putExtra("screen", "nav");
                        Context appCtx = c.getApplicationContext();
                        (appCtx != null ? appCtx : c).startActivity(back);
                    } catch (Throwable ignored) {}
                }
            }, 3500);
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------ routing (OSRM)

    private static void fetch(final Location from) {
        final Place to = dest;
        if (to == null) return;
        if (from == null) { problem = "Waiting for GPS to plan the route\u2026"; changed(); return; }
        busy = true;
        lastFetch = SystemClock.elapsedRealtime();
        changed();
        NET.execute(new Runnable() {
            @Override public void run() {
                List<Route> found = new ArrayList<>();
                String err = null;
                // two free OpenStreetMap routing servers: if one is busy or refuses, the other one answers
                String[] servers = {"https://routing.openstreetmap.de/routed-car/route/v1/driving/",
                        "https://router.project-osrm.org/route/v1/driving/"};
                // which way the car faces (now, or when it last moved): so the route starts on your side of the road,
                // not on the other carriageway with a "Make a U-turn" first
                int facing = LiveMap.facing();
                final Place via1 = stop;
                String coords = from.getLongitude() + "," + from.getLatitude() + ";"
                        + (via1 != null ? via1.lon + "," + via1.lat + ";" : "") + to.lon + "," + to.lat;
                String more = via1 != null ? ";" : "";
                for (int attempt = 0; attempt < servers.length * 2; attempt++) {
                    String server = servers[attempt / 2];
                    boolean withBearing = attempt % 2 == 0;
                    if (withBearing && facing < 0) continue;
                    found.clear(); err = null;
                    boolean anno = !noAnno;
                    try {
                        String url = server + coords
                                + "?overview=full&geometries=geojson&steps=true&alternatives=" + (via1 == null)
                                + (anno ? "&annotations=maxspeed" : "")
                                + (withBearing ? "&bearings=" + facing + ",60;" + more + "&radiuses=60;" + (via1 != null ? "unlimited;" : "") + "unlimited" : "");
                        JSONObject o = new JSONObject(get(url, 14_000));
                        String code = o.optString("code");
                        if (anno && code.startsWith("Invalid")) { noAnno = true; attempt--; continue; }   // no speed limits here: ask without
                        JSONArray rs = o.optJSONArray("routes");
                        if (!"Ok".equals(o.optString("code")) || rs == null || rs.length() == 0) { err = "No road route found"; continue; }
                        for (int ri = 0; ri < rs.length() && ri < 3; ri++) found.add(parse(rs.getJSONObject(ri)));
                        for (int ri = 1; ri < found.size(); ri++) found.get(ri).label = apart(found.get(ri), found.get(0));
                        break;
                    } catch (Throwable t) {
                        if (t instanceof HttpError) {
                            HttpError he = (HttpError) t;
                            if (he.code == 400 && anno && (he.body.contains("InvalidQuery") || he.body.toLowerCase(java.util.Locale.ROOT).contains("annotations"))) {
                                noAnno = true;                                 // this server doesn't offer speed-limit annotations
                                Log.i("GlassRoute", "routing has no maxspeed annotations, asking without");
                                attempt--;
                                continue;
                            }
                        }
                        String why = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
                        Log.w("GlassRoute", "route failed at " + server + ": " + why);
                        if (t instanceof HttpError) err = "Route server error (" + ((HttpError) t).code + ") \u2014 retrying";
                        else if (t instanceof javax.net.ssl.SSLException) err = "Secure connection failed \u2014 retrying";
                        else if (t instanceof java.net.UnknownHostException) err = "No internet connection \u2014 retrying";
                        else if (t instanceof java.net.SocketTimeoutException) err = "Route server timed out \u2014 retrying";
                        else err = "Route server not responding \u2014 retrying";
                    }
                }
                final List<Route> ff = found;
                final String fe = err;
                UI.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (dest != to) return;                         // changed meanwhile
                        if (fe != null || ff.isEmpty() || ff.get(0).pts.size() < 2) {
                            problem = fe;
                            UI.postDelayed(new Runnable() { @Override public void run() { if (dest == to && !active()) fetch(LiveMap.lastLocation()); } }, 20_000);
                            changed();
                            return;
                        }
                        android.util.Log.i("GlassRoute", "route: " + ff.get(0).pts.size() + " points, " + Math.round(ff.get(0).dist) + " m, "
                                + (ff.size() - 1) + " other routes");
                        use(ff.get(0));
                        alts = new ArrayList<>(ff.subList(1, ff.size()));
                        ownLead = false;
                        saveRoute();
                        follow(LiveMap.lastLocation());
                        changed();
                    }
                });
            }
        });
    }

    private static Route parse(JSONObject r) throws Exception {
        Route out = new Route();
        out.dist = r.optDouble("distance");
        out.dur = r.optDouble("duration");
        JSONArray cs = r.getJSONObject("geometry").getJSONArray("coordinates");
        for (int i = 0; i < cs.length(); i++) {
            JSONArray c = cs.getJSONArray(i);
            out.pts.add(new double[]{c.getDouble(1), c.getDouble(0)});
        }
        // the turns: where on the route each one is (metres from the start), what it is, onto which road
        JSONArray legs = r.optJSONArray("legs");
        double at = 0;
        int[] lim = new int[Math.max(0, out.pts.size() - 1)];
        int li0 = 0;
        for (int li = 0; legs != null && li < legs.length(); li++) {
            JSONObject leg = legs.getJSONObject(li);
            if (li == 0) out.via = leg.optString("summary", "");
            JSONArray ss = leg.optJSONArray("steps");
            for (int si = 0; ss != null && si < ss.length(); si++) {
                JSONObject s = ss.getJSONObject(si), m = s.optJSONObject("maneuver");
                if (m != null) {
                    String type = m.optString("type");
                    if (li > 0 && "depart".equals(type)) { at += s.optDouble("distance", 0); continue; }   // leaving the stop: not a turn
                    Step st = new Step(at, type, m.optString("modifier"), s.optString("name", ""), m.optInt("exit", 0));
                    st.atStop = "arrive".equals(type) && li < legs.length() - 1;
                    JSONArray xs = s.optJSONArray("intersections");
                    JSONArray ln = xs != null && xs.length() > 0 ? xs.getJSONObject(0).optJSONArray("lanes") : null;
                    if (ln != null && ln.length() > 1) {
                        st.lanes = new String[ln.length()];
                        for (int k = 0; k < ln.length(); k++) {
                            JSONObject lane = ln.getJSONObject(k);
                            JSONArray ind = lane.optJSONArray("indications");
                            StringBuilder b = new StringBuilder(lane.optBoolean("valid") ? "+" : "");
                            for (int q = 0; ind != null && q < ind.length(); q++) { if (q > 0) b.append(';'); b.append(ind.getString(q)); }
                            st.lanes[k] = b.toString();
                        }
                    }
                    out.steps.add(st);
                }
                at += s.optDouble("distance", 0);
            }
            // speed limits along this part (OSM maxspeed), one per segment of the line
            JSONObject an = leg.optJSONObject("annotation");
            JSONArray ms = an != null ? an.optJSONArray("maxspeed") : null;
            for (int k = 0; ms != null && k < ms.length() && li0 + k < lim.length; k++) {
                JSONObject v = ms.optJSONObject(k);
                if (v == null || !v.has("speed")) continue;
                double sp = v.optDouble("speed");
                lim[li0 + k] = (int) Math.round("mph".equals(v.optString("unit")) ? sp * 1.609 : sp);
            }
            li0 += ms != null ? ms.length() : 0;
        }
        out.limits = lim;
        return out;
    }

    /** The point of route a that is farthest from route b (sampled, so it's quick even for 300 km). */
    private static double[] apart(Route a, Route b) {
        int na = a.pts.size(), nb = b.pts.size();
        int sa = Math.max(1, na / 150), sb = Math.max(1, nb / 1500);
        double best = -1;
        double[] at = a.pts.get(na / 2);
        for (int i = 0; i < na; i += sa) {
            double[] p = a.pts.get(i);
            double near = Double.MAX_VALUE;
            for (int j = 0; j < nb; j += sb) { double d = meters(p, b.pts.get(j)); if (d < near) near = d; }
            if (near > best) { best = near; at = p; }
        }
        return at;
    }

    private static void use(Route r) {
        pts = r.pts;
        steps = r.steps;
        via = r.via;
        limits = r.limits;
        cum = new double[r.pts.size()];
        for (int i = 1; i < r.pts.size(); i++) cum[i] = cum[i - 1] + meters(r.pts.get(i - 1), r.pts.get(i));
        totalM = r.dist > 0 ? r.dist : cum[cum.length - 1];
        totalS = r.dur;
        seg = 0; doneM = 0; offCount = 0; problem = null; snapped = null;
    }

    /** The route you're on, as a Route (to put back among the other ways when you pick one of them). */
    private static Route current() {
        Route r = new Route();
        r.pts.addAll(pts); r.steps.addAll(steps);
        r.dist = totalM; r.dur = totalS; r.via = via; r.limits = limits;
        return r;
    }

    /** Take the i-th other route instead. */
    static void choose(int i) {
        if (i < 0 || i >= alts.size()) return;
        Route pick = alts.get(i), was = current();
        List<Route> rest = new ArrayList<>(alts);
        rest.set(i, was);
        use(pick);
        for (Route r : rest) r.label = apart(r, pick);
        alts = rest;
        ownLead = true;
        saveRoute();
        android.util.Log.i("GlassRoute", "picked another route via " + pick.via);
        follow(LiveMap.lastLocation());
        changed();
    }

    /** Minutes more (+) or less (-) than the route you're on. */
    static long minutesVs(Route r) { return Math.round((r.dur - totalS) / 60); }

    // ------------------------------------------------------------ following the route as you drive

    /** Called for every GPS fix. */
    static void follow(Location l) {
        if (l == null) return;
        // a destination without a route yet (no GPS / no internet when it was picked): plan it now
        if (dest != null && !active() && !busy && SystemClock.elapsedRealtime() - lastFetch > 20_000) { fetch(l); return; }
        if (!active()) return;
        double[] me = {l.getLatitude(), l.getLongitude()};
        if (meters(me, new double[]{dest.lat, dest.lon}) < 40) { end(); return; }     // arrived
        if (stop != null && meters(me, new double[]{stop.lat, stop.lon}) < 60) {      // at the stop: on to the destination
            android.util.Log.i("GlassRoute", "reached the stop " + stop.name);
            stop = null;
            saveActive(dest);
            if (app != null) startGoogle(app, dest);
        }
        // nearest point on the route, searching ahead of where we were (and a little behind)
        int from = Math.max(0, seg - 3), to = Math.min(pts.size() - 1, seg + 60);
        double best = Double.MAX_VALUE;
        int bestSeg = seg;
        double[] bestPt = null;
        double bestT = 0;
        for (int i = from; i < to; i++) {
            double[] a = pts.get(i), b = pts.get(i + 1);
            double[] pr = project(me, a, b);
            double d = meters(me, new double[]{pr[0], pr[1]});
            if (d < best) { best = d; bestSeg = i; bestPt = new double[]{pr[0], pr[1]}; bestT = pr[2]; }
        }
        // how far off still counts as "on the route": GPS here drifts, more when it's weak
        double tol = Math.max(35, Math.min(60, l.hasAccuracy() ? l.getAccuracy() * 1.3 : 35));
        float v = l.hasSpeed() ? l.getSpeed() : 0f;
        if (best < tol) {                                       // on the road: show you on it, like Google does
            seg = bestSeg;
            snapped = bestPt;
            doneM = cum[seg] + (cum[seg + 1] - cum[seg]) * bestT;
            offCount = 0;
            if (!alts.isEmpty() && doneM > 4000) alts = new ArrayList<>();     // on your way now: the choice is made
        } else {
            snapped = null;
            // a new route only when you're really driving somewhere else -- not for GPS drift while stopped or
            // parked beside the road (that used to fetch a new route every 20 s)
            if (v < 2.5f) offCount = 0;
            else if (++offCount >= 4 && best > 50 && SystemClock.elapsedRealtime() - lastFetch > 25_000 && !busy) {
                offCount = 0;
                android.util.Log.i("GlassRoute", "left the route (" + Math.round(best) + " m off): new route");
                fetch(l);
            }
        }
        changed();
    }

    /** Point on segment a-b closest to p: {lat, lon, t}. */
    private static double[] project(double[] p, double[] a, double[] b) {
        double k = Math.cos(Math.toRadians(a[0]));
        double ax = a[1] * k, ay = a[0], bx = b[1] * k, by = b[0], px = p[1] * k, py = p[0];
        double dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
        double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len));
        return new double[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, t};
    }

    static double meters(double[] a, double[] b) {
        double dLat = (b[0] - a[0]) * 111_320, dLon = (b[1] - a[1]) * 111_320 * Math.cos(Math.toRadians(a[0]));
        return Math.sqrt(dLat * dLat + dLon * dLon);
    }

    // ------------------------------------------------------------ the route survives Glass Home being closed

    /**
     * Opening Google Maps often makes the unit close Glass Home; it used to ask for a brand-new route each time it
     * came back (a different one, sometimes starting with a U-turn). The route itself is saved now and simply reused.
     */
    private static void saveRoute() {
        if (app == null || dest == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("dest", dest.name); o.put("dist", totalM); o.put("dur", totalS); o.put("via", via); o.put("own", ownLead);
            StringBuilder b = new StringBuilder(pts.size() * 20);
            for (double[] p : pts) b.append(String.format(java.util.Locale.US, "%.6f,%.6f;", p[0], p[1]));
            o.put("pts", b.toString());
            JSONArray ss = new JSONArray();
            for (Step st : steps) {
                JSONObject j = new JSONObject();
                j.put("at", st.at); j.put("t", st.type); j.put("m", st.modifier); j.put("r", st.road); j.put("x", st.exit);
                if (st.atStop) j.put("s", true);
                if (st.lanes != null) j.put("l", android.text.TextUtils.join("|", st.lanes));
                ss.put(j);
            }
            o.put("steps", ss);
            StringBuilder lb = new StringBuilder();
            for (int v : limits) lb.append(v).append(',');
            o.put("lim", lb.toString());
            final String data = o.toString();
            final java.io.File f = new java.io.File(app.getFilesDir(), "route.json");
            NET.execute(new Runnable() {
                @Override public void run() {
                    try {
                        java.io.File tmp = new java.io.File(f.getPath() + ".tmp");
                        java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                        out.write(data.getBytes("UTF-8"));
                        out.close();
                        tmp.renameTo(f);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    private static boolean loadRoute() {
        try {
            java.io.File f = new java.io.File(app.getFilesDir(), "route.json");
            if (!f.exists()) return false;
            byte[] all = new byte[(int) f.length()];
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f));
            in.readFully(all);
            in.close();
            JSONObject o = new JSONObject(new String(all, "UTF-8"));
            if (!dest.name.equals(o.optString("dest"))) return false;
            Route r = new Route();
            for (String pair : o.getString("pts").split(";")) {
                if (pair.isEmpty()) continue;
                int c = pair.indexOf(',');
                r.pts.add(new double[]{Double.parseDouble(pair.substring(0, c)), Double.parseDouble(pair.substring(c + 1))});
            }
            JSONArray ss = o.getJSONArray("steps");
            for (int i = 0; i < ss.length(); i++) {
                JSONObject j = ss.getJSONObject(i);
                Step st = new Step(j.getDouble("at"), j.getString("t"), j.getString("m"), j.getString("r"), j.getInt("x"));
                st.atStop = j.optBoolean("s");
                if (j.has("l")) st.lanes = j.getString("l").split("\\|", -1);
                r.steps.add(st);
            }
            r.dist = o.getDouble("dist"); r.dur = o.getDouble("dur"); r.via = o.optString("via");
            String[] lv = o.optString("lim").split(",");
            r.limits = new int[Math.max(0, r.pts.size() - 1)];
            for (int i = 0; i < lv.length && i < r.limits.length; i++) if (!lv[i].isEmpty()) r.limits[i] = Integer.parseInt(lv[i]);
            if (r.pts.size() < 2) return false;
            use(r);
            ownLead = o.optBoolean("own");
            lastFetch = SystemClock.elapsedRealtime();
            android.util.Log.i("GlassRoute", "reused the saved route: " + r.pts.size() + " points");
            follow(LiveMap.lastLocation());
            changed();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void changed() { if (listener != null) listener.onRoute(); }

    // ------------------------------------------------------------ search (Photon, then Nominatim)

    interface Found { void onFound(List<Place> places, String error); }

    private static volatile int suggestSeq;

    private static String firstNonEmpty(String... vals) {
        for (String s : vals) if (s != null && !s.trim().isEmpty()) return s.trim();
        return "";
    }

    private static void addUnique(List<Place> out, Place p) {
        if (p == null || p.name == null || p.name.trim().isEmpty() || Double.isNaN(p.lat) || Double.isNaN(p.lon)) return;
        for (Place x : out) {
            if (x.name.equalsIgnoreCase(p.name) && meters(new double[]{x.lat, x.lon}, new double[]{p.lat, p.lon}) < 40) return;
        }
        out.add(p);
    }

    /** Suggestions while typing (newest only). Photon first; OpenStreetMap Nominatim if needed. */
    static void suggest(final String q, final Found cb) {
        final int my = ++suggestSeq;
        final Location near = LiveMap.lastLocation();
        SEARCH.execute(new Runnable() {
            @Override public void run() {
                if (my != suggestSeq) return;
                final List<Place> out = new ArrayList<>();
                boolean anyOk = false;
                Throwable last = null;
                try { photon(q, near, 6, out); anyOk = true; }
                catch (Throwable t) { last = t; android.util.Log.w("GlassRoute", "photon suggest failed: " + t); }
                if (out.isEmpty() && my == suggestSeq) {
                    try { nominatim(q, near, 6, out); anyOk = true; }
                    catch (Throwable t) { last = t; android.util.Log.w("GlassRoute", "nominatim suggest failed: " + t); }
                }
                if (my != suggestSeq) return;
                rankPlaces(out, q, near);
                final List<Place> f = out;
                final String err = !f.isEmpty() ? null : anyOk ? "No matches" : "Couldn't load suggestions \u2014 check the internet";
                if (last != null && anyOk) android.util.Log.i("GlassRoute", "suggest '" + q + "': fallback had " + f.size());
                UI.post(new Runnable() { @Override public void run() { if (my == suggestSeq) cb.onFound(f, err); } });
            }
        });
    }

    private static void photon(String q, Location near, int limit, List<Place> out) throws Exception {
        String base = "https://photon.komoot.io/api/?limit=" + limit + "&q=" + Uri.encode(q);
        Exception err = null;
        // 1) the whole map: Photon's own importance ranking puts the real landmark ("India Gate", Delhi) first
        try { addPhoton(new JSONObject(get(base, 9_000)), out); }
        catch (Exception t) { err = t; Log.w("GlassRoute", "photon global failed: " + t); }
        // 2) gently biased to the car: local shops and streets still show up, without drowning global exact names
        if (near != null) {
            try {
                String bias = "&lat=" + near.getLatitude() + "&lon=" + near.getLongitude() + "&zoom=8&location_bias_scale=0.2";
                addPhoton(new JSONObject(get(base + bias, 9_000)), out);
                err = null;
            } catch (Exception t) { Log.w("GlassRoute", "photon local failed: " + t); }
        }
        if (out.isEmpty() && err != null) throw err;
    }

    private static void addPhoton(JSONObject root, List<Place> out) throws Exception {
        JSONArray fs = root.optJSONArray("features");
        for (int i = 0; fs != null && i < fs.length(); i++) {
            JSONObject f = fs.optJSONObject(i);
            if (f == null) continue;
            JSONObject p = f.optJSONObject("properties");
            JSONObject geo = f.optJSONObject("geometry");
            if (p == null || geo == null) continue;
            JSONArray c = geo.optJSONArray("coordinates");
            if (c == null || c.length() < 2) continue;
            String name = firstNonEmpty(p.optString("name", ""), p.optString("street", ""),
                    p.optString("city", ""), p.optString("district", ""));
            if (name.isEmpty()) continue;
            StringBuilder d = new StringBuilder();
            String house = p.optString("housenumber", ""), street = p.optString("street", "");
            if (!street.isEmpty()) {
                String line = house.isEmpty() ? street : house + " " + street;
                if (!line.equalsIgnoreCase(name)) d.append(line);
            }
            for (String k : new String[]{"district", "city", "state"}) {
                String v = p.optString(k, "");
                if (!v.isEmpty() && !v.equalsIgnoreCase(name) && d.indexOf(v) < 0) {
                    if (d.length() > 0) d.append(", ");
                    d.append(v);
                }
            }
            addUnique(out, new Place(name, d.toString(), c.getDouble(1), c.getDouble(0)));
        }
    }

    private static int matchScore(Place p, String q, String[] tokens) {
        String name = p.name == null ? "" : p.name.toLowerCase(Locale.ROOT).trim();
        String detail = p.detail == null ? "" : p.detail.toLowerCase(Locale.ROOT);
        if (name.equals(q)) return 0;
        if (name.startsWith(q)) return 1;
        if (name.contains(q)) return 2;
        int inName = 0, inAny = 0;
        for (String t : tokens) {
            if (t.isEmpty()) continue;
            if (name.contains(t)) inName++;
            if (name.contains(t) || detail.contains(t)) inAny++;
        }
        int n = Math.max(1, tokens.length);
        if (inName == n) return 3;
        if (inAny == n) return 4;
        return 5 + Math.round(4f * (n - inAny) / n);
    }

    /** Best name match first (exact, prefix, contains, all query words); proximity to the car breaks ties. */
    private static void rankPlaces(List<Place> out, String q, final Location near) {
        if (out == null || out.size() < 2) return;
        final String nq = q == null ? "" : q.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        final String[] tokens = nq.split(" ");
        Collections.sort(out, new Comparator<Place>() {
            @Override public int compare(Place a, Place b) {
                int sa = matchScore(a, nq, tokens), sb = matchScore(b, nq, tokens);
                if (sa != sb) return sa - sb;
                // Exact / prefix / contained-name matches keep the server's importance order (the monument before
                // a same-named restaurant); partial word matches prefer whichever is nearer to the car.
                if (sa >= 4 && near != null) {
                    double da = meters(new double[]{near.getLatitude(), near.getLongitude()}, new double[]{a.lat, a.lon});
                    double db = meters(new double[]{near.getLatitude(), near.getLongitude()}, new double[]{b.lat, b.lon});
                    if (Math.abs(da - db) > 50) return da < db ? -1 : 1;
                }
                return 0;
            }
        });
    }

    private static void nominatim(String q, Location near, int limit, List<Place> out) throws Exception {
        String base = "https://nominatim.openstreetmap.org/search?format=json&addressdetails=1&accept-language=en&dedupe=1&limit="
                + limit + "&q=" + Uri.encode(q);
        if (near != null) {
            // prefer results near the car; if nothing is in that box, search the whole map
            String vb = "&viewbox=" + (near.getLongitude() - 1.5) + "," + (near.getLatitude() + 1.5) + ","
                    + (near.getLongitude() + 1.5) + "," + (near.getLatitude() - 1.5) + "&bounded=1";
            JSONArray local = new JSONArray(get(base + vb, 10_000));
            parseNominatim(local, out);
            if (!out.isEmpty()) return;
        }
        parseNominatim(new JSONArray(get(base, 10_000)), out);
    }

    private static void parseNominatim(JSONArray rs, List<Place> out) {
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            String full = r.optString("display_name", "");
            if (full.isEmpty()) continue;
            String[] parts = full.split(",\\s*", 2);
            String name = firstNonEmpty(r.optString("name", ""), parts[0]);
            String detail = parts.length > 1 ? parts[1] : "";
            double lat = r.optDouble("lat", Double.NaN), lon = r.optDouble("lon", Double.NaN);
            addUnique(out, new Place(name, detail, lat, lon));
        }
    }

    /** Explicit search (Search key): Photon and Nominatim together, deduplicated, for the best address coverage. */
    static void search(final String q, final Found cb) {
        final int my = ++suggestSeq;                              // a real search wins over pending suggestions
        final Location near = LiveMap.lastLocation();
        SEARCH.execute(new Runnable() {
            @Override public void run() {
                List<Place> out = new ArrayList<>();
                boolean anyOk = false;
                Throwable last = null;
                try { photon(q, near, 8, out); anyOk = true; }
                catch (Throwable t) { last = t; android.util.Log.w("GlassRoute", "photon search failed: " + t); }
                if (my != suggestSeq) return;
                try { nominatim(q, near, 8, out); anyOk = true; }
                catch (Throwable t) { last = t; android.util.Log.w("GlassRoute", "nominatim search failed: " + t); }
                if (my != suggestSeq) return;
                rankPlaces(out, q, near);
                final List<Place> f = out;
                final String e = !f.isEmpty() ? null : anyOk ? "No places found" : "Couldn't search \u2014 check the internet";
                android.util.Log.i("GlassRoute", "search '" + q + "': " + f.size() + " places"
                        + (last != null ? ", last error " + last : ""));
                UI.post(new Runnable() { @Override public void run() { if (my == suggestSeq) cb.onFound(f, e); } });
            }
        });
    }

    // ------------------------------------------------------------ recent places

    // ------------------------------------------------------------ nearby: petrol, food, ATM... (OpenStreetMap)

    /** Categories for "Nearby": label, OpenStreetMap filter. */
    static final String[][] NEARBY = {
            {"\u26FD  Petrol", "[amenity=fuel]"},
            {"\uD83C\uDF74  Food", "[amenity~\"^(restaurant|fast_food|food_court)$\"]"},
            {"\u2615  Cafe", "[amenity=cafe]"},
            {"\uD83C\uDFE7  ATM", "[amenity=atm]"},
            {"\uD83C\uDD7F  Parking", "[amenity=parking]"},
            {"\uD83D\uDEBB  Toilets", "[amenity=toilets]"},
            {"\uD83C\uDFE5  Hospital", "[amenity~\"^(hospital|clinic)$\"]"},
            {"\u26A1  EV charge", "[amenity=charging_station]"},
    };
    private static final ExecutorService NEAR = Executors.newSingleThreadExecutor();
    private static volatile int nearSeq;

    /**
     * Places of a kind like Google's "Search along route": on a trip, the ones within ~600 m of the next 40 km of your
     * route, in the order you'll pass them; without a route, the ones within 5 km of you, nearest first.
     */
    static void nearby(final int kind, final Found cb) {
        final int my = ++nearSeq;
        final Location me = LiveMap.lastLocation();
        // the route ahead, a point every ~1 km (Overpass takes it as a line)
        final List<double[]> line = new ArrayList<>();
        final List<Double> lineAt = new ArrayList<>();
        if (active() && snapped != null) {
            double next = doneM;
            for (int i = seg; i < pts.size() && cum[i] < doneM + 40_000; i++) {
                if (cum[i] >= next) { line.add(pts.get(i)); lineAt.add(cum[i]); next = cum[i] + 1000; }
            }
            if (line.size() < 2) line.clear();
        }
        if (line.isEmpty() && me == null) { cb.onFound(new ArrayList<Place>(), "Waiting for GPS\u2026"); return; }
        NEAR.execute(new Runnable() {
            @Override public void run() {
                List<Place> out = new ArrayList<>();
                String err = null;
                StringBuilder around = new StringBuilder();
                if (!line.isEmpty()) {
                    around.append("(around:600");
                    for (double[] p : line) around.append(String.format(java.util.Locale.US, ",%.5f,%.5f", p[0], p[1]));
                    around.append(")");
                } else around.append(String.format(java.util.Locale.US, "(around:5000,%.5f,%.5f)", me.getLatitude(), me.getLongitude()));
                String q = "[out:json][timeout:20];nwr" + NEARBY[kind][1] + around + ";out center 60;";
                String[] hosts = {"https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter",
                        "https://overpass.private.coffee/api/interpreter"};
                JSONArray els = null;
                for (String h : hosts) {
                    try { els = new JSONObject(get(h + "?data=" + Uri.encode(q), 16_000)).optJSONArray("elements"); break; }
                    catch (Throwable t) { err = t.getClass().getSimpleName(); android.util.Log.w("GlassRoute", "nearby failed at " + h + ": " + t); }
                }
                String label = NEARBY[kind][0].replaceAll("^\\S+\\s+", "");
                for (int i = 0; els != null && i < els.length(); i++) {
                    JSONObject e = els.optJSONObject(i);
                    if (e == null) continue;
                    JSONObject c = e.optJSONObject("center");
                    double la = c != null ? c.optDouble("lat") : e.optDouble("lat"), lo = c != null ? c.optDouble("lon") : e.optDouble("lon");
                    if (Double.isNaN(la) || Double.isNaN(lo)) continue;
                    JSONObject t = e.optJSONObject("tags");
                    String name = t == null ? "" : t.optString("name", t.optString("brand", ""));
                    String brand = t == null ? "" : t.optString("brand", t.optString("operator", ""));
                    StringBuilder d = new StringBuilder();
                    if (!brand.isEmpty() && !brand.equals(name)) d.append(brand);
                    String street = t == null ? "" : t.optString("addr:street", t.optString("addr:city", ""));
                    if (!street.isEmpty()) { if (d.length() > 0) d.append(", "); d.append(street); }
                    Place p = new Place(name.isEmpty() ? label : name, d.toString(), la, lo);
                    double[] at = {la, lo};
                    if (!line.isEmpty()) {
                        int best = 0; double bd = Double.MAX_VALUE;
                        for (int k = 0; k < line.size(); k++) { double dd = meters(at, line.get(k)); if (dd < bd) { bd = dd; best = k; } }
                        p.ahead = Math.max(0, lineAt.get(best) - doneM);
                    } else p.ahead = -1;
                    out.add(p);
                }
                final boolean along = !line.isEmpty();
                final double[] mePt = me == null ? null : new double[]{me.getLatitude(), me.getLongitude()};
                java.util.Collections.sort(out, new java.util.Comparator<Place>() {
                    @Override public int compare(Place x, Place y) {
                        if (along) return Double.compare(x.ahead, y.ahead);
                        if (mePt == null) return 0;
                        return Double.compare(meters(mePt, new double[]{x.lat, x.lon}), meters(mePt, new double[]{y.lat, y.lon}));
                    }
                });
                if (out.size() > 25) out = new ArrayList<>(out.subList(0, 25));
                final List<Place> f = out;
                final String e = els == null ? "Nearby search isn't available right now" : out.isEmpty()
                        ? (along ? "None near the next 40 km of your route" : "None within 5 km") : null;
                UI.post(new Runnable() { @Override public void run() { if (my == nearSeq) cb.onFound(f, e); } });
            }
        });
    }

    static List<Place> recents(Context c) {
        List<Place> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("recent", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Place(o.getString("n"), o.optString("d"), o.getDouble("la"), o.getDouble("lo")));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void remember(Context c, Place p) {
        try {
            JSONArray a = new JSONArray();
            JSONObject o = new JSONObject();
            o.put("n", p.name); o.put("d", p.detail); o.put("la", p.lat); o.put("lo", p.lon);
            a.put(o);
            for (Place r : recents(c)) {
                if (a.length() >= 8) break;
                if (meters(new double[]{r.lat, r.lon}, new double[]{p.lat, p.lon}) < 50) continue;
                JSONObject x = new JSONObject();
                x.put("n", r.name); x.put("d", r.detail); x.put("la", r.lat); x.put("lo", r.lon);
                a.put(x);
            }
            prefs(c).edit().putString("recent", a.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("route", Context.MODE_PRIVATE); }

    // ------------------------------------------------------------ http

    static final class HttpError extends java.io.IOException {
        final int code;
        final String body;
        HttpError(int code, String body) {
            super("http " + code);
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    /** Hosts whose TLS chain this Android 8.1 unit doesn't accept: once known, use plain http directly. */
    private static final java.util.Set<String> PLAIN = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    static String get(String url) throws Exception { return get(url, 12_000); }

    /**
     * Some of these servers present certificates Android 8.1 can't validate on this unit. Then the same address is
     * asked over plain http (only map positions and place names travel, nothing private).
     */
    static String get(String url, int timeoutMs) throws Exception {
        boolean https = url.startsWith("https://");
        String host = null;
        try { host = new URL(url).getHost(); } catch (Exception ignored) {}
        if (https && host != null && PLAIN.contains(host)) {
            try {
                return get1("http://" + url.substring(8), timeoutMs);
            } catch (Exception e) {
                PLAIN.remove(host);                            // plain didn't work after all: try https again
            }
        }
        try {
            return get1(url, timeoutMs);
        } catch (javax.net.ssl.SSLException e) {
            if (!https) throw e;
            Log.w("GlassRoute", "secure connection failed (" + e + "), trying http: " + url);
            String body;
            try {
                body = get1("http://" + url.substring(8), timeoutMs);
            } catch (Exception e2) {
                Log.w("GlassRoute", "http fallback failed too: " + e2);
                if (e2 instanceof HttpError) throw e2;         // the server answered: let callers see its status
                throw e;
            }
            if (host != null) PLAIN.add(host);                 // only remembered after it actually worked
            return body;
        }
    }

    private static String get1(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(Math.max(3_000, Math.min(15_000, timeoutMs)));
        c.setReadTimeout(Math.max(3_000, timeoutMs));
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "GlassHome/1.0 (car head unit launcher; personal use)");
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                InputStream es = c.getErrorStream();
                String body = es == null ? "" : read(es, 8192);
                throw new HttpError(code, body);
            }
            return read(c.getInputStream(), 2 * 1024 * 1024);
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in, int max) throws Exception {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                b.write(buf, 0, n);
                if (b.size() >= max) break;
            }
            return b.toString("UTF-8");
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private RouteHub() {}
}
