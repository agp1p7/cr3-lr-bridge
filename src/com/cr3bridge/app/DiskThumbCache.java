package com.cr3bridge.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded LRU disk cache for grid thumbnails (cacheDir/thumbs/), keyed by SHA-256 of persistKey.
 * Reopening a previously browsed SD card loads thumbnails near-instantly without SAF round-trips.
 */
public final class DiskThumbCache {

    private static final long MAX_BYTES = 200L * 1024L * 1024L;
    private static final long TRIM_TARGET_BYTES = 160L * 1024L * 1024L;
    private static final int TRIM_INTERVAL_WRITES = 40;

    private final File cacheDir;
    private final AtomicInteger writeCount = new AtomicInteger(0);

    public DiskThumbCache(Context context) {
        this.cacheDir = new File(context.getApplicationContext().getCacheDir(), "thumbs");
        if (!this.cacheDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            this.cacheDir.mkdirs();
        }
    }

    public Bitmap get(String persistKey) {
        if (persistKey == null || persistKey.isEmpty()) return null;
        File f = fileForKey(persistKey);
        if (!f.exists() || f.length() <= 0) return null;
        try {
            //noinspection ResultOfMethodCallIgnored
            f.setLastModified(System.currentTimeMillis());
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void put(String persistKey, Bitmap bitmap) {
        if (persistKey == null || persistKey.isEmpty() || bitmap == null || bitmap.isRecycled()) {
            return;
        }
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            return;
        }
        File target = fileForKey(persistKey);
        File tmp = new File(cacheDir, target.getName() + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, fos);
                fos.flush();
            }
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            } else if (writeCount.incrementAndGet() % TRIM_INTERVAL_WRITES == 0) {
                trimIfNeeded();
            }
        } catch (Throwable ignored) {
            if (tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    public long getCacheSizeBytes() {
        File[] files = cacheDir.listFiles();
        if (files == null) return 0L;
        long total = 0L;
        for (File f : files) {
            if (f.isFile()) total += f.length();
        }
        return total;
    }

    public void clear() {
        File[] files = cacheDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private synchronized void trimIfNeeded() {
        File[] files = cacheDir.listFiles();
        if (files == null || files.length == 0) return;

        long total = 0L;
        for (File f : files) {
            if (f.isFile()) total += f.length();
        }
        if (total <= MAX_BYTES) return;

        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });

        for (File f : files) {
            if (total <= TRIM_TARGET_BYTES) break;
            if (!f.isFile()) continue;
            long len = f.length();
            if (f.delete()) {
                total -= len;
            }
        }
    }

    private File fileForKey(String persistKey) {
        return new File(cacheDir, sha256Prefix(persistKey) + ".jpg");
    }

    private static String sha256Prefix(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
