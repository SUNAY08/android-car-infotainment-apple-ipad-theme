package com.glasshome.launcher;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** An installer grant names one immutable private copy, even if Android restarts our process. */
public final class UpdateProvider extends ContentProvider {
    static final String MIME = "application/vnd.android.package-archive";
    private static final String BASE = "content://com.glasshome.launcher.update/";

    static File directory(Context c) { return new File(c.getFilesDir(), "verified"); }
    static Uri uri(File f) { return Uri.parse(BASE + f.getName()); }

    private File resolve(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("[0-9]+-[a-fA-F0-9]{64}\\.apk")
                || !(BASE + name).equals(uri.toString())) throw new FileNotFoundException();
        File f = new File(directory(getContext()), name);
        if (!f.isFile()) throw new FileNotFoundException();
        return f;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return MIME; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
        try {
            File f = resolve(uri);
            if (projection == null) projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor result = new MatrixCursor(projection);
            MatrixCursor.RowBuilder row = result.newRow();
            for (String key : projection) {
                if (OpenableColumns.DISPLAY_NAME.equals(key)) row.add("Apple-iPad-Theme.apk");
                else if (OpenableColumns.SIZE.equals(key)) row.add(f.length());
                else row.add(null);
            }
            return result;
        } catch (FileNotFoundException e) { return null; }
    }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
}
