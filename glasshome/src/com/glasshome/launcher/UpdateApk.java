package com.glasshome.launcher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;

/** All paths, package parsing and signing checks run on the update worker. */
final class UpdateApk {
    static final class Invalid extends IOException {}
    static final class NoLegacyStorage extends IOException {}

    private static File external(Context c) {
        try { return c.getExternalFilesDir(null); } catch (RuntimeException ignored) { return null; }
    }

    static void clean(Context c, int installed) {
        File ext = external(c);
        for (File dir : new File[]{ext == null ? null : new File(ext, "updates"),
                new File(c.getFilesDir(), "updates"), UpdateProvider.directory(c)}) {
            File[] files = dir == null ? null : dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                String name = f.getName();
                if (name.matches("[0-9]{1,10}-[a-fA-F0-9]{64}\\.(apk|part)")
                        && Long.parseLong(name.substring(0, name.indexOf('-'))) <= installed) f.delete();
                if (name.equals("checking.apk")) f.delete();
            }
        }
    }

    static Uri prepare(Context c, UpdateInfo info, boolean local, UpdateTransfer transfer,
                       UpdateTransfer.Progress progress) throws Exception {
        boolean modern = Build.VERSION.SDK_INT >= 24;
        File base = external(c);
        File dir = new File(base == null ? c.getFilesDir() : base, "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
        String id = info.code + "-" + info.sha;
        File part = new File(dir, id + ".part");
        File apk = new File(dir, id + ".apk");
        if (!apk.exists()) {
            transfer.download(info.apk, local, part, info.bytes, progress);
            if (!part.renameTo(apk)) throw new IOException();
        }
        File staging = null;
        boolean valid = false;
        try {
            if (modern) {
                File verified = UpdateProvider.directory(c);
                if (!verified.isDirectory() && !verified.mkdirs()) throw new IOException();
                if (verified.getUsableSpace() < info.bytes) throw new UpdateTransfer.NoSpace();
                staging = new File(verified, "checking.apk");
            }
            if (!transfer.matches(apk, staging, info.bytes, info.sha)
                    || !sameApp(c, modern ? staging : apk, info.code)) throw new Invalid();
            if (transfer.canceled) throw new IOException();
            if (modern) {
                File ready = new File(staging.getParentFile(), apk.getName());
                if (!staging.renameTo(ready)) throw new IOException();
                valid = true;
                return UpdateProvider.uri(ready);
            }
            // Before Android 7, the installer cannot read a private path. Never make it world-readable.
            if (base == null) throw new NoLegacyStorage();
            valid = true;
            return Uri.fromFile(apk);
        } finally {
            if (!valid) apk.delete();
            if (staging != null) staging.delete();
        }
    }

    /** Compare current signers, not a historical certificate from a signing lineage. */
    private static boolean sameApp(Context c, File file, int expected) throws Invalid {
        try {
            PackageManager pm = c.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28 ? 0x08000000 /* GET_SIGNING_CERTIFICATES */ : PackageManager.GET_SIGNATURES;
            PackageInfo installed = pm.getPackageInfo(c.getPackageName(), flags);
            PackageInfo next = pm.getPackageArchiveInfo(file.getPath(), flags);
            if (next == null || !installed.packageName.equals(next.packageName)
                    || code(next) != expected || expected <= code(installed)) return false;
            Signature[] a = signers(installed), b = signers(next);
            return a != null && b != null && a.length > 0 && a.length == b.length
                    && new HashSet<>(Arrays.asList(a)).equals(new HashSet<>(Arrays.asList(b)));
        } catch (Exception e) { throw new Invalid(); }
    }

    private static long code(PackageInfo p) throws Exception {
        if (Build.VERSION.SDK_INT < 28) return p.versionCode;
        return (Long) PackageInfo.class.getMethod("getLongVersionCode").invoke(p);
    }

    private static Signature[] signers(PackageInfo p) throws Exception {
        if (Build.VERSION.SDK_INT < 28) return p.signatures;
        Object info = PackageInfo.class.getField("signingInfo").get(p);
        return (Signature[]) info.getClass().getMethod("getApkContentsSigners").invoke(info);
    }
}
