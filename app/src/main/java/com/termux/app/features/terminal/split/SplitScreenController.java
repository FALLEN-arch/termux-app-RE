package com.termux.app.features.terminal.split;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Shows multiple terminal sessions at once, in the panes of a {@link SplitTerminalLayout}, like
 * Kitty's split layout. Each pane keeps its own running session and its own size.
 *
 * The pane with the input focus always shows the terminal view of the activity (the primary view),
 * so the soft keyboard, the extra keys and everything else that uses the terminal view of the
 * activity work as without a split. Moving the focus to another pane moves the primary view there
 * and brings this pane's secondary view here, so each session stays where it was and keeps its size.
 * When the split is off, all secondary views are removed and the terminal view of the activity is
 * laid out as before.
 */
public final class SplitScreenController implements SplitTerminalLayout.Listener {

    private static final String LOG_TAG = "SplitScreenController";

    private static final String PREFERENCES_NAME = "feature_terminal_split";
    private static final String KEY_TREE = "split_tree";

    /** Same limit as {@link com.termux.app.terminal.TermuxTerminalSessionActivityClient}. */
    private static final int MAX_SESSIONS = 8;

    /** Maximum number of panes in the split screen. */
    private static final int MAX_PANES = 4;

    private static final int MENU_CHOOSE_SESSION = 1;
    private static final int MENU_FOCUS_NEXT = 2;
    private static final int MENU_CLOSE_PANE = 3;
    private static final int MENU_CLOSE_ALL = 4;

    /** Notified when the session of the focused pane changes because the focus moved. */
    public interface Listener {
        void onFocusedPaneChanged();
    }

    private final TermuxActivity mActivity;
    private final SplitTerminalLayout mLayout;
    private final SharedPreferences mPreferences;
    @Nullable private final Listener mListener;

    private boolean mRendererSyncListenerAdded;

    public SplitScreenController(@NonNull TermuxActivity activity, @NonNull SplitTerminalLayout layout,
                                 @Nullable Listener listener) {
        mActivity = activity;
        mLayout = layout;
        mListener = listener;
        mPreferences = activity.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        mLayout.setListener(this);

        activity.getLifecycle().addObserver((LifecycleEventObserver) (source, event) -> {
            if (event == Lifecycle.Event.ON_START) {
                // The secondary views did not get updates while the activity was not visible.
                if (mLayout.isSplit())
                    for (int i = 0; i < mLayout.getLeaves().size(); i++) {
                        SplitTerminalLayout.Leaf leaf = mLayout.getLeaves().get(i);
                        if (leaf != mLayout.getFocusedLeaf() && leaf.view != null)
                            ((TerminalView) leaf.view).onScreenUpdated();
                    }
            } else if (event == Lifecycle.Event.ON_STOP) {
                saveState();
            }
        });
    }

    public boolean isSplit() {
        return mLayout.isSplit();
    }

    @Nullable
    private TerminalView getPrimaryView() {
        return mActivity.getTerminalView();
    }

    /** Get the session shown in the pane of {@code leaf}, or {@code null}. */
    @Nullable
    public TerminalSession getSession(@NonNull SplitTerminalLayout.Leaf leaf) {
        TerminalView primaryView = getPrimaryView();
        if (leaf == mLayout.getFocusedLeaf())
            return primaryView != null ? primaryView.getCurrentSession() : null;
        View view = leaf.view;
        return view instanceof TerminalView ? ((TerminalView) view).getCurrentSession() : null;
    }

    /** The session of the focused pane. */
    @Nullable
    public TerminalSession getFocusedSession() {
        SplitTerminalLayout.Leaf focused = mLayout.getFocusedLeaf();
        return focused != null ? getSession(focused) : null;
    }

    /**
     * Split the focused pane (or create the first split) and show {@code session} in the new pane.
     *
     * @param focusNewPane Whether to move the focus to the new pane.
     */
    @MainThread
    public void split(@NonNull TerminalSession session, boolean focusNewPane) {
        // The first split is always side by side; later splits alternate direction so panes
        // form a grid instead of a single row: split 1 side by side, split 2 stacked within
        // each half, split 3 side by side again within each quarter, etc.
        split(session, focusNewPane, null);
    }

