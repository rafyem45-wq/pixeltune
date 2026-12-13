package com.pixeltunes.ui.components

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

/** Hard 2D box: solid border, flat fill, optional offset block shadow. No gradients, no blur. */
fun Modifier.pixelBox(
    fill: Color = Pal.Black,
    border: Color = Pal.Cream,
    thickness: Dp = 3.dp,
    shadow: Boolean = true
): Modifier = this
    .padding(end = if (shadow) 3.dp else 0.dp, bottom = if (shadow) 3.dp else 0.dp)
    .drawBehind {
        val b = thickness.toPx()
        val s = 3.dp.toPx()
        if (shadow) drawRect(Pal.Black, topLeft = Offset(s, s), size = size)
        drawRect(border, size = size)
        drawRect(fill, topLeft = Offset(b, b), size = Size(size.width - 2 * b, size.height - 2 * b))
    }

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
    val off = if (pressed) 2.dp else 0.dp
    Box(
        modifier = modifier
            .offset(off, off)
            .pixelBox(fill = if (enabled) color else Pal.Gray, border = Pal.Cream)
            .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        PText(text, bold = true, maxLines = 1)
    }
}

@Composable
fun PixelToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .pixelClickable { onChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(24.dp).pixelBox(fill = if (checked) Pal.Lime else Pal.Black, shadow = false))
        Spacer(Modifier.width(12.dp))
        PText(label, size = 15.sp)
    }
}

@Composable
fun PixelProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = Pal.Lime,
    height: Dp = 20.dp,
    onSeek: ((Float) -> Unit)? = null
) {
    val seek by rememberUpdatedState(onSeek)
    var m = modifier.fillMaxWidth().height(height)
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
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val filled = (progress.coerceIn(0f, 1f) * n).toInt()
        for (i in 0 until n) {
            drawRect(
                color = if (i < filled) color else Pal.Gray,
                topLeft = Offset(i * (w + gap), 0f),
                size = Size(w, size.height)
            )
        }
    }
}

@Composable
fun PixelCover(url: String?, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .pixelBox(fill = Pal.Plum, shadow = false, thickness = 2.dp)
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
            PText("♪", size = (size.value / 2).sp, color = Pal.Pink)
        }
    }
}

@Composable
fun PixelTextField(value: String, onValueChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(color = Pal.Cream, fontFamily = FontFamily.Monospace, fontSize = 16.sp),
        cursorBrush = SolidColor(Pal.Yellow),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .pixelBox(fill = Pal.Black, border = Pal.Blue)
                    .padding(12.dp)
            ) {
                if (value.isEmpty()) PText(hint, color = Pal.Lavender, size = 16.sp)
                inner()
            }
        }
    )
}
