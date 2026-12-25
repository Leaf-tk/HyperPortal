// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.util.PortalLog
import com.xiaomi.algorithm.JniAiImageDetect
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Array as JArray
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

/**
 * Zero-APK-bloat wrapper around Super XiaoAi's on-device {@code CVLM-DLA.mnn} visual scene
 * detector. Extracts only the model into app-private storage (cached by APK stamp) and loads
 * the three native libraries directly from the installed {@code com.miui.voiceassist} APK.
 */
object CvlmSceneDetector {
    private const val TAG = "HyperPortal/CvlmDetect"
    private const val VOICE_ASSIST_PKG = "com.miui.voiceassist"
    private const val MODEL_ASSET_PATH = "assets/model/CVLM-DLA.mnn"
    private const val MODEL_CACHE_DIR = "cvlm"
    private const val MODEL_FILE_NAME = "CVLM-DLA.mnn"
    private const val MODEL_META_NAME = "CVLM-DLA.meta"
    private const val MAX_INPUT_EDGE = 1280
    private const val MIN_BOX_CONFIDENCE = 0.3f
    private const val MIN_SCENE_CONFIDENCE = 0.6f

    private val LIB_ORDER = arrayOf(
        "libMNN.so",
        "libCVLM-DLA.so",
        "libaiimagedetect.so",
    )

