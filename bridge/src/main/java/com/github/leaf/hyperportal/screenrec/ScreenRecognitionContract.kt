// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

/** Shared IPC constants for the isolated full-screen recognition pipeline. */
object ScreenRecognitionContract {
    const val TARGET_PACKAGE = "com.github.leaf.hyperportal"
    const val TRIGGER_ACTIVITY_CLASS =
        "com.github.leaf.hyperportal.screenrec.ScreenRecognitionTriggerActivity"
    const val RECOGNITION_ACTIVITY_CLASS =
        "com.github.leaf.hyperportal.screenrec.ScreenRecognitionActivity"

    const val ACTION_START_SCREEN_RECOGNITION =
        "com.github.leaf.hyperportal.ACTION_START_SCREEN_RECOGNITION"
    const val ACTION_CAPTURE_SCREEN_FOR_RECOGNITION =
        "com.github.leaf.hyperportal.ACTION_CAPTURE_SCREEN_FOR_RECOGNITION"

    const val PROVIDER_AUTHORITY = "com.github.leaf.hyperportal.files"
    const val PROVIDER_METHOD_DELIVER_CAPTURE = "deliverScreenCapture"
    const val SCREENREC_FILE_AUTHORITY = "com.github.leaf.hyperportal.screenrec.files"
    const val CAPTURE_FALLBACK_PATH_SEGMENT = "screenrec_capture"

    const val EXTRA_FROM_QS_TILE = "from_qs_tile"
    const val EXTRA_SESSION_TOKEN = "session_token"
    const val EXTRA_CAPTURE_STATUS = "capture_status"
    const val EXTRA_CAPTURE_ERROR_MSG = "capture_error_msg"
    const val EXTRA_HARDWARE_BUFFER = "hardware_buffer"
    const val EXTRA_COLOR_SPACE_ID = "color_space_id"
    const val EXTRA_FILE_FALLBACK_PATH = "file_fallback_path"

    const val STATUS_OK = "ok"
    const val STATUS_SECURE_BLOCKED = "secure_blocked"
    const val STATUS_ERROR = "error"

    const val RESULT_ACCEPTED = "accepted"
    const val RESULT_NEED_FILE_FALLBACK = "need_file_fallback"

    const val DEFAULT_LAUNCH_DELAY_MS = 80L
    const val QS_TILE_COLLAPSE_DELAY_MS = 380L
    const val CAPTURE_TIMEOUT_MS = 4000L
    const val OCR_MAX_EDGE_PX = 1920
}
