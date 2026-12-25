// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.Activity
import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.MediaStore
import android.widget.Toast
import com.github.leaf.hyperportal.bigbang.BigBangContract
import com.github.leaf.hyperportal.ocr.AicrOcrClient
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.util.PortalLog
import java.io.File
import java.io.FileInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Self-contained action dispatcher for full-screen recognition.
 * Intentionally never invokes the HyperPortal drag-to-portal shelf or transfer dock.
 */
object ScreenRecActionExecutor {
    private const val TAG = "HyperPortal/ScreenRecAct"

    private val TRANSLATE_PACKAGES = listOf(
        "com.xiaomi.translate",
        "com.youdao.translator",
        "com.deepl.mobiletranslator",
        "com.google.android.apps.translate",
        "com.baidu.translate",
    )

    private const val XIAOAI_PACKAGE = "com.miui.voiceassist"
    private const val XIAOAI_SHARE_ACTIVITY = "com.xiaomi.voiceassistant.ShareReceiverActivity"
    private const val XIAOAI_TRANSLATION_RECEIVER =
        "com.xiaomi.voiceassistant.lookout.translate.TranslationReceiver"
    private const val XIAOAI_ACTION_TRANSLATION =
        "com.xiaomi.voiceassistant.ACTION_TRANSLATION"
    private const val XIAOMI_AI_TRANSLATE_PKG = "com.xiaomi.aiasst.vision"
    private const val XIAOMI_AI_TRANSLATE_SERVICE =
        "com.xiaomi.aiasst.vision.control.translation.AiTranslateService"
    private const val XIAOMI_SCANNER_PKG = "com.xiaomi.scanner"
    private const val XIAOMI_SCREEN_CAPTURE_SERVICE =
        "com.xiaomi.scanner.screenscanner.service.ScreenCaptureService"
    private const val XIAOMI_ACTION_SCREEN_SCANNER = "miui.intent.action.screenscanner"

    private val VISUAL_SEARCH_PACKAGES = listOf(
        "com.xiaomi.scanner",
        "com.google.ar.lens",
        "com.taobao.taobao",
    )

