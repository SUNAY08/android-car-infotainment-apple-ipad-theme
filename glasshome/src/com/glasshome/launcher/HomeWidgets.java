package com.glasshome.launcher;

import android.graphics.Bitmap;
import android.graphics.Outline;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;

/** The theme's own widgets for the home screen: music in several forms, volume, brightness, screensaver, clock, weather... */
final class HomeWidgets {
    static final String MUSIC = "w:music", MINI = "w:mini", COVER = "w:cover", PLAYER = "w:player", QUEUE = "w:queue", LYRICS = "w:lyrics",
            VOLUME = "w:volume", BRIGHT = "w:bright", SAVER = "w:saver", CLOCK = "w:clock", DATE = "w:date", WEATHER = "w:weather", SPEED = "w:speed";

    static final class Kind {
        final String key, name, note;
        final int glyph, color;
        final int[][] sizes;                    // {w, h} in squares; the first one is what it starts with

        Kind(String key, String name, String note, int glyph, int color, int[][] sizes) {
            this.key = key;
            this.name = name;
            this.note = note;
            this.glyph = glyph;
            this.color = color;
            this.sizes = sizes;
        }
    }

    private static final int[][] SLIDER = {{1, 2}, {1, 3}, {1, 4}, {3, 1}, {4, 1}, {6, 1}};

    static final Kind[] ALL = {
            new Kind(MUSIC, "Now Playing", "Cover, Up Next, controls and volume", Glyphs.MUSIC, 0xFFFF375F, new int[][]{{4, 4}, {3, 4}, {5, 4}, {6, 4}}),
            new Kind(MINI, "Music, small", "Cover and controls", Glyphs.PLAY, 0xFFFF375F, new int[][]{{4, 2}, {5, 2}, {6, 2}}),
            new Kind(COVER, "Album cover", "Tap it for play and pause", Glyphs.COVERS, 0xFFFF375F, new int[][]{{2, 2}, {3, 3}, {4, 4}}),
            new Kind(PLAYER, "Music bar", "One row: song and controls", Glyphs.NEXT, 0xFFFF375F, new int[][]{{4, 1}, {3, 1}, {5, 1}, {6, 1}, {8, 1}}),
            new Kind(QUEUE, "Up Next", "The songs that follow; tap one to play it", Glyphs.LIST, 0xFFFF375F, new int[][]{{4, 4}, {4, 2}, {4, 3}, {3, 4}, {6, 4}}),
            new Kind(LYRICS, "Lyrics", "The line being sung and the next", Glyphs.QUOTE, 0xFFFF375F, new int[][]{{4, 2}, {6, 2}, {8, 2}, {6, 1}, {8, 1}}),
            new Kind(VOLUME, "Volume", "Slider, upright or lying down", Glyphs.SPEAKER, 0xFF0A84FF, SLIDER),
            new Kind(BRIGHT, "Brightness", "Slider, upright or lying down", Glyphs.SUN, 0xFFFF9F0A, SLIDER),
            new Kind(SAVER, "Screen Saver", "Its faces: tap one to start it", Glyphs.CRESCENT, 0xFF1C1C1E, new int[][]{{4, 2}, {2, 1}, {2, 2}, {4, 4}, {6, 2}}),
            new Kind(CLOCK, "Clock", "Analog clock", Glyphs.CRESCENT, 0xFF1C1C1E, new int[][]{{2, 2}, {3, 3}, {4, 4}}),
            new Kind(DATE, "Calendar", "Today's date", Glyphs.GRID, 0xFFFF3B30, new int[][]{{2, 2}, {3, 3}}),
            new Kind(WEATHER, "Weather", "Outside now", Glyphs.SUN_CLOUD, 0xFF0A84FF, new int[][]{{2, 2}, {3, 2}, {4, 2}}),
            new Kind(SPEED, "Speed", "From GPS", Glyphs.GAUGE, 0xFF0A84FF, new int[][]{{2, 2}, {3, 3}}),
    };

    static Kind kind(String key) {
        for (Kind k : ALL) if (k.key.equals(key)) return k;
        return null;
    }

    /** Room between a widget's card and the edge of its place. */
    static int inset() { return Ui.dp(8); }

