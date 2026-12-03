package com.termux.app.features.terminal.split;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lays out the terminal view of the activity and one secondary terminal view per pane in a tree of
 * panes, like Kitty's split layout. Each node of the tree is either a leaf with a single view, or a
 * branch that splits its children side by side or stacked, with a draggable divider between each
 * pair of children.
 *
 * The leaf with the input focus always contains the terminal view of the activity (the primary
 * view). Moving the focus to another pane moves that view there and brings this pane's secondary
 * view here, so each pane keeps showing its own session and keeps its size. Without a split the
 * primary view takes the whole size, like a {@link android.widget.FrameLayout}.
 */
public final class SplitTerminalLayout extends ViewGroup {

    /** Children of a branch are side by side or stacked. */
    public enum Orientation {
        HORIZONTAL, VERTICAL
    }

    /** A node of the split tree. */
    public abstract static class Node {
        Branch mParent;
        final Rect mRect = new Rect();

        abstract void collectLeaves(List<Leaf> leaves);
    }

    /** A leaf of the tree: one pane with one view. */
    public static final class Leaf extends Node {
        @Nullable View view;
        /** A session handle restored from persistent state, resolved to a session after build. */
        @Nullable String mSessionHandle;

        @Override
        void collectLeaves(List<Leaf> leaves) {
            leaves.add(this);
        }
    }

    /** A branch of the tree: splits its children along {@link #orientation}. */
    public static final class Branch extends Node {
        @NonNull public final Orientation orientation;
        @NonNull public final List<Node> children = new ArrayList<>();
        /** One weight per child; only the ratios between siblings matter. */
        @NonNull public final List<Float> weights = new ArrayList<>();

        public Branch(@NonNull Orientation orientation) {
            this.orientation = orientation;
        }

        @Override
        void collectLeaves(List<Leaf> leaves) {
            for (int i = 0; i < children.size(); i++)
                children.get(i).collectLeaves(leaves);
        }
    }

    /** Notified of taps on panes without the focus and of clicks on dividers. */
    public interface Listener {
        /** Tapped a pane without the input focus: move the focus to it. */
        void onPaneTapped(@NonNull Leaf leaf);

        /** A divider was tapped: show the split screen options. */
        void onDividerClicked(@NonNull SplitDividerView divider);

        /** A divider was dragged so the sizes of its two adjacent panes changed. */
        void onDividerCommitted(@NonNull SplitDividerView divider, float delta);
    }

    /** The min size of a pane as a fraction of the size of its branch. */
    static final float MIN_PANE_FRACTION = 0.15f;

    /** Fraction of the branch the maximized pane gets. */
    static final float MAXIMIZED_WEIGHT = 0.8f;

    /** Dim overlay drawn on panes without the input focus, so the focused pane stands out. */
    static final int SCRIM_COLOR = 0x40000000;

    @Nullable private Node mRoot;
    @Nullable private Leaf mFocusedLeaf;
    @Nullable private Leaf mMaximizedLeaf;
    @Nullable private View mPrimaryView;
    @Nullable private Listener mListener;

    private final List<Branch> mSavedBranches = new ArrayList<>();
    private final List<List<Float>> mSavedWeights = new ArrayList<>();

    private final Paint mScrimPaint = new Paint();

    private final List<Leaf> mLeaves = new ArrayList<>();
    private final List<DividerInfo> mDividers = new ArrayList<>();

    private final int mTouchSlop;
    private Leaf mTapLeaf;
    private float mDownX, mDownY;

    public SplitTerminalLayout(Context context) {
        this(context, null);
    }

    public SplitTerminalLayout(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        // Dim the panes without the input focus.
        mScrimPaint.setColor(SCRIM_COLOR);
        setWillNotDraw(true);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        if (getChildCount() > 0) {
            mPrimaryView = getChildAt(0);
            mRoot = new Leaf();
            ((Leaf) mRoot).view = mPrimaryView;
            mFocusedLeaf = (Leaf) mRoot;
            collectLeaves();
        }
    }

