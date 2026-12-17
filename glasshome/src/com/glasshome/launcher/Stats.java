package com.glasshome.launcher;

import android.Manifest;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Opt-in, foreground-triggered check-ins. Only an explicit delete can send while switched off. */
final class Stats {
    interface Callback { void done(String message); }

    /**
     * Off until 2b: the old single-switch check-in is not allowed under the per-group consent. Nothing here runs,
     * nothing is counted, no install ID is made and no crash is recorded while this is false.
     */
    static final boolean COLLECTING = false;

    private static final long DAY = 86400000L;
    private static final int MAX_COUNT = 1000000;
    private static final String[] FEATURES = {
            "music", "phone", "navigation", "apps", "appearance", "editHome", "screenSaver"
    };
    // Never queue a consent change or a crash write behind a socket timeout.
    private static final ThreadPoolExecutor STATE = worker(), HTTP = worker();
    private static Context app;
    private static SharedPreferences prefs;
    private static String origin;
    private static int crashRevision; // STATE only

    // Guarded by Stats.class. No disk, binder or network operations under this lock.
    private static boolean loaded, on, foreground, deleting;
    private static String id;
    private static int generation;
    private static HttpURLConnection posting;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Runnable due = new Runnable() {
        @Override public void run() {
            synchronized (Stats.class) {
                if (resumed(generation)) schedule();
            }
        }
    };

    private Stats() {}

