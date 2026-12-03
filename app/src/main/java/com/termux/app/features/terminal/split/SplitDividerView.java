package com.termux.app.features.terminal.split;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.NonNull;

import com.google.android.material.color.MaterialColors;
import com.termux.R;

/**
 * A divider between two adjacent panes of a {@link SplitTerminalLayout}, with a drag handle.
 * Dragging it moves it and resizes the two adjacent panes when released. Tapping it shows the split
 * screen options. The divider is drawn along the axis of its branch: vertical when the panes are
 * side by side, horizontal when they are stacked.
 */
@SuppressLint("ViewConstructor")
final class SplitDividerView extends View {

    interface Listener {
        /** The divider was dragged by {@code delta} pixels along the branch axis. */
        void onDrag(float delta);

        /** The divider drag was committed with {@code delta} pixels along the branch axis. */
        void onCommit(float delta);

        /** The divider was tapped. */
        void onClick();
    }

    private Listener mListener;

    void setListener(@NonNull Listener listener) {
        mListener = listener;
    }
    private final Paint mBackgroundPaint = new Paint();
    private final Paint mHandlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mHandleRect = new RectF();
    private final int mHandleColor;
    private final int mPressedHandleColor;
    private final int mDraggingHandleColor;
    private final float mHandleLength;
    private final float mHandleThickness;
    private final int mTouchSlop;

    private final SplitTerminalLayout.Orientation mOrientation;
    private float mDownRawPosition;
    private boolean mDragging;
    private boolean mPressed;

    SplitDividerView(@NonNull Context context,
                     @NonNull SplitTerminalLayout.Orientation orientation) {
        super(context);
        mOrientation = orientation;
        float density = getResources().getDisplayMetrics().density;
        // A slim divider track so panes feel close together, with a larger handle that's easy to grab.
        int size = Math.round(8 * density);
        setMinimumWidth(size);
        setMinimumHeight(size);
        mHandleLength = 40 * density;
        mHandleThickness = 6 * density;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        mBackgroundPaint.setColor(MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorSurfaceContainer, 0xFF2A2A2A));
        mHandleColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, 0xFF606060);
        mPressedHandleColor = MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF909090);
        mDraggingHandleColor = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFFFFFFFF);
        mHandlePaint.setColor(mHandleColor);

        setContentDescription(context.getString(R.string.feature_terminal_split_divider));
        setFocusable(false);
    }

    /** Whether the panes this divider separates are side by side. */
    boolean isSideBySide() {
        return mOrientation == SplitTerminalLayout.Orientation.HORIZONTAL;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        int width = getWidth(), height = getHeight();
        canvas.drawRect(0, 0, width, height, mBackgroundPaint);
        float centerX = width / 2f, centerY = height / 2f;
        if (isSideBySide()) {
            // Vertical divider: a vertical handle.
            mHandleRect.set(centerX - mHandleThickness / 2, centerY - mHandleLength / 2,
                centerX + mHandleThickness / 2, centerY + mHandleLength / 2);
        } else {
            // Horizontal divider: a horizontal handle.
            mHandleRect.set(centerX - mHandleLength / 2, centerY - mHandleThickness / 2,
                centerX + mHandleLength / 2, centerY + mHandleThickness / 2);
        }
        mHandlePaint.setColor(mDragging
            ? mDraggingHandleColor
            : mPressed ? mPressedHandleColor : mHandleColor);
        canvas.drawRoundRect(mHandleRect, mHandleThickness / 2, mHandleThickness / 2, mHandlePaint);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float rawPosition = isSideBySide() ? event.getRawX() : event.getRawY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // Leave swipes from the left edge to the navigation drawer, which opens from there.
                if (!isSideBySide() && event.getX() < 24 * getResources().getDisplayMetrics().density)
                    return false;
                mDownRawPosition = rawPosition;
                mDragging = false;
                mPressed = true;
                invalidate();
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float delta = rawPosition - mDownRawPosition;
                if (!mDragging && Math.abs(delta) > mTouchSlop) {
                    mDragging = true;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                }
                if (mDragging) {
                    mListener.onDrag(delta);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                mPressed = false;
                if (mDragging) {
                    mDragging = false;
                    invalidate();
                    mListener.onCommit(rawPosition - mDownRawPosition);
                } else {
                    performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                mPressed = false;
                mDragging = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        mListener.onClick();
        return true;
    }
}
