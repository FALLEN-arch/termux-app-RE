package com.termux.app.features.input;

import android.widget.*;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.util.*;

public final class HistoryManager {
    private final TermuxActivity activity;
    private final List<Item> entries = new ArrayList<>(), shown = new ArrayList<>();
    private ListView list;
    private EditText search;
    private CheckBox favourites;
    private TextView status;
    private Set<String> bookmarks;

    /** History files above this size are not loaded, to keep the memory use low. */
    private static final int MAX_HISTORY_MB = 8;

    private static final class Item {
        final File path;
        /** The history file as read with {@link InputFiles#readRaw}. */
        final String snapshot;
        final InputFiles.Entry entry;

        Item(File p, String s, InputFiles.Entry e) {
            path = p;
            snapshot = s;
            entry = e;
        }

        @Override
        public String toString() {
            return entry.command;
        }
    }

    private HistoryManager(TermuxActivity a) {
        activity = a;
        bookmarks =
                new HashSet<>(
                        InputActions.prefs(a).getStringSet("bookmarks", Collections.emptySet()));
    }

    public static void open(TermuxActivity a) {
        new HistoryManager(a).show();
    }

    private void show() {
        LinearLayout content = InputUi.column(activity);
        search =
                InputUi.field(
                        activity,
                        content,
                        activity.getString(com.termux.R.string.feature_input_history_search_hint),
                        "");
        search.setSingleLine(true);
        favourites = new CheckBox(activity);
        favourites.setText(activity.getString(com.termux.R.string.feature_input_history_bookmarks_only));
        content.addView(favourites);
        status = new TextView(activity);
        status.setText(activity.getString(com.termux.R.string.feature_input_history_loading));
        content.addView(status);
        list = new ListView(activity);
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        InputUi.watch(search, this::filter);
        favourites.setOnCheckedChangeListener((v, c) -> filter());
        list.setOnItemClickListener((p, v, pos, id) -> options(shown.get(pos)));
        androidx.appcompat.app.AlertDialog dialog =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(activity.getString(com.termux.R.string.feature_input_history_title))
                        .setView(content)
                        .setNegativeButton(
                                activity.getString(com.termux.R.string.feature_input_history_close), null)
                        .setNeutralButton(
                                activity.getString(com.termux.R.string.feature_input_history_refresh), null)
                        .create();
        dialog.show();
        dialog.getWindow()
                .setLayout(
                        -1, (int) (activity.getResources().getDisplayMetrics().heightPixels * .8));
        dialog.getButton(-3).setOnClickListener(v -> load());
        load();
    }