    private static ThreadPoolExecutor worker() {
        return new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>());
    }

    static synchronized boolean ready() { return loaded; }
    static synchronized boolean configured() { return loaded && origin != null; }
    static synchronized boolean enabled() { return on; }
    static synchronized boolean hasId() { return id != null; }

    /** Initial consent state can arrive just after the first page was drawn. */
    static void whenReady(final Runnable callback) {
        STATE.execute(new Runnable() {
            @Override public void run() { UI.post(callback); }
        });
    }

    static synchronized void init(Context context) {
        if (app != null) return;
        app = context.getApplicationContext();
        STATE.execute(new Runnable() {
            @Override public void run() {
                origin = readOrigin(app.getAssets());
                boolean saved = false;
                String existing = null;
                try {
                    prefs = app.getSharedPreferences("stats", Context.MODE_PRIVATE);
                    saved = prefs.getBoolean("enabled", false);
                    existing = prefs.getString("installId", null);
                } catch (RuntimeException ignored) {
                    saved = false;
                    origin = null;
                }
                synchronized (Stats.class) {
                    if (existing != null && existing.matches(
                            "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))
                        id = existing;
                    loaded = true;
                    if (generation == 0) on = COLLECTING && saved; // a switch change during loading takes precedence
                    else persistSwitch(on);
                    if (on && configured()) schedule();
                }
            }
        });
    }

    /** The mailbox address from the asset, or null when it is missing, a placeholder or a release fixture. */
    static String readOrigin(AssetManager assets) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                assets.open("stats-url.txt"), StandardCharsets.US_ASCII))) {
            String value = in.readLine();
            if (value == null || value.length() > 261 || in.readLine() != null) return null;
            if (value.equals("http://127.0.0.1:8899")) {
                // Only a successful asset listing can establish that this is not a release.
                boolean fixture = false;
                for (String asset : assets.list("")) {
                    if ("release.txt".equals(asset)) return null;
                    if ("stats-url.txt".equals(asset)) fixture = true;
                }
                return fixture ? value : null;
            }
            if (!value.matches("https://(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}")
                    || value.toLowerCase(Locale.US).endsWith(".invalid")) return null;
            return value;
        } catch (Exception ignored) { return null; }
    }

    static synchronized void resume(Context context) {
        init(context);
        foreground = true;
        if (on && configured()) schedule();
    }

    static synchronized void pause() {
        foreground = false;
        UI.removeCallbacks(due);
    }

    static synchronized void setEnabled(boolean enable) {
        if (!COLLECTING || (enable && deleting) || (loaded && on == enable)) return;
        on = enable;
        generation++; // invalidates old work even if switched straight back on
        if (!on) UI.removeCallbacks(due);
        if (!on && posting != null) {
            final HttpURLConnection cancel = posting;
            posting = null;
            new Thread(new Runnable() {
                @Override public void run() { disconnect(cancel); }
            }, "Stats-cancel").start();
        }
        if (!loaded) return;
        persistSwitch(enable);
        if (enable && configured()) schedule();
    }

    private static void persistSwitch(final boolean enable) {
        STATE.execute(new Runnable() {
            @Override public void run() {
                try {
                    SharedPreferences.Editor edit = prefs.edit().putBoolean("enabled", enable);
                    if (!enable) {
                        // Retain the deletion handle and attempt cap, not a backlog of usage.
                        for (String key : FEATURES) edit.remove(key);
                        edit.remove("crash");
                    }
                    edit.commit();
                } catch (RuntimeException ignored) {}
            }
        });
    }

    private static synchronized boolean consented(int token) {
        return token == generation && on && configured();
    }

    private static synchronized boolean resumed(int token) { return foreground && consented(token); }

    static synchronized void count(String name) {
        if (!resumed(generation)) return;
        for (final String key : FEATURES) {
            if (!key.equals(name)) continue;
            final int token = generation;
            STATE.execute(new Runnable() {
                @Override public void run() {
                    try {
                        if (!consented(token) || !ThemeMode.isActive(app)) return;
                        int value = countOf(key);
                        if (value < MAX_COUNT) prefs.edit().putInt(key, value + 1).commit();
                    } catch (RuntimeException ignored) {}
                }
            });
            return;
        }
    }

    private static int countOf(String key) {
        return Math.max(0, Math.min(MAX_COUNT, prefs.getInt(key, 0)));
    }

    private static void schedule() {
        final int token = generation;
        STATE.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (!consented(token) || !ThemeMode.isActive(app)) return;
                    installCrashHandler();
                    if (!hasId()) {
                        String created = UUID.randomUUID().toString();
                        if (!consented(token) || !prefs.edit().putString("installId", created).commit()) return;
                        synchronized (Stats.class) { id = created; }
                    }
                    if (resumed(token)) checkIn(token);
                } catch (Exception ignored) {}
            }
        });
    }

    /** STATE serializes snapshot and reservation; a failed attempt never consumes the snapshot. */
    private static void checkIn(final int token) throws Exception {
        PackageInfo p = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
        if (p.versionName == null || p.versionName.length() > 32 || !p.versionName.matches("[0-9]+(\\.[0-9]+)*"))
            return;
        long last = prefs.getLong("lastAttempt", 0);
        long age = System.currentTimeMillis() - last;
        if (last != 0 && age < DAY && p.versionCode <= prefs.getInt("lastVersion", 0)) {
            nextAttempt(token, DAY - Math.max(0, age));
            return;
        }

        final int[] counts = new int[FEATURES.length];
        JSONObject features = new JSONObject();
        for (int i = 0; i < FEATURES.length; i++) {
            counts[i] = countOf(FEATURES[i]);
            features.put(FEATURES[i], counts[i]);
        }
        final int revision = crashRevision;
        JSONObject crash = readCrash(prefs.getString("crash", null));
        JSONObject json = payload(p).put("features", features);
        if (crash != null) json.put("crash", crash);
        final byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
        if (!resumed(token) || !ThemeMode.isActive(app)) return;
        if (!prefs.edit().putLong("lastAttempt", System.currentTimeMillis())
                .putInt("lastVersion", p.versionCode).commit()) return;
        nextAttempt(token, DAY);
        HTTP.execute(new Runnable() {
            @Override public void run() {
                if (!request(token, body, null)) return;
                STATE.execute(new Runnable() {
                    @Override public void run() {
                        if (!consented(token)) return;
                        try {
                            SharedPreferences.Editor edit = prefs.edit();
                            // Taps and a newer crash during the request belong to the next check-in.
                            for (int i = 0; i < FEATURES.length; i++)
                                edit.putInt(FEATURES[i], Math.max(0, countOf(FEATURES[i]) - counts[i]));
                            if (revision == crashRevision) edit.remove("crash");
                            edit.commit();
                        } catch (RuntimeException ignored) {}
                    }
                });
            }
        });
    }

    /** One foreground deadline for units that stay on continuously. No alarm or background service. */
    private static synchronized void nextAttempt(int token, long delay) {
        if (!resumed(token)) return;
        UI.removeCallbacks(due);
        UI.postDelayed(due, delay);
    }

    static synchronized void delete(final Callback cb) {
        if (!loaded) { reply(cb, "Statistics are still loading."); return; }
        if (deleting) { reply(cb, "Deletion is already in progress."); return; }
        if (!hasId()) { reply(cb, "There is no installation ID to delete."); return; }
        if (!configured()) { reply(cb, "The statistics service is not configured."); return; }
        setEnabled(false);
        deleting = true;
        final String target = id;
        HTTP.execute(new Runnable() {
            @Override public void run() {
                final boolean success = request(0, null, target);
                STATE.execute(new Runnable() {
                    @Override public void run() {
                        boolean removed = false;
                        if (success) {
                            try { removed = prefs.edit().clear().putBoolean("enabled", false).commit(); }
                            catch (RuntimeException ignored) {}
                        }
                        synchronized (Stats.class) {
                            if (removed) id = null;
                            deleting = false;
                        }
                        reply(cb, removed ? "Statistics deleted." : success
                                ? "Statistics deleted, but the local ID could not be removed. Try again."
                                : "Could not delete statistics. Please try again.");
                    }
                });
            }
        });
    }

    private static void reply(final Callback cb, final String message) {
        if (cb == null) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() { cb.done(message); }
        });
    }

    private static boolean request(int token, byte[] body, String deleteId) {
        HttpURLConnection connection = null;
        try {
            boolean post = deleteId == null;
            if (post && (!resumed(token) || !ThemeMode.isActive(app))) return false;
            connection = (HttpURLConnection) new URL(origin + (post ? "/v1/checkin" : "/v1/install")).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            if (post) {
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                synchronized (Stats.class) {
                    if (!resumed(token)) return false;
                    posting = connection;
                }
                try (OutputStream out = connection.getOutputStream()) {
                    // Both connecting and reading theme state can block. Check consent last.
                    if (!ThemeMode.isActive(app) || !resumed(token)) return false;
                    out.write(body);
                }
                if (!consented(token)) return false;
            } else {
                connection.setRequestMethod("DELETE");
                connection.setRequestProperty("X-Install-Id", deleteId);
            }
            int status = connection.getResponseCode();
            return status >= 200 && status < 300;
        } catch (Exception ignored) {
            return false;
        } finally {
            synchronized (Stats.class) {
                if (posting == connection) posting = null;
            }
            if (connection != null) disconnect(connection);
        }
    }

    private static void disconnect(HttpURLConnection connection) {
        try { connection.disconnect(); } catch (RuntimeException ignored) {}
    }

    private static JSONObject payload(PackageInfo version) throws JSONException {
        DisplayMetrics screen = new DisplayMetrics();
        WindowManager windows = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        windows.getDefaultDisplay().getRealMetrics(screen);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        ((ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(memory);
        String[] abis = Build.SUPPORTED_ABIS;
        return new JSONObject().put("installId", id)
                .put("versionCode", version.versionCode).put("versionName", version.versionName)
                .put("sdk", Build.VERSION.SDK_INT).put("manufacturer", hardware(Build.MANUFACTURER))
                .put("model", hardware(Build.MODEL)).put("board", hardware(Build.BOARD))
                .put("abi", hardware(abis == null || abis.length == 0 ? null : abis[0]))
                .put("screenW", screen.widthPixels).put("screenH", screen.heightPixels)
                .put("density", screen.densityDpi).put("ramMb", (int) (memory.totalMem / (1024 * 1024)))
                .put("permissions", permissions()).put("isHome", HomeApp.isOurs(app));
    }

    private static String hardware(String value) {
        if (value == null) return "unknown";
        String clean = value.replaceAll("[^A-Za-z0-9 ._+(),:/-]", "").trim();
        return clean.isEmpty() ? "unknown" : clean.substring(0, Math.min(clean.length(), 80));
    }

    private static boolean granted(String permission) {
        return app.checkPermission(permission, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED;
    }

    private static JSONObject permissions() throws JSONException {
        boolean overlay = false, usage = false, notifications = false, write = false, install = false;
        try {
            overlay = Build.VERSION.SDK_INT >= 23 ? Settings.canDrawOverlays(app)
                    : granted(Manifest.permission.SYSTEM_ALERT_WINDOW);
        } catch (RuntimeException ignored) {}
        try {
            AppOpsManager ops = (AppOpsManager) app.getSystemService(Context.APP_OPS_SERVICE);
            usage = ops != null && ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), app.getPackageName()) == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException ignored) {}
        try { notifications = notificationAccess(); } catch (RuntimeException ignored) {}
        try {
            write = Build.VERSION.SDK_INT >= 23 ? Settings.System.canWrite(app)
                    : granted(Manifest.permission.WRITE_SETTINGS);
        } catch (RuntimeException ignored) {}
        try {
            // Older Android has only a system-wide switch, not a per-app grant.
            install = Build.VERSION.SDK_INT >= 26 && app.getPackageManager().canRequestPackageInstalls();
        } catch (RuntimeException ignored) {}
        return new JSONObject().put("location", granted(Manifest.permission.ACCESS_FINE_LOCATION)
                        || granted(Manifest.permission.ACCESS_COARSE_LOCATION))
                .put("contacts", granted(Manifest.permission.READ_CONTACTS))
                .put("phone", granted(Manifest.permission.CALL_PHONE))
                .put("storage", granted(Manifest.permission.READ_EXTERNAL_STORAGE))
                .put("overlay", overlay).put("usageAccess", usage).put("notificationAccess", notifications)
                .put("writeSettings", write).put("installPackages", install);
    }

    private static boolean notificationAccess() {
        ComponentName ours = new ComponentName(app, MediaListener.class);
        if (Build.VERSION.SDK_INT >= 27) {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationListenerAccessGranted(ours);
        }
        String enabled = Settings.Secure.getString(app.getContentResolver(), "enabled_notification_listeners");
        if (enabled != null) {
            for (String component : enabled.split(":"))
                if (ours.equals(ComponentName.unflattenFromString(component))) return true;
        }
        return false;
    }

    private static boolean handlerInstalled; // STATE only

    private static void installCrashHandler() {
        if (handlerInstalled) return;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        if (previous == null) return;
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable error) {
                try { recordCrash(error); }
                catch (Throwable ignored) {}
                finally { previous.uncaughtException(thread, error); }
            }
        });
        handlerInstalled = true;
    }

    private static void recordCrash(final Throwable error) throws InterruptedException {
        final int token;
        synchronized (Stats.class) {
            token = generation;
            if (!consented(token)) return;
        }
        final CountDownLatch written = new CountDownLatch(1);
        STATE.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (!consented(token) || !ThemeMode.isActive(app)) return;
                    String type = error.getClass().getName();
                    if (type.length() > 256 || !type.matches("[A-Za-z0-9_$.]+")) return;
                    StringBuilder data = new StringBuilder(type);
                    int size = type.length() + 24; // ASCII only; include the JSON envelope and delimiters
                    int count = 0;
                    for (StackTraceElement frame : error.getStackTrace()) {
                        String owner = frame.getClassName(), method = frame.getMethodName();
                        if (!owner.startsWith("com.glasshome.") || !owner.matches("[A-Za-z0-9_$.]+")
                                || !method.matches("[A-Za-z0-9_$.<>]+")) continue;
                        String line = owner + "." + method + ":" + frame.getLineNumber();
                        if (line.length() > 256) continue;
                        size += line.length() + 3;
                        if (size > 4096) break;
                        data.append('\n').append(line);
                        if (++count == 40) break;
                    }
                    if (!consented(token)) return;
                    crashRevision++;
                    prefs.edit().putString("crash", data.toString()).commit();
                } catch (Throwable ignored) {
                    // Never turn a failed crash write into another uncaught exception.
                } finally { written.countDown(); }
            }
        });
        written.await(1, TimeUnit.SECONDS);
    }

    /** Rebuild only the allowed fields, even if the saved value was damaged. */
    private static JSONObject readCrash(String saved) throws JSONException {
        if (saved == null || saved.length() > 4096) return null;
        String[] lines = saved.split("\n");
        if (lines.length == 0 || lines.length > 41 || !lines[0].matches("[A-Za-z0-9_$.]{1,256}")) return null;
        JSONArray frames = new JSONArray();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].length() > 256 || !lines[i].matches("com\\.glasshome\\.[A-Za-z0-9_$.]+\\.[A-Za-z0-9_$.<>]+:-?[0-9]+"))
                return null;
            frames.put(lines[i]);
        }
        return new JSONObject().put("type", lines[0]).put("frames", frames);
    }
}
