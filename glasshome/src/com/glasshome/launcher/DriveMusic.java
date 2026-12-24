package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The music page for driving (right-hand drive): the cover on the left, and on the driver's side only what is needed
 * at a glance: the song's name, very large previous / play / next, and two thick bars, the song's time and the volume.
 */
final class DriveMusic extends LinearLayout {
    interface Host {
        /** 0 = previous, 1 = play / pause, 2 = next. */
        void media(int which);
        void seek(float f);
        void volume(float f);
        void volumeDone();
        /** Back to the page with lyrics and Up Next. */
        void exit();
    }

    private static final int SIDE = 148, PLAY = 184, PILL = 84, GAP = 16;

    final MusicUi.VolumeSlider volume;
    private final ImageView art;
    private final TextView title, artist, elapsed, left;
    private final Key play;
    private final MainActivity.ProgressLine progress;

    DriveMusic(Context c, final Host host, OnTouchListener coverTouch) {
        super(c);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Ui.dp(28), Ui.dp(4), Ui.dp(28), Ui.dp(14));

        FrameLayout cover = new FrameLayout(c);
        art = new Cover(c);
        art.setOnTouchListener(coverTouch);
        cover.addView(art, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        addView(cover, MainActivity.lp(0, -1, 0.42f));

        LinearLayout side = new LinearLayout(c);
        side.setOrientation(VERTICAL);
        LayoutParams sl = MainActivity.lp(0, -1, 0.58f);
        sl.leftMargin = Ui.dp(36);
        addView(side, sl);

        // the song's name, and the way back to the full page in the far corner, away from the big buttons
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout names = new LinearLayout(c);
        names.setOrientation(VERTICAL);
        title = Ui.text(c, 34, Ui.WHITE, Ui.BOLD);
        artist = Ui.text(c, 22, Ui.DIM, Ui.MED);
        Ui.pressable(title);
        Ui.pressable(artist);
        names.addView(title, new LayoutParams(-1, -2));
        LayoutParams al = new LayoutParams(-1, -2);
        al.topMargin = Ui.dp(6);
        names.addView(artist, al);
        top.addView(names, MainActivity.lp(0, -2, 1));
        Ui.GlyphView full = new Ui.GlyphView(c, Glyphs.GRID, Ui.WHITE);
        full.scale = 0.52f;
        full.setBackground(new Ui.Glass(Ui.dp(32), 0x26FFFFFF));
        full.setContentDescription("Full music page");
        full.setClickable(true);
        Ui.pressable(full);
        full.setOnClickListener(new OnClickListener() { @Override public void onClick(View x) { host.exit(); } });
        LayoutParams fl = MainActivity.sized(64, 64);
        fl.leftMargin = Ui.dp(20);
        top.addView(full, fl);
        side.addView(top, new LayoutParams(-1, Ui.dp(84)));

        LinearLayout buttons = new LinearLayout(c);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        play = new Key(c, Glyphs.PLAY);
        Key prev = new Key(c, Glyphs.PREV), next = new Key(c, Glyphs.NEXT);
        View[] keys = {prev, play, next};
        buttons.addView(new View(c), MainActivity.lp(0, 1, 1));
        for (int i = 0; i < keys.length; i++) {
            final int which = i;
            keys[i].setOnClickListener(new OnClickListener() { @Override public void onClick(View x) { host.media(which); } });
            int size = i == 1 ? PLAY : SIDE;
            buttons.addView(keys[i], MainActivity.sized(size, size));
            buttons.addView(new View(c), MainActivity.lp(0, 1, 1));
        }
        side.addView(buttons, MainActivity.lp(-1, 0, 1));

        FrameLayout seekPill = pill(c);
        progress = new MainActivity.ProgressLine(c);
        progress.saverStyle = true;
        progress.big = true;
        progress.insetL = progress.insetR = MusicUi.VolumeSlider.BIG_EDGE;
        progress.zoomView = seekPill;
        progress.seek = new MainActivity.ProgressLine.Seek() { @Override public void to(float f) { host.seek(f); } };
        seekPill.addView(progress, new FrameLayout.LayoutParams(-1, -1));
        elapsed = time(c, seekPill, Gravity.LEFT);
        left = time(c, seekPill, Gravity.RIGHT);
        side.addView(seekPill, new LayoutParams(-1, Ui.dp(PILL)));

        FrameLayout volPill = pill(c);
        volume = new MusicUi.VolumeSlider(c);
        volume.horizontal = true;
        volume.big = true;
        volume.zoomView = volPill;
        volume.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { host.volume(f); }
            @Override public void onRelease() { host.volumeDone(); }
        });
        volPill.addView(volume, new FrameLayout.LayoutParams(-1, -1));
        LayoutParams vl = new LayoutParams(-1, Ui.dp(PILL));
        vl.topMargin = Ui.dp(GAP);
        side.addView(volPill, vl);
    }

    private static FrameLayout pill(Context c) {
        FrameLayout p = new FrameLayout(c);
        p.setBackground(new Ui.Glass(Ui.dp(PILL / 2f), 0x26FFFFFF));
        return p;
    }

    /** The time beside the song's bar; it leaves room for the round grip at the bar's end. */
    private static TextView time(Context c, FrameLayout pill, int side) {
        TextView t = Ui.text(c, 19, Ui.WHITE, Ui.SEMI);
        t.setGravity(Gravity.CENTER);
        t.setEllipsize(null);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(Ui.dp(MusicUi.VolumeSlider.BIG_EDGE - 20), -2, side | Gravity.CENTER_VERTICAL);
        if (side == Gravity.LEFT) l.leftMargin = Ui.dp(2); else l.rightMargin = Ui.dp(10);
        pill.addView(t, l);
        return t;
    }

    /** ask: what a tap on the song's name does (only while the phone hasn't said what plays), or null. */
    void song(String name, String by, Bitmap cover, boolean playing, OnClickListener ask) {
        title.setText(name);
        artist.setText(by);
        for (TextView x : new TextView[]{title, artist}) { x.setOnClickListener(ask); x.setClickable(ask != null); }
        art.setImageBitmap(cover);
        play.set(playing);
    }

    void time(float f, String played, String remaining, boolean known) {
        progress.set(f);
        progress.setEnabled(known);
        elapsed.setText(played);
        left.setText(remaining);
    }

    /** A plain white symbol with soft corners and no circle; the touch area is the whole view. */
    private static final class Key extends View {
        private final int glyph;
        private boolean playing;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        Key(Context c, int glyph) {
            super(c);
            this.glyph = glyph;
            p.setColor(0xFFFFFFFF);
            setClickable(true);
            Ui.pressable(this);
        }
        void set(boolean on) { if (on != playing) { playing = on; invalidate(); } }
        @Override public CharSequence getContentDescription() {
            return glyph == Glyphs.PLAY ? (playing ? "Pause" : "Play") : Glyphs.name(glyph);
        }
        private void tri(android.graphics.Canvas c, float x, float cy, float w, float h, float round) {
            path.reset();
            path.moveTo(x, cy - h / 2f);
            path.lineTo(x + w, cy);
            path.lineTo(x, cy + h / 2f);
            path.close();
            p.setPathEffect(new android.graphics.CornerPathEffect(round));
            c.drawPath(path, p);
            p.setPathEffect(null);
        }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (glyph == Glyphs.PLAY) {
                float h = Ui.dp(112);
                if (playing) {
                    float bw = h * 0.30f, gap = h * 0.24f, y = h * 0.46f, rr = h * 0.09f;
                    c.drawRoundRect(cx - gap / 2f - bw, cy - y, cx - gap / 2f, cy + y, rr, rr, p);
                    c.drawRoundRect(cx + gap / 2f, cy - y, cx + gap / 2f + bw, cy + y, rr, rr, p);
                } else {
                    float w = h * 0.95f;
                    tri(c, cx - w * 0.42f, cy, w, h * 1.08f, h * 0.2f);
                }
                return;
            }
            float h = Ui.dp(80), w = h * 0.86f, step = w * 0.86f;
            c.save();
            if (glyph == Glyphs.PREV) c.scale(-1, 1, cx, cy);
            float x = cx - (w + step) / 2f;
            tri(c, x, cy, w, h, h * 0.2f);
            tri(c, x + step, cy, w, h, h * 0.2f);
            c.restore();
        }
    }

    /** A rounded square, as large as fits both ways (the room beside the controls is not always a square). */
    private static final class Cover extends ImageView {
        Cover(Context c) {
            super(c);
            setScaleType(ScaleType.CENTER_CROP);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(0);
            g.setCornerRadius(Ui.dp(24));
            setBackground(g);                            // only so the press highlight follows the corners
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(24)); }
            });
            setClipToOutline(true);
        }
        @Override protected void onMeasure(int w, int h) {
            int s = Math.min(MeasureSpec.getSize(w), MeasureSpec.getSize(h));
            setMeasuredDimension(s, s);
        }
    }
}
