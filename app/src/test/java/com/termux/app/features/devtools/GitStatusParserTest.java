package com.termux.app.features.devtools;

import org.junit.Assert;
import org.junit.Test;

public class GitStatusParserTest {

    /** Output of {@code git status --porcelain=v2 -b -z}: records end with NUL. */
    private static final String OUTPUT =
        "# branch.oid abc123def456\0"
        + "# branch.head main\0"
        + "# branch.upstream origin/main\0"
        + "# branch.ab +2 -1\0"
        + "1 M. N... 100644 100644 100644 abc123 abc123 src/Main.java\0"
        + "1 .M N... 100644 100644 100644 abc123 abc123 src/Other.java\0"
        + "1 MM N... 100644 100644 100644 abc123 abc123 src/Both.java\0"
        + "2 R. N... 100644 100644 100644 abc123 abc123 R100 src/New.java\0src/Old.java\0"
        + "? src/Untracked.java\0"
        + "! src/Ignored.java\0";

    @Test
    public void testBranchHeader() {
        GitStatusParser.Status status = GitStatusParser.parse(OUTPUT);
        Assert.assertEquals("abc123def456", status.branchOid);
        Assert.assertEquals("main", status.branchHead);
        Assert.assertEquals("origin/main", status.upstream);
        Assert.assertEquals(2, status.ahead);
        Assert.assertEquals(1, status.behind);
        Assert.assertEquals("main ↑2 ↓1", status.describeBranch());
    }

    @Test
    public void testEntries() {
        GitStatusParser.Status status = GitStatusParser.parse(OUTPUT);
        Assert.assertEquals(6, status.entries.size());

        Assert.assertEquals(3, status.staged().size());
        Assert.assertEquals(2, status.unstaged().size());
        Assert.assertEquals(1, status.untracked().size());
        Assert.assertTrue(status.conflicted().isEmpty());

        // Rename keeps the original path, which is the next NUL-terminated field.
        GitStatusParser.Entry rename = null;
        for (GitStatusParser.Entry e : status.entries) {
            if ("src/New.java".equals(e.path)) rename = e;
        }
        Assert.assertNotNull(rename);
        Assert.assertEquals("src/Old.java", rename.origPath);
        Assert.assertTrue(rename.isStaged());
        Assert.assertFalse(rename.isUnstaged());

        // Untracked entries are neither staged nor unstaged.
        GitStatusParser.Entry untracked = status.untracked().get(0);
        Assert.assertEquals("src/Untracked.java", untracked.path);
        Assert.assertFalse(untracked.isStaged());
        Assert.assertFalse(untracked.isUnstaged());
    }

    @Test
    public void testPathsAreTakenAsTheyAre() {
        // With -z git does not quote paths, so non-ASCII names, spaces, quotes and even newlines
        // come through unchanged and can be passed back to git add or git diff.
        GitStatusParser.Status status = GitStatusParser.parse(
            "# branch.head main\0"
            + "? café.txt\0"
            + "1 .M N... 100644 100644 100644 abc abc dir with space/\"quoted\" name.txt\0"
            + "1 .M N... 100644 100644 100644 abc abc line\nbreak.txt\0"
            + "2 R. N... 100644 100644 100644 abc abc R100 möved.txt\0move.txt\0");
        Assert.assertEquals(4, status.entries.size());
        Assert.assertEquals("café.txt", status.entries.get(0).path);
        Assert.assertEquals("dir with space/\"quoted\" name.txt", status.entries.get(1).path);
        Assert.assertEquals("line\nbreak.txt", status.entries.get(2).path);
        Assert.assertEquals("möved.txt", status.entries.get(3).path);
        Assert.assertEquals("move.txt", status.entries.get(3).origPath);
    }

    @Test
    public void testMergeConflicts() {
        GitStatusParser.Status status = GitStatusParser.parse(
            "# branch.head main\0"
            + "u UU N... 100644 100644 100644 100644 h1 h2 h3 src/Both changed.java\0"
            + "u DU N... 100644 000000 100644 100644 h1 h2 h3 deleted-by-us.txt\0"
            + "1 M. N... 100644 100644 100644 abc abc clean.txt\0");
        Assert.assertEquals(2, status.conflicted().size());
        GitStatusParser.Entry conflict = status.conflicted().get(0);
        Assert.assertEquals("src/Both changed.java", conflict.path);
        Assert.assertEquals("UU", conflict.xy);
        Assert.assertTrue(conflict.conflict);
        // A conflict is shown only as a conflict, not also as staged or unstaged.
        Assert.assertFalse(conflict.isStaged());
        Assert.assertFalse(conflict.isUnstaged());
        Assert.assertEquals(1, status.staged().size());
        Assert.assertEquals("clean.txt", status.staged().get(0).path);
        Assert.assertTrue(status.unstaged().isEmpty());
    }

    @Test
    public void testDetachedHeadAndInitialCommit() {
        GitStatusParser.Status status = GitStatusParser.parse(
            "# branch.oid (initial)\0# branch.head (detached)\0");
        Assert.assertEquals("(initial)", status.branchOid);
        Assert.assertEquals("(detached)", status.branchHead);
        Assert.assertEquals(0, status.ahead);
        Assert.assertTrue(status.entries.isEmpty());
    }

    @Test
    public void testMalformedInputDoesNotThrow() {
        GitStatusParser.Status status = GitStatusParser.parse(null);
        Assert.assertTrue(status.entries.isEmpty());
        status = GitStatusParser.parse("garbage\0" + "1 X\0" + "2 Y a b\0" + "? \0" + "u UU short\0");
        Assert.assertTrue(status.entries.isEmpty());
        // A rename cut off before its original path still parses.
        status = GitStatusParser.parse("2 R. N... 100644 100644 100644 abc abc R100 new.txt");
        Assert.assertEquals(1, status.entries.size());
        Assert.assertNull(status.entries.get(0).origPath);
    }
}
