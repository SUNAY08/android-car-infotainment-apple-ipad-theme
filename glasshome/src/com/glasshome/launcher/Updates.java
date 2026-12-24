package com.glasshome.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;

import java.io.IOException;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;

/** Foreground only. One worker serializes resumed downloads, cleanup and checks across recreations. */
final class Updates {
    private static final long DAY = 86400000L, JITTER = 1800000L;
    private static final int SOURCES = 4713;
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>());
    private final MainActivity a;
    private final Handler ui = new Handler();
    private final UpdateScreen screen;
    private String source;
    private SharedPreferences prefs;
    private int installed;
    private long next, later;
    private int dismissed;
    private boolean started, waiting, returned, online, wanted;
    private volatile boolean destroyed;
    private UpdateTransfer job;
    private Uri ready;

    String version, message = "";
    boolean automatic, checking, checkFailed;
    long checked;
    UpdateInfo offer;
    int progress = -1;
    boolean needsPermission;
    /** GitHub fallback when the Cloudflare mirror is packaged but unreachable. */
    private String fallback;

    Updates(MainActivity activity, AppearanceScreen appearance) {
        a = activity;
        screen = new UpdateScreen(a, this, appearance);
        // MainActivity has already read the build marker for its own test switches.
        final boolean release = a.isRelease();
        WORK.execute(new Runnable() {
            @Override public void run() {
                try {
                    // On a test build this setting may point at a local copy of the update file; a release never looks at it.
                    String test = release ? null : Settings.Global.getString(a.getContentResolver(), "glasshome_update_url");
                    boolean local = UpdateInfo.local(test) || test != null && test.startsWith("https://");
                    if (!local) {
                        // Everyone, the owner's own build too: the published version.
                        // Prefer the Cloudflare mailbox mirror (same origin as counting): many units cannot open GitHub.
                        String origin = Stats.readOrigin(a.getAssets());
                        if (origin != null) {
                            source = origin + "/v1/update.json";
                            fallback = UpdateInfo.LATEST;
                        } else source = UpdateInfo.LATEST;
                    } else source = test;
                    PackageInfo p = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
                    installed = p.versionCode;
                    version = p.versionName;
                    prefs = a.getSharedPreferences(local ? "updates_test" : "updates", 0);
                    if (local && !source.equals(prefs.getString("source", "")))
                        prefs.edit().clear().putString("source", source).commit();
                    automatic = prefs.getBoolean("auto", true);
                    checked = prefs.getLong("checked", 0);
                    next = prefs.getLong("next", 0);
                    dismissed = prefs.getInt("dismissed", 0);
                    later = prefs.getLong("later", 0);
                    UpdateApk.clean(a, installed);
                    try {
                        String offerSource = prefs.getString("offerSource", source);
                        UpdateInfo cached = new UpdateInfo(prefs.getString("offer", ""), offerSource);
                        if (cached.newer(installed, Build.VERSION.SDK_INT)) offer = cached;
                    } catch (Exception ignored) {}
                    ui.post(new Runnable() { @Override public void run() {
                        if (destroyed) return;
                        started = true;
                        schedule();
                        network();
                        refresh();
                        if (wanted) { wanted = false; open(); }
                    } });
                } catch (Exception e) { Log.w("GlassHome", "Updates unavailable"); }
            }
        });
    }

    private final Runnable due = new Runnable() {
        @Override public void run() {
            if (started && automatic && a.uiResumed() && ThemeMode.isActive(a)) check(false);
        }
    };

    /** Resume, connectivity and clock changes are sufficient: no periodic work while offline. */
    void schedule() {
        ui.removeCallbacks(due);
        if (!started || !automatic || !a.uiResumed()) return;
        long delay = next - System.currentTimeMillis();
        if (delay > DAY + JITTER) delay = 0; // clock corrected backwards
        ui.postDelayed(due, Math.max(60000L, delay));
    }

    boolean ready() { return started; }

    /** Asked for before the start-up read is done: the screen opens by itself when it is. */
    void openSoon() { wanted = true; }

    /**
     * The unit has just gone online (car started, Wi-Fi joined, or joined again after a drop).
     * A waiting update asks again even if "Later" was pressed before, and a quick check runs
     * if the last one was more than 30 minutes ago. The page itself still waits until the car is parked.
     */
    void network() {
        if (!started || destroyed) return;
        ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo net = cm == null ? null : cm.getActiveNetworkInfo();
        boolean now = net != null && net.isConnected();
        if (now == online) return;
        online = now;
        if (!now) return;
        if (offer != null && dismissed != 0) {
            dismissed = 0;
            later = 0;
            prefs.edit().putInt("dismissed", 0).putLong("later", 0).apply();
        }
        if (automatic && System.currentTimeMillis() - checked > 30 * 60_000L) next = System.currentTimeMillis();
        schedule();
        refresh();
    }

    void toggle(boolean on) {
        automatic = on;
        prefs.edit().putBoolean("auto", on).apply();
        schedule();
    }

    void check(final boolean manual) {
        if (!started || job != null || checking || !ThemeMode.isActive(a)) return;
        if (!manual && needsPermission) return;
        checking = true;
        needsPermission = false;
        if (manual) message = "Checking…";
        refresh();
        final UpdateTransfer task = job = new UpdateTransfer();
        WORK.execute(new Runnable() {
            @Override public void run() {
                String error = null;
                UpdateInfo result = null;
                long attempt = 0, following = 0;
                try {
                    ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
                    NetworkInfo net = cm == null ? null : cm.getActiveNetworkInfo();
                    if (net == null || !net.isConnected()) error = "No network connection.";
                    else {
                        attempt = System.currentTimeMillis();
                        following = attempt + DAY + new Random().nextInt((int) JITTER + 1);
                        prefs.edit().putLong("checked", attempt).putLong("next", following).commit();
                        String body = null, used = source;
                        Exception lastFail = null;
                        String[] urls = fallback == null ? new String[]{source} : new String[]{source, fallback};
                        for (int i = 0; i < urls.length; i++) {
                            try {
                                body = task.fetch(urls[i], UpdateInfo.local(urls[i]));
                                new UpdateInfo(body, urls[i]);
                                used = urls[i];
                                lastFail = null;
                                break;
                            } catch (Exception e) { lastFail = e; }
                        }
                        if (body == null) throw lastFail != null ? lastFail : new IOException("Could not check for updates.");
                        UpdateInfo info = new UpdateInfo(body, used);
                        if (info.newer(installed, Build.VERSION.SDK_INT)) result = info;
                        prefs.edit().putString("offer", result == null ? "" : body)
                                .putString("offerSource", used).apply();
                    }
                } catch (Exception e) { error = failure(e, "Could not check for updates."); }
                final UpdateInfo found = result;
                final String problem = error;
                final long last = attempt, after = following;
                ui.post(new Runnable() { @Override public void run() {
                    if (destroyed || task != job) return;
                    job = null;
                    checking = false;
                    if (last != 0) { checked = last; next = after; schedule(); }
                    checkFailed = problem != null;
                    if (problem == null) offer = found;
                    if (manual) message = problem != null ? problem : found == null ? "Up to date." : "";
                    refresh();
                } });
            }
        });
    }

    private static String failure(Exception e, String fallback) {
        if (e instanceof SSLException) return "Check the unit's date and time";
        if (e instanceof UpdateTransfer.NoSpace) return "Not enough free storage for this update.";
        if (e instanceof UpdateApk.Invalid) return "APK verification failed. The download was deleted.";
        if (e instanceof UpdateApk.NoLegacyStorage) return UpdateInfo.RELEASES;
        return fallback;
    }

    void postpone() {
        if (offer == null) return;
        dismissed = offer.code;
        later = System.currentTimeMillis() + DAY * (offer.critical ? 1 : 3);
        prefs.edit().putInt("dismissed", dismissed).putLong("later", later).apply();
        refresh();
    }

    boolean remind() {
        return offer != null && (dismissed != offer.code || System.currentTimeMillis() >= later);
    }

    void update() {
        if (!started || offer == null || job != null || !a.updateSafe()) return;
        screen.open();
        if (screen.showing()) prepare();
    }

    private void prepare() {
        final UpdateInfo info = offer;
        final UpdateTransfer task = job = new UpdateTransfer();
        progress = 0;
        message = "";
        needsPermission = false;
        refresh();
        WORK.execute(new Runnable() {
            @Override public void run() {
                try {
                    Uri apk = UpdateApk.prepare(a, info, UpdateInfo.local(source), task, new UpdateTransfer.Progress() {
                        @Override public void percent(final int value) {
                            ui.post(new Runnable() { @Override public void run() {
                                if (job == task && !destroyed) screen.progress(progress = value);
                            } });
                        }
                    });
                    complete(task, apk, null);
                } catch (Exception e) {
                    complete(task, null, failure(e, "Download interrupted. Press Update to retry."));
                }
            }
        });
    }

    private void complete(final UpdateTransfer task, final Uri apk, final String problem) {
        ui.post(new Runnable() { @Override public void run() {
            if (destroyed || task != job) return;
            job = null;
            progress = -1;
            if (problem != null) message = problem;
            else if (screen.showing() && a.updateSafe()) {
                if (allowed()) ready = apk;
                else needsPermission = true;
            }
            refresh();
        } });
    }

    private boolean allowed() {
        try { return Build.VERSION.SDK_INT < 26 || a.getPackageManager().canRequestPackageInstalls(); }
        catch (RuntimeException e) { return false; }
    }

    void settings() {
        if (!needsPermission || !a.updateSafe()) return;
        try {
            waiting = true;
            a.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName())), SOURCES);
        } catch (RuntimeException e) {
            waiting = false;
            message = UpdateInfo.RELEASES;
            refresh();
        }
    }

    boolean result(int request) {
        if (request != SOURCES) return false;
        if (waiting) { waiting = false; returned = true; }
        return true;
    }

    /** Recheck permission, file and driving state after leaving Settings. Never pop over another app. */
    void visibility() {
        if (!started || destroyed) return;
        screen.visibility();
        if (!screen.showing() || !a.hasWindowFocus() || !a.uiResumed()) return;
        if (returned && job == null && a.updateSafe()) {
            returned = false;
            if (allowed()) prepare();
            else {
                message = "Not allowed. Turn on “Allow from this source” to install.";
                refresh();
            }
        }
        if (ready != null && a.updateSafe()) {
            Uri uri = ready;
            ready = null;
            try {
                Intent install = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, UpdateProvider.MIME);
                if (Build.VERSION.SDK_INT >= 24) install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                a.startActivity(install);
                close();
            } catch (RuntimeException e) { message = UpdateInfo.RELEASES; refresh(); }
        }
    }

    private void refresh() {
        if (!started || destroyed) return;
        screen.render();
        visibility();
    }

    /** Test builds: the page itself, without a check behind it. */
    void preview() { screen.open(); if (showing()) screen.render(); }

    void open() {
        if (!started) return;
        message = "";
        screen.open();
        if (showing()) refresh();
    }
    boolean showing() { return screen.showing(); }
    /** The home-screen "Please update" page, not the Updates sheet. */
    boolean prompting() { return screen.prompting(); }

    void close() {
        if (!checking && job != null) { job.canceled = true; job = null; }
        progress = -1;
        needsPermission = waiting = returned = false;
        ready = null;
        screen.close();
        visibility();
    }

    void destroy() {
        destroyed = true;
        if (job != null) job.canceled = true;
        ui.removeCallbacksAndMessages(null);
    }
}
