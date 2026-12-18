package com.glasshome.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Both surfaces are ordinary launcher children, never system windows or overlays over other apps. */
final class UpdateScreen {
    private final MainActivity a;
    private final Updates updates;
    private final AppearanceScreen appearance;
    private FrameLayout card;
    private FrameLayout sheet;
    private View installRow;
    private TextView title, versionLine, heading, detail, installed, notes, status, check, action, cancel;
    private ProgressBar bar;

    UpdateScreen(MainActivity activity, Updates owner, AppearanceScreen settings) {
        a = activity;
        updates = owner;
        appearance = settings;
    }

    private TextView label(int size) {
        TextView t = Ui.text(a, size, Ui.WHITE, Ui.MED);
        t.setPadding(0, Ui.dp(6), 0, Ui.dp(6));
        return t;
    }

    private TextView button(String text, boolean blue, View.OnClickListener click) {
        TextView t = label(17);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new Ui.Glass(Ui.dp(22), blue ? 0xFF087BF5 : 0x40FFFFFF));
        t.setOnClickListener(click);
        Ui.pressable(t);
        return t;
    }

    /** The parked reminder: the same full page as Gearware, with the release notes underneath. */
    private void makeCard() {
        card = new FrameLayout(a);
        card.setVisibility(View.GONE);
        card.setClickable(true);
        View bg = new View(a) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) { Gearware.background(c, getWidth(), getHeight(), paint); }
        };
        bg.setWillNotDraw(false);
        card.addView(bg, new FrameLayout.LayoutParams(-1, -1));

        int screenW = a.getResources().getDisplayMetrics().widthPixels;
        int pad = Math.min(Ui.dp(48), Math.max(Ui.dp(16), screenW / 16));
        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(24), pad, Ui.dp(24));
        Bitmap logo = Gearware.logo(a);
        if (logo != null) {
            ImageView image = new ImageView(a);
            image.setImageBitmap(logo);
            image.setAdjustViewBounds(true);
            image.setMaxHeight(Ui.dp(96));
            image.setContentDescription(Gearware.NAME);
            int logoW = Math.max(Ui.dp(120), Math.min(Ui.dp(420), screenW - pad * 2));
            LinearLayout.LayoutParams logoBox = new LinearLayout.LayoutParams(logoW, -2);
            logoBox.gravity = Gravity.CENTER_HORIZONTAL;
            logoBox.bottomMargin = Ui.dp(12);
            box.addView(image, logoBox);
        }
        title = label(32);
        title.setTypeface(Ui.D_BOLD);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setText("Please update");
        box.addView(title, new LinearLayout.LayoutParams(-1, -2));
        versionLine = label(18);
        versionLine.setTextColor(0xFFA9B8CE);
        versionLine.setGravity(Gravity.CENTER_HORIZONTAL);
        versionLine.setPadding(0, Ui.dp(6), 0, 0);
        box.addView(versionLine, new LinearLayout.LayoutParams(-1, -2));
        heading = label(20);
        heading.setTypeface(Ui.D_BOLD);
        heading.setGravity(Gravity.CENTER_HORIZONTAL);
        heading.setText("What's in this update");
        heading.setPadding(0, Ui.dp(22), 0, Ui.dp(6));
        box.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        detail = label(17);
        detail.setTextColor(0xFFA9B8CE);
        detail.setSingleLine(false);
        detail.setEllipsize(null);
        detail.setLineSpacing(Ui.dp(4), 1f);
        box.addView(detail, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout controls = new LinearLayout(a);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, Ui.dp(22), 0, 0);
        controls.addView(button("Later", false, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.postpone(); }
        }), new LinearLayout.LayoutParams(0, Ui.dp(52), 1f));
        controls.addView(new View(a), MainActivity.sized(12, 1));
        controls.addView(button("Update", true, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.update(); }
        }), new LinearLayout.LayoutParams(0, Ui.dp(52), 1f));
        box.addView(controls, new LinearLayout.LayoutParams(-1, -2));

        final ScrollView scroll = new ScrollView(a) {
            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                super.onSizeChanged(w, h, oldW, oldH);
                box.setMinimumHeight(h);
            }
        };
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        box.setGravity(Gravity.CENTER);
        scroll.addView(box, new ScrollView.LayoutParams(-1, -2));
        card.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        a.rootView().addView(card, new FrameLayout.LayoutParams(-1, -1));
    }

    boolean prompting() { return card != null && card.getVisibility() == View.VISIBLE; }

    boolean showing() { return sheet != null; }

    void visibility() {
        if (card != null) {
            boolean visible = !showing() && updates.remind() && a.updateHome() && a.updateSafe();
            card.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (sheet != null) {
            if (!a.uiResumed() || !a.hasWindowFocus()) sheet.setVisibility(View.INVISIBLE);
            else if (!a.updateSafe()) updates.close();
            else sheet.setVisibility(View.VISIBLE);
        }
    }

    void close() {
        if (sheet != null) a.rootView().removeView(sheet);
        sheet = null;
    }

    void open() {
        if (showing()) return;
        if (!a.updateSafe()) {
            appearance.updateUnavailable();
            return;
        }
        sheet = new FrameLayout(a);
        sheet.setBackgroundColor(0x99000000);
        sheet.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { updates.close(); }
        });
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClickable(true);
        box.setBackground(new Ui.Glass(Ui.dp(28), 0xFA1C1C1E));
        box.setPadding(Ui.dp(28), Ui.dp(22), Ui.dp(28), Ui.dp(22));
        sheet.addView(box, new FrameLayout.LayoutParams(Ui.dp(760), Ui.dp(546), Gravity.CENTER));
        LinearLayout head = new LinearLayout(a);
        TextView name = label(28);
        name.setText("Updates");
        head.addView(name, MainActivity.lp(0, -2, 1));
        Switch automatic = new Switch(a);
        automatic.setText("Automatic checks  ");
        automatic.setTextColor(Ui.WHITE);
        automatic.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(17));
        automatic.setChecked(updates.automatic);
        automatic.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { updates.toggle(on); }
        });
        head.addView(automatic, MainActivity.sized(268, 48));
        box.addView(head);
        installed = label(17);
        box.addView(installed);
        Switch counted = new Switch(a);
        counted.setText("Count this unit (daily, no ID or personal details)  ");
        counted.setTextColor(Ui.WHITE);
        counted.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(17));
        counted.setChecked(Ping.enabled(a));
        counted.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { Ping.setEnabled(a, on); }
        });
        box.addView(counted, MainActivity.sized(704, 44));
        ScrollView scroll = new ScrollView(a);
        notes = label(19);
        notes.setSingleLine(false);
        notes.setEllipsize(null);
        scroll.addView(notes);
        box.addView(scroll, MainActivity.lp(-1, 0, 1));
        installRow = a.setup.installRow(updates);
        box.addView(installRow);
        status = label(17);
        status.setSingleLine(false);
        box.addView(status);
        bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        box.addView(bar, MainActivity.sized(704, 26));
        LinearLayout controls = new LinearLayout(a);
        check = button("Check for updates", false, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.check(true); }
        });
        controls.addView(check, MainActivity.sized(232, 48));
        controls.addView(new View(a), MainActivity.lp(0, 1, 1));
        cancel = button("Close", false, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.close(); }
        });
        controls.addView(cancel, MainActivity.sized(124, 48));
        controls.addView(new View(a), MainActivity.sized(12, 1));
        action = button("Update Now", true, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.update(); }
        });
        controls.addView(action, MainActivity.sized(154, 48));
        box.addView(controls);
        a.rootView().addView(sheet, new FrameLayout.LayoutParams(-1, -1));
    }

    /** What the theme can do, shown under the update in the Updates app. */
    private static final String FEATURES = "What's inside iPad Theme\n"
            + "\u2713  iPad-style home screen: move, resize and remove icons, up to five pages\n"
            + "\u2713  Widgets: music, lyrics, clock, calendar, weather, speed, brightness and volume\n"
            + "\u2713  A Dock you can change, and an App Library with every app\n"
            + "\u2713  Now Playing with album art and lyrics in time with the song\n"
            + "\u2713  Live weather on the whole screen: rain, snow, fog, lightning, stars\n"
            + "\u2713  Control Center: Wi-Fi, Bluetooth, brightness, volume, Dark Mode, equalizer\n"
            + "\u2713  Call and volume banners that keep the reverse camera visible (TW / Topway)\n"
            + "\u2713  Mini map, place search and turn-by-turn from Google Maps\n"
            + "\u2713  Android Auto and CarPlay buttons (with the Open Headunit app)\n"
            + "\u2713  Light, Dark or Automatic, night dimming, StandBy clocks, your own start video\n"
            + "\u2713  Updates from inside the app";

    void render() {
        UpdateInfo info = updates.offer;
        appearance.updates(updates.version, info != null);
        a.updateBadge(info != null);
        if (info != null) {
            if (card == null) makeCard();
            boolean listed = info.notes.length() > 0;
            versionLine.setText("iPad Theme " + info.version + " is ready");
            heading.setVisibility(listed ? View.VISIBLE : View.GONE);
            detail.setVisibility(listed ? View.VISIBLE : View.GONE);
            detail.setText(info.notes);
            card.setContentDescription("Please update. iPad Theme " + info.version
                    + (listed ? ". What's in this update. " + info.notes : ""));
        }
        if (!showing()) return;
        String date = updates.checked == 0 ? "Never" :
                new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(new Date(updates.checked));
        installed.setText("Installed: " + updates.version + "     ·     Last check: " + date);
        notes.setText((info == null ? "You have the newest version.\n\n" : String.format(Locale.US, "New: iPad Theme %s   ·   %.1f MB\n\nWhat's new\n%s\n\n",
                info.version, info.bytes / 1048576.0, info.notes)) + FEATURES);
        boolean busy = updates.progress >= 0;
        check.setEnabled(!busy && !updates.checking);
        check.setAlpha(check.isEnabled() ? 1f : 0.5f);
        installRow.setVisibility(updates.needsPermission ? View.VISIBLE : View.GONE);
        action.setVisibility(info != null && !busy && !updates.checking && !updates.needsPermission ? View.VISIBLE : View.GONE);
        cancel.setText(busy ? "Cancel" : "Close");
        bar.setVisibility(busy ? View.VISIBLE : View.INVISIBLE);
        if (busy) progress(updates.progress);
        else status.setText(updates.message);
    }

    void progress(int percent) {
        if (!showing()) return;
        bar.setProgress(percent);
        status.setText(percent == 100 ? "Verifying APK…" : "Downloading… " + percent + "%");
    }
}
