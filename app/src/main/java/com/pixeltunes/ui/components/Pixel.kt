package com.pixeltunes.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pixeltunes.ui.theme.Pal

/** Stepped pixel-glass surface: translucent fill, sharp outer border, 1dp inner rim, optional pixel drop depth. */
fun Modifier.pixelGlass(
    fill: Color = Pal.GlassMid,
    border: Color = Pal.RimLight,
    rim: Color = Pal.RimLight,
    thickness: Dp = 2.dp,
    shadow: Boolean = true
): Modifier = this
    .padding(end = if (shadow) 3.dp else 0.dp, bottom = if (shadow) 3.dp else 0.dp)
    .drawBehind {
        val b = thickness.toPx()
        val s = 3.dp.toPx()
        val r = 1.dp.toPx()
        if (shadow) {
            drawRect(Pal.ShadowDepth, topLeft = Offset(s, s), size = size)
        }
        val innerW = (size.width - 2 * b).coerceAtLeast(0f)
        val innerH = (size.height - 2 * b).coerceAtLeast(0f)
        // Fill translucent layer inside border
        drawRect(fill, topLeft = Offset(b, b), size = Size(innerW, innerH))
        // Sharp outer pixel frame
        drawRect(border, topLeft = Offset.Zero, size = Size(size.width, b))
        drawRect(border, topLeft = Offset(0f, size.height - b), size = Size(size.width, b))
        drawRect(border, topLeft = Offset(0f, b), size = Size(b, innerH))
        drawRect(border, topLeft = Offset(size.width - b, b), size = Size(b, innerH))
        // Crisp 1dp frosted inner rim highlight (top & left)
        if (innerW > 2 * r && innerH > 2 * r) {
            drawRect(rim, topLeft = Offset(b, b), size = Size(innerW, r))
            drawRect(rim, topLeft = Offset(b, b + r), size = Size(r, (innerH - r).coerceAtLeast(0f)))
        }
    }

/** Backward-compatible pixel box backed by crisp pixel-glass geometry. */
fun Modifier.pixelBox(
    fill: Color = Pal.GlassDark,
    border: Color = Pal.RimStrong,
    thickness: Dp = 2.dp,
    shadow: Boolean = true
): Modifier = pixelGlass(
    fill = fill,
    border = border,
    rim = Pal.RimLight,
    thickness = thickness,
    shadow = shadow
)

fun Modifier.pixelClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        onClick = onClick
    )
}

@Composable
fun PText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 14.sp,
    color: Color = Pal.Cream,
    bold: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign
    )
}

@Composable
fun PixelButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Pal.Red,
    enabled: Boolean = true
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val off by animateDpAsState(if (pressed) 2.dp else 0.dp, tween(70), label = "btnOff")
    val targetTint = if (enabled) color.copy(alpha = 0.34f) else Pal.Gray.copy(alpha = 0.25f)
    val targetBorder = if (enabled) color.copy(alpha = 0.90f) else Pal.Gray
    val animFill by animateColorAsState(targetTint, tween(140), label = "btnFill")
    val animBorder by animateColorAsState(targetBorder, tween(140), label = "btnBorder")

    Box(
        modifier = modifier
            .offset(off, off)
            .pixelGlass(
                fill = Pal.GlassDark,
                border = animBorder,
                rim = Pal.RimStrong,
                thickness = 2.dp,
                shadow = true
            )
            .drawBehind {
                val inset = 2.dp.toPx()
                drawRect(
                    animFill,
                    topLeft = Offset(inset, inset),
                    size = Size((size.width - 2 * inset).coerceAtLeast(0f), (size.height - 2 * inset).coerceAtLeast(0f))
                )
            }
            .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        PText(text, bold = true, maxLines = 1, color = if (enabled) Pal.Cream else Pal.Silver)
    }
}

@Composable
fun PixelToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val boxFill by animateColorAsState(
        if (checked) Pal.Lime.copy(alpha = 0.85f) else Pal.GlassDark,
        tween(150),
        label = "toggleFill"
    )
    val boxBorder by animateColorAsState(
        if (checked) Pal.Lime else Pal.RimLight,
        tween(150),
        label = "toggleBorder"
    )
    val rowBorder by animateColorAsState(
        if (checked) Pal.RimGreen else Pal.RimLight,
        tween(150),
        label = "toggleRowBorder"
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .pixelGlass(fill = Pal.GlassDark, border = rowBorder, thickness = 1.dp, shadow = false)
            .pixelClickable { onChange(!checked) }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(20.dp)
                .pixelGlass(fill = boxFill, border = boxBorder, thickness = 2.dp, shadow = false)
        )
        Spacer(Modifier.width(12.dp))
        PText(label, size = 14.sp, color = if (checked) Pal.Cream else Pal.TextDim)
    }
}

@Composable
fun PixelProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = Pal.Lime,
    height: Dp = 18.dp,
    onSeek: ((Float) -> Unit)? = null
) {
    val seek by rememberUpdatedState(onSeek)
    var m = modifier
        .fillMaxWidth()
        .height(height)
        .pixelGlass(fill = Pal.GlassDark, border = Pal.RimLight, thickness = 1.dp, shadow = false)
        .padding(3.dp)
    if (onSeek != null) {
        m = m
            .pointerInput(Unit) {
                detectTapGestures { o -> seek?.invoke((o.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    seek?.invoke((change.position.x / size.width).coerceIn(0f, 1f))
                }
            }
    }
    Canvas(m) {
        val n = 24
        val gap = 2.dp.toPx()
        val w = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
        val clamped = progress.coerceIn(0f, 1f)
        val filled = (clamped * n).toInt()
        for (i in 0 until n) {
            val blockColor = when {
                i < filled -> color
                i == filled && clamped > 0f -> color.copy(alpha = 0.45f)
                else -> Pal.GlassTint
            }
            val x = i * (w + gap)
            drawRect(
                color = blockColor,
                topLeft = Offset(x, 0f),
                size = Size(w, size.height)
            )
            if (i < filled) {
                drawRect(
                    color = Pal.RimLight,
                    topLeft = Offset(x, 0f),
                    size = Size(w, 1.dp.toPx())
                )
            }
        }
    }
}

@Composable
fun PixelCover(url: String?, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .pixelGlass(
                fill = Pal.GlassPlum,
                border = Pal.RimStrong,
                rim = Pal.RimLight,
                thickness = 2.dp,
                shadow = true
            )
            .padding(2.dp),
        contentAlignment = Alignment.Center
    ) {
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.None,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            PText("♪", size = (size.value / 2.2f).sp, color = Pal.Pink, bold = true)
        }
    }
}

@Composable
fun PixelTextField(value: String, onValueChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(color = Pal.Cream, fontFamily = FontFamily.Monospace, fontSize = 15.sp),
        cursorBrush = SolidColor(Pal.Yellow),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .pixelGlass(
                        fill = Pal.GlassDark,
                        border = Pal.RimBlue,
                        rim = Pal.RimLight,
                        thickness = 2.dp,
                        shadow = true
                    )
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                if (value.isEmpty()) PText(hint, color = Pal.Lavender, size = 15.sp)
                inner()
            }
        }
    )
}
