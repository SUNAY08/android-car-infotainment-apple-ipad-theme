package com.glasshome.launcher;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

/**
 * Opens the car-projection app for Android Auto or Apple CarPlay. The theme does not do the projection itself; it just
 * hands over to Open Headunit (the free, open-source receiver), at the right screen. CarPlay still needs a USB CarPlay
 * box with its own Apple chip; without one, Open Headunit opens but CarPlay will not project.
 */
final class Projection {
    private Projection() {}

    /** Open Headunit: the Android Auto / CarPlay receiver that runs on the unit. */
    static final String PKG = "com.andrerinas.headunitrevived";
    private static final String GET_IT = "https://github.com/andreknieriem/open-headunit/releases/latest";

    static boolean installed(Context c) {
        try { c.getPackageManager().getPackageInfo(PKG, 0); return true; }
        catch (Exception e) { return false; }
    }

    /** Opens Open Headunit. androidAuto is kept for the two separate buttons; both reliably open the app's dashboard. */
    static void open(Context c, boolean androidAuto) {
        if (!installed(c)) { notThere(c); return; }
        Intent i = c.getPackageManager().getLaunchIntentForPackage(PKG);
        if (i == null) { notThere(c); return; }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try { c.startActivity(i); }
        catch (Exception e) { Toast.makeText(c, "Couldn't open it", Toast.LENGTH_SHORT).show(); }
    }

    /** The receiver app isn't on this unit: say so and, if a browser exists, point to where to get it. */
    private static void notThere(Context c) {
        Toast.makeText(c, "Install the free \u201cOpen Headunit\u201d app on this unit first \u2014 it runs Android Auto / CarPlay", Toast.LENGTH_LONG).show();
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GET_IT)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException ignored) {}
    }
}
