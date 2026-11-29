package com.termux.app.features.files;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import static org.junit.Assert.*;

public class FileRulesTest {
    @Test public void traversalRejected() {
        for (String path : new String[]{"/home/x", "home/../x", "home//x", "usr/./bin", "settings/", "unknown/x", "home/a/../../x"}) {
            try { FileRules.archivePath(path); fail(path); } catch (IOException expected) {}
        }
    }
    @Test public void validPaths() throws Exception {
        assertEquals("home/.termux/font.ttf", FileRules.archivePath("home/.termux/font.ttf"));
        assertEquals("usr/bin/sh", FileRules.archivePath("usr/bin/sh"));
    }
    @Test public void onlyKnownCacheLocationsAreSkipped() {
        for (String folder : new String[]{"home/.cache", "usr/tmp", "usr/var/cache"}) {
            assertTrue(folder, FileRules.skipContents(folder, true));
            assertFalse(folder, FileRules.skipContents(folder, false));
        }
        for (String folder : new String[]{"home/tmp", "home/cache", "home/project/src/cache", "home/node_modules/tmp",
            "home/site/core/cache", "home/.cache/pip", "usr/var/cache/apt", "usr/lib/tmp", "home/cache-notes"})
            assertFalse(folder, FileRules.skipContents(folder, true));
    }
    @Test public void restoreConflicts() {
        int[] disk = {FileRules.NONE, FileRules.FILE, FileRules.DIRECTORY, FileRules.LINK, FileRules.OTHER};
        for (int type : disk) {
            // A folder merges only into a folder; a file or link replaces anything but a folder.
            assertEquals(type == FileRules.NONE || type == FileRules.DIRECTORY, FileRules.restoreConflict(FileRules.DIRECTORY, type) == null);
            assertEquals(type != FileRules.DIRECTORY, FileRules.restoreConflict(FileRules.FILE, type) == null);
            assertEquals(type != FileRules.DIRECTORY, FileRules.restoreConflict(FileRules.LINK, type) == null);
        }
    }
    @Test public void ownerWriteNeedsWriteAndSearch() {
        assertTrue(FileRules.ownerCanWrite(0700));
        assertTrue(FileRules.ownerCanWrite(0300));
        assertFalse(FileRules.ownerCanWrite(0555));
        assertFalse(FileRules.ownerCanWrite(0600));
        assertFalse(FileRules.ownerCanWrite(0077));
    }
    @Test public void recursiveCopyRejected() throws Exception {
        try { FileRules.destination(new File("/tmp/source"), new File("/tmp/source/child")); fail(); }
        catch (IOException expected) {}
        FileRules.destination(new File("/tmp/source"), new File("/tmp/source-other"));
    }
}
