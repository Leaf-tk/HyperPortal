// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.transferdock

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.github.leaf.hyperportal.util.BoundedBitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Miuix action sheets for the transfer dock.
 *
 * The transfer dock panel itself is a classic View hierarchy hosted in an
 * overlay window.  Its action menus, however, should follow HyperOS: this
 * host puts a full-screen transparent platform window on top and renders a
 * real [OverlayDialog] inside a Miuix [Scaffold].  A Compose owner is attached
 * manually because the host is not an Activity.
 */
class TransferDockDialogHost(private val context: Context) {

    private var dialog: Dialog? = null

    fun showItemOptions(
        item: TransferDockItem,
        onEdit: Runnable?,
        onCopy: Runnable,
        onShare: Runnable,
        onDelete: Runnable,
    ) {
        val isImage = item.type == TransferDockItem.TYPE_IMAGE
        val title = if (isImage) null else item.title.ifBlank { "中转站" }
        val summary = if (isImage) null else item.detail.takeIf { it.isNotBlank() }
        val actions = buildList {
            if (onEdit != null) {
                add(DialogAction("编辑", MiuixIcons.Symbol.Edit) { onEdit.run() })
            }
            add(DialogAction("复制", MiuixIcons.Symbol.Copy) { onCopy.run() })
            add(DialogAction("分享", MiuixIcons.Symbol.Share) { onShare.run() })
            add(DialogAction("删除", MiuixIcons.Symbol.Delete) { onDelete.run() })
        }
        show(
            title = title,
            summary = summary,
            previewItem = if (isImage) item else null,
            actions = actions,
        )
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun show(
        title: String?,
        summary: String?,
        previewItem: TransferDockItem?,
        actions: List<DialogAction>,
    ) {
        dismiss()

        val composeOwner = DialogComposeOwner()
        composeOwner.start()

        val hostDialog = Dialog(
            context,
            android.R.style.Theme_DeviceDefault_Dialog_NoActionBar,
        )
        hostDialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        hostDialog.setCanceledOnTouchOutside(true)

        var lightboxDismissCallback: (() -> Boolean)? = null
        hostDialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                lightboxDismissCallback?.invoke() == true
            } else {
                false
            }
        }

        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(composeOwner)
            setViewTreeSavedStateRegistryOwner(composeOwner)
            setViewTreeViewModelStoreOwner(composeOwner)
            setContent {
                val controller = remember { ThemeController(ColorSchemeMode.System) }
                MiuixTheme(controller = controller) {
                    TransferDockActionDialog(
                        title = title,
                        summary = summary,
                        previewItem = previewItem,
                        actions = actions,
                        registerLightboxBackHandler = { lightboxDismissCallback = it },
                        onDismissFinished = { hostDialog.dismiss() },
                    )
                }
            }
        }
        hostDialog.setContentView(
            composeView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        hostDialog.setOnDismissListener {
            composeOwner.destroy()
            if (dialog === hostDialog) {
                dialog = null
            }
        }

        hostDialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            )
            window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            window.setGravity(Gravity.FILL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val attributes = window.attributes
                attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                window.attributes = attributes
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
            }
            window.setType(resolveWindowType())
        }

        dialog = hostDialog
        try {
            hostDialog.show()
            hostDialog.window?.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        } catch (t: Throwable) {
            runCatching { hostDialog.dismiss() }
            composeOwner.destroy()
            dialog = null
            throw t
        }
    }

    private fun resolveWindowType(): Int {
        if ("com.android.systemui" == context.packageName) {
            return 2024 // TYPE_NAVIGATION_BAR_PANEL
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

}

private data class DialogAction(
    val title: String,
    val icon: VariableSymbol,
    val onClick: () -> Unit,
)

@Composable
private fun TransferDockActionDialog(
    title: String?,
    summary: String?,
    previewItem: TransferDockItem?,
    actions: List<DialogAction>,
    registerLightboxBackHandler: ((() -> Boolean)?) -> Unit,
    onDismissFinished: () -> Unit,
) {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(true) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var previewBitmap by remember(previewItem?.id) { mutableStateOf<ImageBitmap?>(null) }
    var showLightbox by remember { mutableStateOf(false) }

    LaunchedEffect(previewItem?.id) {
        if (previewItem == null) {
            previewBitmap = null
            return@LaunchedEffect
        }
        val loaded: Bitmap? = withContext(Dispatchers.IO) {
            val maxEdge = 2048
            val maxPixels = 2048L * 2048L
            previewItem.filePath?.let { BoundedBitmapDecoder.decodeFile(it, maxEdge, maxPixels) }
                ?: previewItem.thumbnailPath?.let { BoundedBitmapDecoder.decodeFile(it, maxEdge, maxPixels) }
                ?: runCatching {
                    val uri = dockItemUri(previewItem)
                        ?: previewItem.uriString?.let(Uri::parse)
                        ?: return@runCatching null
                    BoundedBitmapDecoder.decode(context, uri, maxEdge, maxPixels)
                }.getOrNull()
        }
        previewBitmap = loaded?.asImageBitmap()
    }

    DisposableEffect(Unit) {
        registerLightboxBackHandler {
            if (showLightbox) {
                showLightbox = false
                true
            } else {
                false
            }
        }
        onDispose { registerLightboxBackHandler(null) }
    }

    // Miuix dialogs install a predictive-back handler.  The dialog host is a
    // plain overlay window (not an Activity), so there is no AndroidView
    // dispatcher owner to inherit; provide one for this composition.
    val navigationOwner = remember {
        object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
    }
    DisposableEffect(navigationOwner) {
        onDispose { navigationOwner.navigationEventDispatcher.dispose() }
    }

    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides navigationOwner) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(containerColor = Color.Transparent) {
                OverlayDialog(
                    show = visible,
                    title = title,
                    summary = summary,
                    onDismissRequest = { if (!showLightbox) visible = false },
                    onDismissFinished = {
                        val action = pendingAction
                        pendingAction = null
                        action?.invoke()
                        onDismissFinished()
                    },
                    // The dialog is hosted in a full-screen system overlay.  There is
                    // no activity window providing navigation-bar insets here, so use
                    // the same visual bottom gap as the KernelSU reference explicitly.
                    outsideMargin = DpSize(12.dp, 38.dp),
                    insideMargin = DpSize(0.dp, 24.dp),
                    defaultWindowInsetsPadding = false,
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        if (previewItem != null) {
                            ImagePreviewCard(
                                bitmap = previewBitmap,
                                onClick = { if (previewBitmap != null) showLightbox = true },
                            )
                        }
                        actions.forEach { action ->
                            ArrowPreference(
                                title = action.title,
                                onClick = {
                                    pendingAction = action.onClick
                                    visible = false
                                },
                                startAction = {
                                    Icon(
                                        painter = rememberSymbolPainter(action.icon),
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .padding(end = 16.dp)
                                            .size(24.dp),
                                    )
                                },
                                insideMargin = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                            )
                        }
                        TextButton(
                            text = "取消",
                            onClick = { visible = false },
                            colors = ButtonDefaults.textButtonColors(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 4.dp)
                                .padding(horizontal = 24.dp),
                        )
                    }
                }
            }

            ImageLightboxOverlay(
                visible = showLightbox && previewBitmap != null,
                bitmap = previewBitmap,
                onDismiss = { showLightbox = false },
            )
        }
    }
}

