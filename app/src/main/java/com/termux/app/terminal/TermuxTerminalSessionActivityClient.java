package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.ListView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.termux.R;
import com.termux.app.features.sessions.ProfileStore;
import com.termux.app.features.sessions.ProfilesActivity;
import com.termux.app.features.sessions.SessionInfo;
import com.termux.app.features.sessions.SessionListModel;
import com.termux.app.features.sessions.SessionNotifications;
import com.termux.app.features.sessions.SessionPersistence;
import com.termux.app.features.sessions.SessionRegistry;
import com.termux.app.features.sessions.SessionStartup;
import com.termux.app.features.sessions.TerminalProfile;
import com.termux.app.features.sessions.SessionWorkspaces;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.interact.TextInputDialogUtils;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.TermuxConstants;
import com.termux.app.TermuxService;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.io.BellHandler;
import com.termux.shared.logger.Logger;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.TextStyle;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.WeakHashMap;

/** The {@link TerminalSessionClient} implementation that may require an {@link Activity} for its interface methods. */
public class TermuxTerminalSessionActivityClient extends TermuxTerminalSessionClientBase {

    private final TermuxActivity mActivity;

    private static final int MAX_SESSIONS = 8;

    private SoundPool mBellSoundPool;

    private int mBellSoundId;

    /**
     * The min time in milliseconds between toasts shown for title changes of the same session, so
     * that a session that keeps changing its title, like with a spinner, does not flood toasts.
     */
    static final long TITLE_CHANGE_TOAST_MIN_INTERVAL = 5000;

    /** The time a toast was last shown for a title change of a session. */
    private final Map<TerminalSession, Long> mTitleChangeToastTimes = new WeakHashMap<>();

    /** The font size of the profile of the current session, or 0 if the font size of the terminal is used. */
    private int mProfileFontSize;

    private static final String LOG_TAG = "TermuxTerminalSessionActivityClient";

    public TermuxTerminalSessionActivityClient(TermuxActivity activity) {
        this.mActivity = activity;
    }

    /**
     * Should be called when mActivity.onCreate() is called
     */
    public void onCreate() {
        // Set terminal fonts and colors
        checkForFontAndColors();
    }

    /**
     * Should be called when mActivity.onStart() is called
     */
    public void onStart() {
        SessionNotifications.setVisibleActivity(mActivity);

        // The service has connected, but data may have changed since we were last in the foreground.
        // Get the session stored in shared preferences stored by {@link #onStop} if its valid,
        // otherwise get the last session currently running.
        if (mActivity.getTermuxService() != null) {
            setCurrentSession(getCurrentStoredSessionOrLast());
            termuxSessionListNotifyUpdated();

            // The user asked to start a session from the profiles manager.
            ProfilesActivity.startPendingSession(mActivity);
        }

        // The current terminal session may have changed while being away, force
        // a refresh of the displayed terminal.
        mActivity.getTerminalView().onScreenUpdated();

        // Terminal view features, like the terminal search, did not follow the output while away.
        if (mActivity.getTerminalFeaturesController() != null)
            mActivity.getTerminalFeaturesController().onStart();
    }

    /**
     * Should be called when mActivity.onResume() is called
     */
    public void onResume() {
        // Just initialize the mBellSoundPool and load the sound, otherwise bell might not run
        // the first time bell key is pressed and play() is called, since sound may not be loaded
        // quickly enough before the call to play(). https://stackoverflow.com/questions/35435625
        loadBellSoundPool();
    }

    /**
     * Should be called when mActivity.onStop() is called
     */
    public void onStop() {
        SessionNotifications.setVisibleActivity(null);

        // Store current session in shared preferences so that it can be restored later in
        // {@link #onStart} if needed.
        setCurrentStoredSession();

        // Save the sessions with their transcripts, since the app may be killed while in background.
        SessionPersistence.saveNow(mActivity.getTermuxService(), false);

        // Release mBellSoundPool resources, specially to prevent exceptions like the following to be thrown
        // java.util.concurrent.TimeoutException: android.media.SoundPool.finalize() timed out after 10 seconds
        // Bell is not played in background anyways
        // Related: https://stackoverflow.com/a/28708351/14686958
        releaseBellSoundPool();
    }

