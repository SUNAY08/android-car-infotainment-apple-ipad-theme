package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Time-synced lyrics from LRCLIB (free, no key), kept on the unit so a song is fetched once,
 * and the Apple Music style view that scrolls them in time with the song.
 */
final class Lyrics {
    private Lyrics() {}

    static final class Line {
        final long t;            // ms from the start of the song; -1 for unsynced lyrics
        final String text;
        Line(long t, String text) { this.t = t; this.text = text; }
    }

    /** lines == null: none found. synced == false: words only, no timing. */
    interface Callback { void onLyrics(String key, List<Line> lines, boolean synced); }

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final HashMap<String, List<Line>> MEM = new HashMap<>();
    private static final Object LOCK = new Object();
    private static final HashMap<String, Req> ACTIVE = new HashMap<>();
    private static final Pattern TAG = Pattern.compile("\\[(\\d+):(\\d+)(?:[.:](\\d+))?\\]");

    /** One lyrics lookup for a song key, shared by every caller that asks for the same song while it runs / retries. */
    private static final class Req {
        final String key, title, artist;
        final long durMs;
        final int mode;
        final ArrayList<Callback> waiters = new ArrayList<>();
        int attempt;
        boolean delayed, stopped;
        java.util.concurrent.Future<?> future;
        Req(String key, String title, String artist, long durMs, int mode) {
            this.key = key; this.title = title; this.artist = artist; this.durMs = durMs; this.mode = mode;
        }
    }

