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
    const val ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE =
        "com.github.leaf.hyperportal.ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE"
    const val ACTION_COLLECT_VIEW_SNAPSHOT =
        "com.github.leaf.hyperportal.ACTION_COLLECT_VIEW_SNAPSHOT"

    const val PROVIDER_AUTHORITY = "com.github.leaf.hyperportal.files"
    const val PROVIDER_METHOD_DELIVER_CAPTURE = "deliverScreenCapture"
    const val PROVIDER_METHOD_PREPARE_CAPTURE = "prepareScreenCapture"
    const val PROVIDER_METHOD_DELIVER_VIEW_SNAPSHOT = "deliverViewSnapshot"
    const val PROVIDER_METHOD_DELIVER_VIEW_IMAGE = "deliverViewImage"
    const val PROVIDER_METHOD_DELIVER_LIVE_META = "deliverViewLiveMeta"
    const val SCREENREC_FILE_AUTHORITY = "com.github.leaf.hyperportal.screenrec.files"
    const val CAPTURE_FALLBACK_PATH_SEGMENT = "screenrec_capture"

    const val EXTRA_FROM_QS_TILE = "from_qs_tile"
    const val EXTRA_DELAY_MS = "delay_ms"
    const val EXTRA_SESSION_TOKEN = "session_token"
    const val EXTRA_TARGET_PACKAGE = "target_package"
    const val EXTRA_CAPTURE_STATUS = "capture_status"
    const val EXTRA_CAPTURE_ERROR_MSG = "capture_error_msg"
    const val EXTRA_HARDWARE_BUFFER = "hardware_buffer"
    const val EXTRA_COLOR_SPACE_ID = "color_space_id"
    const val EXTRA_FILE_FALLBACK_PATH = "file_fallback_path"
    const val EXTRA_BLUR_WALLPAPER_BYTES = "blur_wallpaper_bytes"

    const val EXTRA_VIEW_SOURCE_PKG = "view_source_pkg"
    const val EXTRA_VIEW_TEXT_LINES = "view_text_lines"
    const val EXTRA_VIEW_TEXT_RECTS = "view_text_rects"
    const val EXTRA_VIEW_TEXT_PARAS = "view_text_paras"
    const val EXTRA_VIEW_TEXT_CHAR_COUNTS = "view_text_char_counts"
    const val EXTRA_VIEW_TEXT_CHAR_XS = "view_text_char_xs"
    const val EXTRA_VIEW_IMAGE_RECTS = "view_image_rects"

    const val EXTRA_VIEW_IMAGE_INDEX = "view_image_index"
    const val EXTRA_VIEW_IMAGE_PFD = "view_image_pfd"
    const val EXTRA_VIEW_IMAGE_MIME = "view_image_mime"
    const val EXTRA_VIEW_IMAGE_ANIMATED = "view_image_animated"
    const val EXTRA_VIEW_IMAGE_WIDTH = "view_image_width"
    const val EXTRA_VIEW_IMAGE_HEIGHT = "view_image_height"
    const val EXTRA_VIEW_IMAGE_SOURCE = "view_image_source"
    const val EXTRA_VIEW_IMAGE_VIDEO_PFD = "view_image_video_pfd"
    const val EXTRA_VIEW_IMAGE_IS_LIVE = "view_image_is_live"
    const val EXTRA_VIEW_IMAGE_MP4_URLS = "view_image_mp4_urls"
    const val EXTRA_VIEW_IMAGE_COVER_URLS = "view_image_cover_urls"
    const val EXTRA_VIEW_IMAGE_LIVE_VERSION = "view_image_live_version"
    const val EXTRA_VIEW_IMAGE_HAS_LOCAL_MP4 = "view_image_has_local_mp4"


    const val STATUS_OK = "ok"
    const val STATUS_SECURE_BLOCKED = "secure_blocked"
    const val STATUS_ERROR = "error"

    const val RESULT_ACCEPTED = "accepted"
    const val RESULT_NEED_FILE_FALLBACK = "need_file_fallback"

    const val DEFAULT_SHORTCUT_DELAY_MS = 350L
    const val DEFAULT_TILE_DELAY_MS = 450L
    const val CAPTURE_TIMEOUT_MS = 4000L
    const val OCR_MAX_EDGE_PX = 1920
}