    /** The theme's icon for a widget, for the list you add it from. */
    static Bitmap icon(String key, int size) {
        if (CLOCK.equals(key)) return Icons.clockTile(size);
        if (SAVER.equals(key)) return Dock.sysTile(Dock.STANDBY, size);
        if (DATE.equals(key)) return Icons.calendarTile(size, Theme.dark);
        Kind k = kind(key);
        return Theme.dark ? Icons.darkTile(k.glyph, k.color, size) : Icons.iosTile(k.glyph, k.color, size);
    }

    private final MainActivity a;
    /** What brings each widget that is showing up to date. */
    private final HashMap<String, Runnable> live = new HashMap<>();

    HomeWidgets(MainActivity a) { this.a = a; }

    /** Something a widget shows has changed (song, weather, speed, the minute). */
    void refresh(String... keys) {
        for (String k : keys) {
            Runnable r = live.get(k);
            if (r != null) r.run();
        }
    }

    void removed(String key) { live.remove(key); }

    View make(String key, int w, int h, int pw, int ph) {
        View v;
        switch (key) {
            case MINI: v = mini(ph); break;
            case COVER: v = cover(w > 2); break;
            case PLAYER: v = player(w > 3); break;
            case QUEUE: v = queue(); break;
            case LYRICS: v = lyrics(h > 1); break;
            case VOLUME: case BRIGHT: v = slider(BRIGHT.equals(key), h > w); break;
            case SAVER: v = saver(Math.max(1, w / 2), Math.max(1, h / 2), pw, ph); break;
            case CLOCK: v = clock(); break;
            case DATE: v = date(Math.min(pw, ph)); break;
            case WEATHER: v = weather(w > 2); break;
            default: v = speed(h > 2); break;
        }
        refresh(key);
        return v;
    }

