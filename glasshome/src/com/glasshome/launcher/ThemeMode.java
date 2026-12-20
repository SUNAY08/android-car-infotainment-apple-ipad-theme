package com.glasshome.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.util.List;

/**
 * Whether iPad Theme is switched on, and switching it on or off.
 *
 * <p><b>On</b> (the default): iPad Theme is a Home app (the {@code .HomeEntry} alias is enabled), it opens by itself
 * when the car starts, and its night dimming, banners and equalizer run.
 *
 * <p><b>Off</b>: chosen with "Exit Theme" in Control Center. The Home alias is disabled, so the unit's own launcher
 * is the only Home app left and comes back by itself. Nothing of the theme runs until the user taps the
 * iPad Theme app icon again, which switches it back on.
 *
 * <p>The state survives restarts: it is a SharedPreferences flag plus the alias' enabled state, both kept by Android.
 */
final class ThemeMode {
    private static final String TAG = "GlassHome";
    private static final String PREFS = "theme_mode";
    private static final String KEY_ACTIVE = "active";
    /** The manifest alias that carries the HOME intent filter. */
    private static final String HOME_ENTRY = ".HomeEntry";
    /** Time for the unit's launcher to come to the front before this process ends. */
    private static final long EXIT_DELAY_MS = 600;
    /** Time for Android to register the re-enabled Home alias before the Home picker is shown. */
    private static final long PICKER_DELAY_MS = 500;

    /** MainActivity.onActivityResult() passes answers with this code to {@link #onHomeRoleAnswer}. */
    static final int REQUEST_HOME_ROLE = 4712;
    private static final String ROLE_HOME = "android.app.role.HOME";
    /** A "no" faster than this came from Android, not from a finger. */
    private static final long ROLE_NOT_SHOWN_MS = 600;
    private static long roleAskedAt;

    private ThemeMode() {}

    static boolean isActive(Context c) {
        return prefs(c).getBoolean(KEY_ACTIVE, true);
    }

    /**
     * MainActivity was opened by the user (app icon, Home, adb). Switches the theme on if it was off. The Home
     * "Always" picker is only shown when the theme is being switched on (or from Setup / Gearware) — never again
     * while it stays on, so a Home press during the screensaver cannot kick you out to the unit's launcher.
     */
    static void onOpened(Activity a, Intent i) {
        boolean wasActive = isActive(a);
        if (!wasActive) {
            prefs(a).edit().putBoolean(KEY_ACTIVE, true).commit();
            Log.i(TAG, "theme: switched on");
        }
        setHomeEntryEnabled(a, true);                          // also repairs a mismatch between the flag and the alias
        if (Gearware.pending(a)) return;                        // the Gearware page comes first; its "Install Theme" asks
        if (!wasActive) askToBeHome(a);
    }

