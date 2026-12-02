package com.feiji.bulletnotes.ui

import android.net.Uri
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.feiji.bulletnotes.data.NoteImageAttachment
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.data.NoteVideoStore
import com.feiji.bulletnotes.data.WifiAutoSyncManager
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme

/**
 * 极简线性「插入视频」图标：统一采用 24x24 坐标系与闹钟、图片、收起图标保持完全一致的尺寸、线宽与视觉重心。
 */
@Composable
fun InsertVideoIcon(
    color: Color,
    strokeWidthDp: Float = 1.75f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val inset = 3.5f * scale
        val boxSide = 17.0f * scale

        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(boxSide, boxSide),
            cornerRadius = CornerRadius(3.2f * scale, 3.2f * scale),
            style = stroke
        )
        val play = Path().apply {
            moveTo(10.0f * scale, 8.6f * scale)
            lineTo(15.8f * scale, 12.0f * scale)
            lineTo(10.0f * scale, 15.4f * scale)
            close()
        }
        drawPath(path = play, color = color, style = stroke)
    }
}

/**
 * 微信朋友圈风格单视频封面卡片（供展开浏览态与编辑态复用）：
 * - 按原视频横竖屏比例自适应尺寸；
 * - 中央展示半透明圆形播放按钮，右下角展示视频时长；
 * - 编辑态支持点击播放与右上角 × 删除。
 */
@Composable
fun VideoAttachmentCard(
    attachment: NoteImageAttachment,
    modifier: Modifier = Modifier,
    compactEditMode: Boolean = false,
    onClick: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val imageRevision by NoteImageStore.imageRevision.collectAsState()
    val videoRevision by NoteVideoStore.videoRevision.collectAsState()
    val wifiSyncProgress by WifiAutoSyncManager.videoSyncProgress.collectAsState()
    val coverFilename = attachment.cover
    val hasLocalVideoFile = remember(attachment.file, videoRevision) {
        NoteVideoStore.resolveSafeVideoFile(context, attachment.file)
            ?.let { it.isFile && it.length() > 0L } == true
    }
    val activeDownloadProgress = wifiSyncProgress
        ?.takeIf { !it.isUploading && it.filename == attachment.file }
        ?.progress

    var coverBitmap by remember(coverFilename) {
        mutableStateOf(
            coverFilename?.let {
                NoteImageStore.getCachedBitmap(it, 1080)
                    ?: NoteImageStore.getCachedBitmap(it, 360)
            }
        )
    }

    LaunchedEffect(coverFilename, imageRevision, videoRevision) {
        if (!coverFilename.isNullOrBlank()) {
            coverBitmap = NoteImageStore.loadBitmap(context, coverFilename, maxDimPx = 1080)
        } else {
            coverBitmap = null
        }
    }

    val currentBitmap = coverBitmap?.takeIf { !it.isRecycled }
    val rawRatio = when {
        attachment.width != null && attachment.height != null && attachment.height > 0 ->
            attachment.width.toFloat() / attachment.height.toFloat()
        currentBitmap != null && currentBitmap.height > 0 ->
            currentBitmap.width.toFloat() / currentBitmap.height.toFloat()
        else -> 16f / 9f
    }
    val ratio = rawRatio.coerceIn(0.5f, 1.95f)

    val sizeModifier = if (compactEditMode) {
        if (ratio >= 1f) {
            Modifier
                .fillMaxWidth(0.76f)
                .heightIn(max = 176.dp)
                .aspectRatio(ratio, matchHeightConstraintsFirst = false)
        } else {
            Modifier
                .widthIn(max = 148.dp)
                .heightIn(max = 196.dp)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
        }
    } else {
        if (ratio >= 1f) {
            Modifier
                .fillMaxWidth(0.86f)
                .heightIn(max = 228.dp)
                .aspectRatio(ratio, matchHeightConstraintsFirst = false)
        } else {
            Modifier
                .widthIn(max = 192.dp)
                .heightIn(max = 250.dp)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
        }
    }

    val isEInk = LocalIsEInkTheme.current
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val placeholderBg = if (isEInk) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val durationLabel = remember(attachment.durationMs) {
        NoteVideoStore.formatDuration(attachment.durationMs)
    }

    Box(
        modifier = modifier
            .then(sizeModifier)
            .clip(RoundedCornerShape(8.dp))
            .background(placeholderBg)
            .border(if (isEInk) 1.dp else 0.5.dp, borderColor, RoundedCornerShape(8.dp))
            .then(
                if (onClick != null) {
                    Modifier
                        .focusProperties { canFocus = false }
                        .clickable(onClick = onClick)
                } else {
                    Modifier
                }
            )
    ) {
        if (currentBitmap != null) {
            Image(
                bitmap = currentBitmap.asImageBitmap(),
                contentDescription = NoteImageStore.displayLabelWithoutExt(attachment.name),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // 轻微暗幕提升白色播放图标和时长角标可读性
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.16f))
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
            )
        }

        // 中央圆形半透明播放按钮（仿微信朋友圈）
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.48f))
                .border(1.dp, Color.White.copy(alpha = 0.78f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(18.dp)) {
                val triangle = Path().apply {
                    moveTo(size.width * 0.26f, size.height * 0.14f)
                    lineTo(size.width * 0.88f, size.height * 0.50f)
                    lineTo(size.width * 0.26f, size.height * 0.86f)
                    close()
                }
                drawPath(path = triangle, color = Color.White)
            }
        }

        // 左下角跨设备同步状态角标（仅当视频正在局域网接收或尚未同步到本机时显示）
        if (activeDownloadProgress != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "同步中 $activeDownloadProgress%",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        } else if (!hasLocalVideoFile) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.56f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "待同步",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }

        // 右下角时长角标
        if (attachment.durationMs != null && attachment.durationMs > 0L) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.54f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = durationLabel,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }

        // 编辑态右上角 × 删除按钮
        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f))
                    .focusProperties { canFocus = false }
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(8.dp)) {
                    val sw = 1.5.dp.toPx()
                    drawLine(
                        color = Color.White,
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(size.width, 0f),
                        end = Offset(0f, size.height),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

/**
 * 编辑态视频压缩进度条：非阻塞显示，支持随时取消压缩且不抢占输入框焦点。
 */
@Composable
fun VideoCompressionProgressBanner(
    progress: Int,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isEInk = LocalIsEInkTheme.current
    val clamped = progress.coerceIn(0, 100)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isEInk) MaterialTheme.colorScheme.surface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
            )
            .border(
                width = if (isEInk) 1.dp else 0.5.dp,
                color = if (isEInk) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (clamped < 12) {
                    "正在读取视频… $clamped%"
                } else {
                    "正在压缩视频… $clamped%"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "取消",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .focusProperties { canFocus = false }
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { clamped / 100f },
            color = MaterialTheme.colorScheme.primary,
            trackColor = if (isEInk) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isEInk) 4.dp else 3.dp)
                .clip(RoundedCornerShape(2.dp))
                .then(
                    if (isEInk) Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp))
                    else Modifier
                )
        )
    }
}

