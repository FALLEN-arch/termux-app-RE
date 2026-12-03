package com.termux.app.features.terminal.split;

import android.content.Context;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class SplitTerminalLayoutTest {

    private final Context mContext = RuntimeEnvironment.getApplication();

    private static final int WIDTH = 1000;
    private static final int HEIGHT = 2000;

    private SplitTerminalLayout createLayout(View primary) {
        SplitTerminalLayout layout = new SplitTerminalLayout(mContext);
        layout.addView(primary);
        layout.onFinishInflate();
        return layout;
    }

    private void measureAndLayout(SplitTerminalLayout layout) {
        layout.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
        layout.layout(0, 0, WIDTH, HEIGHT);
    }

    @Test
    public void testWithoutSplitThePrimaryViewTakesTheWholeSize() {
        View primary = new View(mContext);
        SplitTerminalLayout layout = createLayout(primary);
        measureAndLayout(layout);
        assertFalse(layout.isSplit());
        assertEquals(1, layout.getLeaves().size());
        assertSame(primary, layout.getView(layout.getLeaves().get(0)));
        assertEquals(0, primary.getTop());
        assertEquals(0, primary.getLeft());
        assertEquals(WIDTH, primary.getWidth());
        assertEquals(HEIGHT, primary.getHeight());
    }

    @Test
    @Config(qualifiers = "port")
    public void testStackedInPortrait() {
        View primary = new View(mContext);
        View secondary = new View(mContext);
        SplitTerminalLayout layout = createLayout(primary);

        SplitTerminalLayout.Leaf empty = layout.splitRoot(
            SplitTerminalLayout.Orientation.VERTICAL, false);
        layout.setView(empty, secondary);
        SplitTerminalLayout.Leaf focused = layout.getFocusedLeaf();

        measureAndLayout(layout);
        assertTrue(layout.isSplit());
        assertEquals(2, layout.getLeaves().size());
        // The primary view stays in the focused (top) pane.
        assertSame(focused, layout.getLeaves().get(0));
        assertEquals(0, primary.getTop());
        // The secondary pane is below the primary pane.
        assertTrue(secondary.getTop() > primary.getBottom());
        assertEquals(HEIGHT, secondary.getBottom());

        // Moving the focus moves the primary view to the other pane.
        layout.focusLeaf(empty);
        assertSame(empty, layout.getFocusedLeaf());
        measureAndLayout(layout);
        assertEquals(empty.mRect.top, primary.getTop());
        assertEquals(HEIGHT, primary.getBottom());
    }

    @Test
    @Config(qualifiers = "land")
    public void testSideBySideInLandscape() {
        View primary = new View(mContext);
        View secondary = new View(mContext);
        SplitTerminalLayout layout = createLayout(primary);

        SplitTerminalLayout.Leaf empty = layout.splitRoot(
            SplitTerminalLayout.Orientation.HORIZONTAL, false);
        layout.setView(empty, secondary);
        measureAndLayout(layout);
        assertTrue(layout.isSplit());
        assertEquals(2, layout.getLeaves().size());
        assertEquals(0, primary.getLeft());
        assertTrue(secondary.getLeft() > primary.getRight());
        assertEquals(WIDTH, secondary.getRight());
        assertEquals(HEIGHT, primary.getHeight());
    }

    @Test
    public void testSplitLeafCreatesNestedBranches() {
        View primary = new View(mContext);
        View secondary1 = new View(mContext);
        View secondary2 = new View(mContext);
        SplitTerminalLayout layout = createLayout(primary);

        SplitTerminalLayout.Leaf empty1 = layout.splitRoot(
            SplitTerminalLayout.Orientation.VERTICAL, false);
        layout.setView(empty1, secondary1);
        SplitTerminalLayout.Leaf focused = layout.getFocusedLeaf();

        SplitTerminalLayout.Leaf empty2 = layout.splitLeaf(
            focused, SplitTerminalLayout.Orientation.HORIZONTAL, false);
        layout.setView(empty2, secondary2);
        measureAndLayout(layout);

        assertTrue(layout.isSplit());
        assertEquals(3, layout.getLeaves().size());
        // splitLeaf replaced the original leaf with a branch; focus moved to the
        // first new leaf, which still holds the primary view.
        assertSame(primary, layout.getFocusedLeaf().view);
    }

    @Test
    public void testCloseLastPaneUnsplits() {
        View primary = new View(mContext);
        View secondary = new View(mContext);
        SplitTerminalLayout layout = createLayout(primary);

        SplitTerminalLayout.Leaf empty = layout.splitRoot(
            SplitTerminalLayout.Orientation.VERTICAL, false);
        layout.setView(empty, secondary);
        assertTrue(layout.isSplit());

        // Closing the non-focused pane removes its view and collapses the branch.
        View displaced = layout.closeLeaf(empty);
        assertSame(secondary, displaced);
        assertFalse(layout.isSplit());
        assertEquals(1, layout.getLeaves().size());
        assertNull(secondary.getParent());
        measureAndLayout(layout);
        assertEquals(0, primary.getTop());
        assertEquals(WIDTH, primary.getWidth());
        assertEquals(HEIGHT, primary.getHeight());
    }

    @Test
    public void testFocusNextPaneWraps() {
        View primary = new View(mContext);
        View secondary1 = new View(mContext);
        View secondary2 = new View(mContext);
        SplitTerminalLayout layout = createLayout(primary);

        SplitTerminalLayout.Leaf empty1 = layout.splitRoot(
            SplitTerminalLayout.Orientation.VERTICAL, false);
        layout.setView(empty1, secondary1);
        SplitTerminalLayout.Leaf focused1 = layout.getFocusedLeaf();

        SplitTerminalLayout.Leaf empty2 = layout.splitLeaf(
            focused1, SplitTerminalLayout.Orientation.HORIZONTAL, false);
        layout.setView(empty2, secondary2);
        measureAndLayout(layout);

        assertEquals(3, layout.getLeaves().size());
        // splitLeaf replaced focused1 with a branch; focus moved to the first new leaf.
        SplitTerminalLayout.Leaf focusedAfterSplit = layout.getFocusedLeaf();
        layout.focusNextPane();
        layout.focusNextPane();
        // Wrapping around comes back to the focused leaf after the split.
        layout.focusNextPane();
        assertSame(focusedAfterSplit, layout.getFocusedLeaf());
    }
}
