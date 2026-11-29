package com.termux.app.features.system.monitor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Gets the disk use of the app data, like {@code du}, split into $PREFIX, $HOME and the rest, in
 * one walk of the data directory. $PREFIX and $HOME are found by their device and inode, not by
 * their path, since the data directory has more than one path, like /data/data/<package> and
 * /data/user/0/<package>. Symbolic links are not followed.
 *
 * The walk stops when the thread is interrupted, so it can be cancelled. The file system is
 * passed in, so this has no Android classes and can be tested on the JVM.
 */
final class DiskUsageWalker {

    /** The file system calls of the walk. */
    interface FileSystem {
        /** {@code lstat()} of {@code path}, or {@code null} if it does not exist or can't be read. */
        @Nullable
        Node lstat(@NonNull String path);

        /** The names in the directory {@code path}, or {@code null} if it can't be read. */
        @Nullable
        String[] list(@NonNull String path);
    }

    /** What the walk needs to know of a file. */
    static final class Node {
        /** The disk use in bytes, from the number of allocated blocks. */
        final long bytes;
        final boolean directory;
        final long device, inode;

        Node(long bytes, boolean directory, long device, long inode) {
            this.bytes = bytes;
            this.directory = directory;
            this.device = device;
            this.inode = inode;
        }

        boolean isSameFile(@Nullable Node other) {
            return other != null && device == other.device && inode == other.inode;
        }
    }

    /** The disk use in bytes, or -1 for a directory that does not exist. */
    static final class Usage {
        long prefix = -1, home = -1;
        /** Everything in the data directory outside of $PREFIX and $HOME. */
        long other = -1;
    }

    private static final int OTHER = 0, PREFIX = 1, HOME = 2;

    private DiskUsageWalker() {}

    /**
     * Walk {@code dataDir} once. If $PREFIX or $HOME is not inside of it, or there is no data
     * directory, that directory is walked on its own.
     *
     * @throws InterruptedException if the thread was interrupted, checked once per directory.
     */
    @NonNull
    static Usage walk(@NonNull FileSystem fs, @Nullable String dataDir, @NonNull String prefixDir,
                      @NonNull String homeDir) throws InterruptedException {
        Usage usage = new Usage();
        Node prefix = fs.lstat(prefixDir);
        Node home = fs.lstat(homeDir);
        long[] totals = new long[3];
        boolean[] found = new boolean[3];

        Node data = dataDir != null ? fs.lstat(dataDir) : null;
        if (data != null) {
            walkTree(fs, dataDir, data, classify(data, prefix, home, OTHER), prefix, home, totals, found);
            usage.other = totals[OTHER];
        }
        if (prefix != null && !found[PREFIX]) walkTree(fs, prefixDir, prefix, PREFIX, null, null, totals, found);
        if (home != null && !found[HOME]) walkTree(fs, homeDir, home, HOME, null, null, totals, found);
        if (prefix != null) usage.prefix = totals[PREFIX];
        if (home != null) usage.home = totals[HOME];
        return usage;
    }

    private static int classify(@NonNull Node node, @Nullable Node prefix, @Nullable Node home, int parentBucket) {
        if (!node.directory) return parentBucket;
        if (node.isSameFile(prefix)) return PREFIX;
        if (node.isSameFile(home)) return HOME;
        return parentBucket;
    }

    /** Add the disk use of the tree at {@code rootPath} to {@code totals}, by bucket. */
    private static void walkTree(@NonNull FileSystem fs, @NonNull String rootPath, @NonNull Node root, int rootBucket,
                                 @Nullable Node prefix, @Nullable Node home, long[] totals, boolean[] found)
        throws InterruptedException {
        totals[rootBucket] += root.bytes;
        found[rootBucket] = true;
        if (!root.directory) return;

        Deque<String> pendingPaths = new ArrayDeque<>();
        Deque<Integer> pendingBuckets = new ArrayDeque<>();
        pendingPaths.add(rootPath);
        pendingBuckets.add(rootBucket);
        while (!pendingPaths.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String dir = pendingPaths.poll();
            int bucket = pendingBuckets.poll();
            String[] names = fs.list(dir);
            if (names == null) continue;
            for (String name : names) {
                String path = dir.endsWith("/") ? dir + name : dir + "/" + name;
                Node node = fs.lstat(path);
                if (node == null) continue; // Removed while walking, or not accessible.
                int childBucket = classify(node, prefix, home, bucket);
                totals[childBucket] += node.bytes;
                if (childBucket != bucket) found[childBucket] = true;
                if (node.directory) {
                    pendingPaths.add(path);
                    pendingBuckets.add(childBucket);
                }
            }
        }
    }
}
