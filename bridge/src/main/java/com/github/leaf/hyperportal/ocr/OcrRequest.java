// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr;

/** Cancellable handle returned by OCR engine clients. */
public interface OcrRequest {
    void cancel();
}
