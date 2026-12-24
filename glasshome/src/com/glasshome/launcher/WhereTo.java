package com.glasshome.launcher;

import android.location.Location;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * "Where to?": a glass sheet with a search box (Glass Home's own keyboard), recent places, and results with their
 * distance from you. Picking one draws the route on the nav page's map and starts Google Maps' guidance there too.
 */
final class WhereTo {
    private static final int BLUE = 0xFF0A84FF, SUB = 0x99EBEBF5;
    private final MainActivity a;
    private final FrameLayout root;
    private FrameLayout overlay;
    private EditText field;
    private LinearLayout list;
    private TextView status;
    private GlassKeyboard keys;
    private int seq;                                            // newest request wins; stale answers are dropped

    WhereTo(MainActivity a, FrameLayout root) { this.a = a; this.root = root; }

    boolean showing() { return overlay != null; }

    void show() {
        if (overlay != null) return;
        overlay = new FrameLayout(a);
        overlay.setBackgroundColor(0xA6000000);
        overlay.setClickable(true);

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(new Ui.Glass(Ui.dp(28), 0xF51C1C1E));
        panel.setPadding(Ui.dp(22), Ui.dp(16), Ui.dp(22), Ui.dp(12));
        panel.setClickable(true);
        panel.setElevation(Ui.dp(20));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(a, 24, Ui.WHITE, Ui.BOLD);
        t.setText("Where to?");
        head.addView(t, MainActivity.lp(0, -2, 1));
        if (RouteHub.dest != null) {
            TextView end = Ui.text(a, 17, 0xFFFF453A, Ui.SEMI);
            end.setText("End Route");
            end.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
            end.setClickable(true);
            Ui.pressable(end, 0.93f);
            end.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { RouteHub.end(); close(); } });
            head.addView(end);
        }
        TextView cancel = Ui.text(a, 18, BLUE, Ui.SEMI);
        cancel.setText("Cancel");
        cancel.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(4), Ui.dp(10));
        cancel.setClickable(true);
        Ui.pressable(cancel, 0.93f);
        cancel.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { close(); } });
        head.addView(cancel);
        panel.addView(head, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout box = new LinearLayout(a);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(new Ui.Glass(Ui.dp(14), 0xFF2C2C2E));
        box.setPadding(Ui.dp(14), 0, Ui.dp(8), 0);
        Ui.GlyphView mag = new Ui.GlyphView(a, Glyphs.SEARCH, 0x99FFFFFF);
        box.addView(mag, MainActivity.sized(24, 24));
        field = new EditText(a);
        field.setBackground(null);
        field.setTextColor(Ui.WHITE);
        field.setHintTextColor(0x66EBEBF5);
        field.setHint("Search a place, shop or address");
        field.setTypeface(Ui.REG);
        field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(19));
        field.setSingleLine(true);
        field.setPadding(Ui.dp(10), Ui.dp(12), 0, Ui.dp(12));
        Ui.pressable(field, 0.99f);
        box.addView(field, MainActivity.lp(0, -2, 1));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = Ui.dp(10);
        panel.addView(box, bl);

        // Nearby: petrol, food, ATM... -- along your route when one is on, else around you
        android.widget.HorizontalScrollView chipsSv = new android.widget.HorizontalScrollView(a);
        chipsSv.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(a);
        for (int i = 0; i < RouteHub.NEARBY.length; i++) {
            final int kind = i;
            TextView chip = Ui.text(a, 17, Ui.WHITE, Ui.MED);
            chip.setText(RouteHub.NEARBY[i][0]);
            chip.setEllipsize(null);
            chip.setBackground(new Ui.Glass(Ui.dp(20), 0xFF2C2C2E));
            chip.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
            chip.setClickable(true);
            Ui.pressable(chip);
            chip.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { nearby(kind); } });
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
            cl.rightMargin = Ui.dp(8);
            chips.addView(chip, cl);
        }
        chipsSv.addView(chips);
        LinearLayout.LayoutParams csl = new LinearLayout.LayoutParams(-1, -2);
        csl.topMargin = Ui.dp(10);
        panel.addView(chipsSv, csl);

        status = Ui.text(a, 14, SUB, Ui.MED);
        status.setPadding(Ui.dp(6), Ui.dp(10), 0, Ui.dp(2));
        panel.addView(status);
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ScrollView.LayoutParams(-1, -2));
        panel.addView(sv, MainActivity.lp(-1, 0, 1));

        keys = new GlassKeyboard(a);
        int kb = keys.totalHeight() - Ui.dp(70);                 // the keyboard's visible tray
        int sw = a.getResources().getDisplayMetrics().widthPixels, sh = a.getResources().getDisplayMetrics().heightPixels;
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(Math.min(sw - Ui.dp(48), Ui.dp(900)), sh - kb - Ui.dp(30),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pl.topMargin = Ui.dp(14);
        overlay.addView(panel, pl);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        keys.attach(field, "Search", new Runnable() { @Override public void run() { search(); } });
        keys.showIn(overlay);
        field.requestFocus();
        field.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (overlay != null) keys.showIn(overlay); } });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int af) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable e) {
                field.removeCallbacks(suggest);
                seq++;
                String q = e.toString().trim();
                if (q.length() == 0) showRecents();
                else if (q.length() < 3) {
                    status.setText("Type at least 3 letters for suggestions");
                    list.removeAllViews();
                } else {
                    field.postDelayed(suggest, 450);                 // suggestions as you type
                }
            }
        });
        showRecents();
        overlay.setAlpha(0f);
        overlay.animate().alpha(1f).setDuration(180).start();
    }

    void close() {
        final FrameLayout o = overlay;
        if (o == null) return;
        overlay = null;
        cancelPending();
        if (keys != null) keys.hide();
        // Remove at once rather than fading: picking a destination starts Google Maps in the same tap, and a fade
        // that is paused while Glass Home is in the background could leave the sheet (and its keyboard) on screen
        // over the nav page when it comes back.
        o.animate().cancel();
        o.setVisibility(View.GONE);
        root.removeView(o);
    }

    private void showRecents() {
        List<RouteHub.Place> r = RouteHub.recents(a);
        status.setText(r.isEmpty() ? "Type a place and press Search" : "RECENT");
        fill(r);
    }

    /** Clears a stale list if the sheet is closed while a request is still out. */
    void cancelPending() {
        if (field != null) field.removeCallbacks(suggest);
        seq++;
    }

    private final Runnable suggest = new Runnable() {
        @Override public void run() {
            if (overlay == null || field == null) return;
            final String q = field.getText().toString().trim();
            if (q.length() < 3) return;
            final int my = ++seq;
            status.setText("Suggestions\u2026");
            RouteHub.suggest(q, new RouteHub.Found() {
                @Override public void onFound(List<RouteHub.Place> places, String error) {
                    if (overlay == null || my != seq || !q.equals(field.getText().toString().trim())) return;
                    if (error != null) status.setText(error);
                    else if (places.isEmpty()) status.setText("No suggestions \u2014 press Search to look further");
                    else status.setText("SUGGESTIONS");
                    fill(places);
                }
            });
        }
    };

    private boolean asStops;

    private void nearby(int kind) {
        field.removeCallbacks(suggest);
        final int my = ++seq;
        boolean along = RouteHub.active() && RouteHub.snapped != null;
        String what = RouteHub.NEARBY[kind][0].replaceAll("^\\S+\\s+", "");
        status.setText((along ? what + " along your route\u2026" : what + " near you\u2026").toUpperCase(Locale.US));
        list.removeAllViews();
        RouteHub.nearby(kind, new RouteHub.Found() {
            @Override public void onFound(List<RouteHub.Place> places, String error) {
                if (overlay == null || my != seq) return;
                boolean along = !places.isEmpty() && places.get(0).ahead >= 0;
                status.setText(error != null ? error : along ? "ALONG YOUR ROUTE \u2014 TAP TO ADD A STOP" : "NEAR YOU");
                asStops = along && RouteHub.dest != null;
                fill(places);
                asStops = false;
            }
        });
    }

    private void search() {
        field.removeCallbacks(suggest);
        final String q = field.getText().toString().trim();
        if (q.length() < 2) {
            status.setText("Type at least 2 letters to search");
            return;
        }
        final int my = ++seq;
        status.setText("Searching\u2026");
        list.removeAllViews();
        RouteHub.search(q, new RouteHub.Found() {
            @Override public void onFound(List<RouteHub.Place> places, String error) {
                if (overlay == null || my != seq || !q.equals(field.getText().toString().trim())) return;
                if (error != null) status.setText(error);
                else if (places.isEmpty()) status.setText("No places found \u2014 try a different name");
                else status.setText("RESULTS");
                fill(places);
            }
        });
    }

    private void fill(List<RouteHub.Place> places) {
        list.removeAllViews();
        Location me = LiveMap.lastLocation();
        for (final RouteHub.Place p : places) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(6), Ui.dp(10), Ui.dp(6), Ui.dp(10));
            row.setMinimumHeight(Ui.dp(64));
            Ui.GlyphView pin = new Ui.GlyphView(a, Glyphs.NAV, 0xFFFFFFFF);
            pin.setBackground(new Ui.Glass(Ui.dp(20), 0xFFFF3B30));
            pin.scale = 0.5f;
            row.addView(pin, MainActivity.sized(40, 40));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(LinearLayout.VERTICAL);
            tx.setPadding(Ui.dp(14), 0, Ui.dp(10), 0);
            TextView n = Ui.text(a, 19, Ui.WHITE, Ui.MED);
            n.setText(p.name);
            tx.addView(n);
            if (p.detail != null && !p.detail.isEmpty()) {
                TextView d = Ui.text(a, 14, SUB, Ui.REG);
                d.setText(p.detail);
                tx.addView(d);
            }
            row.addView(tx, MainActivity.lp(0, -2, 1));
            if (p.ahead >= 0) {                                    // along the route: how far ahead on it
                TextView km = Ui.text(a, 16, SUB, Ui.MED);
                km.setText(p.ahead < 1000 ? "in " + Math.round(p.ahead / 50) * 50 + " m" : String.format(Locale.US, "in %.0f km", p.ahead / 1000));
                row.addView(km);
            } else if (me != null) {
                double m = RouteHub.meters(new double[]{me.getLatitude(), me.getLongitude()}, new double[]{p.lat, p.lon});
                TextView km = Ui.text(a, 16, SUB, Ui.MED);
                km.setText(m < 1000 ? Math.round(m) + " m" : String.format(Locale.US, m < 100_000 ? "%.1f km" : "%.0f km", m / 1000));
                row.addView(km);
            }
            row.setClickable(true);
            Ui.pressable(row);
            final boolean stop = asStops;
            if (stop) {
                TextView add = Ui.text(a, 16, BLUE, Ui.SEMI);
                add.setText("  Add stop");
                row.addView(add);
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    close();
                    if (stop) RouteHub.addStop(a, p);            // on the way: through it, then on to the destination
                    else RouteHub.go(a, p, true);               // our route on the map + Google Maps' voice to the same place
                }
            });
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
            View line = new View(a);
            line.setBackgroundColor(0x33545458);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(1)));
            ll.leftMargin = Ui.dp(60);
            list.addView(line, ll);
        }
    }
}
