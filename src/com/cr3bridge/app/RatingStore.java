package com.cr3bridge.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persists per-file star ratings, selections, sent-to-LR badges, exported-JPG badges,
 * and AI Smart Culling results in SQLite (with one-time migration from SharedPreferences),
 * while keeping small app-level preferences in SharedPreferences.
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
    private static final String KEY_DB_MIGRATED_V1 = "db_migrated_v1";

    private static final String DB_NAME = "cr3_bridge.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE_STATE = "photo_state";
    private static final String COL_KEY = "persist_key";
    private static final String COL_RATING = "rating";
    private static final String COL_SELECTED = "selected";
    private static final String COL_SENT = "sent_to_lr";
    private static final String COL_EXPORTED = "exported_jpg";
    private static final String COL_AI_JSON = "ai_json";
    private static final String COL_UPDATED_AT = "updated_at";

    private static final class StateRow {
        int rating;
        boolean selected;
        boolean sentToLr;
        boolean exportedJpg;
        String aiJson;
    }

    private static final class StateDbHelper extends SQLiteOpenHelper {
        StateDbHelper(Context context) {
            super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_STATE + " ("
                    + COL_KEY + " TEXT PRIMARY KEY, "
                    + COL_RATING + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_SELECTED + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_SENT + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_EXPORTED + " INTEGER NOT NULL DEFAULT 0, "
                    + COL_AI_JSON + " TEXT, "
                    + COL_UPDATED_AT + " INTEGER NOT NULL DEFAULT 0)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            onCreate(db);
        }
    }

    private final SharedPreferences prefs;
    private final StateDbHelper dbHelper;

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
                    ContentValues cv = new ContentValues(7);
                    cv.put(COL_KEY, e.getKey());
                    cv.put(COL_RATING, r.rating);
                    cv.put(COL_SELECTED, r.selected ? 1 : 0);
                    cv.put(COL_SENT, r.sentToLr ? 1 : 0);
                    cv.put(COL_EXPORTED, r.exportedJpg ? 1 : 0);
                    if (r.aiJson != null) {
                        cv.put(COL_AI_JSON, r.aiJson);
                    } else {
                        cv.putNull(COL_AI_JSON);
                    }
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
        String[] cols = new String[]{COL_RATING, COL_SELECTED, COL_SENT, COL_EXPORTED, COL_AI_JSON};
        try (Cursor c = db.query(TABLE_STATE, cols, COL_KEY + " = ?",
                new String[]{item.getPersistKey()}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                applyCursorToItem(c, item, 0);
            }
        }
    }

    public void loadItemsStateBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        Map<String, StateRow> map = new HashMap<>();
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        String[] cols = new String[]{COL_KEY, COL_RATING, COL_SELECTED, COL_SENT, COL_EXPORTED, COL_AI_JSON};
        try (Cursor c = db.query(TABLE_STATE, cols, null, null, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String key = c.getString(0);
                    StateRow row = new StateRow();
                    row.rating = c.getInt(1);
                    row.selected = c.getInt(2) != 0;
                    row.sentToLr = c.getInt(3) != 0;
                    row.exportedJpg = c.getInt(4) != 0;
                    row.aiJson = c.isNull(5) ? null : c.getString(5);
                    map.put(key, row);
                }
            }
        }
        for (Cr3Item item : items) {
            StateRow row = map.get(item.getPersistKey());
            if (row != null) {
                item.rating = row.rating;
                item.selected = row.selected;
                item.sentToLr = row.sentToLr;
                item.exportedJpg = row.exportedJpg;
                if (row.aiJson != null && !row.aiJson.isEmpty()) {
                    item.smartAnalysis = deserializeAnalysis(row.aiJson);
                }
            }
        }
    }

    private static void applyCursorToItem(Cursor c, Cr3Item item, int offset) {
        item.rating = c.getInt(offset);
        item.selected = c.getInt(offset + 1) != 0;
        item.sentToLr = c.getInt(offset + 2) != 0;
        item.exportedJpg = c.getInt(offset + 3) != 0;
        if (!c.isNull(offset + 4)) {
            String aiJson = c.getString(offset + 4);
            if (aiJson != null && !aiJson.isEmpty()) {
                item.smartAnalysis = deserializeAnalysis(aiJson);
            }
        }
    }

    private void upsertItem(SQLiteDatabase db, Cr3Item item, long now) {
        ContentValues cv = new ContentValues(7);
        cv.put(COL_KEY, item.getPersistKey());
        cv.put(COL_RATING, item.rating);
        cv.put(COL_SELECTED, item.selected ? 1 : 0);
        cv.put(COL_SENT, item.sentToLr ? 1 : 0);
        cv.put(COL_EXPORTED, item.exportedJpg ? 1 : 0);
        if (item.smartAnalysis != null) {
            String encoded = serializeAnalysis(item.smartAnalysis);
            if (encoded != null) {
                cv.put(COL_AI_JSON, encoded);
            } else {
                cv.putNull(COL_AI_JSON);
            }
        } else {
            cv.putNull(COL_AI_JSON);
        }
        cv.put(COL_UPDATED_AT, now);
        db.insertWithOnConflict(TABLE_STATE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private void upsertBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        long now = System.currentTimeMillis();
        SQLiteDatabase db = dbHelper.getWritableDatabase();
        db.beginTransaction();
        try {
            for (Cr3Item item : items) {
                if (item != null) {
                    upsertItem(db, item, now);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void saveRating(Cr3Item item) {
        if (item == null) return;
        upsertItem(dbHelper.getWritableDatabase(), item, System.currentTimeMillis());
    }

    public void saveSelected(Cr3Item item) {
        if (item == null) return;
        upsertItem(dbHelper.getWritableDatabase(), item, System.currentTimeMillis());
    }

    public void saveSent(Cr3Item item) {
        if (item == null) return;
        upsertItem(dbHelper.getWritableDatabase(), item, System.currentTimeMillis());
    }

    public void saveSelectedBatch(List<Cr3Item> items) {
        upsertBatch(items);
    }

    public void saveRatingBatch(List<Cr3Item> items) {
        upsertBatch(items);
    }

    public void saveSentBatch(List<Cr3Item> items) {
        upsertBatch(items);
    }

    public void saveExportedJpgBatch(List<Cr3Item> items) {
        upsertBatch(items);
    }

    public void saveSmartAnalysisBatch(List<Cr3Item> items) {
        upsertBatch(items);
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
        SQLiteDatabase db = dbHelper.getWritableDatabase();
        return db.delete(TABLE_STATE, null, null);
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
}