    void setListener(@Nullable Listener listener) {
        mListener = listener;
    }

    /** Whether the terminal is split into multiple panes. */
    public boolean isSplit() {
        return mRoot instanceof Branch;
    }

    /** The leaf with the input focus, or {@code null} without a split. */
    @Nullable
    public Leaf getFocusedLeaf() {
        return mFocusedLeaf;
    }

    /** The root node of the split tree, or the single root leaf when not split. */
    @Nullable
    public Node getRoot() {
        return mRoot;
    }

    /** All leaves in focus order (depth first). */
    @NonNull
    public List<Leaf> getLeaves() {
        return mLeaves;
    }

    /** The view of {@code leaf}, or {@code null} if it has no view yet. */
    @Nullable
    public View getView(@NonNull Leaf leaf) {
        return leaf.view;
    }

    /**
     * Set the view of {@code leaf}. The primary view of the activity is never added or removed
     * here, it only moves between leaves. Any other view is added to or removed from the layout as
     * needed.
     */
    public void setView(@NonNull Leaf leaf, @Nullable View view) {
        View old = leaf.view;
        leaf.view = view;
        if (view == mPrimaryView) return;
        if (old != null && old != mPrimaryView) removeView(old);
        if (view != null && view != mPrimaryView) addView(view);
        requestLayout();
    }

    /** The orientation to use for a new split on the current screen. Always side by side so panes
     *  work well in portrait too. */
    @NonNull
    public static Orientation defaultOrientation(@NonNull Context context) {
        return Orientation.HORIZONTAL;
    }

    /**
     * Create the initial split: the root leaf becomes a branch with two leaves. The primary view
     * stays in the first leaf unless {@code focusNewPane} moves it to the second.
     *
     * @return the leaf whose view still needs to be set (a secondary view), or {@code null}.
     */
    @Nullable
    public Leaf splitRoot(@NonNull Orientation orientation, boolean focusNewPane) {
        if (mRoot == null || !(mRoot instanceof Leaf)) return null;
        Leaf root = (Leaf) mRoot;
        Branch branch = new Branch(orientation);
        Leaf first = new Leaf();
        Leaf second = new Leaf();
        branch.children.add(first);
        branch.children.add(second);
        // Auto-size: side by side gets an equal "perfect ratio" that looks great in portrait;
        // stacked splits give the focused pane more of the limited vertical space.
        float focusedWeight, unfocusedWeight;
        if (orientation == Orientation.HORIZONTAL) {
            focusedWeight = 0.5f;
            unfocusedWeight = 0.5f;
        } else {
            focusedWeight = 0.6f;
            unfocusedWeight = 1.0f - focusedWeight;
        }
        if (focusNewPane) {
            branch.weights.add(unfocusedWeight); // first
            branch.weights.add(focusedWeight);   // second gets the focus
        } else {
            branch.weights.add(focusedWeight);   // first keeps the focus
            branch.weights.add(unfocusedWeight); // second
        }
        first.mParent = branch;
        second.mParent = branch;
        View view = root.view; // the primary view
        root.view = null;
        if (focusNewPane) {
            second.view = view;
            mFocusedLeaf = second;
            first.view = null;
        } else {
            first.view = view;
            mFocusedLeaf = first;
            second.view = null;
        }
        mRoot = branch;
        addDividerViewsTree(branch);
        collectLeaves();
        setWillNotDraw(false);
        requestLayout();
        return focusNewPane ? first : second;
    }

