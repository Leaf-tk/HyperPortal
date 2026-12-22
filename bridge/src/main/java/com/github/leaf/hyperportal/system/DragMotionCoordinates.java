// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

import java.util.List;

/** Validated WMS controller and drag-state hook coordinates. */
final class DragMotionCoordinates {
    final float x;
    final float y;

    private DragMotionCoordinates(float x, float y) {
        this.x = x;
        this.y = y;
    }

    static DragMotionCoordinates from(List<?> args) {
        if (args == null) return null;
        int offset;
        if (args.size() == 2) {
            // DragState.updateDragSurfaceLocked(float x, float y).
            offset = 0;
        } else if (args.size() == 3 && args.get(0) instanceof Boolean) {
            // DragDropController.handleMotionEvent(boolean, float x, float y).
            offset = 1;
        } else if (args.size() >= 4) {
            // Vendor controller variant with two leading arguments.
            offset = 2;
        } else {
            return null;
        }
        if (!(args.get(offset) instanceof Number)
                || !(args.get(offset + 1) instanceof Number)) return null;
        float x = ((Number) args.get(offset)).floatValue();
        float y = ((Number) args.get(offset + 1)).floatValue();
        if (!Float.isFinite(x) || !Float.isFinite(y)) return null;
        return new DragMotionCoordinates(x, y);
    }
}
