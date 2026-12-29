package com.glasshome.launcher;

import java.io.File;
import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** CarPlay-style home screen: glass side bar, big app icons, and music / speed / weather widgets. */
public class MainActivity extends Activity {
    private static final int WHITE = Ui.WHITE;
    private static final Locale EN = Locale.ENGLISH;
    private static final int ICON = 112;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private View home, apps, musicView;
    private PhoneScreen phone;
    private Tw tw;
    private TextView titleTv2, artistTv2, sourceTv2;
    private ImageView artView2;
    private MusicUi.PlainPlay playBtn2;
    private MusicUi.EqBars eq2;
    private TextView elapsed2, total2, elapsed1, total1;
    private MusicUi.VolumeSlider volume;
    private android.media.AudioManager audio;
    private ProgressLine progress2;
    private ImageView wall;
    private WeatherLayer weatherLayer;
    private boolean weatherFromGps;

    private WeatherFront weatherFront;

    // ------------------------------------------------------------ Glass Walls (the wallpaper app)

    static final String WALL_ACTION = "com.glasshome.launcher.SET_WALLPAPER", WALLS_PKG = "com.glasshome.walls";

    /** Glass Walls saved a picture to /sdcard/GlassHome/wallpaper.jpg: switch to it now. */
    private final BroadcastReceiver wallReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            Ui.setWallStyle(MainActivity.this, Ui.WALL_PHOTO);
            reloadWallpaper();
            if (appearance != null) appearance.wallpaperChanged();
        }
    };

    /** Opens Glass Walls; if it isn't installed, says how to get it. */
    void openWalls() {
        Intent i = getPackageManager().getLaunchIntentForPackage(WALLS_PKG);
        if (i == null) { Toast.makeText(this, "Install iPad Wallpapers (iPad-Wallpapers.apk) to get more wallpapers", Toast.LENGTH_LONG).show(); return; }
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {}
    }

    /** Draws the chosen wallpaper (Appearance > Wallpaper) and puts it up; the song's colours follow on top as before. */
    void reloadWallpaper() { if (root.getWidth() > 0) reloadWallpaper(root.getWidth(), root.getHeight()); }

    private int wallJob;

    /**
     * The picture is drawn (or read from its cached copy) on the worker thread: some styles take a moment to draw,
     * and the screen must not stop for it. Each style is drawn once per screen size and kept in the cache folder.
     */
    private void reloadWallpaper(final int w, final int h) {
        final int style = Ui.wallStyle(this), job = ++wallJob;
        if (wallWorker.isShutdown()) return;
        wallWorker.execute(new Runnable() {
            @Override public void run() {
                Bitmap b = null;
                try {
                    if (style == Ui.WALL_PHOTO) b = Ui.customWallpaper(MainActivity.this, w, h);
                    if (b == null) {
                        int st = style == Ui.WALL_PHOTO ? 0 : style;
                        java.io.File f = new java.io.File(getCacheDir(), "wall-" + st + "-" + w + "x" + h + "-v4.jpg");
                        if (f.exists()) b = android.graphics.BitmapFactory.decodeFile(f.getPath());
                        if (b == null) {
                            b = Ui.wallpaper(MainActivity.this, w, h, st);
                            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 95, o); }
                            catch (Exception ignored) {}
                        }
                    }
                } catch (Throwable t) { android.util.Log.w("GlassHome", "wallpaper", t); }
                final Bitmap done = b;
                ui.post(new Runnable() { @Override public void run() { if (job == wallJob && done != null) showWallpaper(done); } });
            }
        });
    }

    private void showWallpaper(Bitmap b) {
        baseWall = b;
        String k = pendingKey != null ? pendingKey : wallKey;
        wallKey = "";
        wallWant = null;
        wall.setImageBitmap(baseWall);
        if (banner != null) banner.wallpaper(currentWall());
        wallpaperShown();
        if (k != null && !k.isEmpty() && pendingArt != null) themeFrom(pendingArt, k);
    }

    // ------------------------------------------------------------ wallpaper mood: the background follows the weather

    private float[] wallNow = identity();
    private android.animation.ValueAnimator wallAnim;
    private String wallMoodKey = "";

    private static float[] identity() { return new android.graphics.ColorMatrix().getArray(); }

    /**
     * Rain darkens and cools the wallpaper, a storm darker still, snow turns it bright and icy, fog washes it out,
     * clouds grey it, a clear night goes deep blue and sun warms it a touch. Done with one colour filter on the
     * wallpaper picture: no extra bitmaps and nothing redrawn per frame (only a 1.5 s fade when it changes).
     */
    private void wallFilter(boolean animate) {
        int mode = weatherLayer == null ? WeatherLayer.NONE : weatherLayer.mode();
        boolean night = weatherLayer != null && weatherLayer.night();
        boolean sky = liveSky();                               // the weather over the wallpaper brings its own light
        if (sky) mode = WeatherLayer.NONE;
        String key = mode + "|" + night + "|" + Theme.dark + "|" + sky;
        if (key.equals(wallMoodKey) && wallAnim == null) return;
        wallMoodKey = key;
        float sat = 1f, mul = 1f, ar = 0, ag = 0, ab = 0;
        switch (mode) {
            case WeatherLayer.SUN:         sat = 1.08f; mul = 1.03f; ar = 8;  ag = 3;  ab = -6; break;
            case WeatherLayer.CLEAR_NIGHT: sat = 0.85f; mul = 0.72f; ar = -6; ag = -2; ab = 14; break;
            case WeatherLayer.CLOUDS:      sat = 0.70f; mul = night ? 0.70f : 0.88f; ar = 4; ag = 4; ab = 8; break;
            case WeatherLayer.DRIZZLE:     sat = 0.65f; mul = 0.80f; ar = -2; ag = 2;  ab = 12; break;
            case WeatherLayer.RAIN:        sat = 0.55f; mul = 0.70f; ar = -4; ag = 2;  ab = 14; break;
            case WeatherLayer.STORM:       sat = 0.45f; mul = 0.55f; ar = -6; ag = -2; ab = 12; break;
            case WeatherLayer.SNOW:        sat = 0.45f; mul = 0.95f; ar = 40; ag = 44; ab = 54; break;
            case WeatherLayer.FOG:         sat = 0.40f; mul = 0.70f; ar = 60; ag = 62; ab = 64; break;
        }
        if (night && !sky && mode != WeatherLayer.CLEAR_NIGHT && mode != WeatherLayer.CLOUDS) mul *= 0.8f;
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setSaturation(sat);
        m.postConcat(new android.graphics.ColorMatrix(new float[]{mul, 0, 0, 0, ar, 0, mul, 0, 0, ag, 0, 0, mul, 0, ab, 0, 0, 0, 1, 0}));
        if (Theme.dark) {                               // dark mode's dimming, folded into the same filter
            float k = 1f - (Theme.wallDim() >>> 24) / 255f;
            m.postConcat(new android.graphics.ColorMatrix(new float[]{k, 0, 0, 0, 0, 0, k, 0, 0, 0, 0, 0, k, 0, 0, 0, 0, 0, 1, 0}));
        }
        final float[] to = m.getArray(), from = wallNow.clone();
        if (wallAnim != null) wallAnim.cancel();
        if (!animate) { setWall(to); return; }
        wallAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        wallAnim.setDuration(1500);
        wallAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            final float[] mid = new float[20];
            @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                float f = (Float) a.getAnimatedValue();
                for (int i = 0; i < 20; i++) mid[i] = from[i] + (to[i] - from[i]) * f;
                setWall(mid);
            }
        });
        wallAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { wallAnim = null; }
        });
        wallAnim.start();
    }

    private void setWall(float[] mat) {
        wallNow = mat.clone();
        boolean plain = java.util.Arrays.equals(mat, identity());
        android.graphics.ColorFilter f = plain ? null : new android.graphics.ColorMatrixColorFilter(mat);
        wall.setColorFilter(f);                          // the root DimLayout also dims this view
        applyRainTint();
    }
    private boolean weatherPaused, rainFailed;
    private RainGL rainGL;

    /** The window's glass: the live weather over the wallpaper (in the side panel only the wallpaper seen through a wet window). */
    private void makeRain() {
        if (rainGL != null) { rainGL.rain(false); root.removeView(rainGL); }
        final RainGL g = new RainGL(this, liveWall);
        rainGL = g;
        g.setVisibility(View.GONE);
        g.onFail = new Runnable() { @Override public void run() { if (rainGL != g) return; rainFailed = true; wall.setVisibility(View.VISIBLE); updateRain(); wallFilter(false); } };
        g.onFirstFrame = new Runnable() {                       // it draws the wallpaper itself, behind the window:
            @Override public void run() { if (rainGL == g && g.getVisibility() == View.VISIBLE) wall.setVisibility(View.INVISIBLE); }
        };
        g.onSettled = new Runnable() { @Override public void run() { if (rainGL == g) updateRain(); } };
        root.addView(g, 1, new FrameLayout.LayoutParams(-1, -1));
        g.quiet(home != null && home.getVisibility() != View.VISIBLE);
        if (weatherLayer != null) g.bolt = weatherLayer.bolt;
    }

    /** The weather is laid over the wallpaper, whichever it is, exactly as on the Screen Saver ({@link SaverWeather}). */
    private boolean liveWall;
    private boolean liveSky() { return liveWall && !rainFailed && WeatherNow.usable(); }

    private void updateLive() {
        SaverWeather.Look l = SaverWeather.Look.of(WeatherNow.current());
        Bitmap pic = wallPicture();
        // the music page has a background of its own in front of all this
        boolean music = musicView != null && musicView.getVisibility() == View.VISIBLE, show = liveSky() && !weatherPaused && !music && pic != null;
        // a clear day has nothing to lay over the wallpaper: once the last cloud and drop have gone, the wallpaper itself is back and the GPU rests
        if (show && l.plain()) show = rainGL.getVisibility() == View.VISIBLE && !rainGL.settled();
        weatherLayer.glassSky(liveSky());
        if (show) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            rainGL.pace(pm != null && pm.isPowerSaveMode(), false);
            rainGL.look(l.sky());
            if (l.falls == WeatherNow.RAIN) rainGL.setupScene(l.strength, l.drizzle, l.storm); else rainGL.dry();
            if (RainGL.lowRam(this)) {                          // 1 GB units: it falls in the picture behind the icons, not in front of them
                int falls = l.falls;
                float s = l.strength;
                rainGL.falling(falls, falls == WeatherNow.SNOW ? 16 + Math.round(16 * s) : l.drizzle ? 10 + Math.round(15 * s) : l.storm ? 34 + Math.round(11 * s) : 14 + Math.round(28 * s),
                        l.drizzle ? 0.62f : l.storm ? 1.15f : 1f, falls == WeatherNow.SNOW ? 4f : l.storm ? 15f : 3f + 7f * s);
            }
            if (pic != liveArt) rainGL.scene(liveArt = pic);
            rainGL.cover(wall.getVisibility() == View.VISIBLE ? wallCover() : null);
        } else wall.setVisibility(View.VISIBLE);
        rainGL.rain(show);
        android.util.Log.i("GlassHome", "weather over the wallpaper: " + (show ? "sky " + l.sky + (l.day ? " day" : " night") : "off") + ", falls " + l.falls + (l.storm ? ", storm" : "")
                + ", cover " + l.cover);
    }

    /** The picture the weather lies over now. */
    private Bitmap liveArt;

    /** Another wallpaper, or the song's colours on it: the weather and the Screen Saver get it too. */
    private void wallpaperShown() {
        StandBy.wallpaper = wallPicture();
        if (gallery != null) gallery.wallpaperChanged();
        if (rainGL == null || weatherLayer == null) return;
        if (liveWall) updateRain();
        else if (rainGL.getVisibility() == View.VISIBLE) rainGL.background(StandBy.wallpaper);
    }

    /**
     * Rain, drizzle or a storm: the rain falls over the whole screen (drawn by the front layer), and behind the
     * icons the wallpaper is seen through a wet window (RainGL, on the GPU).
     */
    private void updateRain() {
        if (weatherLayer == null) return;
        int m = weatherLayer.mode();
        boolean wet = m == WeatherLayer.RAIN || m == WeatherLayer.DRIZZLE || m == WeatherLayer.STORM;
        WeatherFront.fallingRain = wet;
        WeatherLayer.fallingRain = wet;
        if (rainGL == null) return;
        if (liveWall) { updateLive(); return; }
        boolean glass = wet && !rainFailed;
        rainGL.intensity(weatherLayer.level(), m == WeatherLayer.DRIZZLE, m == WeatherLayer.STORM);
        if (glass && rainGL.getVisibility() != View.VISIBLE) rainGL.background(currentWall());
        boolean on = glass && !weatherPaused;
        if (!on) wall.setVisibility(View.VISIBLE);              // the wallpaper view comes back before the rain goes
        else rainGL.cover(wallCover());
        rainGL.rain(on);
    }

    /** The wallpaper as it shows now (picture and weather tint): stands in for the rain until it has drawn. */
    private android.graphics.drawable.Drawable wallCover() { return wallCover(true); }

    /** The wallpaper as it shows now; withTheme=false leaves the launcher's theme factor to the overlay window itself. */
    private android.graphics.drawable.Drawable wallCover(boolean withTheme) {
        Bitmap b = currentWall();
        if (b == null) return null;
        android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(getResources(), b);
        float[] eff = withTheme ? composeDim(wallNow, themeDimFactor) : wallNow;
        if (!java.util.Arrays.equals(eff, identity())) d.setColorFilter(new android.graphics.ColorMatrixColorFilter(eff));
        return d;
    }

    /** The picture the wallpaper view shows now (the album-art one while music themes it). */
    private Bitmap currentWall() { return wallPicture(); }

    private Bitmap wallPicture() {
        android.graphics.drawable.Drawable d = wall.getDrawable();
        if (d instanceof android.graphics.drawable.TransitionDrawable)
            d = ((android.graphics.drawable.TransitionDrawable) d).getDrawable(1);
        if (d instanceof android.graphics.drawable.BitmapDrawable) return ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
        return baseWall;
    }

    void weatherPause(boolean p) {
        weatherPaused = p;
        updateRain();
        if (weatherLayer != null) weatherLayer.setPaused(p);
        if (weatherFront != null) { weatherFront.setVisibility(p ? View.GONE : View.VISIBLE); if (!p) weatherFront.wake(); }
    }
    private View homeTop;
    private CoverFlow flow;
    private final List<CoverFlow.Item> songHistory = new ArrayList<>();   // songs that played before (left of the strip)
    private final List<CoverFlow.Item> songForward = new ArrayList<>();   // songs we went back from (right, when the app has no queue)
    private CoverFlow.Item nowItem;
    private List<MediaSession.QueueItem> upcoming = new ArrayList<>();
    private LinearLayout navCard;
    private ImageView navArrow;
    private TextView navDist, navRoad, navEta;

    /** PanelActivity (Drive mode side panel) returns true. */
    boolean isPanel() { return false; }
    private Bitmap baseWall;          // the user's wallpaper (or the built-in one)
    private String wallKey = "";      // which song's colours the background currently shows ("" = normal wallpaper)
    private Bitmap pendingArt;
    private String pendingKey;
    private LinearLayout queue1, queue2;
    private MusicUi.TouchScroll queueScroll1;
    private View queuePanel2, queueHead1;
    private TextView speedTv, tempTv, placeTv, titleTv, artistTv;
    private final List<TextView> barClocks = new ArrayList<>(), barDates = new ArrayList<>();
    private final List<Ui.GlyphView> wifiViews = new ArrayList<>(), btViews = new ArrayList<>();
    private Ui.GlyphView weatherGlyph, playGlyph;
    private ControlTile wifiTile, btTile;
    private ControlTile.Moon moon;
    private FrameLayout root;
    private AppearanceScreen appearance;
    private StandByGallery gallery;
    private FloatPanel floatPanel;
    /** The playing song for the StandBy music face: cover, position and length (ms). */
    private Bitmap nowArt;
    private long nowPos, nowDur;
    private NavScreen navScreen;

    FrameLayout overlayRoot() { return root; }
    private final Theme.Listener themeListener = new Theme.Listener() { @Override public void onTheme(boolean dark) { applyTheme(true); } };
    private boolean shownDark;
    private ImageView artView;
    private ProgressLine progress;
    private GridView grid;
    private AppLibrary library;
    private TextView cancel;
    private LinearLayout pillRowCancel;
    private EditText search;
    private AppAdapter adapter;

    private final List<App> allApps = new ArrayList<>();
    private LocationManager lm;
    private Location lastLoc;
    private long lastFixAt;
    private MediaSessionManager msm;
    private MediaController controller;
    private boolean resumed, listenerAllowed;
    private String musicPkg;
    private String btTitle, btArtist;
    private boolean btPlaying;
    private final BtMusic bt = new BtMusic();
    private Bitmap btArt;
    /** Thumbnail link from the playing app (YouTube sends this instead of a bitmap). */
    private Uri nowArtUri;
    private long btDur, btPosMs, btPosAt;
    /** Last A2DP playing state the unit announced: 10 playing, 11 paused, -1 unknown. */
    private int btAudioState = -1;
    private int twMax = 40;
    /** True once the unit's own service reports the volume: then it is the only volume source used. */
    private boolean twVolume;
    private int lastVolStep = -1;
    // Unit volume requests in flight. The unit answers asynchronously and its replies can arrive after a newer
    // request (or be the level lowered for Maps' voice), so stepping from a stale reply made "+" go down.
    // Every level we ask for is remembered for a moment: its echo confirms the step, an echo of an earlier
    // step is ignored, and anything else is the unit's real level (a clamp, a knob, another app).
    private static final long TW_ASK_WINDOW = 1800L;
    private int twTarget = -1;
    private long twTargetAt;
    private final int[] askVal = new int[8];
    private final long[] askAt = new long[8];
    private int askNext, askCount;

    // ------------------------------------------------------------ music back to full after Google Maps speaks
    /**
     * When Google Maps' voice speaks, the unit lowers the music -- and on this unit it sometimes didn't come all the way
     * back. Glass Home watches for the navigation voice (Android tells which sounds are playing) and, a moment after
     * it stops, puts the volume back to what you had set and re-applies the equalizer.
     */
    private int userVol = -1, lastVolSeen = -1;
    private boolean navSpeaking;
    /** When you last turned the volume yourself (a one-step change from the keys), and when the voice began. */
    private long keyVolAt, navStartAt;
    private long navQuietAt, volRestoredAt;
    private android.media.AudioManager.AudioPlaybackCallback navVoiceCb;
    private boolean gone;

    private boolean navVoiceWindow() {
        return navSpeaking || android.os.SystemClock.elapsedRealtime() - navQuietAt < 3000;
    }

    /** A volume level the unit reported: yours, unless it's the lowered level while the voice speaks. */
    private void volSeen(int v) {
        lastVolSeen = v;
        if (!navVoiceWindow() && android.os.SystemClock.elapsedRealtime() - volRestoredAt > 2000) userVol = v;
    }

    private void watchNavVoice() {
        if (audio == null || android.os.Build.VERSION.SDK_INT < 26 || navVoiceCb != null) return;
        try {
            navVoiceCb = new android.media.AudioManager.AudioPlaybackCallback() {
                @Override public void onPlaybackConfigChanged(java.util.List<android.media.AudioPlaybackConfiguration> cs) {
                    boolean voice = false;
                    for (android.media.AudioPlaybackConfiguration c : cs) {
                        android.media.AudioAttributes at = c.getAudioAttributes();
                        if (at == null) continue;
                        int u = at.getUsage();
                        if (u == android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                                || u == android.media.AudioAttributes.USAGE_ASSISTANT) voice = true;
                    }
                    if (voice == navSpeaking) return;
                    navSpeaking = voice;
                    if (voice) navStartAt = android.os.SystemClock.elapsedRealtime();
                    android.util.Log.i("GlassVol", voice ? "navigation voice started" : "navigation voice ended");
                    if (!voice) {
                        navQuietAt = android.os.SystemClock.elapsedRealtime();
                        ui.removeCallbacks(restoreVol);
                        ui.postDelayed(restoreVol, 1500);
                    }
                }
            };
            audio.registerAudioPlaybackCallback(navVoiceCb, ui);
        } catch (Throwable t) {
            navVoiceCb = null;
            android.util.Log.w("GlassVol", "can't watch the navigation voice: " + t);
        }
    }

    private void unwatchNavVoice() {
        if (audio != null && navVoiceCb != null) {
            try { audio.unregisterAudioPlaybackCallback(navVoiceCb); } catch (Throwable ignored) {}
        }
        navVoiceCb = null;
    }

    private final Runnable restoreVol = new Runnable() {
        @Override public void run() {
            if (navSpeaking) return;
            // you turned it yourself while the voice spoke or just after: that is the level you want. Putting the
            // old one back here is what made "-" end up louder (and the unit's own restore then made "+" quieter).
            boolean turned = keyVolAt > 0 && keyVolAt >= navStartAt - 500;
            if (turned) android.util.Log.i("GlassVol", "volume turned during the voice: kept as you set it");
            try { if (AudioFx.on) AudioFx.apply(); } catch (Throwable ignored) {}      // the equalizer back on, as set
            if (userVol <= 0 || turned) return;
            if (twVolume) {
                // the last level the unit reported (the ducked one) against what you had set
                if (lastVolSeen >= 0 && lastVolSeen < userVol) {
                    android.util.Log.i("GlassVol", "music stayed lower after the voice (" + lastVolSeen + " < " + userVol + "): back up");
                    volRestoredAt = SystemClock.elapsedRealtime();
                    if (askUnitVolume(userVol)) lastVolStep = userVol;
                }
            } else if (audio != null) {
                int now = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                if (now < userVol) {
                    android.util.Log.i("GlassVol", "music stayed lower after the voice (" + now + " < " + userVol + "): back up");
                    volRestoredAt = SystemClock.elapsedRealtime();
                    audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, userVol, 0);
                }
            }
        }
    };

    /** Asks the unit's own service to route audio to Bluetooth (the request phone-link apps use). */
    private void acquireBtAudio() {
        try {
            String name = null;
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba != null) for (android.bluetooth.BluetoothDevice d : ba.getBondedDevices())
                if (name == null || d.getBluetoothClass() != null) name = d.getName();
            Intent i = new Intent("net.easyconn.a2dp.acquire");
            i.putExtra("bluetoothName", name == null || name.isEmpty() ? "phone" : name);
            sendBroadcast(i);
            // a music app playing on the unit itself would fight Bluetooth for the speakers: pause it
            if (msm == null) return;
            List<MediaController> list = msm.getActiveSessions(new ComponentName(this, MediaListener.class));
            for (MediaController m : list) {
                PlaybackState s = m.getPlaybackState();
                if (!isBt(m) && s != null && s.getState() == PlaybackState.STATE_PLAYING) m.getTransportControls().pause();
            }
        } catch (Exception e) {
            android.util.Log.w("GlassHome", "acquire bt audio", e);
        }
    }

    // ------------------------------------------------------------ which source really played last

    /** pkg (or "bt") -> wall-clock time it was last seen playing. Kept across restarts. */
    private java.util.HashMap<String, Long> lastPlayed;
    private long lastPlayedSaved;
    /** A source that hasn't played for this long is not shown when nothing plays (its session only holds an old song). */
    private static final long RECENT_MS = 6 * 3600_000L;

    private java.util.HashMap<String, Long> lastPlayed() {
        if (lastPlayed != null) return lastPlayed;
        lastPlayed = new java.util.HashMap<>();
        String s = getSharedPreferences("music", MODE_PRIVATE).getString("recent", "");
        for (String kv : s.split(";")) {
            int e = kv.lastIndexOf('=');
            if (e > 0) try { lastPlayed.put(kv.substring(0, e), Long.parseLong(kv.substring(e + 1))); } catch (Exception ignored) {}
        }
        return lastPlayed;
    }

    private void markPlayed(String src) {
        long now = System.currentTimeMillis();
        lastPlayed().put(src, now);
        if (now - lastPlayedSaved < 20_000) return;                // written at most every 20 s
        lastPlayedSaved = now;
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, Long> e : lastPlayed.entrySet()) b.append(e.getKey()).append('=').append(e.getValue()).append(';');
        getSharedPreferences("music", MODE_PRIVATE).edit().putString("recent", b.toString()).apply();
    }

    /** When src last played (0 = never seen playing, or too long ago to count). */
    private long playedAt(String src) {
        Long t = lastPlayed().get(src);
        return t == null || System.currentTimeMillis() - t > RECENT_MS ? 0 : t;
    }

    /** The phone's song is worth showing: it plays, the phone is connected, or it played a short while ago. */
    private boolean btRelevant() {
        return btPlaying || btPhoneConnected() || System.currentTimeMillis() - playedAt("bt") < 30 * 60_000L && playedAt("bt") > 0;
    }

    private void setBtPlaying(boolean on) {
        if (on) {
            if (btTitle == null) restoreBtSong();
            markPlayed("bt");
        }
        long now = SystemClock.elapsedRealtime();
        boolean changed = btPlaying != on;
        if (btPlaying && !on) { btPosMs += Math.max(0, now - btPosAt); btPosAt = now; }
        if (!btPlaying && on) { btPosAt = now; btActiveAt = now; }
        btPlaying = on;
        if (changed) { saveBtSong(); btAsks = 0; }
    }

    /** Titles that are status lines from the Bluetooth stack, not a song. */
    private static boolean validBtTitle(String t) {
        if (t == null) return false;
        String s = t.trim();
        if (s.isEmpty()) return false;
        String low = s.toLowerCase(Locale.US);
        return !low.equals("unknown") && !low.equals("unknown artist") && !low.equals("<unknown>")
                && !low.equals("bluetooth") && !low.contains("bluetooth audio disconnected")
                && !low.contains("no media") && !low.contains("no song");
    }

    // The phone names a song once, when it starts. If the theme wasn't running then (Android closes it when RAM is
    // short, or it was just updated), that name was gone and the player stayed blank until the next song.

    /** Shown while the phone plays but hasn't said what. */
    private static final String BT_NAMELESS = "Bluetooth music";
    /** The song came from the saved copy, not from the phone: whatever the phone says next replaces it. */
    private boolean btGuess;
    private long btCheckedAt;

    private void saveBtSong() {
        if (btTitle == null) return;
        try {
            long now = SystemClock.elapsedRealtime();
            getSharedPreferences("music", MODE_PRIVATE).edit().putString("btsong", new org.json.JSONObject()
                    .put("title", btTitle).put("artist", btArtist == null ? "" : btArtist).put("dur", btDur)
                    .put("pos", btPosMs + (btPlaying ? now - btPosAt : 0)).put("playing", btPlaying)
                    .put("at", now).put("boot", System.currentTimeMillis() - now).toString()).apply();
        } catch (org.json.JSONException ignored) {}
    }

    /** The saved song into the stash, only while it can still be the one playing (same start of the unit, not over yet). */
    private boolean loadBtSong() {
        String s = getSharedPreferences("music", MODE_PRIVATE).getString("btsong", null);
        if (s == null) return false;
        try {
            org.json.JSONObject o = new org.json.JSONObject(s);
            long now = SystemClock.elapsedRealtime(), age = now - o.getLong("at"), pos = o.getLong("pos"), dur = o.getLong("dur");
            if (age < 0 || Math.abs(System.currentTimeMillis() - now - o.getLong("boot")) > 120_000L) return false;
            if (o.getBoolean("playing")) {
                pos += age;
                if (pos > (dur > 0 ? dur : 4 * 60_000L)) return false;      // that song has ended: better none than a wrong one
            } else if (age > 20 * 60_000L) return false;
            stashTitle = o.getString("title"); stashArtist = o.getString("artist"); stashArt = null;
            stashDur = dur; stashPos = pos; stashAt = now;
            return true;
        } catch (org.json.JSONException e) {
            return false;
        }
    }

    /**
     * Music is heard, but no app on the unit has a player running: then it is the phone. (This unit's Bluetooth plays
     * the sound itself and doesn't tell apps; after a restart of the theme YouTube Music's paused song was shown.)
     */
    private boolean onlyPhoneSounds() {
        if (Build.VERSION.SDK_INT < 26) return false;
        try {
            for (android.media.AudioPlaybackConfiguration p : audio.getActivePlaybackConfigurations()) {
                int u = p.getAudioAttributes().getUsage();
                if (u == android.media.AudioAttributes.USAGE_MEDIA || u == android.media.AudioAttributes.USAGE_GAME || u == android.media.AudioAttributes.USAGE_UNKNOWN) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private long btAskedAt = -60_000;
    private int btAsks;
    private String btLook;

    private void btSongFromUnit(String title, String artist) {
        if (gone || !validBtTitle(title)) return;
        title = title.trim();
        if (!btPhoneConnected() && !bt.streaming() && !btPlaying) return;   // the unit's app can hold an old answer
        boolean phoneSound = audio != null && audio.isMusicActive() && !unitAppPlaying();
        boolean playing = btAudioState == 10 || (btAudioState != 11 && (btPlaying || phoneSound));
        if (title.equals(btTitle)) {                            // the saved/guessed song was right: its position stays
            btGuess = false;
            String ar = artist == null ? "" : artist.trim();
            boolean changed = false;
            if (!ar.isEmpty() && !ar.equals(btArtist)) { btArtist = ar; saveBtSong(); changed = true; }
            if (playing && !btPlaying) { setBtPlaying(true); changed = true; }
            if (changed) refreshMusic();
            return;
        }
        if (btTitle != null && !btGuess) return;                // a real, newer broadcast already named this song
        if (title.equals(stashTitle)) return;                   // left over from before the phone went away: may not be this song
        if (newBtSong(title, artist, playing)) repickSource();
    }

    /**
     * The phone sends the name when its sound starts. If it was already playing while Bluetooth was still connecting,
     * nobody heard it, and there is no way to ask again: a short pause and play makes the phone say it. Only when tapped.
     */
    private final View.OnClickListener askPhoneAgain = new View.OnClickListener() {
        @Override public void onClick(View v) {
            if (!btPlaying || btTitle != null || lastCallState >= 0 || !bt.press(BtMusic.PAUSE)) return;
            android.util.Log.i("GlassHome", "bt song: pause and play, so the phone says its name");
            v.setClickable(false);                              // one tap is enough (showMusic turns it on again)
            shownStamp = null;
            ui.postDelayed(new Runnable() { @Override public void run() { acquireBtAudio(); bt.press(BtMusic.PLAY); } }, 1000);
            ui.postDelayed(new Runnable() { @Override public void run() {
                if (!btPlaying && lastCallState < 0) bt.press(BtMusic.PLAY);      // never leave it paused
            } }, 3500);
        }
    };

    /** True when a real app on the unit (not the phone's A2DP link) is actually playing right now. */
    private boolean unitAppPlaying() {
        if (listenerAllowed && msm != null) {
            try {
                for (MediaController m : msm.getActiveSessions(new ComponentName(this, MediaListener.class))) {
                    if (isBt(m)) continue;
                    String p = m.getPackageName();
                    if ("com.android.server.telecom".equals(p)) continue;
                    PlaybackState s = m.getPlaybackState();
                    if (s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING)) return true;
                }
                return false;
            } catch (Throwable ignored) {}
        }
        if (controller != null && !isBt(controller)) {
            try {
                PlaybackState s = controller.getPlaybackState();
                return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
            } catch (Throwable ignored) {}
        }
        return false;
    }

    /** Asks the unit's Bluetooth itself instead of only waiting for its announcements, and retries a missing cover / length. */
    private void btCatchUp(boolean force) {
        if (gone) return;
        long now = SystemClock.elapsedRealtime();
        // Checked along with the one-second progress loop: app / Bluetooth switches react at once, while the
        // expensive parts (song lookup, cover, length) keep their own limits below.
        if (!force && now - btCheckedAt < 800) return;
        btCheckedAt = now;
        if (audio == null) return;
        if (!btPhoneConnected()) {
            if (!bt.streaming()) btAudioState = -1;
            if (btPlaying && !bt.streaming()) { setBtPlaying(false); repickSource(); }
            return;
        }
        boolean sound = audio.isMusicActive();
        boolean appPlays = unitAppPlaying();
        boolean phoneSound = sound && !appPlays && (bt.streaming() || onlyPhoneSounds());
        String look = "sound " + sound + ", phone streaming " + phoneSound + ", app plays " + appPlays + ", known playing " + btPlaying;
        if (!look.equals(btLook)) { btLook = look; android.util.Log.i("GlassHome", "bt check: " + look); }
        if (appPlays) {                                         // music from the unit itself: not the phone's turn
            boolean currentPlays = false;
            if (controller != null && !isBt(controller)) {
                try {
                    PlaybackState cs = controller.getPlaybackState();
                    currentPlays = cs != null && (cs.getState() == PlaybackState.STATE_PLAYING
                            || cs.getState() == PlaybackState.STATE_BUFFERING);
                } catch (Throwable ignored) {}
            }
            if (btPlaying && !phoneSound) { setBtPlaying(false); repickSource(); }
            else if (!currentPlays) repickSource();              // a unit app started while a paused/BT source was shown
            return;
        }
        boolean changed = false;
        if (btAudioState == 10) {
            if (!btPlaying) { setBtPlaying(true); changed = true; }
        } else if (btAudioState == 11) {
            if (btPlaying) { setBtPlaying(false); changed = true; }
        } else if (!btPlaying && phoneSound && !navVoiceWindow()) { setBtPlaying(true); changed = true; }   // its "playing" was missed
        else if (btPlaying && !sound) { setBtPlaying(false); changed = true; }
        if (btPlaying && (btTitle == null || btGuess || force)) {
            String[] song = bt.song();
            String before = btTitle;
            if (song != null) {
                if (newBtSong(song[0], song[1])) changed |= !song[0].equals(before);
            } else if (btTitle == null) restoreBtSong();
            // (this unit's Android keeps no song for bt.song(): its own Bluetooth app does)
            // Three quick asks are enough for one song; if the phone stayed silent, try a short round again a minute later.
            if (btTitle == null && btAsks >= 3 && now - btAskedAt >= 60_000) btAsks = 0;
            if ((btTitle == null || btGuess) && btAsks < 3 && now - btAskedAt >= 6000 && tw.askSong()) { btAskedAt = now; btAsks++; }
            if (btTitle != null && !btTitle.equals(before)) changed = true;
        }
        if (btTitle != null) {
            if (btArt == null) btArtLookup();                 // no internet when the song began: ArtCache / BtMusic limit how often
            if (btDur == 0) btLengthLookup();
        }
        if (changed) repickSource();
    }

    /** When the phone's Bluetooth music last started or changed song (0 = never). */
    private long btActiveAt;
    /** When each app on the unit was last started or changed song. */
    private final java.util.HashMap<String, Long> appPlayingSince = new java.util.HashMap<>();
    /** Last title seen from each app, so a new song counts as a new start and beats a stale Bluetooth title. */
    private final java.util.HashMap<String, String> appTrack = new java.util.HashMap<>();

    /** Something changed on the Bluetooth side: look again at which source should be on screen. */
    private void repickSource() {
        if (gone) return;
        if (!listenerAllowed || msm == null) { refreshMusic(); return; }
        try { pickController(msm.getActiveSessions(new ComponentName(this, MediaListener.class))); }
        catch (Throwable t) { refreshMusic(); }
    }

    private boolean newBtSong(String title, String artist) {
        return newBtSong(title, artist, true);
    }

    /** A song announcement: marks it playing unless the caller knows the phone is paused. Returns true when it changed. */
    private boolean newBtSong(String title, String artist, boolean markPlaying) {
        if (!validBtTitle(title)) return false;
        title = title.trim();
        String ar = artist == null ? "" : artist.trim();
        long now = SystemClock.elapsedRealtime();
        boolean changed = false;
        btGuess = false;
        lastSessionTitle = "";
        if (title.equals(btTitle)) {
            if (!ar.isEmpty() && !ar.equals(btArtist)) { btArtist = ar; changed = true; }
            if (markPlaying && !btPlaying) { setBtPlaying(true); changed = true; }
            else if (!markPlaying && btPlaying) { setBtPlaying(false); changed = true; }
            if (btArt == null) btArtLookup();                 // same song, still no cover: try again (cache limits how often)
            if (btDur == 0) btLengthLookup();                 // ...and still no length (BtMusic: at most once a minute)
            return changed;
        }
        btTitle = title;
        stashTitle = null;                                      // a real announcement: nothing to bring back
        stashArtist = null; stashArt = null; stashDur = 0; stashPos = 0;
        btArtist = ar;
        btArt = null;
        btDur = 0;
        btPosMs = 0;
        btPosAt = now;
        if (markPlaying) {
            btPlaying = true;
            btActiveAt = now;                                   // a new phone song: Bluetooth is what you're listening to
            markPlayed("bt");
            btAsks = 0;
        } else if (btPlaying) {
            btPlaying = false;
        }
        saveBtSong();
        // old song's cover lookup is already guarded by title; start the new one only when something is missing
        btArtLookup();
        btLengthLookup();
        return true;
    }

    /** The song's length (and a second chance at the cover) from iTunes / Deezer: Bluetooth here sends neither. */
    private void btLengthLookup() {
        if (btTitle == null) return;
        String[] cl = MusicUi.clean(btTitle);
        bt.lookup(btTitle, cl[0] + " " + btWho(), cl[0], Ui.dp(320), new BtMusic.ArtListener() {
            @Override public void onArt(String forTitle, Bitmap art, long d) {
                if (gone || forTitle == null || !forTitle.equals(btTitle)) return;
                if (btArt == null && art != null) { btArt = art; ArtCache.put(btArtKey(), art); }
                if (d > 0) { btDur = d; saveBtSong(); }
                if (controller == null || isBt(controller)) refreshMusic();
            }
        });
    }

    // ------------------------------------------------------------ calls: a banner at the top, never the whole screen

    private TopBanner banner;
    private String callName, callNumber;
    private int lastCallState = -1, lastTwVol = -1;
    private long volBroadcastAt;
    private boolean reverseOn;
    private long callChangedAt;

    /**
     * The call can't be going on any more (Bluetooth turned off, the phone went away): the unit may never send
     * "call ended" then, so end the banner ourselves instead of leaving it over the screen.
     */
    void callGone(String why) {
        if (lastCallState < 0 && (banner == null || !banner.callShowing())) return;
        android.util.Log.i("GlassHome", "call banner closed: " + why);
        callEvent(Tw.TERMINATED, null);
        if (phone != null) phone.showRecents();
    }

    /** Bluetooth off, or the phone's link dropped, while a call is up. */
    private final BroadcastReceiver btCallRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String act = i.getAction();
            if (android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED.equals(act)) {
                int st = i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1);
                if (st == android.bluetooth.BluetoothAdapter.STATE_OFF || st == android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF) callGone("bluetooth off");
            } else if ("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED".equals(act)) {
                if (i.getIntExtra("android.bluetooth.profile.extra.STATE", -1) == 0) callGone("hands-free disconnected");
            }
        }
    };

    /**
     * While a call banner is up, every 2 seconds: is Bluetooth still on, and does the phone still have a call?
     * Some units send no "call ended" (hung up on the phone, Bluetooth off): two "no call" answers in a row end it.
     */
    private int noCallSeen;
    private final Runnable callWatch = new Runnable() {
        @Override public void run() {
            if (lastCallState < 0 && (banner == null || !banner.callShowing())) { noCallSeen = 0; return; }
            try {
                android.bluetooth.BluetoothAdapter ba = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
                if (ba != null && !ba.isEnabled()) { callGone("bluetooth off (check)"); return; }
            } catch (Throwable ignored) {}
            Boolean still = tw == null ? null : tw.callStillThere();
            noCallSeen = Boolean.FALSE.equals(still) ? noCallSeen + 1 : 0;
            if (noCallSeen >= 2) { noCallSeen = 0; callGone("no call on the phone any more"); return; }
            ui.postDelayed(this, 2000);
        }
    };

    private void callEvent(int state, String number) {
        if (number != null && !number.isEmpty() && !number.equals(callNumber)) { callNumber = number; callName = null; }
        if (callName == null && callNumber != null) callName = contactName(callNumber);
        boolean changed = state != lastCallState;
        lastCallState = state == Tw.TERMINATED ? -1 : state;
        android.util.Log.i("GlassHome", "call state " + state + " " + callNumber + " " + callName);
        if (banner != null) banner.call(state, callName, callNumber);
        ui.removeCallbacks(callWatch);
        noCallSeen = 0;
        if (state != Tw.TERMINATED && state >= 0) ui.postDelayed(callWatch, 2500);
        if (updates != null) updates.visibility();
        if (state == Tw.TERMINATED) { callName = null; callNumber = null; return; }
        if (changed && (state == Tw.INCOMING || state == Tw.WAITING || state == Tw.DIALING || state == Tw.ALERTING || state == Tw.ACTIVE))
            keepCallSmall();
    }

    /** The unit opens its full-screen call page on a call: watch for it for a few seconds and put back what was there. */
    private void keepCallSmall() {
        callChangedAt = SystemClock.elapsedRealtime();
        ui.removeCallbacks(pushBackCall);
        for (long d : new long[]{450, 1100, 2200, 3600}) ui.postDelayed(pushBackCall, d);
    }

    private final Runnable pushBackCall = new Runnable() {
        @Override public void run() {
            if (SystemClock.elapsedRealtime() - callChangedAt > 5000 || lastCallState < 0) return;
            String[][] fb = Safety.frontAndBefore(MainActivity.this);
            if (fb == null || fb[0] == null || !"com.tw.bt".equals(fb[0][0])) return;
            String[] before = fb[1];
            boolean reversing = reverseOn || Boolean.TRUE.equals(Safety.reversing(MainActivity.this));
            android.util.Log.i("GlassHome", "call page came up over " + (before == null ? "?" : before[0] + "/" + before[1])
                    + (reversing ? " (reversing)" : "") + ": back to it");
            try {
                if (reversing || (before != null && before[0].startsWith(Safety.REVERSE))) {
                    if (!reversing) return;                                    // camera already closed: leave it
                    startActivity(new Intent().setClassName(Safety.REVERSE, Safety.REVERSE + ".ReverseActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } else if (before == null || before[0].equals(getPackageName())) {
                    startActivity(new Intent(MainActivity.this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                } else {
                    Intent li = getPackageManager().getLaunchIntentForPackage(before[0]);
                    if (li == null) li = new Intent(MainActivity.this, MainActivity.class);
                    li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    li.removeFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    startActivity(li);                                         // its task comes back as it was
                }
            } catch (Throwable t) {
                android.util.Log.w("GlassHome", "call page: can't go back: " + t);
            }
        }
    };

    /** Name saved for this number in the unit's phone book, if any. */
    private String contactName(String number) {
        try (android.database.Cursor c = getContentResolver().query(
                Uri.withAppendedPath(android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                new String[]{android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Throwable ignored) {}
        return null;
    }

    /** The phone went (or Bluetooth turned off): forget its last song, so an old title never shows as if playing now. */
    private void forgetBtSong(String why) {
        boolean had = btTitle != null || btPlaying;
        if (btTitle != null) {
            android.util.Log.i("GlassHome", "bt song forgotten (" + why + "): " + btTitle);
            stashTitle = btTitle; stashArtist = btArtist; stashArt = btArt; stashDur = btDur;
            stashPos = btPosMs + (btPlaying ? Math.max(0, SystemClock.elapsedRealtime() - btPosAt) : 0);
            stashAt = SystemClock.elapsedRealtime();
        } else {
            stashTitle = null; stashArtist = null; stashArt = null; stashDur = 0; stashPos = 0;
        }
        btTitle = null;
        btArtist = null;
        btArt = null;
        lastSessionTitle = "";
        btGuess = false;
        btDur = 0;
        btPosMs = 0;
        btPosAt = SystemClock.elapsedRealtime();
        btAudioState = -1;
        btPlaying = false;
        btActiveAt = 0;
        btAsks = 0;
        try { getSharedPreferences("music", MODE_PRIVATE).edit().remove("btsong").apply(); } catch (Throwable ignored) {}
        if (had) repickSource();
    }

    /** The song forgotten last, and when: a pause can look like the phone leaving (it lets go of the audio link). */
    private String stashTitle, stashArtist;
    private Bitmap stashArt;
    private long stashDur, stashPos, stashAt;

    /**
     * Sound from the phone again but no song known: the phone only announces a song when it changes, so a
     * resume after a long pause would stay blank. Bring back the song that was forgotten in the last 20 minutes;
     * if the phone is really on a new song, its announcement replaces it a moment later.
     */
    private void restoreBtSong() {
        if (btTitle != null) return;
        if (stashTitle == null || SystemClock.elapsedRealtime() - stashAt > 20 * 60_000L) {
            stashTitle = null; stashArtist = null; stashArt = null; stashDur = 0; stashPos = 0;
            if (!loadBtSong()) return;
        }
        if (!validBtTitle(stashTitle)) { stashTitle = null; return; }
        btGuess = true;                                         // a remembered name, not a fresh announcement
        android.util.Log.i("GlassHome", "bt song back after resume: " + stashTitle);
        btTitle = stashTitle; btArtist = stashArtist; btArt = stashArt; btDur = stashDur;
        btPosMs = stashPos; btPosAt = SystemClock.elapsedRealtime();
        stashTitle = null; stashArtist = null; stashArt = null;
        markPlayed("bt");
        if (btArt == null) btArtLookup();
        if (btDur == 0) btLengthLookup();
    }

    /** First artist only ("A, B and 2 more" -> "A"), or the part after "|" in the title. */
    private String btWho() {
        String[] cl = MusicUi.clean(btTitle);
        String who = btArtist == null ? "" : btArtist.replaceAll("(?i)\\s+and\\s+\\d+\\s+more.*$", "").split(",")[0].trim();
        if (who.isEmpty() && cl[1] != null) who = cl[1].split("[,\u00B7]")[0].trim();
        return who;
    }

    /** Last title already seen on the Bluetooth media session, so the first snapshot does not replace a newer broadcast. */
    private String lastSessionTitle = "";

    private String btArtKey() { return ArtCache.key(btTitle, btWho()); }

    /** Bluetooth sends no pictures: the cover comes from the same cache as Up Next (memory, disk, then iTunes). */
    private void btArtLookup() {
        if (btTitle == null || gone) return;
        final String forTitle = btTitle, key = btArtKey();
        Bitmap b = ArtCache.get(this, key);
        if (b != null) { btArt = b; if (controller == null || isBt(controller)) refreshMusic(); return; }
        ArtCache.want(this, key, null, MusicUi.clean(btTitle)[0], btWho(), new Runnable() {
            @Override public void run() {
                if (gone || !forTitle.equals(btTitle)) return;
                Bitmap a = ArtCache.get(MainActivity.this, key);
                android.util.Log.i("GlassHome", "bt cover " + (a != null ? "found" : "missing") + " for " + forTitle);
                if (a != null) { btArt = a; if (controller == null || isBt(controller)) refreshMusic(); }
            }
        });
    }

    /** The unit's Bluetooth app announces the song itself (com.tw.btmusic.info) instead of via media sessions. */
    private final BroadcastReceiver btMusic = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String act = i.getAction();
            if (gone) return;
            android.util.Log.i("GlassHome", "bt music " + act + " " + i.getExtras());
            if ("com.android.getelementattrrsp".equals(act) || "com.tw.btmusic.info".equals(act)) {
                if (!btPhoneConnected() && !bt.streaming() && !btLinkUp() && !btPlaying) return;   // stale broadcast after disconnect / BT off
                String t = "com.android.getelementattrrsp".equals(act) ? i.getStringExtra("trackTitle") : i.getStringExtra("musicTitle");
                String ar = "com.android.getelementattrrsp".equals(act) ? i.getStringExtra("artist") : i.getStringExtra("musicaArtist");
                if (!validBtTitle(t)) return;
                boolean playing = btAudioState == 10 || (btAudioState != 11 && (btPlaying || (audio != null && audio.isMusicActive() && !unitAppPlaying())));
                if (newBtSong(t.trim(), ar == null ? "" : ar.trim(), playing)) repickSource();
            } else if ("android.bluetooth.a2dpsink.profile.action.PLAYING_STATE_CHANGED".equals(act)) {
                int st = i.getIntExtra("android.bluetooth.profile.extra.STATE", -1);
                btAudioState = st == 10 ? 10 : st == 11 ? 11 : -1;
                if (st == 10) {
                    boolean was = btPlaying;
                    if (!was) acquireBtAudio();
                    setBtPlaying(true);
                    repickSource();
                } else if (st == 11 || st == 0) {
                    setBtPlaying(false);
                    repickSource();
                }
            } else {
                repickSource();
            }
        }
    };

    private static boolean isBt(MediaController m) {
        return m != null && "com.android.bluetooth".equals(m.getPackageName());
    }

    static final class App {
        final String label;
        final ComponentName cn;
        App(String l, ComponentName c) { label = l; cn = c; }
    }

    // ------------------------------------------------------------ lifecycle

    // ------------------------------------------------------------ the Screen Saver stays until it is tapped

    /** The face the closed older window was showing (onlyThisOne), or -1. */
    private int carrySaver = -1;
    private long homeKeyAt = -60_000;
    private boolean askHomeAfterSaver;
    private int saverTries;

    /** Android says "Home was pressed" to everyone. On these units a swipe can set it off too. */
    private final BroadcastReceiver homeKeyRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if ("homekey".equals(i.getStringExtra("reason"))) homeKeyAt = SystemClock.elapsedRealtime();
        }
    };

    /** Something came over the Screen Saver: look a few times what it is (a slow unit needs a moment to show it). */
    private void watchSaver() {
        ui.removeCallbacks(saverBack);
        saverTries = 0;
        if (!isPanel() && !isFinishing() && screensaverShowing()) ui.postDelayed(saverBack, 200);
    }

    /**
     * With no Home app set to "Always", a stray Home during the Screen Saver opens Android's "choose a Home app"
     * question. Only for that question the Screen Saver comes back; the reverse camera, a call or another app stay.
     */
    private final Runnable saverBack = new Runnable() {
        @Override public void run() {
            if (resumed || isFinishing() || !screensaverShowing()) return;
            if (reverseOn || lastCallState >= 0 || !Safety.clear(MainActivity.this)) return;
            String[][] f = Safety.frontAndBefore(MainActivity.this);
            boolean chooser = f != null && f[0] != null ? HomeApp.isChooser(f[0][0], f[0][1])
                    : SystemClock.elapsedRealtime() - homeKeyAt < 4000 && HomeApp.current(MainActivity.this) == HomeApp.Choice.NONE;
            if (chooser) {
                android.util.Log.i("GlassHome", "Home question came over the Screen Saver: back to it");
                askHomeAfterSaver = true;
                toFront(saverTries >= 2);
            }
            if (++saverTries < 6) ui.postDelayed(this, 400);
        }
    };

    /** This very window back in front, as it was. plain = with a normal start, if moving the task did nothing. */
    private void toFront(boolean plain) {
        try {
            if (!plain) for (android.app.ActivityManager.AppTask t : ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getAppTasks())
                if (t.getTaskInfo().persistentId == getTaskId()) { t.moveToFront(); return; }
            startActivity(new Intent(this, MainActivity.class).putExtra("keep", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException e) {
            android.util.Log.w("GlassHome", "screen saver: can't come back", e);
        }
    }

    /** Tapped away. If the Home question had come up over it, ask it now: "Always" ends it for good. */
    void leftScreenSaver() {
        if (!askHomeAfterSaver) return;
        askHomeAfterSaver = false;
        ThemeMode.askToBeHome(this);
    }

    /** Home opened the theme in a window of its own while the Screen Saver ran in the older one: carry on with it. */
    private void carryOnSaver(Intent i) {
        int style = carrySaver;
        carrySaver = -1;
        if (style < 0 || i == null || asksForScreen(i) || i.getStringExtra("screen") != null || Gearware.showing()) return;
        if (i.hasCategory(Intent.CATEGORY_HOME) || i.getBooleanExtra("keep", false)) gallery.resume(style);
    }

    /** The launcher that is on screen (or was last). */
    private static java.lang.ref.WeakReference<MainActivity> current;

    /**
     * Android keeps the Home screen apart from an app opened with its icon. Opened with the icon and then chosen as the
     * Home app, the theme would run twice: twice the memory, GPS, banners. The new one takes over, the older one goes.
     */
    private void onlyThisOne() {
        MainActivity old = current == null ? null : current.get();
        current = new java.lang.ref.WeakReference<>(this);
        if (old == null || old == this || old.isDestroyed()) return;
        android.util.Log.i("GlassHome", "already open in another task: closing the older one");
        if (old.screensaverShowing()) carrySaver = old.gallery.style();
        Gearware.hide();
        old.finishAndRemoveTask();
    }

    /** Keeps every brightness indicator in step with Android's real system brightness. */
    private final NightDim.Listener brightnessListener = new NightDim.Listener() {
        @Override public void onBrightness(int level) { syncBrightnessUi(level); }
    };
    private final NightDim.DimListener dimListener = new NightDim.DimListener() {
        @Override public void onThemeDim(float factor) { applyThemeDim(factor); }
    };
    private float themeDimFactor = 1f;

    /** Unified theme factor: safely dims or brightens the UI/wallpaper colour matrix and rain shader, never overlays. */
    private void applyThemeDim(float factor) {
        float f = Float.isNaN(factor) ? 1f : Math.max(NightDim.MIN_THEME_FACTOR, Math.min(NightDim.MAX_THEME_FACTOR, factor));
        themeDimFactor = f;
        if (root instanceof DimLayout) ((DimLayout) root).setThemeDim(f);
        if (banner != null) banner.setThemeDim(f);
        if (gallery != null) gallery.themeDimmed();
        applyRainTint();
    }

    private static float[] composeDim(float[] mat, float factor) {
        float[] out = mat.clone();
        if (Math.abs(factor - 1f) < 0.0005f) return out;
        for (int row = 0; row < 3; row++)
            for (int col = 0; col < 5; col++) out[row * 5 + col] *= factor;
        return out;
    }

    /** RainGL is a SurfaceView outside the root window layer: its shader gets the same colour matrix and theme factor. */
    private void applyRainTint() {
        if (rainGL == null) return;
        if (liveSky()) {                                 // dark mode darkens the wallpaper more than the weather over it
            rainGL.base(wallNow[0]);
            rainGL.tint(Math.abs(themeDimFactor - 1f) < 0.0005f ? null : composeDim(identity(), themeDimFactor));
            return;
        }
        if (Math.abs(themeDimFactor - 1f) < 0.0005f) {
            boolean plain = java.util.Arrays.equals(wallNow, identity());
            rainGL.tint(plain ? null : wallNow.clone());
        } else {
            rainGL.tint(composeDim(wallNow, themeDimFactor));
        }
    }
    private boolean brightnessDeniedNotified;

    private void syncBrightnessUi(int level) {
        int lvl = NightDim.clampLevel(level);
        float f = NightDim.sliderValue(lvl);
        if (briSlider != null) briSlider.set(f);
        if (cc != null) cc.brightness(f);
        if (brightnessPopupSlider != null && !brightnessPopupSlider.isDragging()) {
            brightnessPopupSlider.set(f);
            if (brightnessPopupPct != null) brightnessPopupPct.setText(NightDim.label(lvl));
        }
        if (appearance != null && appearance.view.getVisibility() == View.VISIBLE) appearance.refresh();
    }

    private void applyBrightnessPercent(int level) {
        if (NightDim.get(this).setBrightness(level)) {
            brightnessDeniedNotified = false;
        } else if (!brightnessDeniedNotified) {
            brightnessDeniedNotified = true;
            Toast.makeText(this, NightDim.get(this).failureMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onCreate(Bundle b) {
        final long startedAt = SystemClock.elapsedRealtime();
        super.onCreate(b);
        if (!isPanel()) onlyThisOne();
        if (!isPanel()) ThemeMode.onOpened(this, getIntent());   // opening iPad Theme switches it on (see ThemeMode)
        if (!isPanel()) Stats.init(this);
        NightDim.start(this);
        NightDim.get(this).addListener(brightnessListener);
        NightDim.get(this).addDimListener(dimListener);
        AudioFx.init(this);                 // bring back the saved equalizer
        RouteHub.restore(this);             // a route picked in "Where to?" survives Glass Home being closed by the unit
        Ui.density = Fit.apply(this);      // fit any head-unit screen (designed on 1280 x 720)
        Ui.fonts(this);
        Icons.loadPlaceholder(this);
        Theme.init(this);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        WindowManager.LayoutParams at = w.getAttributes();
        // Use the fastest rate this panel actually offers (60 on the head unit, higher if a mode exists).
        android.view.Display display = w.getWindowManager().getDefaultDisplay();
        float bestRate = 60f;
        if (Build.VERSION.SDK_INT >= 23) {
            android.view.Display.Mode current = display.getMode();
            android.view.Display.Mode pick = current;
            for (android.view.Display.Mode m : display.getSupportedModes()) {
                boolean sameSize = m.getPhysicalWidth() == current.getPhysicalWidth()
                        && m.getPhysicalHeight() == current.getPhysicalHeight();
                if (sameSize && m.getRefreshRate() > pick.getRefreshRate() + 0.5f) pick = m;
            }
            at.preferredDisplayModeId = pick.getModeId();
            bestRate = pick.getRefreshRate();
        }
        at.preferredRefreshRate = bestRate > 1f ? bestRate : 60f;
        w.setAttributes(at);
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));

        root = new DimLayout(this);
        applyThemeDim(NightDim.get(this).themeFactor());
        wall = new ImageView(this);
        wall.setScaleType(ImageView.ScaleType.FIT_XY);
        root.addView(wall, new FrameLayout.LayoutParams(-1, -1));
        liveWall = !isPanel();
        makeRain();
        weatherLayer = new WeatherLayer(this);                 // sun / rain / clouds / stars over the wallpaper
        rainGL.bolt = weatherLayer.bolt;                       // a storm's lightning lights up the wet glass
        weatherLayer.mood = new Runnable() { @Override public void run() { wallFilter(true); updateRain(); } };
        root.addView(weatherLayer, new FrameLayout.LayoutParams(-1, -1));
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int bt, int ol, int ot, int or, int ob) {
                if (r - l > 0 && (r - l != or - ol || bt - t != ob - ot)) reloadWallpaper(r - l, bt - t);
            }
        });
        netTvs.clear();                                  // the home screen is built anew: forget the old speed lines
        home = isPanel() ? buildPanel() : buildHome();
        apps = buildApps();
        tw = new Tw(this, new Tw.Listener() {
            @Override public void onCall(int state, String number, boolean outgoing) {
                if (state == Tw.TERMINATED) phone.showRecents();
                callEvent(state, number);
            }
            @Override public void onCallName(String number, String name) {
                if (name == null || name.trim().isEmpty()) return;
                callName = name.trim();
                if (number != null && !number.isEmpty()) callNumber = number;
                if (banner != null && banner.callShowing() && lastCallState >= 0) banner.call(lastCallState, callName, callNumber);
            }
            @Override public void onReverse(boolean on) { reverseOn = on; }
            @Override public void onBtSong(String title, String artist) { btSongFromUnit(title, artist); }
            @Override public void onPhoneConnected(boolean connected) {
                phone.refresh();
                updateRadios();
                if (!connected) callGone("phone disconnected");     // no phone, no call: the banner must not stay
            }
            @Override public void onVolume(int value) {
                twVolume = true;
                long now = android.os.SystemClock.elapsedRealtime();
                boolean voice = navVoiceWindow();
                boolean ours = twTarget == value && now - twTargetAt < TW_ASK_WINDOW;
                if (!ours && asked(value, now)) {
                    // an earlier step's reply (or a query answer from before our newest step): taking it would step back
                    android.util.Log.i("GlassVol", "unit volume stale reply " + value + " (latest ask " + twTarget + ")");
                    return;
                }
                boolean pending = twTarget >= 0 && now - twTargetAt < TW_ASK_WINDOW;
                int askedFor = twTarget;
                if (ours) twTarget = -1;                       // confirmed; the level stays in askVal for late echoes
                else if (pending && !voice) {
                    // not one of our steps: a real level (the unit's top is lower than asked, or it changed elsewhere)
                    if (value > 0 && value < askedFor && askedFor == twMax) twMax = value;
                    twTarget = -1;
                }
                // The system handled a volume key in another app (Android broadcasts every volume change): our card
                // must cover the unit's box.
                boolean external = now - volBroadcastAt < 900;
                if (!ours && lastTwVol >= 0 && Math.abs(value - lastTwVol) <= 2 && value != lastTwVol)
                    keyVolAt = now;                                          // one step: a key / knob, i.e. you
                if (banner != null) {
                    banner.keep();
                    if (!ours && lastTwVol >= 0 && !banner.callShowing() && !voice
                            && (value != lastTwVol || external))
                        banner.volume(value, twMax > 0 ? Math.max(twMax, value) : 40);
                    banner.wallpaper(currentWall());
                }
                android.util.Log.i("GlassVol", "unit volume " + lastTwVol + " -> " + value
                        + (voice ? " (voice)" : "") + (ours ? " (ours)" : ""));
                lastTwVol = value;
                volSeen(value);
                if (value > twMax) twMax = value;
                if (volume != null && twMax > 0) volume.set(value / (float) twMax);
                if (floatPanel != null && twMax > 0) floatPanel.setVolume(value / (float) twMax);
            }
        });
        phone = new PhoneScreen(this, tw);
        setup = new SetupScreen(this);
        if (banner != null) banner.destroy();
        banner = new TopBanner(this, new TopBanner.Actions() {
            // (theme dim factor is set below, once the banner is created)
            @Override public void answer() { tw.answer(); keepCallSmall(); }
            @Override public void hangUp() { tw.hangUp(); }
            @Override public void volume(float f) { MainActivity.this.setVolume(f); if (volume != null) volume.set(f); }
            @Override public void volumeDone() { lastVolStep = -1; ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250); }
            @Override public boolean behind(android.graphics.Canvas c, boolean views, long since) {
                int w = root.getWidth(), h = root.getHeight();
                if (!resumed || isPanel() || w == 0 || h == 0) return false;
                // The banner window has its own DimLayout: draw the scene untinted here so the theme factor applies once.
                android.graphics.drawable.Drawable d = screensaverShowing() ? null : wallCover(false);
                if (d == null) c.drawColor(0xFF000000); else { d.setBounds(0, 0, w, h); d.draw(c); }
                if (views) {
                    int s = c.saveLayer(0, 0, w, h, null);       // its own layer: the rain's surface punches a hole when drawn
                    try {
                        if (root instanceof DimLayout) ((DimLayout) root).drawUntinted(c); else root.draw(c);
                    } catch (Throwable t) { android.util.Log.w("GlassHome", "volume capsule: wallpaper only: " + t); }
                    c.restoreToCount(s);
                }
                float dim = NightDim.get(MainActivity.this).under(since);
                if (dim > 0) c.drawColor(Math.round(255 * dim) << 24);
                return true;
            }
            @Override public void openPhone() {
                if (Boolean.TRUE.equals(Safety.reversing(MainActivity.this)) || reverseOn) return;   // never over the camera
                startActivity(new Intent(MainActivity.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                showPhone();
            }
        });
        banner.setThemeDim(themeDimFactor);
        musicView = buildMusicScreen();
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));
        appearance = new AppearanceScreen(this);
        gallery = new StandByGallery(this);
        Theme.markPage(gallery.view);
        StandBy.data = new StandBy.Data() {
            @Override public String temp() { String t = tempTv.getText().toString(); return t.startsWith("--") ? "" : t; }
            @Override public String place() { String t = placeTv.getText().toString(); return "Weather".equals(t) ? "" : t; }
            @Override public int weatherGlyph() { return weatherGlyph.glyph; }
            @Override public String songTitle() { String t = titleTv.getText().toString(); return "Not playing".equals(t) || BT_NAMELESS.equals(t) ? "" : t; }
            @Override public String songArtist() { return artistTv.getText().toString(); }
            @Override public Bitmap songArt() { return nowArt; }
            @Override public boolean playing() { return playGlyph.glyph == Glyphs.PAUSE; }
            @Override public void media(int which) { MainActivity.this.media(which); }
            @Override public long position() { return livePosition(); }     // live, straight from the player
            @Override public long duration() { return nowDur; }
            @Override public float volume() { return volume == null ? 0f : volume.level(); }
            @Override public void setVolume(float f) { MainActivity.this.setVolume(f); if (volume != null) volume.set(f); }
            @Override public void volumeDone() { readVolume(); }
            @Override public void seek(float f) { if (progress2 != null && progress2.seek != null) progress2.seek.to(f); }
        };
        floatPanel = new FloatPanel(this, new FloatPanel.Host() {
            @Override public void media(int which) { MainActivity.this.media(which); }
            @Override public void volume(float f) { setVolume(f); }
            @Override public void volumeDone() { readVolume(); }
            @Override public void openMusic() { openMusicApp(); }
            @Override public void goHome() {
                boolean fromMapsMode = MapsWindow.on(MainActivity.this);
                MapsWindow.setOn(MainActivity.this, false);          // Home on the panel: back to Glass Home's own map
                Intent i = new Intent(MainActivity.this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                if (fromMapsMode) i.putExtra("screen", "nav");
                startActivity(i);
            }
        });
        Theme.markPage(apps);
        Theme.markPage(phone.view);
        navScreen = new NavScreen(this);
        RouteHub.googleStarted = new Runnable() {           // Google Maps mode: stay in Maps, with the panel
            @Override public void run() {
                if (floatPanel != null && FloatPanel.allowed(MainActivity.this) && Safety.reversing(MainActivity.this) != null) floatPanel.show();
            }
        };
        Theme.markPage(navScreen.view);
        for (View x : new View[]{apps, phone.view, musicView, appearance.view, gallery.view, navScreen.view}) {
            x.setVisibility(View.GONE);
            root.addView(x, new FrameLayout.LayoutParams(-1, -1));
        }
        // the weather that touches the icons (splashes, snow caps, lightning, fog): over every page, takes no touches
        weatherFront = new WeatherFront(this, weatherLayer, root);
        root.addView(weatherFront, new FrameLayout.LayoutParams(-1, -1));
        android.util.Log.i("GlassHome", "screen built in " + (SystemClock.elapsedRealtime() - startedAt) + " ms");
        setContentView(root);
        Theme.listener = themeListener;
        root.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                Theme.apply(root, false, false);   // rows that lists add later
                if (updates != null) updates.visibility();
            }
        });
        applyTheme(false);

        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
        GpsGuard.ensureOn(this);
        loadApps();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(pkgReceiver, pf);

        IntentFilter tf = new IntentFilter();
        tf.addAction(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        tf.addAction(Intent.ACTION_DATE_CHANGED);
        tf.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        tf.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        tf.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
        registerReceiver(tickReceiver, tf);
        IntentFilter rf = new IntentFilter(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION);
        rf.addAction(android.net.wifi.WifiManager.NETWORK_STATE_CHANGED_ACTION);
        rf.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        rf.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
        rf.addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED);
        rf.addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED);
        rf.addAction(android.bluetooth.BluetoothDevice.ACTION_NAME_CHANGED);
        rf.addAction("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED");
        rf.addAction("android.bluetooth.a2dpsink.profile.action.CONNECTION_STATE_CHANGED");
        rf.addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED");
        registerReceiver(radioReceiver, rf);
        registerReceiver(wallReceiver, new IntentFilter(WALL_ACTION));   // Glass Walls: "use the picture I just saved"

        showSavedWeather();
        ui.post(weatherLoop);
        IntentFilter acc = new IntentFilter();
        for (String x : BootReceiver.ACC_ON) acc.addAction(x);
        registerReceiver(accRx, acc);
        IntentFilter btf = new IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED);
        btf.addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED");
        registerReceiver(btCallRx, btf);
        IntentFilter off = new IntentFilter();
        off.addAction("com.unisound.intent.action.ACC_OFF");
        off.addAction("com.android.action_acc_off");
        registerReceiver(accOffRx, off);
        tw.start();
        if (!isPanel()) {
            navListener = new NavHub.Listener() {
                @Override public void onNav(final NavHub.Info i) {
                    runOnUiThread(new Runnable() { @Override public void run() { updateNav(i); } });
                }
            };
            NavHub.listener = navListener;
            updateNav(NavHub.current);
        }
        bt.start(this);
        IntentFilter bf = new IntentFilter("com.tw.btmusic.info");
        bf.addAction("com.android.getelementattrrsp");
        bf.addAction("android.bluetooth.a2dpsink.profile.action.PLAYING_STATE_CHANGED");
        registerReceiver(btMusic, bf);
        audio = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        registerReceiver(volRx, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
        readVolume();
        watchNavVoice();
        openScreenFrom(getIntent());
        showGearwareIfDue(getIntent());
        registerReceiver(homeKeyRx, new IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS));
        carryOnSaver(getIntent());
        if (!isPanel()) updates = new Updates(this, appearance);
        // Coming back from CarPlay (or any app) starts this screen again with no request.
        // That is not a car start. The hello plays only when boot or ignition sends screen=welcome.
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        // Android puts its own dpi back after a change: fit the screen again
        if (Math.abs(Fit.apply(this) - Ui.density) > 0.01f) recreate();     // another screen size: build it to fit
    }

    /** Once everything is laid out: did the window get the whole screen? If not, build the theme to the size it got. */
    private final Runnable fitCheck = new Runnable() {
        @Override public void run() {
            if (resumed && hasWindowFocus() && Fit.window(root.getWidth(), root.getHeight())) {
                android.util.Log.i("GlassHome", "window is only " + root.getWidth() + " x " + root.getHeight() + ": fitting again");
                recreate();
            }
        }
    };

    @Override protected void onResume() {
        super.onResume();
        Fit.apply(this);
        resumed = true;
        if (!isPanel()) enableVolumeKeys();
        if (!isPanel()) Stats.resume(this);
        if (!isPanel()) Ping.resume(this);
        if (updates != null) updates.schedule();
        ui.removeCallbacks(fitCheck);
        ui.postDelayed(fitCheck, 1500);
        hideBars();
        listenWidgets();
        updateClock();
        updateRadios();
        startGps();
        noteForegroundSource();
        startMedia();
        phone.refresh();
        readVolume();
        if (setup != null) {
            setup.refresh();                                 // back from Settings: tick what was turned on
            ui.removeCallbacks(setupCheck);
            ui.postDelayed(setupCheck, 9000);                // after the start screen: set-up help on a new unit
        }
        if (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
            Welcome.prepareFolders(this);
        if (briSlider != null) syncBrightnessUi(NightDim.get(this).brightness());
        applyThemeDim(NightDim.get(this).themeFactor());
        if (floatPanel != null) floatPanel.hide();          // home has its own music card
        MediaListener.ensureConnected(this);                // make sure Maps' turn-by-turn keeps arriving
        ui.removeCallbacks(netLoop);
        netRx = -1;
        ui.post(netLoop);
        ui.removeCallbacks(progressLoop);
        ui.post(progressLoop);
    }

    /** Android is short of RAM (1 GB unit, Maps running): drop caches we can rebuild. Nothing visible changes. */
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && level < TRIM_MEMORY_UI_HIDDEN) ArtCache.trim(level >= TRIM_MEMORY_RUNNING_CRITICAL);
        else if (level >= TRIM_MEMORY_BACKGROUND) { ArtCache.trim(level >= TRIM_MEMORY_COMPLETE); Icons.trim(); }
        else if (level >= TRIM_MEMORY_UI_HIDDEN) ArtCache.trim(false);
    }

    @Override protected void onPause() {
        super.onPause();
        if (keys != null) keys.hide();                     // leaving for an app: the keyboard goes too
        ui.removeCallbacks(netLoop);
        resumed = false;
        watchSaver();
        if (!isPanel()) Stats.pause();
        if (!isPanel()) Ping.pause();
        if (updates != null) { updates.schedule(); updates.visibility(); }
        listenWidgets();
        stopGps();
        // keep following the song in the background (Bluetooth play / pause, track changes, artwork, lyrics)
    }

    @Override protected void onDestroy() {
        gone = true;
        super.onDestroy();
        if (updates != null) updates.destroy();
        Gearware.hideFrom(this);
        CarPick.hideFrom(this);
        ui.removeCallbacks(callWatch);
        ui.removeCallbacks(progressLoop);
        if (banner != null) banner.destroy();
        wallWorker.shutdownNow();                       // no thread left behind if the launcher is restarted
        unwatchNavVoice();
        Lyrics.cancel(lyricsKey);
        try { unregisterReceiver(pkgReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(tickReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(radioReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(wallReceiver); } catch (Exception ignored) {}
        if (NavHub.listener == navListener) NavHub.listener = null;       // not the one of a newer launcher
        if (floatPanel != null) floatPanel.hide();
        try { unregisterReceiver(accRx); } catch (Exception ignored) {}
        try { unregisterReceiver(btCallRx); } catch (Exception ignored) {}
        ui.removeCallbacks(callWatch);
        try { unregisterReceiver(accOffRx); } catch (Exception ignored) {}
        if (Theme.listener == themeListener) Theme.listener = null;
        NightDim.get(this).removeListener(brightnessListener);
        NightDim.get(this).removeDimListener(dimListener);
        try { unregisterReceiver(btMusic); } catch (Exception ignored) {}
        try { unregisterReceiver(homeKeyRx); } catch (Exception ignored) {}
        try { unregisterReceiver(volRx); } catch (Exception ignored) {}
        if (current != null && current.get() == this) current.clear();
        stopMedia();
        bt.stop();
        if (connect != null) connect.destroy();
        tw.stop();
        ui.removeCallbacksAndMessages(null);
    }

    @Override public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) hideBars();
        if (updates != null) updates.visibility();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i != null && i.getBooleanExtra("keep", false)) return;     // Glass Home brought back over Google Maps: same screen
        setIntent(i);
        if (updates != null && updates.showing()) updates.close();
        if (!isPanel()) ThemeMode.onOpened(this, i);
        String sc = i == null ? null : i.getStringExtra("screen");
        // Screensaver swipe (up/down) is often also seen as Home on these units. Stay on the Screen Saver until
        // the user taps to leave or an explicit screen=welcome / screen=screensaver… is asked for.
        if (gallery != null && gallery.showing()) {
            if (sc != null && sc.startsWith("welcome")) gallery.stop();
            else if (sc == null || !sc.startsWith("screensaver")) {
                // test weather can still change live while the Screen Saver runs: the effect and its label follow at once
                if (i != null && i.hasExtra("wx") && !isRelease()) testWeather(i);
                return;
            }
        }
        if (sc == null || !sc.startsWith("welcome")) Welcome.dismiss();          // Home always gets you out of the hello screen
        if (asksForScreen(i)) Gearware.hide();
        stopEditing();
        if (homeGrid != null) homeGrid.flipTo(0);
        showHome();
        openScreenFrom(i);
        showGearwareIfDue(i);
    }

    /** A certain page or a test was asked for (a script, the music panel), not just "open the theme" or the car-start hello. */
    private static boolean asksForScreen(Intent i) {
        if (i == null) return false;
        String sc = i.getStringExtra("screen");
        return (sc != null && !sc.startsWith("welcome")) || i.hasExtra("wx") || i.hasExtra("democall") || i.hasExtra("demovol");
    }

    /** The theme was just installed, updated or switched back on: the Gearware page comes first. */
    private void showGearwareIfDue(Intent i) {
        if (!isPanel() && !asksForScreen(i) && !Gearware.showing() && Gearware.pending(this)) Gearware.show(this);
    }

    /**
     * The Gearware page was closed after the theme was put on: now what waited behind it. With "Install Theme" Android
     * asks about the Home screen, and onResume goes on once that is answered. Otherwise the location question, then set-up.
     */
    void afterGearware(boolean install) {
        ui.removeCallbacks(setupCheck);
        final boolean asksHome = install && !HomeApp.isOurs(this);
        if (asksHome) ThemeMode.askToBeHome(this);
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (!resumed) return;
                if (hasLocation()) setupCheck.run();
                else startGps();                             // asks; set-up follows when the answer brings us back (onResume)
            }
        }, asksHome ? 5000 : 800);                           // 5 s: a slow unit needs a while to bring up the Home question
    }

    private NavHub.Listener navListener;
    private Boolean release;

    /** The build you give to others has assets/release.txt: the test switches above do nothing there. */
    boolean isRelease() {
        if (release == null) {
            try { getAssets().open("release.txt").close(); release = true; } catch (Exception e) { release = false; }
        }
        return release;
    }

    /** A weather picked by test-weather.sh: the real forecast doesn't replace it until wx -1. */
    private boolean testWx;

    /** Lets a script open a screen directly: am start ... --es screen phone|music|apps */
    private void openScreenFrom(Intent i) {
        if (isRelease()) {                                    // shared build: the test switches do nothing
            Welcome.showBrand = false;
            if (i != null) {
                i = new Intent(i);
                for (String k : new String[]{"democall", "demovol", "twvol", "renderwalls", "wx", "night", "who", "musiclay"}) i.removeExtra(k);
            }
        }
        if (i != null && i.hasExtra("democall") && banner != null) {   // test: --ei democall <Tw state> [--es who Name]
            int st = i.getIntExtra("democall", Tw.TERMINATED);
            banner.call(st, i.getStringExtra("who"), "+91 98765 43210");
        }
        if (i != null && i.hasExtra("renderwalls")) {        // test: draws the wallpapers from this index on to files
            final int from = i.getIntExtra("renderwalls", 0);
            new Thread(new Runnable() { @Override public void run() {
                java.io.File dir = getExternalFilesDir("walls");
                for (int n = from; n < WallArt.ALL.length; n++) try (java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(dir, "w" + n + ".jpg"))) {
                    Bitmap b = WallArt.render(WallArt.ALL[n], 1280, 720);
                    b.compress(Bitmap.CompressFormat.JPEG, 88, o);
                    b.recycle();
                } catch (Throwable t) { android.util.Log.w("GlassHome", "render " + n + ": " + t); }
                android.util.Log.i("GlassHome", "walls rendered");
            } }).start();
        }
        if (i != null && i.hasExtra("twvol")) tw.setVolume(i.getIntExtra("twvol", 10));   // test: the unit's own box
        if (i != null && i.hasExtra("demovol") && banner != null) banner.wallpaper(currentWall());
        if (i != null && i.hasExtra("demovol") && banner != null) banner.volume(i.getIntExtra("demovol", 20), 40);
        if (i != null && i.hasExtra("wx")) testWeather(i);
        if (i != null && i.hasExtra("musiclay")) { testLay = i.getIntExtra("musiclay", 0); layMusic(true); }
        String sc = i == null ? null : i.getStringExtra("screen");
        if ("phone".equals(sc)) showPhone();
        else if ("nav".equals(sc)) show(navScreen.view);
        else if ("music".equals(sc)) show(musicView);
        else if ("apps".equals(sc)) showApps();
        else if ("edit-home".equals(sc)) editHome();
        else if ("add-home".equals(sc)) { editHome(); addSheet().show(); }
        else if ("appearance".equals(sc) || "settings".equals(sc)) showAppearance();
        else if ("screensaver".equals(sc)) showGallery();
        else if ("screensaver-start".equals(sc)) gallery.start(StandBy.defaultStyle());
        else if ("screensaver-black".equals(sc)) gallery.start(StandBy.BLACK);
        else if ("screensaver-music".equals(sc)) gallery.start(StandBy.MUSIC);
        else if ("screensaver-photos".equals(sc)) gallery.start(StandBy.PHOTOS);
        else if ("screensaver-digital".equals(sc)) gallery.start(StandBy.DIGITAL);
        else if ("screensaver-analog".equals(sc)) gallery.start(StandBy.ANALOG);
        else if ("screensaver-float".equals(sc)) gallery.start(StandBy.FLOAT);
        else if ("screensaver-widgets".equals(sc)) gallery.start(StandBy.WIDGETS);
        else if ("screensaver-lock".equals(sc)) gallery.start(StandBy.LOCK_ART);
        else if ("screensaver-lock-black".equals(sc)) gallery.start(StandBy.LOCK);
        else if ("screensaver-lyrics".equals(sc)) gallery.start(StandBy.LYRICS);
        else if ("screensaver-rain".equals(sc)) gallery.start(StandBy.RAIN);
        else if ("screensaver-snow".equals(sc)) gallery.start(StandBy.SNOW);
        else if ("welcome".equals(sc)) {
            // Only a hello that was just sent by boot or ignition. A restored old "welcome" (coming back
            // from CarPlay after the process was closed) must not play the video again.
            long at = i.getLongExtra("welcomeAt", 0);
            long now = SystemClock.elapsedRealtime();
            if (at > 0 && at <= now && now - at < 20_000L) showWelcome(true, 2600);
        }
        else if ("welcome-test".equals(sc)) {
            // after an install Android already restarts Glass Home with its hello: don't play a second one
            if (!Welcome.showing() && SystemClock.elapsedRealtime() - lastWelcome > 15_000L) { lastWelcome = 0; Welcome.force = true; showWelcome(true, 7000); }
        }
        else if ("goodbye".equals(sc)) showWelcome(false, 6000);
        else if ("car".equals(sc)) CarPick.show(this, null);                // the "Which car do you drive?" page
        else if ("start-screen".equals(sc)) showStartScreen();
        if (!isRelease()) testScreen(sc, i);
    }

    /** Test builds: opens sheets and pop-ups that have no page of their own, and checks the buttons on screen (ButtonAudit). */
    private void testScreen(final String sc, Intent i) {
        if ("control-center".equals(sc)) controlCenter().show();
        else if ("equalizer".equals(sc)) eqSheet().show();
        else if ("wifi".equals(sc)) connectSheet().show(ConnectSheet.WIFI);
        else if ("bluetooth".equals(sc)) connectSheet().show(ConnectSheet.BT);
        else if ("updates".equals(sc)) {
            // (it only opens once this screen has the focus)
            if (updates != null) ui.postDelayed(new Runnable() { @Override public void run() { updates.preview(); } }, 700);
        }
        else if ("setup".equals(sc) && setup != null) setup.show();
        else if ("volume".equals(sc)) sliderPopup(false, root.getWidth() * 0.745f);
        else if ("brightness".equals(sc)) sliderPopup(true, root.getWidth() * 0.65f);
        if (i != null && i.getBooleanExtra("buttons", false))
            ui.postDelayed(new Runnable() { @Override public void run() { ButtonAudit.run(root, sc); } }, 1500);
    }

    @Override public void onBackPressed() {
        if (popup != null) { closePopup(); return; }
        if (updates != null && updates.prompting()) { updates.postpone(); return; }
        if (updates != null && updates.showing()) { updates.close(); return; }
        if (Gearware.showing()) { Gearware.back(this); return; }
        if (CarPick.showing()) { CarPick.back(); return; }
        if (setup != null && setup.showing()) { setup.hide(); return; }
        if (cc != null && cc.showing()) { cc.hide(); return; }
        if (homeBack()) return;
        if (gallery.showing()) { gallery.leave(); return; }
        if (appsBack()) return;
        if (connect != null && connect.showing()) { connect.close(); return; }
        if (eq != null && eq.showing()) { closeEq(); return; }
        if (navScreen != null && navScreen.back()) return;
        if (home.getVisibility() != View.VISIBLE) showHome();
        else if (homeGrid != null) homeGrid.flipTo(0);
    }

    /** Back on the home screen: closes "Add to Home", then ends the editing. */
    private boolean homeBack() {
        if (homeAdd != null && homeAdd.showing()) { homeAdd.hide(); return true; }
        if (editingHome()) { homeGrid.edit(false); return true; }
        return false;
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK && updates != null && (updates.prompting() || updates.showing())) return super.onKeyDown(code, e);
        // a page on top of everything gets Back first (onBackPressed), not the screen under it
        if (code == KeyEvent.KEYCODE_BACK && (Gearware.showing() || CarPick.showing() || (setup != null && setup.showing()))) return super.onKeyDown(code, e);
        if (code == KeyEvent.KEYCODE_BACK && popup != null) { closePopup(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && homeBack()) return true;
        if (code == KeyEvent.KEYCODE_BACK && gallery.showing()) { if (!gallery.back()) gallery.leave(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && appsBack()) return true;
        if (code == KeyEvent.KEYCODE_BACK && connect != null && connect.showing()) { connect.close(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && eq != null && eq.showing()) { closeEq(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && navScreen != null && navScreen.back()) return true;
        if (code == KeyEvent.KEYCODE_BACK && home.getVisibility() != View.VISIBLE) { showHome(); return true; }
        return super.onKeyDown(code, e);
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void showHome() {
        if (search != null && search.getText().length() > 0) search.setText("");
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null && search != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
        if (keys != null) keys.hide();
        if (widgets != null && home.getVisibility() != View.VISIBLE) widgets.refresh(HomeWidgets.SAVER);   // another face may have been chosen
        show(home);
    }

    private void show(View v) {
        if (!isPanel() && v.getVisibility() != View.VISIBLE) {
            if (v == musicView) Stats.count("music");
            else if (v == phone.view) Stats.count("phone");
            else if (v == navScreen.view) Stats.count("navigation");
            else if (v == apps) Stats.count("apps");
            else if (v == appearance.view) Stats.count("appearance");
            else if (v == gallery.view) Stats.count("screenSaver");
        }
        if (v != home) stopEditing();
        for (View x : new View[]{home, apps, phone.view, musicView, appearance.view, gallery.view, navScreen.view}) x.setVisibility(x == v ? View.VISIBLE : View.GONE);
        if (rainGL != null) rainGL.quiet(v != home);                    // like a game: only what is looked at is drawn
        if (weatherFront != null) weatherFront.quiet(v != home);
        if (rainGL != null) rainGL.busyUi(v == musicView);              // lyrics scrolling: the rain gives way a little
        if (liveWall && weatherLayer != null) updateRain();             // (it rests behind the music page)
        if (navScreen != null) navScreen.visible(v == navScreen.view);       // Google Maps in the box only on the nav page
    }

    /** A sheet, the keyboard or the hello is on top (Google Maps in the box steps aside for it). */
    boolean sheetOpen() { return overlayOpen() || (gallery != null && gallery.showing()); }

    /** Full-screen Screen Saver is up (not the StandBy picker). */
    boolean screensaverShowing() { return gallery != null && gallery.showing(); }

    void startScreenSaver(int style) { gallery.start(style); }

    void showGallery() {
        gallery.open();
        show(gallery.view);
    }

    void showAppearance() {
        appearance.refresh();
        show(appearance.view);
    }

    private Updates updates;
    private boolean updateWaiting;
    private View updateBadgeView;

    /** The red "1" on the Updates app. */
    void updateBadge(boolean waiting) {
        updateWaiting = waiting;
        if (updateBadgeView != null) updateBadgeView.setVisibility(waiting ? View.VISIBLE : View.GONE);
    }
    void showUpdates() {
        if (updates == null) return;
        if (updates.ready()) updates.open(); else updates.openSoon();          // (tapped in the first moments after a start)
    }
    boolean updateHome() { return home.isShown() && !overlayOpen() && !gallery.showing(); }

    /** Use the same GPS threshold and eight-second expiry as the speed widget. */
    boolean updateSafe() {
        if (!resumed || !hasWindowFocus() || isFinishing() || isDestroyed() || !ThemeMode.isActive(this)
                || Gearware.showing() || CarPick.showing() || Welcome.showing() || setup.showing() || editingHome()
                || lastCallState >= 0 || (banner != null && banner.callShowing())) return false;
        long now = SystemClock.elapsedRealtime();
        if (lastLoc != null && now - lastFixAt <= 8000 && lastLoc.hasSpeed()) {
            // parked GPS wobbles by a few km/h: while the reminder is up only real driving counts, and once moving
            // it stays "moving" for a few seconds, so the reminder can't blink on and off with every fix
            float kmh = lastLoc.getSpeed() * 3.6f;
            if (kmh >= (updatePrompt() ? 6f : 3f)) movingUntil = now + 6000;
        }
        if (now < movingUntil) return false;
        try {
            int mode = audio.getMode();
            if (mode == android.media.AudioManager.MODE_IN_CALL || mode == android.media.AudioManager.MODE_IN_COMMUNICATION
                    || mode == android.media.AudioManager.MODE_RINGTONE) return false;
        } catch (RuntimeException ignored) {}
        return Safety.clear(this);
    }

    private void showApps() {
        searchMode(false);
        show(apps);
        library.showing();
    }

    void showPhone() {
        phone.refresh();
        phone.showRecents();
        show(phone.view);
    }

    /** Up Next only searches the network after the music page has been opened, so Home stays light. */
    private boolean musicScreenSeen;

    void showMusicScreen() {
        if (!listenerAllowed) { openMusicApp(); return; }
        if (!musicScreenSeen) { musicScreenSeen = true; refreshQueue(); }
        if (lyricsView != null) lyricsView.invalidate();
        show(musicView);
    }

    // ------------------------------------------------------------ swipe pages: Home <-> Music

    private float swX, swY;
    private long swT;
    private boolean swTracking, swTaken;

    /**
     * Swipe left on Home = the next home page, after the last one the Music page; swipe right = back.
     * Drags that start on a slider, the timeline, Cover Flow or a sideways list are left alone.
     */
    private float ccY0;
    private boolean ccTrack;

    /** Arrow or Tab keys show which button has the focus; a touch (or any other key, like the car's volume) doesn't. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) {
            // Keep Android/SystemUI from showing its own volume panel over Glass Home's iOS capsule.
            // We change the unit's real volume ourselves (Tw) and show the capsule straight away.
            if (e.getAction() == KeyEvent.ACTION_DOWN) nudgeVolume(k == KeyEvent.KEYCODE_VOLUME_UP);
            return true;
        }
        if (isMediaKey(k)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) handleMediaKey(k);
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && (k == KeyEvent.KEYCODE_TAB || k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_RIGHT))
            Ui.keyNavigation = true;
        return super.dispatchKeyEvent(e);
    }

    /** For the accessibility key filter (see VolAccess): one step on the real unit volume, with our capsule. */
    static boolean volumeKey(final boolean up) {
        final MainActivity m = current == null ? null : current.get();
        if (m == null || m.gone || m.isDestroyed()) return false;
        m.ui.post(new Runnable() { @Override public void run() { m.nudgeVolume(up); } });
        return true;
    }

    /**
     * Answer / end / voice keys that reach Android as ordinary key events: a Bluetooth or USB headset, a phone-link
     * app forwarding its buttons, or a firmware variant that exposes the steering wheel keys to apps. (On this unit
     * the wheel's own keys are consumed inside com.tw.service before Android ever sees them -- see HANDOFF.md.)
     */
    static boolean isMediaKey(int k) {
        return k == KeyEvent.KEYCODE_CALL || k == KeyEvent.KEYCODE_ENDCALL || k == KeyEvent.KEYCODE_HEADSETHOOK
                || k == KeyEvent.KEYCODE_VOICE_ASSIST || k == KeyEvent.KEYCODE_ASSIST;
    }

    /** Same keys, from anywhere (the accessibility key filter): handled on the UI thread. */
    static boolean mediaKey(final int k) {
        final MainActivity m = current == null ? null : current.get();
        if (m == null || m.gone || m.isDestroyed()) return false;
        m.ui.post(new Runnable() { @Override public void run() { m.handleMediaKey(k); } });
        return true;
    }

    private void handleMediaKey(int k) {
        boolean ringing = lastCallState == Tw.INCOMING || lastCallState == Tw.WAITING;
        boolean inCall = lastCallState >= 0;
        if (k == KeyEvent.KEYCODE_CALL) {
            if (ringing) tw.answer();
            else if (!inCall) showPhone();                 // no call: the Call button opens the phone page
        } else if (k == KeyEvent.KEYCODE_ENDCALL) {
            if (inCall) tw.hangUp();
        } else if (k == KeyEvent.KEYCODE_HEADSETHOOK) {
            if (ringing) tw.answer();
            else if (inCall) tw.hangUp();
            else voice();
        } else if (k == KeyEvent.KEYCODE_VOICE_ASSIST || k == KeyEvent.KEYCODE_ASSIST) {
            voice();
        }
        android.util.Log.i("GlassHome", "media key " + k + " (call state " + lastCallState + ")");
    }

    /** Opens the voice assistant (Google's voice search on this unit). */
    void voice() {
        try {
            Intent v = new Intent("android.intent.action.VOICE_COMMAND");
            v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(v);
            return;
        } catch (Exception ignored) {}
        try {
            Intent v = new Intent("android.speech.action.WEB_SEARCH");
            v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(v);
        } catch (Exception e) {
            Toast.makeText(this, "No voice assistant is set up", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Makes sure our key filter (VolAccess) is on, so volume keys are handled here in every app and Android's
     * own volume panel never shows. Needs WRITE_SECURE_SETTINGS (the unit grants it once over adb, as for GPS).
     * Without it everything still works on the Home screen through dispatchKeyEvent.
     */
    private void enableVolumeKeys() {
        try {
            if (VolAccess.instance != null) return;
            android.content.ContentResolver cr = getContentResolver();
            String comp = new android.content.ComponentName(this, VolAccess.class).flattenToString();
            String cur = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur != null) {
                for (String c : cur.split(":")) if (c.equalsIgnoreCase(comp)) {
                    if (android.provider.Settings.Secure.getInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1)
                        android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                    return;
                }
            }
            String next = (cur == null || cur.isEmpty()) ? comp : cur + ":" + comp;
            android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
            android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (Throwable ignored) {}
    }

    /** One volume key step on the real system volume, with the iOS capsule (no Android panel). */
    private void nudgeVolume(boolean up) {
        int max = twMax > 0 ? twMax : 40;
        if (twVolume) {
            long now = SystemClock.elapsedRealtime();
            // While our last step is still on its way to the unit, step from what we asked for -- not from a
            // late reply for an earlier step, which is how a quick "+" ended up quieter.
            int cur = twPending(now) ? twTarget : lastTwVol >= 0 ? lastTwVol : 0;
            int next = Math.max(0, Math.min(max, cur + (up ? 1 : -1)));
            if (askUnitVolume(next)) {
                keyVolAt = now;
                lastVolStep = next;
                userVol = next;
                lastTwVol = next;
                if (banner != null && !banner.callShowing()) {
                    banner.keep();
                    banner.volume(next, max);
                    banner.wallpaper(currentWall());
                }
                if (volume != null && max > 0) volume.set(next / (float) max);
                if (floatPanel != null && max > 0) floatPanel.setVolume(next / (float) max);
                return;
            }
        }
        if (audio == null) return;
        int amax = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        if (amax <= 0) return;
        int cur = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        int next = Math.max(0, Math.min(amax, cur + (up ? 1 : -1)));
        if (next == cur && banner == null) return;
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, next, 0);
        volSeen(next);
        keyVolAt = SystemClock.elapsedRealtime();
        if (banner != null && !banner.callShowing()) {
            banner.keep();
            banner.volume(next, amax);
            banner.wallpaper(currentWall());
        }
        if (volume != null) volume.set(next / (float) amax);
        if (floatPanel != null) floatPanel.setVolume(next / (float) amax);
    }

    /** Sends a unit volume step and remembers it so its (possibly late) echo can be recognised. */
    private boolean askUnitVolume(int v) {
        if (!tw.setVolume(v)) return false;
        long now = SystemClock.elapsedRealtime();
        twTarget = v;
        twTargetAt = now;
        askVal[askNext] = v;
        askAt[askNext] = now;
        askNext = (askNext + 1) % askVal.length;
        if (askCount < askVal.length) askCount++;
        return true;
    }

    private boolean twPending(long now) { return twTarget >= 0 && now - twTargetAt < TW_ASK_WINDOW; }

    /** Was this level one we asked the unit for in the last moment? */
    private boolean asked(int v, long now) {
        for (int i = 0; i < askCount; i++) {
            int k = (askNext - 1 - i + askVal.length * 2) % askVal.length;
            if (askVal[k] == v && now - askAt[k] <= TW_ASK_WINDOW) return true;
        }
        return false;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            Ui.keyNavigation = false;
            ccY0 = e.getRawY();
            ccTrack = ccY0 < Ui.dp(36) && !overlayOpen() && !updatePrompt() && !gallery.showing() && (cc == null || !cc.showing())
                    && !on(homeClock, e);              // a swipe down on the time switches the clock, not the Control Center
        } else if (ccTrack && a == MotionEvent.ACTION_MOVE && e.getRawY() - ccY0 > Ui.dp(60)) {
            ccTrack = false;
            swTracking = false;
            cancelChildren(e);
            controlCenter().show();
            return true;
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) ccTrack = false;
        boolean onHome = home != null && home.getVisibility() == View.VISIBLE && !gallery.showing();
        boolean onMusic = musicView != null && musicView.getVisibility() == View.VISIBLE;
        if (a == MotionEvent.ACTION_DOWN) {
            swX = e.getRawX(); swY = e.getRawY(); swT = e.getEventTime(); swTaken = false;
            int dockTop = getWindow().getDecorView().getHeight() - Dock.heightPx() - Ui.dp(8);
            swTracking = (onHome || onMusic) && swY < dockTop && !overlayOpen() && !updatePrompt()
                    && !draggable(getWindow().getDecorView(), (int) swX, (int) swY);
        } else if (swTracking && a == MotionEvent.ACTION_MOVE && !swTaken) {
            float dx = e.getRawX() - swX, dy = e.getRawY() - swY;
            if (Math.abs(dy) > Ui.dp(40) && Math.abs(dy) > Math.abs(dx)) swTracking = false;
            else if (Math.abs(dx) > Ui.dp(48) && Math.abs(dx) > 1.5f * Math.abs(dy)) {
                if (onHome && dx < 0) { swTaken = true; cancelChildren(e); if (homeGrid == null || !homeGrid.flip(1)) slide(home, musicView, true); }
                else if (onHome && homeGrid != null && homeGrid.page() > 0) { swTaken = true; cancelChildren(e); homeGrid.flip(-1); }
                else if (onMusic && dx > 0) {
                    swTaken = true;
                    cancelChildren(e);
                    if (homeGrid != null) homeGrid.jumpTo(homeGrid.pages() - 1);      // Music comes after the last home page
                    slide(musicView, home, false);
                }
                else swTracking = false;
            }
        }
        if (swTaken) {
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) { swTaken = false; swTracking = false; }
            return true;
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) swTracking = false;
        return super.dispatchTouchEvent(e);
    }

    private static boolean on(View v, MotionEvent e) {
        if (v == null || !v.isShown()) return false;
        android.graphics.Rect r = new android.graphics.Rect();
        return v.getGlobalVisibleRect(r) && r.contains((int) e.getRawX(), (int) e.getRawY());
    }

    private boolean updatePrompt() { return updates != null && updates.prompting(); }

    /** updateSafe(): still counted as driving until then (elapsedRealtime). */
    private long movingUntil;

    /** A sheet, the keyboard or the hello is on top: its sliders and keys get every drag, the page never swipes. */
    private boolean overlayOpen() {
        return (updates != null && updates.showing()) || (cc != null && cc.showing()) || (connect != null && connect.showing()) || (eq != null && eq.showing())
                || (keys != null && keys.isUp()) || Welcome.showing() || Gearware.showing() || CarPick.showing()
                || (setup != null && setup.showing())
                || editingHome() || (homeAdd != null && homeAdd.showing())
                || (navScreen != null && navScreen.where().showing());
    }

    private boolean editingHome() { return homeGrid != null && homeGrid.editing(); }

    private void cancelChildren(MotionEvent e) {
        MotionEvent c = MotionEvent.obtain(e);
        c.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(c);
        c.recycle();
    }

    /** true if the touch starts on something that is dragged sideways by itself. */
    private boolean draggable(View v, int x, int y) {
        if (v.getVisibility() != View.VISIBLE) return false;
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        if (x < at[0] || y < at[1] || x >= at[0] + v.getWidth() || y >= at[1] + v.getHeight()) return false;
        if (v instanceof ProgressLine || v instanceof MusicUi.VolumeSlider || v instanceof CoverFlow || v instanceof LiveMap
                || v instanceof android.widget.HorizontalScrollView || v instanceof android.widget.SeekBar) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) if (draggable(g.getChildAt(i), x, y)) return true;
        }
        return false;
    }

    /** Little page dots: the home pages, then Music, so it's clear you can swipe. */
    private View pageDots(final boolean music) {
        return new View(this) {
            final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                int pages = homeGrid == null ? 1 : homeGrid.pages(), n = editingHome() ? pages : pages + 1;   // Music isn't a page you can edit
                int active = music ? pages : homeGrid == null ? 0 : homeGrid.page();
                float cy = getHeight() / 2f, gap = Ui.dp(16), x0 = getWidth() / 2f - (n - 1) * gap / 2f;
                for (int i = 0; i < n; i++) {
                    p.setColor(i == active ? 0xF2FFFFFF : 0x66FFFFFF);
                    c.drawCircle(x0 + i * gap, cy, Ui.dp(3.5f), p);
                }
            }
        };
    }

    /** iOS-style page slide between two screens. */
    private void slide(final View from, final View to, boolean toLeft) {
        if (to == musicView && !listenerAllowed) { openMusicApp(); return; }
        float w = from.getWidth();
        to.setTranslationX(toLeft ? w : -w);
        to.setVisibility(View.VISIBLE);
        android.view.animation.Interpolator ease = new android.view.animation.DecelerateInterpolator(1.5f);
        // Hardware layers: the slide is a texture move, so a weak GPU still holds the panel's refresh rate.
        to.animate().translationX(0).setDuration(280).setInterpolator(ease).withLayer().start();
        from.animate().translationX(toLeft ? -w * 0.22f : w * 0.22f).setDuration(280).setInterpolator(ease).withLayer().withEndAction(new Runnable() {
            @Override public void run() {
                from.setTranslationX(0);
                from.setLayerType(View.LAYER_TYPE_NONE, null);
                to.setLayerType(View.LAYER_TYPE_NONE, null);
                if (to == home) showHome(); else show(to);
            }
        }).start();
    }

    // ------------------------------------------------------------ layout helpers

    static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.weight = weight;
        return p;
    }

    static LinearLayout.LayoutParams sized(int w, int h) {
        return new LinearLayout.LayoutParams(w < 0 ? w : Ui.dp(w), h < 0 ? h : Ui.dp(h));
    }

    LinearLayout card(int orientation, int pad) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(orientation);
        c.setBackground(new Ui.Glass(Ui.dp(28)));
        c.setPadding(Ui.dp(pad), Ui.dp(pad), Ui.dp(pad), Ui.dp(pad));
        Ui.lift(c, Ui.dp(28), 14);                      // raised pane of glass, as in the spatial design
        return c;
    }

    View statusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(52), 0, Ui.dp(44), 0);
        TextView t = Ui.text(this, 28, WHITE, Ui.MED);
        t.setEllipsize(null);
        t.setMinWidth(Math.round(t.getPaint().measureText("88:88 PM")));
        barClocks.add(t);
        bar.addView(t);
        TextView d = Ui.text(this, 22, WHITE, Ui.REG);
        barDates.add(d);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
        dl.leftMargin = Ui.dp(24);
        bar.addView(d, dl);
        bar.addView(new View(this), lp(0, 1, 1));
        Ui.GlyphView bt = new Ui.GlyphView(this, Glyphs.BT, WHITE);
        btViews.add(bt);
        bar.addView(bt, sized(26, 26));
        Ui.GlyphView wf = new Ui.GlyphView(this, Glyphs.WIFI, WHITE);
        wifiViews.add(wf);
        LinearLayout.LayoutParams wl = sized(26, 26);
        wl.leftMargin = Ui.dp(22);
        bar.addView(wf, wl);
        return bar;
    }

    /** macOS-style dock under a screen's body. {@code selected}: 0 home, 1 navigation, 2 music, 3 phone, 4 apps, -1 none. */
    Dock addDock(LinearLayout screen, int selected) {
        String[] keys = {Dock.HOME, Dock.NAV, Dock.MUSIC, Dock.PHONE, Dock.APPS};
        return Dock.addTo(screen, selected >= 0 && selected < keys.length ? keys[selected] : null, new Dock.Listener() {
            @Override public void pick(String k) { dockAction(k); }
            @Override public void hold(String k) {
                if (Dock.DARK.equals(k)) showAppearance();
                else if (Dock.STANDBY.equals(k)) showGallery();
            }
            @Override public void edit() { editHome(); }
        });
    }

    private void dockAction(String k) {
        switch (k) {
            case Dock.HOME: firstHomePage(); showHome(); break;
            case Dock.NAV: show(navScreen.view); break;
            case Dock.MUSIC: showMusicScreen(); break;
            case Dock.PHONE: showPhone(); break;
            case Dock.APPS: showApps(); break;
            case Dock.DARK: Theme.toggle(); break;
            case Dock.STANDBY: gallery.start(StandBy.defaultStyle()); break;
            case Dock.BRIGHT: sliderPopup(true, Dock.lastX); break;
            case Dock.VOLUME: sliderPopup(false, Dock.lastX); break;
            case Dock.EQ: eqSheet().show(); break;
            case Dock.AA: Projection.open(this, true); break;
            case Dock.CARPLAY: Projection.open(this, false); break;
            case Dock.UPDATES: showUpdates(); break;
            case Dock.STARTUP: showStartScreen(); break;
            default:
                if (k.startsWith(Dock.APP)) {
                    ComponentName cn = ComponentName.unflattenFromString(k.substring(Dock.APP.length()));
                    if (cn != null) launch(cn);
                }
        }
    }

    // ------------------------------------------------------------ Control-Center-style pop-up sliders from the Dock

    private FrameLayout popup;
    private MusicUi.VolumeSlider brightnessPopupSlider;
    private TextView brightnessPopupPct;
    private final Runnable popupIdle = new Runnable() { @Override public void run() { closePopup(); } };

    /**
     * A tall iOS Control Center slider that opens above the Dock button. Brightness: the unit's real system
     * brightness (through Settings.System, the same path Android's own control uses). Volume: the unit's real volume.
     */
    private void sliderPopup(final boolean brightness, float x) {
        closePopup();
        popupKey = brightness ? Dock.BRIGHT : Dock.VOLUME;
        Dock.open(popupKey, true);                                    // its Dock icon stays marked while this is open
        final FrameLayout o = new FrameLayout(this);
        o.setClickable(true);
        o.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closePopup(); } });
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(Ui.dp(14), Ui.dp(14), Ui.dp(14), Ui.dp(16));
        panel.setBackground(new Ui.Glass(Ui.dp(32), 0xEB1E2126));    // near-solid: the page behind no longer shows through
        panel.setClickable(true);
        Ui.lift(panel, Ui.dp(32), 18);
        final TextView pct = Ui.text(this, 17, WHITE, Ui.SEMI);
        pct.setGravity(Gravity.CENTER);
        pct.setFontFeatureSettings("tnum");                           // digits of one width: the number doesn't wobble
        panel.addView(pct, new LinearLayout.LayoutParams(-1, -2));
        final MusicUi.VolumeSlider sl = new MusicUi.VolumeSlider(this);
        sl.glyph = brightness ? Glyphs.SUN : Glyphs.SPEAKER;
        int brightLevel = brightness ? NightDim.get(this).brightness() : 0;
        float start = brightness ? NightDim.sliderValue(brightLevel) : (volume != null ? volume.level() : 0.5f);
        sl.set(start);
        pct.setText(brightness ? NightDim.label(brightLevel) : Math.round(start * 100) + "%");
        sl.setContentDescription(brightness ? "Brightness" : "Volume");
        if (brightness) {
            brightnessPopupSlider = sl;
            brightnessPopupPct = pct;
        } else if (volume != null) {                                    // the car's own keys move it too
            volume.addFollower(sl);
            volumePopupSlider = sl;
            sl.outside = new MusicUi.VolumeSlider.Listener() {
                @Override public void onLevel(float f) { pct.setText(Math.round(f * 100) + "%"); keepPopup(); }
                @Override public void onRelease() {}
            };
        }
        sl.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) {
                ui.removeCallbacks(popupIdle);
                int shown = brightness ? NightDim.levelFromSlider(f) : Math.round(f * 100);
                pct.setText(brightness ? NightDim.label(shown) : shown + "%");
                if (brightness) {
                    applyBrightnessPercent(shown);
                    if (briSlider != null) briSlider.set(f);
                } else {
                    setVolume(f);
                    if (volume != null) volume.set(f);
                }
            }
            @Override public void onRelease() {
                keepPopup();
                if (brightness) syncBrightnessUi(NightDim.get(MainActivity.this).brightness());
                else { lastVolStep = -1; ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250); }
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.dp(84), Ui.dp(230));
        sp.topMargin = Ui.dp(10);
        panel.addView(sl, sp);
        TextView name = Ui.text(this, 14, 0xB3FFFFFF, Ui.MED);
        name.setText(brightness ? "Brightness" : "Volume");
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, -2);
        nl.topMargin = Ui.dp(10);
        panel.addView(name, nl);

        int pw = Ui.dp(112);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(pw, -2, Gravity.BOTTOM | Gravity.LEFT);
        int sw = root.getWidth() > 0 ? root.getWidth() : getResources().getDisplayMetrics().widthPixels;
        pl.leftMargin = Math.max(Ui.dp(12), Math.min(sw - pw - Ui.dp(12), Math.round(x - pw / 2f)));
        pl.bottomMargin = Dock.heightPx() + Ui.dp(14);
        o.addView(panel, pl);
        root.addView(o, new FrameLayout.LayoutParams(-1, -1));
        popup = o;
        panel.setPivotX(Math.max(0f, Math.min(pw, x - pl.leftMargin)));       // grows out of the button it belongs to
        panel.setPivotY(Ui.dp(320));
        panel.setScaleX(0.6f); panel.setScaleY(0.6f); panel.setAlpha(0f);
        panel.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(new android.view.animation.OvershootInterpolator(1.1f)).start();
        android.animation.ObjectAnimator.ofFloat(panel, "alpha", 0f, 1f).setDuration(140).start();
        popupPanel = panel;
        ui.postDelayed(popupIdle, 5000);
    }

    private String popupKey;
    private View popupPanel;
    private MusicUi.VolumeSlider volumePopupSlider;

    private void keepPopup() {
        ui.removeCallbacks(popupIdle);
        ui.postDelayed(popupIdle, 3500);
    }

    private void closePopup() {
        ui.removeCallbacks(popupIdle);
        if (volume != null) volume.removeFollower(volumePopupSlider);
        brightnessPopupSlider = volumePopupSlider = null;
        brightnessPopupPct = null;
        final FrameLayout o = popup;
        popup = null;
        if (o == null) return;
        Dock.open(popupKey, false);
        o.setClickable(false);                                          // the next tap already belongs to the page
        popupPanel.animate().scaleX(0.7f).scaleY(0.7f).setDuration(170).setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f)).start();
        o.animate().alpha(0f).setDuration(170).withEndAction(new Runnable() { @Override public void run() { root.removeView(o); } }).start();
    }

    /** Long-press on an app (Apps screen or search): add to / remove from the home screen or the Dock, or its Android info page. */
    void appMenu(View anchor, final ComponentName cn) {
        PopupMenu m = new PopupMenu(this, anchor);
        final boolean on = Dock.has(this, Dock.appKey(cn));
        if (!Dock.UPDATES.equals(Dock.appKey(cn))) m.getMenu().add(0, 1, 1, on ? "Remove from Dock" : "Add to Dock");
        final String key = Dock.appKey(cn);
        final boolean atHome = homeGrid != null && homeGrid.has(key);
        if (homeGrid != null && !(atHome && Dock.UPDATES.equals(key))) m.getMenu().add(0, 3, 0, atHome ? "Remove from Home Screen" : "Add to Home Screen");
        if (Dock.system(cn) == null) m.getMenu().add(0, 2, 2, "App info");
        m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem mi) {
                if (mi.getItemId() == 1) {
                    if (on) { Dock.remove(MainActivity.this, key); Toast.makeText(MainActivity.this, "Removed from Dock", Toast.LENGTH_SHORT).show(); }
                    else if (Dock.add(MainActivity.this, key)) Toast.makeText(MainActivity.this, "Added to Dock", Toast.LENGTH_SHORT).show();
                } else if (mi.getItemId() == 3) {
                    if (atHome) { homeGrid.remove(key); Toast.makeText(MainActivity.this, "Removed from Home Screen", Toast.LENGTH_SHORT).show(); }
                    else if (addToHome(key, APP_SIZES[0])) Toast.makeText(MainActivity.this, "Added to Home Screen", Toast.LENGTH_SHORT).show();
                } else appDetails(cn.getPackageName());
                return true;
            }
        });
        m.show();
    }

    /** An app on the home screen, w x h squares big: small ones have a small icon and name, large ones large. */
    private View appTile(final App a, int w, int width, int height) {
        int icon, text, gap;
        if (w == 2) { icon = Ui.dp(ICON); text = 19; gap = 10; }
        else if (w == 1) { text = 14; gap = 6; icon = Math.min(width - Ui.dp(26), height - Ui.dp(30)); }
        else { text = 24; gap = 14; icon = Math.min(Ui.dp(212), Math.min(width - Ui.dp(40), height - Ui.dp(64))); }
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        Ui.DepthIcon iv = new Ui.DepthIcon(this);       // shine and shadow cut to the icon's own shape: no box behind it
        iv.setIcon(Icons.get(this, a.cn, icon));
        iv.setTag("wx");                                // rain splashes / snow settles on it
        t.setClipChildren(false);                       // the shadow falls a little below the icon
        if (Dock.UPDATES.equals(Dock.system(a.cn))) {   // the Updates app: a red "1" on its corner while an update waits
            FrameLayout box = new FrameLayout(this);
            box.setClipChildren(false);
            box.addView(iv, new FrameLayout.LayoutParams(icon, icon));
            TextView badge = Ui.text(this, Math.max(13, w == 1 ? 13 : 19), WHITE, Ui.SEMI);
            badge.setText("1");
            badge.setGravity(Gravity.CENTER);
            android.graphics.drawable.GradientDrawable red = new android.graphics.drawable.GradientDrawable();
            red.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            red.setColor(0xFFFF3B30);
            badge.setBackground(red);
            badge.setElevation(Ui.dp(3));
            int d = Math.max(Ui.dp(22), icon / 4);
            FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(d, d, Gravity.TOP | Gravity.END);
            bl.topMargin = -d / 3;
            bl.rightMargin = -d / 3;
            box.addView(badge, bl);
            badge.setVisibility(updateWaiting ? View.VISIBLE : View.GONE);
            updateBadgeView = badge;
            t.addView(box, new LinearLayout.LayoutParams(icon, icon));
        } else t.addView(iv, new LinearLayout.LayoutParams(icon, icon));
        final boolean isPhone = "com.tw.bt".equals(a.cn.getPackageName());
        TextView l = Ui.text(this, text, WHITE, Ui.MED);
        l.setGravity(Gravity.CENTER);
        l.setText(isPhone ? "Phone" : "com.dofun.carsetting".equals(a.cn.getPackageName()) ? "Car" : a.label);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.topMargin = Ui.dp(gap);
        t.addView(l, ll);
        t.setClickable(true);
        Ui.pressable(t);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int[] at = new int[2];
                v.getLocationOnScreen(at);
                if (isPhone) showPhone();
                else if (Dock.system(a.cn) != null) openSystem(Dock.system(a.cn), at[0] + v.getWidth() / 2f);
                else launch(a.cn);
            }
        });
        return t;
    }

    // ------------------------------------------------------------ the home screen's icons and widgets: what, where, how big

    private static final int[][] APP_SIZES = {{2, 2}, {1, 1}, {3, 3}};
    private static final String HOME_LAYOUT = "layout";
    private HomeGrid homeGrid;
    private HomeWidgets widgets;
    private AppWidgets appWidgets;
    private HomeAdd homeAdd;
    private Dock homeDock;
    private View musicWidget, editBar, homeDots;

    private android.content.SharedPreferences homePrefs() { return getSharedPreferences("home", 0); }

    private HomeGrid.Host gridHost(final View body) {
        return new HomeGrid.Host() {
            @Override public View make(String key, int w, int h, int width, int height) {
                if (HomeWidgets.MUSIC.equals(key)) return musicWidget;
                if (key.startsWith(AppWidgets.KEY)) return appWidgets.make(key, width, height);
                if (isApp(key)) return appTile(appFor(key), w, width, height);
                return widgets.make(key, w, h, width, height);
            }
            @Override public int[][] sizes(String key) {
                if (key.startsWith(AppWidgets.KEY)) return AppWidgets.sizes();
                HomeWidgets.Kind k = HomeWidgets.kind(key);
                return k == null ? APP_SIZES : k.sizes;
            }
            @Override public void removed(String key) {
                if (key.startsWith(AppWidgets.KEY)) appWidgets.forget(AppWidgets.id(key));
                else widgets.removed(key);
            }
            @Override public void changed() {
                homePrefs().edit().putString(HOME_LAYOUT, HomeLayout.write(homeGrid.items())).apply();
                listenWidgets();
            }
            @Override public void editing(boolean on) {
                if (on) Stats.count("editHome");
                swTracking = false;                          // this finger moves an icon now, not the page
                ccTrack = false;
                editBar.setVisibility(on ? View.VISIBLE : View.GONE);
                homeTop.setVisibility(on ? View.INVISIBLE : View.VISIBLE);
                homeDock.edit(on);
                resetAsked(false);
                weatherPause(on);                            // the unit's whole power for the moving icons
            }
            @Override public void paged() { if (homeDots != null) homeDots.invalidate(); }
            @Override public void lively(boolean on) { body.setLayerType(on ? View.LAYER_TYPE_NONE : View.LAYER_TYPE_HARDWARE, null); }
            @Override public boolean slider(MotionEvent e) { return draggable(homeGrid, (int) e.getRawX(), (int) e.getRawY()); }
        };
    }

    /** An app's icon, or one of the theme's own "apps" (Screen Saver, Dark Mode...); else it's a widget. */
    private static boolean isApp(String key) { return key.startsWith(Dock.APP) || Dock.isSystem(key); }

    /** The app behind a home icon. An update can rename the part that opens it: then it is found by its package. */
    private App appFor(String key) {
        if (Dock.isSystem(key)) return new App(Dock.name(key), Dock.systemApp(this, key));
        ComponentName cn = ComponentName.unflattenFromString(key.substring(Dock.APP.length()));
        if (cn == null) return null;
        for (App a : allApps) if (a.cn.equals(cn)) return a;
        return find(cn.getPackageName());
    }

    /** Puts something on the home screen. False, with a word about it, if every page is full. */
    private boolean addToHome(String key, int[] size) {
        if (homeGrid == null) return false;
        HomeLayout.Item old = HomeLayout.find(homeGrid.items(), key);
        if (old != null && !old.gone) return true;
        if (!homeGrid.room(size[0], size[1])) {
            Toast.makeText(this, "The home screen is full: remove something or make it smaller", Toast.LENGTH_LONG).show();
            return false;
        }
        if (old != null) homeGrid.items().remove(old);
        homeGrid.add(new HomeLayout.Item(key, 0, 0, 0, size[0], size[1]));
        return true;
    }

    private void toggleHome(String key) {
        if (homeGrid.has(key)) { homeGrid.remove(key); return; }
        HomeWidgets.Kind k = HomeWidgets.kind(key);
        addToHome(key, k == null ? APP_SIZES[0] : k.sizes[0]);
    }

    private void stopEditing() {
        if (homeAdd != null) homeAdd.hide();
        if (homeGrid != null) homeGrid.edit(false);
    }

    /** The Dock's Home: ends the editing, or goes to the first page. */
    private void firstHomePage() {
        if (homeGrid == null) return;
        if (editingHome()) stopEditing();
        else if (home.getVisibility() == View.VISIBLE) homeGrid.flipTo(0);
        else homeGrid.jumpTo(0);
    }

    /** Appearance > Edit Home: the same as holding a finger on the home screen. */
    void editHome() {
        showHome();
        if (homeGrid != null) homeGrid.edit(true);
    }

    /** Other apps' widgets are kept up to date only while this screen is in front. */
    private void listenWidgets() {
        if (homeGrid == null) return;
        boolean any = false;
        for (HomeLayout.Item i : homeGrid.items()) any |= i.key.startsWith(AppWidgets.KEY);
        appWidgets.listen(any && resumed);
    }

    private TextView resetPill;
    private boolean resetAsked;

    /** Reset wants a second tap: it throws away the whole layout, and the Dock's. */
    private void resetAsked(boolean asked) {
        resetAsked = asked;
        resetPill.setText(asked ? "Tap again to reset" : "Reset");
    }

    private void resetHome() {
        for (HomeLayout.Item i : homeGrid.items()) if (i.key.startsWith(AppWidgets.KEY)) appWidgets.forget(AppWidgets.id(i.key));
        homePrefs().edit().remove(HOME_LAYOUT).apply();
        Dock.reset(this);
        buildCenter();
        homeGrid.flipTo(0);
        listenWidgets();
    }

    private View buildEditBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(32), 0, Ui.dp(28), 0);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(this, 28, WHITE, Ui.SEMI);
        title.setText("Edit Home Screen");
        t.addView(title);
        TextView how = Ui.text(this, 17, WHITE, Ui.REG);
        how.setText("Drag to move  \u00B7  pull the corner to resize  \u00B7  minus to remove");
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = Ui.dp(6);
        t.addView(how, hl);
        bar.addView(t, lp(0, -2, 1));
        resetPill = pill("Reset");
        resetPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (resetAsked) resetHome(); resetAsked(!resetAsked); }
        });
        TextView add = pill("+  Add"), done = pill("Done");
        add.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { resetAsked(false); addSheet().show(); } });
        done.setBackground(new Ui.Glass(Ui.dp(28), 0xFF0A84FF));
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { homeGrid.edit(false); } });
        TextView[] pills = {resetPill, add, done};
        int[] wide = {180, 130, 130};
        for (int i = 0; i < pills.length; i++) {
            LinearLayout.LayoutParams l = sized(wide[i], 56);
            l.leftMargin = Ui.dp(12);
            bar.addView(pills[i], l);
        }
        return bar;
    }

    private HomeAdd addSheet() {
        if (homeAdd == null) homeAdd = new HomeAdd(this, root, new HomeAdd.Host() {
            @Override public List<App> apps() { return allApps; }
            @Override public boolean has(String key) { return homeGrid.has(key); }
            @Override public void toggle(String key) { toggleHome(key); }
            @Override public List<android.appwidget.AppWidgetProviderInfo> offered() { return appWidgets.offered(); }
            @Override public String label(android.appwidget.AppWidgetProviderInfo i) { return appWidgets.label(i); }
            @Override public void pick(android.appwidget.AppWidgetProviderInfo i) { appWidgets.pick(i); }
        });
        return homeAdd;
    }

    String speedText() { return speedTv == null ? "-- km/h" : speedTv.getText().toString(); }
    int weatherColor() { return weatherGlyph.color; }

    // ------------------------------------------------------------ home screen

    private View buildHome() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);

        // ---- top row: big time + date, speed, weather, bluetooth / wifi (all on the wallpaper, no boxes)
        LinearLayout topRow = new LinearLayout(this);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(Ui.dp(24), Ui.dp(14), Ui.dp(24), 0);
        // the time: digital or an Apple-style analog clock; swipe up / down on it to switch (remembered)
        final FrameLayout clockFrame = new FrameLayout(this);
        clockFrame.setClipChildren(false);
        final LinearLayout clockBox = new LinearLayout(this);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        // was Thin 76sp: too faint over a bright wallpaper. Medium weight and a soft dark shadow read at a glance
        TextView bigClock = Ui.text(this, 84, WHITE, Ui.D_MED);
        bigClock.setLetterSpacing(-0.03f);
        bigClock.setEllipsize(null);
        bigClock.setShadowLayer(Ui.dp(10), 0, Ui.dp(2), 0x73000000);
        bigClock.setMinWidth(Math.round(bigClock.getPaint().measureText("88:88")) + Ui.dp(8));
        barClocks.add(bigClock);
        clockBox.addView(bigClock, new LinearLayout.LayoutParams(-1, -2));
        TextView bigDate = Ui.text(this, 18, 0xEBFFFFFF, Ui.MED);
        bigDate.setShadowLayer(Ui.dp(6), 0, Ui.dp(1), 0x66000000);
        barDates.add(bigDate);
        LinearLayout.LayoutParams bdl = new LinearLayout.LayoutParams(-1, -2);
        bdl.leftMargin = Ui.dp(4);
        bdl.topMargin = -Ui.dp(2);          // digits have no descender: tuck the date up under the clock
        clockBox.addView(dateWithNet(bigDate), bdl);       // "Mon, Nov 30   ↓ 1.2 MB/s": inside the clock's own width
        clockFrame.addView(clockBox, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));

        final LinearLayout anaBox = new LinearLayout(this);
        anaBox.setGravity(Gravity.CENTER_VERTICAL);
        anaBox.addView(new AnalogClock(this), sized(138, 138));
        LinearLayout anaText = new LinearLayout(this);
        anaText.setOrientation(LinearLayout.VERTICAL);
        anaDay = Ui.text(this, 19, 0xFFFF453A, Ui.SEMI);        // "SUNDAY" in red, like Apple's calendar
        anaDay.setShadowLayer(Ui.dp(6), 0, Ui.dp(1), 0x59000000);
        anaText.addView(anaDay);
        anaDate = Ui.text(this, 32, WHITE, Ui.D_SEMI);           // "Dec 13"
        anaDate.setShadowLayer(Ui.dp(8), 0, Ui.dp(2), 0x66000000);
        anaText.addView(anaDate);
        LinearLayout.LayoutParams atl = new LinearLayout.LayoutParams(0, -2, 1);
        atl.leftMargin = Ui.dp(14);
        anaBox.addView(anaText, atl);
        clockFrame.addView(anaBox, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));

        boolean analog = getSharedPreferences("look", 0).getBoolean("analog_clock", false);
        clockBox.setVisibility(analog ? View.GONE : View.VISIBLE);
        anaBox.setVisibility(analog ? View.VISIBLE : View.GONE);
        clockFrame.setOnTouchListener(new View.OnTouchListener() {
            float x0, y0;
            boolean done;
            @Override public boolean onTouch(View x, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) { x0 = e.getRawX(); y0 = e.getRawY(); done = false; Ui.pressFx(x, true, 0.96f); return true; }
                if (a == MotionEvent.ACTION_MOVE && !done) {
                    float dx = e.getRawX() - x0, dy = e.getRawY() - y0;
                    if (Math.abs(dy) > Ui.dp(30) && Math.abs(dy) > Math.abs(dx)) {
                        done = true;
                        boolean toAnalog = clockBox.getVisibility() == View.VISIBLE;
                        getSharedPreferences("look", 0).edit().putBoolean("analog_clock", toAnalog).apply();
                        swapClock(toAnalog ? clockBox : anaBox, toAnalog ? anaBox : clockBox, dy > 0);
                    }
                }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) Ui.pressFx(x, false, 0.96f);
                return true;
            }
        });
        homeClock = clockFrame;
        topRow.addView(clockFrame, sized(285, -2));

        LinearLayout speed = new LinearLayout(this);
        speed.setGravity(Gravity.CENTER_VERTICAL);
        ImageView sIcon = new ImageView(this);
        sIcon.setImageBitmap(roundBadge(Glyphs.GAUGE, 0xFF0A84FF, Ui.dp(50)));
        speed.addView(sIcon, sized(50, 50));
        LinearLayout st = new LinearLayout(this);
        st.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(-2, -2);
        stl.leftMargin = Ui.dp(14);
        speed.addView(st, stl);
        speedTv = Ui.text(this, 30, WHITE, Ui.MED);
        setSpeed("-- km/h");
        speedTv.setEllipsize(null);
        speedTv.setMinWidth(Math.round(speedTv.getPaint().measureText("188 km/h")) + Ui.dp(4));
        st.addView(speedTv);
        TextView sl = Ui.text(this, 16, Ui.DIM, Ui.REG);
        sl.setText("Speed");
        st.addView(sl);
        topRow.addView(speed);

        View div = new View(this);
        div.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams dvl = sized(1, 54);
        dvl.leftMargin = Ui.dp(26);
        dvl.rightMargin = Ui.dp(26);
        topRow.addView(div, dvl);

        LinearLayout weather = new LinearLayout(this);
        weather.setGravity(Gravity.CENTER_VERTICAL);
        weather.setBackground(new Ui.Glass(Ui.dp(24), 0x22FFFFFF));   // Liquid Glass capsule around the live weather
        weather.setPadding(Ui.dp(9), Ui.dp(4), Ui.dp(15), Ui.dp(4));
        weatherGlyph = new LiveWeather.Icon(this, Glyphs.SUN, 0xFFFFD60A);
        weather.addView(weatherGlyph, sized(38, 38));
        LinearLayout wt = new LinearLayout(this);
        wt.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wtl = new LinearLayout.LayoutParams(-2, -2);
        wtl.leftMargin = Ui.dp(8);
        weather.addView(wt, wtl);
        // just the temperature and the place: what the weather is, the icon says
        tempTv = Ui.text(this, 25, WHITE, Ui.MED);
        tempTv.setText("--°C");
        tempTv.setEllipsize(null);
        tempTv.setMinWidth(Math.round(tempTv.getPaint().measureText("-88°C")) + Ui.dp(2));
        wt.addView(tempTv);
        placeTv = Ui.text(this, 13, Ui.DIM, Ui.REG);
        placeTv.setText("Weather");
        placeTv.setMaxWidth(Ui.dp(150));
        wt.addView(placeTv);
        topRow.addView(weather);
        weatherLayer.moonAnchor = wt;                    // tonight's moon sits just under the temperature, where it shows
        weather.setLongClickable(true);                 // long-press: preview each weather effect in turn
        Ui.pressable(weather, 0.96f);
        weather.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View x) {
                String effect = weatherLayer.demoNext();
                if (effect == null) { realWeather(); return true; }
                Toast.makeText(MainActivity.this, "Weather effect: " + effect + ". Tap for the real weather.", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        weather.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { if (weatherLayer.demoing()) { weatherLayer.demoEnd(); realWeather(); } }
        });
        // Wi-Fi / Bluetooth / brightness take exactly the room that's left (at most 568dp): the row can't run off the screen
        LinearLayout.LayoutParams cnl = new LinearLayout.LayoutParams(0, Ui.dp(66), 1);
        cnl.leftMargin = Ui.dp(20);
        topRow.addView(buildControls(), cnl);

        // was a fixed 118dp: the 76sp clock + date didn't fit and the date's bottom got clipped
        topRow.setMinimumHeight(Ui.dp(118));
        topRow.setPadding(Ui.dp(24), Ui.dp(10), Ui.dp(24), Ui.dp(4));
        FrameLayout topFrame = new FrameLayout(this);      // while you edit the home screen, the edit bar takes the row's place
        topFrame.addView(topRow, new FrameLayout.LayoutParams(-1, -2));
        editBar = buildEditBar();
        editBar.setVisibility(View.GONE);
        topFrame.addView(editBar, new FrameLayout.LayoutParams(-1, -1));
        v.addView(topFrame, new LinearLayout.LayoutParams(-1, -2));
        homeTop = topRow;

        // ---- body: app icons and widgets, each where you put it (at first: eight icons, and the music card on the right)
        final FrameLayout body = new FrameLayout(this);
        body.setPadding(Ui.dp(28), Ui.dp(12), Ui.dp(20), Ui.dp(10));
        body.setClipChildren(false);
        body.setClipToPadding(false);
        // icons, cards and their shadows are kept as one GPU texture: the weather animating over them every frame
        // no longer makes the whole screen redraw (it is re-drawn only when something in it changes, ~once a second)
        body.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        v.addView(body, lp(-1, 0, 1));

        // the music card, with Google Maps' next turn above it while you are being guided
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setPadding(HomeWidgets.inset(), HomeWidgets.inset(), HomeWidgets.inset(), HomeWidgets.inset());
        rightCol.setClipChildren(false);
        rightCol.setClipToPadding(false);
        navCard = buildNavCard();
        navCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams ncl = new LinearLayout.LayoutParams(-1, -2);
        ncl.bottomMargin = Ui.dp(10);
        rightCol.addView(navCard, ncl);
        // the card takes exactly the height that's left; inside it the cover/title/controls keep their
        // size and only Up Next (when there is one and there is room) fills the rest
        rightCol.addView(buildMusicCard(true), new LinearLayout.LayoutParams(-1, 0, 1));
        musicWidget = rightCol;

        widgets = new HomeWidgets(this);
        appWidgets = new AppWidgets(this, new AppWidgets.Added() {
            @Override public void add(String key, android.appwidget.AppWidgetProviderInfo i) {
                int[] sz = AppWidgets.size(i, homeGrid.getWidth() / (float) HomeLayout.COLS, homeGrid.getHeight() / (float) HomeLayout.ROWS);
                if (!addToHome(key, sz)) appWidgets.forget(AppWidgets.id(key));
            }
        });
        homeGrid = new HomeGrid(this, gridHost(body));
        body.addView(homeGrid, new FrameLayout.LayoutParams(-1, -1));
        showMusic(null, null, null, false);
        homeDots = pageDots(false);
        v.addView(homeDots, new LinearLayout.LayoutParams(-1, Ui.dp(12)));
        homeDock = addDock(v, 0);
        return v;
    }

    // ------------------------------------------------------------ Control Center: Wi-Fi and Bluetooth

    private LinearLayout buildControls() {
        LinearLayout row = new LinearLayout(this);
        wifiTile = new ControlTile(this, Glyphs.WIFI, "Wi-Fi");
        btTile = new ControlTile(this, Glyphs.BT, "Bluetooth");
        // our own iOS-style Wi-Fi / Bluetooth sheet; long-press = the unit's own settings screen
        wifiTile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { connectSheet().show(ConnectSheet.WIFI); }
        });
        btTile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { connectSheet().show(ConnectSheet.BT); }
        });
        wifiTile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View x) { openSettings(android.provider.Settings.ACTION_WIFI_SETTINGS, null); return true; }
        });
        btTile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View x) { openSettings(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS, "com.tw.bt"); return true; }
        });
        row.addView(wifiTile, lp(0, -1, 1));
        LinearLayout.LayoutParams bl = lp(0, -1, 1);
        bl.leftMargin = Ui.dp(12);
        row.addView(btTile, bl);

        // brightness: the unit's real system brightness through Android's Settings.System
        FrameLayout bri = new FrameLayout(this);
        bri.setBackground(new Ui.Glass(Ui.dp(22), 0x2EFFFFFF));
        Ui.lift(bri, Ui.dp(22), 8);
        briSlider = new MusicUi.VolumeSlider(this);
        briSlider.horizontal = true;
        briSlider.glyph = Glyphs.SUN;
        briSlider.set(NightDim.sliderValue(NightDim.get(this).brightness()));
        briSlider.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) {
                applyBrightnessPercent(NightDim.levelFromSlider(f));
                briSlider.set(f);                            // the slider widget follows
            }
            @Override public void onRelease() { syncBrightnessUi(NightDim.get(MainActivity.this).brightness()); }
        });
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-1, Ui.dp(34), Gravity.CENTER_VERTICAL);
        sl.leftMargin = Ui.dp(14);
        sl.rightMargin = Ui.dp(10);
        bri.addView(briSlider, sl);
        LinearLayout.LayoutParams brl = lp(0, -1, 1.3f);
        brl.leftMargin = Ui.dp(12);
        row.addView(bri, brl);
        return row;
    }

    private MusicUi.VolumeSlider briSlider;

    /**
     * A brightness or volume slider for the home screen. It follows the one that was there before (top row, music card),
     * and that one follows it.
     */
    MusicUi.VolumeSlider levelSlider(final boolean brightness) {
        MusicUi.VolumeSlider s = new MusicUi.VolumeSlider(this);
        s.glyph = brightness ? Glyphs.SUN : Glyphs.SPEAKER;
        s.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) {
                if (brightness) {
                    applyBrightnessPercent(NightDim.levelFromSlider(f));
                    if (briSlider != null) briSlider.set(f);
                } else {
                    setVolume(f);
                    if (volume != null) volume.set(f);
                }
            }
            @Override public void onRelease() {
                if (!brightness) { lastVolStep = -1; ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250); }
                else syncBrightnessUi(NightDim.get(MainActivity.this).brightness());
            }
        });
        MusicUi.VolumeSlider leader = brightness ? briSlider : homeVol;
        if (leader != null) {
            leader.addFollower(s);
            s.set(leader.level());
        } else {
            s.set(brightness ? NightDim.sliderValue(NightDim.get(this).brightness()) : 0.5f);
        }
        return s;
    }

    // ------------------------------------------------------------ Control Center (swipe down from the top edge)

    private ControlCenter cc;
    private String ccTitle, ccArtist, ccSource;
    private boolean ccPlaying;

    private ControlCenter controlCenter() {
        if (cc == null) cc = new ControlCenter(this, root, new ControlCenter.Host() {
            @Override public void media(int which) { MainActivity.this.media(which); }
            @Override public void setVolume(float f) { MainActivity.this.setVolume(f); if (volume != null) volume.set(f); }
            @Override public float volume() { return volume != null ? volume.level() : 0.5f; }
            @Override public void volumeDone() { lastVolStep = -1; ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250); }
            @Override public void wifiSheet() { connectSheet().show(ConnectSheet.WIFI); }
            @Override public void btSheet() { connectSheet().show(ConnectSheet.BT); }
            @Override public void standBy() { gallery.start(StandBy.defaultStyle()); }
            @Override public void eqSheet() { MainActivity.this.eqSheet().show(); }
            @Override public void lyrics() { showMusicScreen(); if (musicView != null && listenerAllowed) setMusicView(2); }
            @Override public void settings() { showAppearance(); }
            @Override public void nav() { if (navScreen != null) show(navScreen.view); }
            @Override public void exitTheme() { ThemeMode.exit(MainActivity.this); }
            @Override public void apps() { showApps(); }
            @Override public void phone() { showPhone(); }
            @Override public CharSequence title() { return ccTitle; }
            @Override public CharSequence artist() { return ccArtist; }
            @Override public Bitmap art() { return nowArt; }
            @Override public boolean playing() { return ccPlaying; }
            @Override public long position() { return livePosition(); }
            @Override public long duration() { return nowDur; }
            @Override public String source() { return ccSource; }
            @Override public void seek(float f) { seekFraction(f); }
        });
        return cc;
    }

    /** Opens a system settings page; falls back to the unit's own app ({@code fallbackPkg}), then to the main Settings. */
    private ConnectSheet connect;
    private EqSheet eq;
    private EqSheet eqSheet() { if (eq == null) eq = new EqSheet(this, root); return eq; }
    private void closeEq() { if (eq != null) eq.close(); Dock.refreshAll(); }
    private ConnectSheet connectSheet() { if (connect == null) connect = new ConnectSheet(this, root); return connect; }
    void openSystemSettings(String action, String fallbackPkg) { openSettings(action, fallbackPkg); }

    private void openSettings(String action, String fallbackPkg) {
        try { startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Exception ignored) {}
        if (fallbackPkg != null) {
            Intent i = getPackageManager().getLaunchIntentForPackage(fallbackPkg);
            if (i != null) { try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Exception ignored) {} }
        }
        try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { Toast.makeText(this, "Settings isn't available on this unit", Toast.LENGTH_SHORT).show(); }
    }

    // ------------------------------------------------------------ Google Maps next-turn card

    private LinearLayout buildNavCard() {
        // Compact single-line strip: the arrow, distance, road and remaining time never wrap, so the card's
        // height is fixed and it cannot grow into the music player when Maps changes the road name.
        LinearLayout c = card(LinearLayout.HORIZONTAL, 12);
        c.setGravity(Gravity.CENTER_VERTICAL);
        navArrow = new ImageView(this);
        navArrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
        navArrow.setPadding(Ui.dp(7), Ui.dp(7), Ui.dp(7), Ui.dp(7));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF1E8E3E);
        bg.setCornerRadius(Ui.dp(14));
        navArrow.setBackground(bg);
        c.addView(navArrow, sized(52, 52));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = lp(0, -2, 1);
        tl.leftMargin = Ui.dp(12);
        c.addView(t, tl);
        navDist = Ui.text(this, 22, WHITE, Ui.MED);
        navDist.setSingleLine(true);
        navDist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(navDist);
        navRoad = Ui.text(this, 15, WHITE, Ui.REG);
        navRoad.setSingleLine(true);
        navRoad.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(navRoad);
        navEta = Ui.text(this, 12, Ui.DIM, Ui.REG);
        navEta.setSingleLine(true);
        navEta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = Ui.dp(2);
        t.addView(navEta, el);
        c.setClickable(true);
        Ui.pressable(c);
        c.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPkg("com.google.android.apps.maps"); }
        });
        return c;
    }

    private void updateNav(NavHub.Info i) {
        if (navScreen != null) navScreen.update(i);
        if (floatPanel != null) floatPanel.nav(i);
        if (gallery != null) gallery.navChanged();
        if (navCard == null) return;
        if (i == null) { navCard.setVisibility(View.GONE); return; }
        navCard.setVisibility(View.VISIBLE);
        String left = NavHub.liveDistance();                         // the running count, not Maps' rounded step in between
        navDist.setText(left == null ? "" : left);
        navRoad.setText(i.road == null ? "" : i.road);
        navEta.setText(i.eta == null ? "" : i.eta);
        navEta.setVisibility(i.eta == null ? View.GONE : View.VISIBLE);
        if (i.arrow != null) navArrow.setImageBitmap(i.arrow);
        else { Bitmap b = Bitmap.createBitmap(Ui.dp(56), Ui.dp(56), Bitmap.Config.ARGB_8888);
               Glyphs.draw(new Canvas(b), Glyphs.NAV, 0, 0, Ui.dp(56), WHITE); navArrow.setImageBitmap(b); }
    }

    // ------------------------------------------------------------ Drive mode (Maps + this panel in split screen)

    /** Options that open an activity in a given window stack (Android 7-8): 3 = split-screen side, 1 = normal full screen. */
    private static Bundle stackOptions(int stackId) {
        try {
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            android.app.ActivityOptions.class.getMethod("setLaunchStackId", int.class).invoke(o, stackId);
            return o.toBundle();
        } catch (Exception e) {
            android.util.Log.w("GlassHome", "stack options", e);
            return null;
        }
    }

    private Intent mapsIntent() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
        if (i != null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private void startDriveMode() {
        final Intent maps = mapsIntent();
        if (maps == null) { Toast.makeText(this, "Google Maps isn't installed", Toast.LENGTH_SHORT).show(); return; }
        Bundle docked = stackOptions(3);
        boolean ok = false;
        if (docked != null) {
            try { startActivity(maps, docked); ok = true; }                 // Maps opens in the split-screen side
            catch (Exception e) { android.util.Log.w("GlassHome", "docked launch", e); }
        }
        if (!ok && DriveAccess.instance != null) {                        // fallback: accessibility "toggle split screen"
            startActivity(maps);
            ui.postDelayed(new Runnable() { @Override public void run() { DriveAccess.toggleSplit(); } }, 1600);
            ok = true;
        }
        if (!ok) {
            Toast.makeText(this, "Split screen isn't available on this unit", Toast.LENGTH_LONG).show();
            startActivity(maps);
            return;
        }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                Intent p = new Intent(MainActivity.this, PanelActivity.class);
                p.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                Bundle full = stackOptions(1);
                try { if (full != null) startActivity(p, full); else startActivity(p); }
                catch (Exception e) { startActivity(p); }               // Glass Home panel fills the other side
            }
        }, 1200);
    }

    private void exitDriveMode() {
        Intent maps = mapsIntent();
        Bundle full = stackOptions(1);
        try {
            if (maps != null && full != null) startActivity(maps, full);   // moving Maps back to full screen ends split screen
            else if (!DriveAccess.toggleSplit() && maps != null) startActivity(maps);
        } catch (Exception e) { android.util.Log.w("GlassHome", "exit drive", e); }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                Intent h = new Intent(Intent.ACTION_MAIN);
                h.addCategory(Intent.CATEGORY_HOME);
                h.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(h);
                finish();
            }
        }, 600);
    }

    /** Narrow layout for the Drive mode side panel. Uses the same widget fields as the home screen. */
    private View buildPanel() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(Ui.dp(26), Ui.dp(14), Ui.dp(26), Ui.dp(18));
        navCard = null;

        LinearLayout row1 = new LinearLayout(this);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout clockBox = new LinearLayout(this);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        TextView bigClock = Ui.text(this, 58, WHITE, Ui.THIN);
        bigClock.setEllipsize(null);
        barClocks.add(bigClock);
        clockBox.addView(bigClock, new LinearLayout.LayoutParams(-1, -2));
        TextView bigDate = Ui.text(this, 16, Ui.DIM, Ui.REG);
        barDates.add(bigDate);
        clockBox.addView(dateWithNet(bigDate));
        row1.addView(clockBox, sized(220, -2));
        row1.addView(new View(this), lp(0, 1, 1));
        LinearLayout sw = new LinearLayout(this);
        sw.setOrientation(LinearLayout.VERTICAL);
        sw.setGravity(Gravity.END);
        speedTv = Ui.text(this, 26, WHITE, Ui.MED);
        speedTv.setEllipsize(null);
        speedTv.setMinWidth(Math.round(speedTv.getPaint().measureText("188 km/h")));
        speedTv.setGravity(Gravity.END);
        setSpeed("-- km/h");
        sw.addView(speedTv);
        LinearLayout wrow = new LinearLayout(this);
        wrow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        weatherGlyph = new LiveWeather.Icon(this, Glyphs.SUN, 0xFFFFD60A);
        wrow.addView(weatherGlyph, sized(26, 26));
        tempTv = Ui.text(this, 20, WHITE, Ui.REG);
        tempTv.setEllipsize(null);
        tempTv.setMinWidth(Math.round(tempTv.getPaint().measureText("-88°C")));
        tempTv.setText("--°C");
        LinearLayout.LayoutParams ttl = new LinearLayout.LayoutParams(-2, -2);
        ttl.leftMargin = Ui.dp(8);
        wrow.addView(tempTv, ttl);
        placeTv = new TextView(this);            // place name not shown in the panel
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, -2);
        wl.topMargin = Ui.dp(4);
        sw.addView(wrow, wl);
        row1.addView(sw);
        v.addView(row1, new LinearLayout.LayoutParams(-1, -2));
        homeTop = row1;

        v.addView(new View(this), lp(-1, 0, 1));
        LinearLayout music = buildMusicCard(false);
        v.addView(music, new LinearLayout.LayoutParams(-1, -2));
        v.addView(new View(this), lp(-1, 0, 1));

        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.CENTER);
        TextView exit = pill("Exit Drive mode");
        exit.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { exitDriveMode(); } });
        btns.addView(exit, sized(220, 50));
        v.addView(btns, new LinearLayout.LayoutParams(-1, -2));
        showMusic(null, null, null, false);
        return v;
    }

    private TextView pill(String s) {
        TextView t = Ui.text(this, 17, WHITE, Ui.MED);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new Ui.Glass(Ui.dp(25), 0x33FFFFFF));
        t.setClickable(true);
        Ui.pressable(t);
        return t;
    }

    /** fit: the card is given a height and Up Next fills what's left (home); otherwise Up Next shows 3 rows. */
    private LinearLayout buildMusicCard(boolean fit) {
        LinearLayout music = card(LinearLayout.VERTICAL, 20);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        artView = new ImageView(this);
        artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artView.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dp(16));
            }
        });
        artView.setClipToOutline(true);
        top.addView(artView, sized(104, 104));
        LinearLayout mt = new LinearLayout(this);
        mt.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mtl = lp(0, -2, 1);
        mtl.leftMargin = Ui.dp(16);
        top.addView(mt, mtl);
        titleTv = Ui.text(this, 24, WHITE, Ui.MED);
        titleTv.setSingleLine(false);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mt.addView(titleTv);
        artistTv = Ui.text(this, 18, Ui.DIM, Ui.REG);
        artistTv.setSingleLine(true);
        artistTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(4);
        mt.addView(artistTv, al);
        music.addView(top);
        if (fit) {
            cardBody = music; cardTop = top; cardText = mt;
            // The card lives in a weighted home cell: its height changes when Maps guidance appears or leaves.
            // Re-choose the big-cover layout only when there is really room for it, so nothing is ever squeezed.
            music.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if ((b - t) != (ob - ot)) v.post(new Runnable() { @Override public void run() { applyCardBig(); } });
                }
            });
        }
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(0, Ui.dp(14), 0, 0);
        TextView un = Ui.text(this, 14, Ui.DIM, Ui.MED);
        un.setText("UP NEXT");
        un.setLetterSpacing(0.08f);
        queueHead1 = un;
        mid.addView(un);
        queue1 = new LinearLayout(this);
        queue1.setOrientation(LinearLayout.VERTICAL);
        queueScroll1 = new MusicUi.TouchScroll(this);
        queueScroll1.setVerticalScrollBarEnabled(false);
        queueScroll1.setVerticalFadingEdgeEnabled(true);
        queueScroll1.setFadingEdgeLength(Ui.dp(22));
        queueScroll1.addView(queue1, new FrameLayout.LayoutParams(-1, -2));
        if (fit) {
            cardMid = mid;
            mid.addView(queueScroll1, new LinearLayout.LayoutParams(-1, 0, 1));          // as many rows as fit, scroll for the rest
            music.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            mid.addView(queueScroll1, new LinearLayout.LayoutParams(-1, Ui.dp(168)));   // three rows show, scroll for the rest
            music.addView(mid, new LinearLayout.LayoutParams(-1, -2));
        }
        progress = new ProgressLine(this);
        progress.setPadding(0, Ui.dp(8), 0, Ui.dp(8));          // a 6dp line in a 22dp strip: easy to grab while driving
        progress.seek = new ProgressLine.Seek() { @Override public void to(float fr) { seekFraction(fr); } };
        LinearLayout.LayoutParams prl = new LinearLayout.LayoutParams(-1, Ui.dp(22));
        prl.topMargin = Ui.dp(1);
        music.addView(progress, prl);
        LinearLayout times = new LinearLayout(this);
        elapsed1 = Ui.text(this, 13, Ui.DIM, Ui.REG);
        total1 = Ui.text(this, 13, Ui.DIM, Ui.REG);
        times.addView(elapsed1);
        times.addView(new View(this), lp(0, 1, 1));
        times.addView(total1);
        LinearLayout.LayoutParams tml = new LinearLayout.LayoutParams(-1, -2);
        tml.topMargin = 0;
        music.addView(times, tml);
        LinearLayout ctr = new LinearLayout(this);
        ctr.setGravity(Gravity.CENTER_VERTICAL);
        Ui.GlyphView prev = control(Glyphs.PREV);
        playGlyph = control(Glyphs.PLAY);
        Ui.GlyphView next = control(Glyphs.NEXT);
        ctr.addView(prev, lp(0, Ui.dp(60), 1));
        // play / pause on a white disc. The cell is taller than the disc so the card edge cannot slice it.
        FrameLayout playCell = new FrameLayout(this);
        playCell.setClipChildren(false);
        android.graphics.drawable.GradientDrawable disc = new android.graphics.drawable.GradientDrawable();
        disc.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        disc.setColor(0xF2FFFFFF);
        playGlyph.setBackground(disc);
        playGlyph.color = 0xFF0B1A20;
        playGlyph.scale = 0.5f;
        playCell.addView(playGlyph, new FrameLayout.LayoutParams(Ui.dp(52), Ui.dp(52), Gravity.CENTER));
        ctr.addView(playCell, lp(0, Ui.dp(60), 1));
        ctr.addView(next, lp(0, Ui.dp(60), 1));
        LinearLayout.LayoutParams ctl = new LinearLayout.LayoutParams(-1, -2);
        ctl.topMargin = Ui.dp(8);
        ctl.bottomMargin = Ui.dp(4);
        music.setClipChildren(false);
        music.addView(ctr, ctl);
        homeVol = new MusicUi.VolumeSlider(this);              // volume, right on the home card: drag left / right
        homeVol.horizontal = true;
        homeVol.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { setVolume(f); if (volume != null) volume.set(f); }
            @Override public void onRelease() { lastVolStep = -1; ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250); }
        });
        if (volume != null) { volume.addFollower(homeVol); homeVol.set(volume.level()); }
        LinearLayout.LayoutParams hvl = new LinearLayout.LayoutParams(-1, Ui.dp(30));
        hvl.bottomMargin = Ui.dp(2);
        music.addView(homeVol, hvl);
        prev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { media(0); } });
        playGlyph.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { media(1); } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { media(2); } });
        top.setClickable(true);
        Ui.pressable(top, 0.985f);
        top.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { showMusicScreen(); } });

        return music;
    }

    private MusicUi.VolumeSlider homeVol;

    /** Jumps to a point of the song (0..1), if the player allows it: the home card, Now Playing and Control Center. */
    private void seekFraction(float f) {
        if (controller == null) {                       // Bluetooth through the unit's own stack: no way to jump
            Toast.makeText(this, "Jumping in the song isn't possible over this Bluetooth link", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            MediaMetadata m = controller.getMetadata();
            PlaybackState s = controller.getPlaybackState();
            long dur = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (dur <= 0) dur = nowDur;
            if (dur > 0 && s != null && (s.getActions() & PlaybackState.ACTION_SEEK_TO) != 0) {
                long to = (long) (f * dur);
                controller.getTransportControls().seekTo(to);
                nowPos = to;
                nowPosAt = SystemClock.elapsedRealtime();
                if (isBt(controller)) { btPosMs = to; btPosAt = SystemClock.elapsedRealtime(); }
            } else {
                Toast.makeText(this, "This player doesn't allow jumping in the song", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {}
    }

    private Bitmap roundBadge(int glyph, int color, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, size, Icons.lighten(color, 0.25f), color,
                android.graphics.Shader.TileMode.CLAMP));
        c.drawCircle(size / 2f, size / 2f, size / 2f, p);
        float g = size * 0.56f;
        Glyphs.draw(c, glyph, (size - g) / 2f, (size - g) / 2f, g, WHITE, color);
        return b;
    }

    private Ui.GlyphView control(int g) {
        Ui.GlyphView c = new Ui.GlyphView(this, g, WHITE);
        c.scale = 0.66f;
        c.setClickable(true);
        Ui.pressable(c);
        return c;
    }

    // ------------------------------------------------------------ now playing screen

    private View buildMusicScreen() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        musicBg = new Mesh.Bg();                     // Apple Music style: the cover's colours, slowly moving
        v.setBackground(musicBg);
        musicPage = v;
        v.setClickable(true);
        v.addView(statusBar(), new LinearLayout.LayoutParams(-1, Ui.dp(64)));
        LinearLayout body = new LinearLayout(this);
        body.setPadding(Ui.dp(20), 0, Ui.dp(20), Ui.dp(6));      // same on both sides: the play button sits on the screen's centre line
        v.addView(body, lp(-1, 0, 1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        body.addView(col, lp(0, -1, 1));

        // source line: equalizer bars, "Bluetooth" / app name, open the app
        srcRow = new LinearLayout(this);
        srcRow.setGravity(Gravity.CENTER);
        eq2 = new MusicUi.EqBars(this);
        srcRow.addView(eq2, sized(18, 16));
        sourceTv2 = Ui.text(this, 16, Ui.DIM, Ui.MED);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.leftMargin = Ui.dp(10);
        srcRow.addView(sourceTv2, sl);
        TextView open = Ui.text(this, 15, Ui.DIM, Ui.MED);
        open.setText("   \u00B7   Open app  \u203A");
        open.setClickable(true);
        Ui.pressable(open);
        open.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { openMusicApp(); } });
        srcRow.addView(open);
        Ui.reach(open, col, 12);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout left = new FrameLayout(this);                   // lyrics letters on the left; balances the switch
        scriptBtn = Ui.text(this, 18, WHITE, Ui.MED);          // big enough to hit while driving
        scriptBtn.setGravity(Gravity.CENTER);
        scriptBtn.setBackground(new Ui.Glass(Ui.dp(27), 0x26FFFFFF));
        Ui.lift(scriptBtn, Ui.dp(27), 8);
        scriptBtn.setClickable(true);
        Ui.pressable(scriptBtn);
        scriptBtn.setText("Lyrics  " + Lyrics.SCRIPT_SHORT[Lyrics.script(this)]);
        scriptBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) {
                int m = (Lyrics.script(MainActivity.this) + 1) % 3;
                Lyrics.setScript(MainActivity.this, m);
                scriptBtn.setText("Lyrics  " + Lyrics.SCRIPT_SHORT[m]);
                Toast.makeText(MainActivity.this, "Lyrics: " + Lyrics.SCRIPT_NAMES[m], Toast.LENGTH_SHORT).show();
                if (lyTitle != null) loadLyrics(lyTitle, lyArtist);
            }
        });
        left.addView(scriptBtn, new FrameLayout.LayoutParams(Ui.dp(150), Ui.dp(54), Gravity.LEFT | Gravity.CENTER_VERTICAL));
        TextView eqBtn = Ui.text(this, 18, WHITE, Ui.SEMI);         // the equalizer, right from the music page
        eqBtn.setText("EQ");
        eqBtn.setGravity(Gravity.CENTER);
        eqBtn.setBackground(new Ui.Glass(Ui.dp(27), 0x26FFFFFF));
        Ui.lift(eqBtn, Ui.dp(27), 8);
        eqBtn.setClickable(true);
        Ui.pressable(eqBtn);
        eqBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { eqSheet().show(); } });
        FrameLayout.LayoutParams eql = new FrameLayout.LayoutParams(Ui.dp(84), Ui.dp(54), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        eql.leftMargin = Ui.dp(162);
        left.addView(eqBtn, eql);
        head.addView(left, sized(250, 54));
        head.addView(srcRow, lp(0, -2, 1));
        head.addView(viewSwitch(), sized(150, 54));             // two big targets, easy to hit while driving
        // refresh: if the cover, lyrics or name don't match the song playing, fetch it all again
        final MusicUi.RefreshIcon refreshIcon = new MusicUi.RefreshIcon(this);
        FrameLayout refreshBtn = new FrameLayout(this);
        refreshBtn.setBackground(new Ui.Glass(Ui.dp(27), 0x26FFFFFF));
        Ui.lift(refreshBtn, Ui.dp(27), 8);
        refreshBtn.setClickable(true);
        refreshBtn.setContentDescription("Refresh song info");
        Ui.pressable(refreshBtn);
        refreshBtn.addView(refreshIcon, new FrameLayout.LayoutParams(-1, -1));
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { refreshIcon.spin(); refreshNowPlaying(); }
        });
        LinearLayout.LayoutParams rbl = sized(54, 54);
        rbl.leftMargin = Ui.dp(10);
        head.addView(refreshBtn, rbl);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout stage = new FrameLayout(this);
        col.addView(stage, lp(-1, 0, 1));
        buildQueueView();
        buildLyricsView();
        allRow = new LinearLayout(this);                // cover | lyrics | Up Next, all at once
        allRow.setGravity(Gravity.CENTER_VERTICAL);
        allRow.setPadding(Ui.dp(24), Ui.dp(6), 0, Ui.dp(6));     // Up Next ends exactly where the seek pill below it ends
        stage.addView(allRow, new FrameLayout.LayoutParams(-1, -1));

        // Bottom bar, three columns: [ volume pill ]  [ prev  play  next ]  [ seek pill, song name above it ]
        // The two side columns share the leftover width equally (weight 1 each), so the bar mirrors around the play button
        // on every screen. Both pills are the same size and sit on the play button's centre line.
        // Glyph, circle and slider sizes are the Screen Saver player's (50.4dp prev/next, 63dp play glyph in a 116dp circle,
        // 6.5dp track, 8.75dp thumb, 23/34.6dp speakers).
        final int barH = 156, pillH = 68, ctrH = 128, pillUp = (ctrH - pillH) / 2, sideGap = 20;
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setGravity(Gravity.BOTTOM);
        musicBar = bottomBar;
        LinearLayout.LayoutParams bbl = new LinearLayout.LayoutParams(-1, Ui.dp(barH));
        bbl.topMargin = Ui.dp(2);
        col.addView(bottomBar, bbl);

        // left column: big glass volume pill
        FrameLayout volSide = new FrameLayout(this);
        LinearLayout.LayoutParams vsl = lp(0, -1, 1);
        vsl.rightMargin = Ui.dp(sideGap);
        bottomBar.addView(volSide, vsl);
        FrameLayout volPill = musicPill();
        volSide.addView(volPill, pillParams(pillH, pillUp));
        volume = new MusicUi.VolumeSlider(this);
        volume.horizontal = true;
        volume.saverStyle = true;
        volume.zoomView = volPill;
        if (homeVol != null) { volume.addFollower(homeVol); volume.set(homeVol.level()); }
        volume.setListener(new MusicUi.VolumeSlider.Listener() {
            @Override public void onLevel(float f) { setVolume(f); }
            @Override public void onRelease() { lastVolStep = -1; ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250); }
        });
        volPill.addView(volume, new FrameLayout.LayoutParams(-1, -1));

        // centre: prev  play  next, exact Screen Saver sizes; touch targets 96 / 128 / 96dp
        LinearLayout ctr = new LinearLayout(this);
        ctr.setGravity(Gravity.CENTER);
        Ui.GlyphView prev = new Ui.GlyphView(this, Glyphs.PREV, WHITE);
        Ui.GlyphView next = new Ui.GlyphView(this, Glyphs.NEXT, WHITE);
        for (Ui.GlyphView g : new Ui.GlyphView[]{prev, next}) { g.scale = 0.525f; g.setClickable(true); Ui.pressable(g); }
        playBtn2 = new MusicUi.PlainPlay(this);
        ctr.addView(prev, sized(96, 96));                   // 96 * 0.525 = 50.4dp glyph
        LinearLayout.LayoutParams pbl = sized(128, 128);    // 128 * 0.492 = 63dp glyph, circle r = 58dp
        pbl.leftMargin = Ui.dp(10);                         // centres sit exactly 122.4dp apart like the Screen Saver
        pbl.rightMargin = Ui.dp(10);
        ctr.addView(playBtn2, pbl);
        ctr.addView(next, sized(96, 96));
        prev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { media(0); } });
        playBtn2.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { media(1); } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { media(2); } });
        bottomBar.addView(ctr, sized(340, ctrH));

        // right column, the volume side's twin: the same pill with the timeline in it, the song's name kept within its width above
        FrameLayout seekSide = new FrameLayout(this);
        LinearLayout.LayoutParams ssl = lp(0, -1, 1);
        ssl.leftMargin = Ui.dp(sideGap);
        bottomBar.addView(seekSide, ssl);
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.BOTTOM);
        info.setPadding(Ui.dp(16), 0, Ui.dp(16), Ui.dp(5));
        seekSide.addView(info, new FrameLayout.LayoutParams(-1, Ui.dp(barH - pillH - pillUp), Gravity.TOP));
        titleTv2 = Ui.text(this, 21, WHITE, Ui.BOLD);
        titleTv2.setGravity(Gravity.CENTER);
        Ui.pressable(titleTv2);                             // only active while "Tap here to get the song name" is offered
        info.addView(titleTv2, new LinearLayout.LayoutParams(-1, -2));
        artistTv2 = Ui.text(this, 14, Ui.DIM, Ui.REG);
        artistTv2.setGravity(Gravity.CENTER);
        Ui.pressable(artistTv2);
        info.addView(artistTv2, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout seekPill = musicPill();
        seekSide.addView(seekPill, pillParams(pillH, pillUp));
        progress2 = new ProgressLine(this);
        progress2.saverStyle = true;
        progress2.insetL = MusicUi.VolumeSlider.SAVER_LEFT;     // same track start and end as the volume; the times take the speakers' places
        progress2.insetR = MusicUi.VolumeSlider.SAVER_RIGHT;
        progress2.zoomView = seekPill;
        progress2.setEnabled(false);                            // until a song with a known length plays
        progress2.seek = new ProgressLine.Seek() {
            @Override public void to(float fr) { seekFraction(fr); }
        };
        seekPill.addView(progress2, new FrameLayout.LayoutParams(-1, -1));
        elapsed2 = Ui.text(this, 13, Ui.DIM, Ui.MED);
        total2 = Ui.text(this, 13, Ui.DIM, Ui.MED);
        for (TextView x : new TextView[]{elapsed2, total2}) { x.setGravity(Gravity.CENTER); x.setEllipsize(null); }
        elapsed2.setText(NO_POS);
        total2.setText(NO_LENGTH);
        seekPill.addView(elapsed2, new FrameLayout.LayoutParams(Ui.dp(progress2.insetL), -2, Gravity.LEFT | Gravity.CENTER_VERTICAL));
        seekPill.addView(total2, new FrameLayout.LayoutParams(Ui.dp(progress2.insetR), -2, Gravity.RIGHT | Gravity.CENTER_VERTICAL));

        titleTv2.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View x, int l, int t, int r, int b, int ol, int ot, int or, int ob) { x.post(new Runnable() { @Override public void run() { placeHero(); } }); }
        });
        musicLay = 0;
        arrangeMusic();
        setMusicView(3);                                // always opens on everything together: cover, lyrics and Up Next
        v.addView(pageDots(true), new LinearLayout.LayoutParams(-1, Ui.dp(12)));
        addDock(v, 2);
        return v;
    }

    private static final String NO_POS = "0:00", NO_LENGTH = "--:--";

    /** The glass capsule around the volume and the seek bar of the music page: one look for both. */
    private FrameLayout musicPill() {
        FrameLayout p = new FrameLayout(this);
        p.setBackground(new Ui.Glass(Ui.dp(34), 0x26FFFFFF));
        Ui.lift(p, Ui.dp(34), 10);
        return p;
    }

    private static FrameLayout.LayoutParams pillParams(int height, int up) {
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-1, Ui.dp(height), Gravity.BOTTOM);
        l.bottomMargin = Ui.dp(up);
        return l;
    }

    private LinearLayout allRow;
    private TextView scriptBtn;
    private String lyTitle, lyArtist;
    private Ui.GlyphView swAll;
    private Mesh.Bg musicBg;
    private Ui.GlyphView swList, swLyrics;
    private Lyrics.View lyricsView;
    private ImageView artView3;
    private String lyricsKey;
    private long nowPosAt;
    private boolean nowRunning;
    private TextView queueEmpty2, upNextFrom;

    /** Three small buttons: Cover Flow, big cover + Up Next list, or big cover + synced lyrics. */
    private View viewSwitch() {
        LinearLayout sw = new LinearLayout(this);
        sw.setBackground(new Ui.Glass(Ui.dp(27), 0x26FFFFFF));
        Ui.lift(sw, Ui.dp(27), 8);
        sw.setPadding(Ui.dp(5), Ui.dp(5), Ui.dp(5), Ui.dp(5));
        swList = new Ui.GlyphView(this, Glyphs.LIST, WHITE);
        swLyrics = new Ui.GlyphView(this, Glyphs.QUOTE, WHITE);
        swAll = new Ui.GlyphView(this, Glyphs.GRID, WHITE);
        // two choices: everything together (cover, lyrics, Up Next -- "See All" opens the list wide) or lyrics only.
        // The old list-only view added nothing that "See All" doesn't do better, so its button is gone.
        for (final Ui.GlyphView g : new Ui.GlyphView[]{swAll, swLyrics}) {
            g.scale = 0.52f;
            g.setClickable(true);
            Ui.pressable(g);
            g.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) { setMusicView(g == swList ? 1 : g == swLyrics ? 2 : 3); }
            });
            sw.addView(g, lp(0, -1, 1));
        }
        return sw;
    }

    /** 2 = lyrics (Up Next left out), 3 = everything there is for this song. What has nothing to show takes no room. */
    private void setMusicView(int mode) {
        musicMode = mode == 2 ? 2 : 3;
        getSharedPreferences("music", MODE_PRIVATE).edit().putInt("view4", musicMode).apply();
        Ui.fill(swAll, Ui.dp(22), musicMode == 3 ? 0x59FFFFFF : 0);
        Ui.fill(swLyrics, Ui.dp(22), musicMode == 2 ? 0x59FFFFFF : 0);
        layMusic(true);
    }

    // ---- the page follows the song: cover + lyrics + Up Next, or without the ones this song doesn't have

    private static final int LAY_ALL = 1, LAY_QUEUE = 2, LAY_LYRICS = 3, LAY_ART = 4;
    private int musicMode = 3, musicLay;
    /** Test: am start ... --es screen music --ei musiclay <LAY_...>; 0 = what the song really has. */
    private int testLay;
    private View heroTouch;
    private LinearLayout srcRow;
    /** The playing song's real cover (never the drawn stand-in), and whether it came from a catalogue or from the app. */
    private Bitmap realArt;
    private boolean realArtCatalogue;
    private boolean layPosted;
    private final Runnable layLater = new Runnable() { @Override public void run() { layPosted = false; applyLay(wantedLay()); } };

    private int wantedLay() {
        if (testLay != 0) return testLay;
        boolean q = musicMode == 3 && !upcoming.isEmpty(), l = lyricsView.hasLines();
        return q ? (l ? LAY_ALL : LAY_QUEUE) : l ? LAY_LYRICS : LAY_ART;
    }

    /**
     * Something new to show appears at once. Something that went away is given a moment: between two songs the queue is
     * empty for a second and the next lyrics are still being looked up, and the page must not jump back and forth.
     */
    private void layMusic(boolean now) {
        if (allRow == null || lyricsView == null || queuePanel2 == null || heroTouch == null) return;
        if (swAll != null) ((View) swAll.getParent()).setVisibility(upcoming.isEmpty() ? View.INVISIBLE : View.VISIBLE);   // nothing to switch
        int want = wantedLay();
        boolean hadQ = musicLay == LAY_ALL || musicLay == LAY_QUEUE, hadL = musicLay == LAY_ALL || musicLay == LAY_LYRICS;
        boolean q = want == LAY_ALL || want == LAY_QUEUE, l = want == LAY_ALL || want == LAY_LYRICS;
        if (want == musicLay || now || musicLay == 0 || ((q || !hadQ) && (l || !hadL))) {
            ui.removeCallbacks(layLater);
            layPosted = false;
            if (want == musicLay) showHero(); else applyLay(want);
        } else if (!layPosted) {
            layPosted = true;
            ui.postDelayed(layLater, hadL && !l && lyricsPending ? 4000 : 1200);
        }
    }
    private boolean lyricsPending;

    private void applyLay(int lay) {
        if (lay == musicLay) { showHero(); return; }
        boolean first = musicLay == 0;
        musicLay = lay;
        resetUpNext();
        boolean q = lay == LAY_ALL || lay == LAY_QUEUE, l = lay == LAY_ALL || lay == LAY_LYRICS;
        lyricsView.setVisibility(l ? View.VISIBLE : View.GONE);
        lyricsView.setTextDp(q ? 31 : 40);
        lyricsView.setPadding(Ui.dp(q ? 30 : 44), 0, Ui.dp(q ? 14 : 30), 0);
        queuePanel2.setVisibility(q ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams ql = (LinearLayout.LayoutParams) queuePanel2.getLayoutParams();
        ql.width = l ? Ui.dp(430) : 0;
        ql.weight = l ? 0 : 1;
        ql.leftMargin = l ? 0 : Ui.dp(30);
        queuePanel2.setLayoutParams(ql);
        ((Columns) queue2).setColumns(l ? 1 : 2);
        upNextToggle.setVisibility(l ? View.VISIBLE : View.GONE);         // without lyrics the list is wide already
        showHero();
        allRow.animate().cancel();
        if (first) { allRow.setAlpha(1f); return; }
        allRow.setAlpha(0f);
        allRow.animate().alpha(1f).setStartDelay(0).setDuration(320).start();
    }

    /** The cover on the music page moves while the song plays. In the shared build it rests while driving; the owner's own car keeps it. */
    private void liveCover() {
        if (musicBg != null) musicBg.setLive(ccPlaying && !(driving && isRelease()));
    }
    private boolean driving;

    private void placeHero() {
        int y = 0;                                       // the stage's bottom on the page (the bar sits directly under it)
        if (musicBar != null) {
            for (View x = musicBar; x != null && x != musicPage; x = x.getParent() instanceof View ? (View) x.getParent() : null) y += x.getTop();
            if (y > 0) y -= Ui.dp(2);                    // bar's top margin
        } else {
            for (View x = titleTv2; x != null && x != musicPage; x = x.getParent() instanceof View ? (View) x.getParent() : null) y += x.getTop();
        }
        if (y > 0) musicBg.setHeroBox(Ui.dp(12), y - Ui.dp(8), Ui.dp(540));
    }
    private View musicPage, musicBar;

    /** No lyrics and nothing up next: the cover fills the page behind the buttons. Without a real cover it stays a card. */
    private void showHero() {
        if (musicBg == null || heroTouch == null) return;
        boolean full = musicLay == LAY_ART && realArt != null;
        heroTouch.setVisibility(full ? View.VISIBLE : View.GONE);
        artView2.setVisibility(full ? View.GONE : View.VISIBLE);
        allRow.setGravity(musicLay == LAY_ART ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        allRow.setPadding(musicLay == LAY_ART ? 0 : Ui.dp(24), Ui.dp(6), 0, Ui.dp(6));     // alone, the cover stands right above the play button
        Bitmap b = full ? realArt : null;
        if (full && realArt == lastShown && stickArt != null && Math.min(realArt.getWidth(), realArt.getHeight()) < 700 && ccTitle != null) {
            Bitmap big = ArtCache.large(this, ArtCache.key(ccTitle, ccArtist), nowArtUri, ccTitle, ccArtist, realArtCatalogue,
                    realArt, new Runnable() { @Override public void run() { if (!gone) showHero(); } });
            if (big != null) b = big;
        }
        // the whole cover, from the top edge down to the song's name; the player's name moves aside to make room
        View sw = (View) swAll.getParent();
        if (sw.getVisibility() != View.VISIBLE) sw.setVisibility(full ? View.GONE : View.INVISIBLE);
        srcRow.setGravity(full ? Gravity.END | Gravity.CENTER_VERTICAL : Gravity.CENTER);
        srcRow.setPadding(0, 0, full ? Ui.dp(8) : 0, 0);
        srcRow.setVisibility(full && sw.getVisibility() == View.VISIBLE ? View.INVISIBLE : View.VISIBLE);
        placeHero();
        musicBg.setCover(realArt, b);
        liveCover();
    }

    private boolean upNextBig;
    private TextView upNextToggle;
    private static final android.view.animation.Interpolator SLIDE = new android.view.animation.DecelerateInterpolator(2.2f);

    /**
     * All-in-one view: open Up Next wide (lyrics fade away, the cover shrinks towards the left, the list slides
     * over to fill the space) or back. The layout changes once; the motion itself is only translation, scale and
     * fade on GPU layers, so it runs at the screen's full frame rate instead of re-measuring every frame.
     */
    private void setUpNextBig(final boolean big) {
        if (musicLay != LAY_ALL || big == upNextBig || allRow == null || queuePanel2 == null || queuePanel2.getParent() != allRow
                || allRow.getVisibility() != View.VISIBLE) return;
        upNextBig = big;
        upNextToggle.setText(big ? "Less" : "See All");
        final View q = queuePanel2, art = artView2, ly = lyricsView;
        final int oldLeft = q.getLeft();
        final float shrink = 0.84f;
        art.setPivotX(0);
        art.setPivotY(art.getHeight() / 2f);
        art.animate().cancel();
        art.animate().scaleX(big ? shrink : 1f).scaleY(big ? shrink : 1f).setStartDelay(0).setDuration(340).setInterpolator(SLIDE).withLayer().start();
        ly.animate().cancel();
        if (big) {
            ly.animate().alpha(0f).setStartDelay(0).setDuration(120).withLayer().withEndAction(new Runnable() {
                @Override public void run() {
                    if (!upNextBig) return;
                    ly.setVisibility(View.GONE);
                    LinearLayout.LayoutParams l = (LinearLayout.LayoutParams) q.getLayoutParams();
                    l.width = 0;
                    l.weight = 1;
                    l.leftMargin = Ui.dp(26) - Math.round(art.getWidth() * (1 - shrink));   // into the space the cover gave up
                    q.setLayoutParams(l);
                    ((Columns) queue2).setColumns(2);           // twice the songs in view: that is what opening it is for
                    slideFrom(q, oldLeft);
                }
            }).start();
        } else {
            LinearLayout.LayoutParams l = (LinearLayout.LayoutParams) q.getLayoutParams();
            l.width = Ui.dp(430);
            l.weight = 0;
            l.leftMargin = 0;
            q.setLayoutParams(l);
            ((Columns) queue2).setColumns(1);
            ly.setVisibility(View.VISIBLE);
            ly.setAlpha(0f);
            slideFrom(q, oldLeft);
            ly.animate().alpha(1f).setStartDelay(170).setDuration(220).withLayer().start();
        }
    }

    /** After the next layout: start v where it was (oldLeft) and glide it to its new place. */
    private void slideFrom(final View v, final int oldLeft) {
        v.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                v.getViewTreeObserver().removeOnPreDrawListener(this);
                v.animate().cancel();
                v.setTranslationX(oldLeft - v.getLeft());
                v.animate().translationX(0).setStartDelay(0).setDuration(340).setInterpolator(SLIDE).withLayer().start();
                return true;
            }
        });
    }

    /** Back to the normal sizes at once (switching views): no animation needed. */
    private void resetUpNext() {
        upNextBig = false;
        if (upNextToggle != null) upNextToggle.setText("See All");
        if (lyricsView != null) { lyricsView.animate().cancel(); lyricsView.setVisibility(View.VISIBLE); lyricsView.setAlpha(1f); }
        if (artView2 != null) { artView2.animate().cancel(); artView2.setScaleX(1f); artView2.setScaleY(1f); }
        if (queuePanel2 != null) { queuePanel2.animate().cancel(); queuePanel2.setTranslationX(0); }
        if (queue2 instanceof Columns) ((Columns) queue2).setColumns(1);
    }

    /**
     * The Up Next list: a plain vertical list, or -- opened wide -- the same rows in 2 columns (row by row:
     * 1 2 / 3 4 / ...), so twice as many songs are in view. Divider lines are only drawn in the one-column list.
     */
    static final class Columns extends LinearLayout {
        private int columns = 1;

        Columns(Context c) { super(c); }

        void setColumns(int n) { if (n != columns) { columns = n; requestLayout(); } }

        private static boolean divider(View v) { return "div".equals(v.getTag()); }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            if (columns <= 1) { super.onMeasure(wSpec, hSpec); return; }
            int w = MeasureSpec.getSize(wSpec), gap = Ui.dp(22);
            int cw = Math.max(1, (w - getPaddingLeft() - getPaddingRight() - gap * (columns - 1)) / columns);
            int h = getPaddingTop(), rowH = 0, k = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                if (c.getVisibility() == GONE) continue;
                if (divider(c)) { c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY)); continue; }
                c.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                rowH = Math.max(rowH, c.getMeasuredHeight());
                if (++k % columns == 0) { h += rowH + Ui.dp(6); rowH = 0; }
            }
            if (k % columns != 0) h += rowH;
            setMeasuredDimension(w, h + getPaddingBottom());
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            if (columns <= 1) { super.onLayout(changed, l, t, r, b); return; }
            int w = r - l, gap = Ui.dp(22);
            int cw = Math.max(1, (w - getPaddingLeft() - getPaddingRight() - gap * (columns - 1)) / columns);
            int y = getPaddingTop(), rowH = 0, k = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                if (c.getVisibility() == GONE) continue;
                if (divider(c)) { c.layout(0, 0, 0, 0); continue; }     // hidden in two columns (zero size)
                int col = k % columns, x = getPaddingLeft() + col * (cw + gap);
                c.layout(x, y, x + c.getMeasuredWidth(), y + c.getMeasuredHeight());
                rowH = Math.max(rowH, c.getMeasuredHeight());
                if (++k % columns == 0) { y += rowH + Ui.dp(6); rowH = 0; }
            }
        }
    }

    /** Puts the cover, the lyrics and the Up Next card into the one row; applyLay shows what the song has. */
    private void arrangeMusic() {
        for (View x : new View[]{artView2, lyricsView, queuePanel2}) {
            if (x.getParent() != null) ((ViewGroup) x.getParent()).removeView(x);
        }
        allRow.addView(artView2, new LinearLayout.LayoutParams(-2, -1));
        allRow.addView(lyricsView, lp(0, -1, 1));
        allRow.addView(queuePanel2, sized(430, -1));
        heroTouch = new View(this);                      // the full-page cover takes the same taps and swipes as the small one
        heroTouch.setBackground(roundPressBg(28));
        heroTouch.setOnTouchListener(coverTouch);
        heroTouch.setVisibility(View.GONE);
        allRow.addView(heroTouch, lp(0, -1, 1));
    }

    /** Invisible rounded background only so the press highlight follows the cover's corners (no tint of its own). */
    private android.graphics.drawable.GradientDrawable roundPressBg(int dp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(0x00000000);
        g.setCornerRadius(Ui.dp(dp));
        return g;
    }

    /** On the cover: tap = play / pause, swipe = next / previous. */
    private final View.OnTouchListener coverTouch = new View.OnTouchListener() {
        private float x0;
        @Override public boolean onTouch(View x, MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { x0 = e.getX(); Ui.pressFx(x, true, 0.975f); return true; }
            if (a == MotionEvent.ACTION_UP) {
                Ui.pressFx(x, false, 0.975f);
                float dx = e.getX() - x0;
                if (dx < -Ui.dp(50)) media(2); else if (dx > Ui.dp(50)) media(0); else media(1);
                return true;
            }
            if (a == MotionEvent.ACTION_CANCEL) Ui.pressFx(x, false, 0.975f);
            return true;
        }
    };

    /** Big cover on the left, the song's words on the right, scrolling in time like Apple Music. */
    private View buildLyricsView() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(30), Ui.dp(6), Ui.dp(8), Ui.dp(6));
        artView3 = new MusicUi.SquareImage(this);
        artView3.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artView3.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(18)); }
        });
        artView3.setClipToOutline(true);
        row.addView(artView3, new LinearLayout.LayoutParams(-2, -1));
        lyricsView = new Lyrics.View(this);
        lyricsView.setPadding(Ui.dp(36), 0, Ui.dp(24), 0);
        lyricsView.setMessage("Lyrics will appear here when a song plays");
        lyricsView.setClock(new Lyrics.Clock() {
            @Override public long positionMs() { return livePosition(); }
            @Override public boolean seekable() {
                if (controller == null || isBt(controller)) return false;
                PlaybackState s = controller.getPlaybackState();
                return s != null && (s.getActions() & PlaybackState.ACTION_SEEK_TO) != 0;
            }
            @Override public void seekTo(long ms) {
                if (controller != null) { controller.getTransportControls().seekTo(ms); nowPos = ms; nowPosAt = SystemClock.elapsedRealtime(); }
            }
        });
        row.addView(lyricsView, lp(0, -1, 1));
        return row;
    }

    /** The playing song's lyrics if they have times, else null. */
    List<Lyrics.Line> sungLines;

    /**
     * The refresh button on the music page: when the cover, the lyrics or the name don't match the song that is
     * playing. Forgets what was saved for this song (cover, lyrics, the names kept on screen), asks Android again
     * which player is playing and what, and fetches the cover and lyrics afresh.
     */
    void refreshNowPlaying() {
        String shownTitle = titleTv == null ? null : titleTv.getText().toString(), shownSub = artistTv == null ? null : artistTv.getText().toString();
        if (shownTitle != null) ArtCache.forget(this, ArtCache.key(shownTitle, shownSub));
        if (lyTitle != null) {
            ArtCache.forget(this, ArtCache.key(lyTitle, lyArtist));
            Lyrics.forget(this, Lyrics.keyFor(this, ArtCache.key(lyTitle, lyArtist)));
        }
        boolean bt = btTitle != null;
        if (bt) { ArtCache.forget(this, btArtKey()); btArt = null; }
        stickSong = null; stickSub = null; stickArt = null; stickUri = null; shownStamp = null;
        lyricsKey = null; lyricsFoundFor = null; lyricsScriptKey = null; sungLines = null;
        lastSessionTitle = "";
        queueForce = true;
        Toast.makeText(this, "Refreshing song info\u2026", Toast.LENGTH_SHORT).show();
        startMedia();                                    // a fresh look at the players: picks the one really playing
        btCatchUp(true);                                 // ...and asks the phone's Bluetooth link for its song
        refreshMusic();
        if (bt) btArtLookup();                           // Bluetooth sends no picture: look the cover up again
    }

    /** Asks for the playing song's lyrics (once per song; cached on the unit). */
    private void loadLyrics(String title, String artist) {
        if (lyricsView == null || title == null) return;
        lyTitle = title;
        lyArtist = artist;
        final String key = Lyrics.keyFor(this, ArtCache.key(title, artist));
        if (key.equals(lyricsKey)) return;
        final String forSong = title + "\n" + (artist == null ? "" : artist);
        if (forSong.equals(lyricsFoundFor) && Lyrics.keyFor(this, "").equals(lyricsScriptKey)) return;   // same song, already showing lyrics
        if (lyricsKey != null && !lyricsKey.equals(key)) Lyrics.cancel(lyricsKey);   // old song's retries are not needed
        lyricsKey = key;
        lyricsFoundFor = null;
        lyricsScriptKey = Lyrics.keyFor(this, "");
        lyricsView.setMessage("Looking for lyrics\u2026");
        lyricsPending = true;
        layMusic(false);
        sungLines = null;
        long dur = 0;
        if (controller == null || isBt(controller)) dur = btTitle != null ? btDur : 0;
        else try {
            MediaMetadata md = controller.getMetadata();
            if (md != null) dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        } catch (Throwable ignored) {}
        Lyrics.fetch(this, key, title, artist, dur, new Lyrics.Callback() {
            @Override public void onLyrics(String k, List<Lyrics.Line> lines, boolean synced) {
                if (gone || !k.equals(lyricsKey)) return;         // the song changed meanwhile
                lyricsView.setLines(lines, synced);
                lyricsPending = false;
                layMusic(false);
                sungLines = synced ? lines : null;
                if (widgets != null) widgets.refresh(HomeWidgets.LYRICS);
                if (lines != null && !lines.isEmpty()) lyricsFoundFor = forSong;
            }
        });
    }

    /** Big cover on the left (swipe it for next / previous, tap to pause), the whole Up Next list on the right. */
    private View buildQueueView() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(30), Ui.dp(6), Ui.dp(8), Ui.dp(6));
        artView2 = new MusicUi.SquareImage(this);
        artView2.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artView2.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(18)); }
        });
        artView2.setClipToOutline(true);
        artView2.setBackground(roundPressBg(18));
        artView2.setOnTouchListener(coverTouch);
        row.addView(artView2, new LinearLayout.LayoutParams(-2, -1));

        LinearLayout panel = card(LinearLayout.VERTICAL, 10);
        LinearLayout.LayoutParams pl = lp(0, -1, 1);
        pl.leftMargin = Ui.dp(30);
        row.addView(panel, pl);
        // header: "Up Next" ........ [See All]  -- in the all-in-one view the list can open wide, like YouTube Music
        LinearLayout hr = new LinearLayout(this);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        TextView h = Ui.text(this, 17, WHITE, Ui.BOLD);
        h.setText("Up Next");
        hr.addView(h, lp(0, -2, 1));
        upNextToggle = Ui.text(this, 16, WHITE, Ui.SEMI);
        upNextToggle.setText("See All");
        upNextToggle.setGravity(Gravity.CENTER);
        upNextToggle.setPadding(Ui.dp(20), 0, Ui.dp(20), 0);
        upNextToggle.setBackground(new Ui.Glass(Ui.dp(22), 0x33FFFFFF));
        Ui.lift(upNextToggle, Ui.dp(22), 6);
        Ui.pressable(upNextToggle);
        hr.addView(upNextToggle, new LinearLayout.LayoutParams(-2, Ui.dp(44)));
        View.OnClickListener flipList = new View.OnClickListener() {
            @Override public void onClick(View x) { setUpNextBig(!upNextBig); }
        };
        upNextToggle.setOnClickListener(flipList);
        h.setClickable(true);
        h.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        Ui.pressable(h, 0.96f);
        h.setOnClickListener(flipList);
        panel.addView(hr, new LinearLayout.LayoutParams(-1, -2));
        upNextFrom = Ui.text(this, 14, Ui.DIM, Ui.REG);
        panel.addView(upNextFrom);
        queueEmpty2 = Ui.text(this, 16, Ui.DIM, Ui.REG);
        queueEmpty2.setSingleLine(false);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = Ui.dp(12);
        panel.addView(queueEmpty2, el);
        MusicUi.TouchScroll sc = new MusicUi.TouchScroll(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setVerticalFadingEdgeEnabled(true);
        sc.setFadingEdgeLength(Ui.dp(28));
        queue2 = new Columns(this);                     // 1 column; 2 when Up Next is opened wide
        queue2.setOrientation(LinearLayout.VERTICAL);
        sc.addView(queue2, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scl = lp(-1, 0, 1);
        scl.topMargin = Ui.dp(6);
        panel.addView(sc, scl);
        queuePanel2 = panel;
        return row;
    }

    /** History on the left, the playing song in the middle, then the app's queue (or a "Next" tile) on the right. */
    private void rebuildFlow() {
        if (flow == null) return;
        List<CoverFlow.Item> list = new ArrayList<>(songHistory);
        int current = list.size();
        if (nowItem != null && nowItem.art == null && controller != null && !isBt(controller)) {
            String[] ka = nowItem.key.split("\\|", 2);
            String k = ArtCache.key(ka[0], ka.length > 1 ? ka[1] : "");
            Bitmap b = ArtCache.get(this, k);
            if (b != null) nowItem = new CoverFlow.Item(nowItem.key, nowItem.title, b, -1, false);
            else ArtCache.want(this, k, nowArtUri, ka[0], ka.length > 1 ? ka[1] : "", artReady);
        }
        list.add(nowItem != null ? nowItem
                : new CoverFlow.Item("none", "", Icons.darkNoteTile(Ui.dp(200)), -1, false));
        if (!upcoming.isEmpty()) {
            int n = 0;
            for (MediaSession.QueueItem q : upcoming) {
                android.media.MediaDescription d = q == null ? null : q.getDescription();
                String t = d == null || d.getTitle() == null ? "" : d.getTitle().toString();
                list.add(new CoverFlow.Item("q" + (q == null ? 0 : q.getQueueId()) + t, t, queueArt(d, n++), q == null ? -1 : q.getQueueId(), false));
            }
        } else {
            list.addAll(songForward);
            list.add(new CoverFlow.Item("ghost-next", "", null, -1, true));
        }
        flow.setItems(list, current);
    }

    /** Picture for a queued song: the app's own, else one fetched ahead of time (null until it arrives). */
    /** index = place in Up Next: the app's own pictures for the first 30, an iTunes search only for the next 6. */
    private Bitmap queueArt(android.media.MediaDescription d, int index) {
        String t = d == null || d.getTitle() == null ? "" : d.getTitle().toString();
        String a = d == null || d.getSubtitle() == null ? "" : d.getSubtitle().toString();
        String k = ArtCache.key(t, a);
        if (d != null && d.getIconBitmap() != null) { ArtCache.put(k, d.getIconBitmap()); return d.getIconBitmap(); }
        Bitmap b = ArtCache.get(this, k);
        int uriLimit = musicScreenSeen ? 12 : 2;
        int itunesLimit = musicScreenSeen ? 4 : 0;
        if (b == null && index < uriLimit && d != null) ArtCache.want(this, k, d.getIconUri(), t, a, artReady, false, index < itunesLimit);
        return b;
    }

    /** Pictures arrive one by one: redraw once they have settled for a moment, not for every single one. */
    private final Runnable artReady = new Runnable() {
        @Override public void run() {
            if (gone) return;
            ui.removeCallbacks(artRedraw);
            ui.postDelayed(artRedraw, 300);
        }
    };
    private final Runnable artRedraw = new Runnable() {
        @Override public void run() { queueForce = true; refreshMusic(); }
    };

    /** Keeps the left / right history when the song changes (also for Bluetooth, which shares no queue). */
    private void trackSong(String key, String main, Bitmap art) {
        if (key == null) return;
        if (nowItem != null && nowItem.key.equals(key)) {
            if (art != null && nowItem.art != art) nowItem = new CoverFlow.Item(key, main, art, -1, false);
            return;
        }
        CoverFlow.Item n = new CoverFlow.Item(key, main, art, -1, false);
        if (!songHistory.isEmpty() && songHistory.get(songHistory.size() - 1).key.equals(key)) {
            songHistory.remove(songHistory.size() - 1);                 // went back
            if (nowItem != null) songForward.add(0, nowItem);
        } else {
            if (!songForward.isEmpty() && songForward.get(0).key.equals(key)) songForward.remove(0);   // forward again
            else songForward.clear();
            if (nowItem != null) songHistory.add(nowItem);
            while (songHistory.size() > 15) songHistory.remove(0);
        }
        nowItem = n;
    }

    // ------------------------------------------------------------ all apps screen

    private View buildApps() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setBackgroundColor(0x40000000);       // light veil: wallpaper shows through like an iPad home screen
        v.setClickable(true);
        v.addView(statusBar(), new LinearLayout.LayoutParams(-1, Ui.dp(76)));

        LinearLayout body = new LinearLayout(this);
        body.setPadding(Ui.dp(28), 0, Ui.dp(28), Ui.dp(2));
        v.addView(body, lp(-1, 0, 1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        body.addView(col, lp(0, -1, 1));

        LinearLayout pill = new LinearLayout(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(new Ui.Glass(Ui.dp(26)));
        pill.setPadding(Ui.dp(20), 0, Ui.dp(20), 0);
        pill.addView(new Ui.GlyphView(this, Glyphs.SEARCH, Ui.DIM), sized(22, 22));
        search = new EditText(this);
        search.setBackground(null);
        search.setHint("Search apps");
        search.setHintTextColor(0x99FFFFFF);
        search.setTextColor(WHITE);
        search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(20));
        search.setSingleLine(true);
        search.setPadding(Ui.dp(12), 0, 0, 0);
        try { search.setShowSoftInputOnFocus(false); } catch (Throwable ignored) {}   // our glass keyboard instead
        Ui.pressable(search, 0.99f);
        search.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { if (grid != null && grid.getVisibility() == View.VISIBLE) searchKeys().showIn(root); }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { adapter.filter(s.toString()); }
        });
        pill.addView(search, lp(0, -1, 1));
        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setGravity(Gravity.CENTER);
        pillRow.addView(pill, sized(520, 52));
        pillRowCancel = pillRow;
        LinearLayout.LayoutParams pll = new LinearLayout.LayoutParams(-1, Ui.dp(52));
        pll.topMargin = Ui.dp(4);
        pll.bottomMargin = Ui.dp(10);
        col.addView(pillRow, pll);

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setVerticalSpacing(Ui.dp(6));
        grid.setHorizontalSpacing(Ui.dp(18));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        android.graphics.drawable.GradientDrawable rowPressed = new android.graphics.drawable.GradientDrawable();
        rowPressed.setColor(0x2EFFFFFF);
        rowPressed.setCornerRadius(Ui.dp(16));
        android.graphics.drawable.StateListDrawable rowSel = new android.graphics.drawable.StateListDrawable();
        rowSel.addState(new int[]{android.R.attr.state_pressed}, rowPressed);
        rowSel.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0x00000000));
        grid.setSelector(rowSel);
        grid.setDrawSelectorOnTop(true);
        grid.setPadding(Ui.dp(40), Ui.dp(10), Ui.dp(40), Ui.dp(14));
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(false);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        adapter = new AppAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View view, int pos, long id) { launch(adapter.get(pos).cn); }
        });
        grid.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View view, int pos, long id) {
                appMenu(view, adapter.get(pos).cn);
                return true;
            }
        });
        grid.setVisibility(View.GONE);

        library = new AppLibrary(this, new AppLibrary.Host() {
            @Override public void launch(ComponentName cn) { MainActivity.this.launch(cn); }
            @Override public void menu(View anchor, ComponentName cn) { appMenu(anchor, cn); }
            @Override public void search() { searchMode(true); }
        });
        FrameLayout stack = new FrameLayout(this);
        stack.setClipChildren(false);
        stack.addView(library.view, new FrameLayout.LayoutParams(-1, -1));
        stack.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        // the field only takes focus once search is opened (it grabbed focus by itself and showed the list)
        search.setFocusable(false);
        search.setFocusableInTouchMode(false);
        pillRowCancel.setVisibility(View.GONE);
        cancel = Ui.text(this, 19, WHITE, Ui.MED);
        cancel.setText("Cancel");
        cancel.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(6), Ui.dp(10));
        cancel.setVisibility(View.GONE);
        cancel.setClickable(true);
        Ui.pressable(cancel);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { searchMode(false); }
        });
        pillRowCancel.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        col.addView(stack, lp(-1, 0, 1));
        addDock(v, 4);
        return v;
    }

    /** iOS: tapping search shows every app A-Z; Cancel goes back to the app pages. */
    private void searchMode(boolean on) {
        if (grid == null) return;
        if (on == (grid.getVisibility() == View.VISIBLE)) return;
        grid.setVisibility(on ? View.VISIBLE : View.GONE);
        library.view.setVisibility(on ? View.GONE : View.VISIBLE);
        cancel.setVisibility(on ? View.VISIBLE : View.GONE);
        pillRowCancel.setVisibility(on ? View.VISIBLE : View.GONE);
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (!on) {
            search.setText("");
            search.clearFocus();
            search.setFocusable(false);
            search.setFocusableInTouchMode(false);
            if (im != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
            if (keys != null) keys.hide();
            grid.setPadding(grid.getPaddingLeft(), grid.getPaddingTop(), grid.getPaddingRight(), Ui.dp(14));
        } else {
            grid.setPadding(grid.getPaddingLeft(), grid.getPaddingTop(), grid.getPaddingRight(), Ui.dp(290));   // results scroll clear of the keyboard
            grid.setSelection(0);
            search.setFocusable(true);
            search.setFocusableInTouchMode(true);
            search.requestFocus();
            searchKeys().showIn(root);
        }
    }

    private GlassKeyboard keys;

    /** Glass Home's own iOS-style keyboard for app search; Search opens the first match. */
    private GlassKeyboard searchKeys() {
        if (keys == null) keys = new GlassKeyboard(this);
        keys.attach(search, "Search", new Runnable() {
            @Override public void run() {
                if (adapter != null && adapter.getCount() > 0) launch(adapter.get(0).cn);
            }
        });
        return keys;
    }

    private boolean appsBack() {
        if (apps == null || apps.getVisibility() != View.VISIBLE) return false;
        if (library.back()) return true;
        if (grid.getVisibility() == View.VISIBLE) { searchMode(false); return true; }
        return false;
    }

    private void appDetails(String pkg) {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
        } catch (Exception ignored) {}
    }

    final class AppAdapter extends BaseAdapter {
        private final List<App> shown = new ArrayList<>();

        void filter(String query) {
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (App a : allApps) if (q.isEmpty() || a.label.toLowerCase(Locale.ROOT).contains(q)) shown.add(a);
            notifyDataSetChanged();
        }

        App get(int i) { return shown.get(i); }
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View cv, ViewGroup parent) {
            LinearLayout t;          // App Library search: an A-Z list of rows, icon then name
            if (cv == null) {
                t = new LinearLayout(MainActivity.this);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
                t.addView(new ImageView(MainActivity.this), sized(56, 56));
                TextView l = Ui.text(MainActivity.this, 19, WHITE, Ui.MED);
                l.setSingleLine(true);
                l.setEllipsize(android.text.TextUtils.TruncateAt.END);
                l.setShadowLayer(Ui.dp(3), 0, Ui.dp(1), 0x55000000);
                LinearLayout.LayoutParams ll = lp(0, -2, 1);
                ll.leftMargin = Ui.dp(16);
                t.addView(l, ll);
                t.setClickable(true);
                Ui.pressable(t, 0.98f);
            } else t = (LinearLayout) cv;
            App a = shown.get(i);
            ((ImageView) t.getChildAt(0)).setImageBitmap(Icons.get(MainActivity.this, a.cn, Ui.dp(96)));
            ((TextView) t.getChildAt(1)).setText(a.label);
            return t;
        }
    }

    // ------------------------------------------------------------ apps

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        allApps.clear();
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            if (getPackageName().equals(r.activityInfo.packageName)) continue;
            allApps.add(new App(String.valueOf(r.loadLabel(pm)), new ComponentName(r.activityInfo.packageName, r.activityInfo.name)));
        }
        for (String k : Dock.SYSTEM_APPS) allApps.add(new App(Dock.name(k), Dock.systemApp(this, k)));
        final Collator col = Collator.getInstance();
        Collections.sort(allApps, new Comparator<App>() {
            @Override public int compare(App a, App b) { return col.compare(a.label, b.label); }
        });
        adapter.filter(search.getText().toString());
        library.setApps(allApps);
        buildCenter();
    }

    private App find(String... pkgs) {
        for (String p : pkgs) {
            Intent li = getPackageManager().getLaunchIntentForPackage(p);
            ComponentName main = li == null ? null : li.getComponent();
            App any = null;
            for (App a : allApps) {
                if (!a.cn.getPackageName().equals(p)) continue;
                if (main != null && a.cn.getClassName().equals(main.getClassName())) return a;
                if (any == null) any = a;
            }
            if (any != null) return any;
        }
        return null;
    }

    /** The icons and widgets of the home screen, as you arranged them; until you do, eight apps and the music card. */
    private void buildCenter() {
        // the app that opens when nothing is playing (and no phone on Bluetooth): YouTube Music, YouTube, Spotify, Apple, Amazon
        App music = find(MUSIC_ORDER);
        musicPkg = music == null ? null : music.cn.getPackageName();
        if (homeGrid == null) return;                     // the Drive mode panel has no icons
        String saved = homePrefs().getString(HOME_LAYOUT, null);
        List<HomeLayout.Item> l = saved == null ? firstLayout() : HomeLayout.read(saved);
        List<HomeLayout.Item> back = new ArrayList<>();
        for (HomeLayout.Item i : l) {
            if (!i.key.startsWith(Dock.APP)) continue;
            HomeLayout.Item was = HomeLayout.find(homeGrid.items(), i.key);
            i.gone = appFor(i.key) == null;
            if (was != null && was.gone && !i.gone) back.add(i);
        }
        l.removeAll(back);                                // an app that came back takes its place last: what moved in there stays
        l.addAll(back);
        HomeLayout.settle(l);
        if (placeUpdates(l, saved != null)) homePrefs().edit().putString(HOME_LAYOUT, HomeLayout.write(l)).apply();
        homeGrid.set(l);
    }

    private static final String[] UPDATES_SLOT = {"com.android.settings", "com.tw.settings", "com.tw.radio"};

    /** The Updates app takes the Settings icon's place (or Radio's), so the home screen keeps its eight icons.
     *  True when the layout changed and should be saved. */
    private boolean placeUpdates(List<HomeLayout.Item> l, boolean saved) {
        HomeLayout.Item up = HomeLayout.find(l, Dock.UPDATES);
        if (up != null) {
            // 1.7 first put it on a page of its own: once, move it into the Settings place instead
            if (!saved || homePrefs().getBoolean("updates_slot", false)) return false;
            homePrefs().edit().putBoolean("updates_slot", true).apply();
            boolean alone = true;
            for (HomeLayout.Item i : l) if (i != up && !i.gone && i.page == up.page) alone = false;
            HomeLayout.Item slot = alone && up.page > 0 ? slotFor(l) : null;
            if (slot == null) return false;
            l.remove(up);
            l.set(l.indexOf(slot), new HomeLayout.Item(Dock.UPDATES, slot.page, slot.x, slot.y, 2, 2));
            return true;
        }
        homePrefs().edit().putBoolean("updates_slot", true).apply();
        HomeLayout.Item slot = slotFor(l);
        if (slot != null) l.set(l.indexOf(slot), new HomeLayout.Item(Dock.UPDATES, slot.page, slot.x, slot.y, 2, 2));
        else if (!HomeLayout.add(l, new HomeLayout.Item(Dock.UPDATES, 0, 0, 0, 2, 2), 0)) {
            HomeLayout.Item last = l.get(l.size() - 1);   // every page full: the Updates app takes the last thing's place
            l.set(l.size() - 1, new HomeLayout.Item(Dock.UPDATES, last.page, last.x, last.y, 2, 2));
        }
        return saved;
    }

    /** The Settings icon (or else Radio) on the home screen, 2x2, if there is one. */
    private HomeLayout.Item slotFor(List<HomeLayout.Item> l) {
        for (String pkg : UPDATES_SLOT)
            for (HomeLayout.Item i : l) {
                if (i.gone || !i.key.startsWith(Dock.APP) || i.w != 2 || i.h != 2) continue;
                App a = appFor(i.key);
                if (a != null && a.cn.getPackageName().equals(pkg)) return i;
            }
        return null;
    }

    private List<HomeLayout.Item> firstLayout() {
        App[] want = {
                find("com.tw.bt"), find("com.spotify.music"), find("com.google.android.apps.maps"), find("com.apple.android.music"),
                find("com.tw.radio"), find("com.google.android.youtube"), find("com.google.android.apps.youtube.music"), find("com.android.settings"),
        };
        List<App> picks = new ArrayList<>();
        for (App a : want) if (a != null && !picks.contains(a)) picks.add(a);
        for (App a : allApps) { if (picks.size() >= 8) break; if (!picks.contains(a) && Dock.system(a.cn) == null) picks.add(a); }
        List<HomeLayout.Item> l = new ArrayList<>();
        for (int i = 0; i < picks.size(); i++) l.add(new HomeLayout.Item(Dock.appKey(picks.get(i).cn), 0, i % 4 * 2, i / 4 * 2, 2, 2));
        l.add(new HomeLayout.Item(HomeWidgets.MUSIC, 0, 8, 0, 4, 4));
        return l;
    }

    /** One of the theme's own "apps" was tapped. x: where, for the slider that pops up there. */
    private void openSystem(String k, float x) {
        Dock.lastX = x;
        if (Dock.STANDBY.equals(k)) showGallery();        // all its faces to choose from; the Dock's button starts it at once
        else dockAction(k);
    }

    private void launch(ComponentName cn) {
        if (Dock.system(cn) != null) { openSystem(Dock.system(cn), root.getWidth() / 2f); return; }
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setComponent(cn);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            android.os.Bundle full = MapsWindow.PKG.equals(cn.getPackageName()) ? MapsWindow.fullScreen(this) : null;
            if (full != null) { MapsWindow.shown = false; startActivity(i, full); }   // opened on purpose: full screen, not the box
            else startActivity(i);
            AppLibrary.noteLaunch(this, cn.getPackageName());
            if ("com.google.android.apps.maps".equals(cn.getPackageName()) && floatPanel != null) {
                // the two cards (next turn + music) on the right of Google Maps, like the nav page
                if (!FloatPanel.allowed(this)) {
                    android.util.Log.w("GlassPanel", "no 'draw over apps' permission");
                    Toast.makeText(this, "Glass panel needs 'draw over apps': run ./install-test.sh once", Toast.LENGTH_LONG).show();
                } else if (Safety.reversing(this) == null) {
                    android.util.Log.w("GlassPanel", "can't tell if the reverse camera is on (no usage access): no panel");
                    Toast.makeText(this, "Glass panel needs usage access: run ./install-test.sh once", Toast.LENGTH_LONG).show();
                } else {
                    ui.postDelayed(new Runnable() { @Override public void run() { floatPanel.show(); } }, 600);
                    android.util.Log.i("GlassPanel", "panel over Google Maps");
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't open this app", Toast.LENGTH_SHORT).show();
        }
    }

    /** Google Maps full screen, with the music panel floating beside it. */
    // ------------------------------------------------------------ live internet speed

    private final List<TextView> netTvs = new ArrayList<>();
    private long netRx = -1, netTx = -1, netAt;
    private float netDown, netUp;          // bytes per second, smoothed

    /** The date with the live internet speed after it, in one line of the clock's fixed-width box. */
    private View dateWithNet(TextView date) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(date, new LinearLayout.LayoutParams(-2, -2));
        TextView t = Ui.text(this, 15, Ui.DIM, Ui.REG);
        t.setSingleLine(true);
        t.setEllipsize(null);
        t.setText("");
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, -2, 1);
        l.leftMargin = Ui.dp(12);
        r.addView(t, l);
        netTvs.add(t);
        return r;
    }

    /** Once a second while Glass Home is on screen: how much came in (down) and went out (up) through any network. */
    private final Runnable netLoop = new Runnable() {
        @Override public void run() {
            ui.postDelayed(this, 1000);
            long rx = android.net.TrafficStats.getTotalRxBytes(), tx = android.net.TrafficStats.getTotalTxBytes();
            long now = SystemClock.elapsedRealtime();
            if (rx < 0 || tx < 0) { for (TextView t : netTvs) t.setText(""); return; }   // the unit doesn't count traffic
            if (netRx >= 0 && now > netAt) {
                float secs = (now - netAt) / 1000f;
                float down = Math.max(0, rx - netRx) / secs, up = Math.max(0, tx - netTx) / secs;
                netDown = netDown == 0 ? down : netDown * 0.4f + down * 0.6f;   // a little smoothing, still live
                netUp = netUp == 0 ? up : netUp * 0.4f + up * 0.6f;
                boolean online = isOnline();
                String txt = online ? "\u2193 " + rate(netDown) : "Offline";
                for (TextView t : netTvs) {
                    if (!txt.contentEquals(t.getText())) t.setText(txt);   // same text: no relayout of the whole screen
                    t.setTextColor(!online ? 0xFFFF9F0A : netDown > 50_000 ? 0xFF30D158 : Ui.DIM);   // green while data is flowing
                }
            }
            netRx = rx; netTx = tx; netAt = now;
        }
    };

    private boolean isOnline() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) { return true; }
    }

    private static String rate(float bps) {
        if (bps < 1024) return "0 KB/s";
        if (bps < 1000 * 1024) return Math.round(bps / 1024) + " KB/s";
        return String.format(java.util.Locale.US, "%.1f MB/s", bps / (1024f * 1024f));
    }

    /** The home screen's small turn card: same live distance as the nav page. */
    void liveNavDist(String s) { if (navDist != null && s != null && !s.contentEquals(navDist.getText())) navDist.setText(s); }

    boolean uiResumed() { return resumed; }

    FrameLayout rootView() { return root; }

    private void setSpeed(String s) {
        if (updates != null) updates.visibility();
        if (speedTv != null) speedTv.setText(s);
        if (widgets != null) widgets.refresh(HomeWidgets.SPEED);
        if (navScreen != null) navScreen.speed(s);
    }

    void openMaps() { openPkg("com.google.android.apps.maps"); }

    private void openPkg(String pkg) {
        App a = find(pkg);
        if (a != null) launch(a.cn);
        else Toast.makeText(this, "This app isn't installed", Toast.LENGTH_SHORT).show();
    }

    private long lastWelcome;

    /** The car-start hello (or the goodbye). Shown once per start, even though the start opens Glass Home twice. */
    void showWelcome(boolean hello, long hold) {
        long now = SystemClock.elapsedRealtime();
        if (hello && now - lastWelcome < 30_000L) return;
        if (hello) lastWelcome = now;
        String t = tempTv == null ? "" : tempTv.getText().toString(), pl = placeTv == null ? "" : placeTv.getText().toString();
        if (t.startsWith("--")) t = "";
        if ("Weather".equals(pl)) pl = "";
        Welcome.show(root, hello, hold, weatherGlyph == null ? Glyphs.SUN : weatherGlyph.glyph, t, pl);
    }

    /** Ignition off: a short goodbye before the unit sleeps. */
    private final BroadcastReceiver accOffRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (gallery != null && gallery.showing()) gallery.stop();
            showWelcome(false, 6000);
        }
    };

    /** Ignition on (the unit wakes from parking): Glass Home first. Registered here because Android 8 doesn't deliver it to the manifest. */
    private final BroadcastReceiver accRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { BootReceiver.accOn(c); }
    };

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { loadApps(); }
    };

    // ------------------------------------------------------------ clock, wifi, bluetooth, gps guard

    private final BroadcastReceiver tickReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (updates != null && ConnectivityManager.CONNECTIVITY_ACTION.equals(i.getAction())) updates.network();
            // the internet is back, or the clock was just put right (a wrong date makes every secure connection fail)
            if ((ConnectivityManager.CONNECTIVITY_ACTION.equals(i.getAction()) || Intent.ACTION_TIME_CHANGED.equals(i.getAction()))
                    && (wxOkAt == 0 || SystemClock.elapsedRealtime() - wxOkAt > 10 * 60_000L)) { wxFails = 0; fetchWeather(); }
            if (updates != null && (ConnectivityManager.CONNECTIVITY_ACTION.equals(i.getAction())
                    || Intent.ACTION_TIME_CHANGED.equals(i.getAction()))) updates.schedule();
            if (updates != null) updates.visibility();
            if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(i.getAction())) {
                if (GpsGuard.ensureOn(c) && resumed) startGps();
                return;
            }
            updateClock();
            updateRadios();
        }
    };

    private TextView anaDay, anaDate;
    private View homeClock;

    /** Swipe on the time: the old face slides away in the swipe's direction and the other one follows it in. */
    private void swapClock(final View out, View in, boolean down) {
        float d = Ui.dp(36) * (down ? 1 : -1);
        out.animate().cancel();
        out.animate().translationY(d).alpha(0f).setDuration(180).withEndAction(new Runnable() {
            @Override public void run() { out.setVisibility(View.GONE); out.setTranslationY(0); out.setAlpha(1f); }
        }).start();
        in.setVisibility(View.VISIBLE);
        in.setAlpha(0f);
        in.setTranslationY(-d);
        in.animate().translationY(0).alpha(1f).setDuration(320).setStartDelay(60)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.2f)).start();
    }

    private void updateClock() {
        Date now = new Date();
        String hm = new SimpleDateFormat("h:mm", Locale.US).format(now);
        String ampm = new SimpleDateFormat("a", Locale.US).format(now);
        String d = new SimpleDateFormat("EEE, MMM d", EN).format(now);
        for (TextView t : barClocks) {
            // 12-hour time with a smaller AM / PM after it
            android.text.SpannableString sp = new android.text.SpannableString(hm + " " + ampm);
            float rel = t.getTextSize() > Ui.dp(50) ? 0.3f : 0.7f;
            sp.setSpan(new android.text.style.RelativeSizeSpan(rel), hm.length(), sp.length(), 0);
            t.setText(sp);
        }
        for (TextView t : barDates) t.setText(d);
        if (anaDay != null) {
            anaDay.setText(new SimpleDateFormat("EEEE", EN).format(now).toUpperCase(EN));
            anaDate.setText(new SimpleDateFormat("MMM d", EN).format(now));
        }
        if (homeTop != null) homeTop.requestLayout();
        if (widgets != null) widgets.refresh(HomeWidgets.CLOCK, HomeWidgets.DATE, HomeWidgets.SAVER);
        applyDayNight();
    }

    /** Night (19:00 to 06:00): darker wallpaper and lower screen brightness, so the cabin isn't blinding after dark. */
    private void applyDayNight() {
        Theme.listener = themeListener;
        Theme.refresh();
        if (shownDark != Theme.dark) applyTheme(true);      // changed while another instance was listening
        if (appearance != null && appearance.view.getVisibility() == View.VISIBLE) appearance.refresh();
        if (moon != null) moon.invalidate();
    }

    /** Recolours every screen in place; a snapshot of the old look fades out on top, so there is no flash or jump. */
    private void applyTheme(boolean animate) {
        shownDark = Theme.dark;
        ImageView shot = null;
        if (animate && root.getWidth() > 0 && root.getHeight() > 0) {
            try {
                Bitmap b = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
                root.draw(new Canvas(b));
                shot = new ImageView(this);
                shot.setImageBitmap(b);
                root.addView(shot, new FrameLayout.LayoutParams(-1, -1));
            } catch (OutOfMemoryError ignored) {}
        }
        wallFilter(false);
        if (wifiTile != null) wifiTile.retheme();
        if (btTile != null) btTile.retheme();
        if (moon != null) moon.invalidate();
        appearance.refresh();
        if (animate && homeGrid != null && !allApps.isEmpty()) {     // icons switch to their dark / light versions
            buildCenter();
            adapter.filter(search.getText().toString());
            library.invalidate();
        }
        Dock.rethemeAll();
        Theme.apply(root, false, true);
        if (shot != null) {
            final ImageView s = shot;
            s.animate().alpha(0f).setDuration(350).withEndAction(new Runnable() {
                @Override public void run() { root.removeView(s); }
            }).start();
        }
    }

    private void updateRadios() {
        Connectivity.State s = Connectivity.read(this);
        for (Ui.GlyphView g : wifiViews) g.setAlpha(s.wifi == Connectivity.CONNECTED ? 1f : s.wifi == Connectivity.ON ? 0.6f : 0.3f);
        for (Ui.GlyphView g : btViews) g.setAlpha(s.bt == Connectivity.CONNECTED ? 1f : s.bt == Connectivity.ON ? 0.6f : 0.3f);
        if (wifiTile != null) wifiTile.set(s.wifi, s.wifi == Connectivity.OFF ? "Off"
                : s.wifi == Connectivity.CONNECTED ? (s.ssid != null ? s.ssid : "Connected") : "Not Connected");
        if (btTile != null) btTile.set(s.bt, s.bt == Connectivity.OFF ? "Off"
                : s.bt == Connectivity.CONNECTED ? (s.btName != null ? s.btName : "Connected") : "Not Connected");
    }

    /** Wi-Fi / Bluetooth changes: refresh now, and again shortly after, since Android settles the new state a moment later. */
    private final BroadcastReceiver radioReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            android.util.Log.i("GlassHome", "radio " + a);
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a) && i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) != BluetoothAdapter.STATE_ON) {
                btAudioState = -1;
                btCheckedAt = 0;
                ui.removeCallbacks(btLinkCheck);
                forgetBtSong("bluetooth off");
            } else if (android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(a)) {
                ui.removeCallbacks(phoneGoneCheck);  // a pause or a reconnect drops the link for a moment: wait
                ui.postDelayed(phoneGoneCheck, 20_000);
            } else if (android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED.equals(a)) {
                ui.removeCallbacks(phoneGoneCheck);
                btCheckedAt = 0;
                btAsks = 0;
                btAskedAt = -60_000;
                ui.removeCallbacks(btLinkCheck);
                ui.postDelayed(btLinkCheck, 500);
            } else if ("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED".equals(a)
                    || "android.bluetooth.a2dpsink.profile.action.CONNECTION_STATE_CHANGED".equals(a)) {
                int st = i.getIntExtra("android.bluetooth.profile.extra.STATE", -1);
                btAudioState = -1;
                if (st == 2) {                       // A2DP sink connected: look for playback shortly
                    ui.removeCallbacks(phoneGoneCheck);
                    btCheckedAt = 0;
                    btAsks = 0;
                    btAskedAt = -60_000;
                    ui.removeCallbacks(btLinkCheck);
                    ui.postDelayed(btLinkCheck, 500);
                } else if (st == 0 || st == 3) {     // disconnected / disconnecting
                    btCheckedAt = 0;
                    ui.removeCallbacks(btLinkCheck);
                    ui.postDelayed(btLinkCheck, 500);
                    ui.removeCallbacks(phoneGoneCheck);
                    ui.postDelayed(phoneGoneCheck, 20_000);
                }
            }
            updateRadios();
            ui.removeCallbacks(radioRecheck);
            ui.postDelayed(radioRecheck, 1500);
        }
    };
    private final Runnable radioRecheck = new Runnable() { @Override public void run() { updateRadios(); } };
    private final Runnable btLinkCheck = new Runnable() { @Override public void run() {
        if (gone) return;
        btCheckedAt = 0;
        btCatchUp(true);
    } };
    /** 20 s after the link dropped: still no phone at all (audio or calls)? Then it really left. */
    private final Runnable phoneGoneCheck = new Runnable() { @Override public void run() {
        if (gone) return;
        if (btPhoneConnected() || btLinkUp()) return;
        forgetBtSong("phone gone");
    } };

    /** A phone is on Bluetooth for calls (HFP client / headset), even when its music link is idle. */
    private boolean btLinkUp() {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null || !ba.isEnabled()) return false;
            for (int p : new int[]{1, 16, 2}) if (ba.getProfileConnectionState(p) == 2) return true;   // headset, HFP client, A2DP
        } catch (Exception ignored) {}
        return false;
    }

    // ------------------------------------------------------------ GPS speed

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            lastLoc = l;
            LiveMap.feed(l);                              // the trip card's live map
            NavHub.speed(l);                              // turn distance counts down between Maps' updates
            Theme.setLocation(l.getLatitude(), l.getLongitude());
            if (!weatherFromGps) fetchWeather();          // first real position: replace the default-place weather
            else if (wxAt > 0 && SystemClock.elapsedRealtime() - wxAt > 5 * 60_000L) {   // driven somewhere new:
                float[] d = new float[1];                                                    // fresh weather after 8 km
                Location.distanceBetween(wxLat, wxLon, l.getLatitude(), l.getLongitude(), d);
                if (d[0] > 8000) fetchWeather();
            }
            lastFixAt = SystemClock.elapsedRealtime();
            float kmh = l.hasSpeed() ? l.getSpeed() * 3.6f : 0f;
            boolean d = driving ? kmh > 2f : kmh > 6f;               // (parked GPS wobbles by a few km/h)
            if (d != driving) { driving = d; liveCover(); }
            if (kmh < 3f) kmh = 0f;
            setSpeed(Math.round(kmh) + " km/h");
        }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {
            setSpeed("-- km/h");
            if (GpsGuard.ensureOn(MainActivity.this) && resumed) startGps();
        }
    };

    private final Runnable staleCheck = new Runnable() {
        @Override public void run() {
            if (SystemClock.elapsedRealtime() - lastFixAt > 8000) setSpeed("-- km/h");
            if (resumed) ui.postDelayed(this, 4000);
        }
    };

    private boolean hasLocation() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** The location question was asked since this screen was built. */
    private boolean askedLocation;

    private void startGps() {
        GpsGuard.ensureOn(this);
        if (!hasLocation()) {
            // Once only: after "Deny" the set-up list offers it. Never over the Gearware page: afterGearware() asks then.
            if (Build.VERSION.SDK_INT >= 23 && !askedLocation && !Gearware.showing()) {
                askedLocation = true;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
            }
            return;
        }
        try {
            lm.removeUpdates(gps);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gps);
            if (lastLoc == null) lastLoc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (lastLoc == null) lastLoc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            if (lastLoc != null) Theme.setLocation(lastLoc.getLatitude(), lastLoc.getLongitude());
        } catch (Exception ignored) {}
        ui.removeCallbacks(staleCheck);
        ui.postDelayed(staleCheck, 4000);
    }

    private void stopGps() {
        try { lm.removeUpdates(gps); } catch (Exception ignored) {}
        ui.removeCallbacks(staleCheck);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (p.length == 0) return;        // not an answer: Android says this at once when another question is still open
        if (resumed) startGps();
        if (setup != null) setup.refresh();
        Welcome.prepareFolders(this);
    }

    // ------------------------------------------------------------ set-up and your own start video

    SetupScreen setup;
    private final Runnable setupCheck = new Runnable() {
        @Override public void run() {
            if (resumed && setup != null && !Welcome.showing() && !Gearware.showing() && !CarPick.showing()
                    && (updates == null || !updates.showing())) setup.maybeShow();
        }
    };

    private static final int PICK_VIDEO = 4711;

    /** Pick a video from anywhere (pen drive, phone, Downloads): it is copied into the Startup Video folder. */
    /** The Start Screen page: your car (badge or video) or a video of your own, and a preview. */
    void showStartScreen() { CarPick.showSettings(this); }

    /** Plays the car-start screen now, as when the car starts. */
    void previewStart() {
        if (Welcome.showing()) return;
        lastWelcome = 0;
        Welcome.force = true;
        showWelcome(true, 7000);
    }

    void chooseStartVideo() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(Intent.createChooser(i, "Start video"), PICK_VIDEO); }
        catch (Exception e) {
            Toast.makeText(this, "Copy a video into the folder GlassHome/Startup Video with a file manager", Toast.LENGTH_LONG).show();
        }
    }

    /** Back to the built-in start screen: your videos move to Startup Video/old (nothing is deleted). */
    void resetStartVideo() {
        File old = new File(Welcome.introDir(), "old");
        old.mkdirs();
        File[] fs = Welcome.introDir().listFiles();
        if (fs != null) for (File f : fs) if (f.isFile() && Welcome.isVideo(f)) f.renameTo(new File(old, f.getName()));
        if (Welcome.videoFile().exists()) Welcome.videoFile().renameTo(new File(old, "startup.mp4"));
        Toast.makeText(this, "Built-in start screen", Toast.LENGTH_SHORT).show();
        if (appearance != null) appearance.refresh();
        CarPick.refresh();
    }

    @Override protected void onActivityResult(int req, int res, final Intent data) {
        super.onActivityResult(req, res, data);
        if (updates != null && updates.result(req)) return;
        if (req == ThemeMode.REQUEST_HOME_ROLE) { ThemeMode.onHomeRoleAnswer(this, res); return; }
        if (appWidgets != null && appWidgets.onResult(req, res, data)) return;
        if (req != PICK_VIDEO || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        Toast.makeText(this, "Copying the video\u2026", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() { @Override public void run() {
            boolean ok = false;
            try {
                File dir = Welcome.introDir();
                dir.mkdirs();
                String type = getContentResolver().getType(uri);
                String ext = type != null && type.contains("matroska") ? ".mkv" : type != null && type.contains("3gpp") ? ".3gp"
                        : type != null && type.contains("webm") ? ".webm" : type != null && type.contains("quicktime") ? ".mov" : ".mp4";
                File tmp = new File(dir, ".copying");
                try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                     java.io.OutputStream out = new java.io.FileOutputStream(tmp)) {
                    byte[] buf = new byte[256 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                File dst = new File(dir, "My start video " + new java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.US).format(new java.util.Date()) + ext);
                ok = tmp.renameTo(dst);
                if (ok) dst.setLastModified(System.currentTimeMillis());
            } catch (Throwable t) {
                android.util.Log.w("GlassHome", "start video: " + t);
            }
            final boolean done = ok;
            ui.post(new Runnable() { @Override public void run() {
                Toast.makeText(MainActivity.this, done ? "Start video set - it plays when the car starts" : "Couldn't copy that video", Toast.LENGTH_LONG).show();
                if (done) { Welcome.force = true; showWelcome(true, 7000); }
                if (appearance != null) appearance.refresh();
                CarPick.refresh();
            } });
        } }).start();
    }

    // ------------------------------------------------------------ weather (Open-Meteo, no key)

    private final Runnable weatherLoop = new Runnable() {
        @Override public void run() {
            fetchWeather();
            ui.postDelayed(this, 15 * 60 * 1000);
        }
    };

    /** Where and when the weather was last asked for (a new place gets new weather). */
    private double wxLat, wxLon;
    private long wxAt;

    /** When weather last arrived (0 = not since the start), how often it failed since, and whether it is being asked for. */
    private long wxOkAt;
    private int wxFails;
    private boolean wxBusy, wxAgain;
    /** Without a GPS position yet: the place of the saved weather, else a default. */
    private double homeLat = 28.73, homeLon = 77.78;
    private static final long[] WX_WAITS = {2_000, 4_000, 8_000, 15_000, 30_000, 60_000};

    private final Runnable wxRetry = new Runnable() { @Override public void run() { fetchWeather(); } };

    private boolean online() {
        try {
            android.net.NetworkInfo n = ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
            return n != null && n.isConnected();
        } catch (Exception e) { return true; }
    }

    /**
     * Asks for the weather, one request at a time. No internet: tickReceiver asks again the moment it is there. A new
     * hotspot link often needs a few seconds before it really works, so a failure is tried again soon, then less often.
     */
    private void fetchWeather() {
        if (wxBusy) { wxAgain = true; return; }
        ui.removeCallbacks(wxRetry);
        if (!online()) { ui.postDelayed(wxRetry, 60_000); return; }
        final boolean real = lastLoc != null;
        final double lat = real ? lastLoc.getLatitude() : homeLat, lon = real ? lastLoc.getLongitude() : homeLon;
        if (real) weatherFromGps = true;
        wxLat = lat; wxLon = lon; wxAt = SystemClock.elapsedRealtime();
        wxBusy = true;
        wxAgain = false;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean got = false;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(String.format(Locale.US,
                            "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&current=temperature_2m,weather_code,is_day,precipitation,rain,showers,snowfall,cape,lightning_potential,cloud_cover,wind_speed_10m",
                            lat, lon)).openConnection();
                    c.setConnectTimeout(6000);
                    c.setReadTimeout(8000);
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                    JSONObject cur = new JSONObject(sb.toString()).getJSONObject("current");
                    final int t = (int) Math.round(cur.getDouble("temperature_2m")), code = cur.getInt("weather_code");
                    final boolean isDay = cur.optInt("is_day", 1) == 1;
                    final WeatherNow.Sample sample = new WeatherNow.Sample(code, isDay);
                    float perHour = 3600f / Math.max(60, cur.optInt("interval", 3600));   // amounts are sums over this many seconds
                    sample.precip = wxRate(cur, "precipitation", perHour); sample.rain = wxRate(cur, "rain", perHour);
                    sample.showers = wxRate(cur, "showers", perHour); sample.snow = wxRate(cur, "snowfall", perHour);
                    sample.cloud = wxF(cur, "cloud_cover"); sample.wind = wxF(cur, "wind_speed_10m");
                    sample.cape = wxF(cur, "cape"); sample.lightning = wxF(cur, "lightning_potential");
                    got = true;
                    ui.post(new Runnable() { @Override public void run() { weatherDone(true); showWeather(t, code, isDay, null, sample); } });
                    // the place's name can take seconds: the weather doesn't wait for it
                    String place = null;
                    if (real && Geocoder.isPresent()) try {
                        List<Address> a = new Geocoder(MainActivity.this, EN).getFromLocation(lat, lon, 1);
                        if (a != null && !a.isEmpty()) place = a.get(0).getLocality();
                    } catch (Exception ignored) {}
                    final String fp = place;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (fp != null) showWeather(t, code, isDay, fp, sample);
                            if (real && !testWx) saveWeather(t, code, isDay, lat, lon, String.valueOf(placeTv.getText()), sample);
                        }
                    });
                } catch (Exception e) {
                    android.util.Log.w("GlassHome", "weather: " + e);
                    if (!got) ui.post(new Runnable() { @Override public void run() { weatherDone(false); } });
                }
            }
        }).start();
    }

    private void weatherDone(boolean ok) {
        wxBusy = false;
        if (isDestroyed()) return;
        if (ok) { wxOkAt = SystemClock.elapsedRealtime(); wxFails = 0; }
        else {
            ui.postDelayed(wxRetry, WX_WAITS[Math.min(wxFails++, WX_WAITS.length - 1)]);
            if (liveWall && !testWx) { updateRain(); wallFilter(true); }      // too long without news: the wallpaper, not an old sky
        }
        if (wxAgain) { wxAgain = false; if (ok) fetchWeather(); }
    }

    private static float wxF(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return WeatherNow.MISSING;
        double d = o.optDouble(key, Double.NaN);
        return Double.isNaN(d) ? WeatherNow.MISSING : (float) d;
    }

    private static float wxRate(JSONObject o, String key, float perHour) {
        float v = wxF(o, key);
        return v == WeatherNow.MISSING ? v : v * perHour;
    }

    /** A small, quiet cross-fade whenever a weather text changes. */
    private void setWxText(TextView v, String s) {
        if (v == null || s == null) return;
        if (s.contentEquals(v.getText())) return;
        v.animate().cancel();
        v.setText(s);
        v.setAlpha(0.35f);
        v.setTranslationY(Ui.dp(2));
        v.animate().alpha(1f).translationY(0f).setDuration(220).start();
    }

    /**
     * Preview mode for checking the effects (never in the shared build, never saved):
     * am start ... --ei wx <code> [--ez night true] [--ef mm <rain mm/h>] [--ef cm <snow cm/h>] [--ei cloud <percent>] [--ei fx 0|1]; wx -1 = real weather.
     */
    private void testWeather(Intent i) {
        if (weatherLayer == null) return;
        int code = i.getIntExtra("wx", -1);
        testWx = code >= 0;
        StandBy.testFx = i.getIntExtra("fx", -1);             // 0 / 1: Weather Effects off / on for every face, not saved
        WeatherNow.Sample s = null;
        if (testWx) {
            s = new WeatherNow.Sample(code, !i.getBooleanExtra("night", false));
            s.rain = i.getFloatExtra("mm", WeatherNow.MISSING);
            s.snow = i.getFloatExtra("cm", WeatherNow.MISSING);
            s.cloud = i.getIntExtra("cloud", (int) WeatherNow.MISSING);
            s.wind = i.getIntExtra("wind", (int) WeatherNow.MISSING);
        }
        showCondition(WeatherNow.preview(s));
        if (!testWx) fetchWeather();
    }

    /** An effect was only being looked at: the real weather is back on every screen. */
    private void realWeather() {
        showCondition(WeatherNow.current());
        Toast.makeText(this, "Real weather", Toast.LENGTH_SHORT).show();
    }

    /** The home screen's weather icon, words and effects for this weather. */
    private void showCondition(WeatherNow.State st) {
        int g = weatherGlyphFor(st.code, st.day);
        if (weatherGlyph != null) {
            weatherGlyph.color = g == Glyphs.SUN ? 0xFFFFD60A : g == Glyphs.MOON ? 0xFFE5E5EA : 0xFFF2F2F7;
            weatherGlyph.set(g);
            weatherGlyph.setContentDescription(WeatherNow.label(st.code));    // (for a screen reader)
            weatherGlyph.invalidate();
        }
        if (weatherLayer != null) weatherLayer.set(st);
        if (homeTop != null) homeTop.requestLayout();
        if (widgets != null) widgets.refresh(HomeWidgets.WEATHER);
    }

    private void showWeather(int t, int code, boolean isDay, String place, WeatherNow.Sample sample) {
        if (testWx) return;                                  // a test weather stays until wx -1
        setWxText(tempTv, t + "\u00B0C");
        if (place != null && !place.isEmpty()) setWxText(placeTv, place);
        showCondition(WeatherNow.publish(sample != null ? sample : new WeatherNow.Sample(code, isDay)));
    }

    private void saveWeather(int t, int code, boolean isDay, double lat, double lon, String place, WeatherNow.Sample sample) {
        try {
            JSONObject o = new JSONObject().put("t", t).put("code", code)
                    .put("day", isDay).put("lat", lat).put("lon", lon).put("place", place).put("at", System.currentTimeMillis());
            if (sample != null) {
                if (sample.precip > -900f) o.put("precip", sample.precip);
                if (sample.rain > -900f) o.put("rain", sample.rain);
                if (sample.showers > -900f) o.put("showers", sample.showers);
                if (sample.snow > -900f) o.put("snow", sample.snow);
                if (sample.cape > -900f) o.put("cape", sample.cape);
                if (sample.lightning > -900f) o.put("lightning", sample.lightning);
                if (sample.cloud > -900f) o.put("cloud", sample.cloud);
                if (sample.wind > -900f) o.put("wind", sample.wind);
            }
            getSharedPreferences("weather", MODE_PRIVATE).edit().putString("last", o.toString()).apply();
        } catch (org.json.JSONException ignored) {}
    }

    /** At the start: the last weather if it is under 2 hours old, instead of nothing until the internet is there. */
    private void showSavedWeather() {
        try {
            String s = getSharedPreferences("weather", MODE_PRIVATE).getString("last", null);
            if (s == null) return;
            JSONObject o = new JSONObject(s);
            homeLat = o.getDouble("lat"); homeLon = o.getDouble("lon");
            placeTv.setText(o.getString("place"));
            long age = System.currentTimeMillis() - o.getLong("at");
            if (age >= 0 && age < 2 * 3600_000L) {
                int code = o.getInt("code"); boolean day = o.getBoolean("day");
                WeatherNow.Sample sample = new WeatherNow.Sample(code, day);
                sample.precip = wxF(o, "precip"); sample.rain = wxF(o, "rain"); sample.showers = wxF(o, "showers");
                sample.snow = wxF(o, "snow"); sample.cape = wxF(o, "cape"); sample.lightning = wxF(o, "lightning");
                sample.cloud = wxF(o, "cloud"); sample.wind = wxF(o, "wind");
                showWeather(o.getInt("t"), code, day, null, sample);
                WeatherNow.age(age);
            }
        } catch (org.json.JSONException ignored) {}
    }

    /** Open-Meteo weather code -> icon; clear and partly cloudy follow day / night like iOS. */
    static int weatherGlyphFor(int code, boolean isDay) {
        if (code <= 1) return isDay ? Glyphs.SUN : Glyphs.MOON;
        if (code == 2) return isDay ? Glyphs.SUN_CLOUD : Glyphs.MOON_CLOUD;
        if (code == 3) return Glyphs.CLOUD;
        if (code == 45 || code == 48) return Glyphs.FOG;
        if (code >= 95) return Glyphs.STORM;                                   // 95, 96, 99: thunderstorm
        if (code >= 51 && code <= 57) return Glyphs.DRIZZLE;                   // drizzle, freezing drizzle
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return Glyphs.RAIN;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return Glyphs.SNOW;
        return Glyphs.CLOUD;
    }

    // ------------------------------------------------------------ music (any app's media session)

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override public void onActiveSessionsChanged(List<MediaController> list) { if (!gone) pickController(list); }
            };

    /** Every active session is watched, not only the one shown: a background player can start or change song. */
    private static final class SessionWatch {
        final MediaController controller;
        final MediaController.Callback callback;
        SessionWatch(MediaController c, MediaController.Callback cb) { controller = c; callback = cb; }
    }
    private final List<SessionWatch> watches = new ArrayList<>();
    /** Last song title seen per app (also while paused), so changing it is recognised as a source switch. */
    private final java.util.HashMap<String, String> sessionSeenTitle = new java.util.HashMap<>();
    /** Apps just left to come back to Home, in case their media session only appears a moment later (slow app start). */
    private final java.util.HashMap<String, Long> leftAppAt = new java.util.HashMap<>();
    private boolean sessionBaseline;

    private static boolean sameSession(MediaController a, MediaController b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        try {
            MediaSession.Token x = a.getSessionToken(), y = b.getSessionToken();
            return x != null && x.equals(y);
        } catch (Throwable ignored) { return false; }
    }

    private MediaController.Callback callbackFor(final MediaController owner) {
        return new MediaController.Callback() {
            @Override public void onMetadataChanged(MediaMetadata m) {
                if (gone) return;
                noteSessionTitle(owner, m);
                repickSource();
            }
            @Override public void onPlaybackStateChanged(PlaybackState s) {
                if (gone) return;
                noteSessionState(owner, s);
                repickSource();
            }
            @Override public void onSessionDestroyed() {
                ui.post(new Runnable() { @Override public void run() { if (!gone) startMedia(); } });
            }
            @Override public void onQueueChanged(List<MediaSession.QueueItem> q) {
                if (!gone && sameSession(owner, controller)) refreshQueue();
            }
        };
    }

    /** A title change on an app (even while paused) makes that app the source the user last touched. */
    private void noteSessionTitle(MediaController owner, MediaMetadata m) {
        try {
            String pkg = owner.getPackageName();
            if ("com.android.bluetooth".equals(pkg) || "com.android.server.telecom".equals(pkg)) return;
            if (m == null) m = owner.getMetadata();
            String t = trackTitle(m);
            if (t == null) return;
            String prev = sessionSeenTitle.get(pkg);
            sessionSeenTitle.put(pkg, t);
            if (prev != null && !prev.equals(t)) markPlayed(pkg);
        } catch (Throwable ignored) {}
    }

    /** Play / pause changes also move the source's "last active" time, so pausing the newest app keeps it on top. */
    private void noteSessionState(MediaController owner, PlaybackState s) {
        try {
            String pkg = owner.getPackageName();
            if ("com.android.bluetooth".equals(pkg) || "com.android.server.telecom".equals(pkg)) return;
            if (s == null) s = owner.getPlaybackState();
            int st = s == null ? -1 : s.getState();
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) markPlayed(pkg);
            else if (appPlayingSince.containsKey(pkg)) markPlayed(pkg);     // just paused after we saw it playing
        } catch (Throwable ignored) {}
    }

    /** Keeps one callback per active session; reuses the existing watch for the same session token. */
    private void syncWatches(List<MediaController> list) {
        if (list == null) return;
        List<SessionWatch> keep = new ArrayList<>();
        for (MediaController m : list) {
            if (m == null) continue;
            String p = null;
            try { p = m.getPackageName(); } catch (Throwable ignored) {}
            if ("com.android.server.telecom".equals(p)) continue;
            SessionWatch hit = null;
            for (SessionWatch w : watches) if (sameSession(w.controller, m)) { hit = w; break; }
            if (hit == null) {
                MediaController.Callback c = callbackFor(m);
                try { m.registerCallback(c, ui); hit = new SessionWatch(m, c); } catch (Throwable ignored) {}
            }
            if (hit != null && !keep.contains(hit)) keep.add(hit);
        }
        for (SessionWatch w : watches) if (!keep.contains(w)) {
            try { w.controller.unregisterCallback(w.callback); } catch (Throwable ignored) {}
        }
        watches.clear();
        watches.addAll(keep);
    }

    /** The watched controller object for this session, registering it if it was not watched yet. */
    private MediaController watchFor(MediaController m) {
        if (m == null) return null;
        for (SessionWatch w : watches) if (sameSession(w.controller, m)) return w.controller;
        MediaController.Callback c = callbackFor(m);
        try {
            m.registerCallback(c, ui);
            watches.add(new SessionWatch(m, c));
        } catch (Throwable ignored) {}
        return m;
    }

    /** Coming back from a music app: that app was the source the user just left, even if it is paused. */
    private void noteForegroundSource() {
        if (!sessionBaseline || !listenerAllowed || msm == null) return;
        try {
            String[][] fb = Safety.frontAndBefore(this);
            if (fb == null) return;
            // Usually our own resume is already the newest event; if not yet logged, the app we just left is still on top.
            String prev = null;
            if (fb[0] != null && fb[0][0] != null && !getPackageName().equals(fb[0][0])) prev = fb[0][0];
            else if (fb[1] != null) prev = fb[1][0];
            if (prev == null || prev.equals(getPackageName())) return;
            long now = SystemClock.elapsedRealtime();
            leftAppAt.put(prev, now);
            android.util.Log.i("GlassHome", "foreground source: " + prev);
            for (MediaController m : msm.getActiveSessions(new ComponentName(this, MediaListener.class))) {
                if (isBt(m) || "com.android.server.telecom".equals(m.getPackageName())) continue;
                if (prev.equals(m.getPackageName())) { markPlayed(prev); leftAppAt.remove(prev); return; }
            }
        } catch (Throwable ignored) {}
    }

    private void startMedia() {
        stopMedia();
        if (msm == null) { listenerAllowed = false; refreshMusic(); return; }
        ComponentName me = new ComponentName(this, MediaListener.class);
        try {
            List<MediaController> list = msm.getActiveSessions(me);
            msm.addOnActiveSessionsChangedListener(sessions, me);
            listenerAllowed = true;
            pickController(list);
        } catch (SecurityException e) {
            listenerAllowed = false;
            refreshMusic();                                  // Bluetooth songs need no such permission: don't blank them
        }
    }

    private void stopMedia() {
        if (msm != null) try { msm.removeOnActiveSessionsChangedListener(sessions); } catch (Exception ignored) {}
        for (SessionWatch w : watches) {
            try { w.controller.unregisterCallback(w.callback); } catch (Throwable ignored) {}
        }
        watches.clear();
        controller = null;
    }

    private void pickController(List<MediaController> list) {
        if (gone) return;
        MediaController best = null;
        if (list != null) {
            syncWatches(list);
            long now = SystemClock.elapsedRealtime();
            // An app just left to Home whose session appears a moment later is still the source the user chose.
            for (MediaController m : list) {
                String p = null;
                try { p = m.getPackageName(); } catch (Throwable ignored) {}
                if (p == null || "com.android.bluetooth".equals(p) || "com.android.server.telecom".equals(p)) continue;
                String t = trackTitle(m.getMetadata());
                if (t != null && !sessionSeenTitle.containsKey(p)) sessionSeenTitle.put(p, t);
                Long left = leftAppAt.get(p);
                if (left != null) {
                    leftAppAt.remove(p);
                    if (now - left <= 30_000) markPlayed(p);
                }
            }
            if (!sessionBaseline) {
                sessionBaseline = true;
            } else if (leftAppAt.size() > 0) {
                for (java.util.Iterator<java.util.Map.Entry<String, Long>> it = leftAppAt.entrySet().iterator(); it.hasNext();) {
                    java.util.Map.Entry<String, Long> e = it.next();
                    if (e.getValue() == null || now - e.getValue() > 30_000) it.remove();
                }
            }
            MediaController playingApp = null, playingBt = null;
            java.util.HashSet<String> playingNow = new java.util.HashSet<>();
            for (MediaController m : list) {
                PlaybackState s = m.getPlaybackState();
                int st = s == null ? -1 : s.getState();
                if (st != PlaybackState.STATE_PLAYING && st != PlaybackState.STATE_BUFFERING) continue;
                // A phone that stayed "playing" on Bluetooth was hiding YouTube: the song was audible,
                // but the player kept the old Bluetooth title, so the cover and the lyrics never loaded.
                if (isBt(m)) { if (playingBt == null) playingBt = m; }
                else {
                    String pkg = m.getPackageName();
                    if ("com.android.server.telecom".equals(pkg)) continue;
                    playingNow.add(pkg);
                    markPlayed(pkg);
                    String seen = trackTitle(m.getMetadata());
                    String prev = appTrack.get(pkg);
                    boolean fresh = !appPlayingSince.containsKey(pkg);
                    if (seen != null) {
                        appTrack.put(pkg, seen);
                        sessionSeenTitle.put(pkg, seen);
                    }
                    if (fresh || (seen != null && !seen.equals(prev))) appPlayingSince.put(pkg, now);
                    if (preferMusic(m, playingApp)) playingApp = m;
                }
            }
            appPlayingSince.keySet().retainAll(playingNow);
            // Phone on Bluetooth AND an app on the unit: whichever was started last is the one you're listening to.
            boolean btLive = btPlaying && btActiveAt > 0;
            Long sinceBox = playingApp == null ? null : appPlayingSince.get(playingApp.getPackageName());
            long appSince = sinceBox == null ? 0 : sinceBox;
            boolean useBt = btLive && (playingApp == null || btActiveAt > appSince);
            if (useBt) {
                best = playingBt;
                if (best == null) for (MediaController m : list) if (isBt(m)) { best = m; break; }
                useController(best);                               // null is fine: the Bluetooth song is shown from its own info
                refreshMusic();
                return;
            }
            best = playingApp != null ? playingApp : playingBt;
            // The phone is playing right now: an old paused app session must not hide it.
            if (best == null && btPlaying) for (MediaController m : list) if (isBt(m)) { best = m; break; }
            // Nothing playing anywhere: whichever source REALLY played last (Bluetooth or an app), by the time we saw it
            // playing. An app's session can hold a song from hours ago (YouTube Music restores its last one at boot):
            // that is never shown as if you'd just played it.
            MediaController recentApp = null;
            long recentAt = 0;
            if (best == null && !btPlaying) for (MediaController m : list) {
                String p = m.getPackageName();
                if ("com.android.server.telecom".equals(p) || isBt(m)) continue;
                long at = playedAt(p);
                if (at > recentAt) { recentAt = at; recentApp = m; }
            }
            long btAt = btTitle != null && btRelevant() ? playedAt("bt") : 0;
            // Compare real "last active" times only: an old Bluetooth start time must never beat a newer paused app.
            if (best == null && btTitle != null && btRelevant() && (recentApp == null || (btAt > 0 && btAt >= recentAt))) {
                for (MediaController m : list) if (isBt(m)) { best = m; break; }
                useController(best);
                refreshMusic();
                return;
            }
            // nothing playing: the app that played most recently (seen by us within the last 6 hours), else nothing at all
            if (best == null) best = recentApp;
            if (best == null && btTitle != null && btRelevant()) for (MediaController m : list) if (isBt(m)) { best = m; break; }
        }
        useController(best);
        refreshMusic();
    }

    /** All sessions stay watched, so switching source never unregisters the old player's updates. */
    private void useController(MediaController next) {
        controller = watchFor(next);
    }

    /** YouTube Music before YouTube before the other music apps, when two of them are playing at once. */
    private static boolean preferMusic(MediaController next, MediaController current) {
        if (current == null) return true;
        return musicRank(next.getPackageName()) < musicRank(current.getPackageName());
    }

    private static int musicRank(String pkg) {
        for (int i = 0; i < MUSIC_ORDER.length; i++) if (MUSIC_ORDER[i].equals(pkg)) return i;
        return MUSIC_ORDER.length;
    }

    /** YouTube sends the thumbnail as a link, not a bitmap. Album art, then art, then the display icon. */
    private static Uri artUri(MediaMetadata m) {
        if (m == null) return null;
        String[] keys = {MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI};
        for (String k : keys) {
            String v = m.getString(k);
            if (v != null && v.length() > 0) try { return Uri.parse(v); } catch (Exception ignored) {}
        }
        return m.getDescription() == null ? null : m.getDescription().getIconUri();
    }

    /** "Up Next" from the playing app's queue (YouTube Music, Spotify...). Bluetooth phones don't share theirs. */
    private String queueStamp = "";

    private void refreshQueue() { refreshQueue(false); }

    private void refreshQueue(boolean force) {
        if (gone) { queueForce = false; return; }
        List<MediaSession.QueueItem> q = null;
        long active = -1;
        if (controller != null && !isBt(controller)) {
            try { q = controller.getQueue(); } catch (Exception ignored) {}
            PlaybackState s = controller.getPlaybackState();
            if (s != null) active = s.getActiveQueueItemId();
        }
        List<MediaSession.QueueItem> next = new ArrayList<>();
        if (q != null) {
            int start = 0;
            for (int i = 0; i < q.size(); i++) if (q.get(i).getQueueId() == active) { start = i + 1; break; }
            for (int i = start; i < q.size() && next.size() < 30; i++) next.add(q.get(i));
        }
        upcoming = next;
        boolean btSrc = controller == null || isBt(controller);
        String pkg = controller == null ? (btTitle != null && btRelevant() ? "bt" : "") : controller.getPackageName();
        StringBuilder sig = new StringBuilder().append(pkg).append('|').append(active).append(':').append(next.size());
        for (int i = 0; i < next.size() && i < 8; i++) {
            MediaSession.QueueItem it = next.get(i);
            CharSequence t = it.getDescription() == null ? null : it.getDescription().getTitle();
            sig.append('|').append(it.getQueueId()).append(':').append(t);
        }
        String signature = sig.toString();
        if (!force && signature.equals(queueStamp)) return;
        queueStamp = signature;
        fillQueue(queue1, next, 10, 44);
        if (widgets != null) widgets.refresh(HomeWidgets.QUEUE);
        if (queueScroll1 != null) {
            int h = Ui.dp(56) * Math.max(1, Math.min(3, next.size()));
            if (queueScroll1.getLayoutParams().height != h) { queueScroll1.getLayoutParams().height = h; queueScroll1.requestLayout(); }
        }
        if (queue2 != null) {
            fillQueue(queue2, next, 40, 34);
            String src = "";
            if (controller != null) {
                if (btSrc) src = "Bluetooth";
                else try { src = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))); } catch (Exception ignored) {}
            } else if (btTitle != null && btRelevant()) src = "Bluetooth";
            upNextFrom.setText(src.isEmpty() ? "" : "Playing from " + src);
            upNextFrom.setVisibility(upNextFrom.length() == 0 ? View.GONE : View.VISIBLE);
            queueEmpty2.setText(btSrc ? "Bluetooth doesn't share the phone's queue."
                    : "This app hasn't shared what plays next.");
            queueEmpty2.setVisibility(next.isEmpty() ? View.VISIBLE : View.GONE);
        }
        cardNoQueue = next.isEmpty();
        setCardBig(cardNoQueue);
        layMusic(false);
    }

    // ------------------------------------------------------------ home music card: big cover when there's no Up Next

    private LinearLayout cardBody, cardTop, cardText, cardMid;
    private boolean cardBig, cardNoQueue = true;
    private static final int CARD_BIG_MIN = 340;      // dp of card height needed for the big centred cover

    /**
     * No songs coming up (Bluetooth, or the app shares no queue): instead of an empty card, the cover grows to fill
     * it, with the title and artist centred underneath. When Up Next returns -- or Maps guidance needs room above --
     * it glides back to the small cover, keeping the cover, title, artist and controls together.
     */
    private void setCardBig(boolean big) {
        cardNoQueue = big;
        applyCardBig();
    }

    private void applyCardBig() {
        if (cardTop == null || cardBody == null) return;
        boolean room = cardBody.getHeight() >= Ui.dp(CARD_BIG_MIN);
        boolean big = cardNoQueue && room;
        if (cardMid != null) cardMid.setVisibility(!cardNoQueue && room ? View.VISIBLE : View.GONE);
        if (big == cardBig) { if (!big) setArtSize(Ui.dp(104)); return; }
        cardBig = big;
        android.transition.TransitionManager.beginDelayedTransition(cardBody,
                new android.transition.ChangeBounds().setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)));
        cardTop.setOrientation(big ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        cardTop.setGravity(big ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        cardTop.setLayoutParams(big ? lp(-1, 0, 1) : new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ml = big ? new LinearLayout.LayoutParams(-1, -2) : lp(0, -2, 1);
        if (big) ml.topMargin = Ui.dp(10); else ml.leftMargin = Ui.dp(16);
        cardText.setLayoutParams(ml);
        int g = big ? Gravity.CENTER_HORIZONTAL : Gravity.START;
        titleTv.setGravity(g);
        artistTv.setGravity(g);
        titleTv.setMaxLines(big ? 1 : 2);
        if (!big) { setArtSize(Ui.dp(104)); return; }
        cardTop.addOnLayoutChangeListener(fitArt);
        cardTop.requestLayout();
    }

    /** Big mode: the cover takes all the height the card has left above the timeline, as a square. */
    private final View.OnLayoutChangeListener fitArt = new View.OnLayoutChangeListener() {
        @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (!cardBig) { v.removeOnLayoutChangeListener(this); return; }
            int avail = (b - t) - cardText.getMeasuredHeight() - Ui.dp(10);
            int s = Math.min(r - l, avail);
            s = Math.max(Ui.dp(48), Math.min(s, Ui.dp(260)));
            if (artView.getLayoutParams().width != s) {
                final int size = s;
                v.post(new Runnable() { @Override public void run() { if (cardBig) setArtSize(size); } });
            }
        }
    };

    private void setArtSize(int s) {
        ViewGroup.LayoutParams p = artView.getLayoutParams();
        if (p.width == s && p.height == s) return;
        p.width = s;
        p.height = s;
        artView.setLayoutParams(p);
        artView.invalidateOutline();
    }

    /** What each list currently shows, so it is rebuilt only when the songs change (a rebuild stops a scroll mid-way). */
    private final java.util.HashMap<LinearLayout, String> queueSig = new java.util.HashMap<>();
    private final java.util.HashMap<LinearLayout, ImageView[]> queueThumbs = new java.util.HashMap<>();

    private void fillQueue(LinearLayout box, List<MediaSession.QueueItem> items, int max, int thumb) {
        int n = Math.min(items.size(), max);
        StringBuilder sig = new StringBuilder();
        for (int i = 0; i < n; i++) {
            MediaSession.QueueItem it = items.get(i);
            android.media.MediaDescription dd = it == null ? null : it.getDescription();
            CharSequence t = dd == null ? null : dd.getTitle();
            sig.append(it == null ? 0 : it.getQueueId()).append('|').append(t).append(';');
        }
        ImageView[] thumbs = queueThumbs.get(box);
        if (sig.toString().equals(queueSig.get(box)) && thumbs != null) {
            // same songs: only put in the covers that have arrived since
            for (int i = 0; i < n && i < thumbs.length; i++) {
                MediaSession.QueueItem it = items.get(i);
                Bitmap qa = queueArt(it == null ? null : it.getDescription(), i);
                if (qa != null && thumbs[i].getTag() != qa) { thumbs[i].setImageBitmap(qa); thumbs[i].setTag(qa); }
            }
            return;
        }
        queueSig.put(box, sig.toString());
        thumbs = new ImageView[n];
        queueThumbs.put(box, thumbs);
        box.removeAllViews();
        for (int i = 0; i < items.size() && i < max; i++) {
            final MediaSession.QueueItem it = items.get(i);
            if (it == null) continue;
            android.media.MediaDescription d = it.getDescription();
            String t = d == null || d.getTitle() == null ? "" : d.getTitle().toString();
            String sub = d == null || d.getSubtitle() == null ? "" : d.getSubtitle().toString();
            boolean big = box == queue2;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(big ? 3 : 6), 0, Ui.dp(big ? 3 : 6));
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline o) { o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dp(8)); }
            });
            iv.setClipToOutline(true);
            Bitmap qa = queueArt(d, i);
            int pic = big ? Ui.dp(34) : Ui.dp(thumb);
            iv.setImageBitmap(qa != null ? qa : MusicUi.art(t, pic));
            iv.setTag(qa);
            thumbs[i] = iv;
            row.addView(iv, new LinearLayout.LayoutParams(pic, pic));
            LinearLayout tx = new LinearLayout(this);
            tx.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tl = lp(0, -2, 1);
            tl.leftMargin = Ui.dp(12);
            row.addView(tx, tl);
            TextView a = Ui.text(this, big ? 15 : 16, WHITE, Ui.SEMI);
            a.setText(MusicUi.clean(t)[0]);
            a.setSingleLine(true);
            a.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tx.addView(a);
            TextView b = Ui.text(this, big ? 12 : 13, Ui.DIM, Ui.REG);
            b.setText(sub);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tx.addView(b);
            if (big && sub.isEmpty()) b.setVisibility(View.GONE);
            row.setClickable(true);
            Ui.pressable(row);
            if (box == queue2 && i > 0) {
                View line = new View(this);
                line.setBackgroundColor(0x1FFFFFFF);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, 1);
                ll.leftMargin = Ui.dp(34 + 12);
                line.setTag("div");                      // left out when the list shows two columns
                box.addView(line, ll);
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (controller != null) controller.getTransportControls().skipToQueueItem(it.getQueueId());
                }
            });
            box.addView(row);
        }
    }

    /** Up Next for the home widget: how many songs there are, after putting them into box. */
    int showUpNext(LinearLayout box) {
        fillQueue(box, upcoming, 30, 44);
        return upcoming.size();
    }

    private static String trackTitle(MediaMetadata m) {
        if (m == null) return null;
        String t = str(m, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if ((t == null || t.trim().isEmpty()) && m.getDescription() != null && m.getDescription().getTitle() != null)
            t = m.getDescription().getTitle().toString();
        return t == null || t.trim().isEmpty() ? null : t.trim();
    }

    private boolean queueForce;

    private void refreshMusic() {
        if (gone) return;
        refreshQueue(queueForce);
        queueForce = false;
        if (controller != null && isBt(controller)) {
            MediaMetadata bm = null;
            PlaybackState bs = null;
            try { bm = controller.getMetadata(); bs = controller.getPlaybackState(); } catch (Throwable ignored) {}
            boolean live = bs == null || bs.getState() == PlaybackState.STATE_PLAYING || bs.getState() == PlaybackState.STATE_BUFFERING;
            String sessionTitle = trackTitle(bm);
            if (!validBtTitle(sessionTitle)) sessionTitle = null;
            // A phone's Bluetooth session often keeps an old title (or "Bluetooth audio disconnected"). Only take
            // its name when the real broadcast has not named the song (or we are showing a remembered guess).
            if (sessionTitle != null && live && !sessionTitle.equals(lastSessionTitle)) {
                lastSessionTitle = sessionTitle;
                if (!sessionTitle.equals(btTitle) && (btTitle == null || btGuess)) {
                    String ar = str(bm, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
                    newBtSong(sessionTitle, ar == null ? "" : ar.trim(), btAudioState != 11);
                }
            }
            boolean same = sessionTitle != null && sessionTitle.equals(btTitle);
            Bitmap sessionArt = bm == null ? null : bm.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (sessionArt == null && bm != null) sessionArt = bm.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (same && sessionArt != null && (btArt == null || btArt.getGenerationId() != sessionArt.getGenerationId())) {
                btArt = sessionArt;
                ArtCache.put(btArtKey(), sessionArt);
            }
        }
        if (controller == null || isBt(controller)) {
            nowArtUri = null;
            if (btTitle != null && btRelevant()) {
                PlaybackState s = null;
                try { if (controller != null) s = controller.getPlaybackState(); } catch (Throwable ignored) {}
                boolean playing = btPlaying || (btAudioState != 11 && s != null
                        && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING));
                showMusic(btTitle, btArtist, btArt, playing, "Bluetooth");
            } else showMusic(null, null, null, false);
            return;
        }
        MediaMetadata m = controller.getMetadata();
        PlaybackState s = controller.getPlaybackState();
        String title = null, artist = null;
        Bitmap art = null;
        if (m != null) {
            title = str(m, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            artist = str(m, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            android.media.MediaDescription md = m.getDescription();
            if ((title == null || title.trim().isEmpty()) && md != null && md.getTitle() != null) title = md.getTitle().toString();
            if ((artist == null || artist.trim().isEmpty()) && md != null && md.getSubtitle() != null) artist = md.getSubtitle().toString();
            art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (art == null && md != null) art = md.getIconBitmap();
        }
        nowArtUri = artUri(m);
        int st = s == null ? -1 : s.getState();
        showMusic(title, artist, art, st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING);
    }

    private static String str(MediaMetadata m, String... keys) {
        for (String k : keys) { CharSequence v = m.getText(k); if (v != null && v.length() > 0) return v.toString(); }
        return null;
    }

    private void showMusic(String title, String artist, Bitmap art, boolean playing) {
        showMusic(title, artist, art, playing, null);
    }

    /** The song on screen (title + player), who it's by and the cover found for it: kept while that song plays. */
    private String stickSong, stickSub, stickUri, shownStamp;
    private Bitmap stickArt;
    /** Lyrics already found for this title: a later, poorer update about the same song must not throw them away. */
    private String lyricsFoundFor, lyricsScriptKey;
    private static final long COVER_WAIT = 4000;
    private long coverWaitAt = -COVER_WAIT;
    private Bitmap lastShown;
    /** The song key lastShown belongs to: a new song must never show the previous song's cover while waiting. */
    private String shownSong;
    private final Runnable coverWaitOver = new Runnable() { @Override public void run() { refreshMusic(); } };

    private void showMusic(String title, String artist, Bitmap art, boolean playing, String forcedSource) {
        String main, sub, song = null;
        final boolean appArt = art != null || nowArtUri != null;       // the player gave a picture (Bluetooth never does)
        if (title == null) {
            boolean nameless = btPlaying && (controller == null || isBt(controller));      // the phone plays, but hasn't said what
            main = nameless ? BT_NAMELESS : "Not playing";
            sub = nameless ? "Waiting for the song name from your phone" : listenerAllowed ? "Pick a song on your phone or open a music app" : "Tap to allow music info";
            playing = nameless;
        } else {
            String[] cl = MusicUi.clean(title);
            main = cl[0];
            // YouTube fills "artist" with its channel (YRF, T-Series) a few seconds in. That is not a singer:
            // keep the names from the title, so the cover search and the lyrics stay on the song.
            boolean label = artist != null && Lyrics.isLabel(artist);
            sub = artist != null && !artist.isEmpty() && !(label && cl[1] != null) ? artist : (cl[1] != null ? cl[1] : (artist == null ? "" : artist));
            song = title + "|" + (forcedSource != null ? forcedSource : controller == null ? "" : controller.getPackageName());
            String uri = nowArtUri == null ? "" : nowArtUri.toString();
            if (!song.equals(stickSong)) {
                int oldGen = stickArt == null ? 0 : stickArt.getGenerationId();
                stickSong = song;
                coverWaitAt = SystemClock.elapsedRealtime();
                stickSub = sub;
                stickArt = null;
                stickUri = null;
                // Some apps change the title but keep handing over the previous song's bitmap.
                if (art != null && oldGen != 0 && art.getGenerationId() == oldGen) art = null;
            } else if (stickSub == null || stickSub.isEmpty() || (Lyrics.isLabel(stickSub) && !sub.isEmpty() && !Lyrics.isLabel(sub)))
                stickSub = sub;                                                     // first real name for this song: take it
            else sub = stickSub;                                                    // same song: never switch who it's by
            if (art == null && stickArt != null && uri.equals(stickUri)) art = stickArt;
            if (art == null) {
                Bitmap cached = ArtCache.get(this, ArtCache.key(main, sub));
                if (cached != null) art = cached;
                else if (controller != null && !isBt(controller)) ArtCache.want(this, ArtCache.key(main, sub), nowArtUri, main, sub, artReady);
            }
            if (art != null) { stickArt = art; stickUri = uri; }
        }
        String srcKey = forcedSource != null ? forcedSource : (controller == null ? "" : controller.getPackageName());
        int artGen = art == null ? 0 : art.getGenerationId();
        // A new song's cover comes a moment after its name (Spotify: up to a second or two). Until then the page stays as it
        // was, instead of flashing a stand-in picture first. No cover after that: the one stand-in.
        long waited = SystemClock.elapsedRealtime() - coverWaitAt;
        final boolean waiting = title != null && art == null && waited < COVER_WAIT;   // cover may still arrive in a moment
        final boolean wait = waiting && lastShown != null && song != null && song.equals(shownSong);   // same song only: never old song's cover
        ui.removeCallbacks(coverWaitOver);
        if (waiting) ui.postDelayed(coverWaitOver, COVER_WAIT - waited + 50);
        String stamp = main + "\n" + sub + "\n" + playing + "\n" + srcKey + "\n" + artGen + "\n" + (title == null) + wait + waiting;
        if (stamp.equals(shownStamp)) return;
        shownStamp = stamp;
        titleTv.setText(main);
        artistTv.setText(sub);
        // one cover for every view (they all scale it): it used to be drawn again at 5 sizes on each update
        final Bitmap shown = art != null ? art : wait ? lastShown : placeholder(title, Ui.dp(320), forcedSource);
        final boolean real = wait ? realArt != null : art != null;
        lastShown = title == null ? null : shown;
        shownSong = title == null ? null : song;
        artView.setImageBitmap(shown);
        // a real cover is a full square: it casts a shadow. A placeholder app icon has see-through corners and
        // would show the shadow as a box around it, so it gets none.
        artView.setElevation(real ? Ui.dp(10) : 0);
        // (on the music page the cover has no shadow: its row cut it off square, which looked like a dark box behind the round corners)
        if (waiting) {
            // the home screen's colours wait for the cover too
        } else if (playing && title != null) {
            Bitmap big = shown;
            themeFrom(big, title + "|" + (art != null ? art.getGenerationId() : 0));
        } else {
            themeFrom(null, "");
        }
        playGlyph.set(playing ? Glyphs.PAUSE : Glyphs.PLAY);
        nowArt = title == null ? null : shown;
        ccTitle = title == null ? null : main;
        ccArtist = title == null ? null : sub;
        ccPlaying = playing;
        String ccSrc = forcedSource;
        if (ccSrc == null && controller != null) {
            String pk = controller.getPackageName();
            if ("com.android.bluetooth".equals(pk)) ccSrc = "Bluetooth";
            else try { ccSrc = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pk, 0))); } catch (Exception ignored) {}
        }
        if (ccSrc == null && btTitle != null) ccSrc = "Bluetooth";
        ccSource = title == null ? null : ccSrc;
        if (cc != null) cc.music();
        if (widgets != null) widgets.refresh(HomeWidgets.MINI, HomeWidgets.COVER, HomeWidgets.PLAYER, HomeWidgets.LYRICS);
        if (navScreen != null) navScreen.music(title == null ? null : main, sub, shown, playing);
        if (floatPanel != null) floatPanel.update(title == null ? null : main, sub, shown, playing);
        if (title == null) progress.set(0);
        if (titleTv2 != null) {
            titleTv2.setText(main);
            boolean ask = title == null && playing;            // the phone plays, no name yet
            artistTv2.setText(ask ? "Tap here to get the song name" : sub);
            for (TextView x : new TextView[]{titleTv2, artistTv2}) { x.setOnClickListener(ask ? askPhoneAgain : null); x.setClickable(ask); }
            if (musicBg != null && !wait) { musicBg.mesh.setArt(title == null ? null : art != null ? art : nowArt); musicBg.invalidateSelf(); }
            artView2.setImageBitmap(shown);
            if (artView3 != null) artView3.setImageBitmap(shown);
            if (title != null) loadLyrics(title, sub); else {
                if (lyricsKey != null) Lyrics.cancel(lyricsKey);
                lyricsKey = null; lyricsFoundFor = null; lyricsScriptKey = null;
                lyTitle = null; lyArtist = null;
                stickSong = null; stickSub = null; stickArt = null; stickUri = null;
                sungLines = null;
                if (lyricsView != null) lyricsView.setMessage("Lyrics will appear here when a song plays");
                lyricsPending = false;
            }
            if (!wait) {
                realArt = title == null ? null : art;
                realArtCatalogue = controller == null || isBt(controller) || !appArt;
            }
            layMusic(false);
            playBtn2.set(playing);
            eq2.set(playing);
            String src = forcedSource == null ? "" : forcedSource;
            if (forcedSource == null && controller != null) {
                String p = controller.getPackageName();
                if ("com.android.bluetooth".equals(p)) src = "Bluetooth";
                else try { src = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(p, 0))); } catch (Exception ignored) {}
            }
            sourceTv2.setText(title == null ? "Now Playing" : (src.isEmpty() ? "Now Playing" : src));
            if (title == null) { progress2.set(0); progress2.setEnabled(false); elapsed2.setText(NO_POS); total2.setText(NO_LENGTH); }
        }
    }

    /**
     * Where the song is right now, read straight from the player each time (its own position, the moment it
     * reported it and its speed), so lyrics follow buffering, pauses and seeks instead of a clock of our own.
     * Bluetooth sends no position: then it's counted here from play / pause.
     */
    private long livePosition() {
        boolean btSource = controller != null ? isBt(controller) : (btTitle != null || btPlaying);
        if (btSource) {
            long p = btPosMs + (btPlaying ? SystemClock.elapsedRealtime() - btPosAt : 0);
            return btDur > 0 ? Math.max(0, Math.min(p, btDur)) : Math.max(0, p);
        }
        if (controller != null) {
            try {
                PlaybackState s = controller.getPlaybackState();
                if (s != null && s.getPosition() >= 0) {
                    long p = s.getPosition();
                    if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0)
                        p += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                    return nowDur > 0 ? Math.max(0, Math.min(p, nowDur)) : Math.max(0, p);
                }
            } catch (Throwable ignored) {}
        }
        long p = nowPos + (nowRunning ? SystemClock.elapsedRealtime() - nowPosAt : 0);
        return nowDur > 0 ? Math.min(p, nowDur) : p;
    }

    private final Runnable progressLoop = new Runnable() {
        @Override public void run() {
            if (gone) return;
            long dur = 0, pos = 0;
            btCatchUp(false);
            if (btTitle == null && stashTitle != null && audio != null && (controller == null || isBt(controller))
                    && btAudioState != 11 && !unitAppPlaying() && audio.isMusicActive()
                    && (bt.streaming() || onlyPhoneSounds())) {          // the phone plays again, unannounced: its last song is back
                setBtPlaying(true);
                repickSource();
            }
            boolean btSource = controller != null ? isBt(controller) : (btTitle != null || btPlaying);
            if (btSource && audio != null) {
                // Bluetooth doesn't always announce play / pause: use the A2DP state when we heard it, else whether
                // sound is actually coming out and no app on the unit is the one playing.
                boolean sound = audio.isMusicActive();
                boolean appPlays = unitAppPlaying();
                boolean phoneSound = sound && !appPlays && (bt.streaming() || onlyPhoneSounds());
                if (!appPlays && btAudioState == 10 && !btPlaying) { setBtPlaying(true); repickSource(); }
                else if (btPlaying && (btAudioState == 11 || (!appPlays && !sound))) { setBtPlaying(false); repickSource(); }
                else if (!appPlays && btAudioState == -1 && !btPlaying && phoneSound && !navVoiceWindow()) {
                    setBtPlaying(true);
                    repickSource();
                }
            }
            if (btSource) {
                dur = btTitle != null ? btDur : 0;   // song length from iTunes / Deezer; position counted here (this unit's Bluetooth sends neither)
                pos = btTitle != null ? btPosMs + (btPlaying ? SystemClock.elapsedRealtime() - btPosAt : 0) : 0;
                if (btTitle != null && isBt(controller)) {               // some phones / firmware do send them: then they win
                    MediaMetadata m = controller.getMetadata();
                    PlaybackState s = controller.getPlaybackState();
                    long md = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
                    if (md > 0) dur = md;
                    if (s != null && s.getPosition() >= 0 && s.getLastPositionUpdateTime() > 0) {
                        pos = s.getPosition();
                        if (s.getState() == PlaybackState.STATE_PLAYING)
                            pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                    }
                }
                if (dur > 0 && pos > dur) pos = dur;
            } else if (controller != null) {
                MediaMetadata m = controller.getMetadata();
                PlaybackState s = controller.getPlaybackState();
                dur = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
                if (s != null && s.getPosition() >= 0) {      // length unknown is fine: lyrics still need the position
                    pos = s.getPosition();
                    if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0)
                        pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                }
            }
            boolean show = dur > 0 && pos >= 0;
            boolean clock = !show && btSource && btTitle != null;   // length not known (yet): at least the time played
            nowDur = show ? dur : 0;
            nowPos = Math.max(0, pos);           // lyrics keep moving even when the song's length isn't known
            nowPosAt = SystemClock.elapsedRealtime();
            nowRunning = playGlyph.glyph == Glyphs.PAUSE;
            float fr = show ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
            progress.set(fr);
            elapsed1.setText(show || clock ? MusicUi.time(pos) : "");
            total1.setText(show ? "-" + MusicUi.time(dur - pos) : clock ? "--:--" : "");
            if (progress2 != null) {
                progress2.set(fr);
                elapsed2.setText(show || clock ? MusicUi.time(pos) : NO_POS);
                total2.setText(show ? "-" + MusicUi.time(dur - pos) : NO_LENGTH);
                progress2.setEnabled(show);                 // nothing to jump in without a length
            }
            if (!gone) ui.postDelayed(this, 1000);
        }
    };


    /** Fades the whole background to the playing song's colours, or back to the normal wallpaper (key ""). */
    private final java.util.concurrent.ExecutorService wallWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private String wallWant;

    private void themeFrom(final Bitmap art, final String key) {
        if (wall.getWidth() == 0 || baseWall == null) { pendingArt = art; pendingKey = key; return; }   // not laid out yet
        if (key.equals(wallKey) || key.equals(wallWant)) return;
        wallWant = key;
        if (key.isEmpty()) { applyWall(baseWall, art, key); return; }
        final int w = wall.getWidth(), h = wall.getHeight();
        if (wallWorker.isShutdown()) return;
        wallWorker.execute(new Runnable() {                // the picture is made on a worker thread: the screen keeps moving
            @Override public void run() {
                Bitmap t;
                try { t = Ui.artBackground(art, w, h); } catch (Throwable e) { t = null; }
                final Bitmap target = t;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (key.equals(wallWant) && target != null) applyWall(target, art, key);   // still the song on screen
                    }
                });
            }
        });
    }

    private void applyWall(Bitmap target, Bitmap art, String key) {
        wallWant = null;
        if (key.equals(wallKey)) return;
        android.graphics.drawable.Drawable from = wall.getDrawable();
        android.graphics.drawable.Drawable to = new android.graphics.drawable.BitmapDrawable(getResources(), target);
        if (from == null) { wall.setImageDrawable(to); }
        else {
            if (from instanceof android.graphics.drawable.TransitionDrawable)
                from = ((android.graphics.drawable.TransitionDrawable) from).getDrawable(1);
            android.graphics.drawable.TransitionDrawable td = new android.graphics.drawable.TransitionDrawable(
                    new android.graphics.drawable.Drawable[]{from, to});
            td.setCrossFadeEnabled(true);
            wall.setImageDrawable(td);
            td.startTransition(900);
        }
        if (banner != null) banner.wallpaper(target);
        wallKey = key;
        pendingArt = art;
        wallpaperShown();
    }

    /** Cover shown when a song has no artwork: the bundled music-placeholder.png. */
    private String phKey;
    private Bitmap phBmp;

    /** Remembers the last one made: the same song asks for its cover many times a minute. */
    private Bitmap placeholder(String title, int size, String source) {
        String k = size + "|ph";
        if (k.equals(phKey) && phBmp != null && !phBmp.isRecycled()) return phBmp;
        phBmp = Icons.darkNoteTile(size);
        phKey = k;
        return phBmp;
    }

    /** Sends a new volume only when the step actually changes, not on every finger movement. */
    private void setVolume(float f) {
        int step = Math.round(f * twMax);
        if (step != lastVolStep || !twVolume) {
            if (askUnitVolume(step)) {
                lastVolStep = step;
                userVol = step;
                keyVolAt = SystemClock.elapsedRealtime();
                return;
            }
        } else return;
        if (audio == null) return;
        int max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        int s = Math.round(f * max);
        if (s == lastVolStep) return;
        lastVolStep = s;
        userVol = s;
        keyVolAt = SystemClock.elapsedRealtime();
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, s, 0);
    }

    /** Another page's volume slider (the nav player) follows the same unit volume as the Home card and the Dock. */
    void followVolume(MusicUi.VolumeSlider s) {
        if (volume != null) { volume.addFollower(s); s.set(volume.level()); }
    }

    void navVolume(float f) { setVolume(f); if (volume != null) volume.set(f); }

    void volumeSliderReleased() {
        lastVolStep = -1;
        ui.postDelayed(new Runnable() { @Override public void run() { readVolume(); } }, 250);
    }

    private void readVolume() {
        // A question while our own step is still on its way would only add another late reply to sort out.
        if (!twPending(SystemClock.elapsedRealtime())) tw.requestVolume();
        if (twVolume || audio == null || volume == null) return;
        int max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        volSeen(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC));
        if (max > 0) volume.set(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / (float) max);
        if (max > 0 && floatPanel != null) floatPanel.setVolume(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / (float) max);
    }

    private final Runnable volQuery = new Runnable() { @Override public void run() { readVolume(); } };

    private final BroadcastReceiver volRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i == null) return;
            // Android broadcasts a volume change for every stream: calls, ring, alarm must not drag the music volume.
            int stream = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            if (stream != -1 && stream != android.media.AudioManager.STREAM_MUSIC) return;
            volBroadcastAt = SystemClock.elapsedRealtime();
            ui.removeCallbacks(volQuery);
            ui.postDelayed(volQuery, 120);                 // a burst of changes asks the unit once
            // Another app handled the key: Android's white dialog is already up. Put our card over it at once,
            // instead of waiting for the unit's own callback half a second later.
            if (!resumed && banner != null && !banner.callShowing()) {
                int v = lastTwVol >= 0 ? lastTwVol : Math.max(0, userVol);
                banner.keep();
                banner.volume(v, twMax > 0 ? Math.max(twMax, v) : 40);
                banner.wallpaper(currentWall());
            }
        }
    };

    void media(int which) {
        // nothing chosen yet and a phone is on Bluetooth: Bluetooth comes first
        boolean btSource = isBt(controller)
                || (controller == null && (btTitle != null || btPlaying || (btPhoneConnected() && !unitAppPlaying())));
        if (btSource) {
            if (which == 0) { if (!bt.press(BtMusic.PREV)) tw.btPrev(); }
            else if (which == 2) { if (!bt.press(BtMusic.NEXT)) tw.btNext(); }
            else {
                boolean was = btPlaying;
                if (!was) acquireBtAudio();
                boolean ok = bt.press(was ? BtMusic.PAUSE : BtMusic.PLAY);
                if (!ok) ok = tw.btPlay();
                if (ok) {
                    setBtPlaying(!was);
                    if (btAudioState != -1) btAudioState = was ? 11 : 10;
                    refreshMusic();
                }
            }
            return;
        }
        if (controller == null) { openMusicApp(); return; }
        MediaController.TransportControls t = controller.getTransportControls();
        PlaybackState s = controller.getPlaybackState();
        if (which == 0) t.skipToPrevious();
        else if (which == 2) t.skipToNext();
        else if (s != null && s.getState() == PlaybackState.STATE_PLAYING) t.pause();
        else t.play();
    }


    /** Music apps in the order they're preferred when nothing is playing. A phone on Bluetooth always comes first. */
    static final String[] MUSIC_ORDER = {"com.google.android.apps.youtube.music", "com.google.android.youtube",
            "com.spotify.music", "com.apple.android.music", "com.amazon.mp3", "com.tw.media"};

    /** A phone is connected for music (Bluetooth A2DP sink). */
    private boolean btPhoneConnected() {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            return ba != null && ba.isEnabled() && ba.getProfileConnectionState(11) == 2;
        } catch (Exception e) {
            return false;
        }
    }

    private void openMusicApp() {
        if (!listenerAllowed) {
            try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); return; }
            catch (Exception ignored) {}
        }
        String pkg = controller != null ? controller.getPackageName() : btPhoneConnected() ? "com.tw.bt" : musicPkg;
        if ("com.android.bluetooth".equals(pkg)) pkg = "com.tw.bt";
        if (pkg == null) return;
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
    }

    /** Thin rounded progress bar (Music page matches Screen Saver's 6.5dp track + 8.75dp thumb). It glides, never jumps. */
    static final class ProgressLine extends View {
        interface Seek { void to(float f); }
        Seek seek;
        boolean saverStyle;
        float insetL, insetR;                       // saverStyle: dp left free beside the track
        View zoomView;                              // what grows while dragged (the glass capsule around it); null = the line itself
        private boolean dragging, drawn;
        private float f;
        private final Motion.Ease shown = new Motion.Ease(), grow = new Motion.Ease();
        private final RectF rect = new RectF();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fg = new Paint(Paint.ANTI_ALIAS_FLAG);

        ProgressLine(Context c) { super(c); }

        void set(float v) { if (!dragging && Math.abs(v - f) > 0.001f) { f = v; invalidate(); } }

        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            if (seek == null || (!isEnabled() && !dragging)) return false;
            int act = e.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                Ui.grab(this, zoomView, true, zoomView != null ? 1.06f : saverStyle ? 1.035f : 1.05f);
            }
            float x0 = Ui.dp(insetL), x1 = getWidth() - Ui.dp(insetR);
            float fr = Math.max(0f, Math.min(1f, (e.getX() - x0) / Math.max(1f, x1 - x0)));
            if (act == android.view.MotionEvent.ACTION_DOWN || act == android.view.MotionEvent.ACTION_MOVE) f = fr;
            if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                dragging = false;
                Ui.grab(this, zoomView, false, 1f);
            }
            invalidate();
            if (act == android.view.MotionEvent.ACTION_UP) seek.to(fr);
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            shown.to = Math.max(0f, Math.min(1f, f));
            if (!drawn) { shown.snap(shown.to); drawn = true; }
            grow.to = dragging ? 1f : 0f;
            boolean more = shown.step(dragging ? 38f : 11f);
            more |= grow.step(20f);
            if (more) postInvalidateOnAnimation();
            float l = Ui.dp(insetL), w = getWidth() - l - Ui.dp(insetR), cy, t;
            if (saverStyle) {
                cy = MusicUi.track(rect, l, l + w, getHeight(), Ui.dp(6.5f), Ui.dp(9.5f), grow.v);
                bg.setColor(0x40FFFFFF);
                fg.setColor(Motion.mix(0xF2FFFFFF, 0xFFFFFFFF, grow.v));
            } else {
                float thin = getHeight() - getPaddingTop() - getPaddingBottom();
                cy = MusicUi.track(rect, l, l + w, getHeight(), thin, thin * 1.4f, grow.v);
                bg.setColor(Theme.track());
                fg.setColor(Theme.text());
            }
            t = rect.height();
            c.drawRoundRect(rect, t / 2f, t / 2f, bg);
            float x = l + w * shown.v;
            if (shown.v > 0f) {
                rect.right = Math.max(l + t, x);
                c.drawRoundRect(rect, t / 2f, t / 2f, fg);
            }
            if (saverStyle) MusicUi.thumb(c, fg, x, cy, t);
        }
    }
}
