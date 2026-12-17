package com.glasshome.launcher;

import android.Manifest;
import android.app.AppOpsManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * First start on a new unit: an iPhone-style list of what Glass Home needs, each with one button that opens the
 * right page in Settings. No developer options, no computer: everything here is a normal switch in Settings.
 * Comes up by itself while something important is still off (until "Later"), and from Appearance any time.
 */
final class SetupScreen {
    private final MainActivity a;
    private final FrameLayout overlay;
    private final LinearLayout list;
    private final List<Step> steps = new ArrayList<>();
    private final TextView done;
    private boolean shown;

    private SharedPreferences prefs() { return a.getSharedPreferences("setup", 0); }

    SetupScreen(MainActivity act) {
        a = act;
        overlay = new FrameLayout(a);
        overlay.setBackgroundColor(0xB3000000);
        overlay.setClickable(true);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new Ui.Glass(Ui.dp(28), 0xF21C1C1E));
        card.setPadding(Ui.dp(30), Ui.dp(24), Ui.dp(30), Ui.dp(20));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(Ui.dp(760), -1, Gravity.CENTER);
        cl.topMargin = Ui.dp(26);
        cl.bottomMargin = Ui.dp(26);
        overlay.addView(card, cl);

        TextView title = Ui.text(a, 30, Ui.WHITE, Ui.MED);
        title.setText("Set up iPad Theme");
        card.addView(title);
        TextView sub = Ui.text(a, 16, Ui.DIM, Ui.REG);
        sub.setSingleLine(false);
        sub.setText("Turn these on once. Each button opens the right page in Settings - switch it on there, then press Back.");
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Ui.dp(4);
        card.addView(sub, sl);

        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        LinearLayout.LayoutParams svl = new LinearLayout.LayoutParams(-1, 0, 1);
        svl.topMargin = Ui.dp(14);
        card.addView(sv, svl);

