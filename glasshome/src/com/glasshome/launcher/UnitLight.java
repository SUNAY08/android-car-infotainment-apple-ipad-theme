package com.glasshome.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

/**
 * The head unit's own screen brightness control (Topway / TW command service).
 *
 * On several units (TS7/TS9/TS10/TS18/T5Q and related models) the panel backlight is driven by the MCU and
 * NOT by Android's SCREEN_BRIGHTNESS setting. The unit's own brightness keys/apps ask the system service
 * com.tw.service.xt through com.tw.service.xt.aidl.ITWCommandAidl.lightValue(int), which writes the MCU
 * brightness (0..10). The service also reports the current MCU brightness to registered callbacks
 * ("light_recieve" bundles), so the slider can follow the physical brightness knob too.
 *
 * This class only talks to that service. If it is not installed / does not answer, NightDim keeps using
 * Android's standard Settings.System.SCREEN_BRIGHTNESS path.
 */
final class UnitLight {
    private static final String TAG = "GlassHome";
    private static final String PKG = "com.tw.service.xt";
    private static final String ACTION = "com.tw.service.xt.CommandService.Bind";
    private static final String CMD = "com.tw.service.xt.aidl.ITWCommandAidl";
    private static final String CB = "com.tw.service.xt.aidl.ITWCommandCallbackAidl";
    private static final int T_REGISTER_CB = 1, T_UNREGISTER_CB = 2, T_LIGHT_VALUE = 63, T_EXTENDED = 67;
    private static final int T_LIGHT_UP = 59, T_LIGHT_DOWN = 60, T_LIGHT_MAX = 61, T_LIGHT_MIN = 62;

    interface Callback {
        /** Current hardware brightness from the unit: value in 0..max (max 10 = MCU backlight steps). */
        void onUnitLight(int value, int max);
    }

    private final Context ctx;
    private final Callback cb;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable askAgain = new Runnable() {
        @Override public void run() { request(); }
    };
    private IBinder service;
    private boolean binding;
    private boolean sawReply;
    private boolean forceNext;
    private int lastValue = Integer.MIN_VALUE, lastMax = -1;

    UnitLight(Context c, Callback cb) {
        ctx = c.getApplicationContext();
        this.cb = cb;
    }

    /** Starts binding to the unit's command service. Returns true if the unit has it. */
    boolean start() {
        if (service != null || binding) return true;
        try {
            if (ctx.getPackageManager().resolveService(new Intent(ACTION).setPackage(PKG), 0) == null) return false;
        } catch (Throwable ignored) {}
        binding = true;
        try {
            boolean ok = ctx.bindService(new Intent(ACTION).setPackage(PKG), conn, Context.BIND_AUTO_CREATE);
            if (!ok) binding = false;
            Log.i(TAG, "unit light: binding to " + PKG + " " + ok);
            return ok;
        } catch (Throwable e) {
            binding = false;
            Log.w(TAG, "unit light: bind failed: " + e);
            return false;
        }
    }

    /** Sends a raw unit brightness value (0..10 on MCU units; 0..100 on units that use Android brightness). */
    boolean set(int value) {
        if (service == null) { start(); return false; }
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CMD);
            d.writeInt(value);
            if (!service.transact(T_LIGHT_VALUE, d, r, 0)) return false;
            r.readException();
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "unit light: set " + value + " failed: " + e);
            return false;
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    boolean up() { return simple(T_LIGHT_UP); }
    boolean down() { return simple(T_LIGHT_DOWN); }
    boolean max() { return simple(T_LIGHT_MAX); }
    boolean min() { return simple(T_LIGHT_MIN); }

    private boolean simple(int code) {
        if (service == null) return false;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CMD);
            if (!service.transact(code, d, r, 0)) return false;
            r.readException();
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "unit light: transact " + code + " failed: " + e);
            return false;
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    /** Asks again and reports the answer even if the vendor service last reported the same value. */
    void refresh() {
        forceNext = true;
        request();
    }

    /** Asks the unit for the current brightness; the answer arrives through {@link Callback#onUnitLight}. */
    void request() {
        IBinder sv = service;
        if (sv == null) return;
        Bundle b = new Bundle();
        b.putString("project", "system");
        b.putString("action", "light_request");
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CMD);
            d.writeInt(1);
            b.writeToParcel(d, 0);
            sv.transact(T_EXTENDED, d, r, 0);
            r.readException();
        } catch (Throwable e) {
            Log.w(TAG, "unit light: request failed: " + e);
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    private final Binder callback = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code == INTERFACE_TRANSACTION) { reply.writeString(CB); return true; }
            try {
                data.enforceInterface(CB);
                if (code == 8) {                       // onExtendedInterface(Bundle)
                    Bundle b = data.readInt() == 0 ? null : Bundle.CREATOR.createFromParcel(data);
                    if (b != null && "light_recieve".equals(b.getString("action"))) {
                        final int value = b.getInt("LightValue", -1);
                        final int max = b.getInt("LightMax", -1);
                        boolean changed = value != lastValue || max != lastMax;
                        if (value >= 0 && max > 0 && (changed || forceNext)) {
                            // The vendor service rebroadcasts the same MCU event several times; only report changes
                            // unless NightDim explicitly asked for a fresh read after a possibly stale callback.
                            lastValue = value;
                            lastMax = max;
                            forceNext = false;
                            Log.i(TAG, "unit light: value=" + value + " max=" + max);
                            h.post(new Runnable() {
                                @Override public void run() {
                                    sawReply = true;
                                    cb.onUnitLight(value, max);
                                }
                            });
                        }
                    }
                }
                if (reply != null) reply.writeNoException();
            } catch (Throwable e) {
                Log.w(TAG, "unit light: callback: " + e);
            }
            return true;
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            service = b;
            Log.i(TAG, "unit light: connected");
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(CMD);
                d.writeStrongBinder(callback);
                b.transact(T_REGISTER_CB, d, r, 0);
                r.readException();
            } catch (Throwable e) {
                Log.w(TAG, "unit light: register callback failed: " + e);
            } finally {
                d.recycle();
                r.recycle();
            }
            h.removeCallbacks(askAgain);
            h.postDelayed(askAgain, 1200);              // let the service finish its own start-up first
            h.postDelayed(new Runnable() {
                @Override public void run() { if (!sawReply) request(); }
            }, 4500);
        }
        @Override public void onServiceDisconnected(ComponentName n) {
            service = null;
            binding = false;
            Log.w(TAG, "unit light: disconnected");
        }
    };
}
