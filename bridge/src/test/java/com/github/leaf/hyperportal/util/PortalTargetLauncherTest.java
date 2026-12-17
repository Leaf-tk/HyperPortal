// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.util;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PortalTargetLauncherTest {
    @Test public void disabledOrUnsupportedStartsNormallyOnce() {
        List<String> calls = new ArrayList<>();
        assertFalse(PortalTargetLauncher.attemptLaunch(false,
                () -> calls.add("window"), () -> calls.add("normal")));
        assertEquals(Arrays.asList("normal"), calls);
    }

    @Test public void acceptedWindowDoesNotSendContentAgain() {
        List<String> calls = new ArrayList<>();
        assertTrue(PortalTargetLauncher.attemptLaunch(true,
                () -> calls.add("window"), () -> calls.add("normal")));
        assertEquals(Arrays.asList("window"), calls);
    }

    @Test public void rejectedWindowRetriesNormalOnce() {
        List<String> calls = new ArrayList<>();
        assertFalse(PortalTargetLauncher.attemptLaunch(true, () -> {
            calls.add("window");
            throw new SecurityException("window options denied");
        }, () -> calls.add("normal")));
        assertEquals(Arrays.asList("window", "normal"), calls);
    }

    @Test public void failedNormalRetryIsReportedToCaller() {
        IllegalStateException failure = new IllegalStateException("target missing");
        try {
            PortalTargetLauncher.attemptLaunch(true,
                    () -> { throw new SecurityException("window denied"); },
                    () -> { throw failure; });
            fail("must not claim success when both launches fail");
        } catch (IllegalStateException actual) {
            assertSame(failure, actual);
        }
    }

    @Test public void ordinaryLaunchFailureIsNotRetried() {
        int[] calls = {0};
        try {
            PortalTargetLauncher.attemptLaunch(false,
                    () -> fail("window launch must stay disabled"), () -> {
                        calls[0]++;
                        throw new IllegalStateException("target missing");
                    });
            fail("normal launch failure must propagate");
        } catch (IllegalStateException expected) {
            assertEquals(1, calls[0]);
        }
    }

    @Test public void settingAppliesFreeformToEveryTargetIncludingDualAppChooser() {
        assertTrue(PortalTargetLauncher.shouldUseFreeform(true));
        assertFalse(PortalTargetLauncher.shouldUseFreeform(false));
    }
}
