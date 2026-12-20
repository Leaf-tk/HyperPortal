// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class DragMotionCoordinatesTest {
    private void coordinates(float x, float y, Object... args) {
        DragMotionCoordinates result = DragMotionCoordinates.from(Arrays.asList(args));
        assertNotNull(result);
        assertEquals(x, result.x, 0f);
        assertEquals(y, result.y, 0f);
    }

    @Test public void controllerBooleanAndTwoCoordinatesDoNotBecomeZero() {
        coordinates(120f, 930f, true, 120f, 930f);
        coordinates(810f, 930f, false, 810f, 930f);
    }

    @Test public void dragStateAndVendorSignaturesKeepTheirCoordinates() {
        coordinates(20f, 300f, 20f, 300f);
        coordinates(900f, 350f, new Object(), false, 900f, 350f);
        coordinates(-5f, 0f, -5f, 0f);
        coordinates(0f, 0f, true, 0f, 0f);
    }

    @Test public void unsupportedArgumentsDoNotSeedTheDragOrigin() {
        assertNull(DragMotionCoordinates.from(null));
        assertNull(DragMotionCoordinates.from(Collections.emptyList()));
        assertNull(DragMotionCoordinates.from(Arrays.asList(true, 10f)));
        assertNull(DragMotionCoordinates.from(Arrays.asList(1, 10f, 20f)));
        assertNull(DragMotionCoordinates.from(Arrays.asList(true, "x", 20f)));
    }

    @Test public void nonFiniteCoordinatesAreIgnored() {
        assertNull(DragMotionCoordinates.from(Arrays.asList(Float.NaN, 0f)));
        assertNull(DragMotionCoordinates.from(Arrays.asList(0f, Float.POSITIVE_INFINITY)));
        assertNull(DragMotionCoordinates.from(Arrays.asList(true, Float.NEGATIVE_INFINITY, 20f)));
    }

    @Test public void bothHookSignaturesDriveTheSameSwitchableDrag() {
        DualEdgeTrigger trigger = new DualEdgeTrigger();
        for (float x : new float[]{500f, 100f, 500f, 900f, 500f, 100f}) {
            DragMotionCoordinates controller = DragMotionCoordinates.from(Arrays.asList(true, x, 800f));
            trigger.update(controller.x, 1000f, 0.76f, 35f, 10f);
            DragMotionCoordinates surface = DragMotionCoordinates.from(Arrays.asList(x, 800f));
            DualEdgeTrigger.Result result = trigger.update(surface.x, 1000f, 0.76f, 35f, 10f);
            if (x == 100f || x == 900f) {
                assertTrue(result.expanded);
                assertEquals(x == 100f ? "left" : "right", result.edge);
            } else {
                assertFalse(result.expanded);
            }
        }
    }
}
