package com.cr3bridge.app;

import android.net.Uri;

import java.util.Locale;

/**
 * Represents one camera image (Canon .CR3/.CR2, Sony .ARW, Nikon .NEF/.NRW,
 * Fujifilm .RAF, Adobe/Leica/Ricoh .DNG, Olympus .ORF, Panasonic .RW2, .JPG/.JPEG, .HIF/.HEIF)
 * found via Android Storage Access Framework (SAF).
 */
public final class Cr3Item {

    public enum MediaKind {
        CR3, CR2, ARW, NEF, RAF, DNG, ORF, RW2, JPG, HIF
    }

    public final Uri safUri;
    public final String displayName;
    public final long fileSize;
    public final long lastModified;
    public final MediaKind mediaKind;

    public volatile Cr3Parser.Cr3Metadata metadata;
    public volatile boolean metaLoaded = false;
    public volatile SmartCullMetrics.PhotoAnalysis smartAnalysis;

    public int rating = 0; // 0..5
    public boolean selected = false;
    public boolean rejected = false;
    public int userRotationDeg = 0; // 0, 90, 180, 270 clockwise
    public boolean sentToLr = false;
    public boolean exportedJpg = false;

    // Optional paired sidecar JPG from RAW+JPG shooting
    public Uri pairedJpgUri;
    public String pairedJpgName;
    public long pairedJpgSize;

    public Cr3Item(Uri safUri, String displayName, long fileSize, long lastModified) {
        this.safUri = safUri;
        this.displayName = displayName;
        this.fileSize = fileSize;
        this.lastModified = lastModified;
        MediaKind detected = detectMediaKind(displayName);
        this.mediaKind = detected != null ? detected : MediaKind.CR3;
    }

    public boolean hasPairedJpg() {
        return pairedJpgUri != null;
    }

    public boolean isRawKind() {
        return mediaKind != MediaKind.JPG && mediaKind != MediaKind.HIF;
    }

    public String getBaseNameLower() {
        if (displayName == null) return "";
        int dot = displayName.lastIndexOf('.');
        String base = dot > 0 ? displayName.substring(0, dot) : displayName;
        return base.toLowerCase(Locale.US);
    }

    public static MediaKind detectMediaKind(String name) {
        if (name == null) return null;
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".cr3")) return MediaKind.CR3;
        if (lower.endsWith(".cr2")) return MediaKind.CR2;
        if (lower.endsWith(".arw")) return MediaKind.ARW;
        if (lower.endsWith(".nef") || lower.endsWith(".nrw")) return MediaKind.NEF;
        if (lower.endsWith(".raf")) return MediaKind.RAF;
        if (lower.endsWith(".dng")) return MediaKind.DNG;
        if (lower.endsWith(".orf")) return MediaKind.ORF;
        if (lower.endsWith(".rw2")) return MediaKind.RW2;
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return MediaKind.JPG;
        if (lower.endsWith(".hif") || lower.endsWith(".heif") || lower.endsWith(".heic")) return MediaKind.HIF;
        return null;
    }

    public String getPersistKey() {
        return displayName + "|" + fileSize;
    }

    public String getFormattedSizeMb() {
        double mb = fileSize / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.1f MB", mb);
    }

    public String getStarString() {
        if (rating <= 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rating; i++) {
            sb.append('★');
        }
        return sb.toString();
    }

    public boolean isSmartRecommended() {
        if (smartAnalysis == null) return false;
        return smartAnalysis.verdict == SmartCullMetrics.CullVerdict.BURST_BEST
                || smartAnalysis.verdict == SmartCullMetrics.CullVerdict.RECOMMENDED;
    }

    public boolean isSmartFlagged() {
        if (smartAnalysis == null) return false;
        return smartAnalysis.verdict == SmartCullMetrics.CullVerdict.CLOSED_EYES
                || smartAnalysis.verdict == SmartCullMetrics.CullVerdict.BLURRY
                || smartAnalysis.verdict == SmartCullMetrics.CullVerdict.EXPOSURE_BAD;
    }
}
