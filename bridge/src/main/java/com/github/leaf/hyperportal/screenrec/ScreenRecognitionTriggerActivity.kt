// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.Activity
import android.os.Bundle
import com.github.leaf.hyperportal.data.HyperPortalPreferences

/**
 * Transparent zero-animation entry activity shared by:
 * 1) App Shortcut (and external automation tools / quick commands),
 * 2) Pinned Desktop Shortcut,
 * 3) Quick Settings TileService.
 *
 * Waits for the launcher menu, floating trigger UI, or control center shade to
 * dismiss cleanly (configurable delays in Settings) before asking system_server
 * to capture the screen.
 */
class ScreenRecognitionTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val explicitDelay = intent?.getLongExtra(ScreenRecognitionContract.EXTRA_DELAY_MS, -1L) ?: -1L
        val fromQsTile = intent?.getBooleanExtra(ScreenRecognitionContract.EXTRA_FROM_QS_TILE, false) == true
        val delayMs = when {
            explicitDelay >= 0L -> explicitDelay.coerceAtMost(2000L)
            fromQsTile -> HyperPortalPreferences.getScreenRecTileDelayMs(this)
            else -> HyperPortalPreferences.getScreenRecShortcutDelayMs(this)
        }
        ScreenRecognitionLauncher.scheduleCapture(applicationContext, delayMs)
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
}
