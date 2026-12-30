package com.cr3bridge.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Persists per-file star ratings, selections, sent-to-LR badges, exported-JPG badges,
 * AI Smart Culling results, and cached EXIF + CR3 preview offsets in WAL-mode SQLite
 * with non-blocking sequential async writes (zero UI-thread disk stalls).
 */
public final class RatingStore {

    public enum TransferMode {
        ZERO_COPY,
        CACHE_COPY
    }

    public enum DispatchMode {
        LR_DIRECT,
        SINGLE_QUEUE,
        CHOOSER
    }

    public enum SortField {
        NAME("檔名"),
        TIME("拍攝時間"),
        AI_SCORE("AI 分數"),
        RATING("星等");

        public final String displayName;

        SortField(String displayName) {
            this.displayName = displayName;
        }
    }

    public enum MouseSideAction {
        PREV_NEXT("後退 / 前進切換上下張"),
        SELECT_AND_NEXT("後退=上一張、前進=勾選並跳下一張"),
        RATE5_AND_NEXT("後退=上一張、前進=評 5★ 勾選並跳下一張"),
        ZOOM_TOGGLE("後退=重設 1.0x、前進=快速放大 2.5x");

        public final String displayName;

        MouseSideAction(String displayName) {
            this.displayName = displayName;
        }
    }

    private static final String PREF_NAME = "cr3_bridge_prefs";
    private static final String KEY_LAST_TREE_URI = "last_tree_uri";
    private static final String KEY_LAST_TREE_LABEL = "last_tree_label";
    private static final String KEY_TRANSFER_MODE = "transfer_mode";
    private static final String KEY_DISPATCH_MODE = "dispatch_mode";
    private static final String KEY_BATCH_SIZE = "batch_size";
    private static final String KEY_SORT_ASC = "sort_asc";
    private static final String KEY_SORT_FIELD = "sort_field";
    private static final String KEY_AUTO_ADVANCE = "auto_advance";
    private static final String KEY_MOUSE_SIDE_ACTION = "mouse_side_action";
    private static final String KEY_SHOW_HISTOGRAM = "show_histogram";
    private static final String KEY_BURST_STACKING = "burst_stacking";
    private static final String KEY_PAIR_RAW_JPG = "pair_raw_jpg";
    private static final String KEY_HIDE_REJECTED = "hide_rejected";
    private static final String KEY_SHOW_FACE_BOXES = "show_face_boxes";
    private static final String KEY_SHOW_FILMSTRIP = "show_filmstrip";
    private static final String KEY_LAST_EXPORT_FOLDER = "last_export_folder";
    private static final String KEY_DB_MIGRATED_V1 = "db_migrated_v1";

    private static final String DB_NAME = "cr3_bridge.db";
    private static final int DB_VERSION = 3;
    private static final String TABLE_STATE = "photo_state";
    private static final String COL_KEY = "persist_key";
    private static final String COL_RATING = "rating";
    private static final String COL_SELECTED = "selected";
    private static final String COL_REJECTED = "rejected";
    private static final String COL_USER_ROTATION = "user_rotation";
    private static final String COL_SENT = "sent_to_lr";
    private static final String COL_EXPORTED = "exported_jpg";
    private static final String COL_AI_JSON = "ai_json";
    private static final String COL_META_JSON = "meta_json";
    private static final String COL_UPDATED_AT = "updated_at";

    private static final class StateRow {
        int rating;
        boolean selected;
        boolean rejected;
        int userRotationDeg;
        boolean sentToLr;
        boolean exportedJpg;
        String aiJson;
        String metaJson;
    }

    private static final class WriteSnapshot {
        final String persistKey;
        final int rating;
        final boolean selected;
        final boolean rejected;
        final int userRotationDeg;
        final boolean sentToLr;
        final boolean exportedJpg;
        final String aiJson;
        final String metaJson;
        final long updatedAt;

