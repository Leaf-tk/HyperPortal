// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RunnableFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class LivePhotoDownloadManagerPriorityTest {

    @Test
    fun comparableFutureTaskAvoidsClassCastAndOrdersHighPriorityFirst() {
        val executor = object : ThreadPoolExecutor(
            1,
            1,
            10L,
            TimeUnit.SECONDS,
            PriorityBlockingQueue(),
        ) {
            override fun <T> newTaskFor(runnable: Runnable, value: T): RunnableFuture<T> {
                return LivePhotoDownloadManager.ComparableFutureTask(
                    runnable as? LivePhotoDownloadManager.PrioritizedTask,
                    runnable,
                    value,
                )
            }
        }

        try {
            val gate = CountDownLatch(1)
            val blockerStarted = CountDownLatch(1)
            val order = Collections.synchronizedList(ArrayList<String>())

            // Occupy the single worker thread so subsequent tasks queue inside PriorityBlockingQueue.
            val f0 = executor.submit(
                LivePhotoDownloadManager.PrioritizedTask(highPriority = false, seq = 0L) {
                    blockerStarted.countDown()
                    gate.await(5, TimeUnit.SECONDS)
                },
            )
            assertTrue(blockerStarted.await(2, TimeUnit.SECONDS))

            val fLow1 = executor.submit(
                LivePhotoDownloadManager.PrioritizedTask(highPriority = false, seq = 1L) {
                    order.add("low-1")
                },
            )
            val fLow2 = executor.submit(
                LivePhotoDownloadManager.PrioritizedTask(highPriority = false, seq = 2L) {
                    order.add("low-2")
                },
            )
            val fHigh1 = executor.submit(
                LivePhotoDownloadManager.PrioritizedTask(highPriority = true, seq = 3L) {
                    order.add("high-1")
                },
            )
            val fHigh2 = executor.submit(
                LivePhotoDownloadManager.PrioritizedTask(highPriority = true, seq = 4L) {
                    order.add("high-2")
                },
            )

            gate.countDown()

            f0.get(5, TimeUnit.SECONDS)
            fLow1.get(5, TimeUnit.SECONDS)
            fLow2.get(5, TimeUnit.SECONDS)
            fHigh1.get(5, TimeUnit.SECONDS)
            fHigh2.get(5, TimeUnit.SECONDS)

            assertEquals(listOf("high-1", "high-2", "low-1", "low-2"), order)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun shouldKeepExistingOriginalProtectsLivePhotoFromStaticOverwrite() {
        val dummyFile = File("dummy.jpg")
        val live = ScreenCaptureSessionStore.OriginalImage(
            index = 0,
            file = dummyFile,
            mimeType = "image/jpeg",
            isAnimated = false,
            width = 1200,
            height = 1600,
            source = "live-dl",
            isLivePhoto = true,
        )
        val staticImg = ScreenCaptureSessionStore.OriginalImage(
            index = 0,
            file = dummyFile,
            mimeType = "image/jpeg",
            isAnimated = false,
            width = 540,
            height = 403,
            source = "remote",
            isLivePhoto = false,
        )

        assertTrue(shouldKeepExistingOriginal(live, staticImg))
        assertFalse(shouldKeepExistingOriginal(staticImg, live))
        assertFalse(shouldKeepExistingOriginal(live, live))
        assertFalse(shouldKeepExistingOriginal(null, staticImg))
    }
}
