package com.termux.app.features.devtools;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class GitCommandsTest {

    @Test
    public void testStatusArgv() {
        Assert.assertEquals(
            Arrays.asList("git", "-C", "/home/repo", "-c", "core.quotePath=false",
                "status", "--porcelain=v2", "-b", "-z"),
            GitCommands.status("/home/repo"));
    }

    @Test
    public void testLogFormatMatchesParser() {
        // The log format must produce the separators GitLogParser expects.
        Assert.assertTrue(GitCommands.LOG_FORMAT.contains("%x1f"));
        Assert.assertTrue(GitCommands.LOG_FORMAT.contains("%x1e"));
    }

    @Test
    public void testBranchFormatMatchesParser() {
        Assert.assertTrue(GitCommands.BRANCH_FORMAT.contains("%x1f"));
    }

    @Test
    public void testStageUsesEndOfOptions() {
        // "--" keeps paths starting with "-" from being parsed as flags.
        Assert.assertEquals(
            Arrays.asList("git", "-C", "/r", "add", "--", "-evil.java"),
            GitCommands.stage("/r", Collections.singletonList("-evil.java")));
    }

    @Test
    public void testCloneEndsOptionsBeforeTheUrl() {
        Assert.assertEquals(
            Arrays.asList("git", "clone", "--", "https://example.com/r.git", "/home/r"),
            GitCommands.clone("https://example.com/r.git", "/home/r"));
        // Even if it got through, after "--" an option-like URL is only a (bad) repository name.
        Assert.assertEquals("'git' 'clone' '--' '--upload-pack=touch /tmp/x' '/home/r'",
            GitCommands.toShellCommand(GitCommands.clone("--upload-pack=touch /tmp/x", "/home/r")));
    }

    @Test
    public void testCloneUrlValidation() {
        Assert.assertTrue(GitCommands.isValidCloneUrl("https://github.com/a/b.git"));
        Assert.assertTrue(GitCommands.isValidCloneUrl("git@github.com:a/b.git"));
        Assert.assertTrue(GitCommands.isValidCloneUrl("/home/local/repo"));
        Assert.assertFalse(GitCommands.isValidCloneUrl("--upload-pack=touch /tmp/x"));
        Assert.assertFalse(GitCommands.isValidCloneUrl("-u"));
        Assert.assertFalse(GitCommands.isValidCloneUrl(""));
        Assert.assertFalse(GitCommands.isValidCloneUrl(null));
        Assert.assertFalse(GitCommands.isValidCloneUrl("https://a/b\n--upload-pack=x"));
    }

    @Test
    public void testSwitchEndsOptionsBeforeTheBranch() {
        Assert.assertEquals(Arrays.asList("git", "-C", "/r", "switch", "--", "-evil"),
            GitCommands.switchBranch("/r", "-evil"));
    }

    @Test
    public void testToShellCommandQuotes() {
        Assert.assertEquals("'git' '-C' '/r; rm' 'pull'",
            GitCommands.toShellCommand(Arrays.asList("git", "-C", "/r; rm", "pull")));
    }
}
