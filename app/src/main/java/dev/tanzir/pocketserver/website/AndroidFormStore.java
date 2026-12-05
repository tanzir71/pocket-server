package dev.tanzir.pocketserver.website;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import dev.tanzir.pocketserver.http.MiniJson;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Android framework SQLite implementation of FormStore stored at filesDir/forms.db.
 */
public final class AndroidFormStore extends SQLiteOpenHelper implements FormStore {
    private static final int DB_VERSION = 1;

    public AndroidFormStore(Context context) {
        super(context.getApplicationContext(),
                new File(context.getApplicationContext().getFilesDir(), "forms.db").getAbsolutePath(),
                null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE submissions("
                + "id INTEGER PRIMARY KEY,"
                + "share_id TEXT NOT NULL,"
                + "form TEXT NOT NULL,"
                + "created INTEGER NOT NULL,"
                + "fields TEXT NOT NULL,"
                + "client TEXT,"
                + "user_agent TEXT,"
                + "read INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX idx_sub_share_created ON submissions(share_id, created DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    }

    @Override
    public synchronized long insert(String shareId, String form, long created, Map<String, String> fields,
                                    String maskedClient, String userAgent) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("share_id", shareId);
        cv.put("form", form);
        cv.put("created", created);
        cv.put("fields", MiniJson.stringify(fields));
        cv.put("client", maskedClient == null ? "" : maskedClient);
        cv.put("user_agent", userAgent == null ? "" : userAgent);
        cv.put("read", 0);
        long id = db.insert("submissions", null, cv);
        enforceRetention(db, shareId);
        return id;
    }

    @Override
    public synchronized List<Submission> list(String shareId, int limit) {
        List<Submission> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String lim = limit > 0 ? String.valueOf(limit) : null;
        try (Cursor c = db.query("submissions",
                new String[]{"id", "share_id", "form", "created", "fields", "client", "user_agent", "read"},
                "share_id = ?", new String[]{shareId}, null, null, "created DESC", lim)) {
            while (c.moveToNext()) {
                out.add(new Submission(
                        c.getLong(0),
                        c.getString(1),
                        c.getString(2),
                        c.getLong(3),
                        parseFields(c.getString(4)),
                        c.getString(5),
                        c.getString(6),
                        c.getInt(7) != 0
                ));
            }
        }
        return out;
    }

    @Override
    public synchronized int countUnread(String shareId) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM submissions WHERE share_id = ? AND read = 0",
                new String[]{shareId})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    @Override
    public synchronized void markRead(long id) {
        ContentValues cv = new ContentValues();
        cv.put("read", 1);
        getWritableDatabase().update("submissions", cv, "id = ?", new String[]{String.valueOf(id)});
    }

    @Override
    public synchronized void delete(long id) {
        getWritableDatabase().delete("submissions", "id = ?", new String[]{String.valueOf(id)});
    }

    @Override
    public synchronized void deleteAllForShare(String shareId) {
        getWritableDatabase().delete("submissions", "share_id = ?", new String[]{shareId});
    }

    private static void enforceRetention(SQLiteDatabase db, String shareId) {
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM submissions WHERE share_id = ?", new String[]{shareId})) {
            if (!c.moveToFirst()) return;
            int total = c.getInt(0);
            int excess = total - MAX_SUBMISSIONS_PER_SHARE;
            if (excess <= 0) return;
            // Delete oldest read ones first, then oldest unread if still above limit
            db.execSQL("DELETE FROM submissions WHERE id IN ("
                    + "SELECT id FROM submissions WHERE share_id = ? ORDER BY read DESC, created ASC LIMIT ?)",
                    new Object[]{shareId, excess});
        }
    }

    private static Map<String, String> parseFields(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            Map<String, Object> raw = MiniJson.parseObject(json);
            for (Map.Entry<String, Object> e : raw.entrySet()) {
                out.put(e.getKey(), e.getValue() == null ? "" : String.valueOf(e.getValue()));
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
