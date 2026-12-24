package com.glasshome.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Both surfaces are ordinary launcher children, never system windows or overlays over other apps. */
final class UpdateScreen {
    private final MainActivity a;
    private final Updates updates;
    private final AppearanceScreen appearance;
    private Prompt card;
    private FrameLayout sheet;
    private View installRow;
    private TextView installed, notes, status, check, action, cancel;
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

    /** Words with the theme's own switch behind them (Android's old one looked nothing like the rest). */
    private View switchRow(String words, boolean on, Toggle.Changed changed) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = label(16);
        t.setText(words);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(t, MainActivity.lp(0, -2, 1));
        Toggle s = new Toggle(a, on, words).onChange(changed);
        s.setPadding(Ui.dp(14), Ui.dp(7), 0, Ui.dp(7));                 // switch 58x34, finger area 72x48
        row.addView(s, MainActivity.sized(72, 48));
        return row;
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

    /** The parked reminder, drawn like the Gearware page so text never stacks or sits on black. */
    private void makeCard() {
        card = new Prompt();
        card.setVisibility(View.GONE);
        a.rootView().addView(card, new FrameLayout.LayoutParams(-1, -1));
    }

    /** One canvas. Laid out on 1280 x 720 and scaled, with the same blue as Gearware. */
    private final class Prompt extends View {
        private static final int GREY = 0xFFA9B8CE, BLUE = 0xFF0A66FF;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF later = new RectF(), update = new RectF(), notesBox = new RectF(), logoBox = new RectF();
        private final Bitmap logo = Gearware.logo(a);
        private final TextPaint notesPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private String version = "", notesText = "";
        private StaticLayout body;
        private int bodyWidth;
        private float bodySize, scroll, maxScroll, downY, downScroll;
        private boolean dragging;
        private int pressed;
        private final Motion.Press press = new Motion.Press();

        Prompt() {
            super(a);
            setWillNotDraw(false);
            setClickable(true);
            setBackgroundColor(0xFF0E2248);
        }

        void offer(String ver, String notes) {
            version = ver == null ? "" : ver;
            notesText = notes == null ? "" : notes;
            body = null;
            scroll = 0;
            setContentDescription("Please update. iPad Theme " + version
                    + (notesText.length() == 0 ? "" : ". What's in this update. " + notesText));
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w < 2 || h < 2) return;
            if (press.step()) postInvalidateOnAnimation();
            Gearware.background(c, w, h, paint);
            float u = Math.min(w / Fit.BASE_W, h / Fit.BASE_H);
            float left = (w - Fit.BASE_W * u) / 2f, top = (h - Fit.BASE_H * u) / 2f;
            float col = 880 * u, x = left + (Fit.BASE_W * u - col) / 2f;
            float y = top + 32 * u;
            paint.setShader(null);
            paint.setAlpha(255);
            if (logo != null) {
                float lw = 460 * u, lh = lw * logo.getHeight() / Math.max(1, logo.getWidth());
                if (lh > 118 * u) { lh = 118 * u; lw = lh * logo.getWidth() / Math.max(1, logo.getHeight()); }
                logoBox.set(x + (col - lw) / 2f, y, x + (col + lw) / 2f, y + lh);
                c.drawBitmap(logo, null, logoBox, paint);
                y = logoBox.bottom + 18 * u;
            }
            y = line(c, "Please update", x, y, col, 36 * u, Ui.D_BOLD, 0xFFFFFFFF) + 8 * u;
            y = line(c, "iPad Theme " + version + " is ready", x, y, col, 20 * u, Ui.REG, GREY) + 20 * u;
            float btnH = 64 * u, btnTop = top + Fit.BASE_H * u - 32 * u - btnH;
            if (notesText.length() > 0) {
                y = line(c, "What's in this update", x, y, col, 24 * u, Ui.D_BOLD, 0xFFFFFFFF) + 12 * u;
                float notesH = btnTop - 20 * u - y;
                if (notesH > 8) notes(c, x, y, col, notesH, 20 * u);
            }
            float btnW = 250 * u, gap = 18 * u, pair = btnW * 2 + gap, bx = x + (col - pair) / 2f;
            later.set(bx, btnTop, bx + btnW, btnTop + btnH);
            update.set(bx + btnW + gap, btnTop, bx + pair, btnTop + btnH);
            pill(c, later, "Later", false, press.of(1), u);
            pill(c, update, "Update", true, press.of(2), u);
        }

