// SPDX-License-Identifier: GPL-3.0-or-later
package com.xiaomi.algorithm.model;

/**
 * Exact JNI mirror of {@code com.xiaomi.algorithm.model.DetectionBox} in
 * {@code com.miui.voiceassist}'s {@code libaiimagedetect.so}.
 * Do not rename package, class, constructor signature, or fields.
 */
public final class DetectionBox {
    public float minX;
    public float minY;
    public float maxX;
    public float maxY;
    public int cls;
    public float prob;

    public DetectionBox(float minX, float minY, float maxX, float maxY, int cls, float prob) {
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
        this.cls = cls;
        this.prob = prob;
    }

    @Override
    public String toString() {
        return "DetectionBox(minX=" + minX
                + ", minY=" + minY
                + ", maxX=" + maxX
                + ", maxY=" + maxY
                + ", cls=" + cls
                + ", prob=" + prob + ")";
    }
}
