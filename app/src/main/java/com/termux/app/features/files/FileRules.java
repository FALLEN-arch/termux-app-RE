package com.termux.app.features.files;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Pure path rules shared by archive validation and the file browser. */
public final class FileRules {
    private FileRules() {}

    public static String name(String value) throws IOException {
        if (value.isEmpty() || value.equals(".") || value.equals("..") ||
            value.contains("/") || value.indexOf('\0') >= 0)
            throw new IOException("Enter a single file name");
        return value;
    }

    public static String archivePath(String path) throws IOException {
        String[] parts = path.split("/", -1);
        if (parts.length < 2 || !(parts[0].equals("home") || parts[0].equals("usr") ||
            parts[0].equals("settings"))) throw new IOException("Unknown archive root: " + path);
        for (String part : parts) name(part);
        return path;
    }

    /** Entry types, as stored in backup archives. {@link #OTHER} is never stored. */
    public static final int FILE = 0, DIRECTORY = 1, LINK = 2, OTHER = 3;

    /**
     * The cache and temporary folders, as archive paths, whose contents a backup can skip. Only these
     * exact locations: a folder called cache or tmp anywhere else can be someone's data.
     */
    private static final Set<String> CACHE_FOLDERS = new HashSet<>(Arrays.asList(
        "home/.cache", "usr/tmp", "usr/var/cache"));

    /**
     * Whether a backup leaves out what is in the folder at this archive path. The folder itself is
     * kept, so it still exists after a restore.
     */
    public static boolean skipContents(String folder, boolean caches) {
        return caches && CACHE_FOLDERS.contains(folder);
    }

    public static void destination(File source, File target) throws IOException {
        String src = source.getCanonicalPath(), dst = target.getCanonicalPath();
        if (dst.equals(src) || dst.startsWith(src + "/"))
            throw new IOException("Cannot copy a directory into itself");
    }
}