        private void notes(Canvas c, float x, float y, float width, float height, float size) {
            int pixels = Math.max(1, Math.round(width));
            if (body == null || bodyWidth != pixels || Math.abs(bodySize - size) > 0.5f) {
                notesPaint.setTypeface(Ui.REG);
                notesPaint.setTextSize(size);
                notesPaint.setColor(GREY);
                body = new StaticLayout(notesText, notesPaint, pixels, Layout.Alignment.ALIGN_NORMAL, 1.15f, size * 0.2f, false);
                bodyWidth = pixels;
                bodySize = size;
                maxScroll = Math.max(0, body.getHeight() - height);
                if (scroll > maxScroll) scroll = maxScroll;
            }
            notesBox.set(x, y, x + width, y + height);
            c.save();
            c.clipRect(notesBox);
            c.translate(x, y - scroll);
            body.draw(c);
            c.restore();
        }

        private float line(Canvas c, String s, float x, float y, float w, float size, android.graphics.Typeface face, int color) {
            paint.setTypeface(face);
            paint.setTextSize(size);
            paint.setColor(color);
            paint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float baseline = y - fm.ascent;
            c.drawText(s, x + w / 2f, baseline, paint);
            return baseline + fm.descent;
        }

        private void pill(Canvas c, RectF box, String label, boolean main, float down, float u) {
            c.save();
            c.scale(1f - 0.05f * down, 1f - 0.05f * down, box.centerX(), box.centerY());
            paint.setColor(main ? Motion.mix(BLUE, 0xFF084FC4, down) : Motion.mix(0x2EFFFFFF, 0x59FFFFFF, down));
            c.drawRoundRect(box, box.height() / 2f, box.height() / 2f, paint);
            paint.setTypeface(Ui.MED);
            paint.setTextSize(22 * u);
            paint.setColor(0xFFFFFFFF);
            paint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = paint.getFontMetrics();
            c.drawText(label, box.centerX(), box.centerY() - (fm.ascent + fm.descent) / 2f, paint);
            c.restore();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = later.contains(x, y) ? 1 : update.contains(x, y) ? 2 : 0;
                    if (pressed != 0) press.down(pressed);
                    dragging = pressed == 0 && notesBox.contains(x, y) && maxScroll > 0;
                    downY = y;
                    downScroll = scroll;
                    invalidate();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) {
                        scroll = Math.max(0f, Math.min(maxScroll, downScroll + (downY - y)));
                        invalidate();
                    } else if (pressed == 1 && !later.contains(x, y) || pressed == 2 && !update.contains(x, y)) {
                        pressed = 0;
                        press.up();
                        invalidate();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    int was = pressed;
                    pressed = 0;
                    press.up();
                    dragging = false;
                    if (was == 1 && later.contains(x, y)) updates.postpone();
                    else if (was == 2 && update.contains(x, y)) updates.update();
                    invalidate();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    pressed = 0;
                    press.up();
                    dragging = false;
                    invalidate();
                    break;
                default: break;
            }
            return true;
        }
    }

    private static final long SETTLE_MS = 2500;
    private long wantSince = -1, unsafeSince = -1;
    private final Runnable recheck = new Runnable() { @Override public void run() { visibility(); } };
    /** Last painted values: rewriting the same text / toggling GONE makes the sheet glitter. */
    private String paintedMeta = "", paintedBody = "", paintedStatus = "", paintedCancel = "";
    private boolean paintedBusy, paintedChecking, paintedOffer, paintedPerm, paintedBadge;

    boolean prompting() { return card != null && card.getVisibility() == View.VISIBLE; }

    boolean showing() { return sheet != null; }

    void visibility() {
        if (card != null) {
            boolean visible = !showing() && updates.remind() && a.updateHome() && a.updateSafe();
            boolean now = card.getVisibility() == View.VISIBLE;
            long t = android.os.SystemClock.elapsedRealtime();
            if (!visible) { wantSince = -1; if (now) card.setVisibility(View.GONE); }
            else if (!now) {
                // comes up only after it has been fine to show for a moment, so a passing state can't flash it in
                if (wantSince < 0) { wantSince = t; card.postDelayed(recheck, SETTLE_MS + 100); }
                else if (t - wantSince >= SETTLE_MS) { wantSince = -1; card.setVisibility(View.VISIBLE); }
            }
        }
        if (sheet != null) {
            long t = android.os.SystemClock.elapsedRealtime();
            if (!a.uiResumed() || !a.hasWindowFocus()) {
                unsafeSince = -1;
                if (sheet.getVisibility() != View.INVISIBLE) sheet.setVisibility(View.INVISIBLE);
            } else if (!a.updateSafe()) {
                // Wait a moment before closing: GPS wobble must not blink the sheet while Checking…
                if (unsafeSince < 0) {
                    unsafeSince = t;
                    sheet.postDelayed(recheck, SETTLE_MS + 100);
                } else if (t - unsafeSince >= SETTLE_MS) {
                    unsafeSince = -1;
                    updates.close();
                }
            } else {
                unsafeSince = -1;
                if (sheet.getVisibility() != View.VISIBLE) sheet.setVisibility(View.VISIBLE);
            }
        }
    }

    void close() {
        if (sheet != null) a.rootView().removeView(sheet);
        sheet = null;
        unsafeSince = -1;
        paintedMeta = paintedBody = paintedStatus = paintedCancel = "";
        paintedBusy = paintedChecking = paintedOffer = paintedPerm = paintedBadge = false;
    }

    private View hairline() {
        View line = new View(a);
        line.setBackgroundColor(0x33FFFFFF);
        return line;
    }

    void open() {
        if (showing()) return;
        if (!a.updateSafe()) {
            appearance.updateUnavailable();
            android.widget.Toast.makeText(a, "Updates open while the car is parked and no call is running.", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        paintedMeta = paintedBody = paintedStatus = paintedCancel = "";
        paintedBusy = paintedChecking = paintedOffer = paintedPerm = paintedBadge = false;
        sheet = new FrameLayout(a);
        sheet.setBackgroundColor(0x99000000);
        sheet.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { updates.close(); }
        });
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClickable(true);
        box.setBackground(new Ui.Glass(Ui.dp(28), 0xFA1C1C1E));
        box.setPadding(Ui.dp(24), Ui.dp(16), Ui.dp(24), Ui.dp(16));
        int screenW = a.getResources().getDisplayMetrics().widthPixels;
        int screenH = a.getResources().getDisplayMetrics().heightPixels;
        int boxW = Math.min(Ui.dp(760), Math.max(Ui.dp(320), screenW - Ui.dp(36)));
        int boxH = Math.min(Ui.dp(560), Math.max(Ui.dp(280), screenH - Ui.dp(28)));
        sheet.addView(box, new FrameLayout.LayoutParams(boxW, boxH, Gravity.CENTER));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = label(26);
        name.setText("Updates");
        name.setPadding(0, 0, 0, 0);
        head.addView(name, MainActivity.lp(0, -2, 1));
        head.addView(switchRow("Automatic", updates.automatic, new Toggle.Changed() {
            @Override public void to(boolean on) { updates.toggle(on); }
        }));
        box.addView(head);

        installed = label(15);
        installed.setTextColor(0xFFAEAEB2);
        installed.setPadding(0, Ui.dp(2), 0, Ui.dp(8));
        box.addView(installed);

        box.addView(hairline(), new LinearLayout.LayoutParams(-1, Ui.dp(1)));

        box.addView(switchRow("Count this unit (daily, no ID)", Ping.enabled(a), new Toggle.Changed() {
            @Override public void to(boolean on) { Ping.setEnabled(a, on); }
        }), new LinearLayout.LayoutParams(-1, -2));

        box.addView(hairline(), new LinearLayout.LayoutParams(-1, Ui.dp(1)));

        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setVerticalFadingEdgeEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        notes = label(16);
        notes.setTextColor(Ui.WHITE);
        notes.setSingleLine(false);
        notes.setEllipsize(null);
        notes.setLineSpacing(Ui.dp(2), 1.05f);
        notes.setPadding(0, Ui.dp(10), 0, Ui.dp(10));
        scroll.addView(notes, new ScrollView.LayoutParams(-1, -2));
        box.addView(scroll, MainActivity.lp(-1, 0, 1));

        installRow = a.setup.installRow(updates);
        installRow.setVisibility(View.INVISIBLE);
        box.addView(installRow);

        status = label(15);
        status.setTextColor(0xFFAEAEB2);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setMinHeight(Ui.dp(22));
        status.setPadding(0, Ui.dp(4), 0, Ui.dp(2));
        box.addView(status);

        bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, Ui.dp(8));
        barLp.bottomMargin = Ui.dp(8);
        box.addView(bar, barLp);

        LinearLayout controls = new LinearLayout(a);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        check = button("Check for updates", false, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.check(true); }
        });
        controls.addView(check, new LinearLayout.LayoutParams(0, Ui.dp(46), 1.4f));
        controls.addView(new View(a), MainActivity.sized(8, 1));
        cancel = button("Close", false, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.close(); }
        });
        controls.addView(cancel, new LinearLayout.LayoutParams(0, Ui.dp(46), 0.8f));
        controls.addView(new View(a), MainActivity.sized(8, 1));
        action = button("Update Now", true, new View.OnClickListener() {
            @Override public void onClick(View v) { updates.update(); }
        });
        // Keep the slot: GONE reflows the row and makes the sheet glitter.
        action.setVisibility(View.INVISIBLE);
        controls.addView(action, new LinearLayout.LayoutParams(0, Ui.dp(46), 1.1f));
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
        boolean waiting = info != null;
        if (waiting != paintedBadge || !showing()) {
            paintedBadge = waiting;
            appearance.updates(updates.version, waiting);
            a.updateBadge(waiting);
        }
        if (info != null) {
            if (card == null) makeCard();
            card.offer(info.version, info.notes);
        }
        if (!showing()) return;

        String date = updates.checked == 0 ? "Never" :
                new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(new Date(updates.checked));
        String meta = "Installed " + updates.version + "  ·  Last check " + date;
        if (!meta.equals(paintedMeta)) {
            paintedMeta = meta;
            installed.setText(meta);
        }

        String lead = updates.checking ? "Checking for a newer version…\n\n"
                : updates.checkFailed ? "Could not reach the update server. Stay on Wi-Fi and try Check again.\n\n"
                : info == null ? "You have the newest version.\n\n"
                : String.format(Locale.US, "New: iPad Theme %s   ·   %.1f MB\n\nWhat's new\n%s\n\n",
                info.version, info.bytes / 1048576.0, info.notes);
        String body = lead + FEATURES;
        if (!body.equals(paintedBody)) {
            paintedBody = body;
            notes.setText(body);
        }

        boolean busy = updates.progress >= 0;
        boolean checking = updates.checking;
        boolean offer = info != null;
        boolean perm = updates.needsPermission;
        if (busy != paintedBusy || checking != paintedChecking) {
            paintedBusy = busy;
            paintedChecking = checking;
            Ui.enable(check, !busy && !checking);
            check.setText(checking ? "Checking…" : "Check for updates");
        }
        if (perm != paintedPerm) {
            paintedPerm = perm;
            installRow.setVisibility(perm ? View.VISIBLE : View.INVISIBLE);
        }
        boolean showAction = offer && !busy && !checking && !perm;
        if (showAction != paintedOffer) {
            paintedOffer = showAction;
            action.setVisibility(showAction ? View.VISIBLE : View.INVISIBLE);
        }
        String cancelLabel = busy ? "Cancel" : "Close";
        if (!cancelLabel.equals(paintedCancel)) {
            paintedCancel = cancelLabel;
            cancel.setText(cancelLabel);
        }
        int barVis = busy ? View.VISIBLE : View.INVISIBLE;
        if (bar.getVisibility() != barVis) bar.setVisibility(barVis);
        if (busy) progress(updates.progress);
        else {
            String msg = updates.message == null ? "" : updates.message;
            if (!msg.equals(paintedStatus)) {
                paintedStatus = msg;
                status.setText(msg);
            }
        }
    }

    void progress(int percent) {
        if (!showing()) return;
        bar.setProgress(percent);
        String msg = percent == 100 ? "Verifying APK…" : "Downloading… " + percent + "%";
        if (!msg.equals(paintedStatus)) {
            paintedStatus = msg;
            status.setText(msg);
        }
    }
}