    /**
     * Should be called when mActivity.reloadActivityStyling() is called
     */
    public void onReloadActivityStyling() {
        // Set terminal fonts and colors
        checkForFontAndColors();

        // The terminal font size may have changed, like in Theme Studio. Use it, unless the
        // profile of the current session sets its own font size.
        TerminalSession session = mActivity.getCurrentSession();
        if (session != null) updateFontSizeForSession(session);
        if (mProfileFontSize == 0)
            mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
    }



    @Override
    public void onTextChanged(@NonNull TerminalSession changedSession) {
        if (!mActivity.isVisible()) return;

        if (mActivity.getCurrentSession() == changedSession) mActivity.getTerminalView().onScreenUpdated();

        // Terminal view features, like the terminal search, follow the output too.
        if (mActivity.getTerminalFeaturesController() != null)
            mActivity.getTerminalFeaturesController().onTextChanged(changedSession);
    }

    @Override
    public void onTitleChanged(@NonNull TerminalSession updatedSession) {
        if (!mActivity.isVisible()) return;

        if (updatedSession != mActivity.getCurrentSession() &&
            !mActivity.getProperties().areTerminalSessionTitleChangeToastsDisabled() &&
            shouldShowTitleChangeToast(mTitleChangeToastTimes, updatedSession, SystemClock.elapsedRealtime())) {
            // Only show toast for other sessions than the current one, since the user
            // probably consciously caused the title change to change in the current session
            // and don't want an annoying toast for that.
            mActivity.showToast(toToastTitle(updatedSession), true);
        }

        termuxSessionListNotifyUpdated();
    }

    /**
     * Check if a toast should be shown for a title change of {@code session}, which is the case if
     * one was not already shown for it in the last {@link #TITLE_CHANGE_TOAST_MIN_INTERVAL}
     * milliseconds. If it should, then {@code now} is stored as the time it was shown.
     */
    static <K> boolean shouldShowTitleChangeToast(@NonNull Map<K, Long> toastTimes, @NonNull K session, long now) {
        Long lastToastTime = toastTimes.get(session);
        if (lastToastTime != null && now >= lastToastTime && now - lastToastTime < TITLE_CHANGE_TOAST_MIN_INTERVAL)
            return false;

        toastTimes.put(session, now);
        return true;
    }

    @Override
    public void onSessionFinished(@NonNull TerminalSession finishedSession) {
        TermuxService service = mActivity.getTermuxService();

        if (service == null || service.wantsToStop()) {
            // The service wants to stop as soon as possible.
            mActivity.finishActivityIfNotFinishing();
            return;
        }

        int index = service.getIndexOfSession(finishedSession);

        // The user closed the session from the drawer.
        SessionInfo sessionInfo = SessionRegistry.peek(finishedSession.mHandle);
        if (index >= 0 && sessionInfo != null && sessionInfo.closeRequested) {
            removeFinishedSession(finishedSession);
            return;
        }

        // For plugin commands that expect the result back, we should immediately close the session
        // and send the result back instead of waiting fo the user to press enter.
        // The plugin can handle/show errors itself.
        boolean isPluginExecutionCommandWithPendingResult = false;
        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null) {
            isPluginExecutionCommandWithPendingResult = termuxSession.getExecutionCommand().isPluginExecutionCommandWithPendingResult();
            if (isPluginExecutionCommandWithPendingResult)
                Logger.logVerbose(LOG_TAG, "The \"" + finishedSession.mSessionName + "\" session will be force finished automatically since result in pending.");
        }

        if (mActivity.isVisible() && finishedSession != mActivity.getCurrentSession()) {
            // Show toast for non-current sessions that exit.
            // Verify that session was not removed before we got told about it finishing:
            if (index >= 0)
                mActivity.showToast(toToastTitle(finishedSession) + " - exited", true);
        }

