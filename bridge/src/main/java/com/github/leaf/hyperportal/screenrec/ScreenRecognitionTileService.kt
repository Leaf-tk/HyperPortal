// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.github.leaf.hyperportal.R

/**
 * One-shot Quick Settings tile for full-screen recognition.
 * Collapses the shade via [startActivityAndCollapse] with a PendingIntent and
 * tells [ScreenRecognitionTriggerActivity] to wait for the collapse animation
 * before capturing so the control center is never photographed.
 */
class ScreenRecognitionTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.screen_rec_tile_label)
            subtitle = getString(R.string.screen_rec_tile_subtitle)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ScreenRecognitionTriggerActivity::class.java).apply {
            action = ScreenRecognitionContract.ACTION_START_SCREEN_RECOGNITION
            putExtra(ScreenRecognitionContract.EXTRA_FROM_QS_TILE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_TILE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        startActivityAndCollapse(pendingIntent)
    }

    companion object {
        private const val REQUEST_CODE_TILE = 1001
    }
}
