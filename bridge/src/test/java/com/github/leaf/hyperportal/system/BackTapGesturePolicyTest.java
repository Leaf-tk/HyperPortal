package com.github.leaf.hyperportal.system;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BackTapGesturePolicyTest {

    @Test
    public void doubleAndTripleTapAreIndependentlyControlled() {
        assertTrue(BackTapGesturePolicy.shouldIntercept(
                "launch_xiaoai_screen_identification",
                BackTapGesturePolicy.ACTION_BACK_DOUBLE_TAP,
                true,
                false));
        assertFalse(BackTapGesturePolicy.shouldIntercept(
                "launch_xiaoai_screen_identification",
                BackTapGesturePolicy.ACTION_BACK_TRIPLE_TAP,
                true,
                false));

        assertFalse(BackTapGesturePolicy.shouldIntercept(
                "launch_voice_assistant",
                BackTapGesturePolicy.ACTION_BACK_DOUBLE_TAP,
                false,
                true));
        assertTrue(BackTapGesturePolicy.shouldIntercept(
                "launch_voice_assistant",
                BackTapGesturePolicy.ACTION_BACK_TRIPLE_TAP,
                false,
                true));
    }

    @Test
    public void unrelatedActionsAreNeverIntercepted() {
        assertFalse(BackTapGesturePolicy.shouldIntercept("screen_shot", "long_press_power_key", true, true));
        assertFalse(BackTapGesturePolicy.shouldIntercept("launch_camera", "double_click_power_key", true, true));
        assertFalse(BackTapGesturePolicy.shouldIntercept("launch_camera", null, true, true));
        assertFalse(BackTapGesturePolicy.shouldIntercept("launch_camera", "", true, true));
    }

    @Test
    public void emptyOrNoneFunctionIsNeverIntercepted() {
        assertFalse(BackTapGesturePolicy.isConfiguredFunction(null));
        assertFalse(BackTapGesturePolicy.isConfiguredFunction(""));
        assertFalse(BackTapGesturePolicy.isConfiguredFunction("   "));
        assertFalse(BackTapGesturePolicy.isConfiguredFunction("none"));
        assertFalse(BackTapGesturePolicy.isConfiguredFunction("NONE"));
        assertFalse(BackTapGesturePolicy.shouldIntercept("none", BackTapGesturePolicy.ACTION_BACK_DOUBLE_TAP, true, true));
        assertFalse(BackTapGesturePolicy.shouldIntercept(null, BackTapGesturePolicy.ACTION_BACK_TRIPLE_TAP, true, true));
    }

    @Test
    public void anyConfiguredHyperOsActionIsInterceptedWhenEnabled() {
        assertTrue(BackTapGesturePolicy.shouldIntercept(
                "launch_xiaoai_screen_identification",
                BackTapGesturePolicy.ACTION_BACK_DOUBLE_TAP,
                true,
                false));
        assertTrue(BackTapGesturePolicy.shouldIntercept(
                "launch_voice_assistant",
                BackTapGesturePolicy.ACTION_BACK_DOUBLE_TAP,
                true,
                false));
        assertTrue(BackTapGesturePolicy.shouldIntercept(
                "screen_shot",
                BackTapGesturePolicy.ACTION_BACK_TRIPLE_TAP,
                false,
                true));
        assertTrue(BackTapGesturePolicy.shouldIntercept(
                "launch_camera",
                BackTapGesturePolicy.ACTION_BACK_TRIPLE_TAP,
                false,
                true));
    }

    @Test
    public void debounceRespectsMinimumIntervalBoundaries() {
        assertFalse(BackTapGesturePolicy.isDebounced(100L, 0L, 600L));
        assertTrue(BackTapGesturePolicy.isDebounced(1000L, 1000L, 600L));
        assertTrue(BackTapGesturePolicy.isDebounced(1599L, 1000L, 600L));
        assertFalse(BackTapGesturePolicy.isDebounced(1600L, 1000L, 600L));
        assertFalse(BackTapGesturePolicy.isDebounced(2000L, 1000L, 600L));
    }
}
