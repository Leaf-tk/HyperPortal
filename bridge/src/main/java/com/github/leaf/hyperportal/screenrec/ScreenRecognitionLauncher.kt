// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.UUID

/** Schedules the one-shot broadcast asking system_server to capture the screen. */
object ScreenRecognitionLauncher {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun scheduleCapture(context: Context, delayMs: Long) {
        val appCtx = context.applicationContext
        val token = UUID.randomUUID().toString()
        mainHandler.postDelayed({
            ScreenCaptureSessionStore.registerPending(
                token,
                ScreenRecognitionContract.CAPTURE_TIMEOUT_MS,
            ) {
                Toast.makeText(
                    appCtx,
                    "全屏截屏未响应，请确认 LSPosed 已激活并勾选「系统框架」作用域",
                    Toast.LENGTH_LONG,
                ).show()
            }
            val intent = Intent(ScreenRecognitionContract.ACTION_CAPTURE_SCREEN_FOR_RECOGNITION)
                .putExtra(ScreenRecognitionContract.EXTRA_SESSION_TOKEN, token)
            appCtx.sendBroadcast(intent)
        }, delayMs.coerceAtLeast(0L))
    }
}
