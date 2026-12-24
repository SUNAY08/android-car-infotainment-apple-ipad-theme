package com.glasshome.launcher;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Talks to the unit's own Bluetooth phone system:
 *  - places / answers / ends calls through the unit's command service (com.tw.service.xt), the same one its apps use;
 *  - watches call state from the standard Bluetooth hands-free broadcasts;
 *  - keeps a small list of recent calls.
 */
final class Tw {
    private static final String TAG = "GlassHome";
    private static final String CMD = "com.tw.service.xt.aidl.ITWCommandAidl";
    private static final String CB = "com.tw.service.xt.aidl.ITWCommandCallbackAidl";
    private static final int T_REGISTER_CB = 1, T_UNREGISTER_CB = 2, T_CALL = 19, T_ACCEPT = 20, T_HANGUP = 21,
            T_GET_PHONE = 26, T_GET_CONNECTED = 28;
    static final String ACTION_CALL_CHANGED = "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED";
    static final String ACTION_HF_STATE = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";
    /** BluetoothHeadsetClientCall states. */
    static final int ACTIVE = 0, HELD = 1, DIALING = 2, ALERTING = 3, INCOMING = 4, WAITING = 5, TERMINATED = 7;

    interface Listener {
        void onCall(int state, String number, boolean outgoing);
        void onPhoneConnected(boolean connected);
        void onVolume(int value);
        /** The unit's own call info: who is calling (name from the phone book, if any). */
        void onCallName(String number, String name);
        /** Reverse camera on / off, from the unit itself. */
        void onReverse(boolean on);
        /** The answer to askSong(): what the unit's Bluetooth app has as the phone's song ("" = the phone sent no name). */
        void onBtSong(String title, String artist);
    }

    private final Context ctx;
    private final Listener listener;
    private IBinder service;
    private long linkedAt;
    private volatile boolean stopped;
    private final SharedPreferences prefs;