        steps.add(new Step(Glyphs.HOME, "iPad Theme as your Home screen", "Choose iPad Theme when Android asks") {
            boolean ok() { return HomeApp.isOurs(a); }
            void fix() {
                ThemeMode.askToBeHome(a);
            }
        });
        steps.add(new Step(Glyphs.MUSIC, "Song info and album art", "Notification access - for the music on screen", 33) {
            boolean ok() {
                String s = Settings.Secure.getString(a.getContentResolver(), "enabled_notification_listeners");
                return s != null && s.contains(a.getPackageName());
            }
            void fix() { if (!open(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))) details(); }
        });
        steps.add(new Step(Glyphs.SPEAKER, "Volume and call banners", "Show over other apps", 35) {
            boolean ok() { return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(a); }
            void fix() {
                if (!open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + a.getPackageName())))) details();
            }
        });
        steps.add(new Step(Glyphs.CAMERA, "Reverse camera and calls", "Usage access - so nothing covers the camera", 35) {
            boolean ok() {
                AppOpsManager ops = (AppOpsManager) a.getSystemService(android.content.Context.APP_OPS_SERVICE);
                return ops != null && ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), a.getPackageName())
                        == AppOpsManager.MODE_ALLOWED;
            }
            void fix() { if (!open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) details(); }
        });
        steps.add(new Step(Glyphs.MOON, "Night brightness", "Modify system settings - dims the screen after sunset") {
            boolean ok() { return Build.VERSION.SDK_INT < 23 || Settings.System.canWrite(a); }
            void fix() {
                if (!open(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.getPackageName())))) details();
            }
        });
        steps.add(new Step(Glyphs.NAV, "Location, contacts, calls and storage", "Speed, weather, phone book, your video and pictures") {
            boolean ok() { return missing().isEmpty(); }
            void fix() {
                List<String> m = missing();
                if (m.isEmpty()) return;
                if (Build.VERSION.SDK_INT >= 23 && !prefs().getBoolean("asked", false)) {
                    prefs().edit().putBoolean("asked", true).apply();
                    a.requestPermissions(m.toArray(new String[0]), 7);
                } else details();            // asked before and refused: only Settings can turn them on now
            }
        });
        for (Step s : steps) list.addView(s.row, rowLp());

        LinearLayout buttons = new LinearLayout(a);
        buttons.setGravity(Gravity.END);
        TextView later = button("Later", 0x33FFFFFF);
        later.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { prefs().edit().putBoolean("later", true).apply(); hide(); } });
        done = button("Done", 0xFF0A84FF);
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { prefs().edit().putBoolean("later", true).apply(); hide(); } });
        buttons.addView(later, MainActivity.sized(120, 48));
        LinearLayout.LayoutParams dl = MainActivity.sized(120, 48);
        dl.leftMargin = Ui.dp(12);
        buttons.addView(done, dl);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = Ui.dp(14);
        card.addView(buttons, bl);
    }

    private static final String[] RUNTIME = {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE, Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE};

    private List<String> missing() {
        List<String> m = new ArrayList<>();
        if (Build.VERSION.SDK_INT < 23) return m;
        for (String p : RUNTIME) if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) m.add(p);
        return m;
    }

    /** Anything that matters still off? (Night brightness and Home are nice to have, not needed.) */
    boolean needed() {
        for (int i = 1; i < steps.size(); i++) if (i != 4 && !steps.get(i).ok()) return true;
        return false;
    }

    /** On start: comes up by itself only on a unit that isn't set up yet, and never again after "Later". */
    void maybeShow() {
        if (!prefs().getBoolean("later", false) && needed()) show();
    }

    void show() {
        if (shown) { refresh(); return; }
        shown = true;
        FrameLayout root = a.rootView();
        if (overlay.getParent() == null) root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        overlay.setAlpha(0f);
        overlay.animate().alpha(1f).setDuration(220).start();
        refresh();
    }

    void hide() {
        if (!shown) return;
        shown = false;
        overlay.animate().alpha(0f).setDuration(180).withEndAction(new Runnable() {
            @Override public void run() { if (overlay.getParent() != null) ((FrameLayout) overlay.getParent()).removeView(overlay); }
        }).start();
    }

    boolean showing() { return shown; }

    /** Back from Settings: tick what was turned on. */
    void refresh() {
        if (!shown) return;
        boolean all = true;
        for (Step s : steps) { s.update(); all &= s.ok(); }
        done.setText(all ? "Done" : "Continue");
        if (all) Welcome.prepareFolders(a);
    }

    // ------------------------------------------------------------ one row

    /** Only ask for install access in the update sheet, after a verified download. */
    View installRow(final Updates updates) {
        Step step = new Step(Glyphs.HOME, "Install updates", "Allow iPad Theme to install this update in Settings.") {
            boolean ok() { return false; }
            void fix() { updates.settings(); }
        };
        step.action.setText("Settings");
        return step.row;
    }

    private abstract class Step {
        final LinearLayout row;
        final TextView action, info;
        private final String detail;
        /** From this Android version on, the switch is blocked for apps that don't come from a store; 0 = never. */
        private final int blockedFrom;
        /** The switch's page was opened and it is still off: next, show how to unblock it. */
        private boolean tried;

        Step(int glyph, String title, String detail) { this(glyph, title, detail, 0); }

        Step(int glyph, String title, String detail, int blockedFrom) {
            this.detail = detail;
            this.blockedFrom = blockedFrom;
            row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
            row.setBackground(new Ui.Glass(Ui.dp(18), 0x14FFFFFF));
            Ui.GlyphView icon = new Ui.GlyphView(a, glyph, 0xFFFFFFFF);
            icon.scale = 0.6f;
            icon.setBackground(new Ui.Glass(Ui.dp(12), 0xFF0A84FF));
            row.addView(icon, MainActivity.sized(46, 46));
            LinearLayout t = new LinearLayout(a);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setPadding(Ui.dp(16), 0, Ui.dp(12), 0);
            TextView h = Ui.text(a, 19, Ui.WHITE, Ui.MED);
            h.setText(title);
            info = Ui.text(a, 15, Ui.DIM, Ui.REG);
            info.setSingleLine(false);
            info.setText(detail);
            t.addView(h);
            t.addView(info);
            row.addView(t, MainActivity.lp(0, -2, 1));
            action = button("Turn On", 0xFF0A84FF);
            action.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { press(); } });
            row.addView(action, MainActivity.sized(124, 44));
        }

        abstract boolean ok();
        abstract void fix();

        /**
         * Android 13+ greys out some switches for apps installed from a file ("Restricted setting"). It offers the way
         * out only after that message was seen once, so the button takes turns: the switch, then the list of apps
         * (where the user allows it), then the switch again.
         */
        private void press() {
            if (ok()) return;
            if (blocked()) {
                tried = false;
                if (!open(new Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS))) details();
            } else {
                tried = true;
                fix();
            }
        }

        private boolean blocked() { return tried && blockedFrom > 0 && Build.VERSION.SDK_INT >= blockedFrom; }

        void update() {
            boolean on = ok();
            if (on) tried = false;
            boolean help = blocked();
            info.setText(help ? "Switch greyed out? Press Unblock, pick iPad Theme, then ⋮ at the top right and "
                    + "“Allow restricted settings”. Come back and press Turn On again." : detail);
            action.setText(on ? "✓  On" : help ? "Unblock" : "Turn On");
            action.setBackground(new Ui.Glass(Ui.dp(22), on ? 0x3334C759 : 0xFF0A84FF));
            action.setTextColor(on ? 0xFF34C759 : 0xFFFFFFFF);
            action.setClickable(!on);
        }
    }

    private boolean open(Intent i) {
        try {
            a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    /** Some units hide a Settings page: Glass Home's own page in Settings has every switch too. */
    private void details() {
        open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())));
    }

    private TextView button(String label, int color) {
        TextView b = Ui.text(a, 16, Ui.WHITE, Ui.MED);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setBackground(new Ui.Glass(Ui.dp(22), color));
        b.setClickable(true);
        Ui.pressable(b);
        return b;
    }

    private static LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.bottomMargin = Ui.dp(10);
        return l;
    }
}