        if (mActivity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            // On Android TV devices we need to use older behaviour because we may
            // not be able to have multiple launcher icons.
            if (service.getTermuxSessionsSize() > 1 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        } else {
            // Once we have a separate launcher icon for the failsafe session, it
            // should be safe to auto-close session on exit code '0' or '130'.
            if (finishedSession.getExitStatus() == 0 || finishedSession.getExitStatus() == 130 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        }
    }

    @Override
    public void onTerminalNotification(@NonNull TerminalSession session, @Nullable String title, @NonNull String body) {
        // Programs asked for a notification with OSC 9 or OSC 777, only shown if the session is not in view.
        SessionNotifications.onTerminalNotification(mActivity, session, title, body,
            mActivity.isVisible() && mActivity.getCurrentSession() == session);
    }

    @Override
    public void onCopyTextToClipboard(@NonNull TerminalSession session, String text) {
        if (!mActivity.isVisible()) return;

        ShareUtils.copyTextToClipboard(mActivity, text);
    }

    @Override
    public void onPasteTextFromClipboard(@Nullable TerminalSession session) {
        if (!mActivity.isVisible()) return;

        String text = ShareUtils.getTextStringFromClipboardIfSet(mActivity, true);
        if (text != null)
            mActivity.getTerminalView().mEmulator.paste(text);
    }

    @Override
    public void onBell(@NonNull TerminalSession session) {
        if (!mActivity.isVisible()) return;

        switch (mActivity.getProperties().getBellBehaviour()) {
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_VIBRATE:
                BellHandler.getInstance(mActivity).doBell();
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_BEEP:
                loadBellSoundPool();
                if (mBellSoundPool != null)
                    mBellSoundPool.play(mBellSoundId, 1.f, 1.f, 1, 0, 1.f);
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_IGNORE:
                // Ignore the bell character.
                break;
        }
    }

    @Override
    public void onColorsChanged(@NonNull TerminalSession changedSession) {
        if (mActivity.getCurrentSession() == changedSession)
            updateBackgroundColor();
    }

    @Override
    public void onTerminalCursorStateChange(boolean enabled) {
        // Do not start cursor blinking thread if activity is not visible
        if (enabled && !mActivity.isVisible()) {
            Logger.logVerbose(LOG_TAG, "Ignoring call to start cursor blinking since activity is not visible");
            return;
        }

        // If cursor is to enabled now, then start cursor blinking if blinking is enabled
        // otherwise stop cursor blinking
        mActivity.getTerminalView().setTerminalCursorBlinkerState(enabled, false);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        
        TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;

        // Show the saved transcript of a restored session above the output of its new shell.
        SessionPersistence.onSessionStarted(mActivity, terminalSession);
    }


    /**
     * Should be called when mActivity.onResetTerminalSession() is called
     */
    public void onResetTerminalSession() {
        // Ensure blinker starts again after reset if cursor blinking was disabled before reset like
        // with "tput civis" which would have called onTerminalCursorStateChange()
        mActivity.getTerminalView().setTerminalCursorBlinkerState(true, true);
    }



    @Override
    public Integer getTerminalCursorStyle() {
        return mActivity.getProperties().getTerminalCursorStyle();
    }



    /** Load mBellSoundPool */
    private synchronized void loadBellSoundPool() {
        if (mBellSoundPool == null) {
            mBellSoundPool = new SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
                new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()).build();

            try {
                mBellSoundId = mBellSoundPool.load(mActivity, com.termux.shared.R.raw.bell, 1);
            } catch (Exception e){
                // Catch java.lang.RuntimeException: Unable to resume activity {com.termux/com.termux.app.TermuxActivity}: android.content.res.Resources$NotFoundException: File res/raw/bell.ogg from drawable resource ID
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to load bell sound pool", e);
            }
        }
    }

    /** Release mBellSoundPool resources */
    private synchronized void releaseBellSoundPool() {
        if (mBellSoundPool != null) {
            mBellSoundPool.release();
            mBellSoundPool = null;
        }
    }



    /** Try switching to session. */
    public void setCurrentSession(TerminalSession session) {
        if (session == null) return;

        // If the session is shown in the other pane of the split screen, the focus moves to that pane.
        if (mActivity.getTerminalFeaturesController() != null &&
            mActivity.getTerminalFeaturesController().onSetCurrentSession(session))
            return;

        if (mActivity.getTerminalView().attachSession(session)) {
            // notify about switched session if not already displaying the session
            notifyOfSessionChange();
        }

        SessionRegistry.setLastActiveSession(SessionWorkspaces.getWorkspaceId(mActivity, session), session.mHandle);
        SessionRegistry.setCurrentSession(session.mHandle);
        SessionNotifications.cancel(mActivity, session.mHandle);
        updateFontSizeForSession(session);

        // We call the following even when the session is already being displayed since config may
        // be stale, like current session not selected or scrolled to.
        checkAndScrollToSession(session);
        updateBackgroundColor();
    }

