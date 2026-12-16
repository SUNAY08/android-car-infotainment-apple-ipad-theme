package com.glasshome.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * On unit start (full boot or the "quick boot" many head units use): switches GPS on so speed works straight away,
 * then opens Glass Home. It opens again a few seconds later, because the unit's own launcher often comes up late
 * and would otherwise cover it.
 *
 * <p>Does nothing while the theme is switched off ("Exit Theme", see {@link ThemeMode}): the unit's own launcher
 * stays in charge until the user taps the iPad Theme app icon again.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "GlassHome";

    /** Sent by the unit's own service when the ignition (ACC) comes on, also after days parked. */
    static final String[] ACC_ON = {"com.android.action_acc_on", "com.unisound.intent.action.ACC_ON"};

    /** Ignition on while Glass Home is running: come to the front (never over the reverse camera). */
    static void accOn(final Context c) {
        if (!ThemeMode.isActive(c)) return;
        final Context app = c.getApplicationContext();
        GpsGuard.ensureOn(app);
        open(app);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { open(app); }
        }, 5000);
    }

    @Override public void onReceive(final Context c, Intent i) {
        ThemeMode.repairIfNoHome(c);                                // never boot into a unit with no home screen
        if (!ThemeMode.isActive(c)) {
            Log.i(TAG, "boot: theme is switched off, staying out of the way");
            return;
        }
        GpsGuard.ensureOn(c);
        String a = i.getAction();
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a) || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)) return;
        final Context app = c.getApplicationContext();
        open(app);
        final PendingResult pr = goAsync();
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                GpsGuard.ensureOn(app);
                open(app);
                pr.finish();
            }
        }, 7000);
    }

    /**
     * Opens Glass Home only while the theme is switched on, and only when the reverse camera is certainly not
     * showing (or can't be told apart: then not at all). Checked again here because the second try runs seconds later.
     */
    private static void open(Context c) {
        if (!ThemeMode.isActive(c)) return;
        if (!Safety.clear(c)) return;
        try {
            Intent home = new Intent(c, MainActivity.class);
            home.putExtra("screen", "welcome");                 // the car just started: say hello
            home.putExtra("welcomeAt", android.os.SystemClock.elapsedRealtime());
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            c.startActivity(home);
        } catch (Exception ignored) {}
    }
}
