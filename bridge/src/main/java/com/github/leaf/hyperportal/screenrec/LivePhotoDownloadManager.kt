// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import com.github.leaf.hyperportal.util.PortalLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RunnableFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * On-demand priority Live Photo downloader and Motion Photo muxer running inside
 * the HyperPortal process (mirrors Xiaobu 17.8.2's `LivePhotoProcessScheduler`).
 *
 * - Keeps the "实况" badge instant by decoupling detection (in target app, zero
 *   network) from MP4 downloading & muxing (here, prioritized on tap/save).
 * - Never bans CDN hosts on self-cancelled/timed-out sockets — ONLY on HTTP 403/404/410.
 */
object LivePhotoDownloadManager {
    private const val TAG = "HyperPortal/LiveDL"
    private const val ORIGINALS_DIR_NAME = "screenrec_originals"
    private const val MAX_VIDEO_BYTES = 15L * 1024L * 1024L
    private const val MIN_VIDEO_BYTES = 16 * 1024
    private const val MAX_COVER_BYTES = 15L * 1024L * 1024L
    private const val RACE_BUDGET_MS = 6500L
    private const val HOST_COOLDOWN_MS = 30_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val seqGen = AtomicLong(0L)
    private val hostCooldownUntil = ConcurrentHashMap<String, Long>()
    private val sessions = ConcurrentHashMap<String, SessionJobs>()

    private val downloadExecutor = object : ThreadPoolExecutor(
        2,
        2,
        30L,
        TimeUnit.SECONDS,
        PriorityBlockingQueue(),
        daemonFactory("hp-live-dl-"),
    ) {
        override fun <T> newTaskFor(runnable: Runnable, value: T): RunnableFuture<T> {
            return ComparableFutureTask(runnable as? PrioritizedTask, runnable, value)
        }
    }.apply { allowCoreThreadTimeOut(true) }

    private val raceExecutor = Executors.newFixedThreadPool(4, daemonFactory("hp-live-race-"))

    private val NON_VIDEO_EXTENSIONS = arrayOf(
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".avif",
        ".mp3", ".m4a", ".aac", ".ogg", ".wav",
    )

    private class SessionJobs {
        val jobs = ConcurrentHashMap<Int, LiveJob>()
        @Volatile var cancelled = false
    }

    private enum class JobState {
        QUEUED,
        RUNNING,
        DONE,
        FAILED,
    }

    private class LiveJob(
        val token: String,
        val meta: ScreenCaptureSessionStore.LivePhotoMeta,
    ) {
        val lock = Any()
        var state = JobState.QUEUED
        var highPriority = false
        var activeTask: PrioritizedTask? = null
        var future: Future<*>? = null
        var result: ScreenCaptureSessionStore.OriginalImage? = null
        val waiters = ArrayList<(ScreenCaptureSessionStore.OriginalImage?) -> Unit>()
    }

    internal class PrioritizedTask(
        val highPriority: Boolean,
        val seq: Long,
        val runnable: Runnable,
    ) : Runnable, Comparable<PrioritizedTask> {
        @Volatile var cancelled = false

        override fun run() {
            if (!cancelled) {
                runnable.run()
            }
        }

        override fun compareTo(other: PrioritizedTask): Int {
            if (highPriority != other.highPriority) {
                return if (highPriority) -1 else 1
            }
            return seq.compareTo(other.seq)
        }
    }

    internal class ComparableFutureTask<T>(
        private val task: PrioritizedTask?,
        runnable: Runnable,
        result: T,
    ) : FutureTask<T>(runnable, result), Comparable<ComparableFutureTask<*>> {
        override fun compareTo(other: ComparableFutureTask<*>): Int {
            val a = task
            val b = other.task
            if (a != null && b != null) return a.compareTo(b)
            if (a != null) return -1
            if (b != null) return 1
            return 0
        }
    }

    private fun daemonFactory(prefix: String): ThreadFactory {
        val idx = AtomicInteger(1)
        return ThreadFactory { r ->
            Thread(r, "$prefix${idx.getAndIncrement()}").apply { isDaemon = true }
        }
    }

    fun enqueue(
        context: Context,
        token: String,
        meta: ScreenCaptureSessionStore.LivePhotoMeta,
        highPriority: Boolean = false,
    ) {
        if (meta.mp4Urls.isEmpty()) return
        if (meta.status != ScreenCaptureSessionStore.LiveStatus.PENDING) return
        val existingLive = ScreenCaptureSessionStore.getOriginalImage(token, meta.index)
        if (existingLive?.isLivePhoto == true) return

        val appCtx = context.applicationContext
        val session = sessions.computeIfAbsent(token) { SessionJobs() }
        if (session.cancelled) return

        val job = session.jobs.computeIfAbsent(meta.index) { LiveJob(token, meta) }
        synchronized(job.lock) {
            if (job.state == JobState.DONE || job.state == JobState.FAILED || job.state == JobState.RUNNING) {
                return
            }
            if (job.activeTask != null) {
                if (highPriority && !job.highPriority) {
                    job.activeTask?.cancelled = true
                    job.highPriority = true
                    submitJobLocked(appCtx, session, job, highPriority = true)
                }
                return
            }
            job.highPriority = highPriority
            submitJobLocked(appCtx, session, job, highPriority)
        }
    }

    fun awaitOrDownload(
        context: Context,
        token: String,
        index: Int,
        onReady: (ScreenCaptureSessionStore.OriginalImage?) -> Unit,
    ) {
        val existingOrig = ScreenCaptureSessionStore.getOriginalImage(token, index)
        if (existingOrig?.isLivePhoto == true) {
            mainHandler.post { onReady(existingOrig) }
            return
        }
        val meta = ScreenCaptureSessionStore.getLivePhotoMeta(token, index)
        if (meta == null || meta.status == ScreenCaptureSessionStore.LiveStatus.DEMOTED || meta.mp4Urls.isEmpty()) {
            mainHandler.post { onReady(existingOrig) }
            return
        }

        val appCtx = context.applicationContext
        val session = sessions.computeIfAbsent(token) { SessionJobs() }
        if (session.cancelled) {
            mainHandler.post { onReady(existingOrig) }
            return
        }

        val job = session.jobs.computeIfAbsent(index) { LiveJob(token, meta) }
        var immediateResult: Pair<Boolean, ScreenCaptureSessionStore.OriginalImage?>? = null
        synchronized(job.lock) {
            when (job.state) {
                JobState.DONE -> immediateResult = true to job.result
                JobState.FAILED -> immediateResult = true to ScreenCaptureSessionStore.getOriginalImage(token, index)
                JobState.RUNNING -> job.waiters.add(onReady)
                JobState.QUEUED -> {
                    job.waiters.add(onReady)
                    if (!job.highPriority || job.activeTask == null) {
                        job.activeTask?.cancelled = true
                        job.highPriority = true
                        submitJobLocked(appCtx, session, job, highPriority = true)
                    }
                }
            }
        }
        immediateResult?.let { (_, img) ->
            mainHandler.post { onReady(img) }
        }
    }

    fun cancelSession(token: String?) {
        if (token.isNullOrEmpty()) return
        val session = sessions.remove(token) ?: return
        session.cancelled = true
        for (job in session.jobs.values) {
            synchronized(job.lock) {
                job.activeTask?.cancelled = true
                job.future?.cancel(true)
                job.waiters.clear()
            }
        }
        session.jobs.clear()
    }

    private fun submitJobLocked(
        appCtx: Context,
        session: SessionJobs,
        job: LiveJob,
        highPriority: Boolean,
    ) {
        lateinit var task: PrioritizedTask
        task = PrioritizedTask(
            highPriority = highPriority,
            seq = seqGen.incrementAndGet(),
            runnable = Runnable { executeJob(appCtx, session, job, task) },
        )
        job.activeTask = task
        job.future = downloadExecutor.submit(task)
    }

    private fun executeJob(
        appCtx: Context,
        session: SessionJobs,
        job: LiveJob,
        task: PrioritizedTask,
    ) {
        synchronized(job.lock) {
            if (task.cancelled || session.cancelled || job.state != JobState.QUEUED) return
            // Fast exit if local MP4 already arrived from target app while queued.
            val existing = ScreenCaptureSessionStore.getOriginalImage(job.token, job.meta.index)
            if (existing?.isLivePhoto == true) {
                job.state = JobState.DONE
                job.result = existing
                dispatchWaitersLocked(job, existing)
                return
            }
            job.state = JobState.RUNNING
        }

        val startMs = System.currentTimeMillis()
        val result = try {
            downloadAndMux(appCtx, job.token, job.meta, session)
        } catch (t: Throwable) {
            PortalLog.w(TAG, "live job failed idx=${job.meta.index}", t)
            null
        }

        if (session.cancelled) return

        val elapsed = System.currentTimeMillis() - startMs
        synchronized(job.lock) {
            if (result != null) {
                job.state = JobState.DONE
                job.result = result
                ScreenCaptureSessionStore.putOriginalImage(job.token, result)
                PortalLog.i(
                    TAG,
                    "live ready idx=${job.meta.index} ${result.width}x${result.height} " +
                        "bytes=${result.file.length()} took=${elapsed}ms",
                )
                dispatchWaitersLocked(job, result)
            } else {
                job.state = JobState.FAILED
                ScreenCaptureSessionStore.demoteLivePhoto(job.token, job.meta.index)
                val fallback = ScreenCaptureSessionStore.getOriginalImage(job.token, job.meta.index)
                PortalLog.i(TAG, "live demoted idx=${job.meta.index} took=${elapsed}ms")
                dispatchWaitersLocked(job, fallback)
            }
        }
    }

    private fun dispatchWaitersLocked(
        job: LiveJob,
        img: ScreenCaptureSessionStore.OriginalImage?,
    ) {
        if (job.waiters.isEmpty()) return
        val pending = ArrayList(job.waiters)
        job.waiters.clear()
        mainHandler.post {
            for (cb in pending) {
                cb(img)
            }
        }
    }

    private fun downloadAndMux(
        appCtx: Context,
        token: String,
        meta: ScreenCaptureSessionStore.LivePhotoMeta,
        session: SessionJobs,
    ): ScreenCaptureSessionStore.OriginalImage? {
        if (!ScreenCaptureSessionStore.isValidSessionToken(token)) return null
        val filteredUrls = meta.mp4Urls.filter { isCandidateVideoUrl(it) && !isHostCoolingDown(it) }
        if (filteredUrls.isEmpty()) {
            PortalLog.i(TAG, "no valid video urls left idx=${meta.index}")
            return null
        }
        PortalLog.i(
            TAG,
            "dl start idx=${meta.index} urls=${filteredUrls.size} first=${shortUrl(filteredUrls.first())}",
        )
        val mp4Bytes = raceDownloadMp4(filteredUrls.take(3), RACE_BUDGET_MS, session) ?: return null
        if (session.cancelled) return null

        val coverJpeg = resolveCoverJpeg(token, meta.index, meta.coverUrls, mp4Bytes) ?: return null
        if (session.cancelled) return null

        val muxed = try {
            MotionPhotoMuxer.mux(coverJpeg, mp4Bytes, 0L)
        } catch (t: Throwable) {
            PortalLog.w(TAG, "mux failed idx=${meta.index}", t)
            return null
        }

        val sessionDir = File(File(appCtx.cacheDir, ORIGINALS_DIR_NAME), token)
        //noinspection ResultOfMethodCallIgnored
        sessionDir.mkdirs()
        val outFile = File(sessionDir, "MVIMG_${meta.index}.jpg")
        val partFile = File(sessionDir, "MVIMG_${meta.index}.jpg.part")
        //noinspection ResultOfMethodCallIgnored
        partFile.delete()
        try {
            FileOutputStream(partFile).use { out ->
                out.write(muxed)
                out.flush()
            }
        } catch (t: Throwable) {
            partFile.delete()
            return null
        }
        if (!partFile.renameTo(outFile)) {
            outFile.delete()
            if (!partFile.renameTo(outFile)) {
                partFile.delete()
                return null
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outFile.absolutePath, bounds)
        val w = bounds.outWidth.coerceAtLeast(0)
        val h = bounds.outHeight.coerceAtLeast(0)
        return ScreenCaptureSessionStore.OriginalImage(
            index = meta.index,
            file = outFile,
            mimeType = MotionPhotoMuxer.JPEG_MIME,
            isAnimated = false,
            width = w,
            height = h,
            source = "live-dl",
            isLivePhoto = true,
        )
    }

    private fun raceDownloadMp4(
        urls: List<String>,
        budgetMs: Long,
        session: SessionJobs,
    ): ByteArray? {
        if (urls.isEmpty() || budgetMs <= 0L) return null
        val completion = ExecutorCompletionService<ByteArray?>(raceExecutor)
        val futures = ArrayList<Future<ByteArray?>>(urls.size)
        val connRefs = ArrayList<AtomicReference<HttpURLConnection?>>(urls.size)
        val raceDone = AtomicBoolean(false)
        val deadline = System.currentTimeMillis() + budgetMs
        try {
            for (u in urls) {
                val ref = AtomicReference<HttpURLConnection?>(null)
                connRefs.add(ref)
                futures.add(
                    completion.submit(
                        Callable {
                            if (session.cancelled || raceDone.get()) return@Callable null
                            downloadSingleMp4(u, deadline - System.currentTimeMillis(), ref, raceDone, session)
                        },
                    ),
                )
            }
            var remaining = futures.size
            while (remaining > 0 && !session.cancelled) {
                val waitMs = deadline - System.currentTimeMillis()
                if (waitMs <= 0L) break
                val f = try {
                    completion.poll(waitMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } ?: break
                remaining--
                val bytes = try {
                    f.get()
                } catch (_: Throwable) {
                    null
                }
                if (bytes != null) {
                    raceDone.set(true)
                    return bytes
                }
            }
            return null
        } finally {
            raceDone.set(true)
            for (f in futures) {
                f.cancel(true)
            }
            for (ref in connRefs) {
                try {
                    ref.get()?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun downloadSingleMp4(
        urlStr: String,
        remainingMs: Long,
        connRef: AtomicReference<HttpURLConnection?>,
        raceDone: AtomicBoolean,
        session: SessionJobs,
    ): ByteArray? {
        if (remainingMs <= 300L) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).also {
                connRef.set(it)
                it.connectTimeout = remainingMs.coerceIn(800L, 3000L).toInt()
                it.readTimeout = remainingMs.coerceIn(1500L, 6000L).toInt()
                it.useCaches = false
                it.instanceFollowRedirects = true
                it.setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                PortalLog.i(TAG, "dl http code=$code url=${shortUrl(urlStr)}")
                if (code == 403 || code == 404 || code == 410) {
                    markHostRejected(urlStr)
                }
                return null
            }
            val contentLen = conn.contentLengthLong
            if (contentLen > MAX_VIDEO_BYTES) return null
            val bytes = conn.inputStream.use { readBounded(it, MAX_VIDEO_BYTES, true) } ?: return null
            if (bytes.size < MIN_VIDEO_BYTES) return null
            if (!MotionPhotoMuxer.isCompleteMp4(bytes, bytes.size)) {
                PortalLog.i(TAG, "dl incomplete/not-mp4 url=${shortUrl(urlStr)} len=${bytes.size}")
                return null
            }
            bytes
        } catch (t: Throwable) {
            if (!raceDone.get() && !session.cancelled && !Thread.currentThread().isInterrupted) {
                PortalLog.w(TAG, "dl err url=${shortUrl(urlStr)} ${t.javaClass.simpleName}: ${t.message}")
            }
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun resolveCoverJpeg(
        token: String,
        index: Int,
        rawCoverUrls: List<String>,
        mp4Bytes: ByteArray,
    ): ByteArray? {
        val candidates = ArrayList<String>(rawCoverUrls.size * 2)
        for (u in rawCoverUrls) {
            upgradeXhsCoverUrl(u)?.let { if (it !in candidates) candidates.add(it) }
        }
        for (u in rawCoverUrls) {
            if (!isTinyThumbUrl(u) && u !in candidates) candidates.add(u)
        }
        for (u in rawCoverUrls) {
            if (u !in candidates) candidates.add(u)
        }

        var fetched = 0
        for (u in candidates) {
            if (fetched >= 2) break
            fetched++
            val data = downloadCoverBytes(u) ?: continue
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (maxOf(bounds.outWidth, bounds.outHeight) >= 700) {
                MotionPhotoMuxer.coverToJpegBytes(data)?.let { return it }
            }
        }

        val existing = ScreenCaptureSessionStore.getOriginalImage(token, index)
        if (existing != null && !existing.isAnimated && existing.file.isFile &&
            maxOf(existing.width, existing.height) >= 700
        ) {
            try {
                val bytes = existing.file.readBytes()
                MotionPhotoMuxer.coverToJpegBytes(bytes)?.let { return it }
            } catch (_: Throwable) {
            }
        }

        extractFirstFrameJpeg(mp4Bytes)?.let { return it }

        if (existing != null && !existing.isAnimated && existing.file.isFile) {
            try {
                return MotionPhotoMuxer.coverToJpegBytes(existing.file.readBytes())
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun downloadCoverBytes(urlStr: String): ByteArray? {
        if (!(urlStr.startsWith("http://") || urlStr.startsWith("https://"))) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 4000
                useCaches = false
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode !in 200..299) return null
            val len = conn.contentLengthLong
            if (len > MAX_COVER_BYTES) return null
            conn.inputStream.use { readBounded(it, MAX_COVER_BYTES, false) }
        } catch (t: Throwable) {
            PortalLog.w(TAG, "cover dl err url=${shortUrl(urlStr)} ${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun extractFirstFrameJpeg(mp4Bytes: ByteArray): ByteArray? {
        var tmp: File? = null
        var mmr: MediaMetadataRetriever? = null
        var frame: Bitmap? = null
        return try {
            tmp = File.createTempFile("hp_live_frame_", ".mp4")
            FileOutputStream(tmp).use { out ->
                out.write(mp4Bytes)
                out.flush()
            }
            mmr = MediaMetadataRetriever()
            mmr.setDataSource(tmp.absolutePath)
            frame = try {
                mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Throwable) {
                null
            } ?: mmr.frameAtTime
            val bmp = frame ?: return null
            val baos = ByteArrayOutputStream(128 * 1024)
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, MotionPhotoMuxer.JPEG_QUALITY, baos)) {
                return null
            }
            val out = baos.toByteArray()
            if (MotionPhotoMuxer.isJpeg(out)) out else null
        } catch (_: Throwable) {
            null
        } finally {
            try {
                frame?.let { if (!it.isRecycled) it.recycle() }
            } catch (_: Throwable) {
            }
            try {
                mmr?.release()
            } catch (_: Throwable) {
            }
            try {
                tmp?.delete()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Long, checkMp4Head: Boolean): ByteArray? {
        val out = ByteArrayOutputStream(64 * 1024)
        val buf = ByteArray(16 * 1024)
        var total = 0L
        var checked = false
        while (true) {
            if (Thread.currentThread().isInterrupted) return null
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
            if (checkMp4Head && !checked && total >= 16L) {
                checked = true
                val head = out.toByteArray()
                if (!MotionPhotoMuxer.isMp4(head, head.size)) {
                    return null
                }
            }
        }
        return if (total > 0L) out.toByteArray() else null
    }

    private fun isCandidateVideoUrl(raw: String): Boolean {
        if (!(raw.startsWith("http://") || raw.startsWith("https://"))) return false
        val lower = raw.lowercase(Locale.US)
        val q = lower.indexOf('?')
        val path = if (q >= 0) lower.substring(0, q) else lower
        for (ext in NON_VIDEO_EXTENSIONS) {
            if (path.endsWith(ext)) return false
        }
        if (lower.contains("-music.douyinstatic.com") || lower.contains("music.douyin") ||
            lower.contains("/play/music/") || lower.contains("aweme/v1/play/music") ||
            lower.contains("douyinpic.com") || lower.contains("~tplv-") ||
            lower.contains("imageview2") || lower.contains(".image") ||
            lower.contains("sns-webpic") || lower.contains("sns-note-") ||
            lower.contains("sns-avatar") || lower.contains("/avatar/")
        ) {
            return false
        }
        return true
    }

    private fun upgradeXhsCoverUrl(url: String): String? {
        if (!url.contains("xhscdn.com")) return null
        val q = url.indexOf('?')
        val base = if (q >= 0) url.substring(0, q) else url
        if (base.contains("imageView2/")) {
            return base.replace(Regex("imageView2/[^!]+"), "imageView2/2/w/1920/format/jpg/q/92")
        }
        val upgraded = base.replace(Regex("/w/\\d+/h/\\d+"), "/w/1920/h/1920")
        return if (upgraded != base) upgraded else null
    }

    private fun isTinyThumbUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return lower.contains("/w/360") || lower.contains("/h/360") ||
            lower.contains("medium-heic") || lower.contains("sc=thumb")
    }

    private fun extractHost(url: String): String? {
        return try {
            URL(url).host?.lowercase(Locale.US)
        } catch (_: Throwable) {
            null
        }
    }

    private fun isHostCoolingDown(url: String): Boolean {
        val host = extractHost(url) ?: return false
        val until = hostCooldownUntil[host] ?: return false
        return System.currentTimeMillis() < until
    }

    private fun markHostRejected(url: String) {
        val host = extractHost(url) ?: return
        hostCooldownUntil[host] = System.currentTimeMillis() + HOST_COOLDOWN_MS
    }

    private fun shortUrl(url: String): String {
        val q = url.indexOf('?')
        val s = if (q > 0) url.substring(0, q) else url
        return if (s.length > 140) s.substring(0, 140) else s
    }
}