    /**
     * Split {@code leaf} into a branch with two leaves along {@code orientation}. The view of
     * {@code leaf} stays in the first leaf unless {@code focusNewPane} moves it to the second.
     *
     * @return the leaf whose view still needs to be set (a secondary view), or {@code null}.
     */
    @Nullable
    public Leaf splitLeaf(@NonNull Leaf leaf, @NonNull Orientation orientation, boolean focusNewPane) {
        Branch parent = leaf.mParent;
        int index = parent != null ? parent.children.indexOf(leaf) : -1;
        if (index < 0) return null;
        Branch branch = new Branch(orientation);
        Leaf first = new Leaf();
        Leaf second = new Leaf();
        branch.children.add(first);
        branch.children.add(second);
        // Auto-size: side by side gets an equal "perfect ratio" that looks great in portrait;
        // stacked splits give the focused pane more of the limited vertical space.
        float focusedWeight, unfocusedWeight;
        if (orientation == Orientation.HORIZONTAL) {
            focusedWeight = 0.5f;
            unfocusedWeight = 0.5f;
        } else {
            focusedWeight = 0.6f;
            unfocusedWeight = 1.0f - focusedWeight;
        }
        if (focusNewPane) {
            branch.weights.add(unfocusedWeight); // first
            branch.weights.add(focusedWeight);   // second gets the focus
        } else {
            branch.weights.add(focusedWeight);   // first keeps the focus
            branch.weights.add(unfocusedWeight); // second
        }
        first.mParent = branch;
        second.mParent = branch;
        View view = leaf.view;
        leaf.view = null;
        if (focusNewPane) {
            second.view = view;
            mFocusedLeaf = second;
            first.view = null;
        } else {
            first.view = view;
            mFocusedLeaf = first;
            second.view = null;
        }
        parent.children.set(index, branch);
        branch.mParent = parent.mParent;
        addDividerViewsTree(branch);
        collectLeaves();
        setWillNotDraw(false);
        requestLayout();
        return focusNewPane ? first : second;
    }

    /**
     * Remove {@code leaf} from the tree, collapsing branches that only have one child left. If the
     * focused leaf is closed the focus moves to a neighboring pane. When no pane is left the layout
     * is unsplit and the primary view takes the whole size again.
     *
     * @return the secondary view displaced from a neighboring pane (focused close) or from the
     *         closed leaf itself (non-focused close), or {@code null}. The caller must detach the
     *         session from the returned view and either reuse or recycle it.
     */
    @Nullable
    public View closeLeaf(@NonNull Leaf leaf) {
        if (mRoot == null || !mLeaves.contains(leaf)) return null;

        List<Leaf> order = new ArrayList<>(mLeaves);
        int index = order.indexOf(leaf);
        Leaf neighbor = null;
        if (index > 0) neighbor = order.get(index - 1);
        else if (index < order.size() - 1) neighbor = order.get(index + 1);

        View displaced = null;
        boolean focusedClosing = leaf == mFocusedLeaf;

        // Remove the leaf from the tree first. If it was the root leaf, mRoot becomes null.
        removeLeaf(leaf);

        if (focusedClosing && neighbor != null) {
            // The primary view moves to the neighbor, displacing its secondary view.
            displaced = neighbor.view;
            neighbor.view = mPrimaryView;
            mFocusedLeaf = neighbor;
            if (displaced != null && displaced != mPrimaryView) removeView(displaced);
        } else if (focusedClosing) {
            // No pane is left: the primary view stays alone.
            mRoot = new Leaf();
            ((Leaf) mRoot).view = mPrimaryView;
            mFocusedLeaf = (Leaf) mRoot;
        } else {
            displaced = leaf.view;
            leaf.view = null;
            if (displaced != null && displaced != mPrimaryView) removeView(displaced);
        }

        if (mRoot instanceof Leaf) {
            mFocusedLeaf = (Leaf) mRoot;
            setWillNotDraw(true);
        } else {
            setWillNotDraw(false);
        }
        rebuildDividerViews();
        collectLeaves();
        return displaced;
    }

