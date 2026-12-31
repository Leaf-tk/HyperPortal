// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.data

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.leaf.hyperportal.util.PortalLog

object HyperPortalPreferences {
    const val ACTION_CONFIG_CHANGED = "com.github.leaf.hyperportal.ACTION_CONFIG_CHANGED"
    const val PREFS_NAME = "hyperportal_config"

    const val KEY_MASTER_SWITCH = "master_switch"
    const val DEFAULT_MASTER_SWITCH = true

    const val KEY_LOG_LEVEL = PortalLog.KEY_LOG_LEVEL
    const val DEFAULT_LOG_LEVEL = PortalLog.DEFAULT_LEVEL

    const val KEY_DRAG_GLOW_ENABLED = "drag_glow_enabled"
    const val DEFAULT_DRAG_GLOW_ENABLED = true

    const val KEY_LANDSCAPE_TRIGGER = "landscape_trigger"
    const val DEFAULT_LANDSCAPE_TRIGGER = false

    const val KEY_EDGE_SCROLL_MARGIN = "edge_scroll_margin"
    const val DEFAULT_EDGE_SCROLL_MARGIN = 86
    const val MIN_EDGE_SCROLL_MARGIN = 40
    const val DEFAULT_MAX_EDGE_SCROLL_MARGIN = 140
    const val MAX_EDGE_SCROLL_MARGIN = 450

    const val KEY_EXPAND_EDGE_SCROLL_RANGE = "expand_edge_scroll_range"
    const val DEFAULT_EXPAND_EDGE_SCROLL_RANGE = false

    const val KEY_LONG_PRESS_DURATION = "long_press_duration"
    const val DEFAULT_LONG_PRESS_DURATION = 800
    const val MIN_LONG_PRESS_DURATION = 200
    const val MAX_LONG_PRESS_DURATION = 1500

    const val KEY_TOUCH_SLOP = "touch_slop"
    const val DEFAULT_TOUCH_SLOP = 24
    const val MIN_TOUCH_SLOP = 8
    const val MAX_TOUCH_SLOP = 48

    const val KEY_IMMEDIATE_DRAG_SHADOW = "immediate_drag_shadow"
    const val DEFAULT_IMMEDIATE_DRAG_SHADOW = false

    const val KEY_LONG_PRESS_HAPTIC = "long_press_haptic"
    const val DEFAULT_LONG_PRESS_HAPTIC = false

    /**
     * Drop guard: when a HyperPortal drag is released over the very window it
     * started from, end the drag as "not consumed" instead of letting the app
     * swallow ACTION_DROP (WeChat would otherwise send the message the shadow
     * was made from). Different windows of the same app stay valid targets.
     */
    const val KEY_SAME_WINDOW_GUARD = "same_window_guard"
    const val DEFAULT_SAME_WINDOW_GUARD = true

    const val KEY_COLOROS_CONSUME_ANIM = "coloros_consume_anim"
    const val DEFAULT_COLOROS_CONSUME_ANIM = true

    const val KEY_TRIGGER_THRESHOLD = "trigger_threshold"
    const val DEFAULT_TRIGGER_THRESHOLD = 76
    const val MIN_TRIGGER_THRESHOLD = 50
    const val MAX_TRIGGER_THRESHOLD = 95

    const val KEY_TRIGGER_POSITION = "trigger_position"
    const val POSITION_BOTTOM = "bottom"
    const val POSITION_RIGHT = "right"
    const val POSITION_BOTH = "both"
    const val POSITION_TOP = "top"
    const val DEFAULT_TRIGGER_POSITION = POSITION_BOTTOM
    const val KEY_TRANSFER_DOCK_ISLAND = "transfer_dock_island"

    const val KEY_ISLAND_HOVER_DURATION = "island_hover_duration"
    const val DEFAULT_ISLAND_HOVER_DURATION = 500
    const val MIN_ISLAND_HOVER_DURATION = 100
    const val MAX_ISLAND_HOVER_DURATION = 2000
    const val ISLAND_HOVER_DURATION_STEP = 50

    const val KEY_BLACKLIST = "gesture_blacklist"

