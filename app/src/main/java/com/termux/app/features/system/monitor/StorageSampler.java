package com.termux.app.features.system.monitor;

import android.content.Context;
import android.os.Environment;
import android.os.StatFs;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.termux.shared.termux.TermuxConstants;

import java.io.File;

/** Reads the storage values shown by {@link SystemMonitorActivity}. Walking directories is slow, so call it rarely. */
@WorkerThread
final class StorageSampler {

    static final class Snapshot {
        /** Free and total bytes of the partition of the app data, or -1. */
        long dataFree = -1, dataTotal = -1;
        /** Free and total bytes of the shared storage, or -1. */
        long sharedFree = -1, sharedTotal = -1;
        /** The disk use of $PREFIX, $HOME and the other files of the app, or -1 if it could not be read. */
        long prefixSize = -1, homeSize = -1, otherAppDataSize = -1;
    }

    private StorageSampler() {}

    /**
     * Read the storage values.
     *
     * @throws InterruptedException if the thread was interrupted, like when the monitor closed.
     */
    @NonNull
    static Snapshot sample(@NonNull Context context) throws InterruptedException {
        Snapshot snapshot = new Snapshot();

        long[] data = getFilesystemSize(context.getFilesDir());
        snapshot.dataFree = data[0];
        snapshot.dataTotal = data[1];

        long[] shared = getFilesystemSize(Environment.getExternalStorageDirectory());
        snapshot.sharedFree = shared[0];
        snapshot.sharedTotal = shared[1];

        // One walk of the data directory, which has $PREFIX and $HOME in it.
        DiskUsageWalker.Usage usage = DiskUsageWalker.walk(FILE_SYSTEM, context.getApplicationInfo().dataDir,
            TermuxConstants.TERMUX_PREFIX_DIR_PATH, TermuxConstants.TERMUX_HOME_DIR_PATH);
        snapshot.prefixSize = usage.prefix;
        snapshot.homeSize = usage.home;
        snapshot.otherAppDataSize = usage.other;
        return snapshot;
    }

    /** Returns {free, total} bytes of the filesystem of {@code file}, or {-1, -1}. */
    @NonNull
    private static long[] getFilesystemSize(@Nullable File file) {
        if (file == null) return new long[]{-1, -1};
        try {
            StatFs statFs = new StatFs(file.getAbsolutePath());
            return new long[]{statFs.getAvailableBytes(), statFs.getTotalBytes()};
        } catch (IllegalArgumentException e) {
            return new long[]{-1, -1};
        }
    }

    /** The real file system for {@link DiskUsageWalker}, which does not follow symbolic links. */
    private static final DiskUsageWalker.FileSystem FILE_SYSTEM = new DiskUsageWalker.FileSystem() {
        @Nullable
        @Override
        public DiskUsageWalker.Node lstat(@NonNull String path) {
            try {
                StructStat stat = Os.lstat(path);
                return new DiskUsageWalker.Node(stat.st_blocks * 512, OsConstants.S_ISDIR(stat.st_mode), stat.st_dev, stat.st_ino);
            } catch (ErrnoException e) {
                return null;
            }
        }

        @Nullable
        @Override
        public String[] list(@NonNull String path) {
            return new File(path).list();
        }
    };

}
