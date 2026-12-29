package com.glasshome.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Lets Gearware Auto count how many units use the theme, without knowing which ones.
 *
 * <p>Once a day, while the theme is in front and online, it says "one unit is on today". There is no ID of any kind.
 * The unit itself remembers whether it was already counted today, this week, this month or ever, so the server only
 * has to add one to a few totals. Personal details never go through here: those need a yes first (see {@link Stats}).
 *
 * <p>Can be switched off in Updates. Runs only in the shared build, and only when a server address was packaged.
 */
final class Ping {
    private static final String PREFS = "ping";
    private static final String OFF = "off", DAY = "day", WEEK = "week", MONTH = "month", EVER = "ever", OPENS = "opens",
            VERSION = "version";
    /** The car has just started: the home screen, Wi-Fi and the music come first. */
    private static final long FIRST_MS = 90_000, RETRY_MS = 10 * 60_000, AGAIN_MS = 6 * 3600_000;
    /** Coming back from another app within this time is the same visit. */
    private static final long VISIT_MS = 10 * 60_000;
    private static final int MAX_OPENS = 200;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORK =
            new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>());
    private static Context app;              // main thread only, like the next two
    private static boolean front;
    private static long leftAt = -VISIT_MS;

    private static final Runnable due = new Runnable() {
        @Override public void run() {
            if (!front) return;
            WORK.execute(new Runnable() {
                @Override public void run() {
                    final long next = attempt();
                    UI.post(new Runnable() {
                        @Override public void run() { if (front) later(next); }
                    });
                }
            });
        }
    };

    private Ping() {}

    static void resume(Context c) {
        app = c.getApplicationContext();
        front = true;
        if (SystemClock.elapsedRealtime() - leftAt >= VISIT_MS) {
            WORK.execute(new Runnable() {
                @Override public void run() {
                    SharedPreferences p = prefs();
                    if (!p.getBoolean(OFF, false)) p.edit().putInt(OPENS, Math.min(MAX_OPENS, p.getInt(OPENS, 0) + 1)).apply();
                }
            });
        }
        later(FIRST_MS);
    }

    static void pause() {
        front = false;
        leftAt = SystemClock.elapsedRealtime();
        UI.removeCallbacks(due);
    }

    static boolean enabled(Context c) {
        return !c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OFF, false);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(OFF, !on).remove(OPENS).apply();
    }

    private static void later(long ms) {
        UI.removeCallbacks(due);
        UI.postDelayed(due, ms);
    }

    private static SharedPreferences prefs() {
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Background thread. Returns how long to wait before looking again. */
    private static long attempt() {
        try {
            SharedPreferences p = prefs();
            if (p.getBoolean(OFF, false) || !ThemeMode.isActive(app)) return AGAIN_MS;
            String origin = Stats.readOrigin(app.getAssets());
            // The owner's own build is not counted; the local test address works only outside the shared build.
            if (origin == null || !(shared() || origin.startsWith("http://127.0.0.1:"))) return AGAIN_MS;
            Calendar now = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
            String month = String.format(Locale.US, "%04d-%02d", now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1);
            String day = month + String.format(Locale.US, "-%02d", now.get(Calendar.DAY_OF_MONTH));
            // Weeks start on Monday, as in the panel. 1 Jan 1970 was a Thursday.
            long week = (now.getTimeInMillis() / 86_400_000L + 3) / 7;
            if (day.equals(p.getString(DAY, ""))) return AGAIN_MS;
            if (!online()) return RETRY_MS;

            int opens = p.getInt(OPENS, 0);
            boolean ever = p.getBoolean(EVER, false);
            String version = version().versionName, was = p.getString(VERSION, "");
            // Only right after an update: the version counted before. Units counted before 1.9.4 did not remember it.
            String from = !ever || version.equals(was) ? null : was.isEmpty() ? "unknown" : was;
            byte[] body = report(opens, from, !ever, week != p.getLong(WEEK, -1),
                    !month.equals(p.getString(MONTH, ""))).toString().getBytes(StandardCharsets.UTF_8);
            if (!send(origin, body)) return RETRY_MS;
            p.edit().putString(DAY, day).putLong(WEEK, week).putString(MONTH, month).putBoolean(EVER, true).putString(VERSION, version)
                    .putInt(OPENS, Math.max(0, p.getInt(OPENS, 0) - opens)).commit();
            return AGAIN_MS;
        } catch (Exception e) {
            return RETRY_MS;                                   // counting is never worth a message or a crash
        }
    }

    private static boolean shared() {
        try {
            app.getAssets().open("release.txt").close();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean online() {
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo net = cm == null ? null : cm.getActiveNetworkInfo();
        return net != null && net.isConnected();
    }

    private static PackageInfo version() throws Exception {
        return app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
    }

    /** Everything that is sent. Keep PRIVACY.md and mailbox/src/ping.ts in step with it. */
    private static JSONObject report(int opens, String from, boolean first, boolean week, boolean month) throws Exception {
        PackageInfo version = version();
        DisplayMetrics screen = new DisplayMetrics();
        ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(screen);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        ((ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(memory);
        JSONObject o = new JSONObject()
                .put("versionCode", version.versionCode).put("versionName", version.versionName)
                .put("sdk", Build.VERSION.SDK_INT).put("model", model(Build.MODEL))
                .put("screen", screen.widthPixels + "x" + screen.heightPixels)
                .put("ramGb", (int) Math.min(256, Math.round(memory.totalMem / 1073741824.0)))
                .put("home", HomeApp.isOurs(app)).put("opens", opens)
                .put("first", first).put("week", week).put("month", month)
                .put("car", CarPick.countValue(app));            // the brand picked in "Which car do you drive?"
        return from == null ? o : o.put("from", from);
    }

    static String model(String name) {
        String clean = name == null ? "" : name.replaceAll("[^A-Za-z0-9 ._+(),:/-]", "").replaceAll("^[^A-Za-z0-9]+", "").trim();
        return clean.isEmpty() ? "unknown" : clean.substring(0, Math.min(40, clean.length()));
    }

    private static boolean send(String origin, byte[] body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(origin + "/v1/ping").openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) { out.write(body); }
            return c.getResponseCode() == 200;
        } finally {
            c.disconnect();
        }
    }
}
