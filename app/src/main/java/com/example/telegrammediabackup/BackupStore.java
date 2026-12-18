package com.example.telegrammediabackup;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class BackupStore extends SQLiteOpenHelper {
    static final String PENDING = "PENDING";
    static final String UPLOADING = "UPLOADING";
    static final String BACKED_UP = "BACKED_UP";
    static final String FAILED = "FAILED";

    static final class Item {
        final String key;
        final String uri;
        final String name;
        final String mimeType;
        final long size;
        final int attempts;

        Item(String key, String uri, String name, String mimeType, long size, int attempts) {
            this.key = key;
            this.uri = uri;
            this.name = name;
            this.mimeType = mimeType;
            this.size = size;
            this.attempts = attempts;
        }
    }

    BackupStore(Context context) {
        super(context, "media_backup.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE media (" +
                "media_key TEXT PRIMARY KEY, uri TEXT NOT NULL, name TEXT NOT NULL, mime_type TEXT NOT NULL, " +
                "size INTEGER NOT NULL, state TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, " +
                "error TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("No database migration is defined.");
    }

    synchronized boolean addIfMissing(Item item) {
        ContentValues values = values(item);
        values.put("state", PENDING);
        values.put("updated_at", System.currentTimeMillis());
        return getWritableDatabase().insertWithOnConflict("media", null, values,
                SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    synchronized List<Item> getPendingItems() {
        List<Item> items = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("media",
                new String[]{"media_key", "uri", "name", "mime_type", "size", "attempts"},
                "state = ?", new String[]{PENDING}, null, null, "updated_at ASC")) {
            while (cursor.moveToNext()) {
                items.add(new Item(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                        cursor.getString(3), cursor.getLong(4), cursor.getInt(5)));
            }
        }
        return items;
    }

    synchronized void setState(String key, String state, String error, boolean incrementAttempt) {
        String sql = "UPDATE media SET state = ?, error = ?, attempts = attempts + ?, updated_at = ? WHERE media_key = ?";
        getWritableDatabase().execSQL(sql, new Object[]{state, error, incrementAttempt ? 1 : 0,
                System.currentTimeMillis(), key});
    }

    synchronized void resetInterrupted() {
        getWritableDatabase().execSQL("UPDATE media SET state = ?, error = ?, updated_at = ? WHERE state = ? AND updated_at < ?",
                new Object[]{FAILED, "Upload stopped unexpectedly. Check the Telegram channel before retrying; the server may have received it.",
                        System.currentTimeMillis(), UPLOADING, System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)});
    }

    synchronized boolean claimPending(String key) {
        ContentValues values = new ContentValues();
        values.put("state", UPLOADING);
        values.put("error", "");
        values.put("updated_at", System.currentTimeMillis());
        return getWritableDatabase().update("media", values, "media_key = ? AND state = ?",
                new String[]{key, PENDING}) == 1;
    }

    synchronized void retryFailed() {
        getWritableDatabase().execSQL("UPDATE media SET state = ?, attempts = 0, error = '', updated_at = ? WHERE state = ?",
                new Object[]{PENDING, System.currentTimeMillis(), FAILED});
    }

    synchronized String getSummary() {
        int pending = count(PENDING);
        int uploading = count(UPLOADING);
        int uploaded = count(BACKED_UP);
        int failed = count(FAILED);
        String lastError = "";
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT error FROM media WHERE state = ? AND error != '' ORDER BY updated_at DESC LIMIT 1",
                new String[]{FAILED})) {
            if (cursor.moveToFirst()) lastError = cursor.getString(0);
        }
        return "Uploaded: " + uploaded + "  •  Uploading: " + uploading + "  •  Waiting: " + pending
                + "  •  Needs attention: " + failed
                + (lastError.isEmpty() ? "" : "\nLatest issue: " + lastError);
    }

    private int count(String state) {
        try (Cursor cursor = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media WHERE state = ?",
                new String[]{state})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    private ContentValues values(Item item) {
        ContentValues values = new ContentValues();
        values.put("media_key", item.key);
        values.put("uri", item.uri);
        values.put("name", item.name);
        values.put("mime_type", item.mimeType);
        values.put("size", item.size);
        values.put("attempts", item.attempts);
        return values;
    }

}