    const val KEY_PRELOAD_TEXT_SEGMENTER = "preload_text_segmenter"
    const val DEFAULT_PRELOAD_TEXT_SEGMENTER = true

    const val KEY_TARGET_FREEFORM = "target_freeform"
    const val DEFAULT_TARGET_FREEFORM = false

    const val KEY_TARGET_LIMIT = "target_limit"
    const val DEFAULT_TARGET_LIMIT = 15
    const val MIN_TARGET_LIMIT = 3
    const val MAX_TARGET_LIMIT = 24

    const val KEY_TARGET_PINNED = "target_pinned"
    const val KEY_TARGET_ORDER = "target_order"
    const val KEY_TARGET_HIDDEN = "target_hidden"
    const val KEY_DEDUPLICATE_APP_TARGETS = "deduplicate_app_targets"
    const val DEFAULT_DEDUPLICATE_APP_TARGETS = true
    const val KEY_ENABLE_QR_SCAN = "enable_qr_scan"
    const val DEFAULT_ENABLE_QR_SCAN = true
    const val KEY_ENABLE_SMART_RECOGNIZE = "enable_smart_recognize"
    const val DEFAULT_ENABLE_SMART_RECOGNIZE = true
    const val KEY_TARGET_USAGE_PREFIX = "target_usage_"

    const val KEY_SCREENREC_SHORTCUT_DELAY_MS = "screenrec_shortcut_delay_ms"
    const val DEFAULT_SCREENREC_SHORTCUT_DELAY_MS = 350
    const val KEY_SCREENREC_TILE_DELAY_MS = "screenrec_tile_delay_ms"
    const val DEFAULT_SCREENREC_TILE_DELAY_MS = 450
    const val KEY_SCREENREC_OUTER_BLUR = "screenrec_outer_blur"
    const val DEFAULT_SCREENREC_OUTER_BLUR = true
    const val KEY_SCREENREC_TRIGGER_HAPTIC = "screenrec_trigger_haptic"
    const val DEFAULT_SCREENREC_TRIGGER_HAPTIC = true
    const val KEY_SCREENREC_NAV_LONG_PRESS = "screenrec_nav_long_press"
    const val DEFAULT_SCREENREC_NAV_LONG_PRESS = false
    const val KEY_SCREENREC_NAV_DOUBLE_CLICK = "screenrec_nav_double_click"
    const val DEFAULT_SCREENREC_NAV_DOUBLE_CLICK = false
    const val KEY_SCREENREC_BACK_DOUBLE_TAP = "screenrec_back_double_tap"
    const val DEFAULT_SCREENREC_BACK_DOUBLE_TAP = false
    const val KEY_SCREENREC_BACK_TRIPLE_TAP = "screenrec_back_triple_tap"
    const val DEFAULT_SCREENREC_BACK_TRIPLE_TAP = false
    const val KEY_SCREENREC_OCR_ENABLED = "screenrec_ocr_enabled"
    const val DEFAULT_SCREENREC_OCR_ENABLED = true

    const val KEY_BIGBANG_STYLE = "bigbang_style"
    const val BIGBANG_STYLE_GLASS = "glass"
    const val BIGBANG_STYLE_CLASSIC = "classic"
    const val DEFAULT_BIGBANG_STYLE = BIGBANG_STYLE_GLASS

    private const val KEY_PREFS_VERSION = "prefs_schema_version"
    private const val CURRENT_PREFS_VERSION = 3

    val DEFAULT_PINNED_TARGETS = listOf(
        "builtin:copy",
        "builtin:save",
        "builtin:segment",
        "builtin:share",
        "builtin:search",
        "builtin:smart",
    )

