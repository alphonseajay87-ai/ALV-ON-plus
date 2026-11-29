package com.alveon.plus.ui.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mixes 5.1 / 7.1 PCM down to stereo so projectors and TVs with stereo speakers play every
 * movie audio track. Stereo and mono audio pass through untouched.
 * Android channel order: L R C LFE (Lb Rb) (Ls Rs).
 */
@UnstableApi
class StereoDownmixProcessor : BaseAudioProcessor() {
    private var channels = 0
    private var float = false
    private var left = FloatArray(0)
    private var right = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val n = inputAudioFormat.channelCount
        val enc = inputAudioFormat.encoding
        if (n <= 2 || (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT)) return AudioFormat.NOT_SET
        channels = n
        float = enc == C.ENCODING_PCM_FLOAT
        left = FloatArray(n)
        right = FloatArray(n)
        when (n) {
            6 -> {
                left[0] = 0.75f; left[2] = 0.85f; left[4] = 0.5f
                right[1] = 0.75f; right[2] = 0.85f; right[5] = 0.5f
            }
            8 -> {
                left[0] = 0.75f; left[2] = 0.85f; left[4] = 0.4f; left[6] = 0.4f
                right[1] = 0.75f; right[2] = 0.85f; right[5] = 0.4f; right[7] = 0.4f
            }
            else -> {
                left[0] = 1f
                right[1] = 1f
                if (n >= 3) { left[2] = 0.7f; right[2] = 0.7f }
            }
        }
        return AudioFormat(inputAudioFormat.sampleRate, 2, enc)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = if (float) 4 else 2
        val frameSize = channels * bytes
        val frames = inputBuffer.remaining() / frameSize
        if (frames == 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val out = replaceOutputBuffer(frames * 2 * bytes)
        inputBuffer.order(ByteOrder.nativeOrder())
        var pos = inputBuffer.position()
        repeat(frames) {
            var l = 0f
            var r = 0f
            for (c in 0 until channels) {
                val s = if (float) inputBuffer.getFloat(pos) else inputBuffer.getShort(pos) / 32768f
                pos += bytes
                l += s * left[c]
                r += s * right[c]
            }
            l = l.coerceIn(-1f, 1f)
            r = r.coerceIn(-1f, 1f)
            if (float) {
                out.putFloat(l)
                out.putFloat(r)
            } else {
                out.putShort((l * 32767f).toInt().toShort())
                out.putShort((r * 32767f).toInt().toShort())
            }
        }
        inputBuffer.position(inputBuffer.position() + frames * frameSize)
        out.flip()
    }
}
