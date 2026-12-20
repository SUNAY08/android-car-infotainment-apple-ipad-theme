package com.glasshome.launcher;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.HashSet;

/** A small, strictly typed release file. Never let metadata choose another download site. */
final class UpdateInfo {
    static final String RELEASES = "https://github.com/SUNAY08/android-car-infotainment-apple-ipad-theme/releases";
    static final String LATEST = RELEASES + "/latest/download/update.json";
    final String version, apk, sha, notes;
    final int code, minSdk;
    final long bytes;
    final boolean critical;

    static boolean local(String url) {
        return url != null && url.matches("http://(10\\.0\\.2\\.2|127\\.0\\.0\\.1):[0-9]{1,5}/update\\.json");
    }

    /**
     * Where the APK is allowed to come from. GitHub releases keep their fixed download root; a Cloudflare
     * (or local) update.json may only point at a file next to itself, so a bad file cannot send the unit elsewhere.
     */
    static String apkBase(String source) throws IOException {
        if (source == null) throw new IOException("Invalid update file");
        if (local(source)) return source.substring(0, source.lastIndexOf('/') + 1);
        if (source.startsWith(RELEASES + "/")) return RELEASES + "/download/";
        if (source.startsWith("https://") && source.endsWith("/update.json"))
            return source.substring(0, source.lastIndexOf('/') + 1);
        throw new IOException("Invalid update file");
    }

    boolean newer(int installed, int sdk) { return code > installed && minSdk <= sdk; }

    UpdateInfo(String json, String source) throws IOException {
        HashSet<String> fields = new HashSet<>();
        String name = "", url = "", hash = "";
        StringBuilder lines = new StringBuilder();
        int schema = 0, vc = 0, sdk = 0, size = 0;
        boolean urgent = false;
        try (JsonReader r = new JsonReader(new StringReader(json))) {
            r.beginObject();
            while (r.hasNext()) {
                String key = r.nextName();
                require(fields.add(key));
                switch (key) {
                    case "schema": schema = number(r); break;
                    case "versionCode": vc = number(r); break;
                    case "minSdk": sdk = number(r); break;
                    case "sizeBytes": size = number(r); break;
                    case "versionName": name = text(r, 32); break;
                    case "apkUrl": url = text(r, 1024); break;
                    case "sha256": hash = text(r, 64); break;
                    case "critical":
                        require(r.peek() == JsonToken.BOOLEAN);
                        urgent = r.nextBoolean();
                        break;
                    case "notes":
                        r.beginArray();
                        for (int i = 0; r.hasNext(); i++) {
                            require(i < 5);
                            if (i > 0) lines.append('\n');
                            lines.append("• ").append(text(r, 120));
                        }
                        r.endArray();
                        break;
                    default: throw new IOException();
                }
            }
            r.endObject();
            require(r.peek() == JsonToken.END_DOCUMENT);
        }
        require(fields.size() == 9 && schema == 1 && vc > 0 && sdk > 0 && size > 0 && size <= 512 * 1024 * 1024);
        require(name.matches("[0-9]+(\\.[0-9]+){1,2}") && hash.matches("[0-9a-fA-F]{64}"));
        String base = apkBase(source);
        require(url.startsWith(base) && url.substring(base.length()).matches("[a-zA-Z0-9._/-]+\\.apk")
                && !url.contains("..") && URI.create(url).normalize().toString().equals(url));
        code = vc;
        version = name;
        minSdk = sdk;
        bytes = size;
        sha = hash;
        apk = url;
        critical = urgent;
        notes = lines.toString();
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid update file");
    }

    private static int number(JsonReader r) throws IOException {
        require(r.peek() == JsonToken.NUMBER);
        return Integer.parseInt(r.nextString());
    }

    private static String text(JsonReader r, int max) throws IOException {
        require(r.peek() == JsonToken.STRING);
        String s = r.nextString();
        require(s.length() <= max && !s.trim().isEmpty() && !s.matches("(?s).*\\p{Cntrl}.*"));
        return s;
    }
}
