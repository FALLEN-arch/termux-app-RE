package com.termux.app.features.system.update;

import androidx.annotation.NonNull;

/**
 * When {@link UpdateManagerActivity} checks the releases again, and when it acts on the download
 * request of the "Update now" button of the update popup. {@link UpdateManager} lives as long as
 * the app process, so its list of releases can be days old when the screen is opened.
 *
 * It only uses the states of {@link UpdateManager}, so it can be tested on the JVM.
 */
final class UpdateRequestPolicy {

    /** A list of releases older than this is checked again when the screen is opened. */
    static final long MAX_RELEASES_AGE_MILLIS = 5 * 60 * 1000;

    /** What to do with a download request in a state of the update manager. */
    enum Action {
        /** Wait for the check that is running or about to start. */
        WAIT,
        /** A check finished after the request: download or install the latest release. */
        PROCEED,
        /** A download is already running: install it when it is done. */
        INSTALL_WHEN_DOWNLOADED,
        /** Nothing to do: the check failed, or an install is going on or failed. */
        DROP
    }

    private UpdateRequestPolicy() {}

    /**
     * Whether to check for releases when the screen is opened.
     *
     * @param lastCheckTime When the last check of the releases succeeded, in the time base of
     *     {@code now}, or 0 if never.
     * @param downloadRequested Whether the screen was opened to download the update.
     */
    static boolean shouldCheckOnOpen(@NonNull UpdateManager.State state, boolean busy, boolean releasesEmpty,
                                     long lastCheckTime, long now, boolean downloadRequested) {
        // Don't interrupt a check, download or install, or the confirmation of an install.
        if (busy || state == UpdateManager.State.WAITING_FOR_USER) return false;
        // The request must act on the releases as they are now, not on an old list.
        if (downloadRequested) return true;
        // Keep the reason of a failed install on the screen.
        if (state == UpdateManager.State.INSTALL_FAILED) return false;
        return releasesEmpty || state == UpdateManager.State.IDLE || lastCheckTime <= 0
            || now - lastCheckTime > MAX_RELEASES_AGE_MILLIS || now < lastCheckTime;
    }

    /**
     * What to do with a download request made at {@code requestTime}, now that the update manager
     * is in {@code state}.
     *
     * @param lastCheckTime When the last check of the releases succeeded, or 0 if never.
     */
    @NonNull
    static Action onStateChanged(@NonNull UpdateManager.State state, long lastCheckTime, long requestTime) {
        switch (state) {
            case IDLE:
            case CHECKING:
                return Action.WAIT;
            case READY:
            case DOWNLOADED:
                // Only a check that finished after the request has the current releases.
                return lastCheckTime >= requestTime ? Action.PROCEED : Action.WAIT;
            case DOWNLOADING:
                return Action.INSTALL_WHEN_DOWNLOADED;
            default:
                return Action.DROP;
        }
    }
}
