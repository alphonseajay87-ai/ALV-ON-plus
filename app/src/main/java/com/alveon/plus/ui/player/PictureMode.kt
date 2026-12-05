package com.alveon.plus.ui.player

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.View
import androidx.media3.ui.PlayerView

/** Picture looks for a projector: 0 Natural, 1 Vivid, 2 Bright room, 3 Cinema (warm). */
object PictureMode {
    val names = listOf("Natural", "Vivid", "Bright room", "Cinema")

    private fun matrix(mode: Int): ColorMatrix? {
        val (sat, contrast, bright, warm) = when (mode) {
            1 -> arrayOf(1.30f, 1.08f, 0f, 0f)
            2 -> arrayOf(1.18f, 1.06f, 14f, 0f)
            3 -> arrayOf(1.10f, 1.12f, -4f, 1f)
            else -> return null
        }
        val m = ColorMatrix().apply { setSaturation(sat) }
        val t = (1f - contrast) * 128f + bright
        m.postConcat(ColorMatrix(floatArrayOf(
            contrast, 0f, 0f, 0f, t,
            0f, contrast, 0f, 0f, t,
            0f, 0f, contrast, 0f, t,
            0f, 0f, 0f, 1f, 0f,
        )))
        if (warm > 0f) {
            m.postConcat(ColorMatrix(floatArrayOf(
                1.05f, 0f, 0f, 0f, 0f,
                0f, 1.0f, 0f, 0f, 0f,
                0f, 0f, 0.93f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
        return m
    }

    /** Works on the compatibility (TextureView) player; the plain surface can't be tinted. */
    fun apply(view: PlayerView, mode: Int) {
        val surface = view.videoSurfaceView ?: return
        val m = matrix(mode)
        if (m == null) {
            surface.setLayerType(View.LAYER_TYPE_NONE, null)
        } else {
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(m) }
            surface.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        }
    }
}
