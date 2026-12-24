// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process handoff store holding the one-shot screenshot, optional
 * Flyme-style View-tree snapshot, and background-resolved original images
 * for a recognition session token.
 */
object ScreenCaptureSessionStore {
    private const val STALE_MS = 20_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val entries = ConcurrentHashMap<String, Entry>()
    private val activeTokens = ConcurrentHashMap<String, Long>()
    private val viewSnapshots = ConcurrentHashMap<String, ViewSnapshot>()
    private val snapshotListeners = ConcurrentHashMap<String, (ViewSnapshot) -> Unit>()
    private val originalImages = ConcurrentHashMap<String, ConcurrentHashMap<Int, OriginalImage>>()
    private val originalImageListeners = ConcurrentHashMap<String, (OriginalImage) -> Unit>()
    private val pendingTimeouts = ConcurrentHashMap<String, Runnable>()

    data class ViewTextLine(
        val text: String,
        val bounds: FRect,
        val paragraphIndex: Int,
    )

    data class ViewSnapshot(
        val sourcePackage: String,
        val textLines: List<ViewTextLine>,
        val imageRects: List<FRect>,
    )

    data class OriginalImage(
        val index: Int,
        val file: File,
        val mimeType: String,
        val isAnimated: Boolean,
        val width: Int,
        val height: Int,
        val source: String,
        val isLivePhoto: Boolean = false,
    )


    private class Entry(val bitmap: Bitmap, val createdAt: Long)

    @JvmStatic
    fun markSessionActive(token: String) {
        cleanupStale()
        activeTokens[token] = SystemClock.elapsedRealtime()
    }

    @JvmStatic
    fun isValidSessionToken(token: String?): Boolean {
        if (token.isNullOrEmpty()) return false
        val created = activeTokens[token] ?: return false
        return SystemClock.elapsedRealtime() - created <= STALE_MS
    }

    @JvmStatic
    fun put(token: String, bitmap: Bitmap) {
        cleanupStale()
        activeTokens[token] = SystemClock.elapsedRealtime()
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
    fun putViewSnapshot(token: String, snapshot: ViewSnapshot) {
        viewSnapshots[token] = snapshot
        val listener = snapshotListeners.remove(token)
        if (listener != null) {
            mainHandler.post { listener(snapshot) }
        }
    }

    fun observeViewSnapshot(token: String?, listener: (ViewSnapshot) -> Unit) {
        if (token.isNullOrEmpty()) return
        val existing = viewSnapshots.remove(token)
        if (existing != null) {
            mainHandler.post { listener(existing) }
            return
        }
        snapshotListeners[token] = listener
    }

    @JvmStatic
    fun putOriginalImage(token: String, image: OriginalImage) {
        if (!isValidSessionToken(token)) return
        val bucket = originalImages.computeIfAbsent(token) { ConcurrentHashMap() }
        bucket[image.index] = image
        val listener = originalImageListeners[token]
        if (listener != null) {
            mainHandler.post { listener(image) }
        }
    }

    fun observeOriginalImages(token: String?, listener: (OriginalImage) -> Unit) {
        if (token.isNullOrEmpty()) return
        originalImageListeners[token] = listener
        val existing = originalImages[token]?.values?.toList()
        if (!existing.isNullOrEmpty()) {
            mainHandler.post {
                for (img in existing) {
                    listener(img)
                }
            }
        }
    }

    fun clearObserver(token: String?) {
        if (token.isNullOrEmpty()) return
        snapshotListeners.remove(token)
        originalImageListeners.remove(token)
        viewSnapshots.remove(token)
        originalImages.remove(token)
        activeTokens.remove(token)
        // Do NOT delete staged original files synchronously here: an async save-to-gallery
        // worker may still be reading them; PortalFileProvider prunes dirs older than 5 min.
    }

    @JvmStatic
    fun registerPending(token: String, timeoutMs: Long, onTimeout: () -> Unit) {
        markSessionActive(token)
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
        val tokIt = activeTokens.entries.iterator()
        while (tokIt.hasNext()) {
            val (key, ts) = tokIt.next()
            if (now - ts > STALE_MS) {
                activeTokens.remove(key, ts)
                viewSnapshots.remove(key)
                snapshotListeners.remove(key)
                originalImages.remove(key)
                originalImageListeners.remove(key)
            }
        }
    }
}
