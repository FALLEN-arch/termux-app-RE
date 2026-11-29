package com.termux.app.features.system.update;

import org.junit.Assert;
import org.junit.Test;

import static com.termux.app.features.system.update.UpdateManager.State.*;
import static com.termux.app.features.system.update.UpdateRequestPolicy.Action;

public class UpdateRequestPolicyTest {

    private static final long MINUTE = 60 * 1000;
    private static final long DAY = 24 * 60 * MINUTE;

    @Test
    public void testOpeningWithTheDownloadRequestAlwaysChecksFirst() {
        // A list from days ago with the state still READY: the old code acted on it.
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(READY, false, false, DAY, DAY + MINUTE, true));
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(DOWNLOADED, false, false, DAY, DAY + MINUTE, true));
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(INSTALL_FAILED, false, false, DAY, DAY + MINUTE, true));
        // But never during a check, download or install, or the install confirmation.
        Assert.assertFalse(UpdateRequestPolicy.shouldCheckOnOpen(CHECKING, true, false, DAY, DAY + MINUTE, true));
        Assert.assertFalse(UpdateRequestPolicy.shouldCheckOnOpen(DOWNLOADING, true, false, DAY, DAY + MINUTE, true));
        Assert.assertFalse(UpdateRequestPolicy.shouldCheckOnOpen(WAITING_FOR_USER, false, false, DAY, DAY + MINUTE, true));
    }

    @Test
    public void testOldListIsCheckedAgain() {
        long now = 10 * DAY;
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(READY, false, false, now - DAY, now, false));
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(READY, false, false, now - 6 * MINUTE, now, false));
        Assert.assertFalse(UpdateRequestPolicy.shouldCheckOnOpen(READY, false, false, now - MINUTE, now, false));
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(IDLE, false, true, 0, now, false));
        Assert.assertTrue(UpdateRequestPolicy.shouldCheckOnOpen(CHECK_FAILED, false, false, now - DAY, now, false));
        // The reason of a failed install stays on the screen.
        Assert.assertFalse(UpdateRequestPolicy.shouldCheckOnOpen(INSTALL_FAILED, false, false, now - DAY, now, false));
    }

    @Test
    public void testRequestWaitsForACheckAfterIt() {
        long request = 5 * DAY;
        // The list of the check before the request is not used.
        Assert.assertEquals(Action.WAIT, UpdateRequestPolicy.onStateChanged(READY, DAY, request));
        Assert.assertEquals(Action.WAIT, UpdateRequestPolicy.onStateChanged(DOWNLOADED, DAY, request));
        Assert.assertEquals(Action.WAIT, UpdateRequestPolicy.onStateChanged(CHECKING, DAY, request));
        Assert.assertEquals(Action.WAIT, UpdateRequestPolicy.onStateChanged(IDLE, 0, request));
        // Once a check finished after the request, it goes ahead.
        Assert.assertEquals(Action.PROCEED, UpdateRequestPolicy.onStateChanged(READY, request + 900, request));
        Assert.assertEquals(Action.PROCEED, UpdateRequestPolicy.onStateChanged(DOWNLOADED, request + 900, request));
    }

    @Test
    public void testRequestIsDroppedOrHandedOn() {
        long request = 5 * DAY;
        Assert.assertEquals(Action.DROP, UpdateRequestPolicy.onStateChanged(CHECK_FAILED, DAY, request));
        Assert.assertEquals(Action.DROP, UpdateRequestPolicy.onStateChanged(INSTALLING, DAY, request));
        Assert.assertEquals(Action.DROP, UpdateRequestPolicy.onStateChanged(WAITING_FOR_USER, DAY, request));
        Assert.assertEquals(Action.DROP, UpdateRequestPolicy.onStateChanged(INSTALL_FAILED, DAY, request));
        Assert.assertEquals(Action.INSTALL_WHEN_DOWNLOADED, UpdateRequestPolicy.onStateChanged(DOWNLOADING, DAY, request));
    }
}
