package com.glasshome.launcher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bluetooth music helpers:
 *  - play / pause / next / previous sent straight to the phone as AVRCP button presses (what the unit's own app does);
 *  - cover art and song length looked up from the public iTunes catalogue, since Bluetooth on this unit sends neither.
 */
final class BtMusic {
    private static final String TAG = "GlassHome";
    static final int PLAY = 0x44, PAUSE = 0x46, NEXT = 0x4B, PREV = 0x4C;

    private Object avrcp;   // android.bluetooth.BluetoothAvrcpController (hidden class), via reflection
    private boolean stopped;
    private Object sink;    // android.bluetooth.BluetoothA2dpSink (hidden class): the phone's sound coming in

    void start(Context c) {
        stopped = false;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null) return;
            a.getProfileProxy(c.getApplicationContext(), new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int profile, BluetoothProfile proxy) { if (stopped) release(profile, proxy); else avrcp = proxy; }
                @Override public void onServiceDisconnected(int profile) { avrcp = null; }
            }, 12 /* AVRCP_CONTROLLER */);
            a.getProfileProxy(c.getApplicationContext(), new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int profile, BluetoothProfile proxy) { if (stopped) release(profile, proxy); else sink = proxy; }
                @Override public void onServiceDisconnected(int profile) { sink = null; }
            }, 11 /* A2DP_SINK */);
        } catch (Exception e) {
            Log.w(TAG, "avrcp proxy", e);
        }
    }

    /** The screen is gone: let go of the Bluetooth service, or every rebuilt screen would keep two more links open. */
    void stop() {
        stopped = true;
        try { look.shutdownNow(); } catch (Throwable ignored) {}
        release(12, avrcp);
        release(11, sink);
        avrcp = null;
        sink = null;
    }

    private static void release(int profile, Object proxy) {
        try { if (proxy != null) BluetoothAdapter.getDefaultAdapter().closeProfileProxy(profile, (BluetoothProfile) proxy); } catch (Throwable ignored) {}
    }

    private static BluetoothDevice phone(Object proxy) {
        List<BluetoothDevice> devs = ((BluetoothProfile) proxy).getConnectedDevices();
        return devs == null || devs.isEmpty() ? null : devs.get(0);
    }

    /** Is the phone sending sound right now? False too when this unit can't say. */
    boolean streaming() {
        Object p = sink;
        if (p == null) return false;
        try {
            BluetoothDevice d = phone(p);
            return d != null && Boolean.TRUE.equals(p.getClass().getMethod("isA2dpPlaying", BluetoothDevice.class).invoke(p, d));
        } catch (Throwable t) {
            return false;
        }
    }

    /** The song Android's Bluetooth remembers from the phone, as {title, artist}; null when it has none. */
    String[] song() {
        Object p = avrcp;
        if (p == null) return null;
        try {
            BluetoothDevice d = phone(p);
            if (d == null) return null;
            Object o = p.getClass().getMethod("getMetadata", BluetoothDevice.class).invoke(p, d);
            if (!(o instanceof android.media.MediaMetadata)) return null;
            android.media.MediaMetadata m = (android.media.MediaMetadata) o;
            String t = m.getString(android.media.MediaMetadata.METADATA_KEY_TITLE), a = m.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            return t == null || t.trim().isEmpty() ? null : new String[]{t.trim(), a == null ? "" : a.trim()};
        } catch (Throwable t) {
            return null;
        }
    }

    /** Presses and releases one AVRCP button on the connected phone. Returns false if that wasn't possible. */
    boolean press(int key) {
        Object p = avrcp;
        if (p == null) return false;
        try {
            BluetoothDevice d = phone(p);
            if (d == null) return false;
            java.lang.reflect.Method m = p.getClass().getMethod("sendPassThroughCmd", BluetoothDevice.class, int.class, int.class);
            m.invoke(p, d, key, 0);   // pressed
            m.invoke(p, d, key, 1);   // released
            return true;
        } catch (Exception e) {
            Log.w(TAG, "avrcp press", e);
            return false;
        }
    }

    // ---------------------------------------------------------------- cover art + length from iTunes

    interface ArtListener { void onArt(String forTitle, Bitmap art, long durationMs); }

    /** One lookup worker per Bluetooth helper: stop() cancels it so a rebuilt screen never waits behind an old search. */
    private final ExecutorService look = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** The song and search term wanted now. Read by the worker, so songs skipped past are not looked up at all. */
    private volatile String lastQuery, lastTitle;
    private volatile long retryAt;

    void lookup(final String title, final String term, final String fallbackTerm, final int size, final ArtListener l) {
        if (stopped || term == null || term.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (term.equals(lastQuery) && title != null && title.equals(lastTitle) && now < retryAt) return;
        lastQuery = term;
        lastTitle = title == null ? "" : title;
        retryAt = now + 60_000L;                             // no internet: again after a minute
        try {
            look.execute(new Runnable() {
            @Override public void run() {
                if (stopped || !term.equals(lastQuery) || title == null || !title.equals(lastTitle)) return;   // skipped past already
                Bitmap art = null;
                long dur = 0;
                boolean trouble = false;
                try {
                    JSONObject song = null;
                    for (String country : new String[]{"&country=IN", ""}) {          // the Indian store first
                        for (String q : new String[]{term, fallbackTerm}) {
                            if (q == null || q.trim().isEmpty()) continue;
                            JSONObject o = new JSONObject(get("https://itunes.apple.com/search?entity=song&limit=8" + country + "&term=" + Uri.encode(q.trim())));
                            JSONArray r = o.optJSONArray("results");
                            if (r == null) continue;
                            for (int i = 0; i < r.length(); i++) {
                                JSONObject row = r.getJSONObject(i);
                                if (ArtCache.matches(title, "", row.optString("trackName", ""), row.optString("artistName", ""))) {
                                    song = row;
                                    break;
                                }
                            }
                            if (song != null) break;
                        }
                        if (song != null) break;
                    }
                    if (song != null) {
                        dur = song.optLong("trackTimeMillis", 0);
                        String a = song.optString("artworkUrl100", null);
                        if (a != null) {
                            a = a.replace("100x100bb", "600x600bb");
                            HttpURLConnection c = (HttpURLConnection) new URL(a).openConnection();
                            c.setConnectTimeout(8000);
                            c.setReadTimeout(8000);
                            InputStream in = c.getInputStream();
                            Bitmap raw = BitmapFactory.decodeStream(in);
                            in.close();
                            if (raw != null) art = Bitmap.createScaledBitmap(raw, size, size, true);
                        }
                    }
                } catch (Exception e) {
                    trouble = true;
                    Log.w(TAG, "itunes lookup: " + e);
                }
                if (stopped || !term.equals(lastQuery) || title == null || !title.equals(lastTitle)) return;
                if (dur == 0 || art == null) {                                    // not on iTunes: Deezer
                    try {
                        String[] dz = ArtCache.deezerStrict(fallbackTerm != null ? fallbackTerm : title, term.replace(fallbackTerm == null ? "" : fallbackTerm, "").trim());
                        if (dz != null) {
                            if (dur == 0) try { dur = Long.parseLong(dz[1]); } catch (Exception ignored) {}
                            if (art == null && dz[0] != null && !dz[0].isEmpty()) try {
                                HttpURLConnection c = (HttpURLConnection) new URL(dz[0]).openConnection();
                                c.setConnectTimeout(8000);
                                c.setReadTimeout(8000);
                                InputStream in = c.getInputStream();
                                Bitmap raw = BitmapFactory.decodeStream(in);
                                in.close();
                                if (raw != null) art = Bitmap.createScaledBitmap(raw, size, size, true);
                            } catch (Exception ignored) {}
                        }
                    } catch (Exception e) {
                        trouble = true;
                        Log.w(TAG, "deezer lookup: " + e);
                    }
                }
                if (stopped || !term.equals(lastQuery) || title == null || !title.equals(lastTitle)) return;
                // Found, network trouble, or the catalogues answered that they don't have it: hold off retries.
                long hold = trouble ? 60_000L : (dur > 0 && art != null) ? 3_600_000L : (dur > 0 || art != null) ? 5 * 60_000L : 3_600_000L;
                retryAt = System.currentTimeMillis() + hold;
                final Bitmap fa = art;
                final long fd = dur;
                final String ft = title;
                ui.post(new Runnable() { @Override public void run() {
                    if (stopped || !term.equals(lastQuery) || lastTitle == null || !lastTitle.equals(ft)) return;
                    l.onArt(ft, fa, fd);
                } });
            }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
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
