// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

import org.junit.Test;
import static org.junit.Assert.*;

public class PortalDragStatePolicyTest {
    @Test public void appMotionCannotCollapseAnExpandedDualEdgeBar() {
        assertTrue(PortalDragStatePolicy.accepts("both", 2, true));
        assertFalse(PortalDragStatePolicy.accepts("both", 1, false));
        assertFalse(PortalDragStatePolicy.accepts("both", 2, false));
        assertTrue(PortalDragStatePolicy.accepts("both", 1, true));
        assertTrue(PortalDragStatePolicy.accepts("both", 2, true));
    }

    @Test public void serverStartupAndAnyObserversEndStillWork() {
        assertTrue(PortalDragStatePolicy.accepts("both", 1, true));
        assertTrue(PortalDragStatePolicy.accepts("both", 0, false));
        assertTrue(PortalDragStatePolicy.accepts("both", 0, true));
    }

    @Test public void existingModesKeepTheirAppLocalMotionFeed() {
        for (String mode : new String[]{"bottom", "right", "top"}) {
            assertTrue(PortalDragStatePolicy.accepts(mode, 1, false));
            assertTrue(PortalDragStatePolicy.accepts(mode, 2, false));
            assertTrue(PortalDragStatePolicy.accepts(mode, 0, false));
        }
    }
}
