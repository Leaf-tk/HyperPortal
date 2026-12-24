// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.github.leaf.hyperportal.R

/** Creates a pinned desktop shortcut pointing at [ScreenRecognitionTriggerActivity]. */
object ScreenRecognitionShortcutHelper {
    private const val PINNED_SHORTCUT_ID = "pinned_screen_recognition"

    enum class PinResult {
        REQUESTED,
        UNSUPPORTED,
        FAILED,
    }

    fun requestPinDesktopShortcut(context: Context): PinResult {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)
            ?: return PinResult.UNSUPPORTED
        if (!shortcutManager.isRequestPinShortcutSupported) {
            return PinResult.UNSUPPORTED
        }
        val launchIntent = Intent(context, ScreenRecognitionTriggerActivity::class.java).apply {
            action = ScreenRecognitionContract.ACTION_START_SCREEN_RECOGNITION
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        val shortcutInfo = ShortcutInfo.Builder(context, PINNED_SHORTCUT_ID)
            .setShortLabel(context.getString(R.string.screen_rec_shortcut_short_label))
            .setLongLabel(context.getString(R.string.screen_rec_shortcut_long_label))
            .setIcon(Icon.createWithResource(context, R.drawable.ic_screen_recognition_shortcut))
            .setIntent(launchIntent)
            .build()
        return try {
            if (shortcutManager.pinnedShortcuts.any { it.id == PINNED_SHORTCUT_ID }) {
                try {
                    shortcutManager.updateShortcuts(listOf(shortcutInfo))
                } catch (_: Throwable) {
                }
            }
            if (shortcutManager.requestPinShortcut(shortcutInfo, null)) {
                PinResult.REQUESTED
            } else {
                PinResult.FAILED
            }
        } catch (_: Throwable) {
            PinResult.FAILED
        }
    }
}
