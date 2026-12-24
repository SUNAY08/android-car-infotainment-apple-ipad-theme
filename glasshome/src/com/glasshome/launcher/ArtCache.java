package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Album art fetched ahead of time for the songs coming up (and any song whose app sends no picture).
 * Order: the picture the app points to (icon URI) -> iTunes catalogue by title + artist.
 * Kept in memory and on disk, so a song only ever costs one download.
 */
final class ArtCache {
    private ArtCache() {}

    /** Low on memory: keep only the most recent covers. */
    static void trim(boolean hard) { if (hard) MEM.evictAll(); else MEM.trimToSize(MEM.maxSize() / 3); }

    static final int SIZE = 360;
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(
            (int) Math.min(14L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 10)) {      // ~1/10 of the app's heap at most
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static final Set<String> PENDING = new HashSet<>();
    /** Bumped by forget(): a worker that started before the forget must not refill the old cover. */
    private static final java.util.HashMap<String, Integer> GEN = new java.util.HashMap<>();
    /** key -> time it may be tried again (network trouble: 1 min; song not in iTunes: 1 hour). */
    private static final java.util.HashMap<String, Long> FAILED = new java.util.HashMap<>();
    /** The playing song never waits behind Up Next: it has its own lane. */
    private static final ExecutorService NOW = Executors.newSingleThreadExecutor(), LATER = Executors.newSingleThreadExecutor();
    /** iTunes refuses more than ~20 searches a minute, so Up Next lookups are spaced out (the playing song isn't). */
    private static final Object ITUNES = new Object();
    private static long lastItunes;
    private static final int NOT_FOUND = 1, TROUBLE = 2;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static File dir;

    static String key(String title, String artist) {
        String t = title == null ? "" : MusicUi.clean(title)[0];
        return (t + "|" + (artist == null ? "" : artist)).toLowerCase(Locale.ROOT).trim();
    }

    /** The picture if it is already in memory, else null (disk and network are read by want(), off the UI thread). */
    static Bitmap get(Context c, String key) { return MEM.get(key); }

    /** Refresh: forget this song's cover everywhere (memory, disk, "not found" notes) so it is fetched afresh. */
    static void forget(Context c, String key) {
        if (key == null) return;
        MEM.remove(key);
        synchronized (PENDING) {
            PENDING.remove(key);
            FAILED.remove(key);
            Integer g = GEN.get(key);
            GEN.put(key, g == null ? 1 : g + 1);
        }
        if (key.equals(hdKey)) { hdKey = null; hdBmp = null; }
        if (key.equals(hdWant)) hdWant = null;
        try { file(c, key).delete(); file(c, key + "#hd").delete(); } catch (Throwable ignored) {}
    }

    // ---- one large copy of the playing song's cover, for the full-page view (the others are small to save memory)

    private static final ExecutorService HD = Executors.newSingleThreadExecutor();
    private static String hdKey;
    private static Bitmap hdBmp;
    private static long hdAt;
    private static volatile String hdWant;

    /**
     * A large cover for this song: the one in memory, or null while it is fetched ({@code done} runs when it arrives).
     * catalogue = the small cover came from iTunes / Deezer too, so theirs is the same picture. Otherwise theirs is
     * only used when it looks the same as the app's: a different picture must not replace it.
     */
    static Bitmap large(Context c, final String key, final Uri icon, final String title, final String artist, final boolean catalogue,
                        final Bitmap small, final Runnable done) {
        final int smallSide = side(small);
        long now = System.currentTimeMillis();
        if (key.equals(hdKey) && (hdBmp != null || now - hdAt < 60_000L)) return hdBmp;
        hdKey = key;
        hdBmp = null;
        hdAt = now;
        hdWant = key;
        final Context app = c.getApplicationContext();
        HD.execute(new Runnable() {
            @Override public void run() {
                if (!key.equals(hdWant)) return;                 // skipped past already
                Bitmap b = null;
                try {
                    File f = file(app, key + "#hd");
                    if (f.exists()) b = BitmapFactory.decodeFile(f.getPath(), opts565());
                    if (b == null) {
                        if (icon != null) b = big(app, icon.toString().replaceAll("=w\\d+-h\\d+", "=w1000-h1000"));
                        if (b == null || side(b) < 600) {
                            String u = coverUrl(MusicUi.clean(title == null ? "" : title)[0], artist, Math.max(600, Math.min(1400, Ui.dp(480))));
                            Bitmap m = u == null ? null : big(app, u);
                            if (m != null && (catalogue || alike(small, m))) b = m;
                        }
                        if (b != null && key.equals(hdWant) && side(b) > smallSide) save(f, b);
                    }
                    if (!key.equals(hdWant)) return;
                    if (b != null && side(b) <= smallSide) b = null;     // no better than the one on screen
                } catch (Throwable t) {
                    android.util.Log.w("GlassHome", "large cover: " + t);
                }
                final Bitmap fb = b;
                UI.post(new Runnable() {
                    @Override public void run() {
                        if (!key.equals(hdKey) || fb == null) return;
                        android.util.Log.i("GlassHome", "large cover " + fb.getWidth() + "x" + fb.getHeight());
                        hdBmp = fb;
                        if (done != null) try { done.run(); } catch (Throwable ignored) {}
                    }
                });
            }
        });
        return null;
    }

    /** The same picture at another size? Compares the two at 8 x 8 (the middle square of each). */
    private static boolean alike(Bitmap a, Bitmap b) {
        int[] x = tiny(a), y = tiny(b);
        long d = 0;
        for (int i = 0; i < 64; i++) for (int s = 0; s <= 16; s += 8) d += Math.abs(((x[i] >> s) & 255) - ((y[i] >> s) & 255));
        android.util.Log.i("GlassHome", "large cover: difference " + d / 192);
        return d / 192 < 22;
    }

    private static int[] tiny(Bitmap b) {
        int s = side(b), px[] = new int[64];
        Bitmap sq = Bitmap.createBitmap(b, (b.getWidth() - s) / 2, (b.getHeight() - s) / 2, s, s);
        Bitmap m = sq;                                        // halve step by step: one big jump would skip most pixels
        while (m.getWidth() > 16) m = Bitmap.createScaledBitmap(m, m.getWidth() / 2, m.getWidth() / 2, true);
        Bitmap.createScaledBitmap(m, 8, 8, true).getPixels(px, 0, 8, 0, 0, 8, 8);
        return px;
    }

    private static int side(Bitmap b) { return Math.min(b.getWidth(), b.getHeight()); }

    /** A picture at up to ~1400 px, without cutting it square. null = couldn't be read. */
    private static Bitmap big(Context c, String url) {
        try {
            InputStream in;
            if (url.startsWith("http")) {
                HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                h.setRequestProperty("User-Agent", "GlassHome/1.0");
                in = h.getInputStream();
            } else in = c.getContentResolver().openInputStream(Uri.parse(url));
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            try {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) { all.write(buf, 0, n); if (all.size() > 6 * 1024 * 1024) return null; }
            } finally { in.close(); }
            byte[] d = all.toByteArray();
            BitmapFactory.Options o = opts565();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(d, 0, d.length, o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1400) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(d, 0, d.length, o);
        } catch (Throwable t) {
            return null;
        }
    }

