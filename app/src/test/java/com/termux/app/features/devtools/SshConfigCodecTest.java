package com.termux.app.features.devtools;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class SshConfigCodecTest {

    private static final String CONFIG =
        "# global comment\n"
        + "ServerAliveInterval 60\n"
        + "\n"
        + "Host home server\n"
        + "    HostName example.com\n"
        + "    User alice\n"
        + "    Port 2222\n"
        + "    IdentityFile ~/.ssh/id_ed25519\n"
        + "\n"
        + "Host em dash\n"
        + "    HostName 10.0.0.2\n"
        + "\n"
        + "Host *.example.org\n"
        + "    User bob\n"
        + "\n"
        + "Match host 10.0.0.1\n"
        + "    User ignored\n"
        + "\n"
        + "Host after-match\n"
        + "    HostName 10.0.0.3\n";

    @Test
    public void testParseHostBlocks() {
        List<SshConfigCodec.HostEntry> entries = SshConfigCodec.parse(CONFIG);
        Assert.assertEquals(4, entries.size());
        Assert.assertEquals(2, entries.get(0).patterns.size());
        Assert.assertEquals("example.com", entries.get(0).getOption("hostname"));
        Assert.assertEquals("alice", entries.get(0).getOption("User"));
        Assert.assertEquals("2222", entries.get(0).getOption("PORT"));
        // Global options before the first Host line are ignored.
        Assert.assertNull(entries.get(0).getOption("serveraliveinterval"));
        // Match blocks do not leak into Host entries.
        Assert.assertEquals("10.0.0.2", entries.get(1).getOption("hostname"));
        Assert.assertEquals("10.0.0.3", entries.get(3).getOption("hostname"));
    }

    @Test
    public void testToConnections() {
        List<SshConnection> connections = SshConfigCodec.toConnections(SshConfigCodec.parse(CONFIG));
        // The wildcard entry is skipped.
        Assert.assertEquals(3, connections.size());
        SshConnection first = connections.get(0);
        Assert.assertEquals("home", first.label);
        Assert.assertEquals("example.com", first.host);
        Assert.assertEquals("alice", first.user);
        Assert.assertEquals(2222, first.port);
        Assert.assertEquals("~/.ssh/id_ed25519", first.identityFile);
        SshConnection second = connections.get(1);
        Assert.assertEquals("em", second.label);
        Assert.assertEquals("10.0.0.2", second.host);
        Assert.assertEquals("", second.user);
        Assert.assertEquals(0, second.port);
    }

    @Test
    public void testEqualsSeparatedOptions() {
        List<SshConfigCodec.HostEntry> entries = SshConfigCodec.parse("Host x\nHostName=y\nPort=22\n");
        Assert.assertEquals(1, entries.size());
        Assert.assertEquals("y", entries.get(0).getOption("hostname"));
        Assert.assertEquals("22", entries.get(0).getOption("port"));
    }

    @Test
    public void testSplicePreservesManualEdits() throws Exception {
        String manual = "# my own stuff\nHost personal\n    HostName personal.example.com\n";
        SshConnection connection = new SshConnection("work", "bob", "work.example.com", 0,
            "", "", "ServerAliveInterval 60", true);
        String updated = SshConfigCodec.spliceManagedBlock(manual,
            java.util.Collections.singletonList(connection));
        Assert.assertTrue(updated.contains("Host personal"));
        Assert.assertTrue(updated.contains("HostName personal.example.com"));
        Assert.assertTrue(updated.contains(SshConfigCodec.MANAGED_BEGIN));
        Assert.assertTrue(updated.contains("Host work"));
        Assert.assertTrue(updated.contains("ServerAliveInterval 60"));

        // Re-splicing replaces the managed block instead of duplicating it.
        SshConnection other = new SshConnection("other", "", "other.example.com", 0, "", "", "", true);
        String respliced = SshConfigCodec.spliceManagedBlock(updated,
            java.util.Collections.singletonList(other));
        Assert.assertTrue(respliced.contains("Host personal"));
        Assert.assertFalse(respliced.contains("Host work"));
        Assert.assertTrue(respliced.contains("Host other"));
        Assert.assertEquals(1, countOccurrences(respliced, SshConfigCodec.MANAGED_BEGIN));
    }

    @Test
    public void testSpliceAppendsWhenNoBlock() throws Exception {
        SshConnection connection = new SshConnection("h", "", "h.example.com", 0, "", "", "", true);
        String updated = SshConfigCodec.spliceManagedBlock("",
            java.util.Collections.singletonList(connection));
        Assert.assertTrue(updated.contains(SshConfigCodec.MANAGED_BEGIN));
        Assert.assertTrue(updated.endsWith("\n"));
    }

    @Test
    public void testUnsyncedConnectionsAreSkipped() throws Exception {
        SshConnection connection = new SshConnection("h", "", "h.example.com", 0, "", "", "", false);
        String updated = SshConfigCodec.spliceManagedBlock("",
            java.util.Collections.singletonList(connection));
        Assert.assertFalse(updated.contains("Host h"));
    }

    @Test
    public void testLabelValidation() {
        Assert.assertTrue(SshConfigCodec.isValidLabel("work-box_2.example"));
        // A wildcard or a space would make the Host line match other hosts.
        Assert.assertFalse(SshConfigCodec.isValidLabel("*"));
        Assert.assertFalse(SshConfigCodec.isValidLabel("web?"));
        Assert.assertFalse(SshConfigCodec.isValidLabel("two words"));
        Assert.assertFalse(SshConfigCodec.isValidLabel("!negated"));
        Assert.assertFalse(SshConfigCodec.isValidLabel("-oProxyCommand"));
        Assert.assertFalse(SshConfigCodec.isValidLabel(""));
        Assert.assertFalse(SshConfigCodec.isValidLabel(null));
    }

    @Test
    public void testValueValidation() {
        Assert.assertTrue(SshConfigCodec.isValidValue("~/.ssh/my key"));
        Assert.assertTrue(SshConfigCodec.isValidValue(""));
        Assert.assertFalse(SshConfigCodec.isValidValue("a\nHost *"));
        Assert.assertFalse(SshConfigCodec.isValidValue("a\rb"));
        Assert.assertFalse(SshConfigCodec.isValidValue("say \"hi\""));
        Assert.assertTrue(SshConfigCodec.isValidJumpHost(""));
        Assert.assertTrue(SshConfigCodec.isValidJumpHost("bob@jump.example.com:2222,alice@second"));
        Assert.assertFalse(SshConfigCodec.isValidJumpHost("-oProxyCommand=x"));
        Assert.assertFalse(SshConfigCodec.isValidJumpHost("a b"));
        Assert.assertTrue(SshConfigCodec.isValidExtraOptions("ServerAliveInterval 60\n# note\n\nCompression=yes"));
        Assert.assertTrue(SshConfigCodec.isValidExtraOptions("ProxyCommand ssh -W %h:%p bastion"));
        // Host and Match lines would start a new block that applies to other hosts.
        Assert.assertFalse(SshConfigCodec.isValidExtraOptions("Host *\nUser root"));
        Assert.assertFalse(SshConfigCodec.isValidExtraOptions("match all"));
        Assert.assertFalse(SshConfigCodec.isValidExtraOptions("$(evil) x"));
        Assert.assertFalse(SshConfigCodec.isValidExtraOptions("JustAKeyword"));
    }

    @Test
    public void testRenderQuotesValuesWithSpaces() {
        SshConnection connection = new SshConnection("h", "", "h.example.com", 0,
            "~/.ssh/my key", "", "", true);
        String block = SshConfigCodec.renderManagedBlock(java.util.Collections.singletonList(connection));
        Assert.assertTrue(block.contains("    IdentityFile \"~/.ssh/my key\"\n"));
        // The quoted path is read back whole.
        List<SshConnection> parsed = SshConfigCodec.toConnections(SshConfigCodec.parse(block));
        Assert.assertEquals(1, parsed.size());
        Assert.assertEquals("~/.ssh/my key", parsed.get(0).identityFile);
    }

    @Test
    public void testRenderSkipsConnectionsThatCantBeWritten() {
        List<SshConnection> connections = java.util.Arrays.asList(
            new SshConnection("*", "", "a.example.com", 0, "", "", "", true),
            new SshConnection("two words", "", "b.example.com", 0, "", "", "", true),
            new SshConnection("c", "", "c.example.com", 0, "id\nHost *", "", "", true),
            new SshConnection("d", "", "d.example.com", 0, "", "", "Host evil", true),
            new SshConnection("ok", "", "ok.example.com", 0, "", "", "", true));
        String block = SshConfigCodec.renderManagedBlock(connections);
        Assert.assertEquals(1, countOccurrences(block, "Host "));
        Assert.assertTrue(block.contains("Host ok\n"));
    }

    @Test
    public void testImportSkipsEntriesThatCantBeKept() {
        List<SshConnection> connections = SshConfigCodec.toConnections(SshConfigCodec.parse(
            "Host web?\n    HostName w.example.com\n"
            + "Host -bad\n    HostName x.example.com\n"
            + "Host jump\n    HostName j.example.com\n    ProxyJump -oProxyCommand=x\n"
            + "Host good\n    HostName g.example.com\n    IdentityFile \"~/.ssh/a key\"\n"));
        Assert.assertEquals(1, connections.size());
        Assert.assertEquals("good", connections.get(0).label);
        Assert.assertEquals("~/.ssh/a key", connections.get(0).identityFile);
    }

    @Test
    public void testDamagedMarkersAreNotSpliced() {
        SshConnection connection = new SshConnection("h", "", "h.example.com", 0, "", "", "", true);
        List<SshConnection> list = java.util.Collections.singletonList(connection);
        String[] damaged = {
            // Only the start: the end of the block is unknown, so the user's text after it could be lost.
            SshConfigCodec.MANAGED_BEGIN + "\nHost old\n\nHost mine\n",
            "Host mine\n" + SshConfigCodec.MANAGED_END + "\n",
            SshConfigCodec.MANAGED_END + "\n" + SshConfigCodec.MANAGED_BEGIN + "\n",
            SshConfigCodec.MANAGED_BEGIN + "\n" + SshConfigCodec.MANAGED_BEGIN + "\nHost mine\n" + SshConfigCodec.MANAGED_END + "\n",
        };
        for (String text : damaged) {
            try {
                SshConfigCodec.updatedConfig(text, list);
                Assert.fail("Damaged markers were accepted: " + text);
            } catch (SshConfigCodec.DamagedMarkersException expected) {
                // The file is left alone.
            }
        }
    }

    @Test
    public void testUpdatedConfigSkipsNeedlessWrites() throws Exception {
        SshConnection synced = new SshConnection("h", "", "h.example.com", 0, "", "", "", true);
        SshConnection unsynced = new SshConnection("u", "", "u.example.com", 0, "", "", "", false);
        // Nothing synced and no managed block: the file is not created or touched.
        Assert.assertNull(SshConfigCodec.updatedConfig(null, java.util.Collections.singletonList(unsynced)));
        Assert.assertNull(SshConfigCodec.updatedConfig("Host mine\n", java.util.Collections.singletonList(unsynced)));
        Assert.assertNull(SshConfigCodec.updatedConfig("Host mine\n", java.util.Collections.<SshConnection>emptyList()));
        // A synced connection is written, and writing the same again is skipped.
        String once = SshConfigCodec.updatedConfig("Host mine\n", java.util.Collections.singletonList(synced));
        Assert.assertNotNull(once);
        Assert.assertTrue(once.startsWith("Host mine\n"));
        Assert.assertNull(SshConfigCodec.updatedConfig(once, java.util.Collections.singletonList(synced)));
        // An existing block is emptied when nothing is synced anymore.
        String emptied = SshConfigCodec.updatedConfig(once, java.util.Collections.singletonList(unsynced));
        Assert.assertNotNull(emptied);
        Assert.assertFalse(emptied.contains("Host h"));
        Assert.assertTrue(emptied.startsWith("Host mine\n"));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
