package com.termux.app.features.system.monitor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class DiskUsageWalkerTest {

    /** An in-memory file tree. A path can be an alias of another one, like /data/data and /data/user/0. */
    private static final class FakeFileSystem implements DiskUsageWalker.FileSystem {
        final Map<String, DiskUsageWalker.Node> nodes = new HashMap<>();
        final Map<String, List<String>> children = new LinkedHashMap<>();
        final Map<String, String> aliases = new HashMap<>();
        final List<String> listed = new ArrayList<>();
        private long nextInode = 1;
        @Nullable Runnable onList;

        void dir(String path) {
            nodes.put(path, new DiskUsageWalker.Node(4096, true, 1, nextInode++));
            children.put(path, new ArrayList<>());
            addToParent(path);
        }

        void file(String path, long bytes) {
            nodes.put(path, new DiskUsageWalker.Node(bytes, false, 1, nextInode++));
            addToParent(path);
        }

        private void addToParent(String path) {
            int slash = path.lastIndexOf('/');
            List<String> parent = children.get(path.substring(0, slash));
            if (parent != null) parent.add(path.substring(slash + 1));
        }

        private String resolve(String path) {
            for (Map.Entry<String, String> alias : aliases.entrySet()) {
                if (path.equals(alias.getKey()) || path.startsWith(alias.getKey() + "/"))
                    return alias.getValue() + path.substring(alias.getKey().length());
            }
            return path;
        }

        @Nullable
        @Override
        public DiskUsageWalker.Node lstat(@NonNull String path) {
            return nodes.get(resolve(path));
        }

        @Nullable
        @Override
        public String[] list(@NonNull String path) {
            listed.add(resolve(path));
            if (onList != null) onList.run();
            List<String> names = children.get(resolve(path));
            return names == null ? null : names.toArray(new String[0]);
        }
    }

    private static FakeFileSystem appData() {
        FakeFileSystem fs = new FakeFileSystem();
        fs.dir("/data/user/0/app");
        fs.file("/data/user/0/app/shared_prefs.xml", 100);
        fs.dir("/data/user/0/app/files");
        fs.dir("/data/user/0/app/files/usr");
        fs.file("/data/user/0/app/files/usr/bash", 1000);
        fs.dir("/data/user/0/app/files/usr/lib");
        fs.file("/data/user/0/app/files/usr/lib/libc.so", 2000);
        fs.dir("/data/user/0/app/files/home");
        fs.file("/data/user/0/app/files/home/notes.txt", 300);
        fs.dir("/data/user/0/app/cache");
        fs.file("/data/user/0/app/cache/c", 50);
        // The constants use /data/data, the package info gives /data/user/0 as the data directory.
        fs.aliases.put("/data/data/app", "/data/user/0/app");
        return fs;
    }

    @Test
    public void testOneWalkAttributesByDirectory() throws Exception {
        FakeFileSystem fs = appData();
        DiskUsageWalker.Usage usage = DiskUsageWalker.walk(fs, "/data/user/0/app",
            "/data/data/app/files/usr", "/data/data/app/files/home");
        Assert.assertEquals(4096 * 2 + 1000 + 2000, usage.prefix);
        Assert.assertEquals(4096 + 300, usage.home);
        // The data dir, files, cache and their files.
        Assert.assertEquals(4096 * 3 + 100 + 50, usage.other);
        // Every directory is listed once: $PREFIX and $HOME are not walked a second time.
        Assert.assertEquals(6, fs.listed.size());
        Assert.assertEquals(fs.listed.size(), new HashSet<>(fs.listed).size());
    }

    @Test
    public void testDirectoriesOutsideOfTheDataDirAreWalkedOnTheirOwn() throws Exception {
        FakeFileSystem fs = appData();
        fs.dir("/elsewhere");
        fs.dir("/elsewhere/home");
        fs.file("/elsewhere/home/a", 10);
        DiskUsageWalker.Usage usage = DiskUsageWalker.walk(fs, "/data/user/0/app",
            "/data/data/app/files/usr", "/elsewhere/home");
        Assert.assertEquals(4096 + 10, usage.home);
        // The home in the data dir is then other app data.
        Assert.assertEquals(4096 * 4 + 100 + 50 + 300, usage.other);
    }

    @Test
    public void testMissingDirectories() throws Exception {
        FakeFileSystem fs = appData();
        DiskUsageWalker.Usage usage = DiskUsageWalker.walk(fs, null, "/data/data/app/files/usr", "/nope");
        Assert.assertEquals(4096 * 2 + 1000 + 2000, usage.prefix);
        Assert.assertEquals(-1, usage.home);
        Assert.assertEquals(-1, usage.other);
    }

    @Test
    public void testInterruptStopsTheWalk() {
        FakeFileSystem fs = appData();
        fs.onList = () -> Thread.currentThread().interrupt();
        try {
            DiskUsageWalker.walk(fs, "/data/user/0/app", "/data/data/app/files/usr", "/data/data/app/files/home");
            Assert.fail("The walk went on after an interrupt");
        } catch (InterruptedException expected) {
            // Stopped before the next directory.
            Assert.assertEquals(1, fs.listed.size());
        } finally {
            Thread.interrupted();
        }
    }
}
