// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

/** Per-drag dual-edge hysteresis, independent of Android surfaces or UI timing. */
final class DualEdgeTrigger {
    static final class Result {
        final String edge;
        final boolean expanded;

        Result(String edge, boolean expanded) {
            this.edge = edge;
            this.expanded = expanded;
        }
    }

    private float mStartX = Float.NaN;
    private float mPreviousX;
    private boolean mLeftArmed;
    private boolean mRightArmed;
    private Result mResult = new Result(null, false);

    synchronized void reset() {
        mStartX = Float.NaN;
        mPreviousX = 0f;
        mLeftArmed = false;
        mRightArmed = false;
        mResult = new Result(null, false);
    }

    synchronized Result update(float x, float width, float enterFactor,
            float outwardSwipe, float retreat) {
        if (!Float.isFinite(x) || !Float.isFinite(width) || width <= 0f
                || !Float.isFinite(enterFactor) || enterFactor < 0.5f || enterFactor > 0.95f) {
            return mResult;
        }
        float leftEnter = width * (1f - enterFactor);
        float rightEnter = width * enterFactor;
        float exitFactor = Math.max(0.40f, enterFactor - 0.06f);
        if (Float.isNaN(mStartX)) {
            mStartX = x;
            mPreviousX = x;
        }
        // The deliberate outward swipe applies only until an edge-origin drag
        // leaves its starting hot zone. Either edge can then be re-entered.
        if (x > leftEnter) mLeftArmed = true;
        if (x < rightEnter) mRightArmed = true;

        String edge = mResult.edge;
        boolean expanded = mResult.expanded;
        if (expanded && "left".equals(edge)) {
            expanded = x <= width * (1f - exitFactor)
                    && (mLeftArmed || x <= mStartX - retreat);
        } else if (expanded && "right".equals(edge)) {
            expanded = x >= width * exitFactor
                    && (mRightArmed || x >= mStartX + retreat);
        }
        float dx = x - mPreviousX;
        if (dx < 0f && x <= leftEnter && (mLeftArmed || x <= mStartX - outwardSwipe)) {
            edge = "left";
            expanded = true;
        } else if (dx > 0f && x >= rightEnter && (mRightArmed || x >= mStartX + outwardSwipe)) {
            edge = "right";
            expanded = true;
        }
        mPreviousX = x;
        if (expanded != mResult.expanded
                || (edge == null ? mResult.edge != null : !edge.equals(mResult.edge))) {
            mResult = new Result(edge, expanded);
        }
        return mResult;
    }
}
