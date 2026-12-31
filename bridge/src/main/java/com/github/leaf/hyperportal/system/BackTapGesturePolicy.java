package com.github.leaf.hyperportal.system;

/**
 * Pure-Java decision policy for intercepting HyperOS Back Double-Tap / Triple-Tap
 * shortcuts inside {@code system_server}.
 */
public final class BackTapGesturePolicy {

    public static final String ACTION_BACK_DOUBLE_TAP = "back_double_tap";
    public static final String ACTION_BACK_TRIPLE_TAP = "back_triple_tap";

    private BackTapGesturePolicy() {
    }

    /**
     * Returns {@code true} only when the system shortcut function is configured
     * to a real action (non-null, non-blank, and not {@code "none"}).
     */
    public static boolean isConfiguredFunction(String function) {
        if (function == null) {
            return false;
        }
        String trimmed = function.trim();
        return !trimmed.isEmpty() && !"none".equalsIgnoreCase(trimmed);
    }

    /**
     * Returns {@code true} when a {@code ShortCutActionsUtils.triggerFunction} call
     * should be intercepted and redirected to HyperPortal full-screen recognition.
     */
    public static boolean shouldIntercept(String function,
                                          String action,
                                          boolean doubleTapEnabled,
                                          boolean tripleTapEnabled) {
        if (!isConfiguredFunction(function)) {
            return false;
        }
        if (ACTION_BACK_DOUBLE_TAP.equals(action)) {
            return doubleTapEnabled;
        }
        if (ACTION_BACK_TRIPLE_TAP.equals(action)) {
            return tripleTapEnabled;
        }
        return false;
    }

    /**
     * Returns {@code true} when another trigger arrived within {@code minIntervalMs}
     * of the previous trigger.
     */
    public static boolean isDebounced(long nowMs, long lastTriggerMs, long minIntervalMs) {
        return lastTriggerMs > 0L && nowMs >= lastTriggerMs && (nowMs - lastTriggerMs) < minIntervalMs;
    }
}
