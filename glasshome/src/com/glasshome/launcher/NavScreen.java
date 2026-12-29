package com.glasshome.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Nav tab, Apple Maps / CarPlay style. Left, big: the map (every road; the route ahead in blue when a destination was
 * picked in "Where to?"; you as a blue puck), with the trip summary on top and speed at the bottom. Right: the next
 * turn on CarPlay's green card (read from Google Maps' guidance, distance counting down metre by metre) and music.
 */
final class NavScreen {
    final LinearLayout view;
    private final MainActivity a;
    private final LinearLayout turnCard, idle, guiding, summary;
    private FrameLayout mapBox;
    private TextView mapsPill;
    private boolean visible;
    private final ImageView arrow, art;
    private final LaneStrip lanes;
    private final TextView limit;
    private final TextView dist, road, speed, title, artist, sumTitle, sumSub, sumNote, endBtn, whereBtn;
    private TextView idleNone, idleHow;
    private final MusicUi.PlayButton play;
    private boolean navigating;
    private String googleEta, googleTime, googleDist, googleDelay;
    private WhereTo whereTo;

    // the turn distance counts down metre by metre while a route is on; it wakes only when the next number is due
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!navigating) return;
            String d = NavHub.liveDistance();
            if (d != null && !d.contentEquals(dist.getText())) dist.setText(d);
            a.liveNavDist(d);
            lanesNow();
            dist.postDelayed(this, navPace(NavHub.nextChange()));
        }
    };

    NavScreen(MainActivity act) {
        a = act;
        view = new LinearLayout(a);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setClickable(true);
        view.addView(a.statusBar(), new LinearLayout.LayoutParams(-1, Ui.dp(64)));

        LinearLayout body = new LinearLayout(a);
        body.setPadding(Ui.dp(28), Ui.dp(4), Ui.dp(28), Ui.dp(14));
        view.addView(body, MainActivity.lp(-1, 0, 1));

        // ---------------- left (big): the map
        mapBox = new FrameLayout(a);
        mapBox.setBackground(new Ui.Glass(Ui.dp(28)));
        mapBox.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(28)); }
        });
        mapBox.setClipToOutline(true);
        body.addView(mapBox, MainActivity.lp(0, -1, 1.45f));
        mapBox.addView(new LiveMap(a), new FrameLayout.LayoutParams(-1, -1));

        // top: trip summary (destination \u00b7 time \u00b7 distance \u00b7 arrival) or "Where to?"
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams tpl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        tpl.setMargins(Ui.dp(14), Ui.dp(14), Ui.dp(14), 0);
        mapBox.addView(top, tpl);
        summary = new LinearLayout(a);
        summary.setOrientation(LinearLayout.HORIZONTAL);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setBackground(new Ui.Glass(Ui.dp(20), 0xE61C1C1E));
        summary.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(10), Ui.dp(10));
        LinearLayout st = new LinearLayout(a);
        st.setOrientation(LinearLayout.VERTICAL);
        summary.addView(st, MainActivity.lp(0, -2, 1));
        sumTitle = Ui.text(a, 20, Ui.WHITE, Ui.SEMI);
        sumTitle.setSingleLine(true);
        sumTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        st.addView(sumTitle);
        sumSub = Ui.text(a, 17, 0xE6FFFFFF, Ui.SEMI);
        sumSub.setSingleLine(false);
        sumSub.setMaxLines(2);
        LinearLayout.LayoutParams ssl = new LinearLayout.LayoutParams(-1, -2);
        ssl.topMargin = Ui.dp(2);
        st.addView(sumSub, ssl);
        sumNote = Ui.text(a, 12, 0x99EBEBF5, Ui.REG);
        sumNote.setSingleLine(false);
        sumNote.setMaxLines(2);
        LinearLayout.LayoutParams snl = new LinearLayout.LayoutParams(-1, -2);
        snl.topMargin = Ui.dp(2);
        st.addView(sumNote, snl);
        endBtn = smallPill("End", 0xFFFF3B30);
        endBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { RouteHub.end(); } });
        summary.addView(endBtn);
        top.addView(summary, MainActivity.lp(0, -2, 1));
        whereBtn = smallPill("\u2315  Where to?", 0xE61C1C1E);
        whereBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(18));
        whereBtn.setPadding(Ui.dp(22), Ui.dp(14), Ui.dp(22), Ui.dp(14));
        whereBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { where().show(); } });
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, -2);
        wl.leftMargin = Ui.dp(10);
        top.addView(whereBtn, wl);
        summary.setClickable(true);
        Ui.pressable(summary, 0.975f);
        summary.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { where().show(); } });

        // bottom: speed (left), Google Maps (right)
        LinearLayout bottom = new LinearLayout(a);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams bpl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bpl.setMargins(Ui.dp(14), 0, Ui.dp(14), Ui.dp(14));
        mapBox.addView(bottom, bpl);
        LinearLayout sp = new LinearLayout(a);
        sp.setGravity(Gravity.CENTER_VERTICAL);
        sp.setBackground(new Ui.Glass(Ui.dp(20), 0xE61C1C1E));
        sp.setPadding(Ui.dp(16), Ui.dp(6), Ui.dp(16), Ui.dp(6));
        speed = Ui.text(a, 34, Ui.WHITE, Ui.D_SEMI);
        speed.setEllipsize(null);
        speed.setText("--");
        sp.addView(speed);
        TextView kmh = Ui.text(a, 14, Ui.DIM, Ui.SEMI);
        kmh.setText("  km/h");
        sp.addView(kmh);
        bottom.addView(sp);
        // the road's speed limit (from OpenStreetMap, on Glass Home's route), like Google's round sign
        limit = Ui.text(a, 22, 0xFF111111, Ui.D_SEMI);
        limit.setGravity(Gravity.CENTER);
        limit.setEllipsize(null);
        android.graphics.drawable.GradientDrawable sign = new android.graphics.drawable.GradientDrawable();
        sign.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        sign.setColor(0xFFFFFFFF);
        sign.setStroke(Ui.dp(6), 0xFFE53935);
        limit.setBackground(sign);
        limit.setVisibility(View.GONE);
        LinearLayout.LayoutParams lml = MainActivity.sized(60, 60);
        lml.leftMargin = Ui.dp(10);
        bottom.addView(limit, lml);
        bottom.addView(new View(a), MainActivity.lp(0, 1, 1));
        // "Google Maps": the real Google Maps (traffic, its route, its voice) on the left, with Glass Home's turn card and
        // music floating on the right like this page. Stays the nav page until you tap Home on that panel.
        final TextView maps = smallPill("Google Maps", 0xE61C1C1E);
        mapsPill = maps;
        maps.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { MapsWindow.setOn(a, true); a.openMaps(); }
        });
        bottom.addView(maps);

        // ---------------- right: the next turn (green), music under it
        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rl = MainActivity.lp(0, -1, 1f);
        rl.leftMargin = Ui.dp(18);
        body.addView(right, rl);

        turnCard = new LinearLayout(a);
        turnCard.setOrientation(LinearLayout.VERTICAL);
        turnCard.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(14));
        // Compact guidance card: it takes only the height its text needs, leaving the bigger music player below.
        right.addView(turnCard, new LinearLayout.LayoutParams(-1, -2));
        guiding = new LinearLayout(a);
        guiding.setOrientation(LinearLayout.VERTICAL);
        turnCard.addView(guiding, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        guiding.addView(row, new LinearLayout.LayoutParams(-1, -2));
        arrow = new ImageView(a);
        arrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
        row.addView(arrow, MainActivity.sized(64, 64));
        dist = Ui.text(a, 42, Ui.WHITE, Ui.D_SEMI);
        dist.setEllipsize(null);
        LinearLayout.LayoutParams dl = MainActivity.lp(0, -2, 1);
        dl.leftMargin = Ui.dp(14);
        row.addView(dist, dl);
        lanes = new LaneStrip(a);
        lanes.setVisibility(View.GONE);
        LinearLayout.LayoutParams lnl = new LinearLayout.LayoutParams(-2, Ui.dp(40));
        lnl.topMargin = Ui.dp(6);
        guiding.addView(lanes, lnl);
        road = Ui.text(a, 20, Ui.WHITE, Ui.SEMI);
        road.setSingleLine(false);
        road.setMaxLines(3);
        LinearLayout.LayoutParams rdl = new LinearLayout.LayoutParams(-1, -2);
        rdl.topMargin = Ui.dp(4);
        guiding.addView(road, rdl);

        idle = new LinearLayout(a);
        idle.setOrientation(LinearLayout.VERTICAL);
        idle.setGravity(Gravity.CENTER);
        idle.setPadding(Ui.dp(8), Ui.dp(14), Ui.dp(8), Ui.dp(14));
        turnCard.addView(idle, new LinearLayout.LayoutParams(-1, -2));
        idleNone = Ui.text(a, 22, Ui.WHITE, Ui.SEMI);
        idleNone.setText("No Route");
        idle.addView(idleNone);
        idleHow = Ui.text(a, 14, Ui.DIM, Ui.REG);
        idleHow.setSingleLine(false);
        idleHow.setGravity(Gravity.CENTER);
        idleHow.setText("Tap \u201CWhere to?\u201D on the map,\nor start a route in Google Maps.");
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
        hl.topMargin = Ui.dp(8);
        idle.addView(idleHow, hl);

        // Music gets the larger card under the compact turn card: cover, title, artist, controls and the unit volume.
        LinearLayout mus = a.card(LinearLayout.VERTICAL, 18);
        mus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, 0, 1);
        ml.topMargin = Ui.dp(12);
        right.addView(mus, ml);
        LinearLayout mtop = new LinearLayout(a);
        mtop.setOrientation(LinearLayout.HORIZONTAL);
        mtop.setGravity(Gravity.CENTER_VERTICAL);
        mtop.setClickable(true);
        Ui.pressable(mtop, 0.985f);
        mtop.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.showMusicScreen(); } });
        mus.addView(mtop, new LinearLayout.LayoutParams(-1, -2));
        art = new ImageView(a);
        art.setContentDescription("Now Playing");
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(14)); }
        });
        art.setClipToOutline(true);
        mtop.addView(art, MainActivity.sized(96, 96));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams txl = MainActivity.lp(0, -2, 1);
        txl.leftMargin = Ui.dp(16);
        mtop.addView(tx, txl);
        TextView np = Ui.text(a, 11, 0x99EBEBF5, Ui.SEMI);
        np.setText("NOW PLAYING");
        np.setLetterSpacing(0.08f);
        tx.addView(np);
        title = Ui.text(a, 23, Ui.WHITE, Ui.SEMI);
        title.setSingleLine(false);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ttl = new LinearLayout.LayoutParams(-1, -2);
        ttl.topMargin = Ui.dp(3);
        tx.addView(title, ttl);
        artist = Ui.text(a, 17, Ui.DIM, Ui.REG);
        artist.setSingleLine(true);
        artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams atl = new LinearLayout.LayoutParams(-1, -2);
        atl.topMargin = Ui.dp(3);
        tx.addView(artist, atl);
        LinearLayout ctr = new LinearLayout(a);
        ctr.setGravity(Gravity.CENTER);
        MusicUi.RoundGlyph prev = new MusicUi.RoundGlyph(a, Glyphs.PREV);
        play = new MusicUi.PlayButton(a);
        MusicUi.RoundGlyph next = new MusicUi.RoundGlyph(a, Glyphs.NEXT);
        LinearLayout.LayoutParams cpl = MainActivity.sized(52, 52);
        ctr.addView(prev, cpl);
        LinearLayout.LayoutParams pl = MainActivity.sized(60, 60);
        pl.leftMargin = Ui.dp(14); pl.rightMargin = Ui.dp(14);
        ctr.addView(play, pl);
        ctr.addView(next, MainActivity.sized(52, 52));
        LinearLayout.LayoutParams ctl = new LinearLayout.LayoutParams(-1, -2);
        ctl.topMargin = Ui.dp(10);
        mus.addView(ctr, ctl);
        prev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.media(0); } });
        play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.media(1); } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.media(2); } });
        // The same horizontal volume line as the Home card and the Dock: steps the unit's real media volume.
        MusicUi.VolumeSlider vol = new MusicUi.VolumeSlider(a);
        vol.horizontal = true;
        vol.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { a.navVolume(f); }
            @Override public void onRelease() { a.volumeSliderReleased(); }
        });
        a.followVolume(vol);
        LinearLayout.LayoutParams vpl = new LinearLayout.LayoutParams(-1, Ui.dp(38));
        vpl.topMargin = Ui.dp(6);
        mus.addView(vol, vpl);

        a.addDock(view, 1);
        RouteHub.listener = new RouteHub.Listener() {
            @Override public void onRoute() {
                if (RouteHub.ownLead && navigating) { update(NavHub.current); return; }   // you picked another way: our card leads
                refreshSummary();
                if (RouteHub.active() && !navigating && !own) ownTick.run();
            }
        };
        update(NavHub.current);
    }

    // ------------------------------------------------------------ Glass Home's own turn-by-turn (no Google guidance)

    private final java.util.HashMap<String, Bitmap> icons = new java.util.HashMap<>();
    private boolean own;

    /** While Glass Home's route is on and Google Maps isn't guiding: the next turn, its distance and road, live. */
    private final Runnable ownTick = new Runnable() {
        @Override public void run() {
            dist.removeCallbacks(this);
            if (navigating || !RouteHub.active()) { if (own) { own = false; update(NavHub.current); } return; }
            boolean fresh = !own;
            own = true;
            guiding.setVisibility(View.VISIBLE);
            idle.setVisibility(View.GONE);
            if (!(turnCard.getBackground() instanceof GradientDrawable)) {
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF2E8B57, 0xFF1B5E3A});
                g.setCornerRadius(Ui.dp(22));
                turnCard.setBackground(g);
            }
            RouteHub.Step s = RouteHub.nextStep();
            String type = s == null ? "continue" : s.type, mod = s == null ? "straight" : s.modifier;
            String key = type + "|" + mod + "|" + (s == null ? 0 : s.exit);
            Bitmap b = icons.get(key);
            if (b == null) { b = maneuver(type, mod, s == null ? 0 : s.exit, Ui.dp(64)); icons.put(key, b); }
            if (fresh || b != ownArrow) { ownArrow = b; arrow.setImageBitmap(b); }
            double m = s == null ? RouteHub.remainingM() : Math.max(0, s.at - RouteHub.doneM);
            m = ownCount.step(m, NavHub.speedNow());
            String d = m < 1000 ? Math.round(m) + " m" : String.format(Locale.US, "%.1f km", m / 1000);
            if (!d.contentEquals(dist.getText())) dist.setText(d);
            String say = s == null ? "Continue to " + RouteHub.dest.name : s.say();
            if (!say.contentEquals(road.getText())) road.setText(say);
            lanesNow();
            dist.postDelayed(this, navPace(ownCount.next()));
        }
    };

    /** A clear white turn arrow, drawn (not a picture): straight, slight/normal/sharp left or right, U-turn, roundabout, arrive. */
    static Bitmap maneuver(String type, String mod, int exit, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        p.setStyle(android.graphics.Paint.Style.STROKE);
        p.setStrokeWidth(size * 0.12f);
        p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        float S = size;
        if (mod == null) mod = "";
        if (mod.contains("left")) c.scale(-1, 1, S / 2, 0);          // drawn for the right, mirrored for the left
        android.graphics.Path path = new android.graphics.Path();
        float ex, ey, dx, dy;                                         // arrow end and its direction
        if ("arrive".equals(type)) {
            p.setStyle(android.graphics.Paint.Style.FILL);
            c.drawCircle(S * 0.5f, S * 0.4f, S * 0.24f, p);
            path.moveTo(S * 0.3f, S * 0.52f); path.lineTo(S * 0.5f, S * 0.9f); path.lineTo(S * 0.7f, S * 0.52f); path.close();
            c.drawPath(path, p);
            p.setColor(0xFF1B5E3A);
            c.drawCircle(S * 0.5f, S * 0.4f, S * 0.09f, p);
            return b;
        } else if ("roundabout".equals(type) || "rotary".equals(type)) {
            c.drawCircle(S * 0.5f, S * 0.45f, S * 0.18f, p);
            path.moveTo(S * 0.5f, S * 0.92f); path.lineTo(S * 0.5f, S * 0.63f);
            c.drawPath(path, p);
            path.reset();
            path.moveTo(S * 0.63f, S * 0.33f); path.lineTo(S * 0.82f, S * 0.16f);
            ex = S * 0.82f; ey = S * 0.16f; dx = 1; dy = -0.9f;
        } else if (mod.startsWith("uturn")) {
            path.moveTo(S * 0.66f, S * 0.92f); path.lineTo(S * 0.66f, S * 0.42f);
            path.cubicTo(S * 0.66f, S * 0.14f, S * 0.3f, S * 0.14f, S * 0.3f, S * 0.42f);
            path.lineTo(S * 0.3f, S * 0.62f);
            ex = S * 0.3f; ey = S * 0.62f; dx = 0; dy = 1;
        } else if (mod.startsWith("slight") || "fork".equals(type) || "merge".equals(type)) {
            path.moveTo(S * 0.42f, S * 0.92f); path.lineTo(S * 0.42f, S * 0.6f); path.lineTo(S * 0.72f, S * 0.24f);
            ex = S * 0.72f; ey = S * 0.24f; dx = 0.64f; dy = -0.77f;
        } else if (mod.startsWith("sharp")) {
            path.moveTo(S * 0.35f, S * 0.92f); path.lineTo(S * 0.35f, S * 0.32f); path.lineTo(S * 0.72f, S * 0.68f);
            ex = S * 0.72f; ey = S * 0.68f; dx = 0.72f; dy = 0.7f;
        } else if (mod.equals("right")) {
            path.moveTo(S * 0.36f, S * 0.92f); path.lineTo(S * 0.36f, S * 0.52f);
            path.quadTo(S * 0.36f, S * 0.34f, S * 0.54f, S * 0.34f); path.lineTo(S * 0.8f, S * 0.34f);
            ex = S * 0.8f; ey = S * 0.34f; dx = 1; dy = 0;
        } else {                                                       // straight / continue
            path.moveTo(S * 0.5f, S * 0.92f); path.lineTo(S * 0.5f, S * 0.2f);
            ex = S * 0.5f; ey = S * 0.2f; dx = 0; dy = -1;
        }
        c.drawPath(path, p);
        // arrow head at the end, pointing along the last stretch
        float len = (float) Math.hypot(dx, dy), ux = dx / len, uy = dy / len, h = S * 0.2f, w = S * 0.17f;
        android.graphics.Path head = new android.graphics.Path();
        head.moveTo(ex + ux * h * 0.55f, ey + uy * h * 0.55f);
        head.lineTo(ex - ux * h * 0.45f - uy * w, ey - uy * h * 0.45f + ux * w);
        head.lineTo(ex - ux * h * 0.45f + uy * w, ey - uy * h * 0.45f - ux * w);
        head.close();
        p.setStyle(android.graphics.Paint.Style.FILL);
        c.drawPath(head, p);
        if (("roundabout".equals(type) || "rotary".equals(type)) && exit > 0) {
            p.setTextSize(S * 0.2f);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            c.drawText(String.valueOf(exit), S * 0.5f, S * 0.52f, p);
        }
        return b;
    }

    // ------------------------------------------------------------ lane guidance

    private long lanesAt;
    private final MetreCounter ownCount = new MetreCounter();
    private Bitmap ownArrow;

    /** The lanes change far less often than the metres. */
    private void lanesNow() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lanesAt < 1500) return;
        lanesAt = now;
        refreshLanes();
    }

    /** On time for the next number while it can be seen, else once a second. A Screen Saver counts for itself. */
    private long navPace(long next) {
        return a.uiResumed() && !a.screensaverShowing() ? next : 1000;
    }

    /**
     * Which lanes to be in for the next turn (OpenStreetMap's lane data on Glass Home's route). Shown in the last
     * 1.5 km before the turn -- with Google guiding, only when its next turn is the same one (same distance).
     */
    private void refreshLanes() {
        RouteHub.Step s = RouteHub.nextStep();
        boolean show = false;
        if (s != null && s.lanes != null) {
            double ours = s.at - RouteHub.doneM;
            if (ours < 1500) {
                if (own) show = true;
                else if (navigating) {
                    double g = NavHub.liveMeters();
                    show = g >= 0 && Math.abs(ours - g) < Math.max(80, g * 0.25);
                }
            }
        }
        if (show) lanes.set(s.lanes, s.modifier);
        int want = show ? View.VISIBLE : View.GONE;
        if (lanes.getVisibility() != want) lanes.setVisibility(want);
    }

    /** Google-style lane arrows: the lanes you can use bright, the others faded. */
    static final class LaneStrip extends View {
        private String[] lanes = new String[0];
        private String mod = "";
        private final java.util.HashMap<String, Bitmap> art = new java.util.HashMap<>();
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG | android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF box = new android.graphics.RectF();

        LaneStrip(android.content.Context c) { super(c); }

        void set(String[] l, String m) {
            if (java.util.Arrays.equals(l, lanes) && (m == null ? "" : m).equals(mod)) return;
            lanes = l; mod = m == null ? "" : m;
            requestLayout();
            invalidate();
        }

        private static final int CELL = 38;

        @Override protected void onMeasure(int ws, int hs) {
            setMeasuredDimension(Math.min(MeasureSpec.getSize(ws), Ui.dp(CELL) * lanes.length + Ui.dp(12)), MeasureSpec.getSize(hs));
        }

        @Override protected void onDraw(Canvas c) {
            int n = lanes.length;
            if (n == 0) return;
            float h = getHeight(), cell = Math.min(Ui.dp(CELL), (getWidth() - Ui.dp(12)) / (float) n);
            box.set(0, 0, cell * n + Ui.dp(12), h);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(0x40000000);
            p.setAlpha(0x40);
            c.drawRoundRect(box, Ui.dp(12), Ui.dp(12), p);
            int size = (int) Math.min(cell * 0.9f, h * 0.8f);
            for (int i = 0; i < n; i++) {
                String lane = lanes[i];
                boolean ok = lane.startsWith("+");
                String[] ind = (ok ? lane.substring(1) : lane).split(";");
                String pick = ind[0];
                if (ok) for (String x : ind) if (x.equals(mod) || (mod.isEmpty() && x.equals("straight"))) pick = x;
                if (pick.isEmpty() || pick.equals("none")) pick = "straight";
                String key = pick + "@" + size;
                Bitmap b = art.get(key);
                if (b == null) {
                    b = pick.equals("straight") ? maneuver("continue", "straight", 0, size) : maneuver("turn", pick, 0, size);
                    art.put(key, b);
                }
                float x = Ui.dp(6) + cell * i + (cell - size) / 2f, y = (h - size) / 2f;
                p.setAlpha(ok ? 255 : 80);
                c.drawBitmap(b, x, y, p);
                if (i > 0) {                                           // dashed line between lanes
                    p.setColor(0x66FFFFFF);
                    float lx = Ui.dp(6) + cell * i;
                    for (float yy = h * 0.15f; yy < h * 0.85f; yy += Ui.dp(8)) c.drawRect(lx - 1, yy, lx + 1, yy + Ui.dp(4), p);
                }
            }
        }
    }

    WhereTo where() {
        if (whereTo == null) whereTo = new WhereTo(a, a.rootView());
        return whereTo;
    }

    /** The nav page was shown / left (MainActivity.show). */
    void visible(boolean v) { visible = v; }

    private TextView smallPill(String label, int color) {
        TextView t = Ui.text(a, 16, Ui.WHITE, Ui.SEMI);
        t.setGravity(Gravity.CENTER);
        t.setText(label);
        t.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(18), Ui.dp(10));
        t.setBackground(new Ui.Glass(Ui.dp(22), color));
        t.setClickable(true);
        Ui.pressable(t);
        return t;
    }

    boolean navigating() { return navigating; }

    /** The card on top of the map: Glass Home's route if there is one, else Google Maps' trip, else nothing. */
    private void refreshSummary() {
        boolean traffic = Traffic.usable(a);
        if (RouteHub.dest != null) {
            summary.setVisibility(View.VISIBLE);
            endBtn.setVisibility(View.VISIBLE);
            whereBtn.setVisibility(View.GONE);
            sumTitle.setText(RouteHub.stop != null ? RouteHub.dest.name + "  \u00B7  via " + RouteHub.stop.name : RouteHub.dest.name);
            if (navigating) {
                // Google is guiding (its turn card): show every live field it shares, so the two never disagree
                String trip = googleTrip();
                sumSub.setText(trip.length() == 0 ? "Google Maps" : trip + (googleEta != null ? "  \u00B7  arrive " + googleEta : ""));
                sumNote.setText((RouteHub.active() ? "Route, alternatives & steps on map" : "Route planning\u2026")
                        + (traffic ? "  \u00B7  live traffic" : "  \u00B7  traffic layer unavailable")
                        + "  \u00B7  Google Maps live");
            } else if (RouteHub.active()) {
                double m = RouteHub.remainingM(), s = RouteHub.remainingS();
                long arrive = System.currentTimeMillis() + (long) (s * 1000);
                String when = new java.text.SimpleDateFormat("h:mm a", Locale.US).format(new java.util.Date(arrive));
                String km = m < 1000 ? Math.round(m) + " m" : String.format(Locale.US, "%.1f km", m / 1000);
                sumSub.setText(Math.max(1, Math.round(s / 60)) + " min  \u00B7  " + km + "  \u00B7  arrive " + when);
                sumNote.setText("Turn-by-turn and route on map"
                        + (RouteHub.alts != null && !RouteHub.alts.isEmpty() ? "  \u00B7  " + RouteHub.alts.size() + " alternative" + (RouteHub.alts.size() > 1 ? "s" : "") : "")
                        + (traffic ? "  \u00B7  live traffic" : "  \u00B7  traffic layer unavailable"));
            } else {
                sumSub.setText(RouteHub.problem != null ? RouteHub.problem : "Planning the route\u2026");
                sumNote.setText("");
            }
        } else if (navigating) {
            summary.setVisibility(View.VISIBLE);
            endBtn.setVisibility(View.GONE);
            whereBtn.setVisibility(View.GONE);
            sumTitle.setText("Google Maps navigation");
            String trip = googleTrip();
            sumSub.setText(trip.length() == 0 ? "Navigating" : trip + (googleEta != null ? "  \u00B7  arrive " + googleEta : ""));
            // Be honest about what Google Maps does not share with other apps: no invented destination/path/traffic.
            String d = googleDelay;
            sumNote.setText("Live from Google Maps" + (d != null ? "  \u00B7  " + d : "")
                    + "  \u00B7  destination, full route, traffic & alternatives are not shared by Maps");
        } else {
            summary.setVisibility(View.INVISIBLE);
            whereBtn.setVisibility(View.VISIBLE);
        }
        refreshIdle();
    }

    private String googleTrip() {
        StringBuilder b = new StringBuilder();
        if (googleTime != null) b.append(googleTime);
        if (googleDist != null) { if (b.length() > 0) b.append("  \u00B7  "); b.append(googleDist); }
        return b.toString();
    }

    /** The right-hand card when Glass Home's own guidance isn't leading: explains planning or a failed route. */
    private void refreshIdle() {
        if (idleNone == null || idleHow == null) return;
        if (RouteHub.dest == null) {
            idleNone.setText("No Route");
            idleHow.setText("Tap \u201CWhere to?\u201D on the map,\nor start a route in Google Maps.");
        } else if (RouteHub.active()) {
            idleNone.setText("Route Ready");
            idleHow.setText("Follow the blue route to " + RouteHub.dest.name + ".");
        } else if (RouteHub.busy || RouteHub.problem == null) {
            idleNone.setText(RouteHub.busy ? "Planning route\u2026" : "Destination Selected");
            idleHow.setText("Finding the best route to\n" + RouteHub.dest.name + "\u2026");
        } else {
            idleNone.setText("Route Unavailable");
            idleHow.setText(RouteHub.problem + "\nTrying again shortly, or tap \u201CWhere to?\u201D to pick another place.");
        }
    }

    void update(NavHub.Info i) {
        if (RouteHub.ownLead && RouteHub.active()) i = null;     // another route than Google's was picked: guide it ourselves
        navigating = i != null;
        guiding.setVisibility(navigating ? View.VISIBLE : View.GONE);
        idle.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (navigating) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF2E8B57, 0xFF1B5E3A});
            g.setCornerRadius(Ui.dp(22));
            turnCard.setBackground(g);                       // CarPlay's green guidance card
        } else turnCard.setBackground(new Ui.Glass(Ui.dp(22)));
        if (!navigating) {
            googleEta = null; googleTime = null; googleDist = null; googleDelay = null;
            dist.removeCallbacks(tick); refreshSummary();
            if (RouteHub.active()) ownTick.run();                     // no Google guidance: our own turns
            return;
        }
        own = false;
        dist.removeCallbacks(ownTick);
        String live = NavHub.liveDistance();
        dist.setText(live != null ? live : i.distance == null ? "" : i.distance);
        dist.removeCallbacks(tick);
        dist.postDelayed(tick, navPace(NavHub.nextChange()));
        road.setText(i.road == null ? "" : i.road);
        // Every field comes from the one parsing in NavHub.Info (summary is "1 d 15 hr · 2,283 km · 2:29 AM ETA"):
        // arrival clock, remaining time, remaining distance, any delay. No second parser can disagree with it.
        googleEta = i.arrive;
        googleTime = i.remainingTime;
        googleDist = i.remainingDistance;
        googleDelay = i.delay;
        refreshSummary();
        if (i.arrow != null) arrow.setImageBitmap(i.arrow);
        else {
            Bitmap b = Bitmap.createBitmap(Ui.dp(64), Ui.dp(64), Bitmap.Config.ARGB_8888);
            Glyphs.draw(new Canvas(b), Glyphs.NAV, 0, 0, Ui.dp(64), Ui.WHITE);
            arrow.setImageBitmap(b);
        }
    }

    void speed(String s) {
        String v = s == null ? "--" : s.replace(" km/h", "").replace("km/h", "").trim();
        speed.setText(v);
        int lim = RouteHub.active() ? RouteHub.limitNow() : 0;
        if (lim > 0) {
            String t = String.valueOf(lim);
            if (!t.contentEquals(limit.getText())) limit.setText(t);
            limit.setVisibility(View.VISIBLE);
        } else limit.setVisibility(View.GONE);
        int now = -1;
        try { now = Integer.parseInt(v); } catch (Throwable ignored) {}
        speed.setTextColor(lim > 0 && now > lim + 3 ? 0xFFFF453A : Ui.WHITE);    // over the limit: red, like Google
        if (RouteHub.active()) refreshSummary();             // minutes / km left follow you
    }

    void music(String t, String sub, Bitmap b, boolean playing) {
        title.setText(t == null ? "Not Playing" : t);
        artist.setText(sub == null ? "" : sub);
        if (b != null) art.setImageBitmap(b);
        play.set(playing);
    }

    /** Back key: the search sheet closes first. */
    boolean back() {
        if (whereTo != null && whereTo.showing()) { whereTo.close(); return true; }
        return false;
    }
}
