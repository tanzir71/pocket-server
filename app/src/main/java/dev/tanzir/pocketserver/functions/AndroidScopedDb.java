package dev.tanzir.pocketserver.functions;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Android SQLite implementation of FunctionHostBridge.ScopedDb stored at
 * filesDir/sites/<shareId>/site.db (including a _ps_kv table for env.KV).
 */
public final class AndroidScopedDb implements FunctionHostBridge.ScopedDb, Closeable {
    private final File dbFile;
    private final SQLiteDatabase db;

    public AndroidScopedDb(File dbFile) {
        this.dbFile = dbFile;
        File parent = dbFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        this.db = SQLiteDatabase.openOrCreateDatabase(dbFile, null);
        this.db.execSQL("CREATE TABLE IF NOT EXISTS _ps_kv(k TEXT PRIMARY KEY, v TEXT NOT NULL)");
    }

    @Override
    public long sizeBytes() {
        return dbFile.exists() ? dbFile.length() : 0L;
    }

    @Override
    public synchronized List<Map<String, Object>> query(String sql, List<Object> bindings) throws IOException {
        String[] strArgs = new String[bindings.size()];
        for (int i = 0; i < bindings.size(); i++) {
            Object v = bindings.get(i);
            strArgs[i] = v == null ? "" : String.valueOf(v);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Cursor c = db.rawQuery(sql, strArgs)) {
            int cols = c.getColumnCount();
            while (c.moveToNext()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 0; i < cols; i++) {
                    String colName = c.getColumnName(i);
                    switch (c.getType(i)) {
                        case Cursor.FIELD_TYPE_NULL -> row.put(colName, null);
                        case Cursor.FIELD_TYPE_INTEGER -> row.put(colName, c.getLong(i));
                        case Cursor.FIELD_TYPE_FLOAT -> row.put(colName, c.getDouble(i));
                        default -> row.put(colName, c.getString(i));
                    }
                }
                rows.add(row);
            }
        } catch (Exception e) {
            throw new IOException(e.getMessage(), e);
        }
        return rows;
    }

    @Override
    public synchronized int exec(String sql, List<Object> bindings) throws IOException {
        try (SQLiteStatement stmt = db.compileStatement(sql)) {
            for (int i = 0; i < bindings.size(); i++) {
                Object v = bindings.get(i);
                int idx = i + 1;
                if (v == null) stmt.bindNull(idx);
                else if (v instanceof Number n) {
                    if (v instanceof Double || v instanceof Float) stmt.bindDouble(idx, n.doubleValue());
                    else stmt.bindLong(idx, n.longValue());
                } else {
                    stmt.bindString(idx, String.valueOf(v));
                }
            }
            return stmt.executeUpdateDelete();
        } catch (Exception e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    @Override
    public synchronized String kvGet(String key) {
        try (Cursor c = db.query("_ps_kv", new String[]{"v"}, "k=?", new String[]{key}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    @Override
    public synchronized void kvPut(String key, String value) {
        ContentValues cv = new ContentValues();
        cv.put("k", key);
        cv.put("v", value);
        db.insertWithOnConflict("_ps_kv", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override
    public synchronized void kvDelete(String key) {
        db.delete("_ps_kv", "k=?", new String[]{key});
    }

    @Override
    public void close() {
        if (db.isOpen()) db.close();
    }
}
