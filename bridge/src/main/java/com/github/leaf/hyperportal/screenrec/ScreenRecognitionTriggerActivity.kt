// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.Activity
import android.os.Bundle

/**
 * Transparent zero-animation entry activity shared by:
 * 1) App Shortcut (and external automation tools / quick commands),
 * 2) Pinned Desktop Shortcut,
 * 3) Quick Settings TileService.
 *
 * It finishes immediately before asking system_server to capture the screen so
 * no overlay window from HyperPortal appears in the screenshot.
 */
class ScreenRecognitionTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fromQsTile = intent?.getBooleanExtra(ScreenRecognitionContract.EXTRA_FROM_QS_TILE, false) == true
        val delayMs = if (fromQsTile) {
            ScreenRecognitionContract.QS_TILE_COLLAPSE_DELAY_MS
        } else {
            ScreenRecognitionContract.DEFAULT_LAUNCH_DELAY_MS
        }
        ScreenRecognitionLauncher.scheduleCapture(applicationContext, delayMs)
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
}
