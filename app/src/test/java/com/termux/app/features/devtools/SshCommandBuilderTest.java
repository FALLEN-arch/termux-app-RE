package com.termux.app.features.devtools;

import org.junit.Assert;
import org.junit.Test;

public class SshCommandBuilderTest {

    @Test
    public void testQuote() {
        Assert.assertEquals("'plain'", SshCommandBuilder.quote("plain"));
        Assert.assertEquals("'a'\\''b'", SshCommandBuilder.quote("a'b"));
        Assert.assertEquals("'a; rm -rf ~'", SshCommandBuilder.quote("a; rm -rf ~"));
    }

    @Test
    public void testBuildSshCommand() {
        SshConnection connection = new SshConnection("work", "bob", "work.example.com", 2222,
            "~/.ssh/id_ed25519", "", "ServerAliveInterval 60", true);
        String command = SshCommandBuilder.buildSshCommand(connection);
        Assert.assertTrue(command.startsWith("ssh "));
        Assert.assertTrue(command.contains(" -p 2222 "));
        Assert.assertTrue(command.contains(" -i '" + "~/.ssh/id_ed25519" + "' "));
        Assert.assertTrue(command.contains(" -o'ServerAliveInterval=60' "));
        Assert.assertTrue(command.endsWith(" -- 'bob@work.example.com'"));
        // Default port is omitted.
        SshConnection plain = new SshConnection("h", "", "h.example.com", 0, "", "", "", true);
        Assert.assertEquals("ssh -- 'h.example.com'", SshCommandBuilder.buildSshCommand(plain));
    }

    @Test
    public void testHostInjectionIsQuoted() {
        SshConnection evil = new SshConnection("x", "", "h.example.com; rm -rf ~", 0, "", "", "", true);
        String command = SshCommandBuilder.buildSshCommand(evil);
        Assert.assertTrue(command.contains("'h.example.com; rm -rf ~'"));
    }

    @Test
    public void testDestinationCannotBeAnOption() {
        SshConnection evil = new SshConnection("x", "", "-oProxyCommand=touch /tmp/pwned", 0, "", "", "", true);
        Assert.assertTrue(SshCommandBuilder.buildSshCommand(evil).contains(" -- '-oProxyCommand=touch /tmp/pwned'"));
        Assert.assertFalse(SshCommandBuilder.isValidDestinationPart("-oProxyCommand=x"));
        Assert.assertFalse(SshCommandBuilder.isValidDestinationPart("a b"));
        Assert.assertFalse(SshCommandBuilder.isValidDestinationPart(""));
        Assert.assertTrue(SshCommandBuilder.isValidDestinationPart("host.example.com"));
        Assert.assertTrue(SshCommandBuilder.isValidDestinationPart("bob"));
    }

    @Test
    public void testExtraOptionsDropsJunk() {
        Assert.assertEquals("", SshCommandBuilder.buildExtraArgs("$(evil) x\n# just a comment\n"));
        Assert.assertEquals("-o'Foo=bar'",
            SshCommandBuilder.buildExtraArgs("# comment\nFoo bar\n"));
        Assert.assertEquals("-o'Foo=bar' -o'Baz=1'",
            SshCommandBuilder.buildExtraArgs("Foo=bar\nBaz 1"));
    }

    @Test
    public void testCopyIdCommandUsesKeyFile() {
        SshConnection connection = new SshConnection("h", "u", "h.example.com", 2222, "", "", "", true);
        String command = SshCommandBuilder.buildCopyIdCommand(connection, "/home/.ssh/id_ed25519.pub");
        Assert.assertTrue(command.contains("ssh-copy-id"));
        Assert.assertTrue(command.contains("'/home/.ssh/id_ed25519.pub'"));
        Assert.assertTrue(command.contains(" -- 'u@h.example.com'"));
        Assert.assertTrue(command.contains("authorized_keys"));
    }

    @Test
    public void testCopyIdPassesIdentityAndJumpAsOptions() {
        SshConnection connection = new SshConnection("h", "u", "h.example.com", 2222,
            "~/.ssh/work key", "bob@jump.example.com", "ServerAliveInterval 60", true);
        String command = SshCommandBuilder.buildCopyIdCommand(connection, "/home/.ssh/id_ed25519.pub");
        String copyId = command.substring(command.indexOf("then ssh-copy-id"), command.indexOf("; else"));
        // ssh-copy-id aborts on a second -i and does not know -J.
        Assert.assertEquals("then ssh-copy-id -p 2222 -o 'IdentityFile=~/.ssh/work key'"
            + " -o 'ProxyJump=bob@jump.example.com' -o'ServerAliveInterval=60'"
            + " -i '/home/.ssh/id_ed25519.pub' -- 'u@h.example.com'", copyId);
        Assert.assertEquals(1, count(copyId, " -i "));
        Assert.assertFalse(copyId.contains(" -J "));

        // Plain ssh, used when ssh-copy-id is not installed, takes -i and -J.
        String ssh = command.substring(command.indexOf("; else ssh"));
        Assert.assertTrue(ssh.contains(" -i '~/.ssh/work key' "));
        Assert.assertTrue(ssh.contains(" -J 'bob@jump.example.com' "));
        Assert.assertTrue(ssh.endsWith(" < '/home/.ssh/id_ed25519.pub'; fi"));
    }

    private static int count(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i != -1; i = text.indexOf(needle, i + 1)) count++;
        return count;
    }
}
