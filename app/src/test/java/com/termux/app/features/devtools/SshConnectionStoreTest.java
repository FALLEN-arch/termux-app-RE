package com.termux.app.features.devtools;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class SshConnectionStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static final List<SshConnection> SYNCED = Collections.singletonList(
        new SshConnection("work", "bob", "work.example.com", 0, "", "", "", true));
    private static final List<SshConnection> UNSYNCED = Collections.singletonList(
        new SshConnection("work", "bob", "work.example.com", 0, "", "", "", false));

    @Test
    public void testWritesTheBlockWithOwnerOnlyPermissions() throws Exception {
        File config = new File(folder.getRoot(), ".ssh/config");
        Assert.assertTrue(SshConnectionStore.writeConfig(config, SYNCED));
        String text = read(config);
        Assert.assertTrue(text.contains("Host work\n"));
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(config.toPath());
        Assert.assertEquals(PosixFilePermissions.fromString("rw-------"), permissions);
        // No temporary file is left behind.
        Assert.assertArrayEquals(new String[]{"config"}, config.getParentFile().list());
    }

    @Test
    public void testKeepsManualEditsAndSkipsUnchangedWrites() throws Exception {
        File config = folder.newFile("config");
        write(config, "Host mine\n    HostName mine.example.com\n");
        Assert.assertTrue(SshConnectionStore.writeConfig(config, SYNCED));
        String text = read(config);
        Assert.assertTrue(text.startsWith("Host mine\n    HostName mine.example.com\n"));
        long modified = config.lastModified();
        Assert.assertTrue(config.setLastModified(modified - 10000));
        // The same connections again: nothing to write.
        Assert.assertFalse(SshConnectionStore.writeConfig(config, SYNCED));
        Assert.assertEquals(modified - 10000, config.lastModified());
    }

    @Test
    public void testNothingSyncedDoesNotTouchTheFile() throws Exception {
        File config = new File(folder.getRoot(), "config");
        Assert.assertFalse(SshConnectionStore.writeConfig(config, UNSYNCED));
        Assert.assertFalse(config.exists());
        write(config, "Host mine\n");
        Assert.assertFalse(SshConnectionStore.writeConfig(config, UNSYNCED));
        Assert.assertEquals("Host mine\n", read(config));
    }

    @Test
    public void testUnreadableFileIsNotOverwritten() throws Exception {
        File config = folder.newFile("config");
        write(config, "Host mine\n");
        Assert.assertTrue(config.setReadable(false, false));
        Assume.assumeFalse("Running as root, which can read the file anyway", config.canRead());
        try {
            SshConnectionStore.writeConfig(config, SYNCED);
            Assert.fail("An unreadable config was overwritten");
        } catch (IOException expected) {
            // The file is left alone.
        } finally {
            Assert.assertTrue(config.setReadable(true, true));
        }
        Assert.assertEquals("Host mine\n", read(config));
    }

    @Test
    public void testSymbolicLinkIsKept() throws Exception {
        File real = folder.newFile("dotfiles-config");
        write(real, "Host mine\n");
        File link = new File(folder.getRoot(), "config");
        Files.createSymbolicLink(link.toPath(), real.toPath());
        Assert.assertTrue(SshConnectionStore.writeConfig(link, SYNCED));
        Assert.assertTrue(Files.isSymbolicLink(link.toPath()));
        Assert.assertTrue(read(real).contains("Host work\n"));
    }

    @Test
    public void testDamagedMarkersLeaveTheFileAlone() throws Exception {
        File config = folder.newFile("config");
        String text = SshConfigCodec.MANAGED_BEGIN + "\nHost old\n\nHost mine\n";
        write(config, text);
        try {
            SshConnectionStore.writeConfig(config, SYNCED);
            Assert.fail("Damaged markers were accepted");
        } catch (SshConfigCodec.DamagedMarkersException expected) {
            // The file is left alone.
        }
        Assert.assertEquals(text, read(config));
    }

    @Test
    public void testRenameReplacesTheOldConnection() {
        List<SshConnection> list = new java.util.ArrayList<>(java.util.Arrays.asList(
            connection("a"), connection("old"), connection("c")));
        Assert.assertTrue(SshConnectionStore.put(list, "old", connection("new")));
        Assert.assertEquals(3, list.size());
        // In the place of the old one, which is gone.
        Assert.assertEquals("new", list.get(1).label);
        for (SshConnection c : list) Assert.assertNotEquals("old", c.label);
    }

    @Test
    public void testEditKeepingTheLabel() {
        List<SshConnection> list = new java.util.ArrayList<>(java.util.Arrays.asList(connection("a"), connection("Work")));
        SshConnection edited = connection("work");
        edited.port = 2222;
        Assert.assertTrue(SshConnectionStore.put(list, "Work", edited));
        Assert.assertEquals(2, list.size());
        Assert.assertEquals(2222, list.get(1).port);
    }

    @Test
    public void testLabelOfAnotherConnectionIsRefused() {
        List<SshConnection> list = new java.util.ArrayList<>(java.util.Arrays.asList(connection("a"), connection("b")));
        // Renaming b to a, or adding another A, would silently replace a.
        Assert.assertFalse(SshConnectionStore.put(list, "b", connection("a")));
        Assert.assertFalse(SshConnectionStore.put(list, null, connection("A")));
        Assert.assertEquals(2, list.size());
        Assert.assertEquals("b", list.get(1).label);
        Assert.assertTrue(SshConnectionStore.put(list, null, connection("c")));
        Assert.assertEquals("c", list.get(2).label);
    }

    private static SshConnection connection(String label) {
        return new SshConnection(label, "", label + ".example.com", 0, "", "", "", true);
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