    static void put(String key, Bitmap b) {
        if (key == null || b == null) return;
        synchronized (PENDING) { FAILED.remove(key); }
        if (MEM.get(key) == null) MEM.put(key, b);
    }

    /** The playing song: fetched straight away, iTunes allowed. */
    static void want(Context c, String key, Uri icon, String title, String artist, Runnable done) {
        want(c, key, icon, title, artist, done, true, true);
    }

    /**
     * Starts fetching in the background (once per song); {@code done} runs on the UI thread when a picture arrived.
     * urgent = the song playing now (own lane, no waiting); itunes = may search iTunes when the app gave no picture.
     */
    static void want(final Context c, final String key, final Uri icon, final String title, final String artist, final Runnable done,
                     final boolean urgent, final boolean itunes) {
        if (key == null || key.equals("|") || MEM.get(key) != null) return;
        final int gen;
        synchronized (PENDING) {
            long nowMs = System.currentTimeMillis();
            Long retryAt = FAILED.get(key);
            if (PENDING.contains(key) || (retryAt != null && nowMs < retryAt)) return;
            if (FAILED.size() > 240) {                              // keep the retry notes from growing forever
                java.util.Iterator<java.util.Map.Entry<String, Long>> it = FAILED.entrySet().iterator();
                while (it.hasNext()) if (it.next().getValue() < nowMs) it.remove();
                if (FAILED.size() > 500) FAILED.clear();
            }
            PENDING.add(key);
            Integer g = GEN.get(key);
            gen = g == null ? 0 : g;
        }
        final Context app = c.getApplicationContext();
        (urgent ? NOW : LATER).execute(new Runnable() {
            @Override public void run() {
                Bitmap b = null;
                int why = NOT_FOUND;
                try {
                    File f = file(app, key);
                    if (f.exists()) b = BitmapFactory.decodeFile(f.getPath(), opts565());
                    if (b == null && icon != null) {
                        try { b = fromUri(app, icon); } catch (Throwable t) { why = TROUBLE; }
                    }
                    if (b == null && itunes) {
                        why = NOT_FOUND;                            // catalogue says "not here" => hold off longer
                        if (!urgent) spaceOut();
                        try { b = fromItunes(title, artist); } catch (Throwable t) { why = TROUBLE; }
                    }
                    if (b != null) {
                        boolean fresh;
                        synchronized (PENDING) { Integer g = GEN.get(key); fresh = (g == null ? 0 : g) == gen; }
                        if (fresh && !f.exists()) save(f, b);
                        synchronized (PENDING) { Integer g = GEN.get(key); if ((g == null ? 0 : g) != gen) f.delete(); }
                    }
                } catch (Throwable t) {
                    why = TROUBLE;                                  // no network / iTunes said "too many": try again soon
                }
                final Bitmap fb = b;
                final int fwhy = why;
                final long retry = System.currentTimeMillis() + (fwhy == TROUBLE ? 60_000L : itunes ? 3_600_000L : 120_000L);
                UI.post(new Runnable() {
                    @Override public void run() {
                        synchronized (PENDING) {
                            Integer g = GEN.get(key);
                            if ((g == null ? 0 : g) != gen) return;   // forgotten while this was in flight
                            PENDING.remove(key);
                            if (fb == null) FAILED.put(key, retry); else FAILED.remove(key);
                            if (fb != null && MEM.get(key) == null) MEM.put(key, fb);
                        }
                        if (fb != null && done != null) done.run();
                    }
                });
            }
        });
    }

