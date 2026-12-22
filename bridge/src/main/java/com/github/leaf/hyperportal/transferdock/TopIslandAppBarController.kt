// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.transferdock

import android.content.ClipData
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import com.github.leaf.hyperportal.util.PortalLog as Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.view.Gravity
import android.graphics.Color
import com.github.leaf.hyperportal.data.HyperPortalPreferences
import com.github.leaf.hyperportal.view.ColorOSDockBar
import java.util.WeakHashMap

/** Transient content in the existing native focus host; never creates another window. */
internal class TopIslandAppBarController(
    private val main: Handler,
    private val canShow: () -> Boolean,
    private val changed: () -> Unit,
    private val onDrop: (ColorOSDockBar.DockItem, ClipData, Float, Float) -> Boolean,
    private val canSave: () -> Boolean,
    private val onSave: (ClipData) -> Boolean,
) {
    private val session = IslandAppBarSession()
    private data class Panel(val bar: ColorOSDockBar, val interactive: Boolean)
    private val panels = WeakHashMap<ViewGroup, Panel>()
    private var items = emptyList<ColorOSDockBar.DockItem>()
    private var edgeMargin = 86
    private var hoverDuration = HyperPortalPreferences.DEFAULT_ISLAND_HOVER_DURATION.toLong()
    private var x = -1f
    private var y = -1f
    private var hoverSince = 0L
    private var openingAt = 0L
    private var missingSince = 0L
    private var lastEventAt = 0L
    private var expansionFailureLogged = false
    private var nativeWindow: View? = null
    val active get() = session.active
    val showing get() = session.showing
    private val endFeedback = Runnable { finish("drop feedback complete") }

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            if (!canShow()) {
                finish("screen or orientation unavailable")
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastEventAt > 60_000L) {
                finish("drag timeout")
                return
            }
            val panel = realPanel()
            if (panel != null) {
                if (session.phase != IslandAppBarSession.Phase.EXPANDED) {
                    session.expanded()
                    expansionFailureLogged = false
                    Log.i(TAG, "native expanded viewport ready; targets=${items.size}")
                }
                missingSince = 0L
                panel.onDragLocation(x, y)
            } else {
                panels.values.forEach { it.bar.onDragExited() }
                when (session.phase) {
                    IslandAppBarSession.Phase.HINT -> {
                        if (TransferDockNativeIsland.hit(x, y)) {
                            if (hoverSince == 0L) hoverSince = now
                            if (now - hoverSince >= hoverDuration) {
                                session.requestExpansion()
                                openingAt = now
                                Log.i(TAG, "request native expansion during content drag")
                                if (!TransferDockNativeIsland.requestOpen()) {
                                    session.expansionFailed()
                                    hoverSince = now
                                    if (!expansionFailureLogged) {
                                        expansionFailureLogged = true
                                        Log.w(TAG, "native expansion entry unavailable")
                                    }
                                }
                            }
                        } else {
                            hoverSince = 0L
                            expansionFailureLogged = false
                        }
                    }
                    IslandAppBarSession.Phase.EXPANDING -> if (now - openingAt > 1800L) {
                        session.expansionFailed()
                        hoverSince = now
                        if (!expansionFailureLogged) {
                            expansionFailureLogged = true
                            Log.w(TAG, "native expansion did not yield an interactive viewport")
                        }
                    }
                    IslandAppBarSession.Phase.EXPANDED -> {
                        if (missingSince == 0L) missingSince = now
                        if (now - missingSince > 600L) {
                            finish("native panel hidden or detached")
                            return
                        }
                    }
                    else -> Unit
                }
            }
            main.postDelayed(this, 16L)
        }
    }

    fun prepare() {
        if (showing) finish("new payload")
        session.prepare()
    }

    fun begin(): Boolean {
        if (!session.begin()) return false
        x = -1f
        y = -1f
        hoverSince = 0L
        missingSince = 0L
        expansionFailureLogged = false
        lastEventAt = SystemClock.uptimeMillis()
        changed()
        main.removeCallbacks(tick)
        main.post(tick)
        Log.i(TAG, "top app bar drag started; nativeAvailable=${TransferDockNativeIsland.isAvailable()}")
        return true
    }

    fun location(rawX: Float, rawY: Float, window: View? = null) {
        if (!active || rawX < 0f || rawY < 0f || rawX == 0f && rawY == 0f) return
        x = rawX
        y = rawY
        lastEventAt = SystemClock.uptimeMillis()
        if (window != null) nativeWindow = window
    }

    fun exited() {
        if (!active) return
        x = -1f
        y = -1f
        hoverSince = 0L
        panels.values.forEach { it.bar.onDragExited() }
        // In particular, do not turn EXPANDING into HINT when summary bounds disappear.
    }

    fun setItems(value: List<ColorOSDockBar.DockItem>) {
        items = value.toList()
        if (session.phase == IslandAppBarSession.Phase.CONFIRMING) return
        for ((host, panel) in panels.toList()) bind(host, panel.interactive)
    }

    fun setEdgeMargin(value: Int) {
        edgeMargin = value
        panels.values.forEach { it.bar.setEdgeScrollMarginDp(value) }
    }

    fun setHoverDuration(value: Int) {
        hoverDuration = HyperPortalPreferences.normalizeIslandHoverDuration(value).toLong()
    }

    fun bind(host: ViewGroup, interactive: Boolean) {
        // Saving into the dock can refresh its items before the feedback finishes.
        // Keep that refresh from replacing the very icon that is still animating.
        val bound = panels[host]
        if (session.phase == IslandAppBarSession.Phase.CONFIRMING &&
            bound != null && bound.interactive == interactive && bound.bar.parent === host) return
        panels.remove(host)?.bar?.resetMagnification(false)
        host.removeAllViews()
        val bar = ColorOSDockBar(host.context).apply {
            setIslandCompact(true)
            setEdgeScrollMarginDp(edgeMargin)
            setItems(items)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        panels[host] = Panel(bar, interactive)
        host.addView(bar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (items.isEmpty()) host.addView(TextView(host.context).apply {
            text = "正在准备应用…"
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun realPanel(): ColorOSDockBar? = panels.entries.firstOrNull { (host, panel) ->
        panel.interactive && host.isAttachedToWindow && host.isShown &&
            host.alpha > 0f && host.width > 0 && host.height > 0 &&
            host.getGlobalVisibleRect(Rect()) && TransferDockNativeIsland.isInteractivePanel(host)
    }?.value?.bar

    fun drop(rawX: Float, rawY: Float, clip: ClipData?): Boolean {
        if (!active) return false
        val panel = realPanel()
        if (panel != null) session.expanded()
        val target = panel?.findHitTarget(rawX, rawY)
        val destination = session.claimDrop(
            validTarget = target != null && clip != null,
            saveEnabled = clip != null && canSave(),
            summaryHit = TransferDockNativeIsland.hit(rawX, rawY),
        )
        val accepted = try {
            when (destination) {
                IslandAppBarSession.DropDestination.TRANSFER_DOCK -> clip != null && onSave(clip)
                IslandAppBarSession.DropDestination.APP_TARGET ->
                    target != null && clip != null && onDrop(target, clip, rawX, rawY)
                IslandAppBarSession.DropDestination.NONE -> false
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "top app bar dispatch rejected", e)
            false
        }
        Log.i(TAG, "top app bar drop destination=$destination target=${target?.id} accepted=$accepted")
        main.removeCallbacks(tick)
        if (accepted && destination == IslandAppBarSession.DropDestination.APP_TARGET && target != null) {
            val duration = panel.playIslandDropAnimation(target)
            if (duration > 0 && session.confirmAppDrop()) {
                main.postDelayed(endFeedback, duration)
                return true
            }
        }
        finish("drop")
        return accepted
    }

    fun finish(reason: String, preserveFeedback: Boolean = false) {
        val wasShowing = showing
        session.finish(preserveFeedback)
        if (showing) return
        main.removeCallbacks(tick)
        main.removeCallbacks(endFeedback)
        val window = nativeWindow ?: panels.entries.firstOrNull { it.value.interactive }?.key?.rootView
        panels.values.forEach { it.bar.resetMagnification(false) }
        panels.clear()
        window?.let { TransferDockNativeIsland.collapsePanel(it) }
        nativeWindow = null
        if (wasShowing || reason == "drop") {
            Log.i(TAG, "top app bar finished: $reason")
            changed()
        }
    }

    companion object { private const val TAG = "TopIslandAppBar" }
}
