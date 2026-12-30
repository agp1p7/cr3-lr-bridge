package com.cr3bridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Persists per-file star ratings, selections, sent-to-LR badges, AI Smart Culling results,
 * and user transfer/culling preferences with batch Editor support.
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

    private final SharedPreferences prefs;

    public RatingStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public void loadItemState(Cr3Item item) {
        String key = item.getPersistKey();
        item.rating = prefs.getInt("r_" + key, 0);
        item.selected = prefs.getBoolean("s_" + key, false);
        item.sentToLr = prefs.getBoolean("lr_" + key, false);
        item.exportedJpg = prefs.getBoolean("jpg_" + key, false);

        String aiJson = prefs.getString("ai_" + key, null);
        if (aiJson != null && !aiJson.isEmpty()) {
            item.smartAnalysis = deserializeAnalysis(aiJson);
        }
    }

    public void saveRating(Cr3Item item) {
        prefs.edit().putInt("r_" + item.getPersistKey(), item.rating).apply();
    }

    public void saveSelected(Cr3Item item) {
        prefs.edit().putBoolean("s_" + item.getPersistKey(), item.selected).apply();
    }

    public void saveSent(Cr3Item item) {
        prefs.edit().putBoolean("lr_" + item.getPersistKey(), item.sentToLr).apply();
    }

    public void saveSelectedBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        SharedPreferences.Editor editor = prefs.edit();
        for (Cr3Item item : items) {
            editor.putBoolean("s_" + item.getPersistKey(), item.selected);
        }
        editor.apply();
    }

    public void saveRatingBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        SharedPreferences.Editor editor = prefs.edit();
        for (Cr3Item item : items) {
            editor.putInt("r_" + item.getPersistKey(), item.rating);
        }
        editor.apply();
    }

    public void saveSentBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        SharedPreferences.Editor editor = prefs.edit();
        for (Cr3Item item : items) {
            editor.putBoolean("lr_" + item.getPersistKey(), item.sentToLr);
        }
        editor.apply();
    }

    public void saveExportedJpgBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        SharedPreferences.Editor editor = prefs.edit();
        for (Cr3Item item : items) {
            editor.putBoolean("jpg_" + item.getPersistKey(), item.exportedJpg);
        }
        editor.apply();
    }

    public int getHistoryKeyCount() {
        int count = 0;
        Map<String, ?> all = prefs.getAll();
        for (String k : all.keySet()) {
            if (isHistoryKey(k)) count++;
        }
        return count;
    }

    public int clearAllPhotoHistory() {
        Map<String, ?> all = prefs.getAll();
        List<String> toRemove = new ArrayList<>();
        for (String k : all.keySet()) {
            if (isHistoryKey(k)) {
                toRemove.add(k);
            }
        }
        if (toRemove.isEmpty()) return 0;
        SharedPreferences.Editor editor = prefs.edit();
        for (String k : toRemove) {
            editor.remove(k);
        }
        editor.apply();
        return toRemove.size();
    }

    private static boolean isHistoryKey(String k) {
        return k.startsWith("r_")
                || k.startsWith("s_")
                || k.startsWith("lr_")
                || k.startsWith("ai_")
                || k.startsWith("jpg_");
    }

    public void saveSmartAnalysisBatch(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) return;
        SharedPreferences.Editor editor = prefs.edit();
        for (Cr3Item item : items) {
            if (item.smartAnalysis == null) continue;
            String encoded = serializeAnalysis(item.smartAnalysis);
            if (encoded != null) {
                editor.putString("ai_" + item.getPersistKey(), encoded);
            }
        }
        editor.apply();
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
}