/**
 * 全屏视频播放弹窗（基于 Jetpack Media3 ExoPlayer）：
 * - 支持系统控制器播放/暂停、进度条拖动、静音切换；
 * - 切后台自动暂停，关闭弹窗立即释放播放器与音频焦点，防止后台漏音或解码器泄漏。
 */
@OptIn(UnstableApi::class)
@Composable
fun FullscreenVideoPlayerDialog(
    attachment: NoteImageAttachment,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val videoRevision by NoteVideoStore.videoRevision.collectAsState()
    val wifiSyncProgress by WifiAutoSyncManager.videoSyncProgress.collectAsState()
    val videoFile = remember(attachment.file, videoRevision) {
        NoteVideoStore.resolveSafeVideoFile(context, attachment.file)
            ?.takeIf { it.isFile && it.length() > 0L }
    }
    val activeDownloadProgress = wifiSyncProgress
        ?.takeIf { !it.isUploading && it.filename == attachment.file }
        ?.progress

    var isMuted by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (videoFile != null) {
                val exoPlayer = remember(videoFile.absolutePath) {
                    val audioAttrs = AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build()
                    ExoPlayer.Builder(context)
                        .setAudioAttributes(audioAttrs, true)
                        .setHandleAudioBecomingNoisy(true)
                        .build()
                        .apply {
                            setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                            repeatMode = Player.REPEAT_MODE_OFF
                            prepare()
                            playWhenReady = true
                        }
                }

                LaunchedEffect(exoPlayer, isMuted) {
                    exoPlayer.volume = if (isMuted) 0f else 1f
                }

                DisposableEffect(lifecycleOwner, exoPlayer) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                            exoPlayer.pause()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        runCatching { exoPlayer.release() }
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            useController = true
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShowNextButton(false)
                            setShowPreviousButton(false)
                            setBackgroundColor(android.graphics.Color.BLACK)
                            player = exoPlayer
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (activeDownloadProgress != null) {
                        Text(
                            text = "正在从局域网设备同步视频… $activeDownloadProgress%",
                            color = Color.White.copy(alpha = 0.92f),
                            style = MaterialTheme.typography.titleSmall
                        )
                        LinearProgressIndicator(
                            progress = { activeDownloadProgress.coerceIn(0, 100) / 100f },
                            modifier = Modifier
                                .width(200.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                        )
                        Text(
                            text = "同步完成后将自动开始播放",
                            color = Color.White.copy(alpha = 0.6f),
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        Text(
                            text = "视频文件未在本机",
                            color = Color.White.copy(alpha = 0.9f),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "请保持两台设备处于同一 Wi-Fi 下自动同步，或从本地备份目录的「视频/」恢复",
                            color = Color.White.copy(alpha = 0.6f),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // 顶部极简标题栏：可读文件名 + 静音切换 + 关闭按钮
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = NoteImageStore.displayLabelWithoutExt(attachment.name),
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (attachment.durationMs != null && attachment.durationMs > 0L) {
                        Text(
                            text = NoteVideoStore.formatDuration(attachment.durationMs),
                            color = Color.White.copy(alpha = 0.56f),
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }
                if (videoFile != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable { isMuted = !isMuted }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isMuted) "已静音" else "声音开",
                            color = Color.White,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(14.dp)) {
                        val sw = 1.8.dp.toPx()
                        drawLine(
                            color = Color.White,
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height),
                            strokeWidth = sw,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = Color.White,
                            start = Offset(size.width, 0f),
                            end = Offset(0f, size.height),
                            strokeWidth = sw,
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }
    }
}
