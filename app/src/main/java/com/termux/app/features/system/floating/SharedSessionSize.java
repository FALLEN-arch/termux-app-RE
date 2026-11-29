package com.termux.app.features.system.floating;

import androidx.annotation.NonNull;

/**
 * Which terminal view sets the size of a session that is shown both in the floating terminal and
 * full screen in {@link com.termux.app.TermuxActivity}. A session has one emulator and one pty, so
 * it can only have one number of columns and rows; the other view then shows it cut off or with
 * space around it.
 *
 * The floating terminal sets the size while it has the keyboard focus, since the user is typing
 * there, or while the activity does not show the session. Otherwise the activity does, so the
 * full screen terminal gets its size back when the floating terminal shows another session, is
 * minimized or is closed.
 *
 * Free of Android classes so it can be tested.
 */
final class SharedSessionSize {

    enum Owner {
        FLOATING,
        ACTIVITY,
        /** No visible view shows the session, so its size stays as it is. */
        NONE
    }

    private SharedSessionSize() {}

    /**
     * @param floatingShowsSession Whether the floating terminal shows the session.
     * @param floatingMinimized Whether the floating terminal is minimized to its bubble.
     * @param floatingFocused Whether the floating terminal has the keyboard focus.
     * @param activityShowsSession Whether the activity is visible and shows the session.
     */
    @NonNull
    static Owner owner(boolean floatingShowsSession, boolean floatingMinimized, boolean floatingFocused,
                       boolean activityShowsSession) {
        if (!floatingShowsSession || floatingMinimized) return activityShowsSession ? Owner.ACTIVITY : Owner.NONE;
        if (floatingFocused || !activityShowsSession) return Owner.FLOATING;
        return Owner.ACTIVITY;
    }
}
