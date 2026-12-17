package com.glasshome.launcher;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Stream both files with hard limits. A power loss leaves only a resumable prefix. */
final class UpdateTransfer {
    interface Progress { void percent(int value); }
    static final class NoSpace extends IOException {}
    volatile boolean canceled;

    private void active() throws InterruptedIOException {
        if (canceled || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private HttpURLConnection open(String address, boolean local, long offset) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop <= 6; hop++) {
            active();
            if (!local && !"https".equals(url.getProtocol())) throw new IOException("HTTPS required");
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setUseCaches(false);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
            try {
                int status = c.getResponseCode();
                if (status == 200 || (offset > 0 && status == 206)) return c;
                String location = c.getHeaderField("Location");
                if (local || location == null || (status != 301 && status != 302 && status != 303
                        && status != 307 && status != 308)) throw new IOException("HTTP " + status);
                url = new URL(url, location);
            } catch (IOException | RuntimeException e) {
                c.disconnect();
                throw e;
            }
            c.disconnect();
        }
        throw new IOException("Too many redirects");
    }

    String fetch(String address, boolean local) throws IOException {
        HttpURLConnection c = open(address, local, 0);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1;) {
                active();
                if (n + out.size() > 65536) throw new IOException("Update file too large");
                out.write(buf, 0, n);
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        } finally { c.disconnect(); }
    }

    void download(String url, boolean local, File part, long size, Progress progress) throws IOException {
        if (part.length() > size && !part.delete()) throw new IOException();
        long offset = part.length();
        if (offset == size) return;
        if (part.getParentFile().getUsableSpace() < 2L * size) throw new NoSpace();
        HttpURLConnection c = open(url, local, offset);
        try {
            if (c.getResponseCode() == 200) offset = 0; // Range ignored: truncate, never append
            else if (!("bytes " + offset + "-" + (size - 1) + "/" + size).equals(c.getHeaderField("Content-Range"))) {
                part.delete();
                throw new IOException("Invalid range");
            }
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, offset > 0)) {
                byte[] buf = new byte[32768];
                int last = -1;
                for (int n; (n = in.read(buf)) != -1;) {
                    active();
                    offset += n;
                    if (offset > size) {
                        part.delete();
                        throw new IOException("APK too large");
                    }
                    out.write(buf, 0, n);
                    int percent = (int) (offset * 100 / size);
                    if (percent != last) progress.percent(last = percent);
                }
                if (offset != size) throw new EOFException();
                out.getFD().sync();
            }
        } finally { c.disconnect(); }
    }

    /** Hash exactly the bytes the installer will see, copying to private storage on Android 7+. */
    boolean matches(File file, File staging, long size, String hash) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(file);
             FileOutputStream out = staging == null ? null : new FileOutputStream(staging)) {
            byte[] buf = new byte[32768];
            for (int n; (n = in.read(buf)) != -1;) {
                active();
                if ((size -= n) < 0) return false;
                sha.update(buf, 0, n);
                if (out != null) out.write(buf, 0, n);
            }
            if (out != null) out.getFD().sync();
        }
        StringBuilder actual = new StringBuilder();
        for (byte b : sha.digest()) actual.append(Integer.toHexString(256 + (b & 255)).substring(1));
        return size == 0 && hash.equalsIgnoreCase(actual.toString());
    }
}
