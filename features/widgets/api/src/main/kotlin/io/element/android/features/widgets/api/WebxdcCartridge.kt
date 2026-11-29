/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.em
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Haven: a webxdc game drawn as a handheld game cartridge, with the game's icon as its label, like Haven Desktop's
 * WebxdcCartridge (and the Nostr bridge's cartridge.py). The shapes are Desktop's, in its 480 x 560 units, and the
 * color comes the same way from the game file's mxc:// URI, so a game looks the same on both and wherever it's posted.
 */

/** Body colors, as Desktop and the bridge have them. */
private val PALETTE = longArrayOf(0xFF1BA5C4, 0xFFDE6A0E, 0xFF8E2FE0, 0xFFD93B3B, 0xFF2FA84F, 0xFF2F6FDB, 0xFFE0489B, 0xFFE3B21F, 0xFF7D8592)

/** The game's body color, from its file's mxc:// URI: Desktop's cartridgeColor (FNV-1a, the same in every client). */
fun cartridgeColor(seed: String?): Color {
    if (seed.isNullOrEmpty()) return Color(PALETTE[0])
    var hash = 0x811c9dc5.toInt()
    for (char in seed) {
        hash = hash xor char.code
        hash *= 0x01000193
    }
    return Color(PALETTE[(hash.toUInt() % PALETTE.size.toUInt()).toInt()])
}

/** Darker below 1, lighter above (Desktop's shade). */
private fun Color.shade(factor: Float): Color {
    fun channel(c: Float): Float {
        val value = c * 255f
        val shaded = if (factor < 1) value * factor else value + (255f - value) * (factor - 1)
        return shaded.roundToInt() / 255f
    }
    return Color(channel(red), channel(green), channel(blue))
}

private const val WIDTH = 480f
private const val HEIGHT = 560f

// The label's box, and the icon's inset in it.
private const val LABEL_X = 112f
private const val LABEL_Y = 126f
private const val LABEL_SIZE = 256f
private const val INSET = 12f

/** An icon at most this size is pixel art, scaled up without smoothing. */
private const val PIXEL_ART_MAX = (LABEL_SIZE - 24) / 3

private val LABEL_COLOR = Color(0xFFCBD4DE)
private val TITLE_COLOR = Color(0xFF3C424C)

/**
 * The cartridge, as wide as [modifier] makes it.
 *
 * @param colorSeed what the color comes from: the game file's mxc:// URI.
 * @param icon the game's icon, if it has one.
 * @param title written on the label when there's no icon.
 */
@Composable
fun WebxdcCartridge(
    colorSeed: String?,
    icon: ImageBitmap?,
    title: String,
    modifier: Modifier = Modifier,
) {
    val color = cartridgeColor(colorSeed)
    BoxWithConstraints(
        modifier
            .aspectRatio(WIDTH / HEIGHT)
            .semantics { contentDescription = title },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = size.width / WIDTH
            scale(unit, pivot = Offset.Zero) { drawCartridge(color) }
            if (icon != null) drawIcon(icon, unit)
        }
        if (icon == null) {
            // Desktop's label text: bold, 44 of its units, in the label less 16 on each side.
            val density = LocalDensity.current
            val unit = with(density) { maxWidth.toPx() } / WIDTH
            val box = with(density) { ((LABEL_SIZE - 32) * unit).toDp() }
            Box(
                Modifier
                    .offset(
                        x = with(density) { ((LABEL_X + 16) * unit).toDp() },
                        y = with(density) { ((LABEL_Y + 16) * unit).toDp() },
                    )
                    .size(box),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = title.ifEmpty { "🎮" },
                    style = TextStyle(
                        color = TITLE_COLOR,
                        fontSize = with(density) { (44 * unit).toSp() },
                        fontWeight = FontWeight.Bold,
                        lineHeight = 1.15.em,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        }
    }
}

private fun DrawScope.drawCartridge(color: Color) {
    val dark = color.shade(0.72f)
    val darker = color.shade(0.5f)
    val light = color.shade(1.28f)

    fun rect(x: Float, y: Float, w: Float, h: Float, r: Float, fill: Color? = null, stroke: Color? = null, strokeWidth: Float = 1f) {
        val radius = CornerRadius(r, r)
        if (fill != null) drawRoundRect(fill, Offset(x, y), Size(w, h), radius)
        if (stroke != null) drawRoundRect(stroke, Offset(x, y), Size(w, h), radius, style = Stroke(strokeWidth))
    }

    // Shadow, body, and its lit and shaded edges.
    rect(26f, 18f, 440f, 534f, 16f, fill = Color.Black.copy(alpha = 0.27f))
    rect(20f, 10f, 440f, 534f, 16f, fill = darker)
    rect(20f, 10f, 436f, 528f, 16f, fill = color)
    rect(21.5f, 11.5f, 429f, 519f, 16f, stroke = light, strokeWidth = 3f)
    // Grips down both sides, near the top.
    var y = 34f
    while (y < 128f) {
        drawLine(dark, Offset(22f, y), Offset(46f, y), strokeWidth = 4f)
        drawLine(dark, Offset(432f, y), Offset(456f, y), strokeWidth = 4f)
        y += 10f
    }
    // The slot-shaped recess at the top.
    rect(112f, 22f, 256f, 56f, 28f, fill = dark, stroke = darker, strokeWidth = 3f)
    rect(118f, 28f, 244f, 44f, 22f, fill = color)
    // The label's frame, and the label.
    rect(62f, 100f, 356f, 338f, 10f, fill = dark, stroke = darker, strokeWidth = 5f)
    rect(74f, 112f, 332f, 314f, 6f, stroke = darker, strokeWidth = 2f)
    rect(LABEL_X, LABEL_Y, LABEL_SIZE, LABEL_SIZE, 20f, fill = LABEL_COLOR)
    // The arrow, and the edge that goes into the console.
    val arrow = Path().apply {
        moveTo(206f, 452f)
        lineTo(274f, 452f)
        lineTo(240f, 488f)
        close()
    }
    drawPath(arrow, dark)
    drawPath(arrow, darker, style = Stroke(1f))
    rect(44f, 512f, 392f, 22f, 4f, fill = darker)
    var x = 56f
    while (x < 428f) {
        drawLine(dark, Offset(x, 518f), Offset(x, 530f), strokeWidth = 3f)
        x += 12f
    }
}

/** The icon on the label, fitted and centered, in pixels (an image drawn scaled would land on whole units). */
private fun DrawScope.drawIcon(icon: ImageBitmap, unit: Float) {
    val boxX = (LABEL_X + INSET) * unit
    val boxY = (LABEL_Y + INSET) * unit
    val boxSize = (LABEL_SIZE - INSET * 2) * unit
    val fit = min(boxSize / icon.width, boxSize / icon.height)
    val width = icon.width * fit
    val height = icon.height * fit
    val clip = Path().apply {
        addRoundRect(RoundRect(boxX, boxY, boxX + boxSize, boxY + boxSize, CornerRadius(12f * unit)))
    }
    val pixelArt = max(icon.width, icon.height) <= PIXEL_ART_MAX
    clipPath(clip) {
        drawImage(
            image = icon,
            dstOffset = IntOffset((boxX + (boxSize - width) / 2).roundToInt(), (boxY + (boxSize - height) / 2).roundToInt()),
            dstSize = IntSize(width.roundToInt(), height.roundToInt()),
            filterQuality = if (pixelArt) FilterQuality.None else FilterQuality.Medium,
        )
    }
}