    private val MAIN by lazy { Handler(Looper.getMainLooper()) }
    private val EXECUTOR by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "HyperPortal-CvlmDetect").apply { isDaemon = true }
        }
    }
    private val NATIVE_LOCK = Any()

    @Volatile
    private var loaderMode: LoaderMode = LoaderMode.UNINITIALIZED

    @Volatile
    private var lastLoadError: String? = null

    @Volatile
    private var reflectProcessMethod: Method? = null

    @Volatile
    private var reflectResultMethod: Method? = null

    private enum class LoaderMode {
        UNINITIALIZED,
        DIRECT_APK,
        PKG_CONTEXT,
        FAILED,
    }

    enum class VisualScene(val cls: Int) {
        IMAGE(0),
        ANIMAL(1),
        PLANT(2),
        PERSON(3),
        VEHICLE(4),
        ID(6),
        BC(7),
        PT(8),
        DL(9),
        SCHEDULER(10),
        RECEIPT(11),
        QUESTION(12),
        TRANSLATE(13);

        companion object {
            fun fromClass(cls: Int): VisualScene = when (cls) {
                1 -> ANIMAL
                2 -> PLANT
                3 -> PERSON
                4 -> VEHICLE
                6 -> ID
                7 -> BC
                8 -> PT
                9 -> DL
                10 -> SCHEDULER
                11 -> RECEIPT
                12 -> QUESTION
                13 -> TRANSLATE
                else -> IMAGE
            }
        }
    }

    data class VisualDetection(
        val scene: VisualScene,
        val cls: Int,
        val prob: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    class Request internal constructor() {
        internal val cancelled = AtomicBoolean(false)
        fun cancel() {
            cancelled.set(true)
        }
    }

    fun detect(
        context: Context,
        bitmap: Bitmap,
        callback: (List<VisualDetection>) -> Unit,
    ): Request {
        val request = Request()
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            MAIN.post { if (!request.cancelled.get()) callback(emptyList()) }
            return request
        }
        val appCtx = context.applicationContext
        EXECUTOR.execute {
            if (request.cancelled.get()) return@execute
            val result = runCatching { detectBlocking(appCtx, bitmap) }
                .onFailure { t -> PortalLog.w(TAG, "detect failed", t) }
                .getOrDefault(emptyList())
            if (!request.cancelled.get()) {
                MAIN.post {
                    if (!request.cancelled.get()) {
                        callback(result)
                    }
                }
            }
        }
        return request
    }

    private fun detectBlocking(context: Context, source: Bitmap): List<VisualDetection> {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            return emptyList()
        }
        val startMs = SystemClock.elapsedRealtime()
        val pkgInfo = try {
            context.packageManager.getPackageInfo(VOICE_ASSIST_PKG, 0)
        } catch (t: Throwable) {
            PortalLog.i(TAG, "voiceassist not found: ${t.message}")
            return emptyList()
        }
        val apkPath = pkgInfo.applicationInfo?.sourceDir ?: return emptyList()
        val stamp = "${pkgInfo.lastUpdateTime}:${File(apkPath).length()}"
        val modelFile = ensureModelExtracted(context, apkPath, stamp) ?: return emptyList()
        val mode = ensureLoaderReady(context, apkPath)
        if (mode == LoaderMode.FAILED || mode == LoaderMode.UNINITIALIZED) {
            return emptyList()
        }

        val origW = source.width
        val origH = source.height
        val maxEdge = maxOf(origW, origH)
        val input: Bitmap
        val ownsInput: Boolean
        if (maxEdge > MAX_INPUT_EDGE) {
            val scale = MAX_INPUT_EDGE.toFloat() / maxEdge.toFloat()
            val dstW = (origW * scale).toInt().coerceAtLeast(1)
            val dstH = (origH * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
            input = scaled
            ownsInput = scaled !== source
        } else {
            input = source
            ownsInput = false
        }

        val rawBoxes: List<RawBox>
        val status: Int
        try {
            val inW = input.width
            val inH = input.height
            val rgb = bitmapToRgbBytes(input)
            synchronized(NATIVE_LOCK) {
                if (mode == LoaderMode.DIRECT_APK) {
                    status = JniAiImageDetect.processImageDetect(rgb, inW, inH, modelFile.absolutePath, 0)
                    rawBoxes = if (status != -1) {
                        JniAiImageDetect.getResult()?.map {
                            RawBox(it.minX, it.minY, it.maxX, it.maxY, it.cls, it.prob)
                        } ?: emptyList()
                    } else {
                        emptyList()
                    }
                } else {
                    val proc = reflectProcessMethod ?: return emptyList()
                    val getRes = reflectResultMethod ?: return emptyList()
                    status = (proc.invoke(null, rgb, inW, inH, modelFile.absolutePath, 0) as? Int) ?: -1
                    rawBoxes = if (status != -1) {
                        readReflectedBoxes(getRes.invoke(null))
                    } else {
                        emptyList()
                    }
                }
            }
            val detections = filterAndScaleBoxes(rawBoxes, inW, inH, origW, origH)
            val elapsed = SystemClock.elapsedRealtime() - startMs
            PortalLog.i(
                TAG,
                "loader=${mode.name.lowercase()} status=$status elapsed_ms=$elapsed " +
                    "in=${inW}x${inH} raw_count=${rawBoxes.size} filtered=${summarize(detections)} " +
                    "raw=${summarizeRaw(rawBoxes)}",
            )
            return detections
        } finally {
            if (ownsInput && !input.isRecycled) {
                input.recycle()
            }
        }
    }

    private fun ensureModelExtracted(context: Context, apkPath: String, stamp: String): File? {
        val dir = File(context.filesDir, MODEL_CACHE_DIR)
        val modelFile = File(dir, MODEL_FILE_NAME)
        val metaFile = File(dir, MODEL_META_NAME)
        if (modelFile.isFile && modelFile.length() > 0L && metaFile.isFile) {
            val savedStamp = runCatching { metaFile.readText().trim() }.getOrNull()
            if (savedStamp == stamp) {
                return modelFile
            }
        }
        if (!dir.exists() && !dir.mkdirs()) {
            PortalLog.w(TAG, "cannot create model cache dir: ${dir.absolutePath}")
            return null
        }
        val tmpFile = File(dir, "$MODEL_FILE_NAME.tmp")
        return try {
            val t0 = SystemClock.elapsedRealtime()
            ZipFile(apkPath).use { zip ->
                val entry = zip.getEntry(MODEL_ASSET_PATH)
                    ?: run {
                        PortalLog.w(TAG, "model entry missing: $MODEL_ASSET_PATH")
                        return null
                    }
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
            }
            if (modelFile.exists()) modelFile.delete()
            if (!tmpFile.renameTo(modelFile)) {
                tmpFile.copyTo(modelFile, overwrite = true)
                tmpFile.delete()
            }
            metaFile.writeText(stamp)
            PortalLog.i(
                TAG,
                "extracted model bytes=${modelFile.length()} elapsed_ms=${SystemClock.elapsedRealtime() - t0}",
            )
            modelFile
        } catch (t: Throwable) {
            tmpFile.delete()
            PortalLog.w(TAG, "model extraction failed", t)
            null
        }
    }

    private fun ensureLoaderReady(context: Context, apkPath: String): LoaderMode {
        val current = loaderMode
        if (current != LoaderMode.UNINITIALIZED) {
            return current
        }
        synchronized(NATIVE_LOCK) {
            if (loaderMode != LoaderMode.UNINITIALIZED) {
                return loaderMode
            }
            // Strategy 1: direct dlopen from voiceassist base.apk (zero copy, zero APK bloat).
            try {
                for (lib in LIB_ORDER) {
                    System.load("$apkPath!/lib/arm64-v8a/$lib")
                }
                loaderMode = LoaderMode.DIRECT_APK
                PortalLog.i(TAG, "loader=direct_apk ready")
                return loaderMode
            } catch (t: Throwable) {
                val msg = "${t.javaClass.simpleName}: ${t.message}"
                lastLoadError = msg
                PortalLog.w(TAG, "direct_apk load failed ($msg), trying pkg_context")
            }

            // Strategy 2: createPackageContext with voiceassist's own linker namespace.
            try {
                val pkgCtx = context.createPackageContext(
                    VOICE_ASSIST_PKG,
                    Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY,
                )
                val jniClass = pkgCtx.classLoader.loadClass("com.xiaomi.algorithm.JniAiImageDetect")
                val proc = jniClass.getMethod(
                    "processImageDetect",
                    ByteArray::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                val getRes = jniClass.getMethod("getResult")
                reflectProcessMethod = proc
                reflectResultMethod = getRes
                loaderMode = LoaderMode.PKG_CONTEXT
                PortalLog.i(TAG, "loader=pkg_context ready")
                return loaderMode
            } catch (t: Throwable) {
                lastLoadError = "${t.javaClass.simpleName}: ${t.message}"
                loaderMode = LoaderMode.FAILED
                PortalLog.w(TAG, "pkg_context load failed ($lastLoadError)")
                return loaderMode
            }
        }
    }

    private data class RawBox(
        val minX: Float,
        val minY: Float,
        val maxX: Float,
        val maxY: Float,
        val cls: Int,
        val prob: Float,
    )

    private fun readReflectedBoxes(resultObj: Any?): List<RawBox> {
        if (resultObj == null || !resultObj.javaClass.isArray) return emptyList()
        val len = JArray.getLength(resultObj)
        if (len <= 0) return emptyList()
        val out = ArrayList<RawBox>(len)
        for (i in 0 until len) {
            val item = JArray.get(resultObj, i) ?: continue
            val c = item.javaClass
            val minX = c.getField("minX").getFloat(item)
            val minY = c.getField("minY").getFloat(item)
            val maxX = c.getField("maxX").getFloat(item)
            val maxY = c.getField("maxY").getFloat(item)
            val cls = c.getField("cls").getInt(item)
            val prob = c.getField("prob").getFloat(item)
            out.add(RawBox(minX, minY, maxX, maxY, cls, prob))
        }
        return out
    }

    private fun bitmapToRgbBytes(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val buf = ByteBuffer.allocateDirect(count * 3).order(ByteOrder.nativeOrder())
        for (i in 0 until count) {
            val c = pixels[i]
            buf.put(((c shr 16) and 0xFF).toByte())
            buf.put(((c shr 8) and 0xFF).toByte())
            buf.put((c and 0xFF).toByte())
        }
        val out = ByteArray(buf.capacity())
        buf.rewind()
        buf.get(out)
        return out
    }

    private fun filterAndScaleBoxes(
        rawBoxes: List<RawBox>,
        inW: Int,
        inH: Int,
        origW: Int,
        origH: Int,
    ): List<VisualDetection> {
        if (rawBoxes.isEmpty()) return emptyList()
        val normalized = rawBoxes.all {
            it.maxX <= 1.05f && it.maxY <= 1.05f && it.minX >= -0.05f && it.minY >= -0.05f
        }
        val sx = if (normalized) origW.toFloat() else origW.toFloat() / inW.coerceAtLeast(1)
        val sy = if (normalized) origH.toFloat() else origH.toFloat() / inH.coerceAtLeast(1)
        val out = ArrayList<VisualDetection>(rawBoxes.size)
        for (box in rawBoxes) {
            if (box.prob < MIN_BOX_CONFIDENCE) continue
            val scene = if (box.prob >= MIN_SCENE_CONFIDENCE) {
                VisualScene.fromClass(box.cls)
            } else {
                VisualScene.IMAGE
            }
            out.add(
                VisualDetection(
                    scene = scene,
                    cls = box.cls,
                    prob = box.prob,
                    left = box.minX * sx,
                    top = box.minY * sy,
                    right = box.maxX * sx,
                    bottom = box.maxY * sy,
                ),
            )
        }
        return out
    }

    private fun summarize(list: List<VisualDetection>): String {
        if (list.isEmpty()) return "[]"
        return list.joinToString(prefix = "[", postfix = "]") {
            "${it.scene.name}:${"%.2f".format(it.prob)}(${it.left.toInt()},${it.top.toInt()},${it.right.toInt()},${it.bottom.toInt()})"
        }
    }

    private fun summarizeRaw(list: List<RawBox>): String {
        if (list.isEmpty()) return "[]"
        return list.take(8).joinToString(prefix = "[", postfix = "]") {
            "cls=${it.cls}:${"%.2f".format(it.prob)}(${"%.2f".format(it.minX)},${"%.2f".format(it.minY)},${"%.2f".format(it.maxX)},${"%.2f".format(it.maxY)})"
        }
    }

    /**
     * Pure-JVM conversion from CVLM visual detections to ScreenRec bottom AI popup actions.
     * Promotes only high-confidence ({@code prob >= 0.6f}) actionable scenes.
     */
    fun toSmartSuggestions(detections: List<VisualDetection>): List<SmartActionMatcher.MatchResult> {
        if (detections.isEmpty()) return emptyList()
        val bestByScene = LinkedHashMap<VisualScene, VisualDetection>()
        for (det in detections) {
            if (det.prob < MIN_SCENE_CONFIDENCE) continue
            val scene = det.scene
            when (scene) {
                VisualScene.QUESTION,
                VisualScene.TRANSLATE,
                VisualScene.SCHEDULER,
                VisualScene.RECEIPT,
                VisualScene.ANIMAL,
                VisualScene.PLANT,
                VisualScene.VEHICLE,
                -> {
                    val prev = bestByScene[scene]
                    if (prev == null || det.prob > prev.prob) {
                        bestByScene[scene] = det
                    }
                }
                else -> Unit
            }
        }
        val order = listOf(
            VisualScene.QUESTION,
            VisualScene.TRANSLATE,
            VisualScene.SCHEDULER,
            VisualScene.RECEIPT,
            VisualScene.ANIMAL,
            VisualScene.PLANT,
            VisualScene.VEHICLE,
        )
        val out = ArrayList<SmartActionMatcher.MatchResult>()
        for (scene in order) {
            if (!bestByScene.containsKey(scene)) continue
            val match = when (scene) {
                VisualScene.QUESTION -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_question",
                    "解答题目",
                    null,
                    null,
                    "screenrec://visual/question",
                    null,
                    "question",
                )
                VisualScene.TRANSLATE -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_translate",
                    "翻译图片",
                    null,
                    null,
                    "screenrec://visual/translate",
                    null,
                    "visual_translate",
                )
                VisualScene.SCHEDULER -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_scheduler",
                    "提取日程",
                    null,
                    null,
                    "screenrec://visual/scheduler",
                    null,
                    "schedule",
                )
                VisualScene.RECEIPT -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_receipt",
                    "识别票据",
                    null,
                    null,
                    "screenrec://visual/receipt",
                    null,
                    "visual_receipt",
                )
                VisualScene.ANIMAL -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_animal",
                    "识物 · 动物",
                    null,
                    null,
                    "screenrec://visual/search",
                    null,
                    "visual_search",
                )
                VisualScene.PLANT -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_plant",
                    "识物 · 植物",
                    null,
                    null,
                    "screenrec://visual/search",
                    null,
                    "visual_search",
                )
                VisualScene.VEHICLE -> SmartActionMatcher.MatchResult(
                    SmartActionMatcher.TYPE_ASK_AI,
                    "cvlm_vehicle",
                    "识物 · 车辆",
                    null,
                    null,
                    "screenrec://visual/search",
                    null,
                    "visual_search",
                )
                else -> null
            }
            if (match != null) {
                out.add(match)
            }
        }
        return out
    }
}
