package com.cr3bridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Packages selected CR3 items into properly typed image/* intents with complete ClipData
 * and explicit URI read permissions for Adobe Lightroom Mobile (com.adobe.lrmobile).
 */
public final class LightroomSender {

    public static final String LR_PACKAGE = "com.adobe.lrmobile";
    private static final String STAGE_DIR_NAME = "lr_stage";

    public interface StageProgressCallback {
        void onProgress(int completed, int total, String fileName);
    }

    private LightroomSender() {
    }

    public static boolean isLightroomInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(LR_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    public static File getStageDir(Context context) {
        File dir = new File(context.getCacheDir(), STAGE_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static long getCacheSizeBytes(Context context) {
        File dir = new File(context.getCacheDir(), STAGE_DIR_NAME);
        if (!dir.exists()) return 0L;
        long total = 0L;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) total += f.length();
            }
        }
        return total;
    }

    public static void clearCache(Context context) {
        File dir = new File(context.getCacheDir(), STAGE_DIR_NAME);
        if (!dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    public static ArrayList<Uri> prepareBatchUris(
            Context context,
            List<Cr3Item> batchItems,
            RatingStore.TransferMode transferMode,
            StageProgressCallback progressCallback) throws IOException {

        ArrayList<Uri> uris = new ArrayList<>(batchItems.size());
        if (transferMode == RatingStore.TransferMode.ZERO_COPY) {
            for (int i = 0; i < batchItems.size(); i++) {
                Cr3Item item = batchItems.get(i);
                uris.add(Cr3BridgeProvider.registerSaf(item.safUri, item.displayName, item.fileSize));
                if (progressCallback != null) {
                    progressCallback.onProgress(i + 1, batchItems.size(), item.displayName);
                }
            }
            return uris;
        }

        // CACHE_COPY: clear older staged batch first so cache never bloats across batches
        clearCache(context);
        File stageDir = getStageDir(context);
        ContentResolver resolver = context.getContentResolver();
        byte[] buffer = new byte[256 * 1024];

        for (int i = 0; i < batchItems.size(); i++) {
            Cr3Item item = batchItems.get(i);
            if (progressCallback != null) {
                progressCallback.onProgress(i, batchItems.size(), item.displayName);
            }
            File outFile = new File(stageDir, i + "_" + sanitizeFilename(item.displayName));
            try (InputStream in = resolver.openInputStream(item.safUri);
                 FileOutputStream out = new FileOutputStream(outFile)) {
                if (in == null) {
                    throw new IOException("Cannot open input stream for " + item.displayName);
                }
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                }
            }
            uris.add(Cr3BridgeProvider.registerFile(outFile, item.displayName, outFile.length()));
            if (progressCallback != null) {
                progressCallback.onProgress(i + 1, batchItems.size(), item.displayName);
            }
        }
        return uris;
    }

    public static void sendUris(
            Activity activity,
            ArrayList<Uri> uris,
            RatingStore.DispatchMode dispatchMode) {
        if (uris == null || uris.isEmpty()) return;

        Intent intent;
        if (uris.size() == 1) {
            intent = new Intent(Intent.ACTION_SEND);
            intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }

        // Lightroom's Android manifest filters SEND / SEND_MULTIPLE on image/*
        intent.setType("image/*");

        ClipData clipData = ClipData.newRawUri("CR3", uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
            clipData.addItem(new ClipData.Item(uris.get(i)));
        }
        intent.setClipData(clipData);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);

        boolean lrInstalled = isLightroomInstalled(activity);
        if (lrInstalled && (dispatchMode == RatingStore.DispatchMode.LR_DIRECT
                || dispatchMode == RatingStore.DispatchMode.SINGLE_QUEUE)) {
            for (Uri u : uris) {
                activity.grantUriPermission(LR_PACKAGE, u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            intent.setPackage(LR_PACKAGE);
            activity.startActivity(intent);
        } else {
            Intent chooser = Intent.createChooser(intent, "選擇 Lightroom 或修圖 App");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(chooser);
        }
    }

    private static String sanitizeFilename(String name) {
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