    /**
     * "Exit Theme": switch the theme off and go back to the unit's own launcher. The process is ended afterwards,
     * because the night dimming layer, the banners and the equalizer are process-wide and would otherwise stay
     * on top of the unit's launcher.
     */
    static void exit(final Activity a) {
        // Never leave the unit without a Home app: with the unit's own launcher switched off (only-glass-home.sh
        // disables it) Android would hang on "Android is starting..." looking for one.
        Intent home = otherHome(a);
        if (home == null) {
            Log.w(TAG, "theme: no other Home app is switched on, staying on");
            Toast.makeText(a, "The unit's own home screen is switched off. Turn it on in Settings \u2192 Apps, then try again.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        prefs(a).edit().putBoolean(KEY_ACTIVE, false).commit();       // written before the process ends
        Gearware.showAgain(a);
        PackageManager pm = a.getPackageManager();
        pm.clearPackagePreferredActivities(a.getPackageName());          // forget "iPad Theme, Always"
        setHomeEntryEnabled(a, false);
        Log.i(TAG, "theme: switched off, back to the unit's launcher");

        try {
            a.startActivity(home);
        } catch (RuntimeException e) {
            Log.w(TAG, "theme: could not open the unit's launcher, using the plain Home intent", e);
            a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        a.finishAndRemoveTask();
        final Context app = a.getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                if (isActive(app)) return;                     // the icon was tapped again already: leave the new screen alone
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        }, EXIT_DELAY_MS);
    }

    /**
     * Safety net, run at every boot and after every update: if the theme is switched off but no other Home app is
     * switched on (the unit's launcher was disabled after "Exit Theme"), switch the theme back on so the unit has a
     * home screen. Returns true when it did.
     */
    static boolean repairIfNoHome(Context c) {
        if (isActive(c) || otherHome(c) != null) return false;
        prefs(c).edit().putBoolean(KEY_ACTIVE, true).commit();
        setHomeEntryEnabled(c, true);
        Log.w(TAG, "theme: no Home app was left, switched iPad Theme back on");
        return true;
    }

    /**
     * Asks Android to make iPad Theme the Home app. Only the user can allow that, no app can do it by itself, so this
     * takes the shortest way the unit offers: on Android 10+ one pop-up over the theme, before that the "Always" picker,
     * or the Settings page if another launcher is the default. Does nothing if iPad Theme already is the Home app.
     */
    static void askToBeHome(final Activity a) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                if (a.isFinishing() || a.isDestroyed() || HomeApp.isOurs(a)) return;
                // Never over the Screen Saver: a Home chooser there looks like the theme exited.
                if (a instanceof MainActivity && ((MainActivity) a).screensaverShowing()) return;
                if (!requestHomeRole(a)) openHomePicker(a);
            }
        }, PICKER_DELAY_MS);
    }

    /** The answer to the pop-up. Android stops showing it after a few refusals and says no at once: then open the picker. */
    static void onHomeRoleAnswer(Activity a, int result) {
        boolean notShown = SystemClock.elapsedRealtime() - roleAskedAt < ROLE_NOT_SHOWN_MS;
        if (result != Activity.RESULT_OK && notShown && !HomeApp.isOurs(a)) openHomePicker(a);
    }

    /** Android 10+ (RoleManager, not in the SDK this is built with). False if the unit can't show the pop-up. */
    private static boolean requestHomeRole(Activity a) {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            Object roles = a.getSystemService("role");
            if (roles == null) return false;
            Class<?> c = roles.getClass();
            if (!(Boolean) c.getMethod("isRoleAvailable", String.class).invoke(roles, ROLE_HOME)) return false;
            Intent ask = (Intent) c.getMethod("createRequestRoleIntent", String.class).invoke(roles, ROLE_HOME);
            roleAskedAt = SystemClock.elapsedRealtime();
            a.startActivityForResult(ask, REQUEST_HOME_ROLE);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "theme: no Home pop-up on this unit, using the picker", e);
            return false;
        }
    }

    private static void openHomePicker(Activity a) {
        // Another launcher is the default: only the Settings page can change that. Otherwise the plain
        // Home intent shows Android's own picker with "Always".
        boolean other = HomeApp.current(a) == HomeApp.Choice.OTHER;
        Toast.makeText(a, other ? "Choose iPad Theme" : "Choose iPad Theme, then “Always”", Toast.LENGTH_LONG).show();
        Intent pick = other ? new Intent(Settings.ACTION_HOME_SETTINGS)
                : new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        try {
            a.startActivity(pick.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            Log.w(TAG, "theme: no Home picker on this unit", e);
        }
    }

    private static void setHomeEntryEnabled(Context c, boolean on) {
        ComponentName alias = new ComponentName(c.getPackageName(), c.getPackageName() + HOME_ENTRY);
        PackageManager pm = c.getPackageManager();
        try {
            int cur = pm.getComponentEnabledSetting(alias);
            if (on) {
                // Manifest already has enabled="true". Leaving DEFAULT alone (instead of flipping it to ENABLED)
                // keeps the user's "Always" Home choice: any setComponentEnabledSetting change drops that preference.
                if (cur == PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
                    pm.setComponentEnabledSetting(alias, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            } else if (cur != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(alias, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "theme: could not " + (on ? "enable" : "disable") + " the Home entry", e);
        }
    }

    /** The unit's own launcher: another switched-on, real Home app, a system one first. Null when there is none. */
    private static Intent otherHome(Context c) {
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> homes = c.getPackageManager().queryIntentActivities(query, 0);
        ResolveInfo pick = null;
        for (ResolveInfo r : homes) {
            if (r.activityInfo == null || c.getPackageName().equals(r.activityInfo.packageName)) continue;
            if (isFallback(r)) continue;                                // not a launcher: Android's "Android is starting...
            boolean system = (r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (pick == null || system) pick = r;
            if (system) break;
        }
        if (pick == null) return null;
        return new Intent(query).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setComponent(new ComponentName(pick.activityInfo.packageName, pick.activityInfo.name));
    }

    /**
     * Android's own placeholder Home (Settings' FallbackHome, priority -1000): it only shows "Android is starting..."
     * until a real launcher is there, so it never counts as one. Real launchers have priority 0 or more.
     */
    private static boolean isFallback(ResolveInfo r) {
        return r.priority < 0 || (r.activityInfo.name != null && r.activityInfo.name.endsWith("FallbackHome"));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
