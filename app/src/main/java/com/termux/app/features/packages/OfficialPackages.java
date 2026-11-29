package com.termux.app.features.packages;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

import com.termux.app.features.TermuxCommandRunner;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Asset staging is inert; only the shell command enables the source. */
public final class OfficialPackages {
    private static final String LOG_TAG = "OfficialPackages";
    private static final String[] ASSETS = {"dpkg", "official.gpg", "termux-re-official"};
    /** Beside the staged copies: the version of the assets they were staged and applied from. */
    static final String VERSION_FILE = "assets-version";

    private OfficialPackages() {}

    /** Opens a bundled asset by its name in termux-re-compat. */
    interface Assets {
        InputStream open(String name) throws IOException;
    }

    static File layerDirectory(File prefix) {
        return new File(prefix, "libexec/termux-re-compat");
    }

    static boolean enabled(File prefix) {
        return new File(prefix, "etc/apt/sources.list.d/termux-re-official.list").isFile()
            && new File(prefix, "etc/apt/apt.conf.d/90termux-re-compat").isFile()
            && new File(prefix, "etc/apt/preferences.d/termux-re-official").isFile()
            && new File(prefix, "share/keyrings/termux-re-official.gpg").isFile();
    }

    /** Stages the current assets and turns the layer on or off with termux-re-official. */
    @WorkerThread
    static synchronized void setEnabled(@NonNull Context context, boolean on) throws IOException {
        File prefix = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        String version = version(assets(context));
        stage(context, prefix);
        run(context, on ? "on" : "off");
        writeVersion(layerDirectory(prefix), version);
    }

    /**
     * Replaces copies staged by an older app version, so fixes to the wrapper and keys reach people
     * who enabled the layer before, and runs termux-re-official on again if the layer is on. Does
     * nothing if the layer was never staged.
     */
    public static void refreshInBackground(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        new Thread(() -> {
            try {
                refresh(appContext);
            } catch (Exception e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to update the official packages layer", e);
            }
        }, "official-packages-refresh").start();
    }

    @WorkerThread
    static synchronized void refresh(@NonNull Context context) throws IOException {
        File prefix = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        File directory = layerDirectory(prefix);
        if (!directory.isDirectory()) return;
        String version = version(assets(context));
        if (!isStale(directory, version)) return;
        stage(context, prefix);
        if (enabled(prefix)) run(context, "on");
        // Only now: if running the command failed, the next start tries again.
        writeVersion(directory, version);
    }

    /** Whether the layer was staged before, from assets other than {@code version}. */
    static boolean isStale(@NonNull File directory, @NonNull String version) {
        return directory.isDirectory() && !version.equals(readVersion(directory));
    }

    /** A digest of the names and contents of the bundled assets. */
    @NonNull
    static String version(@NonNull Assets assets) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        for (String name : ASSETS) {
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            try (InputStream input = assets.open(name)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) content.write(buffer, 0, count);
            }
            digest.update((name + "\0" + content.size() + "\0").getBytes(StandardCharsets.UTF_8));
            digest.update(content.toByteArray());
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(Integer.toHexString((b & 0xff) | 0x100).substring(1));
        return hex.toString();
    }

    @NonNull
    static String readVersion(@NonNull File directory) {
        try (InputStream input = new FileInputStream(new File(directory, VERSION_FILE))) {
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            int count;
            while ((count = input.read(buffer)) != -1 && content.size() < 1024) content.write(buffer, 0, count);
            return new String(content.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    static void writeVersion(@NonNull File directory, @NonNull String version) throws IOException {
        File destination = new File(directory, VERSION_FILE);
        File temporary = new File(directory, VERSION_FILE + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write((version + "\n").getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        if (!temporary.renameTo(destination)) throw new IOException("Cannot install " + VERSION_FILE);
    }

    @NonNull
    private static Assets assets(@NonNull Context context) {
        return name -> context.getAssets().open("termux-re-compat/" + name);
    }

    private static void stage(@NonNull Context context, @NonNull File prefix) throws IOException {
        File directory = layerDirectory(prefix);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create compatibility directory");
        for (String name : ASSETS) {
            File destination = name.equals("termux-re-official") ? new File(prefix, "bin/" + name) : new File(directory, name);
            File temporary = new File(destination.getPath() + ".tmp");
            try (InputStream input = assets(context).open(name);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            }
            if (!name.endsWith(".gpg") && !temporary.setExecutable(true, true))
                throw new IOException("Cannot make compatibility command executable");
            if (!temporary.renameTo(destination)) throw new IOException("Cannot install " + name);
        }
    }

    private static void run(@NonNull Context context, @NonNull String action) throws IOException {
        TermuxCommandRunner.Result result = TermuxCommandRunner.runBlocking(context,
            new String[]{"bash", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/termux-re-official", action},
            null, null, 30000);
        if (!result.isSuccessful())
            throw new IOException((result.stderr + " " + (result.error == null ? "" : result.error)).trim());
    }
}
