package com.pixeltunes.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.data.download.DownloadRequest
import com.pixeltunes.data.download.DownloadStatus
import com.pixeltunes.data.download.isSupportedDownload
import com.pixeltunes.ui.components.GlyphIcon
import com.pixeltunes.ui.components.Ic
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelShape
import com.pixeltunes.ui.components.glass
import com.pixeltunes.ui.components.tapClickable
import com.pixeltunes.ui.theme.Pal

@Composable
fun rememberDownloadRequester(): (DownloadRequest) -> Unit {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as PixelTunesApp
    var pending by remember { mutableStateOf<DownloadRequest?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val request = pending
        pending = null
        if (uri != null) {
            app.downloads.setFolder(uri)
            request?.let { app.downloads.enqueue(it) }
        } else if (request != null) {
            Toast.makeText(ctx, "No folder selected", Toast.LENGTH_SHORT).show()
        }
    }

    return { request ->
        if (app.downloads.hasFolder) {
            app.downloads.enqueue(request)
        } else {
            pending = request
            picker.launch(null)
        }
    }
}

@Composable
fun DownloadButton(
    request: DownloadRequest,
    onRequest: (DownloadRequest) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp
) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as PixelTunesApp
    val states by app.downloads.states.collectAsState()
    val state = states[request.id]
    val status = state?.status
    val active = status?.isActive == true

    val tint = when (status) {
        DownloadStatus.COMPLETED -> Pal.Lime
        DownloadStatus.FAILED -> Pal.Red
        DownloadStatus.CANCELLED -> Pal.Orange
        DownloadStatus.QUEUED, DownloadStatus.RESOLVING, DownloadStatus.DOWNLOADING -> Pal.Blue
        null -> Pal.Cream
    }

    val onClick = {
        when {
            active -> app.downloads.cancel(request.id)
            status == DownloadStatus.COMPLETED -> {
                val name = state?.savedName
                Toast.makeText(
                    ctx,
                    "Already downloaded" + (if (name != null) ": $name" else ""),
                    Toast.LENGTH_SHORT
                ).show()
            }
            !isSupportedDownload(request) -> {
                Toast.makeText(ctx, "Only full tracks can be downloaded", Toast.LENGTH_SHORT).show()
            }
            else -> onRequest(request)
        }
    }

    Box(
        modifier
            .size(size)
            .glass(
                PixelShape(3.dp),
                tint = tint,
                alpha = when {
                    active -> 0.24f
                    status == DownloadStatus.COMPLETED -> 0.24f
                    else -> 0.10f
                }
            )
            .tapClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        when (status) {
            DownloadStatus.DOWNLOADING -> {
                val progress = state?.progress
                val label = if (progress != null) {
                    "${(progress * 100).toInt()}%"
                } else {
                    val kb = (state?.bytesDownloaded ?: 0L) / 1024L
                    if (kb > 0L) "${kb}K" else "DL"
                }
                PText(
                    label,
                    size = 9.sp,
                    bold = true,
                    color = Pal.Blue
                )
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.15f))
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress ?: 0f)
                            .height(3.dp)
                            .background(Pal.Blue)
                    )
                }
            }
            DownloadStatus.QUEUED, DownloadStatus.RESOLVING -> PText(
                "...",
                size = 11.sp,
                bold = true,
                color = Pal.Blue
            )
            DownloadStatus.COMPLETED -> GlyphIcon(Ic.Check, size = size * 0.5f, tint = Pal.Lime)
            DownloadStatus.FAILED, DownloadStatus.CANCELLED -> GlyphIcon(
                Ic.Download,
                size = size * 0.5f,
                tint = tint
            )
            null -> GlyphIcon(Ic.Download, size = size * 0.5f, tint = Pal.Cream)
        }
    }
}