    @MainThread
    private void split(@NonNull TerminalSession session, boolean focusNewPane,
                       @Nullable SplitTerminalLayout.Orientation orientation) {
        TerminalView primaryView = getPrimaryView();
        if (primaryView == null) return;

        TerminalSession currentSession = primaryView.getCurrentSession();
        if (currentSession == null || session == currentSession) return;

        if (mLayout.getLeaves().size() >= MAX_PANES) {
            showMaxPanesDialog();
            return;
        }

        SplitTerminalLayout.Leaf empty;
        if (!mLayout.isSplit()) {
            // First split: always side by side.
            empty = mLayout.splitRoot(SplitTerminalLayout.Orientation.HORIZONTAL, focusNewPane);
        } else {
            SplitTerminalLayout.Leaf focused = mLayout.getFocusedLeaf();
            if (focused == null) return;
            // Alternate: split in the opposite direction of the parent branch.
            empty = mLayout.splitLeaf(focused,
                orientation != null ? orientation : oppositeOf(focused.mParent.orientation),
                focusNewPane);
        }
        if (empty == null) return;

        TerminalView secondaryView = createSecondaryView(empty);
        mLayout.setView(empty, secondaryView);

        if (focusNewPane) {
            // The primary view moved to the sibling pane and keeps the focus; give it the new
            // session, and show the previous session in the empty pane.
            setPrimarySession(session);
            secondaryView.attachSession(currentSession);
        } else {
            // The primary view keeps the current session and the focus; the new session goes to
            // the empty pane.
            secondaryView.attachSession(session);
        }
        secondaryView.onScreenUpdated();
        saveState();
        if (focusNewPane && mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Remove the focused pane. When no pane is left the split is closed. */
    @MainThread
    public void closeFocusedPane() {
        SplitTerminalLayout.Leaf focused = mLayout.getFocusedLeaf();
        if (focused == null) return;
        closeLeaf(focused);
    }

    /** Remove {@code leaf} from the split. */
    @MainThread
    public void closeLeaf(@NonNull SplitTerminalLayout.Leaf leaf) {
        if (!mLayout.getLeaves().contains(leaf)) return;
        if (mLayout.isMaximized())
            mLayout.restorePaneSizes();
        View displaced = mLayout.closeLeaf(leaf);
        if (displaced instanceof TerminalView)
            detachSession((TerminalView) displaced);
        saveState();
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Close every pane, so the primary view takes the whole size again. */
    @MainThread
    public void unsplit() {
        if (mLayout.isMaximized())
            mLayout.restorePaneSizes();
        while (mLayout.isSplit()) {
            SplitTerminalLayout.Leaf focused = mLayout.getFocusedLeaf();
            if (focused == null) break;
            View displaced = mLayout.closeLeaf(focused);
            if (displaced instanceof TerminalView)
                detachSession((TerminalView) displaced);
        }
        mLayout.setWillNotDraw(true);
        mLayout.collectLeaves();
        mLayout.requestLayout();
        saveState();
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Move the input focus to the next pane in focus order, wrapping around. */
    @MainThread
    public void focusNextPane() {
        mLayout.focusNextPane();
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Whether a pane is currently maximized (others shrunk to strips). */
    public boolean isMaximized() {
        return mLayout.isMaximized();
    }

    /** Maximize the focused pane so it takes most of the space, others become thin strips. */
    @MainThread
    public void maximizePane() {
        mLayout.maximizeFocusedPane();
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Restore pane sizes to what they were before maximize. */
    @MainThread
    public void restorePaneSizes() {
        mLayout.restorePaneSizes();
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Show {@code session} in the pane of {@code leaf}. */
    @MainThread
    public void setSession(@NonNull SplitTerminalLayout.Leaf leaf, @NonNull TerminalSession session) {
        TerminalView primaryView = getPrimaryView();
        if (primaryView == null) return;
        if (leaf == mLayout.getFocusedLeaf()) {
            setPrimarySession(session);
            return;
        }
        TerminalView view = secondaryView(leaf);
        if (view == null) return;
        if (view.getCurrentSession() == session) return;
        view.attachSession(session);
        view.onScreenUpdated();
        saveState();
    }

    /** Move the focus to {@code leaf}. */
    @MainThread
    public void focusLeaf(@NonNull SplitTerminalLayout.Leaf leaf) {
        mLayout.focusLeaf(leaf);
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /** Show the session in the primary view, like selecting it in the drawer. */
    private void setPrimarySession(@NonNull TerminalSession session) {
        TerminalView primaryView = getPrimaryView();
        if (primaryView == null) return;
        primaryView.attachSession(session);
        if (mActivity.getTermuxTerminalSessionClient() != null)
            mActivity.getTermuxTerminalSessionClient().setCurrentSession(session);
        if (mActivity.getTermuxTerminalViewClient() != null)
            mActivity.getTermuxTerminalViewClient().setTerminalCursorBlinkerState(mActivity.isVisible());
    }

    /** Called when the text of {@code session} changed, while the activity is visible. */
    public void onTextChanged(@NonNull TerminalSession session) {
        if (!mLayout.isSplit()) return;
        TerminalView primaryView = getPrimaryView();
        if (primaryView != null && primaryView.getCurrentSession() == session) return;
        for (int i = 0; i < mLayout.getLeaves().size(); i++) {
            SplitTerminalLayout.Leaf leaf = mLayout.getLeaves().get(i);
            if (leaf == mLayout.getFocusedLeaf()) continue;
            TerminalView view = secondaryView(leaf);
            if (view != null && view.getCurrentSession() == session)
                view.onScreenUpdated();
        }
    }

    /**
     * Called before {@code session} is set as the current session, like when selected in the drawer.
     *
     * @return Whether it was handled by moving the focus to the pane that shows the session.
     */
    public boolean onSetCurrentSession(@Nullable TerminalSession session) {
        if (!mLayout.isSplit() || session == null) return false;
        TerminalView primaryView = getPrimaryView();
        TerminalSession focusedSession = primaryView != null ? primaryView.getCurrentSession() : null;
        if (session == focusedSession) return false;

        for (int i = 0; i < mLayout.getLeaves().size(); i++) {
            SplitTerminalLayout.Leaf leaf = mLayout.getLeaves().get(i);
            if (leaf != mLayout.getFocusedLeaf() && getSession(leaf) == session) {
                focusLeaf(leaf);
                return true;
            }
        }
        return false;
    }

    /** Called when sessions were added, removed or renamed. */
    public void onSessionsChanged() {
        if (!mLayout.isSplit()) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        TerminalView primaryView = getPrimaryView();
        TerminalSession focusedSession = primaryView != null ? primaryView.getCurrentSession() : null;
        boolean focusedAlive = focusedSession != null && service.getIndexOfSession(focusedSession) >= 0;

        List<SplitTerminalLayout.Leaf> leaves = new ArrayList<>(mLayout.getLeaves());
        for (int i = 0; i < leaves.size(); i++) {
            SplitTerminalLayout.Leaf leaf = leaves.get(i);
            if (!mLayout.getLeaves().contains(leaf)) continue; // may have been closed
            TerminalSession session = getSession(leaf);
            if (session == null) continue;
            boolean alive = service.getIndexOfSession(session) >= 0;
            if (!alive) {
                TerminalSession replacement = findOtherSession(session);
                if (replacement != null) setSession(leaf, replacement);
                else closeLeaf(leaf);
            }
        }

        if (!focusedAlive) {
            TerminalSession replacement = findOtherSession(focusedSession);
            if (replacement != null) setPrimarySession(replacement);
            else if (mLayout.isSplit()) unsplit();
        }
    }

    /** Called when the activity connected to the service, to restore the split. */
    public void onServiceConnected() {
        restoreState();
    }

    /** Split the terminal, or show the options if already split. Called from the Tools dialog. */
    public void open() {
        if (mLayout.isSplit()) {
            showOptionsDialog();
            return;
        }
        TerminalView primaryView = getPrimaryView();
        if (primaryView == null || primaryView.getCurrentSession() == null) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        if (service.getTermuxSessionsSize() >= MAX_SESSIONS) {
            showMaxSessionsDialog();
            return;
        }
        // The only session, so show a new one next to it.
        TerminalSession newSession = createSession();
        if (newSession != null) split(newSession, true);
    }

    /** Let the user choose the session of the focused pane, or a new session. */
    private void showSessionPicker() {
        TerminalView primaryView = getPrimaryView();
        if (primaryView == null || primaryView.getCurrentSession() == null) return;
        final TerminalSession focusedSession = primaryView.getCurrentSession();
        final List<TerminalSession> sessions = getOtherSessions(focusedSession);
        TermuxService service = mActivity.getTermuxService();

        List<CharSequence> names = new ArrayList<>();
        for (TerminalSession session : sessions)
            names.add(getSessionName(service, session));
        names.add(mActivity.getString(R.string.feature_terminal_split_new_session));

        new MaterialAlertDialogBuilder(mActivity)
            .setTitle(R.string.feature_terminal_split_choose_session)
            .setItems(names.toArray(new CharSequence[0]), (dialog, which) -> {
                if (which < sessions.size()) {
                    SplitTerminalLayout.Leaf focused = mLayout.getFocusedLeaf();
                    if (focused != null) setSession(focused, sessions.get(which));
                } else {
                    TerminalSession newSession = createSession();
                    if (newSession != null) {
                        SplitTerminalLayout.Leaf focused2 = mLayout.getFocusedLeaf();
                        if (focused2 != null) split(newSession, false);
                    }
                }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void showOptionsDialog() {
        List<CharSequence> options = new ArrayList<>();
        options.add(mActivity.getString(R.string.feature_terminal_split_choose_session));
        options.add(mActivity.getString(R.string.feature_terminal_split_focus_next));
        final int maximizeIndex = options.size();
        options.add(mLayout.isMaximized()
            ? mActivity.getString(R.string.feature_terminal_split_restore_panes)
            : mActivity.getString(R.string.feature_terminal_split_maximize_pane));
        final int closePaneIndex = options.size();
        options.add(mActivity.getString(R.string.feature_terminal_split_close_pane));
        final int closeAllIndex = options.size();
        options.add(mActivity.getString(R.string.feature_terminal_split_close_all));

        new MaterialAlertDialogBuilder(mActivity)
            .setTitle(R.string.feature_terminal_split_title)
            .setItems(options.toArray(new CharSequence[0]), (dialog, which) -> {
                if (which == 0) showSessionPicker();
                else if (which == 1) focusNextPane();
                else if (which == maximizeIndex) {
                    if (mLayout.isMaximized()) restorePaneSizes(); else maximizePane();
                } else if (which == closePaneIndex) closeFocusedPane();
                else if (which == closeAllIndex) unsplit();
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    @NonNull
    private static String getSessionName(@Nullable TermuxService service, @NonNull TerminalSession session) {
        int index = service != null ? service.getIndexOfSession(session) : -1;
        StringBuilder name = new StringBuilder("[").append(index + 1).append(']');
        if (!TextUtils.isEmpty(session.mSessionName))
            name.append(' ').append(session.mSessionName);
        String title = session.getTitle();
        if (!TextUtils.isEmpty(title))
            name.append(TextUtils.isEmpty(session.mSessionName) ? " " : " - ").append(title);
        return name.toString();
    }

    /** Create a new session in the current directory, without showing it. */
    @Nullable
    private TerminalSession createSession() {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;
        if (service.getTermuxSessionsSize() >= MAX_SESSIONS) {
            new MaterialAlertDialogBuilder(mActivity).setTitle(R.string.title_max_terminals_reached)
                .setMessage(R.string.msg_max_terminals_reached).setPositiveButton(android.R.string.ok, null).show();
            return null;
        }

        TerminalView primaryView = getPrimaryView();
        TerminalSession currentSession = primaryView != null ? primaryView.getCurrentSession() : null;
        String workingDirectory = currentSession != null ? currentSession.getCwd() :
            mActivity.getProperties().getDefaultWorkingDirectory();
        TermuxSession termuxSession = service.createTermuxSession(null, null, null, workingDirectory, false, null);
        if (termuxSession == null) return null;
        mActivity.termuxSessionListNotifyUpdated();
        return termuxSession.getTerminalSession();
    }

    private boolean isSessionAlive(@NonNull TerminalSession session) {
        TermuxService service = mActivity.getTermuxService();
        return service != null && service.getIndexOfSession(session) >= 0;
    }

    /** Get the sessions other than {@code exclude}, in the order of the drawer. */
    @NonNull
    private List<TerminalSession> getOtherSessions(@Nullable TerminalSession exclude) {
        List<TerminalSession> sessions = new ArrayList<>();
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return sessions;
        for (TermuxSession termuxSession : new ArrayList<>(service.getTermuxSessions())) {
            TerminalSession session = termuxSession.getTerminalSession();
            if (session != exclude) sessions.add(session);
        }
        return sessions;
    }

    /** Find a session to show in a pane, the one after {@code exclude} if possible. */
    @Nullable
    private TerminalSession findOtherSession(@Nullable TerminalSession exclude) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;
        List<TerminalSession> sessions = getOtherSessions(exclude);
        if (sessions.isEmpty()) return null;
        int index = exclude != null ? service.getIndexOfSession(exclude) : -1;
        return index >= 0 && index < sessions.size() ? sessions.get(index) :
            sessions.get(sessions.size() - 1);
    }

    /** The secondary (non-focus) view of {@code leaf}, creating it on first use. */
    @Nullable
    private TerminalView secondaryView(@NonNull SplitTerminalLayout.Leaf leaf) {
        View view = leaf.view;
        if (view instanceof TerminalView) return (TerminalView) view;
        if (view != null) return null;
        return createSecondaryView(leaf);
    }

    @NonNull
    private TerminalView createSecondaryView(@NonNull SplitTerminalLayout.Leaf leaf) {
        TerminalView view = (TerminalView) LayoutInflater.from(mActivity)
            .inflate(R.layout.feature_terminal_split_pane, mLayout, false);
        SplitPaneViewClient client = new SplitPaneViewClient(mActivity, this, leaf);
        client.setView(view);
        view.setTerminalViewClient(client);
        // The window background is the one of the session of the primary view.
        view.setDrawTerminalBackgroundColor(true);
        TerminalView primaryView = getPrimaryView();
        if (primaryView != null && primaryView.mRenderer != null)
            view.setRenderer(primaryView.mRenderer);
        return view;
    }

    private void detachSession(@NonNull TerminalView view) {
        view.attachSession(null);
    }

    /** Keep the text size, typeface and background image of every secondary view the same as of
     *  the primary view. */
    private final android.view.ViewTreeObserver.OnPreDrawListener mRendererSyncListener = () -> {
        syncRenderer();
        return true;
    };

    private void syncRenderer() {
        TerminalView primaryView = getPrimaryView();
        if (!mLayout.isSplit() || primaryView == null) return;
        for (int i = 0; i < mLayout.getLeaves().size(); i++) {
            SplitTerminalLayout.Leaf leaf = mLayout.getLeaves().get(i);
            if (leaf == mLayout.getFocusedLeaf()) continue;
            TerminalView view = secondaryView(leaf);
            if (view == null || view.mRenderer == null) continue;
            if (primaryView.mRenderer != null && view.mRenderer != primaryView.mRenderer)
                view.setRenderer(primaryView.mRenderer);
            if (view.getTerminalBackgroundImage() != primaryView.getTerminalBackgroundImage()
                || view.getTerminalBackgroundAlpha() != primaryView.getTerminalBackgroundAlpha())
                view.setTerminalBackgroundImage(primaryView.getTerminalBackgroundImage(),
                    primaryView.getTerminalBackgroundAlpha());
        }
    }

    private void addRendererSyncListener() {
        if (mRendererSyncListenerAdded) return;
        mLayout.getViewTreeObserver().addOnPreDrawListener(mRendererSyncListener);
        mRendererSyncListenerAdded = true;
    }

    private void removeRendererSyncListener() {
        if (!mRendererSyncListenerAdded) return;
        mLayout.getViewTreeObserver().removeOnPreDrawListener(mRendererSyncListener);
        mRendererSyncListenerAdded = false;
    }

    // ------------------------------------------------------------------ persistence

    private void saveState() {
        if (!mLayout.isSplit()) {
            mPreferences.edit().remove(KEY_TREE).apply();
            removeRendererSyncListener();
            return;
        }
        addRendererSyncListener();

        List<SplitTerminalLayout.Leaf> leaves = mLayout.getLeaves();
        int focusedIndex = leaves.indexOf(mLayout.getFocusedLeaf());
        try {
            JSONObject tree = new JSONObject();
            tree.put("v", 1);
            tree.put("f", focusedIndex);
            tree.put("r", writeNode(mLayout.getRoot()));
            mPreferences.edit().putString(KEY_TREE, tree.toString()).apply();
        } catch (JSONException e) {
            Logger.logDebug(LOG_TAG, "Failed to save split state: " + e);
        }
    }

    private void restoreState() {
        String json = mPreferences.getString(KEY_TREE, null);
        if (json == null) return;
        try {
            JSONObject tree = new JSONObject(json);
            int version = tree.getInt("v");
            if (version != 1) return;
            int focusedIndex = tree.getInt("f");
            SplitTerminalLayout.Node root = readNode(tree.getJSONObject("r"));
            if (!(root instanceof SplitTerminalLayout.Node)) return;
            applyTree(root, focusedIndex);
        } catch (JSONException e) {
            Logger.logDebug(LOG_TAG, "Failed to restore split state: " + e);
        }
    }

    /**
     * Rebuild the split tree to match {@code root}, then show the persisted session in every pane
     * and move the focus to {@code focusedIndex}.
     */
    @MainThread
    private void applyTree(@NonNull SplitTerminalLayout.Node root, int focusedIndex) {
        if (mLayout.isSplit()) unsplit();
        TerminalView primaryView = getPrimaryView();
        if (primaryView == null || primaryView.getCurrentSession() == null) return;

        SplitTerminalLayout.Leaf rootLeaf = null;
        if (mLayout.getRoot() instanceof SplitTerminalLayout.Leaf)
            rootLeaf = (SplitTerminalLayout.Leaf) mLayout.getRoot();
        if (rootLeaf == null) return;
        buildTree(root, rootLeaf);

        List<SplitTerminalLayout.Leaf> leaves = mLayout.getLeaves();
        if (leaves.isEmpty()) return;
        if (focusedIndex < 0 || focusedIndex >= leaves.size()) focusedIndex = 0;
        SplitTerminalLayout.Leaf focused = leaves.get(focusedIndex);

        // Collect the persisted session handle per leaf (depth-first order matches getLeaves).
        List<String> handles = new ArrayList<>();
        collectHandles(root, handles);

        // Move the focus to the persisted leaf, then assign each persisted session to its pane.
        if (focused != mLayout.getFocusedLeaf())
            mLayout.focusLeaf(focused);

        TerminalSession primarySession = primaryView.getCurrentSession();
        for (int i = 0; i < leaves.size(); i++) {
            SplitTerminalLayout.Leaf leaf = leaves.get(i);
            String handle = i < handles.size() ? handles.get(i) : null;
            TerminalSession session = handle != null ? findSessionByHandle(handle) : null;
            if (leaf == focused) {
                if (session != null && session != primarySession)
                    setPrimarySession(session);
            } else {
                TerminalView view = secondaryView(leaf);
                if (view == null) continue;
                TerminalSession current = view.getCurrentSession();
                if (session != null && session != current)
                    view.attachSession(session);
                else if (session == null && current != null)
                    view.attachSession(null);
                view.onScreenUpdated();
            }
        }
        saveState();
        if (mListener != null) mListener.onFocusedPaneChanged();
    }

    /**
     * Recursively build the layout tree to match {@code node}, starting from {@code leaf} which is
     * the layout leaf that corresponds to {@code node}.
     */
    private void buildTree(@NonNull SplitTerminalLayout.Node node,
                           @NonNull SplitTerminalLayout.Leaf leaf) {
        if (!(node instanceof SplitTerminalLayout.Branch)) return;
        SplitTerminalLayout.Branch branch = (SplitTerminalLayout.Branch) node;
        SplitTerminalLayout.Leaf second;
        if (leaf.mParent == null) {
            // leaf is the root: turn it into a branch.
            second = mLayout.splitRoot(branch.orientation, false);
        } else {
            second = mLayout.splitLeaf(leaf, branch.orientation, false);
        }
        if (second == null) return;
        SplitTerminalLayout.Leaf first = leaf;
        SplitTerminalLayout.Branch layoutBranch = first.mParent;
        if (layoutBranch == null) return;
        layoutBranch.weights.clear();
        for (int i = 0; i < branch.weights.size(); i++)
            layoutBranch.weights.add(branch.weights.get(i));
        while (layoutBranch.weights.size() < branch.children.size())
            layoutBranch.weights.add(0.5f);
        buildTree(branch.children.get(0), first);
        buildTree(branch.children.get(1), second);
    }

    private void collectHandles(@NonNull SplitTerminalLayout.Node node,
                                @NonNull List<String> handles) {
        if (node instanceof SplitTerminalLayout.Leaf) {
            SplitTerminalLayout.Leaf leaf = (SplitTerminalLayout.Leaf) node;
            handles.add(leaf.mSessionHandle);
        } else {
            SplitTerminalLayout.Branch branch = (SplitTerminalLayout.Branch) node;
            for (int i = 0; i < branch.children.size(); i++)
                collectHandles(branch.children.get(i), handles);
        }
    }

    @Nullable
    private TerminalSession findSessionByHandle(@Nullable String handle) {
        if (handle == null) return null;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;
        return service.getTerminalSessionForHandle(handle);
    }

    private JSONObject writeNode(@NonNull SplitTerminalLayout.Node node) throws JSONException {
        if (node instanceof SplitTerminalLayout.Leaf) {
            SplitTerminalLayout.Leaf leaf = (SplitTerminalLayout.Leaf) node;
            JSONObject o = new JSONObject();
            o.put("t", "l");
            o.put("s", handleOf(getSession(leaf)));
            return o;
        }
        SplitTerminalLayout.Branch branch = (SplitTerminalLayout.Branch) node;
        JSONObject o = new JSONObject();
        o.put("t", "b");
        o.put("o", branch.orientation == SplitTerminalLayout.Orientation.HORIZONTAL ? "H" : "V");
        JSONArray weights = new JSONArray();
        for (int i = 0; i < branch.weights.size(); i++)
            weights.put(branch.weights.get(i));
        o.put("w", weights);
        JSONArray children = new JSONArray();
        for (int i = 0; i < branch.children.size(); i++)
            children.put(writeNode(branch.children.get(i)));
        o.put("c", children);
        return o;
    }

    @Nullable
    private static SplitTerminalLayout.Node readNode(@NonNull JSONObject o)
            throws JSONException {
        String type = o.getString("t");
        if ("l".equals(type)) {
            SplitTerminalLayout.Leaf leaf = new SplitTerminalLayout.Leaf();
            String handle = o.optString("s", null);
            if (!TextUtils.isEmpty(handle))
                leaf.mSessionHandle = handle;
            return leaf;
        }
        if ("b".equals(type)) {
            SplitTerminalLayout.Branch branch = new SplitTerminalLayout.Branch(
                "H".equals(o.optString("o", "V")) ?
                    SplitTerminalLayout.Orientation.HORIZONTAL :
                    SplitTerminalLayout.Orientation.VERTICAL);
            JSONArray weights = o.optJSONArray("w");
            if (weights != null) {
                for (int i = 0; i < weights.length(); i++)
                    branch.weights.add((float) weights.optDouble(i, 0.5));
            }
            JSONArray children = o.getJSONArray("c");
            for (int i = 0; i < children.length(); i++) {
                SplitTerminalLayout.Node child = readNode(children.getJSONObject(i));
                branch.children.add(child);
                child.mParent = branch;
            }
            return branch;
        }
        return null;
    }

    @Nullable
    private static String handleOf(@Nullable TerminalSession session) {
        return session != null ? session.mHandle : null;
    }

    // ------------------------------------------------------------------ SplitTerminalLayout.Listener

    @Override
    public void onPaneTapped(@NonNull SplitTerminalLayout.Leaf leaf) {
        focusLeaf(leaf);
    }

    @Override
    public void onDividerClicked(@NonNull SplitDividerView divider) {
        showOptionsDialog();
    }

    @Override
    public void onDividerCommitted(@NonNull SplitDividerView divider, float delta) {
        saveState();
    }

    private void showMaxSessionsDialog() {
        new MaterialAlertDialogBuilder(mActivity).setTitle(R.string.title_max_terminals_reached)
            .setMessage(R.string.msg_max_terminals_reached).setPositiveButton(android.R.string.ok, null).show();
    }

    private void showMaxPanesDialog() {
        new MaterialAlertDialogBuilder(mActivity)
            .setTitle(R.string.feature_terminal_split_title)
            .setMessage(R.string.msg_max_panes_reached)
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    /** The opposite of {@code orientation}: HORIZONTAL <-> VERTICAL. */
    @NonNull
    private static SplitTerminalLayout.Orientation oppositeOf(
        @NonNull SplitTerminalLayout.Orientation orientation) {
        return orientation == SplitTerminalLayout.Orientation.HORIZONTAL
            ? SplitTerminalLayout.Orientation.VERTICAL
            : SplitTerminalLayout.Orientation.HORIZONTAL;
    }
}
