package com.termux.app.features.system.floating;

import org.junit.Assert;
import org.junit.Test;

import static com.termux.app.features.system.floating.SharedSessionSize.Owner.*;

public class SharedSessionSizeTest {

    @Test
    public void testFloatingTerminalAlone() {
        // The activity is in the background or shows another session.
        Assert.assertEquals(FLOATING, SharedSessionSize.owner(true, false, false, false));
        Assert.assertEquals(FLOATING, SharedSessionSize.owner(true, false, true, false));
        // Minimized, nobody shows it: the size stays.
        Assert.assertEquals(NONE, SharedSessionSize.owner(true, true, false, false));
    }

    @Test
    public void testBothShowTheSession() {
        // The full screen terminal keeps its size unless the user types in the floating one.
        Assert.assertEquals(ACTIVITY, SharedSessionSize.owner(true, false, false, true));
        Assert.assertEquals(FLOATING, SharedSessionSize.owner(true, false, true, true));
        Assert.assertEquals(ACTIVITY, SharedSessionSize.owner(true, true, true, true));
    }

    @Test
    public void testFloatingTerminalLetGoOfTheSession() {
        // Closed, or showing another session: the activity takes the size back.
        Assert.assertEquals(ACTIVITY, SharedSessionSize.owner(false, false, true, true));
        Assert.assertEquals(NONE, SharedSessionSize.owner(false, false, false, false));
    }
}
