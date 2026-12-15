package com.glasshome.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

/**
 * Which app the unit opens when Home is pressed.
 *
 * <p>Used to respect the user's choice: once they pick another launcher as their Home app,
 * iPad Theme stops bringing itself to the front when the car starts.
 */
final class HomeApp {
    private static final String TAG = "GlassHome";

    /** The Home app the unit would open right now. */
    enum Choice {
        /** iPad Theme is the default Home app. */
        OURS,
        /** No default is set yet: pressing Home asks which launcher to use. */
        NONE,
        /** Another launcher is the default Home app. */
        OTHER,
        /** The unit didn't say. Treated like {@link #NONE}, so the old behaviour is kept. */
        UNKNOWN
    }

    private HomeApp() {}

    static Choice current(Context c) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo r = c.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            ActivityInfo ai = r == null ? null : r.activityInfo;
            if (ai == null || ai.packageName == null) return Choice.UNKNOWN;
            if (c.getPackageName().equals(ai.packageName)) return Choice.OURS;
            if (isChooser(ai)) return Choice.NONE;
            return Choice.OTHER;
        } catch (RuntimeException e) {
            Log.w(TAG, "home app: could not resolve the default Home app", e);
            return Choice.UNKNOWN;
        }
    }

    /** True when iPad Theme is the unit's default Home app. */
    static boolean isOurs(Context c) {
        return current(c) == Choice.OURS;
    }

    /**
     * May iPad Theme bring itself to the front by itself (car start, ignition on)?
     * Not when the user picked another launcher: that is how they go back to the original home screen.
     */
    static boolean mayAutoOpen(Context c) {
        return current(c) != Choice.OTHER;
    }

    /** The system's "which app?" dialog, shown while no default is set (AOSP: android/...ResolverActivity). */
    private static boolean isChooser(ActivityInfo ai) {
        return "android".equals(ai.packageName) || (ai.name != null && ai.name.endsWith("ResolverActivity"));
    }
}