    private static BitmapFactory.Options opts565() {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;      // half the memory; covers have no transparency
        return o;
    }

    private static void spaceOut() throws InterruptedException {
        synchronized (ITUNES) {
            long wait = lastItunes + 3500 - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            lastItunes = System.currentTimeMillis();
        }
    }

    private static File file(Context c, String key) {
        if (dir == null) { dir = new File(c.getCacheDir(), "art"); dir.mkdirs(); }
        int h2 = 1;
        for (int i = 0; i < key.length(); i++) h2 = h2 * 33 + key.charAt(i);
        return new File(dir, Integer.toHexString(key.hashCode()) + "_" + Integer.toHexString(h2) + ".jpg");
    }

    private static void save(File f, Bitmap b) {
        try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 88, o); } catch (Exception ignored) {}
    }

    private static Bitmap scaled(Bitmap raw) {
        if (raw == null) return null;
        int s = Math.min(raw.getWidth(), raw.getHeight());
        Bitmap sq = Bitmap.createBitmap(raw, (raw.getWidth() - s) / 2, (raw.getHeight() - s) / 2, s, s);   // centre square, like iOS
        Bitmap out = s == SIZE ? sq : Bitmap.createScaledBitmap(sq, SIZE, SIZE, true);
        if (sq != raw && sq != out) sq.recycle();
        if (raw != out) raw.recycle();
        return out;
    }

    private static Bitmap decode(InputStream in) throws Exception {
        try { return scaled(BitmapFactory.decodeStream(in, null, opts565())); } finally { in.close(); }
    }

    private static Bitmap fromUri(Context c, Uri u) throws Exception {
        String s = u.getScheme() == null ? "" : u.getScheme();
        if (s.startsWith("http")) {
            HttpURLConnection h = (HttpURLConnection) new URL(u.toString()).openConnection();
            h.setConnectTimeout(8000);
            h.setReadTimeout(8000);
            h.setRequestProperty("User-Agent", "GlassHome/1.0");
            return decode(h.getInputStream());           // network error -> TROUBLE (not "no such song")
        }
        try {
            return decode(c.getContentResolver().openInputStream(u));
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap fromItunes(String title, String artist) throws Exception {
        String u = coverUrl(MusicUi.clean(title == null ? "" : title)[0], artist, 400);
        if (u == null) return null;
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(8000);
        h.setReadTimeout(8000);
        return decode(h.getInputStream());
    }

    /** Where the catalogues keep this song's cover (iTunes at px x px, else Deezer's largest), or null. */
    private static String coverUrl(String t, String artist, int px) throws Exception {
        if (t.trim().isEmpty()) return null;
        String[] terms = {t + " " + (artist == null ? "" : artist), t};
        for (String country : new String[]{"&country=IN", ""}) {            // the Indian store first: Hindi songs
            for (String term : terms) {
                JSONObject o = new JSONObject(get("https://itunes.apple.com/search?entity=song&limit=8" + country + "&term=" + Uri.encode(term.trim())));
                JSONArray r = o.optJSONArray("results");
                if (r == null || r.length() == 0) continue;
                String a = null;
                for (int i = 0; i < r.length(); i++) {
                    JSONObject song = r.getJSONObject(i);
                    if (!matches(t, artist, song.optString("trackName", ""), song.optString("artistName", ""))) continue;
                    a = song.optString("artworkUrl100", null);
                    if (a != null && a.length() > 0) break;
                    a = null;
                }
                if (a == null) continue;
                return a.replace("100x100bb", px + "x" + px + "bb");
            }
        }
        String[] dz = deezerStrict(t, artist);                                 // not on iTunes: Deezer
        return dz != null && dz[0] != null && !dz[0].isEmpty() ? dz[0] : null;
    }

    /**
     * Deezer's public search (no key): a second catalogue when iTunes has no match (it carries a lot of Indian
     * music). Returns {coverUrl, durationMs} or null. Throws when the service can't be reached.
     */
    static String[] deezerStrict(String title, String artist) throws Exception {
        String t = title == null ? "" : title.trim(), a = artist == null ? "" : artist.trim();
        if (t.isEmpty()) return null;
        String[] qs = a.isEmpty() ? new String[]{t} : new String[]{"track:\"" + t + "\" artist:\"" + a + "\"", t + " " + a, t};
        for (String q : qs) {
            JSONObject o = new JSONObject(get("https://api.deezer.com/search?limit=5&q=" + Uri.encode(q)));
            JSONArray r = o.optJSONArray("data");
            if (r == null || r.length() == 0) continue;
            for (int i = 0; i < r.length(); i++) {
                JSONObject s = r.getJSONObject(i);
                JSONObject who = s.optJSONObject("artist");
                if (!matches(t, a, s.optString("title", ""), who == null ? "" : who.optString("name", ""))) continue;
                JSONObject al = s.optJSONObject("album");
                String cover = al == null ? null : al.optString("cover_xl", al.optString("cover_big", null));
                return new String[]{cover, String.valueOf(s.optLong("duration", 0) * 1000L)};
            }
        }
        return null;
    }

    /** Same, for callers that can't handle an exception (null when unreachable). */
    static String[] deezer(String title, String artist) {
        try { return deezerStrict(title, artist); } catch (Exception ignored) { return null; }
    }


    /**
     * A catalogue row is this song when the cleaned title matches, and a real singer (not a channel
     * name) shares a word with the catalogue artist. Anything else is left blank instead of a wrong cover.
     */
    static boolean matches(String wantedTitle, String wantedArtist, String gotTitle, String gotArtist) {
        String want = bare(MusicUi.clean(wantedTitle)[0]);
        String got = bare(gotTitle);
        if (got.length() < 2 || want.length() < 2) return false;
        // catalogues dress titles up: 'Tum Hi Ho (From "Aashiqui 2")', 'Kesariya - Brahmastra', 'X (feat. Y)'.
        // Compared bare, and the shorter may sit at the start of the longer.
        String shortT = want.length() <= got.length() ? want : got, longT = shortT == want ? got : want;
        boolean titleOk = want.equals(got) || (shortT.length() >= 4 && (longT.startsWith(shortT + " ") || longT.contains(" " + shortT + " ")
                || longT.endsWith(" " + shortT)));
        if (!titleOk) return false;
        String artist = wantedArtist == null ? "" : wantedArtist.trim();
        if (artist.isEmpty() || Lyrics.isLabel(artist)) return true;
        String have = bare(gotArtist);
        for (String w : bare(artist).split(" ")) {
            if (w.length() >= 4 && have.contains(w)) return true;
        }
        return false;
    }

    /** Lower case, no bracketed extras ("(From ...)", "[...]"), no " - Film", no "feat. ...", only letters and digits. */
    private static String bare(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(Locale.ROOT)
                .replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ")
                .replaceAll("\\s[-\u2013\u2014]\\s.*$", " ")            // "Kesariya - Brahmastra"
                .replaceAll("\\b(feat|ft|featuring)\\b.*$", " ")
                .replaceAll("[^\\p{L}\\p{Nd}]+", " ")
                .trim();
        return t.replaceAll("(\\p{L})\\1+", "$1")                     // Hindi spellings vary: "Raataan" = "Raatan"
                .replaceAll("\\s+", " ");
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }
}