    fun isAskXiaoAiAvailable(context: Context): Boolean {
        val pm = context.packageManager
        val explicit = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            component = ComponentName(XIAOAI_PACKAGE, XIAOAI_SHARE_ACTIVITY)
        }
        if (canResolve(pm, explicit)) return true
        val byPkg = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            setPackage(XIAOAI_PACKAGE)
        }
        return canResolve(pm, byPkg)
    }

    fun askXiaoAiText(context: Context, text: String) {
        val query = text.trim()
        if (query.isEmpty()) return
        val pm = context.packageManager
        val explicit = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, query)
            component = ComponentName(XIAOAI_PACKAGE, XIAOAI_SHARE_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (canResolve(pm, explicit)) {
            safeStart(context, explicit, "无法打开问小爱")
            return
        }
        val byPkg = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, query)
            setPackage(XIAOAI_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (canResolve(pm, byPkg)) {
            safeStart(context, byPkg, "无法打开问小爱")
            return
        }
        toast(context, "未找到问小爱入口")
    }

    fun askXiaoAiImage(context: Context, bitmap: Bitmap) {
        val uri = ScreenRecFileProvider.stagePng(context, bitmap)
        if (!bitmap.isRecycled) bitmap.recycle()
        if (uri == null) {
            toast(context, "准备图片失败")
            return
        }
        dispatchXiaoAiStream(context, uri, "image/png")
    }

    fun askXiaoAiImageFile(context: Context, file: File, mimeType: String) {
        val safeMime = mimeType.ifBlank { "image/png" }
        val uri = ScreenRecFileProvider.stageFile(context, file, safeMime)
        if (uri == null) {
            toast(context, "准备图片失败")
            return
        }
        dispatchXiaoAiStream(context, uri, safeMime)
    }

    private fun dispatchXiaoAiStream(context: Context, uri: Uri, mimeType: String) {
        val pm = context.packageManager
        try {
            context.grantUriPermission(XIAOAI_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
        }
        val explicit = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HyperPortal AskXiaoAi", uri)
            component = ComponentName(XIAOAI_PACKAGE, XIAOAI_SHARE_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (canResolve(pm, explicit)) {
            safeStart(context, explicit, "无法打开问小爱")
            return
        }
        val byPkg = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HyperPortal AskXiaoAi", uri)
            setPackage(XIAOAI_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (canResolve(pm, byPkg)) {
            safeStart(context, byPkg, "无法打开问小爱")
            return
        }
        toast(context, "未找到问小爱入口")
    }

    fun copyText(context: Context, text: String, label: String = "已复制") {
        if (text.isEmpty()) return
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("HyperPortal", text))
        toast(context, label)
    }

    fun openBigBang(
        activity: Activity,
        text: String,
        anchorX: Int,
        anchorY: Int,
        finishCaller: Boolean = false,
    ) {
        if (text.isBlank()) return
        try {
            val intent = BigBangContract.createIntent(activity, text, anchorX, anchorY)
            activity.startActivity(intent)
            if (finishCaller) {
                activity.finish()
            }
        } catch (t: Throwable) {
            PortalLog.w(TAG, "openBigBang failed", t)
            toast(activity, "打开分词失败")
        }
    }

    fun searchText(context: Context, text: String) {
        val query = text.trim()
        if (query.isEmpty()) return
        try {
            val webSearch = Intent(Intent.ACTION_WEB_SEARCH).apply {
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (webSearch.resolveActivity(context.packageManager) != null) {
                context.startActivity(webSearch)
                return
            }
        } catch (_: Throwable) {
        }
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        openUri(context, "https://www.baidu.com/s?wd=$encoded")
    }

    fun shareText(context: Context, text: String) {
        if (text.isEmpty()) return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, "分享文本").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        safeStart(context, chooser, "没有可用的分享应用")
    }

    /**
     * Launches Xiaomi's NEW continuous full-screen translation hosted in `com.miui.voiceassist`
     * by relaying the signature-protected `com.xiaomi.voiceassistant.ACTION_TRANSLATION` broadcast
     * (`type=screen`) through `PortalSystemModule` in `system_server` (which holds
     * `com.xiaomi.voiceassist.TRANSLATION` via `android.uid.system`).
     * Automatically falls back to the legacy `com.xiaomi.scanner` screen-translate path if the
     * receiver is missing or the relay is not yet loaded (e.g. before a reboot).
     */
    fun launchFullScreenTranslate(
        context: Context,
        onFallback: () -> Unit = {},
    ) {
        val appCtx = context.applicationContext
        val probeIntent = Intent(XIAOAI_ACTION_TRANSLATION).apply {
            component = ComponentName(XIAOAI_PACKAGE, XIAOAI_TRANSLATION_RECEIVER)
        }
        val resolved = try {
            appCtx.packageManager.queryBroadcastReceivers(probeIntent, 0).isNotEmpty()
        } catch (_: Throwable) {
            false
        }
        if (!resolved) {
            if (!launchLegacyScannerFullScreenTranslate(appCtx)) {
                onFallback()
            }
            return
        }
        try {
            val relayIntent = Intent(ScreenRecognitionContract.ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE)
                .setPackage("android")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            // Required on Android 14+ so system_server's BroadcastReceiver.getSentFromUid() sees our UID.
            val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
            val resultReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (resultCode == Activity.RESULT_OK) {
                        PortalLog.i(TAG, "XiaoAi full-screen translate dispatched via system_server")
                        return
                    }
                    PortalLog.w(TAG, "XiaoAi full-screen translate relay returned code=$resultCode, falling back")
                    if (!launchLegacyScannerFullScreenTranslate(appCtx)) {
                        onFallback()
                    }
                }
            }
            appCtx.sendOrderedBroadcast(
                relayIntent,
                null,
                options,
                resultReceiver,
                Handler(Looper.getMainLooper()),
                Activity.RESULT_CANCELED,
                null,
                null,
            )
        } catch (t: Throwable) {
            PortalLog.w(TAG, "XiaoAi relay broadcast failed, falling back to scanner", t)
            if (!launchLegacyScannerFullScreenTranslate(appCtx)) {
                onFallback()
            }
        }
    }

    /**
     * Launches Xiaomi's legacy full-screen overlay translation (`com.xiaomi.scanner`),
     * matching `com.xiaomi.aiasst.vision`'s `La6/o1;->p` (new) and `La6/o1;->q` (fallback).
     */
    private fun launchLegacyScannerFullScreenTranslate(context: Context): Boolean {
        val serviceIntent = Intent().apply {
            component = ComponentName(XIAOMI_SCANNER_PKG, XIAOMI_SCREEN_CAPTURE_SERVICE)
            putExtra("is_back_to_popwindow", 2)
        }
        try {
            if (context.startForegroundService(serviceIntent) != null) {
                return true
            }
        } catch (t: Throwable) {
            PortalLog.w(TAG, "ScreenCaptureService failed, falling back to screenscanner activity", t)
        }
        val activityIntent = Intent(XIAOMI_ACTION_SCREEN_SCANNER).apply {
            putExtra("extra_intent_module_index", 2)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (canResolve(context.packageManager, activityIntent)) {
            return try {
                context.startActivity(activityIntent)
                true
            } catch (t: Throwable) {
                PortalLog.w(TAG, "screenscanner activity launch failed", t)
                false
            }
        }
        return false
    }

    fun translateText(
        context: Context,
        text: String,
        anchorX: Int = -1,
        anchorY: Int = -1,
    ) {
        val query = text.trim()
        if (query.isEmpty()) return
        if (tryXiaomiSystemTranslate(context, query, anchorX, anchorY)) {
            return
        }
        val pm = context.packageManager
        for (pkg in TRANSLATE_PACKAGES) {
            val processText = Intent(Intent.ACTION_PROCESS_TEXT).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_PROCESS_TEXT, query)
                putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (canResolve(pm, processText)) {
                safeStart(context, processText, "打开翻译失败")
                return
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, query)
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (canResolve(pm, send)) {
                safeStart(context, send, "打开翻译失败")
                return
            }
        }
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        openUri(context, "https://translate.google.com/?sl=auto&tl=zh-CN&text=$encoded&op=translate")
    }

    /**
     * Dispatches text straight to Xiaomi's exported `AiTranslateService` dictionary-translation
     * floating card (`from=contentextension`, `floatingWindowType=startDictionaryTranslationWindow`).
     * Intentionally uses `startService` (never `startForegroundService`) because `AiTranslateService`
     * does not call `startForeground`.
     */
    private fun tryXiaomiSystemTranslate(
        context: Context,
        text: String,
        anchorX: Int,
        anchorY: Int,
    ): Boolean {
        val intent = Intent(XIAOMI_AI_TRANSLATE_SERVICE).apply {
            component = ComponentName(XIAOMI_AI_TRANSLATE_PKG, XIAOMI_AI_TRANSLATE_SERVICE)
            putExtra("from", "contentextension")
            putExtra("floatingWindowType", "startDictionaryTranslationWindow")
            putExtra("text", text)
            putExtra("sourceLang", "")
            putExtra("destLang", "")
            if (anchorX >= 0 && anchorY >= 0) {
                putExtra("rawX", anchorX)
                putExtra("rawY", anchorY)
            }
        }
        val pm = context.packageManager
        val resolved = try {
            pm.resolveService(intent, 0) != null
        } catch (_: Throwable) {
            false
        }
        if (!resolved) return false
        return try {
            context.startService(intent) != null
        } catch (t: Throwable) {
            PortalLog.w(TAG, "Xiaomi AiTranslateService startService failed, falling back", t)
            false
        }
    }

    fun executeSmartMatch(context: Context, match: SmartActionMatcher.MatchResult) {
        if (!match.copyText.isNullOrEmpty()) {
            copyText(context, match.copyText, "已复制提取码：${match.copyText}")
        }
        val uriStr = match.targetUri
        if (uriStr.isNullOrEmpty()) return
        val uri = Uri.parse(uriStr)
        if (match.type == SmartActionMatcher.TYPE_SCHEDULE) {
            val beginTime = uri.host?.toLongOrNull() ?: System.currentTimeMillis()
            val title = uri.getQueryParameter("title")?.takeIf { it.isNotBlank() } ?: "日程提醒"
            val calIntent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginTime)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, beginTime + 3600_000L)
                putExtra(CalendarContract.Events.TITLE, title)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            safeStart(context, calIntent, "无法打开日历")
            return
        }
        if (match.type == SmartActionMatcher.TYPE_ASK_AI) {
            val prompt = uri.getQueryParameter("prompt")?.trim().orEmpty()
            if (prompt.isNotEmpty()) {
                if (isAskXiaoAiAvailable(context)) {
                    askXiaoAiText(context, prompt)
                } else {
                    val query = prompt
                        .removePrefix("请解答以下题目：\n")
                        .removePrefix("请解答这道题：\n")
                    searchText(context, query)
                }
            }
            return
        }
        val intent = when (match.type) {
            SmartActionMatcher.TYPE_DIAL -> Intent(Intent.ACTION_DIAL, uri)
            SmartActionMatcher.TYPE_MAIL -> Intent(Intent.ACTION_SENDTO, uri)
            SmartActionMatcher.TYPE_INTENT -> try {
                Intent.parseUri(uriStr, Intent.URI_INTENT_SCHEME)
            } catch (_: Throwable) {
                Intent(Intent.ACTION_VIEW, uri)
            }
            else -> Intent(Intent.ACTION_VIEW, uri)
        }
        if (!match.packageName.isNullOrEmpty()) {
            intent.setPackage(match.packageName)
        }
        if (!match.packageName.isNullOrEmpty() && !match.activityName.isNullOrEmpty()) {
            intent.setClassName(match.packageName, match.activityName)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        safeStart(context, intent, "无法打开目标应用")
    }

    fun openQrContent(context: Context, content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        if (isLikelyOpenableUri(trimmed)) {
            val normalized = if (trimmed.contains("://") || trimmed.startsWith("mailto:")
                || trimmed.startsWith("tel:") || trimmed.startsWith("geo:")
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
            openUri(context, normalized)
        } else {
            searchText(context, trimmed)
        }
    }

    fun isLikelyOpenableUri(content: String): Boolean {
        val lower = content.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
            || lower.startsWith("weixin://") || lower.startsWith("alipays://")
            || lower.startsWith("mailto:") || lower.startsWith("tel:")
            || lower.startsWith("geo:") || lower.contains("://")
    }

    fun cropBitmap(source: Bitmap, rect: RectF): Bitmap? {
        if (source.isRecycled) return null
        val left = rect.left.toInt().coerceIn(0, source.width - 1)
        val top = rect.top.toInt().coerceIn(0, source.height - 1)
        val right = rect.right.toInt().coerceIn(left + 1, source.width)
        val bottom = rect.bottom.toInt().coerceIn(top + 1, source.height)
        val w = right - left
        val h = bottom - top
        if (w < 8 || h < 8) return null
        return try {
            Bitmap.createBitmap(source, left, top, w, h)
        } catch (t: Throwable) {
            PortalLog.w(TAG, "cropBitmap failed", t)
            null
        }
    }

    fun saveImageFileToGallery(
        context: Context,
        file: File,
        mimeType: String,
        isAnimated: Boolean,
        isLivePhoto: Boolean = false,
    ) {
        if (!file.isFile || file.length() <= 0L) {
            toast(context, "保存失败：原图文件无效")
            return
        }
        val appCtx = context.applicationContext
        val safeMime = if (isLivePhoto) "image/jpeg" else mimeType.ifBlank { "image/png" }
        val ext = if (isLivePhoto) ".jpg" else ScreenRecFileProvider.extensionForMime(safeMime)
        Thread {
            try {
                val fileName = if (isLivePhoto) {
                    "MVIMG_HyperPortal_${System.currentTimeMillis()}$ext"
                } else {
                    "HyperPortal_${System.currentTimeMillis()}$ext"
                }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, safeMime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/HyperPortal")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = appCtx.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert returned null")
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(file).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                    out.flush()
                } ?: throw IllegalStateException("openOutputStream returned null")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                val msg = when {
                    isLivePhoto -> "已保存实况照片到相册"
                    isAnimated -> "已保存动图到相册"
                    else -> "已保存原图到相册"
                }
                toast(appCtx, msg)
            } catch (t: Throwable) {
                PortalLog.w(TAG, "saveImageFileToGallery failed", t)
                toast(appCtx, "保存失败：${t.message ?: "未知错误"}")
            }
        }.start()
    }

    fun copyImageFile(
        context: Context,
        file: File,
        mimeType: String,
        isAnimated: Boolean,
        isLivePhoto: Boolean = false,
    ) {
        val safeMime = if (isLivePhoto) "image/jpeg" else mimeType.ifBlank { "image/png" }
        val uri = ScreenRecFileProvider.stageFile(
            context, file, safeMime, if (isLivePhoto) "MVIMG" else "orig")
        if (uri == null) {
            toast(context, "复制图片失败")
            return
        }
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "HyperPortal Image", uri))
        val msg = when {
            isLivePhoto -> "已复制实况照片"
            isAnimated -> "已复制动图"
            else -> "已复制原图"
        }
        toast(context, msg)
    }

    fun shareImageFile(
        context: Context,
        file: File,
        mimeType: String,
        isLivePhoto: Boolean = false,
    ) {
        val safeMime = if (isLivePhoto) "image/jpeg" else mimeType.ifBlank { "image/png" }
        val uri = ScreenRecFileProvider.stageFile(
            context, file, safeMime, if (isLivePhoto) "MVIMG" else "orig")
        if (uri == null) {
            toast(context, "生成分享图片失败")
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = safeMime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HyperPortal Image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享图片").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        safeStart(context, chooser, "没有可用的分享应用")
    }

    fun visualSearchImageFile(context: Context, file: File, mimeType: String) {
        val safeMime = mimeType.ifBlank { "image/png" }
        val uri = ScreenRecFileProvider.stageFile(context, file, safeMime)
        if (uri == null) {
            toast(context, "准备识图失败")
            return
        }
        val pm = context.packageManager
        for (pkg in VISUAL_SEARCH_PACKAGES) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = safeMime
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("HyperPortal VisualSearch", uri)
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (canResolve(pm, intent)) {
                try {
                    context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Throwable) {
                }
                safeStart(context, intent, "打开识图应用失败")
                return
            }
        }
        val fallback = Intent(Intent.ACTION_SEND).apply {
            type = safeMime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HyperPortal VisualSearch", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(fallback, "选择识图/搜同款应用").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        safeStart(context, chooser, "未找到可用的识图应用")
    }

    fun saveImageToGallery(context: Context, bitmap: Bitmap) {
        val appCtx = context.applicationContext
        Thread {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "HyperPortal_${System.currentTimeMillis()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/HyperPortal")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = appCtx.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert returned null")
                resolver.openOutputStream(uri)?.use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IllegalStateException("compress failed")
                    }
                    out.flush()
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                toast(appCtx, "已保存到相册")
            } catch (t: Throwable) {
                PortalLog.w(TAG, "saveImageToGallery failed", t)
                toast(appCtx, "保存失败：${t.message ?: "未知错误"}")
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }.start()
    }

    fun copyImage(context: Context, bitmap: Bitmap) {
        val uri = ScreenRecFileProvider.stagePng(context, bitmap)
        if (!bitmap.isRecycled) bitmap.recycle()
        if (uri == null) {
            toast(context, "复制图片失败")
            return
        }
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "HyperPortal Image", uri))
        toast(context, "已复制图片")
    }

    fun shareImage(context: Context, bitmap: Bitmap) {
        val uri = ScreenRecFileProvider.stagePng(context, bitmap)
        if (!bitmap.isRecycled) bitmap.recycle()
        if (uri == null) {
            toast(context, "生成分享图片失败")
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HyperPortal Image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享图片").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        safeStart(context, chooser, "没有可用的分享应用")
    }

    fun visualSearchImage(context: Context, bitmap: Bitmap) {
        val uri = ScreenRecFileProvider.stagePng(context, bitmap)
        if (!bitmap.isRecycled) bitmap.recycle()
        if (uri == null) {
            toast(context, "准备识图失败")
            return
        }
        val pm = context.packageManager
        for (pkg in VISUAL_SEARCH_PACKAGES) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("HyperPortal VisualSearch", uri)
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (canResolve(pm, intent)) {
                try {
                    context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Throwable) {
                }
                safeStart(context, intent, "打开识图应用失败")
                return
            }
        }
        val fallback = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HyperPortal VisualSearch", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(fallback, "选择识图/搜同款应用").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        safeStart(context, chooser, "未找到可用的识图应用")
    }

    fun ocrCropRegion(
        context: Context,
        cropped: Bitmap,
        onResult: (String?, Exception?) -> Unit,
    ) {
        AicrOcrClient.recognize(context, cropped) { text, error ->
            if (!cropped.isRecycled) cropped.recycle()
            onResult(text, error)
        }
    }

    private fun openUri(context: Context, rawUri: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUri)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        safeStart(context, intent, "无法打开链接")
    }

    private fun canResolve(pm: PackageManager, intent: Intent): Boolean =
        try {
            intent.resolveActivity(pm) != null
        } catch (_: Throwable) {
            false
        }

    private fun safeStart(context: Context, intent: Intent, errorMsg: String) {
        try {
            context.startActivity(intent)
        } catch (t: Throwable) {
            PortalLog.w(TAG, "safeStart failed: $intent", t)
            toast(context, errorMsg)
        }
    }

    private fun toast(context: Context, message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }
    }
}
