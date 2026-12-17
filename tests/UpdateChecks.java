package com.glasshome.launcher;

import android.app.Instrumentation;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import javax.net.ssl.SSLHandshakeException;

/** Compiled only into the disposable, sanitized emulator fixture by exercise.py. */
public final class UpdateChecks extends Instrumentation {
    private static final String BASE = "http://127.0.0.1:8876/";
    private static final String SOURCE = BASE + "update.json";
    private final UpdateTransfer transfer = new UpdateTransfer();
    private final UpdateTransfer.Progress progress = new UpdateTransfer.Progress() {
        @Override public void percent(int value) { require(value >= 0 && value <= 100); }
    };
    private final Bundle result = new Bundle();

    @Override public void onCreate(Bundle extras) { start(); }

    @Override public void onStart() {
        try {
            exercise();
            result.putString("updates", "PASS");
            finish(-1, result);
        } catch (Throwable t) {
            result.putString("failure", android.util.Log.getStackTraceString(t));
            finish(0, result);
        }
    }

    private static void require(boolean ok) { if (!ok) throw new AssertionError(); }

    private void reject(String json, String source) {
        try {
            new UpdateInfo(json, source);
            throw new AssertionError("Accepted invalid metadata");
        } catch (IOException | RuntimeException expected) {}
    }

    private void exercise() throws Exception {
        final Context c = getTargetContext();
        String json = transfer.fetch(SOURCE, true);
        UpdateInfo info = new UpdateInfo(json, SOURCE);
        int installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        require(info.newer(installed, Build.VERSION.SDK_INT));
        require(!info.newer(info.code, 27) && !info.newer(info.code + 1, 27) && !info.newer(0, 20));
        reject("{broken", SOURCE);
        reject(json + "garbage", SOURCE);
        reject(json.replace("\"schema\": 1", "\"schema\": 2"), SOURCE);
        reject(json.replace("\"schema\": 1", "\"schema\": \"1\""), SOURCE);
        reject(json, UpdateInfo.LATEST);
        String publicJson = transfer.fetch(BASE + "public", true);
        new UpdateInfo(publicJson, UpdateInfo.LATEST);
        reject(publicJson.replace("github.com", "github.com.invalid"), UpdateInfo.LATEST);
        reject(publicJson.replace("download/", "download/../"), UpdateInfo.LATEST);
        reject(publicJson.replace("https:", "http:"), UpdateInfo.LATEST);
        try { transfer.fetch(BASE + "large", true); throw new AssertionError(); }
        catch (IOException expected) {}
        try { transfer.fetch(SOURCE, false); throw new AssertionError(); }
        catch (IOException expected) {}
        result.putString("metadata", "PASS schema, types, broken JSON, version, SDK, path, HTTPS, 64K");

        File partial = new File(c.getCacheDir(), "check.part");
        partial.delete();
        try { transfer.download(BASE + "cut", true, partial, info.bytes, progress); throw new AssertionError(); }
        catch (IOException expected) { require(partial.length() > 0 && partial.length() < info.bytes); }
        transfer.download(BASE + "range", true, partial, info.bytes, progress);
        require(transfer.matches(partial, null, info.bytes, info.sha));
        try (java.io.FileOutputStream f = new java.io.FileOutputStream(partial)) { f.write(42); }
        transfer.download(info.apk, true, partial, info.bytes, progress);
        require(transfer.matches(partial, null, info.bytes, info.sha));
        partial.delete();
        File full = new File(partial.getPath()) {
            @Override public File getParentFile() {
                return new File(getParent()) {
                    @Override public long getUsableSpace() { return 0; }
                };
            }
        };
        try { transfer.download(info.apk, true, full, info.bytes, progress); throw new AssertionError(); }
        catch (UpdateTransfer.NoSpace expected) { require(!partial.exists()); }
        Method failure = Updates.class.getDeclaredMethod("failure", Exception.class, String.class);
        failure.setAccessible(true);
        SSLHandshakeException expired = new SSLHandshakeException("date");
        expired.initCause(new java.security.cert.CertificateExpiredException());
        require("Check the unit's date and time".equals(failure.invoke(null, expired, "")));
        result.putString("transfer", "PASS cutoff, Range, ignored Range, free-space guard, TLS message");

        for (String bad : new String[]{"sha", "signer", "package", "code"}) {
            UpdateInfo wrong = new UpdateInfo(transfer.fetch(BASE + bad, true), SOURCE);
            try { UpdateApk.prepare(c, wrong, true, transfer, progress); throw new AssertionError("Accepted " + bad); }
            catch (UpdateApk.Invalid expected) {
                File ext = c.getExternalFilesDir(null);
                File dir = new File(ext == null ? c.getFilesDir() : ext, "updates");
                require(!new File(dir, wrong.code + "-" + wrong.sha + ".apk").exists());
            }
        }
        Uri uri;
        try {
            uri = UpdateApk.prepare(c, info, true, transfer, progress);
        } catch (UpdateApk.NoLegacyStorage e) {
            require(Build.VERSION.SDK_INT < 24 && c.getExternalFilesDir(null) == null);
            result.putString("apk", "PASS verification; no external storage, legacy installer unavailable");
            return;
        }
        require(uri.getScheme().equals(Build.VERSION.SDK_INT >= 24 ? "content" : "file"));
        try (InputStream in = c.getContentResolver().openInputStream(uri)) { require(in.read() == 'P'); }
        if (Build.VERSION.SDK_INT >= 24) {
            try { c.getContentResolver().openInputStream(Uri.withAppendedPath(uri, "checking.apk")); throw new AssertionError(); }
            catch (IOException expected) {}
        }
        UpdateApk.clean(c, info.code);
        try { c.getContentResolver().openInputStream(uri); throw new AssertionError(); }
        catch (IOException expected) {}
        result.putString("apk", "PASS hash, package, code, other signer, matching signer, " + uri.getScheme() + ", cleanup");
    }
}