    /** Move the input focus to {@code leaf}, swapping its view with the primary view. */
    public void focusLeaf(@NonNull Leaf leaf) {
        if (leaf == mFocusedLeaf || !mLeaves.contains(leaf)) return;
        View primary = mFocusedLeaf.view; // the primary view
        mFocusedLeaf.view = leaf.view;
        leaf.view = primary;
        mFocusedLeaf = leaf;
        requestLayout();
        primary.requestFocus();
    }

    /** Move the focus to the next pane in focus order, wrapping around. */
    public void focusNextPane() {
        if (!isSplit()) return;
        int index = mLeaves.indexOf(mFocusedLeaf);
        if (index < 0) return;
        focusLeaf(mLeaves.get((index + 1) % mLeaves.size()));
    }

    /** Whether a pane is currently maximized (others shrunk to strips). */
    public boolean isMaximized() {
        return mMaximizedLeaf != null;
    }

    /**
     * Maximize the focused pane: it takes most of the space, all others become thin strips.
     * Like Kitty's zoom layout.
     */
    public void maximizeFocusedPane() {
        if (mRoot == null || !(mRoot instanceof Branch) || mFocusedLeaf == null || mMaximizedLeaf != null)
            return;
        mMaximizedLeaf = mFocusedLeaf;
        saveWeights(mRoot);
        applyMaximize((Branch) mRoot, mFocusedLeaf);
        requestLayout();
    }

    /** Restore pane sizes to what they were before maximize. */
    public void restorePaneSizes() {
        if (mMaximizedLeaf == null) return;
        restoreWeights(mRoot);
        mMaximizedLeaf = null;
        mSavedBranches.clear();
        mSavedWeights.clear();
        requestLayout();
    }

    private void saveWeights(Node node) {
        if (node instanceof Branch) {
            Branch branch = (Branch) node;
            mSavedBranches.add(branch);
            List<Float> copy = new ArrayList<>(branch.weights);
            mSavedWeights.add(copy);
            for (Node child : branch.children)
                saveWeights(child);
        }
    }

    private void restoreWeights(Node node) {
        if (node instanceof Branch) {
            Branch branch = (Branch) node;
            int index = mSavedBranches.indexOf(branch);
            if (index >= 0) {
                branch.weights.clear();
                branch.weights.addAll(mSavedWeights.get(index));
            }
            for (Node child : branch.children)
                restoreWeights(child);
        }
    }

    private void applyMaximize(Branch branch, Leaf target) {
        int targetIndex = branch.children.indexOf(target);
        if (targetIndex < 0) return;
        int n = branch.children.size();
        float small = (1.0f - MAXIMIZED_WEIGHT) / Math.max(1, n - 1);
        for (int i = 0; i < n; i++)
            branch.weights.set(i, i == targetIndex ? MAXIMIZED_WEIGHT : small);
        Node child = branch.children.get(targetIndex);
        if (child instanceof Branch)
            applyMaximize((Branch) child, target);
    }

