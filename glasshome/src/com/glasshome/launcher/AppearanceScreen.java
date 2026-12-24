package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Settings › Appearance: Light / Dark / Automatic preview cards, and the Automatic schedule. */
final class AppearanceScreen {
    final LinearLayout view;
    private final MainActivity a;
    private final Option[] options = new Option[3];
    private final TextView status, info, scheduleHead, darkTime, lightTime, autoNote;
    private final TextView segSun, segCustom, back, updates;
    private final LinearLayout autoCard;

    AppearanceScreen(MainActivity act) {
        a = act;
        view = new LinearLayout(a);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setClickable(true);
        Theme.markPage(view);
        view.addView(a.statusBar(), new LinearLayout.LayoutParams(-1, Ui.dp(76)));

        LinearLayout body = new LinearLayout(a);
        body.setPadding(Ui.dp(28), 0, Ui.dp(28), Ui.dp(14));
        view.addView(body, MainActivity.lp(-1, 0, 1));

        // ---- left: the three appearance options
        LinearLayout left = a.card(LinearLayout.VERTICAL, 26);
        body.addView(left, MainActivity.lp(0, -1, 1.35f));
        TextView title = Ui.text(a, 30, Ui.WHITE, Ui.MED);
        title.setText("Appearance");
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(title, MainActivity.lp(0, -2, 1));
        TextView setupBtn = pill("Set Up\u2026");
        setupBtn.setContentDescription("Permissions and set-up");
        setupBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (a.setup != null) a.setup.show(); } });
        TextView channel = pill(Gearware.NAME);
        channel.setContentDescription(Gearware.NAME + " on YouTube");
        channel.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { Gearware.show(a); } });
        LinearLayout.LayoutParams chl = MainActivity.sized(146, 42);
        chl.rightMargin = Ui.dp(10);
        head.addView(channel, chl);
        TextView homeBtn = pill("Edit Home");
        homeBtn.setContentDescription("Move, resize, add and remove the home screen's icons and widgets");
        homeBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.editHome(); } });
        LinearLayout.LayoutParams hbl = MainActivity.sized(110, 42);
        hbl.rightMargin = Ui.dp(10);
        head.addView(homeBtn, hbl);
        head.addView(setupBtn, MainActivity.sized(110, 42));
        left.addView(head);
        status = Ui.text(a, 17, Ui.DIM, Ui.REG);
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(-1, -2);
        stl.topMargin = Ui.dp(6);
        left.addView(status, stl);

        LinearLayout row = new LinearLayout(a);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, 0, 1);
        rl.topMargin = Ui.dp(20);
        left.addView(row, rl);
        String[] names = {"Light", "Dark", "Automatic"};
        int[] modes = {Theme.LIGHT, Theme.DARK, Theme.AUTO};
        for (int i = 0; i < 3; i++) {
            options[i] = new Option(a, modes[i], names[i]);
            LinearLayout.LayoutParams ol = MainActivity.lp(0, -1, 1);
            if (i > 0) ol.leftMargin = Ui.dp(18);
            row.addView(options[i].box, ol);
        }

        back = Ui.text(a, 17, Ui.WHITE, Ui.MED);
        back.setGravity(Gravity.CENTER);
        back.setBackground(new Ui.Glass(Ui.dp(20), 0x40FFFFFF));
        back.setPadding(Ui.dp(22), Ui.dp(12), Ui.dp(22), Ui.dp(12));
        back.setText("Return to Automatic");
        back.setClickable(true);
        Ui.pressable(back);
        back.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { Theme.setMode(Theme.AUTO); refresh(); } });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
        bl.topMargin = Ui.dp(16);
        LinearLayout actions = new LinearLayout(a);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(back);
        actions.addView(new View(a), MainActivity.lp(0, 1, 1));
        String installed = "";
        try { installed = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception ignored) {}
        updates = pill("Updates · " + installed);   // always visible: the running version, and the Updates page in the shared app
        updates.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { a.showUpdates(); }
        });
        actions.addView(updates, MainActivity.sized(186, 44));
        bl.width = -1;
        left.addView(actions, bl);

        // ---- dim the screen when it's dark outside (same signal that turns Google Maps black)
        LinearLayout dimRow = new LinearLayout(a);
        dimRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView dl = Ui.text(a, 18, Ui.WHITE, Ui.REG);
        dl.setText("Night brightness (after sunset)");
        dimRow.addView(dl, MainActivity.lp(0, -2, 1));
        dimToggle = Ui.text(a, 16, Ui.WHITE, Ui.MED);
        dimToggle.setGravity(Gravity.CENTER);
        dimToggle.setClickable(true);
        Ui.pressable(dimToggle);
        dimToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { NightDim n = NightDim.get(a); n.setEnabled(!n.enabled()); refresh(); }
        });
        dimRow.addView(dimToggle, MainActivity.sized(76, 40));
        dimRow.addView(dimStep("\u2212", -5), dimStepLp());
        dimLevel = Ui.text(a, 17, Ui.WHITE, Ui.MED);
        dimLevel.setGravity(Gravity.CENTER);
        dimRow.addView(dimLevel, MainActivity.sized(78, -2));
        dimRow.addView(dimStep("+", 5), MainActivity.sized(40, 40));
        LinearLayout.LayoutParams drl = new LinearLayout.LayoutParams(-1, -2);
        drl.topMargin = Ui.dp(16);
        left.addView(dimRow, drl);

        // ---- wallpaper: the built-in colour themes (and your own photo, if one is on the unit)
        LinearLayout wallRow = new LinearLayout(a);
        wallRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView wl = Ui.text(a, 18, Ui.WHITE, Ui.REG);
        wl.setText("Wallpaper");
        wallRow.addView(wl, MainActivity.sized(110, -2));
        int n = Ui.WALL_NAMES.length + 1;                  // the built-in themes, then your photo / the one set from Glass Walls
        swatches = new Swatch[n];
        for (int i = 0; i < n; i++) {
            final int style = i < Ui.WALL_NAMES.length ? i : Ui.WALL_PHOTO;
            swatches[i] = new Swatch(a, style);
            swatches[i].setContentDescription(style == Ui.WALL_PHOTO ? "Your photo" : Ui.WALL_NAMES[i] + " wallpaper");
            swatches[i].setClickable(true);
            Ui.pressable(swatches[i]);
            swatches[i].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (style == Ui.WALL_PHOTO && !Ui.hasCustomWallpaper(a)) { a.openWalls(); return; }   // nothing set yet: pick one there
                    Ui.setWallStyle(a, style);
                    a.reloadWallpaper();
                    for (Swatch s : swatches) s.invalidate();
                }
            });
            LinearLayout.LayoutParams sl = MainActivity.sized(48, 48);
            sl.leftMargin = Ui.dp(10);
            wallRow.addView(swatches[i], sl);
        }
        TextView more = Ui.text(a, 16, Ui.WHITE, Ui.MED);
        more.setText("More\u2026");
        more.setGravity(Gravity.CENTER);
        more.setBackground(new Ui.Glass(Ui.dp(20), 0x40FFFFFF));
        more.setContentDescription("More wallpapers in iPad Wallpapers");
        more.setClickable(true);
        Ui.pressable(more);
        more.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.openWalls(); } });
        LinearLayout.LayoutParams ml = MainActivity.sized(92, 44);
        ml.leftMargin = Ui.dp(14);
        wallRow.addView(more, ml);
        LinearLayout.LayoutParams wrl = new LinearLayout.LayoutParams(-1, -2);
        wrl.topMargin = Ui.dp(14);
        left.addView(wallRow, wrl);

        // ---- right: Automatic settings, headlight brightness and Start Screen (compact: must fit 720p without clipping)
        autoCard = a.card(LinearLayout.VERTICAL, 26);
        autoCard.setPadding(Ui.dp(24), Ui.dp(20), Ui.dp(24), Ui.dp(16));
        LinearLayout.LayoutParams acl = MainActivity.lp(0, -1, 1);
        acl.leftMargin = Ui.dp(20);
        body.addView(autoCard, acl);
        LinearLayout autoHead = new LinearLayout(a);
        autoHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView ah = Ui.text(a, 21, Ui.WHITE, Ui.MED);
        ah.setText("Automatic");
        autoHead.addView(ah, MainActivity.lp(0, -2, 1));
        autoNote = Ui.text(a, 13, Ui.DIM, Ui.REG);
        autoNote.setText("Choose Automatic to use these settings");
        autoNote.setGravity(Gravity.RIGHT);
        autoHead.addView(autoNote, new LinearLayout.LayoutParams(-2, -2));
        autoCard.addView(autoHead);

        autoSeg = new LinearLayout(a);
        autoSeg.setBackground(new Ui.Glass(Ui.dp(14), 0x1FFFFFFF));
        autoSeg.setPadding(Ui.dp(4), Ui.dp(4), Ui.dp(4), Ui.dp(4));
        segSun = segment("Sunset to Sunrise", Theme.SRC_SUN);
        segCustom = segment("Custom Schedule", Theme.SRC_SCHEDULE);
        autoSeg.addView(segSun, MainActivity.lp(0, Ui.dp(42), 1));
        autoSeg.addView(segCustom, MainActivity.lp(0, Ui.dp(42), 1));
        LinearLayout.LayoutParams sgl = new LinearLayout.LayoutParams(-1, -2);
        sgl.topMargin = Ui.dp(10);
        autoCard.addView(autoSeg, sgl);

        info = Ui.text(a, 14, Ui.DIM, Ui.REG);
        info.setSingleLine(false);
        info.setMaxLines(2);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.topMargin = Ui.dp(8);
        autoCard.addView(info, il);

        scheduleHead = Ui.text(a, 13, Ui.DIM, Ui.MED);
        scheduleHead.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams shl = new LinearLayout.LayoutParams(-1, -2);
        shl.topMargin = Ui.dp(12);
        autoCard.addView(scheduleHead, shl);
        darkTime = timeRow(autoCard, "Dark Mode starts", true);
        lightTime = timeRow(autoCard, "Light Mode starts", false);

        // ---- real vehicle headlight signal (Topway MCU -> com.tw.service.xt); never clock or light-sensor faked
        LinearLayout hlHead = new LinearLayout(a);
        hlHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView hlTitle = Ui.text(a, 14, Ui.DIM, Ui.MED);
        hlTitle.setLetterSpacing(0.06f);
        hlTitle.setText("HEADLIGHT BRIGHTNESS");
        hlHead.addView(hlTitle, MainActivity.lp(0, -2, 1));
        hlToggle = Ui.text(a, 15, Ui.WHITE, Ui.MED);
        hlToggle.setGravity(Gravity.CENTER);
        hlToggle.setClickable(true);
        Ui.pressable(hlToggle);
        hlToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                NightDim n = NightDim.get(a);
                if (!n.headlightAvailable() && !n.headlightEnabled()) return;
                n.setHeadlightEnabled(!n.headlightEnabled());
                refresh();
            }
        });
        hlHead.addView(hlToggle, MainActivity.sized(68, 36));
        LinearLayout.LayoutParams hhl = new LinearLayout.LayoutParams(-1, -2);
        hhl.topMargin = Ui.dp(14);
        autoCard.addView(hlHead, hhl);
        hlNote = Ui.text(a, 13, Ui.DIM, Ui.REG);
        hlNote.setSingleLine(true);
        hlNote.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hnl = new LinearLayout.LayoutParams(-1, -2);
        hnl.topMargin = Ui.dp(3);
        autoCard.addView(hlNote, hnl);
        hlDayLevel = levelRow(autoCard, "Day brightness", false, 6);
        hlNightLevel = levelRow(autoCard, "Night brightness", true, 4);

        // ---- the start video: your own car's, from the "GlassHome/Startup Video" folder or picked here
        autoCard.addView(new View(a), new LinearLayout.LayoutParams(-1, 0, 1));
        TextView vh = Ui.text(a, 13, Ui.DIM, Ui.MED);
        vh.setLetterSpacing(0.06f);
        vh.setText("START SCREEN");
        autoCard.addView(vh);
        LinearLayout vr = new LinearLayout(a);
        vr.setGravity(Gravity.CENTER_VERTICAL);
        videoState = Ui.text(a, 15, Ui.WHITE, Ui.REG);
        videoState.setSingleLine(true);
        videoState.setEllipsize(android.text.TextUtils.TruncateAt.END);
        vr.addView(videoState, MainActivity.lp(0, -2, 1));
        TextView change = pill("Change\u2026");                // the Start Screen page: car, own video, preview
        change.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            CarPick.show(a, new Runnable() { @Override public void run() { refresh(); } }, true);
        } });
        vr.addView(change, MainActivity.sized(104, 36));
        LinearLayout.LayoutParams vrl = new LinearLayout.LayoutParams(-1, -2);
        vrl.topMargin = Ui.dp(6);
        autoCard.addView(vr, vrl);

        a.addDock(view, -1);
        refresh();
    }

    private TextView dimToggle, dimLevel, videoState;
    private TextView hlToggle, hlNote, hlDayLevel, hlNightLevel;
    private LinearLayout autoSeg;

    void updates(String version, boolean waiting) {
        updates.setText((waiting ? "●  " : "") + "Updates · " + version);
        updates.setVisibility(View.VISIBLE);
    }

    void updateUnavailable() {
        status.setText("Park, end calls and enable Usage access in Set Up to check safely.");
    }

    private TextView pill(String label) {
        TextView b = Ui.text(a, 15, Ui.WHITE, Ui.MED);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setBackground(new Ui.Glass(Ui.dp(20), 0x40FFFFFF));
        b.setClickable(true);
        Ui.pressable(b);
        return b;
    }
    private Swatch[] swatches;

    /** A round preview of one wallpaper (a tiny copy of it, drawn once); a white ring marks the one in use. */
    private static final class Swatch extends View {
        final int style;
        android.graphics.Bitmap thumb;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path clip = new android.graphics.Path();

        Swatch(android.content.Context c, int style) {
            super(c);
            this.style = style;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dp(3));
            ring.setColor(0xFFFFFFFF);
        }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            if (style == Ui.WALL_PHOTO && !Ui.hasCustomWallpaper(getContext())) {     // nothing set yet: a "+" to go and pick one
                ring.setColor(0x40FFFFFF);
                ring.setStrokeWidth(Ui.dp(1.5f));
                c.drawCircle(s / 2f, s / 2f, s / 2f - Ui.dp(2), ring);
                ring.setStrokeWidth(Ui.dp(2.5f));
                ring.setColor(0xCCFFFFFF);
                float k = s * 0.18f;
                c.drawLine(s / 2f - k, s / 2f, s / 2f + k, s / 2f, ring);
                c.drawLine(s / 2f, s / 2f - k, s / 2f, s / 2f + k, ring);
                return;
            }
            if (thumb == null) {
                int t = Math.round(s);
                thumb = style == Ui.WALL_PHOTO ? Ui.customWallpaper(getContext(), t * 2, t) : Ui.wallpaper(getContext(), t * 2, t, style);
                if (thumb == null) thumb = Ui.wallpaper(getContext(), t * 2, t, 0);
            }
            float r = s / 2f - Ui.dp(4);
            clip.reset();
            clip.addCircle(s / 2f, s / 2f, r, android.graphics.Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.drawBitmap(thumb, new android.graphics.Rect(thumb.getWidth() / 4, 0, thumb.getWidth() * 3 / 4, thumb.getHeight()),
                    new RectF(s / 2f - r, s / 2f - r, s / 2f + r, s / 2f + r), p);
            c.restore();
            boolean on = Ui.wallStyle(getContext()) == style;
            ring.setColor(on ? 0xFFFFFFFF : 0x40FFFFFF);
            ring.setStrokeWidth(on ? Ui.dp(3) : Ui.dp(1.5f));
            c.drawCircle(s / 2f, s / 2f, s / 2f - Ui.dp(2), ring);
        }
    }

    private LinearLayout.LayoutParams dimStepLp() {
        LinearLayout.LayoutParams l = MainActivity.sized(40, 40);
        l.leftMargin = Ui.dp(14);
        return l;
    }

    private TextView dimStep(String s, final int delta) {
        TextView b = Ui.text(a, 22, Ui.WHITE, Ui.REG);
        b.setGravity(Gravity.CENTER);
        b.setText(s);
        b.setBackground(new Ui.Glass(Ui.dp(20), 0x40FFFFFF));
        b.setClickable(true);
        Ui.pressable(b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { NightDim n = NightDim.get(a); n.setNightBrightness(n.nightBrightness() + delta); refresh(); }
        });
        return b;
    }

    /** One logical brightness level row (day or night) with -/+ buttons, stepped by 5%. */
    private TextView levelRow(LinearLayout parent, String label, final boolean night, int topDp) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = Ui.text(a, 16, Ui.WHITE, Ui.REG);
        l.setText(label);
        r.addView(l, MainActivity.lp(0, -2, 1));
        r.addView(levelStep("\u2212", night, -5), MainActivity.sized(36, 36));
        TextView val = Ui.text(a, 16, Ui.WHITE, Ui.MED);
        val.setGravity(Gravity.CENTER);
        r.addView(val, MainActivity.sized(78, -2));
        r.addView(levelStep("+", night, 5), MainActivity.sized(36, 36));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = Ui.dp(topDp);
        parent.addView(r, rl);
        return val;
    }

    private TextView levelStep(String s, final boolean night, final int delta) {
        TextView b = Ui.text(a, 20, Ui.WHITE, Ui.REG);
        b.setGravity(Gravity.CENTER);
        b.setText(s);
        b.setBackground(new Ui.Glass(Ui.dp(18), 0x40FFFFFF));
        b.setClickable(true);
        Ui.pressable(b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                NightDim n = NightDim.get(a);
                if (night) n.setNightBrightness(n.nightBrightness() + delta);
                else n.setDayBrightness(n.dayBrightness() + delta);
                refresh();
            }
        });
        return b;
    }

    private TextView segment(String label, final int src) {
        TextView t = Ui.text(a, 15, Ui.WHITE, Ui.MED);
        t.setGravity(Gravity.CENTER);
        t.setText(label);
        t.setClickable(true);
        Ui.pressable(t, 0.96f);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (Theme.mode == Theme.AUTO) { Theme.setSource(src); refresh(); } }
        });
        return t;
    }

    /** "Dark Mode starts   (−)  7:00 PM  (+)" with 15-minute steps. */
    private TextView timeRow(LinearLayout parent, String label, final boolean darkRow) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = Ui.text(a, 16, Ui.WHITE, Ui.REG);
        l.setText(label);
        r.addView(l, MainActivity.lp(0, -2, 1));
        TextView minus = stepButton("\u2212", darkRow, -15);
        r.addView(minus, MainActivity.sized(40, 40));
        TextView val = Ui.text(a, 17, Ui.WHITE, Ui.MED);
        val.setGravity(Gravity.CENTER);
        r.addView(val, MainActivity.sized(96, -2));
        r.addView(stepButton("+", darkRow, 15), MainActivity.sized(40, 40));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = Ui.dp(6);
        parent.addView(r, p);
        return val;
    }

    private TextView stepButton(String s, final boolean darkRow, final int delta) {
        TextView b = Ui.text(a, 24, Ui.WHITE, Ui.REG);
        b.setGravity(Gravity.CENTER);
        b.setText(s);
        b.setBackground(new Ui.Glass(Ui.dp(23), 0x40FFFFFF));
        b.setClickable(true);
        Ui.pressable(b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (Theme.mode != Theme.AUTO) return;
                if (darkRow) Theme.setSchedule(Theme.darkStart + delta, Theme.lightStart);
                else Theme.setSchedule(Theme.darkStart, Theme.lightStart + delta);
                refresh();
            }
        });
        return b;
    }

    private static String clock(long ms) { return new SimpleDateFormat("h:mm a", Locale.US).format(new Date(ms)); }

    private static String minutes(int m) {
        int h = m / 60, mm = m % 60;
        return String.format(Locale.US, "%d:%02d %s", h % 12 == 0 ? 12 : h % 12, mm, h < 12 ? "AM" : "PM");
    }

    /** Updates every label and highlight from the current Theme state. */
    /** A new picture came from Glass Walls: redraw the "photo" preview and the ring. */
    void wallpaperChanged() {
        if (swatches == null) return;
        for (Swatch s : swatches) { if (s.style == Ui.WALL_PHOTO) s.thumb = null; s.invalidate(); }
    }

    void refresh() {
        if (videoState != null) {
            java.io.File v = Welcome.userVideo();
            videoState.setText(CarPick.now(a));
        }
        if (dimToggle != null) {
            NightDim n = NightDim.get(a);
            boolean on = n.enabled();
            dimToggle.setText(on ? "On" : "Off");
            Ui.fill(dimToggle, Ui.dp(20), on ? 0xFF34C759 : 0x40FFFFFF);
            dimLevel.setText(NightDim.label(n.nightBrightness()));      // night brightness
            if (!n.canWrite()) dimLevel.setText("—");
            if (hlToggle != null) {
                boolean avail = n.headlightAvailable(), hlOn = n.headlightEnabled();
                hlToggle.setText(hlOn ? "On" : "Off");
                Ui.fill(hlToggle, Ui.dp(20), hlOn ? 0xFF34C759 : 0x40FFFFFF);
                Ui.enable(hlToggle, avail || hlOn);
                if (!avail) hlNote.setText("No vehicle headlight signal on this unit");
                else if (!hlOn) hlNote.setText("Lights " + (n.headlightNight() ? "ON (parking)" : "OFF (daytime)")
                        + " \u00B7 turn on to follow the vehicle lights");
                else hlNote.setText("Lights " + (n.headlightNight() ? "ON \u00B7 using night brightness" : "OFF \u00B7 using day brightness"));
                String dw = n.canWrite() ? NightDim.label(n.dayBrightness()) : "—";
                String nw = n.canWrite() ? NightDim.label(n.nightBrightness()) : "—";
                hlDayLevel.setText(dw);
                hlNightLevel.setText(nw);
            }
        }
        long now = System.currentTimeMillis();
        for (Option o : options) o.set(o.mode == Theme.mode);
        boolean auto = Theme.mode == Theme.AUTO;
        if (Theme.mode == Theme.LIGHT) status.setText("Always Light");
        else if (Theme.mode == Theme.DARK) status.setText("Always Dark");
        else if (Theme.overriding()) status.setText((Theme.overrideDark ? "Dark" : "Light") + " until " + clock(Theme.overrideUntil) + ", then Automatic again");
        else status.setText((Theme.dark ? "Dark until " : "Light until ") + clock(Theme.nextAutoChange(now)));
        back.setVisibility(Theme.overriding() ? View.VISIBLE : View.GONE);

        // Only the automatic schedule is disabled outside Automatic; headlight controls and the Start Screen row
        // below stay fully visible and usable, and the card itself never fades.
        autoCard.setAlpha(1f);
        float autoAlpha = auto ? 1f : 0.45f;
        autoSeg.setAlpha(autoAlpha);
        info.setAlpha(autoAlpha);
        scheduleHead.setAlpha(autoAlpha);
        darkTime.setAlpha(autoAlpha);
        lightTime.setAlpha(autoAlpha);
        autoNote.setVisibility(auto ? View.GONE : View.VISIBLE);
        boolean sun = Theme.source == Theme.SRC_SUN;
        Ui.fill(segSun, Ui.dp(11), sun ? 0x4DFFFFFF : 0);
        Ui.fill(segCustom, Ui.dp(11), sun ? 0 : 0x4DFFFFFF);
        long[] st = Theme.todaySun();
        if (sun && st != null) info.setText("Sunrise " + clock(st[0]) + " \u00B7 Sunset " + clock(st[1]));
        else if (sun) info.setText("Location unavailable \u2014 using the schedule below");
        else info.setText("Dark " + minutes(Theme.darkStart) + " to " + minutes(Theme.lightStart) + " every day");
        scheduleHead.setText(sun ? "SCHEDULE WITHOUT LOCATION" : "SCHEDULE");
        darkTime.setText(minutes(Theme.darkStart));
        lightTime.setText(minutes(Theme.lightStart));
        Theme.apply(view, false, true);
    }

    /** One preview card with its label and selection circle. */
    private final class Option {
        final int mode;
        final LinearLayout box;
        final Preview preview;
        final Check check;

        Option(Context c, final int mode, String name) {
            this.mode = mode;
            box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setClickable(true);
            Ui.pressable(box);
            box.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { Theme.setMode(mode); refresh(); } });
            preview = new Preview(c, mode);
            box.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
            TextView l = Ui.text(c, 18, Ui.WHITE, Ui.MED);
            l.setText(name);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-2, -2);
            ll.topMargin = Ui.dp(12);
            box.addView(l, ll);
            check = new Check(c);
            LinearLayout.LayoutParams cl = MainActivity.sized(30, 30);
            cl.topMargin = Ui.dp(10);
            box.addView(check, cl);
            box.setContentDescription(name);
        }

        void set(boolean on) { preview.selected = on; check.on = on; preview.invalidate(); check.invalidate(); box.setSelected(on); }
    }

    /** Small drawn screen: light, dark, or half and half for Automatic. */
    private static final class Preview extends View {
        final int mode;
        boolean selected;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Preview(Context c, int mode) { super(c); this.mode = mode; }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Ui.dp(16), in = Ui.dp(4);
            RectF box = new RectF(in, in, w - in, h - in);
            Path clip = new Path();
            clip.addRoundRect(box, r, r, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            if (mode == Theme.AUTO) {
                c.save(); c.clipRect(0, 0, w / 2f, h); screen(c, box, false); c.restore();
                c.save(); c.clipRect(w / 2f, 0, w, h); screen(c, box, true); c.restore();
            } else screen(c, box, mode == Theme.DARK);
            c.restore();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(selected ? Ui.dp(3) : Math.max(1, Ui.dp(1)));
            p.setColor(selected ? Theme.accent() : Theme.edge() | 0x30000000);
            c.drawRoundRect(box, r, r, p);
            p.setStyle(Paint.Style.FILL);
        }

        private void screen(Canvas c, RectF b, boolean dark) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(dark ? 0xFF000000 : 0xFFF2F2F7);
            c.drawRect(b, p);
            float pad = b.width() * 0.1f, cw = b.width() - pad * 2;
            RectF card = new RectF(b.left + pad, b.top + pad, b.left + pad + cw, b.top + pad + b.height() * 0.42f);
            p.setColor(dark ? 0xFF2C2C2E : 0xFFFFFFFF);
            c.drawRoundRect(card, Ui.dp(10), Ui.dp(10), p);
            p.setColor(dark ? 0xFFFFFFFF : 0xFF000000);
            c.drawRoundRect(new RectF(card.left + pad * 0.6f, card.top + pad * 0.7f, card.left + cw * 0.6f, card.top + pad * 0.7f + Ui.dp(7)), Ui.dp(4), Ui.dp(4), p);
            p.setColor(0xFF8E8E93);
            c.drawRoundRect(new RectF(card.left + pad * 0.6f, card.top + pad * 1.6f, card.left + cw * 0.42f, card.top + pad * 1.6f + Ui.dp(6)), Ui.dp(3), Ui.dp(3), p);
            p.setColor(dark ? 0xFF0A84FF : 0xFF007AFF);
            float y = card.bottom + pad, s = Math.min(b.height() * 0.2f, cw / 5f);
            for (int i = 0; i < 4; i++) {
                float x = b.left + pad + i * (cw - s) / 3f;
                c.drawRoundRect(new RectF(x, y, x + s, y + s), s * 0.25f, s * 0.25f, p);
                p.setColor(i % 2 == 0 ? 0xFF30D158 : 0xFFFF9F0A);
            }
        }
    }

    /** iOS selection circle: filled blue with a tick, or an empty ring. */
    private static final class Check extends View {
        boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Check(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()), cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (on) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Theme.accent());
                c.drawCircle(cx, cy, s / 2f, p);
                float g = s * 0.62f;
                Glyphs.draw(c, Glyphs.CHECK, cx - g / 2f, cy - g / 2f, g, 0xFFFFFFFF);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1, Ui.dp(2)));
                p.setColor(Theme.text2());
                c.drawCircle(cx, cy, s / 2f - Ui.dp(1), p);
            }
        }
    }
}