    private fun ensureMigrated(prefs: SharedPreferences) {
        val version = prefs.getInt(KEY_PREFS_VERSION, 1)
        if (version >= CURRENT_PREFS_VERSION) {
            return
        }
        val pinned = prefs.getStringSet(KEY_TARGET_PINNED, null)?.toMutableSet()
        val hidden = prefs.getStringSet(KEY_TARGET_HIDDEN, emptySet())?.toSet() ?: emptySet()
        if (pinned != null) {
            val orderText = prefs.getString(KEY_TARGET_ORDER, null)
            val order = if (orderText != null) {
                orderText.split('\u0001').filter { it.isNotBlank() }.toMutableList()
            } else {
                DEFAULT_PINNED_TARGETS.toMutableList()
            }
            if (version < 2 && !hidden.contains("builtin:share")) {
                if (!pinned.contains("builtin:share")) {
                    pinned.add("builtin:share")
                }
                if (!order.contains("builtin:share")) {
                    val searchIdx = order.indexOf("builtin:search")
                    if (searchIdx >= 0) {
                        order.add(searchIdx, "builtin:share")
                    } else {
                        order.add("builtin:share")
                    }
                }
            }
            if (version < 3 && !hidden.contains("builtin:smart")) {
                if (!pinned.contains("builtin:smart")) {
                    pinned.add("builtin:smart")
                }
                if (!order.contains("builtin:smart")) {
                    order.add("builtin:smart")
                }
            }
            prefs.edit {
                putStringSet(KEY_TARGET_PINNED, pinned)
                putString(KEY_TARGET_ORDER, order.joinToString("\u0001"))
                putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION)
            }
        } else {
            prefs.edit { putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION) }
        }
    }

    data class Config(
        val masterSwitch: Boolean,
        val logLevel: Int,
        val dragGlowEnabled: Boolean,
        val landscapeTrigger: Boolean,
        val edgeScrollMargin: Int,
        val longPressDuration: Int,
        val touchSlop: Int,
        val immediateDragShadow: Boolean,
        val longPressHaptic: Boolean,
        val sameWindowGuard: Boolean,
        val colorosConsumeAnim: Boolean,
        val triggerThreshold: Int,
        val triggerPosition: String,
        val islandHoverDuration: Int,
        val transferDockIsland: Boolean,
        val blacklist: Set<String>,
        val preloadTextSegmenter: Boolean,
        val targetFreeform: Boolean,
        val targetLimit: Int,
        val pinnedTargetKeys: Set<String>,
        val pinnedTargetOrder: List<String>,
        val hiddenTargetKeys: Set<String>,
        val deduplicateAppTargets: Boolean,
        val enableQrScan: Boolean,
        val enableSmartRecognize: Boolean,
        val targetUsage: Map<String, Int>,
        val screenRecNavLongPress: Boolean = DEFAULT_SCREENREC_NAV_LONG_PRESS,
        val screenRecNavDoubleClick: Boolean = DEFAULT_SCREENREC_NAV_DOUBLE_CLICK,
        val screenRecBackDoubleTap: Boolean = DEFAULT_SCREENREC_BACK_DOUBLE_TAP,
        val screenRecBackTripleTap: Boolean = DEFAULT_SCREENREC_BACK_TRIPLE_TAP,
    )

    fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getConfig(context: Context): Config {
        val prefs = getPrefs(context)
        ensureMigrated(prefs)
        val pinned = prefs.getStringSet(KEY_TARGET_PINNED, DEFAULT_PINNED_TARGETS.toSet())
            ?.toSet() ?: DEFAULT_PINNED_TARGETS.toSet()
        val hidden = prefs.getStringSet(KEY_TARGET_HIDDEN, emptySet())
            ?.toSet() ?: emptySet()
        val orderText = prefs.getString(KEY_TARGET_ORDER, null)
        val order = if (orderText == null) {
            DEFAULT_PINNED_TARGETS
        } else {
            orderText.split('\u0001').filter { it.isNotBlank() }
        }
        val enableQrScan = prefs.getBoolean(KEY_ENABLE_QR_SCAN, DEFAULT_ENABLE_QR_SCAN)
        val enableSmartRecognize = prefs.getBoolean(KEY_ENABLE_SMART_RECOGNIZE, DEFAULT_ENABLE_SMART_RECOGNIZE)
        val usage = buildMap {
            for ((key, value) in prefs.all) {
                if (key.startsWith(KEY_TARGET_USAGE_PREFIX) && value is Int) {
                    put(key.removePrefix(KEY_TARGET_USAGE_PREFIX), value)
                }
            }
        }
        return Config(
            masterSwitch = prefs.getBoolean(KEY_MASTER_SWITCH, DEFAULT_MASTER_SWITCH),
            logLevel = PortalLog.normalizeLevel(prefs.getInt(KEY_LOG_LEVEL, DEFAULT_LOG_LEVEL)),
            dragGlowEnabled = prefs.getBoolean(KEY_DRAG_GLOW_ENABLED, DEFAULT_DRAG_GLOW_ENABLED),
            landscapeTrigger = prefs.getBoolean(KEY_LANDSCAPE_TRIGGER, DEFAULT_LANDSCAPE_TRIGGER),
            edgeScrollMargin = prefs.getInt(KEY_EDGE_SCROLL_MARGIN, DEFAULT_EDGE_SCROLL_MARGIN),
            longPressDuration = prefs.getInt(KEY_LONG_PRESS_DURATION, DEFAULT_LONG_PRESS_DURATION),
            touchSlop = prefs.getInt(KEY_TOUCH_SLOP, DEFAULT_TOUCH_SLOP),
            immediateDragShadow = prefs.getBoolean(
                KEY_IMMEDIATE_DRAG_SHADOW,
                DEFAULT_IMMEDIATE_DRAG_SHADOW,
            ),
            longPressHaptic = prefs.getBoolean(
                KEY_LONG_PRESS_HAPTIC,
                DEFAULT_LONG_PRESS_HAPTIC,
            ),
            sameWindowGuard = prefs.getBoolean(KEY_SAME_WINDOW_GUARD, DEFAULT_SAME_WINDOW_GUARD),
            colorosConsumeAnim = prefs.getBoolean(KEY_COLOROS_CONSUME_ANIM, DEFAULT_COLOROS_CONSUME_ANIM),
            triggerThreshold = prefs.getInt(KEY_TRIGGER_THRESHOLD, DEFAULT_TRIGGER_THRESHOLD),
            triggerPosition = prefs.getString(KEY_TRIGGER_POSITION, DEFAULT_TRIGGER_POSITION) ?: DEFAULT_TRIGGER_POSITION,
            islandHoverDuration = normalizeIslandHoverDuration(
                prefs.getInt(KEY_ISLAND_HOVER_DURATION, DEFAULT_ISLAND_HOVER_DURATION),
            ),
            transferDockIsland = prefs.getBoolean(KEY_TRANSFER_DOCK_ISLAND, false),
            blacklist = prefs.getStringSet(KEY_BLACKLIST, emptySet())?.toSet() ?: emptySet(),
            preloadTextSegmenter = prefs.getBoolean(
                KEY_PRELOAD_TEXT_SEGMENTER,
                DEFAULT_PRELOAD_TEXT_SEGMENTER,
            ),
            targetFreeform = prefs.getBoolean(KEY_TARGET_FREEFORM, DEFAULT_TARGET_FREEFORM),
            targetLimit = prefs.getInt(KEY_TARGET_LIMIT, DEFAULT_TARGET_LIMIT)
                .coerceIn(MIN_TARGET_LIMIT, MAX_TARGET_LIMIT),
            pinnedTargetKeys = pinned,
            pinnedTargetOrder = order,
            hiddenTargetKeys = hidden,
            deduplicateAppTargets = prefs.getBoolean(
                KEY_DEDUPLICATE_APP_TARGETS,
                DEFAULT_DEDUPLICATE_APP_TARGETS,
            ),
            enableQrScan = enableQrScan,
            enableSmartRecognize = enableSmartRecognize,
            targetUsage = usage,
            screenRecNavLongPress = prefs.getBoolean(
                KEY_SCREENREC_NAV_LONG_PRESS,
                DEFAULT_SCREENREC_NAV_LONG_PRESS,
            ),
            screenRecNavDoubleClick = prefs.getBoolean(
                KEY_SCREENREC_NAV_DOUBLE_CLICK,
                DEFAULT_SCREENREC_NAV_DOUBLE_CLICK,
            ),
            screenRecBackDoubleTap = prefs.getBoolean(
                KEY_SCREENREC_BACK_DOUBLE_TAP,
                DEFAULT_SCREENREC_BACK_DOUBLE_TAP,
            ),
            screenRecBackTripleTap = prefs.getBoolean(
                KEY_SCREENREC_BACK_TRIPLE_TAP,
                DEFAULT_SCREENREC_BACK_TRIPLE_TAP,
            ),
        )
    }

    fun setEnableQrScan(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_ENABLE_QR_SCAN, enabled) }
        notifyChanged(context)
    }

    fun setEnableSmartRecognize(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_ENABLE_SMART_RECOGNIZE, enabled) }
        notifyChanged(context)
    }

    fun setMasterSwitch(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_MASTER_SWITCH, enabled) }
        notifyChanged(context)
    }

    fun setLogLevel(context: Context, level: Int) {
        val normalized = PortalLog.normalizeLevel(level)
        getPrefs(context).edit { putInt(KEY_LOG_LEVEL, normalized) }
        PortalLog.setLevel(normalized)
        notifyChanged(context)
    }

    fun setDragGlowEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_DRAG_GLOW_ENABLED, enabled) }
        notifyChanged(context)
    }

    fun setLandscapeTrigger(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_LANDSCAPE_TRIGGER, enabled) }
        notifyChanged(context)
    }

    fun setEdgeScrollMargin(context: Context, marginDp: Int) {
        val clamped = marginDp.coerceIn(MIN_EDGE_SCROLL_MARGIN, MAX_EDGE_SCROLL_MARGIN)
        getPrefs(context).edit { putInt(KEY_EDGE_SCROLL_MARGIN, clamped) }
        notifyChanged(context)
    }

    fun setLongPressDuration(context: Context, duration: Int) {
        val clamped = duration.coerceIn(MIN_LONG_PRESS_DURATION, MAX_LONG_PRESS_DURATION)
        getPrefs(context).edit { putInt(KEY_LONG_PRESS_DURATION, clamped) }
        notifyChanged(context)
    }

    fun setTouchSlop(context: Context, slop: Int) {
        val clamped = slop.coerceIn(MIN_TOUCH_SLOP, MAX_TOUCH_SLOP)
        getPrefs(context).edit { putInt(KEY_TOUCH_SLOP, clamped) }
        notifyChanged(context)
    }

    fun setImmediateDragShadow(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_IMMEDIATE_DRAG_SHADOW, enabled) }
        notifyChanged(context)
    }

    fun setLongPressHaptic(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_LONG_PRESS_HAPTIC, enabled) }
        notifyChanged(context)
    }

    fun setSameWindowGuard(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_SAME_WINDOW_GUARD, enabled) }
        notifyChanged(context)
    }

    fun setColorosConsumeAnim(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_COLOROS_CONSUME_ANIM, enabled) }
        notifyChanged(context)
    }

    fun setTriggerThreshold(context: Context, threshold: Int) {
        val clamped = threshold.coerceIn(MIN_TRIGGER_THRESHOLD, MAX_TRIGGER_THRESHOLD)
        getPrefs(context).edit { putInt(KEY_TRIGGER_THRESHOLD, clamped) }
        notifyChanged(context)
    }

    fun setTriggerPosition(context: Context, position: String) {
        val validPosition = when (position) {
            POSITION_RIGHT, POSITION_BOTH, POSITION_TOP -> position
            else -> POSITION_BOTTOM
        }
        getPrefs(context).edit { putString(KEY_TRIGGER_POSITION, validPosition) }
        notifyChanged(context)
    }

    fun setTransferDockIsland(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_TRANSFER_DOCK_ISLAND, enabled) }
        notifyChanged(context)
    }

    @JvmStatic
    fun normalizeIslandHoverDuration(duration: Int): Int {
        val offset = duration.coerceIn(MIN_ISLAND_HOVER_DURATION, MAX_ISLAND_HOVER_DURATION) -
            MIN_ISLAND_HOVER_DURATION
        return MIN_ISLAND_HOVER_DURATION +
            ((offset + ISLAND_HOVER_DURATION_STEP / 2) / ISLAND_HOVER_DURATION_STEP) * ISLAND_HOVER_DURATION_STEP
    }

    fun setIslandHoverDuration(context: Context, duration: Int) {
        getPrefs(context).edit { putInt(KEY_ISLAND_HOVER_DURATION, normalizeIslandHoverDuration(duration)) }
        notifyChanged(context)
    }

    fun setBlacklist(context: Context, blacklist: Set<String>) {
        getPrefs(context).edit { putStringSet(KEY_BLACKLIST, blacklist) }
        notifyChanged(context)
    }

    fun setPreloadTextSegmenter(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_PRELOAD_TEXT_SEGMENTER, enabled) }
        notifyChanged(context)
    }

    fun setTargetFreeform(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_TARGET_FREEFORM, enabled) }
        notifyChanged(context)
    }

    fun setTargetLimit(context: Context, limit: Int) {
        val clamped = limit.coerceIn(MIN_TARGET_LIMIT, MAX_TARGET_LIMIT)
        getPrefs(context).edit { putInt(KEY_TARGET_LIMIT, clamped) }
        notifyChanged(context)
    }

    fun setTargetPinned(context: Context, key: String, pinned: Boolean) {
        val config = getConfig(context)
        val pinnedKeys = config.pinnedTargetKeys.toMutableSet()
        val order = config.pinnedTargetOrder.toMutableList()
        val hiddenKeys = config.hiddenTargetKeys.toMutableSet()
        if (pinned) {
            pinnedKeys.add(key)
            hiddenKeys.remove(key)
            if (!order.contains(key)) {
                order.add(key)
            }
        } else {
            pinnedKeys.remove(key)
            order.remove(key)
        }
        getPrefs(context).edit {
            putStringSet(KEY_TARGET_PINNED, pinnedKeys)
            putStringSet(KEY_TARGET_HIDDEN, hiddenKeys)
            putString(KEY_TARGET_ORDER, order.joinToString("\u0001"))
        }
        notifyChanged(context)
    }

    fun setTargetVisible(context: Context, key: String, visible: Boolean) {
        val config = getConfig(context)
        val hidden = config.hiddenTargetKeys.toMutableSet()
        val pinned = config.pinnedTargetKeys.toMutableSet()
        val order = config.pinnedTargetOrder.toMutableList()
        if (visible) {
            hidden.remove(key)
        } else {
            hidden.add(key)
            pinned.remove(key)
            order.remove(key)
        }
        getPrefs(context).edit {
            putStringSet(KEY_TARGET_HIDDEN, hidden)
            putStringSet(KEY_TARGET_PINNED, pinned)
            putString(KEY_TARGET_ORDER, order.joinToString("\u0001"))
        }
        notifyChanged(context)
    }

    fun setPackageVisible(context: Context, keys: Collection<String>, visible: Boolean) {
        val config = getConfig(context)
        val hidden = config.hiddenTargetKeys.toMutableSet()
        val pinned = config.pinnedTargetKeys.toMutableSet()
        val order = config.pinnedTargetOrder.toMutableList()
        for (key in keys) {
            if (visible) {
                hidden.remove(key)
            } else {
                hidden.add(key)
                pinned.remove(key)
                order.remove(key)
            }
        }
        getPrefs(context).edit {
            putStringSet(KEY_TARGET_HIDDEN, hidden)
            putStringSet(KEY_TARGET_PINNED, pinned)
            putString(KEY_TARGET_ORDER, order.joinToString("\u0001"))
        }
        notifyChanged(context)
    }

    fun setPinnedTargetOrder(context: Context, order: List<String>) {
        val config = getConfig(context)
        val pinned = config.pinnedTargetKeys
        val filtered = order.filter { pinned.contains(it) }
        getPrefs(context).edit {
            putString(KEY_TARGET_ORDER, filtered.joinToString("\u0001"))
        }
        notifyChanged(context)
    }

    fun setDeduplicateAppTargets(context: Context, enabled: Boolean) {
        getPrefs(context).edit { putBoolean(KEY_DEDUPLICATE_APP_TARGETS, enabled) }
        notifyChanged(context)
    }

    fun getScreenRecShortcutDelayMs(context: Context): Long =
        getPrefs(context)
            .getInt(KEY_SCREENREC_SHORTCUT_DELAY_MS, DEFAULT_SCREENREC_SHORTCUT_DELAY_MS)
            .coerceIn(0, 1000)
            .toLong()

    fun setScreenRecShortcutDelayMs(context: Context, delayMs: Int) {
        getPrefs(context).edit {
            putInt(KEY_SCREENREC_SHORTCUT_DELAY_MS, delayMs.coerceIn(0, 1000))
        }
    }

    fun getScreenRecTileDelayMs(context: Context): Long =
        getPrefs(context)
            .getInt(KEY_SCREENREC_TILE_DELAY_MS, DEFAULT_SCREENREC_TILE_DELAY_MS)
            .coerceIn(100, 1200)
            .toLong()

    fun setScreenRecTileDelayMs(context: Context, delayMs: Int) {
        getPrefs(context).edit {
            putInt(KEY_SCREENREC_TILE_DELAY_MS, delayMs.coerceIn(100, 1200))
        }
    }

    fun getScreenRecOuterBlurEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_OUTER_BLUR, DEFAULT_SCREENREC_OUTER_BLUR)

    fun setScreenRecOuterBlurEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_OUTER_BLUR, enabled)
        }
    }

    fun getScreenRecTriggerHaptic(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_TRIGGER_HAPTIC, DEFAULT_SCREENREC_TRIGGER_HAPTIC)

    fun setScreenRecTriggerHaptic(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_TRIGGER_HAPTIC, enabled)
        }
    }

    fun getScreenRecNavLongPress(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_NAV_LONG_PRESS, DEFAULT_SCREENREC_NAV_LONG_PRESS)

    fun setScreenRecNavLongPress(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_NAV_LONG_PRESS, enabled)
        }
        notifyChanged(context)
    }

    fun getScreenRecNavDoubleClick(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_NAV_DOUBLE_CLICK, DEFAULT_SCREENREC_NAV_DOUBLE_CLICK)

    fun setScreenRecNavDoubleClick(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_NAV_DOUBLE_CLICK, enabled)
        }
        notifyChanged(context)
    }

    fun getScreenRecBackDoubleTap(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_BACK_DOUBLE_TAP, DEFAULT_SCREENREC_BACK_DOUBLE_TAP)

    fun setScreenRecBackDoubleTap(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_BACK_DOUBLE_TAP, enabled)
        }
        notifyChanged(context)
    }

    fun getScreenRecBackTripleTap(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_BACK_TRIPLE_TAP, DEFAULT_SCREENREC_BACK_TRIPLE_TAP)

    fun setScreenRecBackTripleTap(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_BACK_TRIPLE_TAP, enabled)
        }
        notifyChanged(context)
    }

    fun getScreenRecOcrEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SCREENREC_OCR_ENABLED, DEFAULT_SCREENREC_OCR_ENABLED)

    fun setScreenRecOcrEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_SCREENREC_OCR_ENABLED, enabled)
        }
    }

    fun getExpandEdgeScrollRange(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_EXPAND_EDGE_SCROLL_RANGE, DEFAULT_EXPAND_EDGE_SCROLL_RANGE)

    fun setExpandEdgeScrollRange(context: Context, enabled: Boolean) {
        getPrefs(context).edit {
            putBoolean(KEY_EXPAND_EDGE_SCROLL_RANGE, enabled)
        }
    }

    fun toggleBlacklistPackage(context: Context, packageName: String): Boolean {
        val current = getConfig(context).blacklist.toMutableSet()
        val isAdded: Boolean
        if (current.contains(packageName)) {
            current.remove(packageName)
            isAdded = false
        } else {
            current.add(packageName)
            isAdded = true
        }
        setBlacklist(context, current)
        return isAdded
    }

    /**
     * Refreshes SystemUI's cache without waking every AES-enabled app.
     *
     * The home page calls this on every resume. notifyChanged() also sends the
     * global ACTION_CONFIG_CHANGED broadcast so every patched app re-reads the
     * config; using it here produced a broadcast/query storm (and a duplicate
     * target rebuild in SystemUI) on every status refresh.
     */
    fun syncToSystemUi(context: Context) {
        try {
            val intent = buildConfigIntent(context) ?: return
            intent.setPackage("com.android.systemui")
            context.sendBroadcast(intent)
        } catch (_: Throwable) {
        }
    }

    fun getBigBangStyle(context: Context): String {
        val raw = getPrefs(context).getString(KEY_BIGBANG_STYLE, DEFAULT_BIGBANG_STYLE)
        return if (raw == BIGBANG_STYLE_CLASSIC) BIGBANG_STYLE_CLASSIC else BIGBANG_STYLE_GLASS
    }

    fun setBigBangStyle(context: Context, style: String) {
        val normalized = if (style == BIGBANG_STYLE_CLASSIC) BIGBANG_STYLE_CLASSIC else BIGBANG_STYLE_GLASS
        getPrefs(context).edit { putString(KEY_BIGBANG_STYLE, normalized) }
    }

    private fun notifyChanged(context: Context) {
        try {
            val intent = buildConfigIntent(context) ?: return
            context.sendBroadcast(intent)
            try {
                val sysUiIntent = Intent(intent)
                sysUiIntent.setPackage("com.android.systemui")
                context.sendBroadcast(sysUiIntent)
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
        }
    }

    private fun buildConfigIntent(context: Context): Intent? {
        return try {
            val cfg = getConfig(context)
            val intent = Intent(ACTION_CONFIG_CHANGED)
            intent.putExtra(KEY_MASTER_SWITCH, cfg.masterSwitch)
            intent.putExtra(KEY_LOG_LEVEL, cfg.logLevel)
            intent.putExtra(KEY_DRAG_GLOW_ENABLED, cfg.dragGlowEnabled)
            intent.putExtra(KEY_LANDSCAPE_TRIGGER, cfg.landscapeTrigger)
            intent.putExtra(KEY_EDGE_SCROLL_MARGIN, cfg.edgeScrollMargin)
            intent.putExtra(KEY_LONG_PRESS_DURATION, cfg.longPressDuration)
            intent.putExtra(KEY_TOUCH_SLOP, cfg.touchSlop)
            intent.putExtra(KEY_IMMEDIATE_DRAG_SHADOW, cfg.immediateDragShadow)
            intent.putExtra(KEY_LONG_PRESS_HAPTIC, cfg.longPressHaptic)
            intent.putExtra(KEY_SAME_WINDOW_GUARD, cfg.sameWindowGuard)
            intent.putExtra(KEY_COLOROS_CONSUME_ANIM, cfg.colorosConsumeAnim)
            intent.putExtra(KEY_TRIGGER_THRESHOLD, cfg.triggerThreshold)
            intent.putExtra(KEY_TRIGGER_POSITION, cfg.triggerPosition)
            intent.putExtra(KEY_ISLAND_HOVER_DURATION, cfg.islandHoverDuration)
            intent.putExtra(KEY_TRANSFER_DOCK_ISLAND, cfg.transferDockIsland)
            intent.putExtra(KEY_TARGET_FREEFORM, cfg.targetFreeform)
            intent.putExtra(KEY_TARGET_LIMIT, cfg.targetLimit)
            intent.putExtra(KEY_DEDUPLICATE_APP_TARGETS, cfg.deduplicateAppTargets)
            intent.putExtra(KEY_ENABLE_QR_SCAN, cfg.enableQrScan)
            intent.putExtra(KEY_ENABLE_SMART_RECOGNIZE, cfg.enableSmartRecognize)
            intent.putExtra(KEY_SCREENREC_NAV_LONG_PRESS, cfg.screenRecNavLongPress)
            intent.putExtra(KEY_SCREENREC_NAV_DOUBLE_CLICK, cfg.screenRecNavDoubleClick)
            intent.putExtra(KEY_SCREENREC_BACK_DOUBLE_TAP, cfg.screenRecBackDoubleTap)
            intent.putExtra(KEY_SCREENREC_BACK_TRIPLE_TAP, cfg.screenRecBackTripleTap)
            intent.putStringArrayListExtra("gesture_blacklist", ArrayList(cfg.blacklist))
            intent.putStringArrayListExtra("target_pinned", ArrayList(cfg.pinnedTargetKeys))
            intent.putStringArrayListExtra("target_order", ArrayList(cfg.pinnedTargetOrder))
            intent.putStringArrayListExtra("target_hidden", ArrayList(cfg.hiddenTargetKeys))
            intent.putExtra("target_usage", cfg.targetUsage.entries.joinToString("\n") { "${it.key}=${it.value}" })
            intent
        } catch (_: Throwable) {
            null
        }
    }
}