    /** A view in its place, with the usual room round it. */
    private FrameLayout in(View card) {
        FrameLayout f = new FrameLayout(a);
        f.setClipChildren(false);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-1, -1);
        l.setMargins(inset(), inset(), inset(), inset());
        f.addView(card, l);
        return f;
    }

    // ------------------------------------------------------------ music, small

    private View mini(int ph) {
        LinearLayout c = a.card(LinearLayout.VERTICAL, 14);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setClipChildren(false);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(12)); }
        });
        art.setClipToOutline(true);
        int size = Math.max(Ui.dp(48), Math.min(Ui.dp(84), ph - 2 * inset() - Ui.dp(28 + 56)));
        top.addView(art, new LinearLayout.LayoutParams(size, size));
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        final TextView title = Ui.text(a, 20, Ui.WHITE, Ui.MED), artist = Ui.text(a, 16, Ui.DIM, Ui.REG);
        t.addView(title);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(4);
        t.addView(artist, al);
        LinearLayout.LayoutParams tl = MainActivity.lp(0, -2, 1);
        tl.leftMargin = Ui.dp(14);
        top.addView(t, tl);
        top.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.showMusicScreen(); } });
        android.graphics.drawable.GradientDrawable topBg = new android.graphics.drawable.GradientDrawable();
        topBg.setColor(0);
        topBg.setCornerRadius(Ui.dp(16));
        top.setBackground(topBg);
        Ui.pressable(top, 0.97f);
        c.addView(top, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout ctl = new LinearLayout(a);
        final Ui.GlyphView play = button(Glyphs.PLAY, 1);
        ctl.addView(button(Glyphs.PREV, 0), MainActivity.lp(0, Ui.dp(52), 1));
        ctl.addView(play, MainActivity.lp(0, Ui.dp(52), 1));
        ctl.addView(button(Glyphs.NEXT, 2), MainActivity.lp(0, Ui.dp(52), 1));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = Ui.dp(4);
        c.addView(ctl, cl);
        live.put(MINI, new Runnable() {
            @Override public void run() {
                StandBy.Data d = StandBy.data;
                if (d == null) return;
                boolean none = d.songTitle().isEmpty();
                title.setText(none ? "Not playing" : d.songTitle());
                artist.setText(none ? "Tap to open Music" : d.songArtist());
                Bitmap b = none ? null : d.songArt();
                art.setImageBitmap(b != null ? b : Icons.darkNoteTile(Ui.dp(96)));
                play.set(d.playing() ? Glyphs.PAUSE : Glyphs.PLAY);
            }
        });
        return in(c);
    }

    private Ui.GlyphView button(int glyph, final int which) {
        Ui.GlyphView g = new Ui.GlyphView(a, glyph, Ui.WHITE);
        g.scale = 0.66f;
        g.setClickable(true);
        Ui.pressable(g);
        g.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.media(which); } });
        return g;
    }

    // ------------------------------------------------------------ music: cover, bar, Up Next, lyrics

    private ImageView rounded(final float radius) {
        ImageView v = new ImageView(a);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(radius)); }
        });
        v.setClipToOutline(true);
        return v;
    }

    private static Bitmap art(StandBy.Data d) {
        Bitmap b = d.songTitle().isEmpty() ? null : d.songArt();
        return b != null ? b : Icons.darkNoteTile(Ui.dp(96));
    }

    private View cover(boolean big) {
        final FrameLayout f = new FrameLayout(a);
        final ImageView art = rounded(24);
        art.setBackgroundColor(0xFF2C2C2E);                       // behind the placeholder's see-through corners
        f.addView(art, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout foot = new LinearLayout(a);
        foot.setGravity(Gravity.BOTTOM);
        foot.setPadding(Ui.dp(14), Ui.dp(28), Ui.dp(10), Ui.dp(10));
        android.graphics.drawable.GradientDrawable shade = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xB3000000});
        float r = Ui.dp(24);
        shade.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        foot.setBackground(shade);
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        final TextView title = Ui.text(a, big ? 22 : 16, Ui.WHITE, Ui.SEMI), artist = Ui.text(a, big ? 17 : 13, Ui.DIM, Ui.REG);
        t.addView(title);
        t.addView(artist);
        foot.addView(t, MainActivity.lp(0, -2, 1));
        final Ui.GlyphView play = new Ui.GlyphView(a, Glyphs.PLAY, Ui.WHITE);
        play.scale = 0.8f;
        foot.addView(play, MainActivity.sized(big ? 40 : 28, big ? 40 : 28));
        f.addView(foot, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        f.setClickable(true);
        Ui.pressable(f);
        f.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.media(1); } });
        live.put(COVER, new Runnable() {
            @Override public void run() {
                StandBy.Data d = StandBy.data;
                if (d == null) return;
                title.setText(d.songTitle().isEmpty() ? "Not playing" : d.songTitle());
                artist.setText(d.songTitle().isEmpty() ? "" : d.songArtist());
                art.setImageBitmap(art(d));
                play.set(d.playing() ? Glyphs.PAUSE : Glyphs.PLAY);
            }
        });
        return in(f);
    }

    private View player(boolean song) {
        LinearLayout c = a.card(LinearLayout.HORIZONTAL, 10);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setClipChildren(false);
        final ImageView art = rounded(10);
        final TextView title = Ui.text(a, 18, Ui.WHITE, Ui.MED), artist = Ui.text(a, 14, Ui.DIM, Ui.REG);
        if (song) {
            LinearLayout s = new LinearLayout(a);
            s.setGravity(Gravity.CENTER_VERTICAL);
            s.addView(art, MainActivity.sized(60, 60));
            LinearLayout t = new LinearLayout(a);
            t.setOrientation(LinearLayout.VERTICAL);
            t.addView(title);
            t.addView(artist);
            LinearLayout.LayoutParams tl = MainActivity.lp(0, -2, 1);
            tl.leftMargin = Ui.dp(12);
            s.addView(t, tl);
            s.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.showMusicScreen(); } });
            android.graphics.drawable.GradientDrawable sBg = new android.graphics.drawable.GradientDrawable();
            sBg.setColor(0);
            sBg.setCornerRadius(Ui.dp(16));
            s.setBackground(sBg);
            Ui.pressable(s, 0.97f);
            c.addView(s, MainActivity.lp(0, -1, 1));
        }
        final Ui.GlyphView play = button(Glyphs.PLAY, 1);
        for (Ui.GlyphView g : new Ui.GlyphView[]{button(Glyphs.PREV, 0), play, button(Glyphs.NEXT, 2)})
            c.addView(g, song ? MainActivity.sized(50, 60) : MainActivity.lp(0, Ui.dp(60), 1));
        live.put(PLAYER, new Runnable() {
            @Override public void run() {
                StandBy.Data d = StandBy.data;
                if (d == null) return;
                title.setText(d.songTitle().isEmpty() ? "Not playing" : d.songTitle());
                artist.setText(d.songTitle().isEmpty() ? "Tap to open Music" : d.songArtist());
                art.setImageBitmap(art(d));
                play.set(d.playing() ? Glyphs.PAUSE : Glyphs.PLAY);
            }
        });
        return in(c);
    }

    /** The list of songs: kept when the widget is made again, as MainActivity remembers what it put in it. */
    private LinearLayout songs;

    private View queue() {
        LinearLayout c = a.card(LinearLayout.VERTICAL, 18);
        TextView head = Ui.text(a, 14, Ui.DIM, Ui.MED);
        head.setText("UP NEXT");
        head.setLetterSpacing(0.08f);
        c.addView(head);
        FrameLayout f = new FrameLayout(a);
        if (songs == null) {
            songs = new LinearLayout(a);
            songs.setOrientation(LinearLayout.VERTICAL);
        } else if (songs.getParent() != null) ((android.view.ViewGroup) songs.getParent()).removeView(songs);
        MusicUi.TouchScroll scroll = new MusicUi.TouchScroll(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(22));
        scroll.addView(songs, new FrameLayout.LayoutParams(-1, -2));
        f.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        final TextView none = Ui.text(a, 17, Ui.DIM, Ui.REG);
        none.setText("The music app hasn't shared what plays next");
        none.setSingleLine(false);
        none.setGravity(Gravity.CENTER);
        f.addView(none, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        LinearLayout.LayoutParams fl = MainActivity.lp(-1, 0, 1);
        fl.topMargin = Ui.dp(6);
        c.addView(f, fl);
        live.put(QUEUE, new Runnable() {
            @Override public void run() { none.setVisibility(a.showUpNext(songs) == 0 ? View.VISIBLE : View.GONE); }
        });
        return in(c);
    }

    private View lyrics(final boolean two) {
        LinearLayout c = a.card(LinearLayout.VERTICAL, 14);
        c.setGravity(Gravity.CENTER);
        final TextView now = Ui.text(a, two ? 24 : 22, Ui.WHITE, Ui.SEMI), next = Ui.text(a, 18, Ui.DIM, Ui.MED);
        now.setSingleLine(false);
        now.setMaxLines(2);
        now.setGravity(Gravity.CENTER);
        next.setGravity(Gravity.CENTER);
        c.addView(now, new LinearLayout.LayoutParams(-1, -2));
        if (two) {
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
            nl.topMargin = Ui.dp(10);
            c.addView(next, nl);
        }
        c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.showMusicScreen(); } });
        Ui.pressable(c, 0.975f);
        live.put(LYRICS, new Runnable() {
            @Override public void run() {
                now.removeCallbacks(this);
                StandBy.Data d = StandBy.data;
                if (d == null) return;
                java.util.List<Lyrics.Line> l = a.sungLines;
                if (d.songTitle().isEmpty() || l == null || l.isEmpty()) {
                    set(now, d.songTitle().isEmpty() ? "Lyrics show here when a song plays" : d.songTitle());
                    set(next, d.songTitle().isEmpty() ? "" : "No timed lyrics for this song (yet)");
                    return;
                }
                long at = d.position() + 200;                    // a touch early, so it can be read as it is sung
                int i = -1;
                while (i + 1 < l.size() && l.get(i + 1).t <= at) i++;
                set(now, i < 0 || l.get(i).text.trim().isEmpty() ? "\u266A" : l.get(i).text);
                set(next, i + 1 < l.size() ? l.get(i + 1).text : "");
                // wakes up for the next line, and once a second at least: the song can be paused or moved on
                long wait = i + 1 < l.size() ? l.get(i + 1).t - at : 1000;
                if (d.playing() && now.isAttachedToWindow()) now.postDelayed(this, Math.max(60, Math.min(1000, wait)));
            }
        });
        now.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { refresh(LYRICS); }
            @Override public void onViewDetachedFromWindow(View v) {}
        });
        return in(c);
    }

    private static void set(TextView t, String s) { if (!s.contentEquals(t.getText())) t.setText(s); }

    // ------------------------------------------------------------ volume and brightness

    private View slider(boolean brightness, boolean upright) {
        MusicUi.VolumeSlider s = a.levelSlider(brightness);
        if (upright) {                                       // a capsule that fills up, as in Control Center
            s.tint = brightness ? 0xFFFF9F0A : 0xFF0A84FF;
            return in(s);
        }
        s.horizontal = true;
        FrameLayout c = new FrameLayout(a);
        c.setBackground(new Ui.Glass(Ui.dp(24)));
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-1, Ui.dp(44), Gravity.CENTER_VERTICAL);
        l.leftMargin = Ui.dp(10);
        l.rightMargin = Ui.dp(6);
        c.addView(s, l);
        return in(c);
    }

    // ------------------------------------------------------------ screensaver

    /** Faces that make a good small picture. Photos, album and lyrics need more than this widget has. */
    private static final int[] FACES = {StandBy.DIGITAL, StandBy.ANALOG, StandBy.WIDGETS, StandBy.SOLAR, StandBy.WORLD, StandBy.FLOAT, StandBy.BLACK, StandBy.RAIN, StandBy.SNOW};

    /** Small pictures of the screensaver's faces, yours first. They are drawn once a minute, not live: the real ones move. */
    private View saver(int cols, int rows, int pw, int ph) {
        LinearLayout all = new LinearLayout(a);
        all.setOrientation(LinearLayout.VERTICAL);
        final ImageView[] pics = new ImageView[cols * rows];
        final TextView[] names = new TextView[pics.length];
        final int w = (pw - 2 * inset()) / cols - Ui.dp(8), h = (ph - 2 * inset()) / rows - Ui.dp(8);
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(a);
            for (int c = 0; c < cols; c++) {
                int i = r * cols + c;
                FrameLayout f = new FrameLayout(a);
                pics[i] = rounded(18);
                pics[i].setBackgroundColor(0xFF000000);
                f.addView(pics[i], new FrameLayout.LayoutParams(-1, -1));
                names[i] = Ui.text(a, 13, 0xCCFFFFFF, Ui.MED);
                names[i].setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
                nl.bottomMargin = Ui.dp(8);
                f.addView(names[i], nl);
                f.setClickable(true);
                Ui.pressable(f);
                LinearLayout.LayoutParams l = MainActivity.lp(0, -1, 1);
                l.setMargins(Ui.dp(4), Ui.dp(4), Ui.dp(4), Ui.dp(4));
                row.addView(f, l);
            }
            all.addView(row, MainActivity.lp(-1, 0, 1));
        }
        live.put(SAVER, new Runnable() {
            @Override public void run() {
                int yours = StandBy.defaultStyle(), next = 0;
                for (int i = 0; i < pics.length; i++) {
                    int face = yours;
                    if (i > 0) {
                        while (next < FACES.length && FACES[next] == yours) next++;
                        face = next < FACES.length ? FACES[next++] : StandBy.BLANK;
                    }
                    final int style = face;
                    pics[i].setImageBitmap(picture(style, w, h));
                    names[i].setText(StandBy.NAMES[style]);
                    ((View) pics[i].getParent()).setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { a.startScreenSaver(style); }
                    });
                }
            }
        });
        return in(all);
    }

    /** A face as it looks right now on a whole screen of this shape, made small. */
    private Bitmap picture(int style, int w, int h) {
        if (w <= 0 || h <= 0) return null;
        try {
            int full = Ui.dp(720), wide = full * w / h;
            StandBy.ClockView v = new StandBy.ClockView(a, style);
            v.layout(0, 0, wide, full);
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.scale(w / (float) wide, h / (float) full);
            v.draw(c);
            return b;
        } catch (RuntimeException | OutOfMemoryError e) {
            android.util.Log.w("GlassHome", "screensaver picture " + style + ": " + e);
            return null;
        }
    }

    // ------------------------------------------------------------ clock and calendar

    private View clock() {
        final AnalogClock c = new AnalogClock(a, true);
        live.put(CLOCK, new Runnable() { @Override public void run() { c.invalidate(); } });
        return in(c);
    }

    private View date(int side) {
        final int size = side - 2 * Ui.dp(22);
        final Ui.DepthIcon i = new Ui.DepthIcon(a);
        i.setTag("wx");                                   // like an app icon: rain splashes on it, snow settles on it
        FrameLayout f = new FrameLayout(a);
        f.setClipChildren(false);
        f.addView(i, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        live.put(DATE, new Runnable() {
            int day = -1;
            @Override public void run() {
                int now = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR);
                if (now == day) return;                  // called every minute; a new picture only on a new day
                day = now;
                i.setIcon(Icons.calendarTile(size, Theme.dark));
            }
        });
        return f;
    }

    // ------------------------------------------------------------ weather and speed

    private static void fadeText(TextView v, String s) {
        if (v == null || s == null || s.contentEquals(v.getText())) return;
        v.animate().cancel();
        v.setText(s);
        v.setAlpha(0.35f);
        v.setTranslationY(Ui.dp(2));
        v.animate().alpha(1f).translationY(0f).setDuration(220).start();
    }

    private View weather(final boolean wide) {
        LinearLayout c = a.card(LinearLayout.HORIZONTAL, 18);
        c.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        final TextView place = Ui.text(a, 17, Ui.WHITE, Ui.MED), temp = Ui.text(a, 42, Ui.WHITE, Ui.D_MED);
        final TextView cond = Ui.text(a, 14, 0xCCFFFFFF, Ui.REG);
        cond.setText("Clear");
        cond.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // the glyph stands still here: the moving one redraws all the icons with it, 15 times a second
        final Ui.GlyphView g = new Ui.GlyphView(a, Glyphs.SUN, 0xFFFFD60A);
        t.addView(place);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = Ui.dp(2);
        t.addView(row, tl);
        if (!wide) {
            row.addView(g, MainActivity.sized(40, 40));
        }
        row.addView(temp);
        LinearLayout cl = new LinearLayout(a);
        cl.setOrientation(LinearLayout.VERTICAL);
        cl.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.leftMargin = Ui.dp(8);
        cl.addView(cond, clp);
        // a small glass pill with the condition label, echoing the home screen capsule
        cond.setPadding(Ui.dp(14), Ui.dp(5), Ui.dp(14), Ui.dp(5));
        cond.setBackground(new Ui.Glass(Ui.dp(16), 0x22FFFFFF));
        row.addView(cl);
        c.addView(t, MainActivity.lp(0, -2, 1));
        if (wide) c.addView(g, MainActivity.sized(88, 88));
        live.put(WEATHER, new Runnable() {
            @Override public void run() {
                StandBy.Data d = StandBy.data;
                if (d == null) return;
                fadeText(place, d.place().isEmpty() ? "Weather" : d.place());
                fadeText(temp, d.temp().isEmpty() ? "--\u00B0" : d.temp().replace("C", ""));
                fadeText(cond, WeatherNow.label(WeatherNow.current().code));
                g.color = a.weatherColor();
                g.set(d.weatherGlyph());
                g.invalidate();
            }
        });
        return in(c);
    }

    private View speed(boolean big) {
        LinearLayout c = a.card(LinearLayout.VERTICAL, 10);
        c.setGravity(Gravity.CENTER);
        final TextView n = Ui.text(a, big ? 110 : 64, Ui.WHITE, Ui.D_MED), unit = Ui.text(a, big ? 24 : 18, Ui.DIM, Ui.MED);
        n.setEllipsize(null);
        n.setGravity(Gravity.CENTER);
        unit.setGravity(Gravity.CENTER);
        c.addView(n, new LinearLayout.LayoutParams(-1, -2));
        c.addView(unit, new LinearLayout.LayoutParams(-1, -2));
        live.put(SPEED, new Runnable() {
            @Override public void run() {
                String[] s = a.speedText().split(" ", 2);      // "24 km/h"
                if (!s[0].contentEquals(n.getText())) n.setText(s[0]);
                String u = s.length > 1 ? s[1] : "";
                if (!u.contentEquals(unit.getText())) unit.setText(u);
            }
        });
        return in(c);
    }
}
