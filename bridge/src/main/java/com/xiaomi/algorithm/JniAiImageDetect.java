// SPDX-License-Identifier: GPL-3.0-or-later
package com.xiaomi.algorithm;

import com.xiaomi.algorithm.model.DetectionBox;

/**
 * Exact JNI stub for {@code com.miui.voiceassist}'s {@code libaiimagedetect.so}.
 * Intentionally has NO static {@code System.loadLibrary} block because native
 * libraries are loaded dynamically from the installed voiceassist APK at runtime.
 */
public final class JniAiImageDetect {
    private JniAiImageDetect() {
    }

    public static native int processImageDetect(byte[] rgb,
                                                int width,
                                                int height,
                                                String modelPath,
                                                int flag);

    public static native DetectionBox[] getResult();
}
