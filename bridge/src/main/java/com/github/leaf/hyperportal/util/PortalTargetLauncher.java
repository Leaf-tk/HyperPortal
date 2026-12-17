// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.util;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import java.lang.reflect.Method;

/** Launch options belong to the final recipient, never to our transparent proxy. */
public final class PortalTargetLauncher {
    private static final String TAG = "HyperPortal/TargetLauncher";
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private PortalTargetLauncher() { }

    /** May query package/window state; call off SystemUI's input thread. */
    public static Bundle createOptions(Context context, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) return null;
        try {
            Class<?> utils = Class.forName("android.util.MiuiMultiWindowUtils", false,
                    context.getClassLoader());
            Object options;
            try {
                Method factory = utils.getMethod("getActivityOptions",
                        Context.class, String.class, boolean.class, boolean.class);
                options = factory.invoke(null, context, targetPackage, true, false);
            } catch (NoSuchMethodException olderSystem) {
                Method factory = utils.getMethod("getActivityOptions",
                        Context.class, String.class, boolean.class);
                options = factory.invoke(null, context, targetPackage, true);
            }
            // MIUI can encode its scaled freeform request in vendor options that
            // do not expose WINDOWING_MODE_FREEFORM through the public getter.
            // The vendor factory's nonnull result is the authoritative acceptance.
            if (options instanceof ActivityOptions) {
                return ((ActivityOptions) options).toBundle();
            }
            return null;
        } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
            // Standard Android fallback only on devices advertising freeform support.
            try {
                if (!context.getPackageManager().hasSystemFeature(
                        "android.software.freeform_window_management")) return null;
                ActivityOptions options = ActivityOptions.makeBasic();
                ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class)
                        .invoke(options, WINDOWING_MODE_FREEFORM);
                return options.toBundle();
            } catch (ReflectiveOperationException | RuntimeException failure) {
                PortalLog.w(TAG, "standard freeform options unavailable", failure);
                return null;
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            PortalLog.w(TAG, "HyperOS freeform options unavailable target=" + targetPackage, failure);
            return null;
        }
    }

    /** The feature setting alone controls whether every target gets vendor window options. */
    public static boolean shouldUseFreeform(boolean requested) {
        return requested;
    }

    /** Returns whether options were accepted; normal-launch failure still propagates. */
    public static boolean start(Context context, Intent intent, Bundle options) {
        return attemptLaunch(options != null, () -> {
            try {
                context.startActivity(new Intent(intent), new Bundle(options));
            } catch (RuntimeException failure) {
                PortalLog.w(TAG, "freeform start rejected; retrying original intent", failure);
                throw failure;
            }
        }, () -> context.startActivity(new Intent(intent)));
    }

    static boolean attemptLaunch(boolean hasOptions, Runnable windowed, Runnable normal) {
        if (hasOptions) {
            try {
                windowed.run();
                return true;
            } catch (RuntimeException rejected) {
                // Retry once with the same payload/grants and no window options.
            }
        }
        normal.run();
        return false;
    }
}