    Tw(Context c, Listener l) {
        ctx = c.getApplicationContext();
        listener = l;
        prefs = ctx.getSharedPreferences("calls", Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- command service

    private final Binder callback = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code == INTERFACE_TRANSACTION) { reply.writeString(CB); return true; }
            try {
                data.enforceInterface(CB);
                if (code == 4) {                       // onBtCallStatus(int, String number, String name)
                    int st = data.readInt();
                    String num = data.readString(), name = data.readString();
                    Log.i(TAG, "tw call status " + st + " " + num + " " + name);
                    final String n1 = num, n2 = name;
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() { if (!stopped) listener.onCallName(n1, n2); }
                    });
                } else if (code == 1) {                // onSystemVolume(int)
                    final int vol = data.readInt();
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() { if (!stopped) listener.onVolume(vol); }
                    });
                } else if (code == 6) {                // onReverseStatus(int)
                    final int r = data.readInt();
                    Log.i(TAG, "tw reverse " + r);
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() { if (!stopped) listener.onReverse(r != 0); }
                    });
                } else if (code == 8) {                // onExtendedInterface(Bundle)
                    final android.os.Bundle b = data.readInt() == 0 ? null : android.os.Bundle.CREATOR.createFromParcel(data);
                    if (b != null && "btinfo".equals(b.getString("action"))) {
                        final String t = b.getString("songName"), ar = b.getString("artistName");
                        Log.i(TAG, "tw bt song: " + t + " | " + ar + " | link " + b.getInt("connectstate", -1));
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                            @Override public void run() { if (!stopped) listener.onBtSong(t == null ? "" : t.trim(), ar == null ? "" : ar.trim()); }
                        });
                    }
                } else if (code == 5) {                // onBtConnectedStatus(int)
                    final int on = data.readInt();
                    Log.i(TAG, "tw bt connected " + on);
                    if (on == 0) new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() { if (!stopped) listener.onPhoneConnected(false); }
                    });
                }
                if (reply != null) reply.writeNoException();
            } catch (Exception e) {
                Log.w(TAG, "callback", e);
            }
            return true;
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            if (stopped) return;
            service = b;
            linkedAt = android.os.SystemClock.elapsedRealtime();
            transact(T_REGISTER_CB, null, null, callback);
            transact(T_GET_CONNECTED, null, null, null);
            transact(46, null, null, null);            // getVolume -> onSystemVolume
            transact(52, null, null, null);            // getReverseStatus -> onReverseStatus
        }
        @Override public void onServiceDisconnected(ComponentName n) { service = null; linkedAt = 0; }
    };

    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (stopped) return;
            if (ACTION_CALL_CHANGED.equals(i.getAction())) {
                Parcelable call = i.getParcelableExtra("android.bluetooth.headsetclient.extra.CALL");
                if (call == null) return;
                int st = intOf(call, "getState", -1), id = intOf(call, "getId", 0);
                String num = strOf(call, "getNumber");
                boolean out = boolOf(call, "isOutgoing");
                lastCall = st == TERMINATED ? null : call;
                lastCallState = st == TERMINATED ? -1 : st;
                record(id, st, num, out);
                listener.onCall(st, num, out);
            } else if (ACTION_HF_STATE.equals(i.getAction())) {
                listener.onPhoneConnected(i.getIntExtra("android.bluetooth.profile.extra.STATE", 0) == 2);
            }
        }
    };

    void start() {
        stopped = false;
        try {
            Intent i = new Intent("com.tw.service.xt.CommandService.Bind");
            i.setPackage("com.tw.service.xt");
            ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
        } catch (Exception e) {
            Log.w(TAG, "bind", e);
        }
        IntentFilter f = new IntentFilter(ACTION_CALL_CHANGED);
        f.addAction(ACTION_HF_STATE);
        ctx.registerReceiver(rx, f);
        openHfp();
    }

    void stop() {
        stopped = true;
        try { transact(T_UNREGISTER_CB, null, null, callback); } catch (Exception ignored) {}
        try { ctx.unbindService(conn); } catch (Exception ignored) {}
        try { ctx.unregisterReceiver(rx); } catch (Exception ignored) {}
        try { if (hfpProxy != null) BluetoothAdapter.getDefaultAdapter().closeProfileProxy(16, hfpProxy); } catch (Throwable ignored) {}
        hfpProxy = null;
        service = null;
        linkedAt = 0;
        hfpAskedAt = -60_000;
    }

    /** Hands-free profile (phone calls) connected to a phone? 16 = BluetoothProfile.HEADSET_CLIENT. */
    static boolean phoneConnected() {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            return a != null && a.isEnabled() && a.getProfileConnectionState(16) == 2;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean transact(int code, String s, Integer n, IBinder b) {
        IBinder sv = service;
        if (sv == null) return false;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CMD);
            if (s != null) d.writeString(s);
            if (n != null) d.writeInt(n);
            if (b != null) d.writeStrongBinder(b);
            sv.transact(code, d, r, 0);
            r.readException();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "transact " + code, e);
            return false;
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    /** Dials a number. Uses the unit's command service, or the unit's phone app as a fallback. */
    void call(String number) {
        number = number.replaceAll("[^0-9+*#]", "");
        if (number.isEmpty()) return;
        if (transact(T_CALL, number, null, null)) return;
        try {
            Intent i = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number)));
            i.setClassName("com.tw.bt", "com.tw.bt.ATBluetoothActivity");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "call fallback", e);
        }
    }

    /** Bluetooth music through the unit's own player: 23 play, 24 previous, 25 next. */
    boolean btPlay() { return transact(23, null, null, null); }
    boolean btPrev() { return transact(24, null, null, null); }
    boolean btNext() { return transact(25, null, null, null); }

    /** Asks the unit's Bluetooth app, which always runs, for the song it last heard from the phone. Answer: onBtSong. */
    boolean askSong() {
        IBinder sv = service;
        // The unit's service answers from two threads at once and can fall over when it is asked while it is still busy
        // with our start (volume, camera, phone): leave it alone for the first seconds.
        if (sv == null || android.os.SystemClock.elapsedRealtime() - linkedAt < 8000) return false;
        android.os.Bundle b = new android.os.Bundle();
        b.putString("project", "bt");
        b.putString("type", "btinfo");
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CMD);
            d.writeInt(1);
            b.writeToParcel(d, 0);
            sv.transact(67, d, r, 0);                  // extendedInterface(Bundle)
            r.readException();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "ask song", e);
            return false;
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    /** The unit's own volume (it overrides Android's music volume). */
    boolean setVolume(int v) { return transact(45, null, v, null); }
    void requestVolume() { transact(46, null, null, null); }

    /**
     * Answer / end go straight to Android's Bluetooth hands-free profile first. The unit's command service only
     * passes them on to its Bluetooth app, and that link breaks for good when the service restarts (the unit then
     * logs DeadObjectException and the buttons do nothing) - the hands-free profile always works.
     */
    void answer() {
        if (hfp("acceptCall", true)) return;
        transact(T_ACCEPT, null, null, null);
    }

    void hangUp() {
        boolean ringing = lastCallState == INCOMING || lastCallState == WAITING;
        if (hfp(ringing ? "rejectCall" : "terminateCall", false)) return;
        transact(T_HANGUP, null, null, null);
    }

    private android.bluetooth.BluetoothProfile hfpProxy;
    private Parcelable lastCall;
    private int lastCallState = -1;

    private long hfpAskedAt = -60_000;

    private void openHfp() {
        if (stopped) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - hfpAskedAt < 30_000) return;                // one request at a time: each one would add a listener
        hfpAskedAt = now;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null) return;
            a.getProfileProxy(ctx, new android.bluetooth.BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int p, android.bluetooth.BluetoothProfile proxy) {
                    if (stopped) { try { BluetoothAdapter.getDefaultAdapter().closeProfileProxy(p, proxy); } catch (Throwable ignored) {} return; }
                    hfpProxy = proxy;
                }
                @Override public void onServiceDisconnected(int p) { hfpProxy = null; }
            }, 16);                                               // BluetoothProfile.HEADSET_CLIENT
        } catch (Throwable t) {
            hfpAskedAt = -60_000;
            Log.w(TAG, "hfp proxy", t);
        }
    }

    /**
     * Is there still a call on the phone? Asked of Android's hands-free profile: TRUE / FALSE, or null when it can't
     * tell (profile not ready). Used to take the call banner away when "call ended" never came.
     */
    Boolean callStillThere() {
        android.bluetooth.BluetoothProfile p = hfpProxy;
        if (p == null) { openHfp(); return null; }
        try {
            java.util.List<android.bluetooth.BluetoothDevice> devs = p.getConnectedDevices();
            // no hands-free phone here: some units run calls through their own Bluetooth module, so this proves nothing
            if (devs == null || devs.isEmpty()) return null;
            java.lang.reflect.Method m = p.getClass().getMethod("getCurrentCalls", android.bluetooth.BluetoothDevice.class);
            for (android.bluetooth.BluetoothDevice d : devs) {
                Object calls = m.invoke(p, d);
                if (calls instanceof java.util.Collection) {
                    for (Object call : (java.util.Collection<?>) calls) if (intOf(call, "getState", TERMINATED) != TERMINATED) return true;
                } else if (calls == null) return null;
            }
            return false;
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean hfp(String what, boolean accept) {
        android.bluetooth.BluetoothProfile p = hfpProxy;
        if (p == null) { openHfp(); Log.w(TAG, "hfp " + what + ": profile not ready"); return false; }
        try {
            android.bluetooth.BluetoothDevice d = null;
            if (lastCall != null) try { d = (android.bluetooth.BluetoothDevice) lastCall.getClass().getMethod("getDevice").invoke(lastCall); } catch (Throwable ignored) {}
            if (d == null) { java.util.List<android.bluetooth.BluetoothDevice> l = p.getConnectedDevices(); if (!l.isEmpty()) d = l.get(0); }
            if (d == null) { Log.w(TAG, "hfp " + what + ": no phone"); return false; }
            Object ok;
            Class<?> c = p.getClass();
            if (accept) ok = c.getMethod("acceptCall", android.bluetooth.BluetoothDevice.class, int.class).invoke(p, d, 0);
            else if ("rejectCall".equals(what)) ok = c.getMethod("rejectCall", android.bluetooth.BluetoothDevice.class).invoke(p, d);
            else {
                java.lang.reflect.Method m = null;
                for (java.lang.reflect.Method x : c.getMethods()) if (x.getName().equals("terminateCall")) m = x;
                if (m == null) return false;
                ok = m.getParameterTypes().length == 2 ? m.invoke(p, d, lastCall) : m.invoke(p, d, 0);
            }
            Log.i(TAG, "hfp " + what + " -> " + ok);
            return Boolean.TRUE.equals(ok);
        } catch (Throwable t) {
            Log.w(TAG, "hfp " + what, t);
            return false;
        }
    }

    // ---------------------------------------------------------------- recent calls (kept by Glass Home)

    static final int OUT = 1, IN = 2, MISSED = 3;

    private int lastId = -1;
    private boolean lastAnswered;

    private void record(int id, int st, String num, boolean out) {
        if (num == null || num.isEmpty()) return;
        try {
            JSONArray a = new JSONArray(prefs.getString("list", "[]"));
            if (id != lastId && st != TERMINATED && sameCall(a, num)) lastId = id;   // the phone re-announced the same call
            if (id != lastId && st != TERMINATED) {
                lastId = id;
                lastAnswered = false;
                JSONObject o = new JSONObject();
                o.put("n", num);
                o.put("t", System.currentTimeMillis());
                o.put("k", out ? OUT : IN);
                JSONArray b = new JSONArray();
                b.put(o);
                for (int k = 0; k < a.length() && k < 99; k++) b.put(a.get(k));
                a = b;
            }
            if (st == ACTIVE) lastAnswered = true;
            if (st == TERMINATED && id == lastId && a.length() > 0) {
                JSONObject o = a.getJSONObject(0);
                if (o.getInt("k") == IN && !lastAnswered) o.put("k", MISSED);
                lastId = -1;
            }
            prefs.edit().putString("list", a.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "record", e);
        }
    }

    /** The newest entry is this number and is under two minutes old: it's the same call, not a new one. */
    private static boolean sameCall(JSONArray a, String num) {
        try {
            if (a.length() == 0) return false;
            JSONObject o = a.getJSONObject(0);
            return num.equals(o.getString("n")) && System.currentTimeMillis() - o.getLong("t") < 120_000L;
        } catch (Exception e) {
            return false;
        }
    }

    /** Recents without the duplicates older versions saved. */
    JSONArray recents() {
        JSONArray a = rawRecents(), out = new JSONArray();
        try {
            JSONObject prev = null;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (prev != null && prev.getString("n").equals(o.getString("n")) && prev.getLong("t") - o.getLong("t") < 120_000L) continue;
                out.put(o);
                prev = o;
            }
        } catch (Exception e) {
            return a;
        }
        return out;
    }

    private JSONArray rawRecents() {
        try { return new JSONArray(prefs.getString("list", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    // ---------------------------------------------------------------- reflection on the hidden call object

    private static Object invoke(Object o, String m) {
        try { return o.getClass().getMethod(m).invoke(o); } catch (Exception e) { return null; }
    }
    private static int intOf(Object o, String m, int def) { Object v = invoke(o, m); return v instanceof Integer ? (Integer) v : def; }
    private static String strOf(Object o, String m) { Object v = invoke(o, m); return v == null ? null : v.toString(); }
    private static boolean boolOf(Object o, String m) { Object v = invoke(o, m); return v instanceof Boolean && (Boolean) v; }
}
