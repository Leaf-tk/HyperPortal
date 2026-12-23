// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.github.leaf.hyperportal.util.PortalLog
import java.util.UUID

/** Schedules the one-shot broadcast asking system_server to capture the screen. */
object ScreenRecognitionLauncher {
    private const val TAG = "HyperPortal/ScreenRec"
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun scheduleCapture(context: Context, delayMs: Long) {
        val appCtx = context.applicationContext
        val token = UUID.randomUUID().toString()
        val safeDelay = delayMs.coerceAtLeast(0L)
        PortalLog.i(TAG, "scheduleCapture delayMs=$safeDelay token=$token")
        mainHandler.postDelayed({
            ScreenCaptureSessionStore.registerPending(
                token,
                ScreenRecognitionContract.CAPTURE_TIMEOUT_MS,
            ) {
                PortalLog.w(TAG, "capture timeout token=$token")
                Toast.makeText(
                    appCtx,
                    "全屏截屏未响应，请确认 LSPosed 已激活并勾选「系统框架」作用域",
                    Toast.LENGTH_LONG,
                ).show()
            }
            val intent = Intent(ScreenRecognitionContract.ACTION_CAPTURE_SCREEN_FOR_RECOGNITION)
                .setPackage("android")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(ScreenRecognitionContract.EXTRA_SESSION_TOKEN, token)
            // Required on Android 14+ so system_server's BroadcastReceiver.getSentFromUid() sees our UID.
            val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
            PortalLog.i(TAG, "sending capture broadcast token=$token")
            appCtx.sendBroadcast(intent, null, options)
        }, safeDelay)
    }
}
