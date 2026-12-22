// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

import org.junit.Test;
import static org.junit.Assert.*;

public class DualEdgeTriggerTest {
    private final DualEdgeTrigger trigger = new DualEdgeTrigger();

    private DualEdgeTrigger.Result move(float x) {
        return trigger.update(x, 1000f, 0.76f, 35f, 10f);
    }

    private void expanded(String edge, float x) {
        DualEdgeTrigger.Result r = move(x);
        assertEquals(edge, r.edge);
        assertTrue(r.expanded);
    }

    @Test public void oneDragCanTraverseLeftRightAndLeftAgain() {
        assertNull(move(500f).edge);
        expanded("left", 200f);
        assertFalse(move(500f).expanded);
        expanded("right", 800f);
        assertFalse(move(500f).expanded);
        expanded("left", 200f);
    }

    @Test public void aLeftOriginCanReachTheOppositeEdgeThenReturn() {
        assertFalse(move(50f).expanded);
        expanded("right", 900f);
        expanded("left", 200f);
    }

    @Test public void aRightOriginCanReachTheOppositeEdgeThenReturn() {
        assertFalse(move(950f).expanded);
        expanded("left", 100f);
        expanded("right", 800f);
    }

    @Test public void leftOriginNeedsOutwardIntentOnlyBeforeLeavingItsZone() {
        move(200f);
        assertFalse(move(166f).expanded);
        expanded("left", 165f);
        assertTrue(move(190f).expanded);
        assertFalse(move(191f).expanded);
        assertFalse(move(500f).expanded);
        expanded("left", 220f);
    }

    @Test public void rightOriginNeedsOutwardIntentOnlyBeforeLeavingItsZone() {
        move(800f);
        assertFalse(move(834f).expanded);
        expanded("right", 835f);
        assertTrue(move(810f).expanded);
        assertFalse(move(809f).expanded);
        assertFalse(move(500f).expanded);
        expanded("right", 780f);
    }

    @Test public void eachEdgeRetainsItsHysteresisBand() {
        move(500f);
        expanded("left", 200f);
        assertTrue(move(280f).expanded);
        assertFalse(move(310f).expanded);
        expanded("right", 800f);
        assertTrue(move(720f).expanded);
        assertFalse(move(690f).expanded);
    }

    @Test public void sparseMotionCanChangeSidesWithoutAnIntermediatePhaseOne() {
        move(500f);
        expanded("left", 100f);
        expanded("right", 900f);
        expanded("left", 100f);
    }

    @Test public void midpointThresholdFollowsMovementNotTheFirstSide() {
        trigger.update(500f, 1000f, 0.5f, 35f, 10f);
        DualEdgeTrigger.Result left = trigger.update(450f, 1000f, 0.5f, 35f, 10f);
        assertEquals("left", left.edge);
        assertTrue(left.expanded);
        DualEdgeTrigger.Result right = trigger.update(550f, 1000f, 0.5f, 35f, 10f);
        assertEquals("right", right.edge);
        assertTrue(right.expanded);
    }

    @Test public void repeatedCoordinatesDoNotInventMotionOrCollapseAnOpenBar() {
        assertFalse(move(200f).expanded);
        assertFalse(move(200f).expanded);
        expanded("left", 150f);
        assertTrue(move(150f).expanded);
    }

    @Test public void resetStartsAnIndependentSession() {
        move(500f);
        expanded("left", 100f);
        trigger.reset();
        assertNull(move(900f).edge);
        assertFalse(move(930f).expanded);
        expanded("right", 940f);
    }

    @Test public void invalidSamplesDoNotCorruptTheLastValidDecision() {
        move(500f);
        expanded("left", 100f);
        assertEquals("left", trigger.update(Float.NaN, 1000f, 0.76f, 35f, 10f).edge);
        assertTrue(trigger.update(500f, 0f, 0.76f, 35f, 10f).expanded);
        expanded("right", 900f);
    }
}
