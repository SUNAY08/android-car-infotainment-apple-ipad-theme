package com.glasshome.launcher;

import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Opens the car-projection app for Android Auto or Apple CarPlay. The theme does not implement
 * projection itself; it hands over to Open Headunit (the open-source receiver) installed on the unit.
 *
 * <p>Android Auto: Open Headunit's Native mode does the real Bluetooth discovery, pairing/handshake,
 * automatic Wi-Fi handoff, launch and auto-reconnect. The theme launches the app immediately and,
 * if Open Headunit reports that it is configured for a different wireless mode, explains how to
 * switch to Native instead of silently starting a direct Wi-Fi attempt.
 *
 * <p>Apple CarPlay: Open Headunit needs either a USB CarPlay dongle with its own MFi chip or an MFi
 * identity imported by the user (Apple MFi program). The theme cannot provide, invent or bypass that
 * authentication; it opens Open Headunit and explains the requirement once.
 */
final class Projection {
    private Projection() {}

    /** Open Headunit: the Android Auto / CarPlay receiver that runs on the unit. */
    static final String PKG = "com.andrerinas.headunitrevived";
    private static final String RECEIVER = "com.andrerinas.openheadunit.automation.AutomationReceiver";
    private static final String ACTION_QUERY_STATE = "com.andrerinas.openheadunit.ACTION_QUERY_STATE";
    private static final String GET_IT = "https://github.com/andreknieriem/open-headunit/releases/latest";
    private static final String TAG = "GlassHome/Projection";
    private static final String PREF = "projection";
    private static final String PREF_CARPLAY_NOTE = "carplay_note_shown";

    /** What Open Headunit reports about itself; null when it did not answer (older build). */
    private static final class State {
        final boolean connected;
        final String wifiMode;

        State(boolean connected, String wifiMode) {
            this.connected = connected;
            this.wifiMode = wifiMode;
        }
    }

    static boolean installed(Context c) {
        try { c.getPackageManager().getPackageInfo(PKG, 0); return true; }
        catch (Exception e) { return false; }
    }

    /** Opens Open Headunit and lets its own Bluetooth → Wi-Fi connection flow run. */
    static void open(Context c, final boolean androidAuto) {
        if (!installed(c)) { notThere(c); return; }
        Intent i = launchIntent(c);
        if (i == null) { notThere(c); return; }
        if (!start(c, i)) return;

        final Context app = c.getApplicationContext();
        if (!androidAuto) {
            carPlayNote(app);
            return;
        }

        // Check the configured mode after the hand-off so the tap is never delayed. The ordered
        // broadcast result arrives on the main thread; if Open Headunit is an older build that
        // does not know ACTION_QUERY_STATE, nothing comes back and the launch above stands alone.
        try {
            Intent query = new Intent(ACTION_QUERY_STATE);
            // Explicit component: Open Headunit's manifest receiver would not get an implicit
            // broadcast on Android 8+, and an explicit one needs no package query.
            query.setComponent(new ComponentName(PKG, RECEIVER));
            app.sendOrderedBroadcast(query, null, new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    State state = parseState(getResultData());
                    if (state == null || state.connected || state.wifiMode.isEmpty()
                            || "NATIVE".equalsIgnoreCase(state.wifiMode)) {
                        return;
                    }
                    helpfulModeWarning(app, state.wifiMode);
                }
            }, new Handler(Looper.getMainLooper()), 0, null, null);
        } catch (Throwable t) {
            Log.w(TAG, "Open Headunit state query unavailable: " + t);
        }
    }

    private static State parseState(String data) {
        if (data == null || data.trim().isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(data);
            return new State(o.optBoolean("connected", false), o.optString("wifiMode", ""));
        } catch (Throwable t) {
            Log.w(TAG, "Could not read Open Headunit state: " + t);
            return null;
        }
    }

    private static void helpfulModeWarning(Context c, String mode) {
        Toast.makeText(c,
                "Open Headunit is in " + modeLabel(mode)
                        + " mode, which does not use Bluetooth \u2192 Wi-Fi. For Android Auto wireless, open Open Headunit \u2192 Settings \u2192 Wireless Connection \u2192 Wireless Mode and choose Native.",
                Toast.LENGTH_LONG).show();
    }

    private static Intent launchIntent(Context c) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(PKG);
        if (i == null) {
            i = new Intent().setComponent(new ComponentName(PKG, "com.andrerinas.openheadunit.main.MainActivity"));
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return i;
    }

    private static boolean start(Context c, Intent i) {
        try {
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Could not open Open Headunit: " + e);
            Toast.makeText(c, "Couldn't open Open Headunit", Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private static String modeLabel(String mode) {
        if ("AUTO".equalsIgnoreCase(mode)) return "Headunit Server";
        if ("HELPER".equalsIgnoreCase(mode)) return "Wireless Helper";
        if ("MANUAL".equalsIgnoreCase(mode)) return "Manual (List)";
        return mode;
    }

    /** Says the CarPlay requirement once, instead of opening the app with no explanation. */
    private static void carPlayNote(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            if (sp.getBoolean(PREF_CARPLAY_NOTE, false)) return;
            sp.edit().putBoolean(PREF_CARPLAY_NOTE, true).apply();
        } catch (Throwable ignored) {}
        Toast.makeText(c,
                "CarPlay needs an MFi-certified USB CarPlay dongle, or your own MFi identity imported in Open Headunit. Apple's MFi check is not bypassed.",
                Toast.LENGTH_LONG).show();
    }

    /** The receiver app isn't on this unit: say so and, if a browser exists, point to where to get it. */
    private static void notThere(Context c) {
        Toast.makeText(c, "Install the free \u201cOpen Headunit\u201d app on this unit first \u2014 it runs Android Auto / CarPlay", Toast.LENGTH_LONG).show();
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GET_IT)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException ignored) {}
    }
}
