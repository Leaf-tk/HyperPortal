// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr

import android.content.Context
import android.graphics.Bitmap
import com.github.leaf.hyperportal.data.HyperPortalPreferences

/**
 * Routes in-process HyperPortal OCR calls to the configured engine
 * (bundled Google ML Kit v2 by default, or Xiaomi AICR).
 *
 * Do NOT use from SystemUI (`PortalSystemUiModule`), which lacks HyperPortal's
 * ML Kit model assets and initialization provider.
 */
object OcrEngineRouter {

    @JvmStatic
    fun recognize(
        context: Context,
        bitmap: Bitmap,
        callback: AicrOcrClient.Callback,
    ): OcrRequest? = when (HyperPortalPreferences.getScreenRecOcrEngine(context)) {
        HyperPortalPreferences.OCR_ENGINE_AICR -> AicrOcrClient.recognize(context, bitmap, callback)
        else -> MlKitOcrClient.recognize(context, bitmap, callback)
    }

    @JvmStatic
    fun recognizeForScreenRec(
        context: Context,
        fullBitmap: Bitmap,
        maxEdge: Int,
        callback: AicrOcrClient.ResultCallback,
    ): OcrRequest? = when (HyperPortalPreferences.getScreenRecOcrEngine(context)) {
        HyperPortalPreferences.OCR_ENGINE_AICR ->
            AicrOcrClient.recognizeForScreenRec(context, fullBitmap, maxEdge, callback)
        else -> MlKitOcrClient.recognizeForScreenRec(context, fullBitmap, maxEdge, callback)
    }
}
