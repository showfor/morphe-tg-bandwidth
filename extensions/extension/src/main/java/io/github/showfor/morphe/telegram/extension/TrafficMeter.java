package io.github.showfor.morphe.telegram.extension;

import android.os.SystemClock;
import java.util.Locale;

public final class TrafficMeter {
    private static final int BUCKETS = 10; // 10 x 200ms = 2.0s sliding window
    private static final long BUCKET_MS = 200L;

    private static final long[] bucketTime = new long[BUCKETS];
    private static final long[] bucketBytes = new long[BUCKETS];

    private static volatile long sessionTotalBytes = 0L;
    private static volatile long activeVideoBytes = 0L;
    private static volatile long bufferedDurationUs = 0L;

    private TrafficMeter() {}

    public static synchronized void recordBytes(int bytes, boolean isVideoStream) {
        if (bytes <= 0) return;
        sessionTotalBytes += bytes;
        if (isVideoStream) {
            activeVideoBytes += bytes;
        }
        long nowSlot = SystemClock.elapsedRealtime() / BUCKET_MS;
        int idx = (int) (nowSlot % BUCKETS);
        if (bucketTime[idx] != nowSlot) {
            bucketTime[idx] = nowSlot;
            bucketBytes[idx] = bytes;
        } else {
            bucketBytes[idx] += bytes;
        }
    }

    public static synchronized long getCurrentSpeedBps() {
        long nowSlot = SystemClock.elapsedRealtime() / BUCKET_MS;
        long total = 0L;
        for (int i = 0; i < BUCKETS; i++) {
            long age = nowSlot - bucketTime[i];
            if (age >= 0 && age < BUCKETS) {
                total += bucketBytes[i];
            }
        }
        return (total * 1000L) / (BUCKETS * BUCKET_MS);
    }

    public static void setBufferedDurationUs(long us) {
        if (us >= 0L) {
            bufferedDurationUs = us;
        }
    }

    public static long getBufferedDurationUs() {
        return bufferedDurationUs;
    }

    public static double getBufferedSeconds() {
        return bufferedDurationUs / 1_000_000.0;
    }

    public static long getSessionTotalBytes() {
        return sessionTotalBytes;
    }

    public static long getActiveVideoBytes() {
        return activeVideoBytes;
    }

    public static void resetActiveVideo() {
        activeVideoBytes = 0L;
        bufferedDurationUs = 0L;
    }

    public static void resetSessionStats() {
        sessionTotalBytes = 0L;
        activeVideoBytes = 0L;
    }

    public static String formatSpeed(long bps) {
        if (bps < 1024L) {
            return bps + " B/s";
        } else if (bps < 1024L * 1024L) {
            return String.format(Locale.US, "%.0f KB/s", bps / 1024.0);
        } else {
            return String.format(Locale.US, "%.2f MB/s", bps / (1024.0 * 1024.0));
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        } else if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        } else {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
    }
}
