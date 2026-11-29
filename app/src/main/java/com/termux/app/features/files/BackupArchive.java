package com.termux.app.features.files;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import androidx.annotation.Nullable;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Streaming gzip container. No Java serialization, shell interpolation or archive extraction command. */
final class BackupArchive {
    static final String MAGIC = "Termux RE backup";
    static final int VERSION = 1;
    interface Progress { void update(String path) throws IOException; }

    /** What lstat reports for a path, with the type as stored in archives, see {@link FileRules#FILE}. */
    static final class Node {
        final int type, mode, uid;
        final long size, mtime;
        Node(int type, int mode, int uid, long size, long mtime) {
            this.type = type; this.mode = mode; this.uid = uid; this.size = size; this.mtime = mtime;
        }
    }

    /** The file system calls the archive makes. None follows a final symbolic link. */
    interface Disk {
        /** What is at the path, or null if nothing is. */
        @Nullable Node lstat(String path) throws IOException;
        String readlink(String path) throws IOException;
        void symlink(String target, String path) throws IOException;
        void chmod(String path, int mode) throws IOException;
        void rename(String from, String to) throws IOException;
        /** The owner of the app's files. */
        int uid();
    }

    /** The device's file system. */
    static final Disk SYSTEM = new Disk() {
        @Nullable @Override public Node lstat(String path) throws IOException {
            StructStat stat;
            try {
                stat = Os.lstat(path);
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.ENOENT) return null;
                throw new IOException(e.getMessage(), e);
            }
            int type = OsConstants.S_ISLNK(stat.st_mode) ? FileRules.LINK : OsConstants.S_ISDIR(stat.st_mode) ? FileRules.DIRECTORY :
                OsConstants.S_ISREG(stat.st_mode) ? FileRules.FILE : FileRules.OTHER;
            return new Node(type, stat.st_mode & 07777, stat.st_uid, stat.st_size, stat.st_mtime);
        }
        @Override public String readlink(String path) throws IOException {
            try { return Os.readlink(path); } catch (ErrnoException e) { throw new IOException(e.getMessage(), e); }
        }
        @Override public void symlink(String target, String path) throws IOException {
            try { Os.symlink(target, path); } catch (ErrnoException e) { throw new IOException(e.getMessage(), e); }
        }
        @Override public void chmod(String path, int mode) throws IOException {
            try { Os.chmod(path, mode); } catch (ErrnoException e) { throw new IOException(e.getMessage(), e); }
        }
        @Override public void rename(String from, String to) throws IOException {
            try { Os.rename(from, to); } catch (ErrnoException e) { throw new IOException(e.getMessage(), e); }
        }
        @Override public int uid() { return Os.getuid(); }
    };

    private final Map<String, File> roots;
    private final Progress progress;
    private final Disk disk;
    /** The most a backup may hold. Tests lower them. */
    int maxEntries = 100000;
    long maxBytes = 20L * 1024 * 1024 * 1024;
    private long writtenBytes;
    private int writtenEntries;
    private int skippedFolders;
    BackupArchive(Map<String, File> roots, Progress progress) { this(roots, progress, SYSTEM); }
    BackupArchive(Map<String, File> roots, Progress progress, Disk disk) { this.roots = roots; this.progress = progress; this.disk = disk; }

    /** The cache folders whose contents the last backup left out. */
    int skippedFolders() { return skippedFolders; }

    /**
     * Walks what {@link #write} would store without reading any file, so a backup over the limits
     * fails before the output is opened. Write checks the limits again, as files can grow meanwhile.
     */
    void check(boolean home, boolean prefix, boolean caches) throws Exception {
        walk(null, home, prefix, caches);
    }

    void write(OutputStream stream, boolean home, boolean prefix, boolean caches, String appVersion) throws Exception {
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(stream))) {
            out.writeUTF(MAGIC); out.writeInt(VERSION); out.writeUTF("com.termux.re"); out.writeUTF(appVersion);
            out.writeUTF("settings," + (home ? "home" : "home/.termux") + (prefix ? ",usr" : ""));
            walk(out, home, prefix, caches);
            out.writeUTF(""); // Mandatory terminator distinguishes truncated archives.
        }
    }
    /** Adds the selected entries to {@code out}, or only counts them if it is null. */
    private void walk(@Nullable DataOutputStream out, boolean home, boolean prefix, boolean caches) throws Exception {
        writtenBytes = 0; writtenEntries = 0; skippedFolders = 0;
        for (Map.Entry<String, File> root : roots.entrySet()) {
            if (root.getKey().equals("usr") && !prefix) continue;
            File[] children = root.getValue().listFiles();
            if (children == null) continue;
            for (File file : children) {
                if (root.getKey().equals("home") && !home && !file.getName().equals(".termux")) continue;
                add(out, file, root.getKey() + "/" + file.getName(), caches);
            }
        }
    }
    private void add(@Nullable DataOutputStream out, File file, String path, boolean caches) throws Exception {
        progress.update(path);
        Node node = disk.lstat(file.getPath());
        if (node == null) throw new FileNotFoundException(file.getPath());
        if (node.type == FileRules.OTHER) return; // Sockets, devices and FIFOs are not portable backup data.
        if (node.type == FileRules.FILE) writtenBytes += node.size;
        if (++writtenEntries > maxEntries || writtenBytes < 0 || writtenBytes > maxBytes)
            throw new IOException("Backup exceeds the 100,000 entry or 20 GiB limit");
        FileRules.archivePath(path);
        if (out != null) {
            out.writeUTF(path); out.writeByte(node.type);
            out.writeInt(node.mode); out.writeLong(node.mtime);
            if (node.type == FileRules.LINK) out.writeUTF(disk.readlink(file.getPath()));
            if (node.type == FileRules.FILE) {
                out.writeLong(node.size);
                try (InputStream in = new FileInputStream(file)) { transfer(in, out, node.size, path); }
            }
        }
        if (node.type == FileRules.DIRECTORY) {
            if (FileRules.skipContents(path, caches)) { skippedFolders++; return; }
            File[] children = file.listFiles();
            if (children == null) throw new IOException("Cannot read " + file);
            for (File child : children) add(out, child, path + "/" + child.getName(), caches);
        }
    }

    String read(InputStream stream, boolean restore) throws Exception {
        Map<String, Integer> seen = new LinkedHashMap<>();
        List<Runnable> directoryTimes = new ArrayList<>();
        Set<File> checkedParents = new HashSet<>();
        Map<File, Integer> relaxed = new LinkedHashMap<>();
        long total = 0;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(stream))) {
            if (!MAGIC.equals(in.readUTF()) || in.readInt() != VERSION || !"com.termux.re".equals(in.readUTF()))
                throw new IOException("Not a supported Termux RE backup");
            String version = in.readUTF();
            in.readUTF(); // Declared selection; the review below is derived from validated entries.
            String path;
            while (!(path = in.readUTF()).isEmpty()) {
                FileRules.archivePath(path); progress.update(path);
                int type = in.readUnsignedByte(), mode = in.readInt(); long time = in.readLong();
                if (type > 2 || mode < 0 || mode > 07777 || time < 0 || seen.put(path, type) != null || seen.size() > 100000)
                    throw new IOException("Invalid or duplicate entry");
                String parent = path;
                while (parent.lastIndexOf('/') > 0) {
                    parent = parent.substring(0, parent.lastIndexOf('/'));
                    if (seen.containsKey(parent) && seen.get(parent) != 1) throw new IOException("Non-directory archive parent");
                }
                // Require parent directories before children, preventing later symlink substitution.
                if (path.indexOf('/') != path.lastIndexOf('/') &&
                    !Integer.valueOf(1).equals(seen.get(path.substring(0, path.lastIndexOf('/')))))
                    throw new IOException("Missing parent directory");
                // Validation compares each entry with the disk too, so a conflict fails before any write.
                File destination = restore ? safeDestination(path) : checkDestination(path, type, checkedParents);
                String link = type == 2 ? in.readUTF() : null;
                if (link != null && link.indexOf('\0') >= 0) throw new IOException("Invalid link");
                long length = type == 0 ? in.readLong() : 0;
                total += length;
                if (length < 0 || length > 20L * 1024 * 1024 * 1024 || total < 0 || total > 20L * 1024 * 1024 * 1024)
                    throw new IOException("Archive exceeds 20 GiB safety limit");
                if (!restore) { transfer(in, null, length, path); continue; }
                Node existing = disk.lstat(destination.getPath());
                if (type == 1) {
                    if (existing == null) {
                        makeWritable(destination.getParentFile(), relaxed);
                        if (!destination.mkdir()) throw new IOException("Cannot create " + destination);
                    } else if (existing.type != FileRules.DIRECTORY) throw new IOException("Directory conflict: " + destination);
                    File dir = destination; int permissions = mode; long modified = time;
                    directoryTimes.add(() -> { try { disk.chmod(dir.getPath(), permissions); dir.setLastModified(modified * 1000); } catch (Exception e) { throw new IllegalStateException(e); } });
                } else {
                    if (existing != null && existing.type == FileRules.DIRECTORY) throw new IOException("File/directory conflict: " + destination);
                    makeWritable(destination.getParentFile(), relaxed);
                    File temp = File.createTempFile(".files-restore-", ".tmp", destination.getParentFile());
                    try {
                        if (type == 2) { if (!temp.delete()) throw new IOException("Cannot prepare link"); disk.symlink(link, temp.getPath()); }
                        else {
                            try (OutputStream out = new FileOutputStream(temp)) { transfer(in, out, length, path); }
                            disk.chmod(temp.getPath(), mode); temp.setLastModified(time * 1000);
                        }
                        disk.rename(temp.getPath(), destination.getPath());
                    } finally { temp.delete(); }
                }
            }
            if (in.read() != -1) throw new IOException("Unexpected trailing archive data");
            // Folders from the archive then get their archived permissions.
            restoreModes(relaxed);
            Collections.reverse(directoryTimes);
            for (Runnable finish : directoryTimes) finish.run();
            Set<String> actualRoots = new TreeSet<>();
            StringBuilder preview = new StringBuilder();
            int shown = 0;
            for (String name : seen.keySet()) {
                actualRoots.add(name.substring(0, name.indexOf('/')));
                if (shown++ < 20) preview.append("\n").append(name);
            }
            if (seen.size() > 20) preview.append("\n… and ").append(seen.size() - 20).append(" more entries");
            return "App version: " + version + "\nIncluded roots: " + actualRoots +
                "\nEntries: " + seen.size() + "\nFile bytes: " + total + "\nPaths to restore:" + preview;
        } finally {
            // A failed or cancelled restore must not leave read-only folders writable.
            try { restoreModes(relaxed); } catch (IOException e) { /* Already failing. */ }
        }
    }
    /**
     * Where an entry is restored, checked against what is on disk without changing anything: the
     * entry must not conflict with it, and the restore must be able to write to its folder and set
     * the permissions of an existing folder, which only the owner can.
     */
    private File checkDestination(String path, int type, Set<File> checkedParents) throws IOException {
        int slash = path.indexOf('/');
        File root = roots.get(path.substring(0, slash));
        if (root == null) throw new IOException("Unknown root");
        File destination = new File(root, path.substring(slash + 1));
        File parent = destination.getParentFile();
        // Folders from the archive are checked as entries before their contents; this also checks the roots.
        if (checkedParents.add(parent)) {
            Node node = disk.lstat(parent.getPath());
            if (node != null && node.type != FileRules.DIRECTORY) throw new IOException("Unsafe destination parent: " + parent);
            if (node != null && !FileRules.ownerCanWrite(node.mode) && node.uid != disk.uid())
                throw new IOException("Cannot write to " + parent);
        }
        Node existing = disk.lstat(destination.getPath());
        String conflict = FileRules.restoreConflict(type, existing == null ? FileRules.NONE : existing.type);
        if (conflict != null) throw new IOException(conflict + ": " + destination);
        if (type == FileRules.DIRECTORY && existing != null && existing.uid != disk.uid())
            throw new IOException("Cannot change the permissions of " + destination);
        return destination;
    }
    /**
     * Adds owner write and search permission to a folder that lacks it, like Go's read-only module
     * folders, and remembers its permissions for {@link #restoreModes}.
     */
    private void makeWritable(File folder, Map<File, Integer> relaxed) throws IOException {
        if (relaxed.containsKey(folder)) return;
        Node node = disk.lstat(folder.getPath());
        if (node == null || FileRules.ownerCanWrite(node.mode)) return;
        disk.chmod(folder.getPath(), node.mode | 0300);
        relaxed.put(folder, node.mode);
    }
    /** Puts back the permissions {@link #makeWritable} changed, innermost folder first. */
    private void restoreModes(Map<File, Integer> relaxed) throws IOException {
        List<Map.Entry<File, Integer>> folders = new ArrayList<>(relaxed.entrySet());
        relaxed.clear();
        Collections.reverse(folders);
        IOException failure = null;
        for (Map.Entry<File, Integer> folder : folders) {
            try { disk.chmod(folder.getKey().getPath(), folder.getValue()); } catch (IOException e) { if (failure == null) failure = e; }
        }
        if (failure != null) throw failure;
    }
    private File safeDestination(String path) throws Exception {
        int slash = path.indexOf('/');
        File root = roots.get(path.substring(0, slash));
        if (root == null) throw new IOException("Unknown root");
        if (!root.exists() && !root.mkdirs()) throw new IOException("Cannot create root");
        if (!isDirectory(root)) throw new IOException("Unsafe root");
        File result = new File(root, path.substring(slash + 1));
        File parent = result.getParentFile();
        while (!parent.equals(root)) {
            if (!isDirectory(parent)) throw new IOException("Unsafe destination parent: " + parent);
            parent = parent.getParentFile();
        }
        return result;
    }
    /** A real directory, not a link to one. */
    private boolean isDirectory(File file) throws IOException {
        Node node = disk.lstat(file.getPath());
        return node != null && node.type == FileRules.DIRECTORY;
    }
    private void transfer(InputStream in, OutputStream out, long length, String path) throws IOException {
        byte[] buffer = new byte[65536];
        while (length > 0) {
            progress.update(path);
            int n = in.read(buffer, 0, (int) Math.min(length, buffer.length));
            if (n < 0) throw new EOFException("Truncated file: " + path);
            if (out != null) out.write(buffer, 0, n);
            length -= n;
        }
    }
}
