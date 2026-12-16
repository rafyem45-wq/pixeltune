package com.pixeltunes.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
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
import coil.request.ImageRequest
import coil.size.Precision
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import com.pixeltunes.ui.theme.Pal

/** Frosted-glass surface: translucent gradient fill + light edge highlight. */
fun Modifier.glass(
    shape: Shape = PixelShape(3.dp),
    tint: Color = Color.White,
    alpha: Float = 0.09f
): Modifier = this
    .clip(shape)
    .background(
        Brush.linearGradient(
            listOf(
                tint.copy(alpha = alpha + 0.05f),
                tint.copy(alpha = (alpha - 0.03f).coerceAtLeast(0.02f))
            )
        )
    )
    .border(
        1.dp,
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.40f),
                Color.White.copy(alpha = 0.05f),
                Color.White.copy(alpha = 0.18f)
            )
        ),
        shape
    )

fun Modifier.tapClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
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
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Pal.Red,
    enabled: Boolean = true
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = PixelShape(3.dp)
    val a = if (enabled) 1f else 0.4f
    Box(
        modifier = modifier
            .scale(if (pressed) 0.96f else 1f)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(color.copy(alpha = 0.95f * a), color.copy(alpha = 0.70f * a))
                )
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f))
                ),
                shape
            )
            .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        PText(text, bold = true, maxLines = 1)
    }
}

@Composable
fun GlassIconButton(
    kind: Ic,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    active: Boolean = false,
    accent: Color = Pal.Pink
) {
    Box(
        modifier
            .size(size)
            .glass(PixelShape(3.dp), tint = if (active) accent else Color.White, alpha = if (active) 0.30f else 0.10f)
            .tapClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        GlyphIcon(kind, size = size * 0.5f, tint = if (active) accent else Pal.Cream)
    }
}

@Composable
fun GlassToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .tapClickable { onChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(width = 46.dp, height = 26.dp)
                .clip(PixelShape(2.dp))
                .background(if (checked) Pal.Lime.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.15f))
                .border(2.dp, Color.White.copy(alpha = 0.30f), PixelShape(2.dp))
        ) {
            Box(
                Modifier
                    .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(3.dp)
                    .size(20.dp)
                    .background(Pal.Cream)
            )
        }
        Spacer(Modifier.width(14.dp))
        PText(label, size = 15.sp)
    }
}

@Composable
fun GlassProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = Pal.Pink,
    onSeek: ((Float) -> Unit)? = null
) {
    val seek by rememberUpdatedState(onSeek)
    var m = modifier.fillMaxWidth().height(28.dp)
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
        val n = 28
        val gap = 3.dp.toPx()
        val bh = 14.dp.toPx()
        val top = (size.height - bh) / 2f
        val bw = (size.width - gap * (n - 1)) / n
        val filled = (progress.coerceIn(0f, 1f) * n).toInt()
        for (i in 0 until n) {
            val c = if (i < filled) lerp(color, Pal.Blue, i.toFloat() / n) else Color.White.copy(alpha = 0.16f)
            drawRect(c, Offset(i * (bw + gap), top), Size(bw, bh))
        }
    }
}

@Composable
fun Cover(url: String?, size: Dp, modifier: Modifier = Modifier, pixels: Int = 40) {
    val shape = PixelShape(3.dp)
    val ctx = LocalContext.current
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Pal.Violet, Pal.Pink)))
            .border(2.dp, Color.White.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.Center
    ) {
        if (url != null) {
            // decode tiny, draw big with no smoothing => crisp pixel-art cover
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(url).size(pixels).precision(Precision.EXACT).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.None,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            GlyphIcon(Ic.Note, size = size * 0.45f, tint = Pal.Cream)
        }
    }
}

@Composable
fun GlassTextField(value: String, onValueChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(color = Pal.Cream, fontFamily = FontFamily.Monospace, fontSize = 16.sp),
        cursorBrush = SolidColor(Pal.Pink),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .glass(PixelShape(3.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                if (value.isEmpty()) PText(hint, color = Pal.Lavender, size = 16.sp)
                inner()
            }
        }
    )
}
