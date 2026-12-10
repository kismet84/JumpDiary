package com.jumpdiary.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import com.jumpdiary.app.core.Training;
import com.jumpdiary.app.core.TrainingRecord;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class TrainingStore extends SQLiteOpenHelper {
    TrainingStore(Context context) {
        super(context, "jump-diary.db", null, 3);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("""
                CREATE TABLE training (
                    id TEXT PRIMARY KEY NOT NULL,
                    date INTEGER NOT NULL,
                    mode TEXT NOT NULL,
                    seconds INTEGER NOT NULL,
                    goal INTEGER NOT NULL,
                    finish TEXT NOT NULL,
                    duration INTEGER NOT NULL,
                    camera_count INTEGER NOT NULL,
                    draft_count INTEGER NOT NULL,
                    confirmed_count INTEGER NOT NULL,
                    tracking_interruptions INTEGER NOT NULL DEFAULT 0
                )
                """);
        db.execSQL("CREATE INDEX training_date ON training(date DESC)");
        createVideoTable(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int previousVersion, int currentVersion) {
        if (currentVersion != 3 || previousVersion < 1 || previousVersion > 2) {
            throw new SQLiteException("缺少训练记录数据库迁移");
        }
        if (previousVersion == 1) {
            db.execSQL("ALTER TABLE training ADD COLUMN tracking_interruptions INTEGER NOT NULL DEFAULT 0");
        }
        createVideoTable(db);
    }

    private static void createVideoTable(SQLiteDatabase db) {
        // A recording can finish before its training score is saved.
        db.execSQL("CREATE TABLE training_video (id TEXT PRIMARY KEY NOT NULL, uri TEXT)");
    }

    void save(TrainingRecord entry) {
        long row = getWritableDatabase().insertWithOnConflict(
                "training", null, values(entry), SQLiteDatabase.CONFLICT_REPLACE);
        if (row < 0) {
            throw new SQLiteException("无法保存训练记录");
        }
    }

    int restore(List<TrainingRecord> entries) {
        SQLiteDatabase db = getWritableDatabase();
        int added = 0;
        db.beginTransaction();
        try {
            for (TrainingRecord entry : entries) {
                long row = db.insertWithOnConflict("training", null, values(entry), SQLiteDatabase.CONFLICT_IGNORE);
                if (row >= 0) {
                    added++;
                }
            }
            db.setTransactionSuccessful();
            return added;
        } finally {
            db.endTransaction();
        }
    }

    private static ContentValues values(TrainingRecord entry) {
        ContentValues values = new ContentValues();
        values.put("id", entry.id());
        values.put("date", entry.date());
        values.put("mode", entry.plan().mode().name());
        values.put("seconds", entry.plan().seconds());
        values.put("goal", entry.plan().goal());
        values.put("finish", entry.finish().name());
        values.put("duration", entry.durationMs());
        values.put("camera_count", entry.cameraCount());
        values.put("draft_count", entry.draftCount());
        values.put("confirmed_count", entry.confirmedCount());
        values.put("tracking_interruptions", entry.trackingInterruptions());
        return values;
    }

    List<TrainingRecord> list() {
        List<TrainingRecord> entries = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery("""
                SELECT id, date, mode, seconds, goal, finish, duration, camera_count, draft_count,
                       confirmed_count, tracking_interruptions
                FROM training ORDER BY date DESC, id DESC
                """, null)) {
            while (cursor.moveToNext()) {
                Training.Plan plan = new Training.Plan(
                        Training.Mode.valueOf(cursor.getString(2)), cursor.getInt(3), cursor.getInt(4));
                entries.add(new TrainingRecord(cursor.getString(0), cursor.getLong(1), plan,
                        Training.Finish.valueOf(cursor.getString(5)), cursor.getLong(6),
                        cursor.getInt(7), cursor.getInt(8), cursor.getInt(9), cursor.getInt(10)));
            }
        }
        return entries;
    }

    void reserveVideo(String id) {
        ContentValues values = new ContentValues();
        values.put("id", id);
        getWritableDatabase().insertWithOnConflict("training_video", null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    boolean completeVideo(String id, String uri) {
        SQLiteDatabase db = getWritableDatabase();
        String where = "id = ? AND uri IS NULL";
        String[] args = {id};
        if (uri == null) {
            return db.delete("training_video", where, args) != 0;
        }
        ContentValues values = new ContentValues();
        values.put("uri", uri);
        return db.update("training_video", values, where, args) != 0;
    }

    void discardPendingVideo(String id) {
        getWritableDatabase().delete("training_video",
                "id = ? AND NOT EXISTS (SELECT 1 FROM training WHERE training.id = training_video.id)",
                new String[]{id});
    }

    Map<String, String> videoLinks() {
        Map<String, String> links = new HashMap<>();
        try (Cursor cursor = getReadableDatabase().rawQuery("""
                SELECT video.id, video.uri FROM training_video AS video JOIN training ON training.id = video.id
                """, null)) {
            while (cursor.moveToNext()) {
                links.put(cursor.getString(0), cursor.getString(1));
            }
        }
        return links;
    }

    String videoUri(String id) {
        try (Cursor result = getReadableDatabase().rawQuery("""
                SELECT video.uri FROM training_video AS video JOIN training ON training.id = video.id
                WHERE video.id = ?
                """, new String[]{id})) {
            return result.moveToFirst() ? result.getString(0) : null;
        }
    }

    boolean attachVideo(String id, String uri) {
        try (SQLiteStatement statement = getWritableDatabase().compileStatement("""
                INSERT OR REPLACE INTO training_video (id, uri) SELECT id, ? FROM training WHERE id = ?
                """)) {
            statement.bindString(1, uri);
            statement.bindString(2, id);
            return statement.executeInsert() != -1;
        }
    }

    boolean hasVideoReference(String uri) {
        try (Cursor result = getReadableDatabase().rawQuery(
                "SELECT 1 FROM training_video WHERE uri = ? LIMIT 1", new String[]{uri})) {
            return result.moveToFirst();
        }
    }

    void delete(String id) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            String[] args = {id};
            db.delete("training_video", "id = ?", args);
            db.delete("training", "id = ?", args);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
