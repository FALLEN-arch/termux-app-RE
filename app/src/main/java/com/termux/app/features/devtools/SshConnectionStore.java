package com.termux.app.features.devtools;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Stores SSH connections in private SharedPreferences and optionally syncs them as Host blocks
 * inside a clearly marked managed block in {@code ~/.ssh/config}, leaving manual edits outside
 * that block untouched.
 */
public final class SshConnectionStore {

    /** Preferences file for the devtools area. */
    public static final String PREFS_NAME = "termux_re_devtools";
    private static final String LOG_TAG = "SshConnectionStore";
    private static final String KEY_CONNECTIONS = "ssh_connections";
    private static final String KEY_GIT_RECENT = "git_recent_repos";
    private static final int MAX_RECENT_REPOS = 10;

    private SshConnectionStore() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Load all saved connections, in saved order. Never returns null. */
    @NonNull
    public static List<SshConnection> load(@NonNull Context context) {
        String json = prefs(context).getString(KEY_CONNECTIONS, "[]");
        List<SshConnection> connections = SshConnection.listFromJson(json);
        return connections != null ? connections : new ArrayList<>();
    }

    /**
     * Save connections and update the managed block in {@code ~/.ssh/config}.
     *
     * @return {@code null}, or a message for the user if {@code ~/.ssh/config} could not be
     *     updated. The connections are saved in the app either way.
     */
    @Nullable
    public static String save(@NonNull Context context, @NonNull List<SshConnection> connections) {
        prefs(context).edit().putString(KEY_CONNECTIONS, SshConnection.listToJson(connections)).apply();
        try {
            syncConfig(connections);
            return null;
        } catch (SshConfigCodec.DamagedMarkersException e) {
            Logger.logError(LOG_TAG, "Not updating " + configFile() + ": " + e.getMessage());
            return context.getString(R.string.feature_devtools_ssh_config_markers_damaged);
        } catch (IOException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to update " + configFile(), e);
            String detail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return context.getString(R.string.feature_devtools_ssh_config_failed, detail);
        }
    }

    /**
     * Put {@code connection} into {@code connections}. When an existing connection is edited, it
     * takes the place of the one labelled {@code previousLabel}, so a renamed connection is not
     * kept twice under its old and its new label. A new connection is added at the end. Labels
     * are compared ignoring case, like ssh compares Host patterns.
     *
     * @param previousLabel The label of the edited connection, or {@code null} for a new one.
     * @return {@code false}, without changing the list, if another connection already has the
     *     label of {@code connection}.
     */
    static boolean put(@NonNull List<SshConnection> connections, @Nullable String previousLabel,
                       @NonNull SshConnection connection) {
        int previous = -1;
        for (int i = 0; i < connections.size(); i++) {
            String label = connections.get(i).label;
            if (previousLabel != null && previous == -1 && label.equalsIgnoreCase(previousLabel)) {
                previous = i;
            } else if (label.equalsIgnoreCase(connection.label)) {
                return false;
            }
        }
        if (previous == -1) {
            connections.add(connection);
        } else {
            connections.set(previous, connection);
        }
        return true;
    }

    /** Delete the connection with this label, then save. Returns like {@link #save}. */
    @Nullable
    public static String delete(@NonNull Context context, @NonNull String label) {
        List<SshConnection> connections = load(context);
        for (int i = connections.size() - 1; i >= 0; i--) {
            if (connections.get(i).label.equalsIgnoreCase(label)) connections.remove(i);
        }
        return save(context, connections);
    }

    /** The user's ssh config file. */
    @NonNull
    public static File configFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH + "/.ssh/config");
    }

    /**
     * Read {@code ~/.ssh/config}.
     *
     * @return The text, or {@code null} if there is no such file.
     * @throws IOException if the file exists but can't be read.
     */
    @Nullable
    public static String readConfigFile() throws IOException {
        File file = configFile();
        return file.exists() ? readFile(file) : null;
    }

    @NonNull
    private static String readFile(@NonNull File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Update the managed block in {@code ~/.ssh/config}, see {@link #writeConfig}. */
    public static void syncConfig(@NonNull List<SshConnection> connections)
        throws IOException, SshConfigCodec.DamagedMarkersException {
        writeConfig(configFile(), connections);
    }

    /**
     * Update the managed block in the ssh config {@code file}. The file is not written if its text
     * would not change, or if no connection is synced and it has no managed block. A file that
     * exists but can't be read is never treated as empty. The new text is written to a temporary
     * file in the same directory, flushed to the disk and renamed over the file, so the file is
     * never left half written. It is only readable and writable by the app (0600), which ssh
     * requires. A symbolic link, like to a config in a dotfiles repository, is kept, and the file
     * it points to is updated.
     *
     * @return Whether the file was written.
     */
    static boolean writeConfig(@NonNull File file, @NonNull List<SshConnection> connections)
        throws IOException, SshConfigCodec.DamagedMarkersException {
        String existing = file.exists() ? readFile(file) : null;
        String updated = SshConfigCodec.updatedConfig(existing, connections);
        if (updated == null) return false;

        File target = existing != null ? file.getCanonicalFile() : file;
        File parent = target.getAbsoluteFile().getParentFile();
        if (parent == null) throw new IOException("No directory for " + target);
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not create " + parent);

        File temp = new File(parent, "." + target.getName() + ".termux-re-tmp");
        try {
            if (temp.exists() && !temp.delete()) throw new IOException("Could not delete " + temp);
            try (FileOutputStream out = new FileOutputStream(temp)) {
                setOwnerOnlyPermissions(temp);
                out.write(updated.getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            }
            if (!temp.renameTo(target)) throw new IOException("Could not replace " + target);
        } finally {
            if (temp.exists()) //noinspection ResultOfMethodCallIgnored
                temp.delete();
        }
        return true;
    }

    /** Set the permissions of {@code file} to 0600. */
    private static void setOwnerOnlyPermissions(@NonNull File file) throws IOException {
        boolean ok = file.setReadable(false, false) & file.setWritable(false, false)
            & file.setExecutable(false, false)
            & file.setReadable(true, true) & file.setWritable(true, true);
        if (!ok) throw new IOException("Could not set the permissions of " + file);
    }

    /** Recent repositories for the Git integration, most recent first. */
    @NonNull
    public static List<String> recentRepos(@NonNull Context context) {
        Set<String> stored = prefs(context).getStringSet(KEY_GIT_RECENT, null);
        if (stored == null) return new ArrayList<>();
        List<String> repos = new ArrayList<>(stored);
        Collections.sort(repos);
        return repos;
    }

    /** Remember a repository path, keeping at most {@link #MAX_RECENT_REPOS} entries. */
    public static void rememberRepo(@NonNull Context context, @NonNull String repo) {
        Set<String> stored = prefs(context).getStringSet(KEY_GIT_RECENT, null);
        LinkedHashSet<String> repos = stored == null ? new LinkedHashSet<>() : new LinkedHashSet<>(stored);
        repos.remove(repo);
        repos.add(repo);
        while (repos.size() > MAX_RECENT_REPOS) {
            repos.remove(repos.iterator().next());
        }
        prefs(context).edit().putStringSet(KEY_GIT_RECENT, repos).apply();
    }
}