    /**
     * Move the divider between children {@code index} and {@code index + 1} of {@code branch} by
     * {@code delta} (along the branch axis), keeping both panes above the minimum size, and lay
     * out immediately.
     */
    void commitDivider(@NonNull DividerInfo divider, float delta) {
        Branch branch = divider.branch;
        int index = divider.index;
        Rect r = branch.mRect;
        boolean horizontal = branch.orientation == Orientation.HORIZONTAL;
        int mainSize = horizontal ? r.width() : r.height();

        int n = branch.children.size();
        float[] sizes = new float[n];
        float[] thick = new float[Math.max(0, n - 1)];
        float divTotal = 0;
        for (int i = 0; i < n - 1; i++) {
            View view = dividerView(branch, i);
            thick[i] = view != null ? (horizontal ? view.getMinimumWidth() : view.getMinimumHeight())
                : 0;
            divTotal += thick[i];
        }
        if (divTotal > mainSize) {
            float scale = mainSize / divTotal;
            for (int i = 0; i < thick.length; i++) thick[i] *= scale;
            divTotal = mainSize;
        }
        float available = Math.max(0, mainSize - divTotal);
        float weightSum = 0;
        for (int i = 0; i < n; i++) weightSum += branch.weights.get(i);
        if (weightSum <= 0) weightSum = n;
        float remaining = available;
        for (int i = 0; i < n - 1; i++) {
            sizes[i] = available * branch.weights.get(i) / weightSum;
            remaining -= sizes[i];
        }
        sizes[n - 1] = remaining;

        float minPane = mainSize * MIN_PANE_FRACTION;
        float si = sizes[index];
        float sj = sizes[index + 1];
        // The divider sits at the end of child `index`; moving it changes both sizes by delta.
        float d = Math.max(-(si - minPane), Math.min(delta, sj - minPane));
        float sip = si + d;
        float sjp = sj - d;
        float s = branch.weights.get(index) + branch.weights.get(index + 1);
        branch.weights.set(index, s * sip / (sip + sjp));
        branch.weights.set(index + 1, s - branch.weights.get(index));

        divider.mDragTranslation = 0;
        layoutNow();
    }

    /** Apply a drag translation to a divider (visual feedback while dragging), clamped to limits. */
    void setDividerTranslation(@NonNull DividerInfo divider, float translation) {
        translation = Math.max(divider.mDragMin, Math.min(translation, divider.mDragMax));
        divider.mDragTranslation = translation;
        View view = divider.view;
        if (divider.branch.orientation == Orientation.HORIZONTAL)
            view.setTranslationX(translation);
        else
            view.setTranslationY(translation);
        invalidate();
    }

    void resetDividerTranslation(@NonNull DividerInfo divider) {
        divider.mDragTranslation = 0;
        View view = divider.view;
        view.setTranslationX(0);
        view.setTranslationY(0);
        invalidate();
    }

