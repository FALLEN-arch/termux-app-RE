package com.termux.app.features.files;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import static org.junit.Assert.*;

public class BackupArchiveTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** The host's file system in place of android.system.Os, which the JVM does not have. */
    static class HostDisk implements BackupArchive.Disk {
        @Override public BackupArchive.Node lstat(String path) throws IOException {
            Path file = Paths.get(path);
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null;
            Map<String, Object> a = Files.readAttributes(file, "unix:mode,uid,size,lastModifiedTime", LinkOption.NOFOLLOW_LINKS);
            int mode = (Integer) a.get("mode"), format = mode & 0170000;
            int type = format == 0120000 ? FileRules.LINK : format == 0040000 ? FileRules.DIRECTORY :
                format == 0100000 ? FileRules.FILE : FileRules.OTHER;
            return new BackupArchive.Node(type, mode & 07777, (Integer) a.get("uid"), (Long) a.get("size"),
                ((FileTime) a.get("lastModifiedTime")).to(TimeUnit.SECONDS));
        }
        @Override public String readlink(String path) throws IOException { return Files.readSymbolicLink(Paths.get(path)).toString(); }
        @Override public void symlink(String target, String path) throws IOException { Files.createSymbolicLink(Paths.get(path), Paths.get(target)); }
        @Override public void chmod(String path, int mode) throws IOException { Files.setPosixFilePermissions(Paths.get(path), permissions(mode)); }
        @Override public void rename(String from, String to) throws IOException { Files.move(Paths.get(from), Paths.get(to), StandardCopyOption.ATOMIC_MOVE); }
        @Override public int uid() { return OWNER; }
    }

    /** The user the tests run as. */
    static final int OWNER;
    static {
        try {
            Path probe = Files.createTempFile("owner", null);
            OWNER = (Integer) Files.getAttribute(probe, "unix:uid");
            Files.delete(probe);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Read-only folders made by a test would stop the temporary folder from being deleted. */
    @After public void makeWritable() throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(temporary.getRoot().toPath())) {
            paths.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).forEach(path -> path.toFile().setWritable(true, true));
        }
    }

    static Set<PosixFilePermission> permissions(int mode) {
        Set<PosixFilePermission> set = EnumSet.noneOf(PosixFilePermission.class);
        PosixFilePermission[] bits = {PosixFilePermission.OTHERS_EXECUTE, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_READ,
            PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_READ,
            PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_READ};
        for (int i = 0; i < bits.length; i++) if ((mode & (1 << i)) != 0) set.add(bits[i]);
        return set;
    }

    interface Entries { void write(DataOutputStream out) throws IOException; }
    private byte[] archive(String packageName, Entries entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeUTF(BackupArchive.MAGIC); out.writeInt(BackupArchive.VERSION);
            out.writeUTF(packageName); out.writeUTF("test"); out.writeUTF("home");
            entries.write(out); out.writeUTF("");
        }
        return bytes.toByteArray();
    }
    private void entry(DataOutputStream out, String path, int type) throws IOException {
        out.writeUTF(path); out.writeByte(type); out.writeInt(0700); out.writeLong(123);
        if (type == 0) out.writeLong(0);
        if (type == 2) out.writeUTF("/outside");
    }
    /** Archive roots in a temporary folder, as BackupService sets them up on the device. */
    private Map<String, File> roots(String name) throws IOException {
        File base = temporary.newFolder(name);
        Map<String, File> roots = new LinkedHashMap<>();
        for (String root : new String[]{"home", "usr", "settings"}) {
            File directory = new File(base, root);
            assertTrue(directory.mkdir());
            roots.put(root, directory);
        }
        return roots;
    }
    private String inspect(byte[] bytes) throws Exception {
        return new BackupArchive(roots("inspect"), p -> {}, new HostDisk()).read(new ByteArrayInputStream(bytes), false);
    }
    private void rejected(byte[] bytes) throws Exception {
        try { inspect(bytes); fail("Accepted malicious archive"); } catch (IOException expected) {}
    }
    /** The paths stored in a backup, in order. */
    private static List<String> paths(byte[] backup) throws IOException {
        List<String> paths = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(backup)))) {
            in.readUTF(); in.readInt(); in.readUTF(); in.readUTF(); in.readUTF();
            String path;
            while (!(path = in.readUTF()).isEmpty()) {
                paths.add(path);
                int type = in.readUnsignedByte(); in.readInt(); in.readLong();
                if (type == FileRules.LINK) in.readUTF();
                if (type == FileRules.FILE) { long length = in.readLong(); if (in.skipBytes((int) length) != length) throw new EOFException(); }
            }
        }
        return paths;
    }
    private static void write(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (!parent.isDirectory()) assertTrue(parent.mkdirs());
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void validManifestAndEntries() throws Exception {
        assertTrue(inspect(archive("com.termux.re", out -> {
            entry(out, "home/.termux", 1);
            entry(out, "home/.termux/config", 0);
            entry(out, "home/storage", 2);
        })).contains("Entries: 3"));
    }
    @Test public void foreignPackageRejected() throws Exception {
        rejected(archive("com.termux", out -> {}));
    }
    @Test public void traversalRejected() throws Exception {
        rejected(archive("com.termux.re", out -> entry(out, "home/../../outside", 0)));
    }
    @Test public void symlinkParentRejected() throws Exception {
        rejected(archive("com.termux.re", out -> {
            entry(out, "home/link", 2); entry(out, "home/link/escaped", 0);
        }));
    }
    @Test public void duplicateRejected() throws Exception {
        rejected(archive("com.termux.re", out -> {
            entry(out, "home/file", 0); entry(out, "home/file", 2);
        }));
    }
    @Test public void missingParentRejected() throws Exception {
        rejected(archive("com.termux.re", out -> entry(out, "home/missing/file", 0)));
    }
    @Test public void truncatedDataRejected() throws Exception {
        rejected(archive("com.termux.re", out -> {
            out.writeUTF("home/file"); out.writeByte(0); out.writeInt(0600); out.writeLong(0);
            out.writeLong(100);
        }));
    }

    @Test public void onlyKnownCacheFoldersAreSkipped() throws Exception {
        Map<String, File> roots = roots("source");
        File home = roots.get("home"), usr = roots.get("usr");
        write(new File(home, ".cache/pip/wheel"), "cache");
        write(new File(home, "tmp/notes"), "notes");
        write(new File(home, "project/src/cache/data"), "data");
        write(new File(home, "node_modules/tmp/index.js"), "code");
        write(new File(home, "site/core/cache/__init__.py"), "code");
        write(new File(usr, "tmp/session"), "temporary");
        write(new File(usr, "var/cache/apt/archives/x.deb"), "archive");
        write(new File(usr, "var/lib/dpkg/status"), "status");
        BackupArchive archive = new BackupArchive(roots, p -> {}, new HostDisk());
        ByteArrayOutputStream backup = new ByteArrayOutputStream();
        archive.write(backup, true, true, true, "test");
        List<String> paths = paths(backup.toByteArray());
        for (String kept : new String[]{"home/tmp/notes", "home/project/src/cache/data", "home/node_modules/tmp/index.js",
            "home/site/core/cache/__init__.py", "usr/var/lib/dpkg/status",
            // The skipped folders themselves, so they exist after a restore.
            "home/.cache", "usr/tmp", "usr/var/cache"})
            assertTrue(kept, paths.contains(kept));
        for (String skipped : new String[]{"home/.cache/pip", "home/.cache/pip/wheel", "usr/tmp/session", "usr/var/cache/apt"})
            assertFalse(skipped, paths.contains(skipped));
        assertEquals(3, archive.skippedFolders());

        backup.reset();
        archive.write(backup, true, true, false, "test");
        assertTrue(paths(backup.toByteArray()).contains("usr/var/cache/apt/archives/x.deb"));
        assertEquals(0, archive.skippedFolders());
    }

    @Test public void limitsFailInThePrePass() throws Exception {
        Map<String, File> roots = roots("limits");
        write(new File(roots.get("home"), "a"), "12345");
        write(new File(roots.get("home"), "b"), "67890");
        write(new File(roots.get("home"), ".cache/c"), "skipped");
        BackupArchive archive = new BackupArchive(roots, p -> {}, new HostDisk());
        archive.maxBytes = 10;
        archive.maxEntries = 3;
        archive.check(true, false, true);
        assertEquals(1, archive.skippedFolders());
        archive.maxBytes = 9;
        try { archive.check(true, false, true); fail("Bytes over the limit"); } catch (IOException expected) {}
        archive.maxBytes = 10;
        archive.maxEntries = 2;
        try { archive.check(true, false, true); fail("Entries over the limit"); } catch (IOException expected) {}
        // Without reading: a file that cannot be opened does not stop the pre-pass.
        archive.maxEntries = 3;
        File locked = new File(roots.get("home"), "a");
        assertTrue(locked.setReadable(false, false));
        try {
            archive.check(true, false, true);
        } finally {
            assertTrue(locked.setReadable(true, true));
        }
    }

    private void entry(DataOutputStream out, String path, int type, int mode, String content) throws IOException {
        out.writeUTF(path); out.writeByte(type); out.writeInt(mode); out.writeLong(123);
        if (type == FileRules.LINK) out.writeUTF(content);
        if (type == FileRules.FILE) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            out.writeLong(bytes.length); out.write(bytes);
        }
    }
    /** Validates, then restores, like BackupService. */
    private static void restore(BackupArchive archive, byte[] bytes) throws Exception {
        archive.read(new ByteArrayInputStream(bytes), false);
        archive.read(new ByteArrayInputStream(bytes), true);
    }
    private static void validationFails(BackupArchive archive, byte[] bytes, String reason) throws Exception {
        try {
            archive.read(new ByteArrayInputStream(bytes), false);
            fail("Accepted: " + reason);
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(reason));
        }
    }
    private static int mode(File file) throws IOException {
        return (Integer) Files.getAttribute(file.toPath(), "unix:mode", LinkOption.NOFOLLOW_LINKS) & 07777;
    }

    @Test public void conflictsWithTheDiskFailBeforeAnyWrite() throws Exception {
        Map<String, File> roots = roots("conflicts");
        File home = roots.get("home");
        write(new File(home, "file"), "old");
        assertTrue(new File(home, "folder").mkdir());
        Files.createSymbolicLink(new File(home, "link").toPath(), Paths.get("folder"));
        BackupArchive archive = new BackupArchive(roots, p -> {}, new HostDisk());
        String[][] cases = {{"file", "1", "in the way of a folder"}, {"folder", "0", "in the way of a file"},
            {"link", "1", "in the way of a folder"}};
        for (String[] conflict : cases) {
            validationFails(archive, archive("com.termux.re", out -> {
                entry(out, "home/first", FileRules.FILE, 0600, "new");
                entry(out, "home/" + conflict[0], Integer.parseInt(conflict[1]), 0700, "");
            }), conflict[2]);
            assertFalse(new File(home, "first").exists());
        }
        assertEquals("old", new String(Files.readAllBytes(new File(home, "file").toPath()), StandardCharsets.UTF_8));
    }

    @Test public void linkOnDiskIsReplacedNotFollowed() throws Exception {
        Map<String, File> roots = roots("replace");
        File home = roots.get("home");
        assertTrue(new File(home, "target").mkdir());
        Files.createSymbolicLink(new File(home, "storage").toPath(), Paths.get("target"));
        restore(new BackupArchive(roots, p -> {}, new HostDisk()), archive("com.termux.re", out ->
            entry(out, "home/storage", FileRules.FILE, 0600, "file")));
        assertFalse(Files.isSymbolicLink(new File(home, "storage").toPath()));
        assertEquals("file", new String(Files.readAllBytes(new File(home, "storage").toPath()), StandardCharsets.UTF_8));
        assertTrue(new File(home, "target").isDirectory());
    }

    @Test public void readOnlyFoldersAreRestoredInto() throws Exception {
        Map<String, File> roots = roots("readonly");
        File home = roots.get("home"), module = new File(home, "go/mod");
        write(new File(module, "f"), "old");
        // Like Go's module cache: read-only folders, in a read-only root.
        for (File folder : new File[]{module, module.getParentFile(), home}) assertTrue(folder.setWritable(false, false));
        restore(new BackupArchive(roots, p -> {}, new HostDisk()), archive("com.termux.re", out -> {
            entry(out, "home/go", FileRules.DIRECTORY, 0555, "");
            entry(out, "home/go/mod", FileRules.DIRECTORY, 0555, "");
            entry(out, "home/go/mod/f", FileRules.FILE, 0444, "new");
            entry(out, "home/added", FileRules.FILE, 0600, "added");
        }));
        assertEquals("new", new String(Files.readAllBytes(new File(module, "f").toPath()), StandardCharsets.UTF_8));
        assertTrue(new File(home, "added").isFile());
        assertEquals(0555, mode(module));
        assertEquals(0555, mode(module.getParentFile()));
        // Not in the archive: its own permissions come back.
        assertEquals(0555, mode(home));
    }

    @Test public void foldersOfAnotherUserFailValidation() throws Exception {
        Map<String, File> roots = roots("foreign");
        File home = roots.get("home");
        assertTrue(new File(home, "folder").mkdir());
        BackupArchive.Disk foreign = new HostDisk() {
            @Override public int uid() { return OWNER + 1; }
        };
        BackupArchive archive = new BackupArchive(roots, p -> {}, foreign);
        validationFails(archive, archive("com.termux.re", out -> entry(out, "home/folder", FileRules.DIRECTORY, 0700, "")),
            "Cannot change the permissions");
        assertTrue(home.setWritable(false, false));
        validationFails(archive, archive("com.termux.re", out -> entry(out, "home/file", FileRules.FILE, 0600, "x")),
            "Cannot write to");
        assertFalse(new File(home, "file").exists());
    }

    @Test public void failedRestorePutsPermissionsBack() throws Exception {
        Map<String, File> roots = roots("cancel");
        File home = roots.get("home");
        assertTrue(home.setWritable(false, false));
        int before = mode(home);
        boolean[] restoring = {false};
        BackupArchive archive = new BackupArchive(roots, p -> {
            if (restoring[0] && p.equals("home/b")) throw new IOException("Cancelled");
        }, new HostDisk());
        byte[] bytes = archive("com.termux.re", out -> {
            entry(out, "home/a", FileRules.FILE, 0600, "a");
            entry(out, "home/b", FileRules.FILE, 0600, "b");
        });
        archive.read(new ByteArrayInputStream(bytes), false);
        restoring[0] = true;
        try { archive.read(new ByteArrayInputStream(bytes), true); fail(); } catch (IOException expected) {}
        assertTrue(new File(home, "a").isFile());
        assertEquals(before, mode(home));
    }

    @Test public void cacheRuleAppliesToFoldersOnly() throws Exception {
        Map<String, File> roots = roots("file");
        write(new File(roots.get("home"), ".cache"), "a file, not a folder");
        BackupArchive archive = new BackupArchive(roots, p -> {}, new HostDisk());
        ByteArrayOutputStream backup = new ByteArrayOutputStream();
        archive.write(backup, true, false, true, "test");
        assertTrue(paths(backup.toByteArray()).contains("home/.cache"));
        assertEquals(0, archive.skippedFolders());
    }
}
