package com.alveon.plus.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.alveon.plus.R
import com.alveon.plus.ui.components.angularReveal
import com.alveon.plus.ui.components.lightSweep
import com.alveon.plus.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.pow

private const val DRAW_START = 450f
private const val DRAW_END = 1750f
private const val DRAW_TOTAL = 3000f

private fun segD(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
private fun smoothD(x: Float) = FastOutSlowInEasing.transform(x)

/**
 * "Drawn by light" intro (~3 s, silent):
 *  0.0 – 0.45 s  black, a tiny point of light fades in at the top of where the mark will be.
 *  0.45 – 1.75 s a bright edge of light travels clockwise around the centre and the mark
 *                appears behind it, as if the light were drawing it. A halo grows with it.
 *  1.75 – 2.3 s  the finished mark takes a breath (tiny flash) and a glint crosses it.
 *  2.3 – 3.0 s   the mark pushes toward you, getting large and fading into the app.
 * Any key skips it.
 */
@Composable
fun SplashScreen(onFinished: () -> Unit) {
    val done = rememberUpdatedState(onFinished)
    val clock = remember { Animatable(0f) }
    val finished = remember { booleanArrayOf(false) }
    val focus = remember { FocusRequester() }

    fun finish() {
        if (finished[0]) return
        finished[0] = true
        done.value()
    }

    LaunchedEffect(Unit) {
        runCatching { focus.requestFocus() }
        clock.animateTo(DRAW_TOTAL, tween(DRAW_TOTAL.toInt(), easing = LinearEasing))
        delay(60)
        finish()
    }

    val t = clock.value
    val reveal = smoothD(segD(t, DRAW_START, DRAW_END))
    val glint = segD(t, 1850f, 2450f)

    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.Black)
            .onKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    finish()
                    true
                } else false
            }
            .focusRequester(focus)
            .focusable()
            .drawBehind {
                val tt = clock.value
                val cx = size.width / 2f
                val cy = size.height / 2f
                val logoPx = 150.dp.toPx()

                // the little spark that starts it, at the top of the mark
                val spark = segD(tt, 100f, DRAW_START) * (1f - segD(tt, DRAW_START, DRAW_START + 350f))
                if (spark > 0f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color.White.copy(alpha = 0.9f * spark), Color.Transparent),
                            center = Offset(cx, cy - logoPx * 0.38f),
                            radius = 14.dp.toPx(),
                        ),
                        radius = 14.dp.toPx(),
                        center = Offset(cx, cy - logoPx * 0.38f),
                    )
                }

                // halo grows with the reveal, settles, then goes with the push
                val grow = smoothD(segD(tt, DRAW_START, DRAW_END + 300f))
                val r = size.minDimension * (0.18f + 0.28f * grow)
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x40E6E6EB), Color(0x10DCDCE1), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy),
                    alpha = grow * (1f - segD(tt, 2500f, 2950f)),
                )

                // tiny flash when the mark completes
                val f = 1f - segD(tt, DRAW_END, DRAW_END + 400f)
                if (tt >= DRAW_END && f > 0f) drawRect(Color.White.copy(alpha = 0.12f * f * f))
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.logo),
            contentDescription = null,
            modifier = Modifier
                .size(150.dp)
                .graphicsLayer {
                    val tt = clock.value
                    val settle = 0.94f + 0.06f * smoothD(segD(tt, DRAW_START, DRAW_END))
                    val drift = 1f + 0.10f * smoothD(segD(tt, DRAW_END, 2400f))
                    val rush = 1f + 2.6f * segD(tt, 2300f, DRAW_TOTAL).pow(3)
                    val s = settle * drift * rush
                    scaleX = s
                    scaleY = s
                    alpha = 1f - segD(tt, 2600f, DRAW_TOTAL)
                }
                .angularReveal(reveal)
                .lightSweep(glint, strength = 0.7f),
        )
    }
}
