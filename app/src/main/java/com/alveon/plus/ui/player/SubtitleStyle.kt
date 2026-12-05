package com.alveon.plus.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.alveon.plus.ui.components.FocusSurface
import com.alveon.plus.ui.theme.Palette

/** Subtitle looks, same idea as Netflix: Size (Small / Medium / Large) and Style. */
val SUBTITLE_STYLE_NAMES = listOf("Drop Shadow", "Outline", "Yellow", "Black Box")
val SUBTITLE_SIZE_NAMES = listOf("Small", "Medium", "Large")

private val sizeFraction = floatArrayOf(0.045f, 0.058f, 0.078f)
private val previewSp = intArrayOf(20, 26, 34)

@UnstableApi
fun applySubtitleStyle(view: PlayerView, size: Int, style: Int) {
    val sub = view.subtitleView ?: return
    sub.setApplyEmbeddedStyles(false)
    sub.setApplyEmbeddedFontSizes(false)
    sub.setFractionalTextSize(sizeFraction[size.coerceIn(0, 2)])
    val white = android.graphics.Color.WHITE
    val black = android.graphics.Color.BLACK
    val clear = android.graphics.Color.TRANSPARENT
    sub.setStyle(
        when (style) {
            1 -> CaptionStyleCompat(white, clear, clear, CaptionStyleCompat.EDGE_TYPE_OUTLINE, black, null)
            2 -> CaptionStyleCompat(0xFFFFE100.toInt(), clear, clear, CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, black, null)
            3 -> CaptionStyleCompat(white, 0xCC000000.toInt(), clear, CaptionStyleCompat.EDGE_TYPE_NONE, black, null)
            else -> CaptionStyleCompat(white, clear, clear, CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, black, null)
        }
    )
}

private fun styleColor(style: Int) = if (style == 2) Color(0xFFFFE100) else Color.White

private fun styleShadow(style: Int): Shadow? = when (style) {
    0, 2 -> Shadow(Color.Black, Offset(3f, 3f), 5f)
    1 -> Shadow(Color.Black, Offset(0f, 0f), 9f)      // soft dark edge around every letter
    else -> null
}

/** "Your subtitles will look like this", drawn at the bottom of the picture while the panel is open. */
@Composable
fun SubtitlePreview(size: Int, style: Int, modifier: Modifier = Modifier) {
    Box(
        modifier.then(
            if (style == 3) Modifier.background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 2.dp)
            else Modifier
        ),
    ) {
        Text(
            "Your subtitles will look like this",
            style = TextStyle(
                color = styleColor(style),
                fontSize = previewSp[size.coerceIn(0, 2)].sp,
                fontWeight = FontWeight.SemiBold,
                shadow = styleShadow(style),
                textAlign = TextAlign.Center,
            ),
        )
    }
}

@Composable
private fun Chip(selected: Boolean, onClick: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    FocusSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        container = if (selected) Palette.Silver else Color(0x1FFFFFFF),
        focusedContainer = if (selected) Color.White else Color(0x4DFFFFFF),
        focusedScale = 1.06f,
    ) {
        Box(Modifier.fillMaxWidth().padding(vertical = 9.dp), contentAlignment = Alignment.Center) { content() }
    }
}

/** Size and Style rows that sit under the subtitle list. */
/** Volume boost levels: 0 = off, then +4 dB steps up to +20 dB. */
val BOOST_LABELS = listOf("100%", "160%", "250%", "400%", "630%", "1000%")
fun boostGainMb(level: Int): Int = level.coerceIn(0, 5) * 400

@Composable
fun VolumeBoostControls(level: Int, onLevel: (Int) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Volume boost: ${BOOST_LABELS[level.coerceIn(0, 5)]}", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BOOST_LABELS.forEachIndexed { i, _ ->
                Chip(level == i, { onLevel(i) }, Modifier.weight(1f)) {
                    Text(
                        if (i == 0) "Off" else "+$i",
                        fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        color = if (level == i) Color.Black else Palette.Silver,
                    )
                }
            }
        }
    }
}

@Composable
fun SubtitleStyleControls(
    size: Int,
    style: Int,
    onSize: (Int) -> Unit,
    onStyle: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Size: ${SUBTITLE_SIZE_NAMES[size.coerceIn(0, 2)]}", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SUBTITLE_SIZE_NAMES.forEachIndexed { i, _ ->
                Chip(size == i, { onSize(i) }, Modifier.weight(1f)) {
                    Text("Aa", fontSize = (13 + i * 4).sp, fontWeight = FontWeight.Bold, color = if (size == i) Color.Black else Palette.Silver)
                }
            }
        }
        Text("Style: ${SUBTITLE_STYLE_NAMES[style.coerceIn(0, 3)]}", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SUBTITLE_STYLE_NAMES.forEachIndexed { i, _ ->
                Chip(style == i, { onStyle(i) }, Modifier.weight(1f)) {
                    val textColor = when {
                        style == i && i != 2 && i != 3 -> Color.Black
                        i == 2 -> Color(0xFFFFE100)
                        else -> Color.White
                    }
                    Box(
                        if (i == 3) Modifier.background(Color.Black, RoundedCornerShape(3.dp)).padding(horizontal = 3.dp) else Modifier,
                    ) {
                        Text(
                            "Aa", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                            style = TextStyle(color = textColor, shadow = if (i == 0 || i == 2) Shadow(Color.Black, Offset(2f, 2f), 3f) else null),
                        )
                    }
                }
            }
        }
    }
}