@Composable
private fun ImagePreviewCard(
    bitmap: ImageBitmap?,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(bottom = 14.dp),
    ) {
        val height = if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
            val aspect = bitmap.width.toFloat() / bitmap.height.toFloat()
            (maxWidth / aspect).coerceIn(130.dp, 230.dp)
        } else {
            160.dp
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                .border(0.5.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.25f), shape)
                .clickable(enabled = bitmap != null, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.48f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ZoomOutMap,
                        contentDescription = "查看大图",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ImageLightboxOverlay(
    visible: Boolean,
    bitmap: ImageBitmap?,
    onDismiss: () -> Unit,
) {
    val navState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = navState,
        isBackEnabled = visible,
        onBackCompleted = onDismiss,
    )

    AnimatedVisibility(
        visible = visible && bitmap != null,
        enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.94f, animationSpec = tween(220)),
        exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.94f, animationSpec = tween(180)),
    ) {
        val imageBitmap = bitmap ?: return@AnimatedVisibility
        val scope = rememberCoroutineScope()
        val scale = remember { Animatable(1f) }
        val offsetX = remember { Animatable(0f) }
        val offsetY = remember { Animatable(0f) }
        var containerSize by remember { mutableStateOf(IntSize.Zero) }

        LaunchedEffect(visible) {
            if (!visible) {
                scale.snapTo(1f)
                offsetX.snapTo(0f)
                offsetY.snapTo(0f)
            }
        }

        fun clampOffset(rawX: Float, rawY: Float, curScale: Float): Offset {
            if (curScale <= 1.01f || containerSize == IntSize.Zero) return Offset.Zero
            val maxX = containerSize.width * (curScale - 1f) / 2f
            val maxY = containerSize.height * (curScale - 1f) / 2f
            return Offset(rawX.coerceIn(-maxX, maxX), rawY.coerceIn(-maxY, maxY))
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .onSizeChanged { containerSize = it }
                .pointerInput(imageBitmap) {
                    detectTapGestures(
                        onTap = { onDismiss() },
                        onDoubleTap = { tapOffset ->
                            scope.launch {
                                if (scale.value > 1.25f) {
                                    launch { scale.animateTo(1f, tween(220)) }
                                    launch { offsetX.animateTo(0f, tween(220)) }
                                    launch { offsetY.animateTo(0f, tween(220)) }
                                } else {
                                    val targetScale = 2.5f
                                    val centerX = containerSize.width / 2f
                                    val centerY = containerSize.height / 2f
                                    val target = clampOffset(
                                        (centerX - tapOffset.x) * (targetScale - 1f),
                                        (centerY - tapOffset.y) * (targetScale - 1f),
                                        targetScale,
                                    )
                                    launch { scale.animateTo(targetScale, tween(240)) }
                                    launch { offsetX.animateTo(target.x, tween(240)) }
                                    launch { offsetY.animateTo(target.y, tween(240)) }
                                }
                            }
                        },
                    )
                }
                .pointerInput(imageBitmap) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale.value * zoom).coerceIn(1f, 5f)
                        val clamped = clampOffset(
                            offsetX.value + pan.x,
                            offsetY.value + pan.y,
                            nextScale,
                        )
                        scope.launch {
                            scale.snapTo(nextScale)
                            offsetX.snapTo(clamped.x)
                            offsetY.snapTo(clamped.y)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "图片放大预览",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        translationX = offsetX.value
                        translationY = offsetY.value
                    },
            )

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭预览",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private class DialogComposeOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore = ViewModelStore()

    fun start() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        if (lifecycleRegistry.currentState == Lifecycle.State.DESTROYED) return
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
    }
}