    /** Measure and lay out now, like ViewGroup.requestLayout() followed by an immediate pass. */
    void layoutNow() {
        requestLayout();
        if (getWidth() == 0 || getHeight() == 0) return;
        measure(View.MeasureSpec.makeMeasureSpec(getWidth(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(getHeight(), View.MeasureSpec.EXACTLY));
        layout(getLeft(), getTop(), getRight(), getBottom());
        invalidate();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isSplit()) requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec);
        int height = getDefaultSize(getSuggestedMinimumHeight(), heightMeasureSpec);
        setMeasuredDimension(width, height);

        computeRects(width, height);
        for (int i = 0; i < mLeaves.size(); i++) {
            Leaf leaf = mLeaves.get(i);
            View view = leaf.view;
            if (view != null && view.getVisibility() != GONE)
                measureChild(view, leaf.mRect);
        }
        for (int i = 0; i < mDividers.size(); i++)
            measureChild(mDividers.get(i).view, mDividers.get(i).mRect);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        computeRects(r - l, b - t);
        for (int i = 0; i < mLeaves.size(); i++) {
            Leaf leaf = mLeaves.get(i);
            View view = leaf.view;
            if (view == null || view.getVisibility() == GONE) continue;
            Rect rect = leaf.mRect;
            view.layout(rect.left, rect.top, rect.right, rect.bottom);
        }
        for (int i = 0; i < mDividers.size(); i++) {
            DividerInfo div = mDividers.get(i);
            Rect rect = div.mRect;
            div.view.layout(rect.left + (int) div.mDragTranslation,
                rect.top + (int) div.mDragTranslation,
                rect.right + (int) div.mDragTranslation,
                rect.bottom + (int) div.mDragTranslation);
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (mRoot instanceof Branch && mFocusedLeaf != null) {
            for (int i = 0; i < mLeaves.size(); i++) {
                Leaf leaf = mLeaves.get(i);
                if (leaf != mFocusedLeaf)
                    canvas.drawRect(leaf.mRect, mScrimPaint);
            }
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        // Watch for taps on panes without the focus, to move the focus to them. The views still
        // get the events, so they can be scrolled.
        if (isSplit()) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mTapLeaf = leafAt(event.getX(), event.getY());
                    mDownX = event.getX();
                    mDownY = event.getY();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (mTapLeaf != null &&
                        (Math.abs(event.getX() - mDownX) > mTouchSlop ||
                         Math.abs(event.getY() - mDownY) > mTouchSlop))
                        mTapLeaf = null;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    mTapLeaf = null;
                    break;
                case MotionEvent.ACTION_UP:
                    if (mTapLeaf != null && mTapLeaf != mFocusedLeaf &&
                        event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout() &&
                        leafAt(event.getX(), event.getY()) == mTapLeaf && mListener != null) {
                        Leaf tapped = mTapLeaf;
                        mTapLeaf = null;
                        mListener.onPaneTapped(tapped);
                        return true;
                    }
                    mTapLeaf = null;
                    break;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean shouldDelayChildPressedState() {
        return false;
    }

    /* package */ static final class DividerInfo {
        @NonNull final SplitDividerView view;
        @NonNull final Branch branch;
        final int index;
        final Rect mRect = new Rect();
        float mDragTranslation;
        float mDragMin, mDragMax;

        DividerInfo(@NonNull SplitDividerView view, @NonNull Branch branch, int index) {
            this.view = view;
            this.branch = branch;
            this.index = index;
        }
    }

    // ------------------------------------------------------------------ private

    private void addDividerViewsTree(@NonNull Branch branch) {
        int n = branch.children.size();
        for (int i = 0; i < n - 1; i++) {
            SplitDividerView divider = new SplitDividerView(getContext(), branch.orientation);
            DividerInfo info = new DividerInfo(divider, branch, i);
            mDividers.add(info);
            divider.setListener(new SplitDividerView.Listener() {
                @Override
                public void onDrag(float delta) {
                    setDividerTranslation(info, delta);
                }

                @Override
                public void onCommit(float delta) {
                    resetDividerTranslation(info);
                    commitDivider(info, delta);
                    if (mListener != null) mListener.onDividerCommitted(divider, delta);
                }

                @Override
                public void onClick() {
                    if (mListener != null) mListener.onDividerClicked(divider);
                }
            });
            addView(divider);
        }
        for (int i = 0; i < branch.children.size(); i++) {
            Node child = branch.children.get(i);
            if (child instanceof Branch)
                addDividerViewsTree((Branch) child);
        }
    }

    /** Rebuild the divider views of every branch so they match the current tree. */
    private void rebuildDividerViews() {
        for (int i = 0; i < mDividers.size(); i++)
            removeView(mDividers.get(i).view);
        mDividers.clear();
        if (mRoot instanceof Branch)
            addDividerViewsTree((Branch) mRoot);
        requestLayout();
    }

    @Nullable
    private SplitDividerView dividerView(@NonNull Branch branch, int index) {
        for (int i = 0; i < mDividers.size(); i++) {
            DividerInfo d = mDividers.get(i);
            if (d.branch == branch && d.index == index) return d.view;
        }
        return null;
    }

    @Nullable
    private DividerInfo dividerInfo(@NonNull Branch branch, int index) {
        for (int i = 0; i < mDividers.size(); i++) {
            DividerInfo d = mDividers.get(i);
            if (d.branch == branch && d.index == index) return d;
        }
        return null;
    }

    private void computeRects(int width, int height) {
        mLeaves.clear();
        if (mRoot == null) return;
        if (mRoot instanceof Leaf) {
            mRoot.mRect.set(0, 0, width, height);
            collectLeaves();
            return;
        }
        layoutBranch((Branch) mRoot, 0, 0, width, height);
        collectLeaves();
    }

    private void layoutBranch(@NonNull Branch branch, int l, int t, int r, int b) {
        branch.mRect.set(l, t, r, b);
        boolean horizontal = branch.orientation == Orientation.HORIZONTAL;
        int mainSize = horizontal ? r - l : b - t;
        int cross1 = horizontal ? t : l;
        int cross2 = horizontal ? b : r;

        int n = branch.children.size();
        float[] thick = new float[Math.max(0, n - 1)];
        float divTotal = 0;
        for (int i = 0; i < n - 1; i++) {
            View view = dividerView(branch, i);
            thick[i] = view != null ? (horizontal ? view.getMinimumWidth() : view.getMinimumHeight())
                : 0;
            divTotal += thick[i];
        }
        if (divTotal > mainSize) {
            float scale = mainSize / divTotal;
            for (int i = 0; i < thick.length; i++) thick[i] *= scale;
            divTotal = mainSize;
        }
        float available = Math.max(0, mainSize - divTotal);

        float[] sizes = new float[n];
        float weightSum = 0;
        for (int i = 0; i < n; i++) weightSum += branch.weights.get(i);
        if (weightSum <= 0) weightSum = n;
        float remaining = available;
        for (int i = 0; i < n - 1; i++) {
            sizes[i] = available * branch.weights.get(i) / weightSum;
            remaining -= sizes[i];
        }
        sizes[n - 1] = remaining;

        int pos = horizontal ? l : t;
        for (int i = 0; i < n; i++) {
            Node child = branch.children.get(i);
            int size = Math.round(sizes[i]);
            if (horizontal)
                child.mRect.set(pos, cross1, pos + size, cross2);
            else
                child.mRect.set(cross1, pos, cross2, pos + size);
            if (child instanceof Branch)
                layoutBranch((Branch) child, child.mRect.left, child.mRect.top,
                    child.mRect.right, child.mRect.bottom);
            if (i < n - 1) {
                DividerInfo div = dividerInfo(branch, i);
                int tck = Math.round(thick[i]);
                if (div != null) {
                    if (horizontal)
                        div.mRect.set(pos + size, cross1, pos + size + tck, cross2);
                    else
                        div.mRect.set(cross1, pos + size, cross2, pos + size + tck);
                    div.mDragMin = -(sizes[i] - mainSize * MIN_PANE_FRACTION);
                    div.mDragMax = sizes[i + 1] - mainSize * MIN_PANE_FRACTION;
                }
            }
            pos += size + (i < n - 1 ? Math.round(thick[i]) : 0);
        }
    }

    void collectLeaves() {
        mLeaves.clear();
        if (mRoot != null) mRoot.collectLeaves(mLeaves);
    }

    @Nullable
    private Leaf leafAt(float x, float y) {
        for (int i = 0; i < mLeaves.size(); i++) {
            Leaf leaf = mLeaves.get(i);
            Rect rect = leaf.mRect;
            if (rect.contains((int) x, (int) y)) return leaf;
        }
        return null;
    }

    private static void measureChild(@NonNull View child, @NonNull Rect rect) {
        child.measure(View.MeasureSpec.makeMeasureSpec(rect.width(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(rect.height(), View.MeasureSpec.EXACTLY));
    }

    private void removeLeaf(@NonNull Leaf leaf) {
        Branch parent = leaf.mParent;
        if (parent != null) {
            parent.children.remove(leaf);
            leaf.mParent = null;
            // Remove the dividers of this branch.
            mDividers.removeIf(d -> {
                if (d.branch == parent) {
                    removeView(d.view);
                    return true;
                }
                return false;
            });
            if (parent.children.size() == 1) {
                Node only = parent.children.get(0);
                only.mParent = parent.mParent;
                if (parent.mParent != null) {
                    parent.mParent.children.set(parent.mParent.children.indexOf(parent), only);
                } else {
                    mRoot = only;
                }
            } else if (parent.children.isEmpty() && parent.mParent == null) {
                mRoot = null;
            }
        } else {
            mRoot = null;
        }
    }
}