    /**
     * Use the font size of the profile of {@code session} if it has one, or the font size of the
     * terminal if the font size of a profile is used.
     */
    private void updateFontSizeForSession(@NonNull TerminalSession session) {
        TerminalProfile profile = ProfileStore.getProfile(mActivity, SessionRegistry.get(session).profileId);
        if (profile != null && profile.fontSize > 0) {
            int fontSize = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, profile.fontSize,
                mActivity.getResources().getDisplayMetrics()));
            // Always set, since the terminal font size may have been set after it was set last.
            mProfileFontSize = fontSize;
            mActivity.getTerminalView().setTextSize(fontSize);
        } else if (mProfileFontSize > 0) {
            mProfileFontSize = 0;
            mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
        }
    }

    void notifyOfSessionChange() {
        if (!mActivity.isVisible()) return;

        if (!mActivity.getProperties().areTerminalSessionChangeToastsDisabled()) {
            TerminalSession session = mActivity.getCurrentSession();
            mActivity.showToast(toToastTitle(session), false);
        }
    }

    /** Switch to the next or previous session listed in the drawer for the selected workspace. */
    public void switchToSession(boolean forward) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        List<TermuxSession> listedSessions = SessionWorkspaces.getListedSessions(mActivity, service.getTermuxSessions());
        int position = SessionWorkspaces.indexOf(listedSessions, mActivity.getCurrentSession());
        int next = SessionListModel.getNextPosition(position, listedSessions.size(), forward);
        if (next >= 0)
            setCurrentSession(listedSessions.get(next).getTerminalSession());
    }

    /** Switch to the session with the number {@code index + 1} in the drawer. */
    public void switchToSession(int index) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        List<TermuxSession> listedSessions = SessionWorkspaces.getListedSessions(mActivity, service.getTermuxSessions());
        if (index >= 0 && index < listedSessions.size())
            setCurrentSession(listedSessions.get(index).getTerminalSession());
    }

    /** Select the next workspace in the drawer, like with the Ctrl+Alt+W keyboard shortcut. */
    public void switchToNextWorkspace() {
        SessionWorkspaces.selectNextWorkspace(mActivity);
    }

    /** Close {@code session}: stop its process if it is running and remove it. */
    public void closeSession(TerminalSession session) {
        if (session == null) return;
        if (session.isRunning() && session.getPid() <= 0) {
            // The shell of the session has not been started yet, like for a restored session that
            // has not been shown, so remove it right away.
            TermuxService service = mActivity.getTermuxService();
            TermuxSession termuxSession = service != null ? service.getTermuxSessionForTerminalSession(session) : null;
            if (termuxSession != null) termuxSession.killIfExecuting(mActivity, true);
            termuxSessionListNotifyUpdated();
        } else if (session.isRunning()) {
            // Removed in onSessionFinished() once the process has exited.
            SessionRegistry.get(session).closeRequested = true;
            session.finishIfRunning();
        } else {
            removeFinishedSession(session);
        }
    }

    @SuppressLint("InflateParams")
    public void renameSession(final TerminalSession sessionToRename) {
        if (sessionToRename == null) return;

        TextInputDialogUtils.textInput(mActivity, R.string.title_rename_session, sessionToRename.mSessionName, R.string.action_rename_session_confirm, text -> {
            renameSession(sessionToRename, text);
            termuxSessionListNotifyUpdated();
            SessionPersistence.scheduleSave(mActivity.getTermuxService());
        }, -1, null, -1, null, null);
    }

    private void renameSession(TerminalSession sessionToRename, String text) {
        if (sessionToRename == null) return;
        sessionToRename.mSessionName = text;
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(sessionToRename);
            if (termuxSession != null)
                termuxSession.getExecutionCommand().shellName = text;
        }
    }

    /** Add a new session. Non failsafe sessions use the profile set for new sessions, if any. */
    public void addNewSession(boolean isFailSafe, String sessionName) {
        addNewSession(isFailSafe, sessionName, isFailSafe ? null :
            ProfileStore.getProfile(mActivity, ProfileStore.getDefaultProfileId(mActivity)));
    }

    /** Add a new session, started with {@code profile} if it is not {@code null}. */
    public void addNewSession(boolean isFailSafe, String sessionName, @Nullable TerminalProfile profile) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        if (service.getTermuxSessionsSize() >= MAX_SESSIONS) {
            new MaterialAlertDialogBuilder(mActivity).setTitle(R.string.title_max_terminals_reached).setMessage(R.string.msg_max_terminals_reached)
                .setPositiveButton(android.R.string.ok, null).show();
        } else {
            TerminalSession currentSession = mActivity.getCurrentSession();

            String workingDirectory;
            if (currentSession == null) {
                workingDirectory = mActivity.getProperties().getDefaultWorkingDirectory();
            } else {
                workingDirectory = currentSession.getCwd();
            }

            // Failsafe sessions don't use profiles or startup automation, so they can fix them if needed.
            TermuxSession newTermuxSession = isFailSafe ?
                service.createTermuxSession(null, null, null, workingDirectory, true, sessionName) :
                SessionStartup.createSession(mActivity, service, profile, sessionName, workingDirectory);
            if (newTermuxSession == null) return;

            // The service only notifies the sessions list if this client is already set as its
            // client, which is not the case yet if called from TermuxActivity.onServiceConnected().
            termuxSessionListNotifyUpdated();

            TerminalSession newTerminalSession = newTermuxSession.getTerminalSession();
            setCurrentSession(newTerminalSession);

            mActivity.getDrawer().closeDrawers();
        }
    }

    public void setCurrentStoredSession() {
        TerminalSession currentSession = mActivity.getCurrentSession();
        if (currentSession != null)
            mActivity.getPreferences().setCurrentSession(currentSession.mHandle);
        else
            mActivity.getPreferences().setCurrentSession(null);
    }

    /** The current session as stored or the last one if that does not exist. */
    public TerminalSession getCurrentStoredSessionOrLast() {
        TerminalSession stored = getCurrentStoredSession();

        if (stored != null) {
            // If a stored session is in the list of currently running sessions, then return it
            return stored;
        } else {
            // Else return the last session currently running
            TermuxService service = mActivity.getTermuxService();
            if (service == null) return null;

            TermuxSession termuxSession = service.getLastTermuxSession();
            if (termuxSession != null)
                return termuxSession.getTerminalSession();
            else
                return null;
        }
    }

    private TerminalSession getCurrentStoredSession() {
        String sessionHandle = mActivity.getPreferences().getCurrentSession();

        // If no session is stored in shared preferences
        if (sessionHandle == null)
            return null;

        // Check if the session handle found matches one of the currently running sessions
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        return service.getTerminalSessionForHandle(sessionHandle);
    }

    public void removeFinishedSession(TerminalSession finishedSession) {
        // Return pressed with finished session - remove it.
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        // Switch to the session listed after it in the drawer, or before it if it was the last one.
        int listedPosition = SessionWorkspaces.indexOf(SessionWorkspaces.getListedSessions(mActivity, service.getTermuxSessions()), finishedSession);

        int index = service.removeTermuxSession(finishedSession);
        termuxSessionListNotifyUpdated();

        int size = service.getTermuxSessionsSize();
        if (size == 0) {
            // There are no sessions to show, so finish the activity.
            mActivity.finishActivityIfNotFinishing();
        } else {
            List<TermuxSession> listedSessions = SessionWorkspaces.getListedSessions(mActivity, service.getTermuxSessions());
            if (listedPosition >= 0 && !listedSessions.isEmpty()) {
                setCurrentSession(listedSessions.get(Math.min(listedPosition, listedSessions.size() - 1)).getTerminalSession());
                return;
            }

            if (index >= size) {
                index = size - 1;
            }
            TermuxSession termuxSession = service.getTermuxSession(index);
            if (termuxSession != null)
                setCurrentSession(termuxSession.getTerminalSession());
        }
    }

    public void termuxSessionListNotifyUpdated() {
        mActivity.termuxSessionListNotifyUpdated();
    }

    public void checkAndScrollToSession(TerminalSession session) {
        if (!mActivity.isVisible()) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null || session == null) return;

        if (service.getIndexOfSession(session) < 0) return;
        final ListView termuxSessionsListView = mActivity.findViewById(R.id.terminal_sessions_list);
        if (termuxSessionsListView == null) return;

        // Show the workspace of the session in the drawer if another workspace is shown.
        if (SessionWorkspaces.revealSession(mActivity, session))
            termuxSessionListNotifyUpdated();

        if (!(termuxSessionsListView.getAdapter() instanceof TermuxSessionsListViewController)) return;
        final int indexOfSession = ((TermuxSessionsListViewController) termuxSessionsListView.getAdapter()).getRowPosition(session);
        if (indexOfSession < 0) return;

        termuxSessionsListView.setItemChecked(indexOfSession, true);
        // Delay is necessary otherwise sometimes scroll to newly added session does not happen
        termuxSessionsListView.postDelayed(() -> termuxSessionsListView.smoothScrollToPosition(indexOfSession), 1000);
    }


    String toToastTitle(TerminalSession session) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return null;
        // The number shown in the drawer, which is used by the Ctrl+Alt+<number> keyboard shortcuts.
        int number = SessionWorkspaces.indexOf(SessionWorkspaces.getListedSessions(mActivity, service.getTermuxSessions()), session) + 1;
        StringBuilder toastTitle = new StringBuilder("[" + (number > 0 ? number : indexOfSession + 1) + "]");
        if (!TextUtils.isEmpty(session.mSessionName)) {
            toastTitle.append(" ").append(session.mSessionName);
        }
        String title = session.getTitle();
        if (!TextUtils.isEmpty(title)) {
            // Space to "[${NR}] or newline after session name:
            toastTitle.append(session.mSessionName == null ? " " : "\n");
            toastTitle.append(title);
        }
        return toastTitle.toString();
    }


    public void checkForFontAndColors() {
        try {
            File colorsFile = TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE;
            File fontFile = TermuxConstants.TERMUX_FONT_FILE;

            final Properties props = new Properties();
            if (colorsFile.isFile()) {
                try (InputStream in = new FileInputStream(colorsFile)) {
                    props.load(in);
                }
            }

            TerminalColors.COLOR_SCHEME.updateWith(props);
            TerminalSession session = mActivity.getCurrentSession();
            if (session != null && session.getEmulator() != null) {
                session.getEmulator().mColors.reset();
            }
            updateBackgroundColor();

            final Typeface newTypeface = (fontFile.exists() && fontFile.length() > 0) ? Typeface.createFromFile(fontFile) : Typeface.MONOSPACE;
            mActivity.getTerminalView().setTypeface(newTypeface);
            // The terminal toolbar uses the terminal font too.
            mActivity.setTerminalToolbarTypeface(newTypeface);
            // Theme Studio background image (theme area hook in TerminalView).
            android.util.DisplayMetrics metrics = mActivity.getResources().getDisplayMetrics();
            android.graphics.Bitmap background = com.termux.app.features.theme.TermuxThemeManager.loadBackgroundBitmap(
                mActivity, metrics.widthPixels, metrics.heightPixels);
            int backgroundAlpha = com.termux.app.features.theme.TermuxThemeManager.getBackgroundAlpha(mActivity) * 255 / 100;
            mActivity.getTerminalView().setTerminalBackgroundImage(background, background != null ? backgroundAlpha : 255);
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Error in checkForFontAndColors()", e);
        }
    }

    public void updateBackgroundColor() {
        if (!mActivity.isVisible()) return;
        TerminalSession session = mActivity.getCurrentSession();
        if (session != null && session.getEmulator() != null) {
            int[] colors = session.getEmulator().mColors.mCurrentColors;
            mActivity.getWindow().getDecorView().setBackgroundColor(colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            mActivity.updateTerminalToolbarColors(colors[TextStyle.COLOR_INDEX_BACKGROUND], colors[TextStyle.COLOR_INDEX_FOREGROUND]);
        }
    }

}