        WriteSnapshot(Cr3Item item, long updatedAt) {
            this.persistKey = item.getPersistKey();
            this.rating = item.rating;
            this.selected = item.selected;
            this.rejected = item.rejected;
            this.userRotationDeg = item.userRotationDeg;
            this.sentToLr = item.sentToLr;
            this.exportedJpg = item.exportedJpg;
            this.aiJson = item.smartAnalysis != null ? serializeAnalysis(item.smartAnalysis) : null;
            this.metaJson = (item.metaLoaded && item.metadata != null) ? serializeMetadata(item.metadata) : null;
            this.updatedAt = updatedAt;
        }
    }

    private static final class StateDbHelper extends SQLiteOpenHelper {
        StateDbHelper(Context context) {
            super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onConfigure(SQLiteDatabase db) {
            super.onConfigure(db);
            try {
                db.enableWriteAheadLogging();
            } catch (Exception ignored) {
            }
        }

        @Override
        public void onOpen(SQLiteDatabase db) {
            super.onOpen(db);
            if (!db.isReadOnly()) {
                try (Cursor c = db.rawQuery("PRAGMA synchronous = NORMAL", null)) {
                    if (c != null) c.moveToFirst();
                } catch (Exception ignored) {
                }
            }
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_STATE + " ("
                    + COL_KEY + " TEXT PRIMARY KEY, "
                    + COL_RATING + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_SELECTED + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_REJECTED + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_USER_ROTATION + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_SENT + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_EXPORTED + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_AI_JSON + " TEXT, "
                    + COL_META_JSON + " TEXT, "
                    + COL_UPDATED_AT + " INTEGER NOT NULL DEFAULT 0)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                try {
                    db.execSQL("ALTER TABLE " + TABLE_STATE + " ADD COLUMN " + COL_META_JSON + " TEXT");
                } catch (Exception ignored) {
                }
            }
            if (oldVersion < 3) {
                try {
                    db.execSQL("ALTER TABLE " + TABLE_STATE + " ADD COLUMN " + COL_REJECTED + " INTEGER NOT NULL DEFAULT 0");
                } catch (Exception ignored) {
                }
                try {
                    db.execSQL("ALTER TABLE " + TABLE_STATE + " ADD COLUMN " + COL_USER_ROTATION + " INTEGER NOT NULL DEFAULT 0");
                } catch (Exception ignored) {
                }
            }
        }
    }

    private final SharedPreferences prefs;
    private final StateDbHelper dbHelper;
    private final ExecutorService writeExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RatingStoreWriter");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.setDaemon(true);
        return t;
    });

    public RatingStore(Context context) {
        Context appCtx = context.getApplicationContext();
        this.prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        this.dbHelper = new StateDbHelper(appCtx);
        migrateFromPrefsIfNeeded();
    }

    private void migrateFromPrefsIfNeeded() {
        if (prefs.getBoolean(KEY_DB_MIGRATED_V1, false)) {
            return;
        }
        Map<String, ?> all = prefs.getAll();
        Map<String, StateRow> grouped = new HashMap<>();
        Set<String> keysToRemove = new HashSet<>();

        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String k = entry.getKey();
            Object v = entry.getValue();
            String persistKey = null;
            if (k.startsWith("r_")) {
                persistKey = k.substring(2);
                StateRow row = getOrCreateRow(grouped, persistKey);
                if (v instanceof Integer) row.rating = (Integer) v;
                keysToRemove.add(k);
            } else if (k.startsWith("s_")) {
                persistKey = k.substring(2);
                StateRow row = getOrCreateRow(grouped, persistKey);
                if (v instanceof Boolean) row.selected = (Boolean) v;
                keysToRemove.add(k);
            } else if (k.startsWith("lr_")) {
                persistKey = k.substring(3);
                StateRow row = getOrCreateRow(grouped, persistKey);
                if (v instanceof Boolean) row.sentToLr = (Boolean) v;
                keysToRemove.add(k);
            } else if (k.startsWith("jpg_")) {
                persistKey = k.substring(4);
                StateRow row = getOrCreateRow(grouped, persistKey);
                if (v instanceof Boolean) row.exportedJpg = (Boolean) v;
                keysToRemove.add(k);
            } else if (k.startsWith("ai_")) {
                persistKey = k.substring(3);
                StateRow row = getOrCreateRow(grouped, persistKey);
                if (v instanceof String) row.aiJson = (String) v;
                keysToRemove.add(k);
            }
        }

        if (!grouped.isEmpty()) {
            long now = System.currentTimeMillis();
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                for (Map.Entry<String, StateRow> e : grouped.entrySet()) {
                    StateRow r = e.getValue();
                    ContentValues cv = new ContentValues(8);
                    cv.put(COL_KEY, e.getKey());
                    cv.put(COL_RATING, r.rating);
                    cv.put(COL_SELECTED, r.selected ? 1 : 0);
                    cv.put(COL_SENT, r.sentToLr ? 1 : 0);
                    cv.put(COL_EXPORTED, r.exportedJpg ? 1 : 0);
                    if (r.aiJson != null) cv.put(COL_AI_JSON, r.aiJson);
                    else cv.putNull(COL_AI_JSON);
                    cv.putNull(COL_META_JSON);
                    cv.put(COL_UPDATED_AT, now);
                    db.insertWithOnConflict(TABLE_STATE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }

        SharedPreferences.Editor editor = prefs.edit();
        for (String k : keysToRemove) {
            editor.remove(k);
        }
        editor.putBoolean(KEY_DB_MIGRATED_V1, true);
        editor.apply();
    }

    private static StateRow getOrCreateRow(Map<String, StateRow> map, String key) {
        StateRow row = map.get(key);
        if (row == null) {
            row = new StateRow();
            map.put(key, row);
        }
        return row;
    }

    public void loadItemState(Cr3Item item) {
        if (item == null) return;
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        String[] cols = new String[]{
                COL_RATING, COL_SELECTED, COL_REJECTED, COL_USER_ROTATION,
                COL_SENT, COL_EXPORTED, COL_AI_JSON, COL_META_JSON
        };
        try (Cursor c = db.query(TABLE_STATE, cols, COL_KEY + " = ?",
                new String[]{item.getPersistKey()}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                item.rating = c.getInt(0);
                item.selected = c.getInt(1) != 0;
                item.rejected = c.getInt(2) != 0;
                item.userRotationDeg = c.getInt(3);
                item.sentToLr = c.getInt(4) != 0;
                item.exportedJpg = c.getInt(5) != 0;
                if (!c.isNull(6)) {
                    String aiJson = c.getString(6);
                    if (aiJson != null && !aiJson.isEmpty()) {
                        item.smartAnalysis = deserializeAnalysis(aiJson);
                    }
                }
                if (!c.isNull(7)) {
                    String metaJson = c.getString(7);
                    Cr3Parser.Cr3Metadata meta = deserializeMetadata(metaJson);
                    if (meta != null) {
                        item.metadata = meta;
                        item.metaLoaded = true;
                    }
                }
            }
        }
    }

    public void loadItemsStateBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        Map<String, StateRow> map = new HashMap<>(Math.max(16, items.size()));
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        String[] cols = new String[]{
                COL_KEY, COL_RATING, COL_SELECTED, COL_REJECTED, COL_USER_ROTATION,
                COL_SENT, COL_EXPORTED, COL_AI_JSON, COL_META_JSON
        };
        try (Cursor c = db.query(TABLE_STATE, cols, null, null, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String key = c.getString(0);
                    StateRow row = new StateRow();
                    row.rating = c.getInt(1);
                    row.selected = c.getInt(2) != 0;
                    row.rejected = c.getInt(3) != 0;
                    row.userRotationDeg = c.getInt(4);
                    row.sentToLr = c.getInt(5) != 0;
                    row.exportedJpg = c.getInt(6) != 0;
                    row.aiJson = c.isNull(7) ? null : c.getString(7);
                    row.metaJson = c.isNull(8) ? null : c.getString(8);
                    map.put(key, row);
                }
            }
        }
        for (Cr3Item item : items) {
            StateRow row = map.get(item.getPersistKey());
            if (row != null) {
                item.rating = row.rating;
                item.selected = row.selected;
                item.rejected = row.rejected;
                item.userRotationDeg = row.userRotationDeg;
                item.sentToLr = row.sentToLr;
                item.exportedJpg = row.exportedJpg;
                if (row.aiJson != null && !row.aiJson.isEmpty()) {
                    item.smartAnalysis = deserializeAnalysis(row.aiJson);
                }
                if (row.metaJson != null && !row.metaJson.isEmpty()) {
                    Cr3Parser.Cr3Metadata meta = deserializeMetadata(row.metaJson);
                    if (meta != null) {
                        item.metadata = meta;
                        item.metaLoaded = true;
                    }
                }
            }
        }
    }

    private void writeSnapshot(SQLiteDatabase db, WriteSnapshot s) {
        ContentValues cv = new ContentValues(10);
        cv.put(COL_KEY, s.persistKey);
        cv.put(COL_RATING, s.rating);
        cv.put(COL_SELECTED, s.selected ? 1 : 0);
        cv.put(COL_REJECTED, s.rejected ? 1 : 0);
        cv.put(COL_USER_ROTATION, s.userRotationDeg);
        cv.put(COL_SENT, s.sentToLr ? 1 : 0);
        cv.put(COL_EXPORTED, s.exportedJpg ? 1 : 0);
        if (s.aiJson != null) cv.put(COL_AI_JSON, s.aiJson);
        else cv.putNull(COL_AI_JSON);
        if (s.metaJson != null) cv.put(COL_META_JSON, s.metaJson);
        else cv.putNull(COL_META_JSON);
        cv.put(COL_UPDATED_AT, s.updatedAt);
        db.insertWithOnConflict(TABLE_STATE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private void enqueueSingle(Cr3Item item) {
        if (item == null) return;
        final WriteSnapshot snap = new WriteSnapshot(item, System.currentTimeMillis());
        writeExecutor.execute(() -> {
            try {
                writeSnapshot(dbHelper.getWritableDatabase(), snap);
            } catch (Exception ignored) {
            }
        });
    }

    private void enqueueBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        long now = System.currentTimeMillis();
        final List<WriteSnapshot> snaps = new ArrayList<>(items.size());
        for (Cr3Item item : items) {
            if (item != null) {
                snaps.add(new WriteSnapshot(item, now));
            }
        }
        if (snaps.isEmpty()) return;
        writeExecutor.execute(() -> {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                for (WriteSnapshot s : snaps) {
                    writeSnapshot(db, s);
                }
                db.setTransactionSuccessful();
            } catch (Exception ignored) {
            } finally {
                db.endTransaction();
            }
        });
    }

    public void saveRating(Cr3Item item) {
        enqueueSingle(item);
    }

    public void saveSelected(Cr3Item item) {
        enqueueSingle(item);
    }

    public void saveRejected(Cr3Item item) {
        enqueueSingle(item);
    }

    public void saveUserRotation(Cr3Item item) {
        enqueueSingle(item);
    }

    public void saveSent(Cr3Item item) {
        enqueueSingle(item);
    }

    public void saveSelectedBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public void saveRejectedBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public void saveRatingBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public void saveSentBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public void saveExportedJpgBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public void saveSmartAnalysisBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public void saveMetadataBatch(List<Cr3Item> items) {
        enqueueBatch(items);
    }

    public int getHistoryKeyCount() {
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + TABLE_STATE, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getInt(0);
            }
        }
        return 0;
    }

    public int clearAllPhotoHistory() {
        Future<Integer> future = writeExecutor.submit(() -> {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            return db.delete(TABLE_STATE, null, null);
        });
        try {
            return future.get();
        } catch (Exception e) {
            return 0;
        }
    }

    private static String serializeMetadata(Cr3Parser.Cr3Metadata m) {
        if (m == null) return null;
        try {
            JSONObject obj = new JSONObject();
            obj.put("cm", m.cameraModel != null ? m.cameraModel : "");
            obj.put("lm", m.lensModel != null ? m.lensModel : "");
            obj.put("ss", m.shutterSpeed != null ? m.shutterSpeed : "");
            obj.put("ap", m.aperture != null ? m.aperture : "");
            obj.put("iso", m.iso != null ? m.iso : "");
            obj.put("fl", m.focalLength != null ? m.focalLength : "");
            obj.put("eb", m.exposureBias != null ? m.exposureBias : "");
            obj.put("dt", m.dateTimeOriginal != null ? m.dateTimeOriginal : "");
            obj.put("or", m.orientation);
            obj.put("to", m.thmbOffset);
            obj.put("tl", m.thmbLength);
            obj.put("po", m.prvwOffset);
            obj.put("pl", m.prvwLength);
            obj.put("fo", m.fullJpegOffset);
            obj.put("fln", m.fullJpegLength);
            return obj.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static Cr3Parser.Cr3Metadata deserializeMetadata(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(raw);
            Cr3Parser.Cr3Metadata m = new Cr3Parser.Cr3Metadata();
            m.cameraModel = obj.optString("cm", "");
            m.lensModel = obj.optString("lm", "");
            m.shutterSpeed = obj.optString("ss", "");
            m.aperture = obj.optString("ap", "");
            m.iso = obj.optString("iso", "");
            m.focalLength = obj.optString("fl", "");
            m.exposureBias = obj.optString("eb", "");
            m.dateTimeOriginal = obj.optString("dt", "");
            m.orientation = obj.optInt("or", 1);
            m.thmbOffset = obj.optLong("to", -1L);
            m.thmbLength = obj.optInt("tl", 0);
            m.prvwOffset = obj.optLong("po", -1L);
            m.prvwLength = obj.optInt("pl", 0);
            m.fullJpegOffset = obj.optLong("fo", -1L);
            m.fullJpegLength = obj.optInt("fln", 0);
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    private static String serializeAnalysis(SmartCullMetrics.PhotoAnalysis a) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("verdict", a.verdict != null ? a.verdict.name() : SmartCullMetrics.CullVerdict.NONE.name());
            obj.put("finalScore", a.finalScore);
            obj.put("burstGroupId", a.burstGroupId);
            obj.put("burstRank", a.burstRank);
            obj.put("burstSize", a.burstSize);
            obj.put("shortTag", a.shortTag != null ? a.shortTag : "");
            obj.put("detailSummary", a.detailSummary != null ? a.detailSummary : "");
            obj.put("highlightClipRatio", a.highlightClipRatio);
            obj.put("shadowClipRatio", a.shadowClipRatio);
            obj.put("meanLuma", a.meanLuma);
            obj.put("stdLuma", a.stdLuma);
            obj.put("timestampSec", a.timestampSec);
            obj.put("sceneSharpness", a.sceneSharpness);
            obj.put("primaryFaceSharpness", a.primaryFaceSharpness);
            obj.put("primaryFaceCount", a.primaryFaceCount);
            obj.put("primaryFaceCenterX", (double) a.primaryFaceCenterX);
            obj.put("primaryFaceCenterY", (double) a.primaryFaceCenterY);
            obj.put("minEyeOpenProb", (double) a.minEyeOpenProb);
            obj.put("avgSmileProb", (double) a.avgSmileProb);
            if (a.primaryFaces != null && !a.primaryFaces.isEmpty()) {
                JSONArray facesArr = new JSONArray();
                for (SmartCullMetrics.FaceBox fb : a.primaryFaces) {
                    JSONArray e = new JSONArray();
                    e.put((double) fb.left);
                    e.put((double) fb.top);
                    e.put((double) fb.right);
                    e.put((double) fb.bottom);
                    e.put((double) fb.eyeX);
                    e.put((double) fb.eyeY);
                    e.put((double) fb.eyeOpenProb);
                    facesArr.put(e);
                }
                obj.put("faces", facesArr);
            }
            return obj.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static SmartCullMetrics.PhotoAnalysis deserializeAnalysis(String raw) {
        try {
            JSONObject obj = new JSONObject(raw);
            SmartCullMetrics.PhotoAnalysis a = new SmartCullMetrics.PhotoAnalysis();
            String vName = obj.optString("verdict", SmartCullMetrics.CullVerdict.NONE.name());
            try {
                a.verdict = SmartCullMetrics.CullVerdict.valueOf(vName);
            } catch (IllegalArgumentException e) {
                a.verdict = SmartCullMetrics.CullVerdict.NONE;
            }
            a.finalScore = obj.optInt("finalScore", 0);
            a.burstGroupId = obj.optInt("burstGroupId", 0);
            a.burstRank = obj.optInt("burstRank", 0);
            a.burstSize = obj.optInt("burstSize", 0);
            a.shortTag = obj.optString("shortTag", "");
            a.detailSummary = obj.optString("detailSummary", "");
            a.highlightClipRatio = obj.optDouble("highlightClipRatio", 0.0);
            a.shadowClipRatio = obj.optDouble("shadowClipRatio", 0.0);
            a.meanLuma = obj.optDouble("meanLuma", 0.0);
            a.stdLuma = obj.optDouble("stdLuma", 0.0);
            a.timestampSec = obj.optLong("timestampSec", 0L);
            a.sceneSharpness = obj.optDouble("sceneSharpness", 0.0);
            a.primaryFaceSharpness = obj.optDouble("primaryFaceSharpness", 0.0);
            a.primaryFaceCount = obj.optInt("primaryFaceCount", 0);
            a.primaryFaceCenterX = (float) obj.optDouble("primaryFaceCenterX", -1.0);
            a.primaryFaceCenterY = (float) obj.optDouble("primaryFaceCenterY", -1.0);
            a.minEyeOpenProb = (float) obj.optDouble("minEyeOpenProb", -1.0);
            a.avgSmileProb = (float) obj.optDouble("avgSmileProb", -1.0);
            JSONArray facesArr = obj.optJSONArray("faces");
            if (facesArr != null) {
                for (int i = 0; i < facesArr.length(); i++) {
                    JSONArray e = facesArr.optJSONArray(i);
                    if (e != null && e.length() >= 7) {
                        a.primaryFaces.add(new SmartCullMetrics.FaceBox(
                                (float) e.optDouble(0, 0.0),
                                (float) e.optDouble(1, 0.0),
                                (float) e.optDouble(2, 0.0),
                                (float) e.optDouble(3, 0.0),
                                (float) e.optDouble(4, 0.5),
                                (float) e.optDouble(5, 0.5),
                                (float) e.optDouble(6, -1.0)));
                    }
                }
            }
            return a;
        } catch (Exception e) {
            return null;
        }
    }

    public void saveLastTree(String uriString, String label) {
        prefs.edit()
                .putString(KEY_LAST_TREE_URI, uriString)
                .putString(KEY_LAST_TREE_LABEL, label)
                .apply();
    }

    public String getLastTreeUri() {
        return prefs.getString(KEY_LAST_TREE_URI, null);
    }

    public String getLastTreeLabel() {
        return prefs.getString(KEY_LAST_TREE_LABEL, null);
    }

    public TransferMode getTransferMode() {
        String v = prefs.getString(KEY_TRANSFER_MODE, TransferMode.ZERO_COPY.name());
        try {
            return TransferMode.valueOf(v);
        } catch (IllegalArgumentException e) {
            return TransferMode.ZERO_COPY;
        }
    }

    public void setTransferMode(TransferMode mode) {
        prefs.edit().putString(KEY_TRANSFER_MODE, mode.name()).apply();
    }

    public DispatchMode getDispatchMode() {
        String v = prefs.getString(KEY_DISPATCH_MODE, DispatchMode.LR_DIRECT.name());
        try {
            return DispatchMode.valueOf(v);
        } catch (IllegalArgumentException e) {
            return DispatchMode.LR_DIRECT;
        }
    }

    public void setDispatchMode(DispatchMode mode) {
        prefs.edit().putString(KEY_DISPATCH_MODE, mode.name()).apply();
    }

    public int getBatchSize() {
        return prefs.getInt(KEY_BATCH_SIZE, 10);
    }

    public void setBatchSize(int batchSize) {
        prefs.edit().putInt(KEY_BATCH_SIZE, batchSize).apply();
    }

    public boolean isSortAscending() {
        return prefs.getBoolean(KEY_SORT_ASC, true);
    }

    public void setSortAscending(boolean asc) {
        prefs.edit().putBoolean(KEY_SORT_ASC, asc).apply();
    }

    public SortField getSortField() {
        String v = prefs.getString(KEY_SORT_FIELD, SortField.NAME.name());
        try {
            return SortField.valueOf(v);
        } catch (IllegalArgumentException e) {
            return SortField.NAME;
        }
    }

    public void setSortField(SortField field) {
        prefs.edit().putString(KEY_SORT_FIELD, field.name()).apply();
    }

    public boolean isAutoAdvance() {
        return prefs.getBoolean(KEY_AUTO_ADVANCE, false);
    }

    public void setAutoAdvance(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_ADVANCE, enabled).apply();
    }

    public MouseSideAction getMouseSideAction() {
        String v = prefs.getString(KEY_MOUSE_SIDE_ACTION, MouseSideAction.PREV_NEXT.name());
        try {
            return MouseSideAction.valueOf(v);
        } catch (IllegalArgumentException e) {
            return MouseSideAction.PREV_NEXT;
        }
    }

    public void setMouseSideAction(MouseSideAction action) {
        prefs.edit().putString(KEY_MOUSE_SIDE_ACTION, action.name()).apply();
    }

    public boolean isShowHistogram() {
        return prefs.getBoolean(KEY_SHOW_HISTOGRAM, false);
    }

    public void setShowHistogram(boolean show) {
        prefs.edit().putBoolean(KEY_SHOW_HISTOGRAM, show).apply();
    }

    public boolean isBurstStacking() {
        return prefs.getBoolean(KEY_BURST_STACKING, false);
    }

    public void setBurstStacking(boolean enabled) {
        prefs.edit().putBoolean(KEY_BURST_STACKING, enabled).apply();
    }

    public boolean isPairRawJpg() {
        return prefs.getBoolean(KEY_PAIR_RAW_JPG, true);
    }

    public void setPairRawJpg(boolean enabled) {
        prefs.edit().putBoolean(KEY_PAIR_RAW_JPG, enabled).apply();
    }

    public boolean isHideRejected() {
        return prefs.getBoolean(KEY_HIDE_REJECTED, false);
    }

    public void setHideRejected(boolean enabled) {
        prefs.edit().putBoolean(KEY_HIDE_REJECTED, enabled).apply();
    }

    public boolean isShowFaceBoxes() {
        return prefs.getBoolean(KEY_SHOW_FACE_BOXES, false);
    }

    public void setShowFaceBoxes(boolean enabled) {
        prefs.edit().putBoolean(KEY_SHOW_FACE_BOXES, enabled).apply();
    }

    public boolean isShowFilmstrip() {
        return prefs.getBoolean(KEY_SHOW_FILMSTRIP, true);
    }

    public void setShowFilmstrip(boolean enabled) {
        prefs.edit().putBoolean(KEY_SHOW_FILMSTRIP, enabled).apply();
    }

    public String getLastExportFolder() {
        return prefs.getString(KEY_LAST_EXPORT_FOLDER, "");
    }

    public void setLastExportFolder(String folder) {
        prefs.edit().putString(KEY_LAST_EXPORT_FOLDER, folder != null ? folder : "").apply();
    }
}