    private void load() {
        list.setEnabled(false);
        new Thread(
                        () -> {
                            List<Item> loaded = new ArrayList<>();
                            String error = null;
                            Exception cause = null;
                            String[] names = {
                                ".bash_history", ".zsh_history", ".local/share/fish/fish_history"
                            };
                            String[] shells = {"bash", "zsh", "fish"};
                            for (int i = 0; i < names.length; i++) {
                                File p = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, names[i]);
                                if (!p.isFile()) continue;
                                if (p.length() > MAX_HISTORY_MB * 1024L * 1024L) {
                                    error =
                                            activity.getString(
                                                    com.termux.R.string
                                                            .feature_input_history_too_large,
                                                    p.getName(),
                                                    MAX_HISTORY_MB);
                                    cause = null;
                                    continue;
                                }
                                try {
                                    // Read as bytes: history files are not always valid UTF-8.
                                    String text = InputFiles.readRaw(p);
                                    for (InputFiles.Entry e :
                                            InputFiles.history(text, shells[i]))
                                        loaded.add(new Item(p, text, e));
                                } catch (Exception e) {
                                    error =
                                            activity.getString(
                                                    com.termux.R.string
                                                            .feature_input_history_read_failed,
                                                    p.getName());
                                    cause = e;
                                }
                            }
                            Collections.reverse(loaded);
                            final String message = error;
                            final Exception messageCause = cause;
                            activity.runOnUiThread(
                                    () -> {
                                        if (activity.isFinishing()) return;
                                        entries.clear();
                                        entries.addAll(loaded);
                                        list.setEnabled(true);
                                        filter();
                                        if (message != null)
                                            status.setText(
                                                    InputUi.withDetails(
                                                            activity, message, messageCause));
                                    });
                        },
                        "input-history-load")
                .start();
    }

    private void filter() {
        shown.clear();
        String q = search.getText().toString().toLowerCase(Locale.ROOT);
        Set<String> seen = new HashSet<>();
        for (Item item : entries)
            if (item.entry.command.toLowerCase(Locale.ROOT).contains(q)
                    && (!favourites.isChecked() || bookmarks.contains(item.entry.command))
                    && seen.add(item.entry.command)) shown.add(item);
        // Bookmarks remain usable even after the shell rotates its history.
        for (String command : bookmarks)
            if (command.toLowerCase(Locale.ROOT).contains(q) && seen.add(command))
                shown.add(new Item(null, "", new InputFiles.Entry(command, 0, 0)));
        list.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, shown));
        status.setText(
                shown.isEmpty()
                        ? activity.getString(com.termux.R.string.feature_input_history_empty)
                        : activity.getResources()
                                .getQuantityString(
                                        com.termux.R.plurals.feature_input_history_count,
                                        shown.size(),
                                        shown.size()));
    }

    private void options(Item item) {
        String cmd = item.entry.command;
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(com.termux.R.string.feature_input_history_command_title))
                .setMessage(cmd)
                .setPositiveButton(
                        activity.getString(com.termux.R.string.feature_input_history_use),
                        (d, w) -> InputActions.commandOptions(activity, cmd))
                .setNeutralButton(
                        bookmarks.contains(cmd)
                                ? activity.getString(com.termux.R.string.feature_input_history_remove_bookmark)
                                : activity.getString(com.termux.R.string.feature_input_history_bookmark),
                        (d, w) -> {
                            if (!bookmarks.remove(cmd)) bookmarks.add(cmd);
                            InputActions.prefs(activity)
                                    .edit()
                                    .putStringSet("bookmarks", new HashSet<>(bookmarks))
                                    .apply();
                            filter();
                        })
                .setNegativeButton(
                        activity.getString(com.termux.R.string.feature_input_history_more),
                        (d, w) ->
                                new MaterialAlertDialogBuilder(activity)
                                        .setItems(
                                                new String[] {
                                                    activity.getString(
                                                            com.termux.R.string
                                                                    .feature_input_history_save_to_actions),
                                                    activity.getString(
                                                            com.termux.R.string
                                                                    .feature_input_history_delete_occurrence)
                                                },
                                                (x, choice) -> {
                                                    if (choice == 0)
                                                        InputActions.saveCommand(
                                                                activity, cmd, cmd);
                                                    else delete(item);
                                                })
                                        .show())
                .show();
    }

    private void delete(Item item) {
        if (item.path == null) {
            activity.showToast(
                    activity.getString(com.termux.R.string.feature_input_history_bookmark_only_entry), false);
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(com.termux.R.string.feature_input_history_delete_title))
                .setMessage(
                        activity.getString(
                                com.termux.R.string.feature_input_history_delete_message,
                                item.path.getName()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(
                        activity.getString(com.termux.R.string.feature_input_history_delete_confirm),
                        (d, w) ->
                                new Thread(
                                                () -> {
                                                    try {
                                                        // Bytes are written back unchanged, except the deleted entry.
                                                        String current =
                                                                InputFiles.readRaw(item.path);
                                                        if (!current.equals(item.snapshot)) {
                                                            activity.runOnUiThread(
                                                                    () ->
                                                                            InputUi.error(
                                                                                    activity,
                                                                                    activity
                                                                                            .getString(
                                                                                                    com.termux.R.string
                                                                                                            .feature_input_history_changed),
                                                                                    null));
                                                            return;
                                                        }
                                                        InputFiles.replaceRaw(
                                                                item.path,
                                                                InputFiles.deleteHistory(
                                                                        current, item.entry),
                                                                true);
                                                        activity.runOnUiThread(this::load);
                                                    } catch (Exception e) {
                                                        activity.runOnUiThread(
                                                                () ->
                                                                        InputUi.error(
                                                                                activity,
                                                                                activity.getString(
                                                                                        com.termux.R.string
                                                                                                .feature_input_history_delete_failed,
                                                                                        item.path
                                                                                                .getName()),
                                                                                e));
                                                    }
                                                },
                                                "input-history-delete")
                                        .start())
                .show();
    }
}
