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
            @SuppressWarnings("unchecked")
            List<BluetoothDevice> devs = (List<BluetoothDevice>) p.getClass().getMethod("getConnectedDevices").invoke(p);
            if (devs == null || devs.isEmpty()) return false;
            java.lang.reflect.Method m = p.getClass().getMethod("sendPassThroughCmd", BluetoothDevice.class, int.class, int.class);
            m.invoke(p, devs.get(0), key, 0);   // pressed
            m.invoke(p, devs.get(0), key, 1);   // released
            return true;
        } catch (Exception e) {
            Log.w(TAG, "avrcp press", e);
            return false;
        }
    }

    // ---------------------------------------------------------------- cover art + length from iTunes

    interface ArtListener { void onArt(String forTitle, Bitmap art, long durationMs); }

    private static final java.util.concurrent.ExecutorService LOOK = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** The song wanted now. Read by the worker, so songs skipped past are not looked up at all. */
    private volatile String lastQuery;
    private volatile long retryAt;

    void lookup(final String title, final String term, final String fallbackTerm, final int size, final ArtListener l) {
        if (term == null || term.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (term.equals(lastQuery) && now < retryAt) return;
        lastQuery = term;
        retryAt = now + 60_000L;                             // no internet: again after a minute
        LOOK.execute(new Runnable() {
            @Override public void run() {
                if (!term.equals(lastQuery)) return;           // skipped past already: don't keep the new song waiting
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
                if (dur == 0 || art == null) {                                    // not on iTunes: Deezer
                    String[] dz = ArtCache.deezer(fallbackTerm != null ? fallbackTerm : title, term.replace(fallbackTerm == null ? "" : fallbackTerm, "").trim());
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
                }
                // found, or the catalogues answered that they don't have it: no need to ask again soon
                if ((dur > 0 || !trouble) && term.equals(lastQuery)) retryAt = System.currentTimeMillis() + 3_600_000L;
                final Bitmap fa = art;
                final long fd = dur;
                ui.post(new Runnable() { @Override public void run() { l.onArt(title, fa, fd); } });
            }
        });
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