    private static boolean synced(List<Line> l) { return l != null && !l.isEmpty() && l.get(0).t >= 0; }
    private static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("lyrics cancelled");
    }

    // ---------------------------------------------------- which letters the words are shown in

    static final int ENGLISH = 0, HINDI = 1, ORIGINAL = 2;
    static final String[] SCRIPT_NAMES = {"English letters", "\u0939\u093F\u0902\u0926\u0940 (Hindi)", "Original"};
    static final String[] SCRIPT_SHORT = {"Aa", "\u0905", "Orig"};

    /** Shared with the Lyrics screensaver's "Lyrics in" option (same setting). */
    static int script(Context c) {
        int v = c.getSharedPreferences("standby2", Context.MODE_PRIVATE).getInt(StandBy.LYRICS + ".script", ENGLISH);
        return v >= 0 && v <= 2 ? v : ENGLISH;
    }
    static void setScript(Context c, int v) {
        c.getSharedPreferences("standby2", Context.MODE_PRIVATE).edit().putInt(StandBy.LYRICS + ".script", v).apply();
    }
    /** Cache key for a song in the chosen letters. */
    static String keyFor(Context c, String songKey) { return songKey + "#" + script(c); }

    /** Callers pass a key from keyFor(): each choice of letters is fetched / cached on its own. */
    /** Refresh: forget this song's lyrics (memory and the saved file, also a saved "none found") so they are looked up again. */
    static void forget(Context c, String key) {
        if (key == null) return;
        cancel(key);
        synchronized (LOCK) { MEM.remove(key); }
        try {
            File f = new File(new File(c.getCacheDir(), "lyrics"), Integer.toHexString(key.hashCode()) + "_" + key.length() + "_v5.lrc");
            f.delete();
            new File(f.getPath() + ".none").delete();
        } catch (Throwable ignored) {}
    }

    /** Stop a lookup (and its offline retries) for a song that is no longer on screen. Saved lyrics stay on disk. */
    static void cancel(String key) {
        if (key == null) return;
        Req r;
        synchronized (LOCK) { r = ACTIVE.remove(key); }
        if (r != null) {
            r.stopped = true;
            java.util.concurrent.Future<?> f = r.future;
            if (f != null) f.cancel(true);
        }
    }

    static void fetch(Context c, final String key, final String title, final String artist, final long durMs, final Callback cb) {
        if (key == null) return;
        synchronized (LOCK) {
            if (MEM.containsKey(key)) {
                final List<Line> l = MEM.get(key);
                final boolean s = synced(l);
                if (cb != null) UI.post(new Runnable() { @Override public void run() { cb.onLyrics(key, l, s); } });
                return;
            }
        }
        final Context app = c.getApplicationContext();
        final int mode = script(c);
        Req fresh = null;
        boolean tellNull = false;
        synchronized (LOCK) {
            Req r = ACTIVE.get(key);
            if (r == null) {
                r = new Req(key, title == null ? "" : title, artist == null ? "" : artist, durMs, mode);
                ACTIVE.put(key, r);
                fresh = r;
            }
            if (cb != null && !r.waiters.contains(cb)) r.waiters.add(cb);
            tellNull = r.delayed && cb != null;
        }
        if (tellNull) UI.post(new Runnable() { @Override public void run() { if (cb != null) cb.onLyrics(key, null, false); } });
        if (fresh != null) start(app, fresh);
    }

    /** Runs one attempt on the pool; offline failures retry after 20 s, 45 s, 90 s, then every 3 min (8 times). */
    private static void start(final Context app, final Req r) {
        try {
            r.future = POOL.submit(new Runnable() {
                @Override public void run() {
                    synchronized (LOCK) {
                        if (r.stopped || ACTIVE.get(r.key) != r) return;
                        r.delayed = false;
                    }
                    String lrc = null;
                    boolean tryNet = true, failed = false;
                    try {
                        File dir = new File(app.getCacheDir(), "lyrics");
                        File f = new File(dir, Integer.toHexString(r.key.hashCode()) + "_" + r.key.length() + "_v5.lrc");
                        File none = new File(f.getPath() + ".none");
                        dir.mkdirs();
                        if (f.exists()) { lrc = read(f); tryNet = false; }
                        else if (none.exists() && System.currentTimeMillis() - none.lastModified() < 6 * 3600_000L) tryNet = false;
                        if (tryNet) {
                            checkCancelled();
                            lrc = findLyrics(r.title, r.artist, r.durMs, r.mode);
                            checkCancelled();
                            if (lrc != null) write(f, lrc); else write(none, "");
                        }
                    } catch (Throwable t) {
                        failed = true;                             // offline / no source answered: don't remember "none"
                    }
                    final List<Line> lines = lrc == null ? null : parse(lrc, r.mode);
                    final boolean remember = !failed;
                    final boolean fFailed = failed;
                    final boolean cancelled = Thread.currentThread().isInterrupted();
                    UI.post(new Runnable() {
                        @Override public void run() {
                            if (cancelled) return;
                            boolean retry = false;
                            ArrayList<Callback> callbacks = new ArrayList<>();
                            synchronized (LOCK) {
                                if (r.stopped || ACTIVE.get(r.key) != r) return;
                                if (remember) {
                                    if (MEM.size() >= 24) {
                                        java.util.Iterator<String> it = MEM.keySet().iterator();
                                        if (it.hasNext()) { it.next(); it.remove(); }
                                    }
                                    MEM.put(r.key, lines);
                                }
                                if (fFailed && r.attempt < 8) {
                                    r.attempt++;
                                    r.delayed = true;
                                    retry = true;
                                    if (r.attempt == 1) callbacks.addAll(r.waiters);      // first miss: say so; retries stay quiet
                                } else {
                                    ACTIVE.remove(r.key);
                                    callbacks.addAll(r.waiters);
                                    r.waiters.clear();
                                }
                            }
                            for (Callback cb : callbacks) cb.onLyrics(r.key, lines, synced(lines));
                            if (retry) {
                                final long wait = r.attempt == 1 ? 20_000L : r.attempt == 2 ? 45_000L : r.attempt == 3 ? 90_000L : 180_000L;
                                UI.postDelayed(new Runnable() {
                                    @Override public void run() {
                                        boolean go;
                                        synchronized (LOCK) { go = !r.stopped && ACTIVE.get(r.key) == r; }
                                        if (go) start(app, r);
                                    }
                                }, wait);
                            }
                        }
                    });
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            synchronized (LOCK) { if (ACTIVE.get(r.key) == r) ACTIVE.remove(r.key); }
        }
    }

    /** "[01:02.34] words" lines -> sorted list; plain text -> unsynced lines. */
    static synchronized List<Line> parse(String lrc, int mode) {
        if (mode == ENGLISH && !latin(lrc)) lrc = roman(lrc);       // Punjabi / Hindi / Urdu script -> English letters
        else if (mode == HINDI) lrc = hindi(lrc);                    // Punjabi (Gurmukhi) / Urdu -> Devanagari
        List<Line> out = new ArrayList<>();
        boolean synced = lrc.contains("[") && TAG.matcher(lrc).find();
        for (String raw : lrc.split("\n")) {
            if (!synced) { String s = raw.trim(); if (!s.isEmpty()) out.add(new Line(-1, s)); continue; }
            Matcher m = TAG.matcher(raw);
            List<Long> times = new ArrayList<>();
            int end = 0;
            while (m.find()) {
                long ms = Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000;
                if (m.group(3) != null) { String f = (m.group(3) + "00").substring(0, 3); ms += Long.parseLong(f); }
                times.add(ms);
                end = m.end();
            }
            String text = raw.substring(end).trim();
            for (long t : times) out.add(new Line(t, text.isEmpty() ? "♪" : text));
        }
        if (synced) Collections.sort(out, new java.util.Comparator<Line>() {
            @Override public int compare(Line a, Line b) { return Long.compare(a.t, b.t); }
        });
        return out;
    }

    // ------------------------------------------------------------ every source, best first

    /**
     * LRCLIB first (free and open). When it has nothing, or only words without timing, Musixmatch (the biggest
     * catalogue, strongest for Hindi / Punjabi) and then NetEase are asked. The first synced match wins; otherwise
     * the best words-only match. Throws only when no source could be reached at all (then it retries later).
     */
    private static final String[] SOURCE_NAMES = {"LRCLIB", "Musixmatch", "NetEase", "LRCLIB (title parts)", "Musixmatch (title parts)"};
    /** Per worker thread: did any lyrics server actually reply during the current search? */
    private static final ThreadLocal<Boolean> GOT_REPLY = new ThreadLocal<Boolean>();

    private static String findLyrics(String title, String artist, long durMs, int mode) throws Exception {
        String plain = null;
        int reached = 0;
        Exception last = null;
        GOT_REPLY.set(Boolean.FALSE);
        android.util.Log.i("GlassLyrics", "looking: title=\"" + title + "\" artist=\"" + artist + "\" length=" + durMs / 1000 + "s");
        try {
            // 3 and 4: YouTube videos ("Song - Movie | Actor | Composer | Singer", channel "T-Series"): every piece of the
            // title is a possible singer, and a hit counts when its singer is one of them.
            for (int src = 0; src < 5; src++) {
                checkCancelled();
                try {
                    String r = src == 0 ? fromLrclib(title, artist, durMs, mode)
                            : src == 1 ? fromMusixmatch(title, artist, durMs, mode)
                            : src == 2 ? fromNetEase(title, artist, durMs, mode)
                            : fromTitleParts(title, artist, durMs, mode, src == 4);
                    reached++;
                    if (r == null || r.trim().isEmpty()) continue;
                    if (TAG.matcher(r).find()) {                     // synced: done
                        android.util.Log.i("GlassLyrics", "synced lyrics from " + SOURCE_NAMES[src]);
                        return r;
                    }
                    if (plain == null) { plain = r; android.util.Log.i("GlassLyrics", "words only from " + SOURCE_NAMES[src]); }
                } catch (Exception e) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException("lyrics cancelled");
                    last = e;
                    android.util.Log.i("GlassLyrics", SOURCE_NAMES[src] + " unreachable: " + e);
                }
            }
            // Nobody answered at all (offline, or the only "answer" was a source we're pausing): not a real "none",
            // so don't remember it, and let fetch() try again soon.
            boolean answered = Boolean.TRUE.equals(GOT_REPLY.get());
            if (plain == null && !answered) throw last != null ? last : new java.io.IOException("no source answered");
            if (reached == 0 && last != null) throw last;
            if (plain == null) android.util.Log.i("GlassLyrics", "no lyrics anywhere for \"" + title + "\"");
            return plain;
        } finally {
            GOT_REPLY.remove();
        }
    }

    // ------------------------------------------------------------ YouTube video titles

    /** Pieces of a video title: [0] = possible song names, [1] = possible singers (labels / channels left out). */
    static List<List<String>> titleParts(String title, String artist) {
        List<String> songs = new ArrayList<>(), people = new ArrayList<>();
        if (title == null) title = "";
        // first: the start of the title up to "(" "[" or "|" -- "Diljit Dosanjh - Lover (Official Video) Intense" -> Lover
        String head = title.split("[\\(\\[|\uFF5C]", 2)[0]
                .replaceAll("(?i)\\b(full|official|lyrical|lyrics?|audio|video|song|hd|4k)\\b", " ");
        for (String d : head.split("\\s+[\\-\u2013\u2014:]+\\s+|^\\s*:\\s*|\\s*:\\s+")) {
            String x = d.replaceAll("^[\\s\\-:\u2013\u2014.]+|[\\s\\-:\u2013\u2014.]+$", "").replaceAll("\\s{2,}", " ");
            if (x.length() >= 2) addOnce(songs, x);
        }
        // "(From "Movie")", "[Official Video]", "Full Song", "4K" ... go; the separators stay
        String t = title.replaceAll("[\\(\\[][^\\)\\]]*[\\)\\]]", " ")
                .replaceAll("(?i)\\b(full|official|lyrical|lyrics?|audio|video|song|songs|hd|4k|8k|1080p|remastered|music|new|latest|hindi|punjabi|bollywood)\\b", " ")
                .replaceAll("[\"'\u201C\u201D]", " ");
        String[] pipes = t.split("\\s*[|\uFF5C/]\\s*");
        for (int i = 0; i < pipes.length; i++) {
            String piece = pipes[i].replaceAll("\\s{2,}", " ").replaceAll("^[\\s\\-:\u2013\u2014.]+|[\\s\\-:\u2013\u2014.]+$", "").trim();
            if (piece.isEmpty()) continue;
            String[] dash = piece.split("\\s+[\\-\u2013\u2014:]+\\s+");
            for (int j = 0; j < dash.length; j++) {
                String d = dash[j].trim();
                if (d.isEmpty()) continue;
                if (i == 0) addOnce(songs, d);                  // the first piece holds the song (maybe "Song - Movie" / "Singer - Song")
                for (String who : d.split("(?i)\\s*(?:,|&|\\+|\\s+x\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+featuring\\s+|\\s+with\\s+)\\s*")) {
                    String w = who.trim();
                    if (w.length() >= 3 && !isLabel(w)) addOnce(people, w);
                }
            }
        }
        if (artist != null) for (String who : singer(artist).split("\\s*,\\s*")) if (who.trim().length() >= 3) addOnce(people, who.trim());
        List<List<String>> out = new ArrayList<>();
        out.add(songs);
        out.add(people);
        return out;
    }

    private static void addOnce(List<String> l, String s) {
        for (String x : l) if (x.equalsIgnoreCase(s)) return;
        l.add(s);
    }

    /** Search by song name only, then keep a hit only when its singer is one of the people named in the title. */
    private static String fromTitleParts(String title, String artist, long durMs, int mode, boolean musixmatch) throws Exception {
        List<List<String>> parts = titleParts(title, artist);
        List<String> songs = parts.get(0), people = parts.get(1);
        if (songs.isEmpty() || people.isEmpty()) return null;
        String plain = null;
        int bestScore = -1;
        String best = null;
        for (int i = 0; i < songs.size() && i < 3; i++) {
            String song = songs.get(i);
            if (fold(song).length() < 3) continue;
            if (!musixmatch) {
                JSONArray found = arr(get("https://lrclib.net/api/search?track_name=" + Uri.encode(song)));
                for (int k = 0; k < found.length() && k < 20; k++) {
                    JSONObject o = found.getJSONObject(k);
                    if (o.optBoolean("instrumental", false)) continue;
                    if (!partsMatch(song, people, durMs, o.optString("trackName", ""), o.optString("artistName", ""), o.optDouble("duration", 0))) continue;
                    String body = lyricBody(o);
                    if (body == null) continue;
                    // synced and the right letters first; between equals, the length closest to what is playing
                    int off = durMs > 0 ? (int) Math.min(999, Math.abs(durMs / 1000.0 - o.optDouble("duration", 0))) : 0;
                    int sc = ((synced(o) ? 20 : 0) + fit(body, mode)) * 1000 - off;
                    if (sc > bestScore) { bestScore = sc; best = body; }
                }
                if (best != null && TAG.matcher(best).find()) return best;
            } else {
                JSONObject b = mxm("track.search", "q_track=" + Uri.encode(song) + "&page_size=15&page=1&s_track_rating=desc&f_has_lyrics=1");
                JSONArray list = b == null ? null : b.optJSONArray("track_list");
                for (int k = 0; list != null && k < list.length(); k++) {
                    JSONObject tr = list.getJSONObject(k).optJSONObject("track");
                    if (tr == null || tr.optInt("instrumental") == 1) continue;
                    if (!partsMatch(song, people, durMs, tr.optString("track_name"), tr.optString("artist_name"), tr.optDouble("track_length", 0))) continue;
                    long id = tr.optLong("track_id");
                    if (tr.optInt("has_subtitles") == 1) {
                        JSONObject sb = mxm("track.subtitle.get", "track_id=" + id + "&subtitle_format=lrc");
                        JSONObject sub = sb == null ? null : sb.optJSONObject("subtitle");
                        String lrc = sub == null ? null : sub.optString("subtitle_body", null);
                        if (lrc != null && TAG.matcher(lrc).find()) return lrc;
                    }
                    if (plain == null && tr.optInt("has_lyrics") == 1) {
                        JSONObject lb = mxm("track.lyrics.get", "track_id=" + id);
                        JSONObject ly = lb == null ? null : lb.optJSONObject("lyrics");
                        String body = ly == null ? null : ly.optString("lyrics_body", null);
                        if (body != null) {
                            body = body.replaceAll("(?m)^\\*+.*\\*+\\s*$", "").replaceAll("\\(\\d+\\)\\s*$", "").trim();
                            if (!body.isEmpty()) plain = body;
                        }
                    }
                }
            }
        }
        return best != null ? best : plain;
    }

    /** Same song name, sung by someone named in the video title, and a length that fits (a video may run longer). */
    private static boolean partsMatch(String song, List<String> people, long durMs, String gotTitle, String gotArtist, double gotDur) {
        if (badVersion(song, gotTitle + " " + gotArtist)) return false;
        String want = fold(song);
        if (want.isEmpty() || !want.equals(fold(gotTitle))) return false;
        List<String> got = people(gotArtist);
        if (got.isEmpty()) return false;
        boolean named = false;
        for (String p : people) {
            String f = fold(p);
            if (f.isEmpty()) continue;
            for (String g : got) if (personEq(f, g)) { named = true; break; }
            if (named) break;
        }
        return named && durationOk(durMs, gotDur, false);
    }

    /** Song name and the (name, singer) pairs worth asking for; index 0 holds the bare title. */
    private static List<String[]> query(String title, String artist) {
        String[] cleaned = MusicUi.clean(title);
        String t = cleaned[0] == null ? "" : cleaned[0].trim();
        String a = singer(artist);
        if (a.isEmpty() && cleaned[1] != null) a = singer(cleaned[1].split("\u00B7")[0]);
        List<String[]> tries = new ArrayList<>();
        tries.add(new String[]{t, ""});
        if (t.isEmpty()) return tries;
        String[] dash = t.split("\\s+[\\-\u2013\u2014|:]+\\s+", 2);
        if (dash.length == 2) {
            String left = dash[0].trim(), right = dash[1].trim();
            String rightSinger = singer(right), leftSinger = singer(left);
            if (!rightSinger.isEmpty()) addTry(tries, left, a.isEmpty() ? rightSinger : a);
            if (!leftSinger.isEmpty() && rightSinger.isEmpty()) addTry(tries, right, leftSinger);
        }
        if (!a.isEmpty()) addTry(tries, t, a);
        return tries;
    }

    // ------------------------------------------------------------ Musixmatch (the desktop app's own service)

    private static final String MXM = "https://apic-desktop.musixmatch.com/ws/1.1/";
    private static final String[][] MXM_HEADERS = {{"authority", "apic-desktop.musixmatch.com"}, {"cookie", "AWSELBCORS=0; AWSELB=0"}};
    private static String mxmToken;
    private static long mxmTokenAt, mxmPausedUntil;

    private static synchronized String mxmToken() throws Exception {
        long now = System.currentTimeMillis();
        if (mxmToken != null && now - mxmTokenAt < 6 * 3600_000L) return mxmToken;
        if (now < mxmPausedUntil) return null;                       // it asked us to slow down: leave it a while
        String body = get(MXM + "token.get?app_id=web-desktop-app-v1.0&user_language=en&t=" + now, MXM_HEADERS);
        JSONObject msg = body == null ? null : new JSONObject(body).optJSONObject("message");
        String tok = null;
        if (msg != null && msg.optJSONObject("header") != null && msg.getJSONObject("header").optInt("status_code") == 200
                && msg.optJSONObject("body") != null) tok = msg.getJSONObject("body").optString("user_token", "");
        if (tok == null || tok.isEmpty() || tok.startsWith("UpgradeOnly")) { mxmPausedUntil = now + 15 * 60_000L; return null; }
        mxmToken = tok;
        mxmTokenAt = now;
        return tok;
    }

    /** One Musixmatch call; null when it has nothing (or isn't answering). */
    private static JSONObject mxm(String method, String params) throws Exception {
        for (int round = 0; round < 2; round++) {
            String tok = mxmToken();
            if (tok == null) return null;
            String body = get(MXM + method + "?app_id=web-desktop-app-v1.0&usertoken=" + Uri.encode(tok) + "&" + params, MXM_HEADERS);
            if (body == null) return null;
            JSONObject msg = new JSONObject(body).optJSONObject("message");
            if (msg == null || msg.optJSONObject("header") == null) return null;
            int status = msg.getJSONObject("header").optInt("status_code");
            if (status == 401) { synchronized (Lyrics.class) { mxmToken = null; } continue; }   // old pass: get a new one once
            if (status != 200) return null;
            return msg.optJSONObject("body");
        }
        return null;
    }

    private static String fromMusixmatch(String title, String artist, long durMs, int mode) throws Exception {
        List<String[]> tries = query(title, artist);
        String plain = null;
        for (int i = 1; i < tries.size() && i <= 3; i++) {              // only with a singer: a bare title is too easy to get wrong
            String track = tries.get(i)[0], who = tries.get(i)[1];
            JSONObject b = mxm("track.search", "q_track=" + Uri.encode(track) + "&q_artist=" + Uri.encode(who)
                    + "&page_size=8&page=1&s_track_rating=desc&f_has_lyrics=1");
            JSONArray list = b == null ? null : b.optJSONArray("track_list");
            if (list == null) continue;
            for (int k = 0; k < list.length(); k++) {
                JSONObject tr = list.getJSONObject(k).optJSONObject("track");
                if (tr == null || tr.optInt("instrumental") == 1) continue;
                if (!sameSong(track, who, durMs, tr.optString("track_name"), tr.optString("artist_name"), tr.optDouble("track_length", 0))) continue;
                long id = tr.optLong("track_id");
                if (tr.optInt("has_subtitles") == 1) {
                    JSONObject sb = mxm("track.subtitle.get", "track_id=" + id + "&subtitle_format=lrc");
                    JSONObject sub = sb == null ? null : sb.optJSONObject("subtitle");
                    String lrc = sub == null ? null : sub.optString("subtitle_body", null);
                    if (lrc != null && TAG.matcher(lrc).find()) return lrc;
                }
                if (plain == null && tr.optInt("has_lyrics") == 1) {
                    JSONObject lb = mxm("track.lyrics.get", "track_id=" + id);
                    JSONObject ly = lb == null ? null : lb.optJSONObject("lyrics");
                    String body = ly == null ? null : ly.optString("lyrics_body", null);
                    if (body != null) {
                        body = body.replaceAll("(?m)^\\*+.*\\*+\\s*$", "").replaceAll("\\(\\d+\\)\\s*$", "").trim();
                        if (!body.isEmpty()) plain = body;
                    }
                }
            }
        }
        return plain;
    }

    // ------------------------------------------------------------ NetEase Cloud Music (big catalogue, synced)

    private static final String[][] NE_HEADERS = {{"Referer", "https://music.163.com/"},
            {"User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"}};
    private static final Pattern NE_CREDIT = Pattern.compile("^\\s*(\\[[^\\]]*\\])+\\s*(\u4f5c\u8bcd|\u4f5c\u66f2|\u7f16\u66f2|\u5236\u4f5c|\u5236\u4f5c\u4eba|\u6df7\u97f3|\u6bcd\u5e26|\u548c\u58f0|\u5409\u4ed6|\u8d1d\u65af|\u9f13|\u5f26\u4e50|\u5f55\u97f3|\u76d1\u5236|\u51fa\u54c1|OP|SP|\u8bcd|\u66f2)\\s*[:\uff1a].*$");

    private static String fromNetEase(String title, String artist, long durMs, int mode) throws Exception {
        List<String[]> tries = query(title, artist);
        for (int i = 1; i < tries.size() && i <= 2; i++) {               // only with a singer, like Musixmatch
            String track = tries.get(i)[0], who = tries.get(i)[1];
            String body = get("https://music.163.com/api/search/get?type=1&limit=10&s=" + Uri.encode(track + " " + who), NE_HEADERS);
            JSONObject res = body == null ? null : new JSONObject(body).optJSONObject("result");
            JSONArray songs = res == null ? null : res.optJSONArray("songs");
            if (songs == null) continue;
            for (int k = 0; k < songs.length(); k++) {
                JSONObject so = songs.getJSONObject(k);
                JSONArray ar = so.optJSONArray("artists");
                StringBuilder names = new StringBuilder();
                for (int j = 0; ar != null && j < ar.length(); j++) {
                    if (names.length() > 0) names.append(", ");
                    names.append(ar.getJSONObject(j).optString("name"));
                }
                if (!sameSong(track, who, durMs, so.optString("name"), names.toString(), so.optLong("duration") / 1000.0)) continue;
                String ly = get("https://music.163.com/api/song/lyric?lv=1&kv=1&tv=-1&id=" + so.optLong("id"), NE_HEADERS);
                JSONObject lo = ly == null ? null : new JSONObject(ly).optJSONObject("lrc");
                String lrc = lo == null ? null : lo.optString("lyric", null);
                if (lrc == null || !TAG.matcher(lrc).find()) continue;
                StringBuilder clean = new StringBuilder();
                for (String line : lrc.split("\n")) if (!NE_CREDIT.matcher(line).matches()) clean.append(line).append('\n');
                return clean.toString();
            }
        }
        return null;
    }

    // ------------------------------------------------------------ LRCLIB

    private static String fromLrclib(String title, String artist, long durMs, int mode) throws Exception {
        String[] cleaned = MusicUi.clean(title);
        String t = cleaned[0] == null ? "" : cleaned[0].trim();
        String a = singer(artist);
        // YouTube's artist field is often the channel ("T-Series"). The real name is then in the title: "Song - Singer" or "Song | Singer".
        if (a.isEmpty() && cleaned[1] != null) a = singer(cleaned[1].split("\u00B7")[0]);
        if (t.isEmpty()) return null;
        List<String[]> tries = new ArrayList<>();
        String[] dash = t.split("\\s+[\\-\u2013\u2014|:]+\\s+", 2);
        if (dash.length == 2) {
            String left = dash[0].trim(), right = dash[1].trim();
            String rightSinger = singer(right), leftSinger = singer(left);
            // "Song - Singer" is the usual YouTube title. "Singer - Song" is the other way round.
            if (!rightSinger.isEmpty()) addTry(tries, left, a.isEmpty() ? rightSinger : a);
            if (!leftSinger.isEmpty() && rightSinger.isEmpty()) addTry(tries, right, leftSinger);
        }
        if (!a.isEmpty()) addTry(tries, t, a);
        String base = "https://lrclib.net/api/";
        String[] best = {null};
        int[] score = {-1};
        boolean[] syncedBest = {false};
        // Duration helps the exact lookup. A long music video is not the studio length, so don't send that.
        boolean durOk = durMs >= 30_000 && durMs <= 8 * 60_000L;
        for (String[] pair : tries) {
            if (syncedBest[0]) break;
            String track = pair[0], who = pair[1];
            String q = "get?track_name=" + Uri.encode(track) + "&artist_name=" + Uri.encode(who)
                    + (durOk ? "&duration=" + Math.round(durMs / 1000.0) : "");
            String one = get(base + q);
            if (one != null) consider(new JSONArray().put(new JSONObject(one)), track, who, durMs, best, score, syncedBest, mode);
            if (!syncedBest[0]) consider(arr(get(base + "search?track_name=" + Uri.encode(track) + "&artist_name=" + Uri.encode(who))), track, who, durMs, best, score, syncedBest, mode);
        }
        // A singer has many songs. Never take "some lyrics for this title" when we know who is singing.
        if (!tries.isEmpty()) return best[0];
        return titleOnly(t, durMs, mode);
    }

    private static void addTry(List<String[]> tries, String track, String who) {
        if (track == null || who == null) return;
        track = track.trim();
        who = who.trim();
        if (track.isEmpty() || who.isEmpty()) return;
        for (String[] e : tries) if (e[0].equalsIgnoreCase(track) && e[1].equalsIgnoreCase(who)) return;
        tries.add(new String[]{track, who});
    }

    /**
     * No singer name at all (a bare YouTube title). Use lyrics only when one recording matches
     * the title and the length. Two singers with the same title is a no, not a guess.
     */
    private static String titleOnly(String title, long durMs, int mode) throws Exception {
        String bare = fold(title);
        if (bare.length() < 8) return null;
        if (!bare.contains(" ") && bare.length() < 12) return null;
        if (durMs < 30_000) return null;
        JSONArray found = arr(get("https://lrclib.net/api/search?track_name=" + Uri.encode(title)));
        String chosen = null;
        int chosenScore = -1;
        String artistGroup = null;
        for (int i = 0; i < found.length() && i < 15; i++) {
            JSONObject o = found.getJSONObject(i);
            if (o.optBoolean("instrumental", false)) continue;
            String gotTitle = o.optString("trackName", "");
            String gotArtist = o.optString("artistName", "");
            if (!sameSong(title, "", durMs, gotTitle, gotArtist, o.optDouble("duration", 0))) continue;
            List<String> g = people(gotArtist);
            String group = g.isEmpty() ? "" : g.get(0);
            if (group.isEmpty()) continue;
            if (artistGroup == null) artistGroup = group;
            else if (!personEq(artistGroup, group)) return null;
            String body = lyricBody(o);
            if (body == null) continue;
            int sc = (synced(o) ? 20 : 0) + fit(body, mode);
            if (sc > chosenScore) { chosenScore = sc; chosen = body; }
        }
        return chosen;
    }

    /** "Arijit Singh - Topic" is the singer. "T-Series" / "YouTube" / a VEVO channel is not. Keeps every real name in a duet. */
    private static String singer(String artist) {
        if (artist == null) return "";
        String s = artist.replaceAll("(?i)\\s*-\\s*topic\\b", " ").trim();
        String[] bits = s.split("(?i)\\s*(?:,|&|/|\\+|\\s+x\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+featuring\\s+|\\s+with\\s+)\\s*");
        StringBuilder keep = new StringBuilder();
        for (String bit : bits) {
            String b = bit.trim();
            if (b.isEmpty() || isLabel(b)) continue;
            if (keep.length() > 0) keep.append(", ");
            keep.append(b);
        }
        return keep.toString();
    }

    /** A music label or YouTube channel ("T-Series", "YRF", "Zee Music Company"), not a singer. */
    static boolean isLabel(String artist) {
        if (artist == null) return true;
        String low = artist.trim().toLowerCase(java.util.Locale.US);
        if (low.isEmpty() || low.equals("youtube") || low.equals("youtube music") || low.equals("unknown")
                || low.equals("unknown artist") || low.equals("<unknown>") || low.contains("vevo")) return true;
        String[] labels = {"t-series", "tseries", "t series", "sony music", "zee music", "saregama", "sa re ga ma", "yrf", "yash raj",
                "tips official", "tips music", "shemaroo", "eros now", "eros music", "wave music", "speed records", "white hill",
                "desi music", "desi melodies", "goldboy", "times music", "venus", "aditya music", "lahari", "think music",
                "jjust music", "vyrl", "geet mp3", "panorama music", "9xm", "b4u", "ultra bollywood", "rajshri", "pen music",
                "junglee music", "global music junction", "dharma", "excel movies", "ishtar music", "sun music", "saavn"};
        for (String label : labels) if (low.contains(label)) return true;
        return low.contains("official") && (low.contains("video") || low.contains("channel") || low.contains("audio"));
    }

    private static JSONArray arr(String json) throws Exception { return json == null ? new JSONArray() : new JSONArray(json); }

    /** A hit counts only when it is this song: same title, this singer (a duet may list them in either order), close enough in length. */
    private static void consider(JSONArray arr, String wantTitle, String wantArtist, long durMs, String[] best, int[] score, boolean[] syncedBest, int mode) throws Exception {
        for (int i = 0; i < arr.length() && i < 12; i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o.optBoolean("instrumental", false)) continue;
            if (!sameSong(wantTitle, wantArtist, durMs, o.optString("trackName", ""), o.optString("artistName", ""), o.optDouble("duration", 0))) continue;
            String body = lyricBody(o);
            if (body == null) continue;
            boolean hasSync = synced(o);
            int sc = (hasSync ? 20 : 0) + fit(body, mode);
            if (sc > score[0]) { score[0] = sc; best[0] = body; syncedBest[0] = hasSync; }
        }
    }

    private static boolean synced(JSONObject o) {
        String s = o.optString("syncedLyrics", "");
        return s != null && !s.isEmpty() && !"null".equals(s);
    }

    private static String lyricBody(JSONObject o) {
        if (synced(o)) return o.optString("syncedLyrics", "");
        String pl = o.optString("plainLyrics", "");
        return pl != null && !pl.isEmpty() && !"null".equals(pl) ? pl : null;
    }

    private static boolean sameSong(String wantTitle, String wantArtist, long durMs, String gotTitle, String gotArtist, double gotDur) {
        if (badVersion(wantTitle + " " + wantArtist, gotTitle + " " + gotArtist)) return false;
        String wantName = fold(wantTitle);
        if (wantName.isEmpty() || !wantName.equals(fold(gotTitle))) return false;
        if (wantArtist.isEmpty()) return durationOk(durMs, gotDur, true);
        if (!artistOk(wantArtist, gotArtist)) return false;
        // Lead singer matches: a video may be a bit longer than the studio track.
        // Only a featured credit matches: length has to agree, or this is someone else's song.
        boolean lead = primaryArtist(wantArtist, gotArtist);
        return durationOk(durMs, gotDur, !lead);
    }

    private static boolean primaryArtist(String want, String got) {
        List<String> w = people(want), g = people(got);
        return !w.isEmpty() && !g.isEmpty() && personEq(w.get(0), g.get(0));
    }

    /** Remix, cover, karaoke and the like are a different recording. Keep them only when the playing title says the same. */
    private static final String[] OTHER_VERSION = {
            "remix", "cover", "karaoke", "slowed", "reverb", "lofi", "lo-fi", "8d", "nightcore",
            "mashup", "sped", "instrumental", "bootleg", "reprise"
    };

    private static boolean badVersion(String want, String got) {
        for (String w : OTHER_VERSION) if (hasWord(want, w) != hasWord(got, w)) return true;
        return false;
    }

    private static boolean hasWord(String text, String word) {
        String h = (" " + (text == null ? "" : text) + " ").toLowerCase(java.util.Locale.US).replaceAll("[^a-z0-9]+", " ");
        String w = (" " + word + " ").toLowerCase(java.util.Locale.US).replaceAll("[^a-z0-9]+", " ");
        return h.contains(w);
    }

    /** Letters used to compare titles. Parenthetical video tags go away; the song name itself stays. */
    private static String fold(String s) {
        if (s == null) return "";
        String c = core(s);
        if (!c.isEmpty() && !latin(c)) c = core(roman(c));
        return c.toLowerCase(java.util.Locale.US).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    private static String core(String s) {
        String x = s.toLowerCase(java.util.Locale.US);
        x = x.replaceAll("\\([^)]*\\)", " ").replaceAll("\\[[^\\]]*\\]", " ");
        x = x.replaceAll("(?i)\\b(feat|ft|featuring)\\b.*$", " ");
        x = x.replaceAll("[^\\p{L}\\p{N} ]", " ");
        x = x.replaceAll("\\b(official|video|audio|lyrics|lyrical|lyric|hd|4k|8k|1080p|full|remastered|visualiser|visualizer)\\b", " ");
        return x.replaceAll("\\s+", " ").trim();
    }

    private static boolean artistOk(String want, String got) {
        List<String> w = people(want), g = people(got);
        if (w.isEmpty() || g.isEmpty()) return false;
        // Duet credits swap order ("Arijit, Shreya" vs "Shreya, Arijit"). A featured name on someone else's song does not count.
        if (personEq(w.get(0), g.get(0))) return true;
        if (w.size() > 1) for (String a : w) if (personEq(a, g.get(0))) return true;
        if (g.size() > 1 && g.size() <= 4) for (String b : g) if (personEq(w.get(0), b)) return true;
        return false;
    }

    private static List<String> people(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String[] bits = s.split("(?i)\\s*(?:,|&|/|\\+|\\s+x\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+featuring\\s+|\\s+with\\s+)\\s*");
        for (String bit : bits) {
            if (bit.trim().isEmpty() || isLabel(bit)) continue;
            String f = fold(bit);
            if (!f.isEmpty()) out.add(f);
        }
        return out;
    }

    private static boolean personEq(String a, String b) {
        if (a.equals(b)) return true;
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        return shorter.length() >= 2 && longer.startsWith(shorter + " ");
    }

    /** strict: no singer, so the length has to agree. Otherwise a music video may run a little longer than the studio track. */
    private static boolean durationOk(long durMs, double gotSec, boolean strict) {
        if (durMs < 30_000 || gotSec < 30) return !strict;
        double want = durMs / 1000.0;
        double diff = Math.abs(want - gotSec);
        double base = Math.min(want, gotSec);
        if (diff <= Math.max(20, base * 0.12)) return true;
        return !strict && want > gotSec && diff <= 150 && want <= gotSec * 1.7;
    }

    private static final int LATIN = 0, DEVA = 1, GURU = 2, ARABIC = 3, OTHER = 4;

    /** The main script of a text. */
    static int scriptOf(String s) {
        int[] n = new int[5];
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!Character.isLetter(ch) && !(ch >= 0x0900 && ch < 0x0A80)) continue;
            if (ch < 0x250) n[LATIN]++;
            else if (ch >= 0x0900 && ch < 0x0980) n[DEVA]++;
            else if (ch >= 0x0A00 && ch < 0x0A80) n[GURU]++;
            else if (ch >= 0x0600 && ch < 0x0700) n[ARABIC]++;
            else n[OTHER]++;
        }
        int best = LATIN;
        for (int k = 1; k < 5; k++) if (n[k] > n[best]) best = k;
        return best;
    }

    private static int fit(String s, int mode) {
        int sc = scriptOf(s);
        if (mode == ORIGINAL) return 3;
        if (mode == HINDI) return sc == DEVA ? 3 : sc == GURU ? 2 : sc == LATIN ? 1 : 0;
        return sc == LATIN ? 3 : sc == DEVA || sc == GURU ? 2 : 1;
    }

    /** Punjabi in Gurmukhi -> the same words in Devanagari (the two scripts line up letter for letter). */
    static String hindi(String s) {
        int sc = scriptOf(s);
        if (sc == GURU) {
            StringBuilder o = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch < 0x0A00 || ch >= 0x0A80) { o.append(ch); continue; }
                if (ch == 0x0A70) o.append('\u0902');                                  // tippi -> anusvara
                else if (ch == 0x0A71) {                                                // addak -> doubled consonant
                    if (i + 1 < s.length()) { char nx = s.charAt(i + 1); if (nx >= 0x0A15 && nx <= 0x0A39) o.append((char) (nx - 0x100)).append('\u094D'); }
                }
                else if (ch == 0x0A72) o.append('\u0905');
                else if (ch == 0x0A73) o.append('\u0909');
                else if (ch == 0x0A75) continue;
                else if (ch == 0x0A5C) o.append('\u0921').append('\u093C');           // ੜ -> ड़
                else o.append((char) (ch - 0x100));
            }
            return o.toString();
        }
        if (sc == ARABIC) {
            try {
                Class<?> c = Class.forName("android.icu.text.Transliterator");
                Object t = c.getMethod("getInstance", String.class).invoke(null, "Any-Devanagari");
                String r = (String) c.getMethod("transliterate", String.class).invoke(t, s);
                if (r != null && scriptOf(r) == DEVA) return r;
            } catch (Throwable ignored) {}
        }
        return s;                       // already Hindi, or English words: leave them
    }

    /** true when the words are (mostly) written in English letters. */
    static boolean latin(String s) {
        int lat = 0, other = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!Character.isLetter(ch)) continue;
            if (ch < 0x250) lat++; else other++;
        }
        return other <= lat * 0.15f;
    }

    private static Object icu;
    private static java.lang.reflect.Method icuRun;
    private static boolean icuTried;

    /** Writes Gurmukhi, Devanagari, Urdu, ... in plain English letters ("ਥੋੜੀ ਸੀ" -> "thori si"). */
    static String roman(String s) {
        // Android's own ICU transliterator (hidden on 8.1, so reached by reflection); our own table if it isn't there
        try {
            if (!icuTried) {
                icuTried = true;
                Class<?> c = Class.forName("android.icu.text.Transliterator");
                icu = c.getMethod("getInstance", String.class).invoke(null, "Any-Latin; Latin-ASCII");
                icuRun = c.getMethod("transliterate", String.class);
            }
            if (icu != null) {
                String r = (String) icuRun.invoke(icu, s);
                if (r != null && latin(r)) return r;
            }
        } catch (Throwable ignored) {}
        return Roman.of(s);
    }

    /** Small transliterator for Gurmukhi (Punjabi), Devanagari (Hindi) and Urdu, the way songs are usually romanised. */
    static final class Roman {
        // Gurmukhi (U+0A00) and Devanagari (U+0900) keep their letters at the same offsets
        private static final String[] CONS = new String[0x80], VOW = new String[0x80], MATRA = new String[0x80];
        static {
            String[][] c = {{"15","k"},{"16","kh"},{"17","g"},{"18","gh"},{"19","ng"},{"1A","ch"},{"1B","chh"},{"1C","j"},{"1D","jh"},{"1E","ny"},
                    {"1F","t"},{"20","th"},{"21","d"},{"22","dh"},{"23","n"},{"24","t"},{"25","th"},{"26","d"},{"27","dh"},{"28","n"},
                    {"2A","p"},{"2B","ph"},{"2C","b"},{"2D","bh"},{"2E","m"},{"2F","y"},{"30","r"},{"32","l"},{"33","l"},{"35","v"},
                    {"36","sh"},{"37","sh"},{"38","s"},{"39","h"},{"58","q"},{"59","kh"},{"5A","gh"},{"5B","z"},{"5C","r"},{"5D","rh"},{"5E","f"},{"5F","y"}};
            for (String[] x : c) CONS[Integer.parseInt(x[0], 16)] = x[1];
            String[][] v = {{"05","a"},{"06","aa"},{"07","i"},{"08","i"},{"09","u"},{"0A","u"},{"0B","ri"},{"0F","e"},{"10","ai"},{"13","o"},{"14","au"},{"72","a"},{"73","u"}};
            for (String[] x : v) VOW[Integer.parseInt(x[0], 16)] = x[1];
            String[][] m = {{"3E","a"},{"3F","i"},{"40","i"},{"41","u"},{"42","u"},{"43","ri"},{"47","e"},{"48","ai"},{"4B","o"},{"4C","au"}};
            for (String[] x : m) MATRA[Integer.parseInt(x[0], 16)] = x[1];
        }
        private static final String URDU_FROM = "ابپتٹثجچحخدڈذرڑزژسشصضطظعغفقکكگلمنںوہھیيےئءآة";
        private static final String[] URDU_TO = {"a","b","p","t","t","s","j","ch","h","kh","d","d","z","r","r","z","zh","s","sh","s","z","t","z","a","gh","f","q","k","k","g","l","m","n","n","o","h","h","i","i","e","i","","aa","a"};

        static String of(String s) {
            StringBuilder o = new StringBuilder(s.length() + 16);
            int n = s.length();
            for (int i = 0; i < n; i++) {
                char ch = s.charAt(i);
                int base = ch >= 0x0900 && ch < 0x0980 ? 0x0900 : ch >= 0x0A00 && ch < 0x0A80 ? 0x0A00 : -1;
                if (base >= 0) {
                    int k = ch - base;
                    if (CONS[k] != null) {
                        int j = i + 1;
                        if (j < n && s.charAt(j) == base + 0x3C) {                    // nukta: j->z, ph->f, k->q
                            j++;
                            o.append(k == 0x1C ? "z" : k == 0x2B ? "f" : k == 0x15 ? "q" : CONS[k]);
                        } else o.append(CONS[k]);
                        char nx = j < n ? s.charAt(j) : ' ';
                        int nk = nx - base;
                        boolean sameScript = nk >= 0 && nk < 0x80;
                        if (sameScript && MATRA[nk] != null) { o.append(MATRA[nk]); i = j; }
                        else if (sameScript && nk == 0x4D) { i = j; }                // virama: no vowel
                        else {
                            boolean wordEnd = !sameScript || (CONS[nk] == null && VOW[nk] == null && nk != 0x02 && nk != 0x70 && nk != 0x01);
                            if (!wordEnd) o.append('a');                             // inherent "a" (dropped at the end of a word)
                            i = j - 1;
                        }
                    } else if (VOW[k] != null) o.append(VOW[k]);
                    else if (k == 0x02 || k == 0x70 || k == 0x01) o.append('n');      // bindi / tippi / chandrabindu
                    else if (k == 0x03) o.append('h');
                    else if (k == 0x71 && i + 1 < n) {                               // addak: doubles the next consonant
                        int nk = s.charAt(i + 1) - base;
                        if (nk >= 0 && nk < 0x80 && CONS[nk] != null) o.append(CONS[nk].charAt(0));
                    }
                    else if (k == 0x64 || k == 0x65) o.append('.');                  // danda
                    else if (k >= 0x66 && k <= 0x6F) o.append((char) ('0' + k - 0x66));
                    continue;                                                         // matras / virama on their own: nothing
                }
                int u = URDU_FROM.indexOf(ch);
                if (u >= 0) { o.append(URDU_TO[u]); continue; }
                if (ch >= 0x064B && ch <= 0x065F) continue;                           // Arabic vowel marks
                if (ch == 0x06D4) { o.append('.'); continue; }
                if (ch == 0x060C) { o.append(','); continue; }
                if (ch == 0x061F) { o.append('?'); continue; }
                o.append(ch);
            }
            // capitalise the first letter of each line, like romanised lyrics usually are
            String r = o.toString();
            StringBuilder c = new StringBuilder(r.length());
            boolean start = true;
            for (int i = 0; i < r.length(); i++) {
                char ch = r.charAt(i);
                if (start && Character.isLetter(ch)) { c.append(Character.toUpperCase(ch)); start = false; }
                else { c.append(ch); if (ch == '\n' || ch == ']') start = true; }
            }
            return c.toString();
        }
    }

    private static String get(String url) throws Exception { return get(url, null); }

    private static String get(String url, String[][] headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "GlassHome/1.0 (car head unit launcher)");
        if (headers != null) for (String[] hd : headers) c.setRequestProperty(hd[0], hd[1]);
        int code = c.getResponseCode();
        if (code == 429 || code >= 500) { c.disconnect(); throw new java.io.IOException("busy " + code); }  // busy is not an answer: try again later
        GOT_REPLY.set(Boolean.TRUE);
        if (code == 404) return null;
        if (code >= 400) { c.disconnect(); return null; }             // refused: nothing from this one
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }

    private static String read(File f) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }

    private static void write(File f, String s) {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------ the view

    /** Where the song is right now. */
    interface Clock { long positionMs(); boolean seekable(); void seekTo(long ms); }

    /**
     * Apple Music lyrics: big bold lines, the one being sung bright white, the rest faded; scrolls smoothly as the
     * song plays. Tap a line to jump there (when the app allows seeking).
     */
    static final class View extends android.view.View {
        private List<Line> lines;
        private boolean synced;
        private String message = "";
        private String emptyMsg;
        private StaticLayout empty;
        private int emptyW = -1;
        private Clock clock;
        private final TextPaint cur = new TextPaint(Paint.ANTI_ALIAS_FLAG), other = new TextPaint(Paint.ANTI_ALIAS_FLAG), msg = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final List<StaticLayout> layouts = new ArrayList<>(), layoutsBig = new ArrayList<>();
        private int laidW = -1;
        private float scroll, userScroll, downY;
        private long lastFrame;
        private boolean jump = true;                 // first frame of new lyrics: no glide, just be there
        private long userAt;
        private boolean dragging;
        // press feedback: the line under the finger lights up softly while held, then seeks on release
        private boolean pressing;
        private int pressLine = -1;
        private final Paint pressBg = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int lineAt(float y) {
            if (lines == null || layouts.isEmpty()) return -1;
            float top = -(scroll + userScroll), gap = Ui.dp(22);
            for (int i = 0; i < layouts.size(); i++) {
                float lh = layouts.get(i).getHeight();
                if (y >= top && y <= top + lh) return i;
                top += lh + gap;
            }
            return -1;
        }

        View(Context c) {
            super(c);
            cur.setTypeface(Ui.BOLD);
            cur.setColor(0xFFFFFFFF);
            cur.setTextSize(Ui.dp(31));
            other.setTypeface(Ui.BOLD);
            other.setColor(0xFFFFFFFF);
            other.setTextSize(Ui.dp(31));
            msg.setTypeface(Ui.SEMI);
            msg.setColor(0x99FFFFFF);
            msg.setTextSize(Ui.dp(20));
        }

        void setClock(Clock c) { clock = c; }

        boolean hasLines() { return lines != null && !lines.isEmpty(); }

        /** Larger words, for when the lyrics have the whole page. */
        void setTextDp(int dp) {
            float s = Ui.dp(dp);
            if (cur.getTextSize() == s) return;
            cur.setTextSize(s);
            other.setTextSize(s);
            laidW = -1;
            jump = true;
            invalidate();
        }

        void setMessage(String m) {
            lines = null;
            synced = false;
            message = m;
            laidW = -1;
            jump = true;
            scroll = 0;
            userScroll = 0;
            dragging = false;
            userAt = 0;
            lastFrame = 0;
            empty = null;
            emptyMsg = null;
            emptyW = -1;
            invalidate();
        }

        void setLines(List<Line> l, boolean isSynced) {
            lines = l;
            synced = isSynced;
            message = l == null || l.isEmpty() ? "No lyrics found for this song" : "";
            laidW = -1;
            jump = true;
            scroll = 0;
            userScroll = 0;
            dragging = false;
            userAt = 0;
            lastFrame = 0;
            empty = null;
            emptyMsg = null;
            emptyW = -1;
            invalidate();
        }

        private void layout(int w) {
            layouts.clear();
            layoutsBig.clear();
            if (lines == null) return;
            for (Line l : lines) {
                layouts.add(new StaticLayout(l.text, other, w, Layout.Alignment.ALIGN_NORMAL, 1.0f, 0f, false));
            }
            laidW = w;
        }

        private int current(long pos) {
            if (!synced || lines == null) return -1;
            int idx = -1;
            for (int i = 0; i < lines.size(); i++) { if (lines.get(i).t <= pos + 250) idx = i; else break; }
            return idx;
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth() - getPaddingLeft() - getPaddingRight(), h = getHeight();
            if (w <= 0) return;
            if (lines == null || lines.isEmpty()) {
                if (empty == null || emptyW != w || (message != null && !message.equals(emptyMsg))) {
                    emptyMsg = message;
                    emptyW = w;
                    empty = new StaticLayout(message == null ? "" : message, msg, w, Layout.Alignment.ALIGN_NORMAL, 1.1f, 0f, false);
                }
                c.save(); c.translate(getPaddingLeft(), h * 0.4f - empty.getHeight() / 2f); empty.draw(c); c.restore();
                return;
            }
            if (laidW != w) layout(w);
            float gap = Ui.dp(22);
            long pos = clock == null ? 0 : clock.positionMs();
            int idx = current(pos);
            // where the current line should sit: a third of the way down
            float y = 0, target = 0;
            for (int i = 0; i < layouts.size(); i++) {
                if (i == Math.max(0, idx)) { target = y; break; }
                y += layouts.get(i).getHeight() + gap;
            }
            target -= h * 0.30f;
            if (jump) { scroll = target; jump = false; }
            boolean userHolds = dragging || SystemClock.uptimeMillis() - userAt < 3000;
            long nowF = SystemClock.uptimeMillis();
            float dt = lastFrame == 0 ? 0.016f : Math.min(0.1f, (nowF - lastFrame) / 1000f);
            lastFrame = nowF;
            // glide to the line being sung; same speed at any frame rate (was 0.12 / 0.85 per 33 ms frame)
            if (!userHolds) { userScroll *= (float) Math.pow(0.85, dt / 0.033); scroll += (target - scroll) * (1f - (float) Math.pow(0.88, dt / 0.033)); }
            float top = -(scroll + userScroll);
            y = top;
            for (int i = 0; i < layouts.size(); i++) {
                StaticLayout sl = layouts.get(i);
                float lh = sl.getHeight();
                if (y + lh > -lh && y < h + lh) {
                    float alpha;
                    if (!synced) alpha = 0.85f;
                    else if (i == idx) alpha = 1f;
                    else alpha = i < idx ? 0.28f : 0.38f;
                    // fade towards the top and bottom edges
                    float edge = Math.min(1f, Math.min((y + lh) / (h * 0.12f), (h - y) / (h * 0.18f)));
                    alpha *= Math.max(0f, edge);
                    boolean down = pressing && i == pressLine;
                    if (down) {                                      // soft rounded highlight behind the held line
                        pressBg.setColor(0x30FFFFFF);
                        float pl = getPaddingLeft() - Ui.dp(12), pr = getWidth() - getPaddingRight() + Ui.dp(12);
                        c.drawRoundRect(pl, y - Ui.dp(5), pr, y + lh + Ui.dp(5), Ui.dp(14), Ui.dp(14), pressBg);
                    }
                    c.save();
                    c.translate(getPaddingLeft(), y);
                    if (down) { c.scale(1.018f, 1.018f); }
                    sl.getPaint().setAlpha(Math.round(255 * alpha));
                    sl.draw(c);
                    sl.getPaint().setAlpha(255);
                    c.restore();
                }
                y += lh + gap;
            }
            if (isShown() && getWindowVisibility() == VISIBLE) {
                boolean moving = userHolds || Math.abs(target - scroll) > 0.6f || Math.abs(userScroll) > 0.6f;
                if (!isShown()) return;                          // a hidden page does not keep drawing
                if (moving) postInvalidateOnAnimation();          // glide with the panel, one frame per refresh
                else postInvalidateDelayed(100);                 // sitting on a line: just watch for the next one
            }
        }

        @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) invalidate(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (lines == null || lines.isEmpty()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = e.getY(); dragging = false;
                    boolean seekable = synced && clock != null && clock.seekable();
                    if (seekable && laidW != getWidth() - getPaddingLeft() - getPaddingRight()) layout(Math.max(1, getWidth() - getPaddingLeft() - getPaddingRight()));
                    pressing = seekable;
                    pressLine = seekable ? lineAt(e.getY()) : -1;
                    if (pressing) invalidate();
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = e.getY() - downY;
                    if (Math.abs(dy) > Ui.dp(8)) {
                        dragging = true;
                        if (pressing || pressLine >= 0) { pressing = false; pressLine = -1; invalidate(); }
                        userScroll -= dy; downY = e.getY(); userAt = SystemClock.uptimeMillis(); invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!dragging && synced && clock != null && clock.seekable()) {
                        // tapped a line: jump the song there
                        float y = -(scroll + userScroll), gap = Ui.dp(22);
                        for (int i = 0; i < layouts.size(); i++) {
                            float lh = layouts.get(i).getHeight();
                            if (e.getY() >= y && e.getY() <= y + lh) { clock.seekTo(lines.get(i).t); userScroll = 0; break; }
                            y += lh + gap;
                        }
                    }
                    dragging = false;
                    pressing = false;
                    pressLine = -1;
                    userAt = SystemClock.uptimeMillis();
                    invalidate();
                    return true;
            }
            return false;
        }
    }
}
