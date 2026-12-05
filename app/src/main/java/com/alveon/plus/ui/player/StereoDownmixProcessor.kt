package com.alveon.plus.ui.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.tanh

/** Picks the sound profile by itself from the movie's genre and the time of day. */
object AutoSound {
    @Volatile var genres: List<Int> = emptyList()

    fun resolve(): Int {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        if (hour >= 23 || hour < 7) return 1                       // late at night: Night
        // Action, Adventure, Sci-Fi, War, Thriller, Horror (movie ids) and their TV equivalents
        val punchy = setOf(28, 12, 878, 10752, 53, 27, 10759, 10765, 10768)
        return if (genres.any { it in punchy }) 2 else 0            // punchy genres: Bass boost, else Cinema
    }
}

/**
 * Turns 5.1 / 7.1 audio into stereo for projectors and headphones.
 *
 *  - Headphone surround: front channels get a little crossfeed, the centre sits in front, and the
 *    side / rear channels are placed behind you with the tiny delay and darker tone the far ear
 *    really hears. It gives a wide, out-of-head image over any stereo headset.
 *  - Dialogue boost: lifts the centre channel so voices stay clear against music and explosions.
 *  - A soft limiter keeps loud scenes from distorting.
 *
 * Stereo and mono audio pass through untouched.
 * Android channel order: L R C LFE (Lb Rb) (Ls Rs).
 */
@UnstableApi
class StereoDownmixProcessor(
    private val surround: () -> Boolean = { true },
    private val dialogue: () -> Boolean = { true },
    /** 0 = Cinema, 1 = Night (quiet, even volume), 2 = Bass boost. */
    private val profile: () -> Int = { 0 },
) : BaseAudioProcessor() {
    private var channels = 0
    private var float = false

    // ring buffers for the delayed far-ear signal
    private val delayL = FloatArray(64)
    private val delayR = FloatArray(64)
    private var wp = 0
    private var delaySamples = 14
    private var lpL = 0f
    private var lpR = 0f
    private var bassL = 0f
    private var bassR = 0f

    // Voice clarity: a gentle +3.5 dB bell around 2.8 kHz (where speech lives), RBJ biquad
    private var q0 = 1f; private var q1 = 0f; private var q2 = 0f; private var qa1 = 0f; private var qa2 = 0f
    private val z1 = FloatArray(2)
    private val z2 = FloatArray(2)

    private fun eq(ch: Int, x: Float): Float {
        val y = q0 * x + z1[ch]
        z1[ch] = q1 * x - qa1 * y + z2[ch]
        z2[ch] = q2 * x - qa2 * y
        return y
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val n = inputAudioFormat.channelCount
        val enc = inputAudioFormat.encoding
        if (n < 2 || n > 8 || (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT)) return AudioFormat.NOT_SET
        channels = n
        float = enc == C.ENCODING_PCM_FLOAT
        // about 0.3 ms inter-ear delay at any sample rate (max 60 samples)
        delaySamples = (inputAudioFormat.sampleRate * 0.0003f).toInt().coerceIn(2, 60)
        run {
            val a = Math.pow(10.0, 3.5 / 40.0)
            val w0 = 2.0 * Math.PI * 2800.0 / inputAudioFormat.sampleRate
            val alpha = Math.sin(w0) / (2.0 * 0.9)
            val a0 = 1.0 + alpha / a
            q0 = ((1.0 + alpha * a) / a0).toFloat()
            q1 = ((-2.0 * Math.cos(w0)) / a0).toFloat()
            q2 = ((1.0 - alpha * a) / a0).toFloat()
            qa1 = q1
            qa2 = ((1.0 - alpha / a) / a0).toFloat()
            z1.fill(0f); z2.fill(0f)
        }
        delayL.fill(0f); delayR.fill(0f); wp = 0; lpL = 0f; lpR = 0f; bassL = 0f; bassR = 0f
        return AudioFormat(inputAudioFormat.sampleRate, 2, enc)
    }

    /** Gentle compression: everything above 0.25 is squeezed, so loud scenes sit close to quiet ones. */
    private fun night(x: Float): Float {
        val a = abs(x)
        if (a <= 0.25f) return x
        val y = 0.25f + (a - 0.25f) * 0.3f
        return if (x < 0) -y else y
    }

    private fun limit(x: Float): Float {
        val a = abs(x)
        if (a <= 0.7f) return x
        val y = 0.7f + 0.3f * tanh((a - 0.7f) / 0.3f)
        return if (x < 0) -y else y
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = if (float) 4 else 2
        val frameSize = channels * bytes
        val frames = inputBuffer.remaining() / frameSize
        if (frames == 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val virtual = surround()
        val prof = profile()
        val clarity = dialogue()
        val cg = if (clarity) 1.35f else 0.85f
        val out = replaceOutputBuffer(frames * 2 * bytes)
        inputBuffer.order(ByteOrder.nativeOrder())
        var pos = inputBuffer.position()
        val s = FloatArray(8) // channels is 2..8 (onConfigure turns the effect off otherwise)
        repeat(frames) {
            for (c in 0 until channels) {
                s[c] = if (float) inputBuffer.getFloat(pos) else inputBuffer.getShort(pos) / 32768f
                pos += bytes
            }
            for (c in channels until 8) s[c] = 0f
            val fl = s[0]; val fr = s[1]; val ce = s[2]; val lfe = s[3]
            // 6 ch: indices 4,5 are the surrounds. 8 ch: 4,5 rear and 6,7 side.
            val rearL = s[4]; val rearR = s[5]
            val sideL = if (channels >= 8) s[6] else 0f
            val sideR = if (channels >= 8) s[7] else 0f
            var l: Float
            var r: Float
            if (virtual) {
                // near ear
                l = fl + ce * cg * 0.7f + lfe * 0.45f + sideL * 0.6f + rearL * 0.5f
                r = fr + ce * cg * 0.7f + lfe * 0.45f + sideR * 0.6f + rearR * 0.5f
                // far ear: crossfeed of the same side, delayed and darker
                val farToR = fl * 0.30f + sideL * 0.45f + rearL * 0.55f
                val farToL = fr * 0.30f + sideR * 0.45f + rearR * 0.55f
                delayL[wp and 63] = farToL
                delayR[wp and 63] = farToR
                val dl = delayL[(wp - delaySamples) and 63]
                val dr = delayR[(wp - delaySamples) and 63]
                wp = (wp + 1) and 63
                lpL += 0.35f * (dl - lpL)
                lpR += 0.35f * (dr - lpR)
                l += lpL
                r += lpR
                l *= 0.62f; r *= 0.62f
            } else {
                l = fl * 0.75f + ce * cg + lfe * 0.3f + (rearL + sideL) * 0.45f
                r = fr * 0.75f + ce * cg + lfe * 0.3f + (rearR + sideR) * 0.45f
                l *= 0.8f; r *= 0.8f
            }
            if (clarity) { l = eq(0, l); r = eq(1, r) }
            if (channels == 2 && virtual) { l *= 1.35f; r *= 1.35f } // stereo: lighter crossfeed, keep level
            when (prof) {
                1 -> { // Night: lift quiet parts, tame loud ones
                    l = night(l * 1.8f); r = night(r * 1.8f)
                }
                2 -> { // Bass boost: add the low end (~150 Hz and below) back in
                    bassL += 0.02f * (l - bassL); bassR += 0.02f * (r - bassR)
                    l += bassL * 0.7f; r += bassR * 0.7f
                }
            }
            l = limit(l).coerceIn(-1f, 1f)
            r = limit(r).coerceIn(-1f, 1f)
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
