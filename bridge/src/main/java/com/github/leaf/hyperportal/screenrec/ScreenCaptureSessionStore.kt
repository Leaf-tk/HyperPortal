// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process handoff store holding the one-shot screenshot between
 * [com.github.leaf.hyperportal.PortalFileProvider.call] and
 * [ScreenRecognitionActivity]. Every entry is consumed once and recycled.
 */
object ScreenCaptureSessionStore {
    private const val STALE_MS = 20_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val entries = ConcurrentHashMap<String, Entry>()
    private val pendingTimeouts = ConcurrentHashMap<String, Runnable>()

    private class Entry(val bitmap: Bitmap, val createdAt: Long)

    @JvmStatic
    fun put(token: String, bitmap: Bitmap) {
        cleanupStale()
        val previous = entries.put(token, Entry(bitmap, SystemClock.elapsedRealtime()))
        if (previous != null && previous.bitmap !== bitmap && !previous.bitmap.isRecycled) {
            previous.bitmap.recycle()
        }
    }

    @JvmStatic
    fun take(token: String?): Bitmap? {
        if (token.isNullOrEmpty()) return null
        completePending(token)
        val entry = entries.remove(token) ?: return null
        if (entry.bitmap.isRecycled) return null
        return entry.bitmap
    }

    @JvmStatic
    fun registerPending(token: String, timeoutMs: Long, onTimeout: () -> Unit) {
        val runnable = Runnable {
            pendingTimeouts.remove(token)
            onTimeout()
        }
        val prev = pendingTimeouts.put(token, runnable)
        if (prev != null) {
            mainHandler.removeCallbacks(prev)
        }
        mainHandler.postDelayed(runnable, timeoutMs)
    }

    @JvmStatic
    fun completePending(token: String?) {
        if (token.isNullOrEmpty()) return
        val runnable = pendingTimeouts.remove(token) ?: return
        mainHandler.removeCallbacks(runnable)
    }

    private fun cleanupStale() {
        val now = SystemClock.elapsedRealtime()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (now - entry.createdAt > STALE_MS || entry.bitmap.isRecycled) {
                entries.remove(key, entry)
                if (!entry.bitmap.isRecycled) {
                    entry.bitmap.recycle()
                }
            }
        }
    }
}
