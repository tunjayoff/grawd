package com.tunjayoff.grawd.ui.components

import android.graphics.ImageDecoder
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ApiClient
import com.tunjayoff.grawd.data.DirectoryEntryInfo
import com.tunjayoff.grawd.data.FileMetaResponse
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.RemoteMediaSource
import com.tunjayoff.grawd.ui.theme.GrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.decodeScaled
import com.tunjayoff.grawd.util.pathName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilePreviewSheet(
    repo: GrawdRepository,
    filePath: String,
    cwd: String,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    // From what was opened first to what is shown now
    var pathStack by remember(filePath) { mutableStateOf(listOf(filePath)) }
    val currentPath = pathStack.last()
    val listStates = remember(filePath) { HashMap<String, LazyListState>() }

    var meta by remember(currentPath) { mutableStateOf<FileMetaResponse?>(null) }
    var preview by remember(currentPath) { mutableStateOf<FilePreview?>(null) }
    var loading by remember(currentPath) { mutableStateOf(true) }
    var error by remember(currentPath) { mutableStateOf<String?>(null) }

    LaunchedEffect(currentPath, cwd, palette) {
        loading = true
        error = null
        runCatching {
            val info = repo.api.getFileMeta(currentPath, cwd)
            meta = info
            preview = when {
                info.kind == "text" -> loadText(repo.api, currentPath, cwd, palette.takeIf { info.ext == ".md" })
                // A part of an image cannot be decoded, so there is no point in loading a larger one
                info.kind == "image" && info.size <= MAX_IMAGE_BYTES -> loadImage(repo.api, currentPath, cwd)
                else -> null
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            error = s.errorText(e)
        }
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
        dragHandle = null,
        // The sheet would take Back for itself and close from inside a folder as well
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        val goBack = { if (pathStack.size > 1) pathStack = pathStack.dropLast(1) }
        BackHandler {
            if (pathStack.size > 1) goBack()
            else scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (pathStack.size > 1) {
                    IconButton(onClick = goBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = s.back, tint = palette.textSecondary, modifier = Modifier.size(20.dp))
                    }
                }
                Icon(kindIcon(meta?.kind), contentDescription = null, tint = palette.accent, modifier = Modifier.size(22.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = meta?.name ?: currentPath.substringBefore('#').pathName(),
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    meta?.let { m ->
                        Text(
                            text = if (m.kind == KIND_DIRECTORY) s.itemCount(m.entries.size, isCut = m.truncated) else describeFile(m.size, m.ext, m.kind),
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = s.close, tint = palette.textPrimary)
                }
            }

            when {
                loading -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp)
                    }
                }

                error != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.rose.copy(alpha = 0.14f))
                            .padding(14.dp),
                    ) {
                        Text(error ?: s.errorLabel, color = palette.rose, fontSize = 14.sp)
                    }
                }

                meta?.kind == KIND_DIRECTORY -> FolderListing(
                    entries = meta?.entries.orEmpty(),
                    isCut = meta?.truncated == true,
                    listState = listStates.getOrPut(currentPath) { LazyListState() },
                    // The second tap of two arrives when the first has already led on
                    onOpen = { path -> if (pathStack.last() == currentPath) pathStack = pathStack + path },
                )

                meta?.kind == "audio" -> {
                    AudioPlayerCard(rememberRemoteMediaSource(repo.api, currentPath, cwd, meta?.size ?: 0))
                }

                meta?.kind == "video" -> {
                    VideoPlayerCard(rememberRemoteMediaSource(repo.api, currentPath, cwd, meta?.size ?: 0))
                }

                else -> when (val content = preview) {
                    is FilePreview.Picture -> ZoomableImageCard(content.bitmap)
                    is FilePreview.Text -> TextFileViewer(content)
                    null -> Text(
                        text = s.previewUnsupported(meta?.ext ?: "?", formatFileSize(meta?.size ?: 0)),
                        color = palette.textSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderListing(entries: List<DirectoryEntryInfo>, isCut: Boolean, listState: LazyListState, onOpen: (path: String) -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    if (entries.isEmpty()) {
        Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
            Text(s.emptyFolder, color = palette.textSecondary, fontSize = 14.sp)
        }
        return
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
        items(entries) { entry -> FolderEntryRow(entry, onClick = { onOpen(entry.path) }) }
        if (isCut) {
            item {
                Text(
                    text = s.folderIsCut(entries.size),
                    fontSize = 12.5.sp,
                    color = palette.textMuted,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun FolderEntryRow(entry: DirectoryEntryInfo, onClick: () -> Unit) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = kindIcon(if (entry.isDirectory) KIND_DIRECTORY else entry.kind),
            contentDescription = if (entry.isDirectory) LocalStrings.current.folder else null,
            tint = if (entry.isDirectory) palette.accent else palette.textSecondary,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.name, fontSize = 14.5.sp, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            if (!entry.isDirectory) {
                Text(describeFile(entry.size, entry.ext, entry.kind), fontSize = 12.sp, color = palette.textSecondary)
            }
        }
    }
}

private const val KIND_DIRECTORY = "directory"

private fun kindIcon(kind: String?): ImageVector = when (kind) {
    KIND_DIRECTORY -> Icons.Rounded.Folder
    "audio" -> Icons.Rounded.AudioFile
    "video" -> Icons.Rounded.VideoFile
    "image" -> Icons.Rounded.Image
    else -> Icons.Rounded.Description
}

private fun describeFile(size: Long, ext: String, kind: String): String =
    "${formatFileSize(size)} · ${ext.removePrefix(".").uppercase().ifBlank { kind }}"

private const val MAX_TEXT_BYTES = 512 * 1024
private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024

/** Enough to zoom in, without the 200 MB a 50 MP photo takes up at its full size. */
private const val MAX_IMAGE_DIM = 2560

private sealed interface FilePreview {
    /** Null when the image cannot be decoded. */
    class Picture(val bitmap: ImageBitmap?) : FilePreview

    /** [markdown] replaces [code] for files that are meant to be read formatted. */
    class Text(val raw: String, val code: CodeLines?, val markdown: List<RenderedMdBlock>?) : FilePreview
}

private suspend fun loadImage(api: ApiClient, path: String, cwd: String): FilePreview {
    val bytes = api.readFileBytes(path, cwd, MAX_IMAGE_BYTES)
    return FilePreview.Picture(decodeScaled(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), MAX_IMAGE_DIM)?.asImageBitmap())
}

/** Pass the palette of the theme for Markdown files. */
private suspend fun loadText(api: ApiClient, path: String, cwd: String, markdownPalette: GrawdPalette?): FilePreview {
    val bytes = api.readFileBytes(path, cwd, MAX_TEXT_BYTES)
    return withContext(Dispatchers.Default) {
        val text = bytes.decodeToString()
        val markdown = markdownPalette?.let { MarkdownCache.getOrRender(text, it) }
        FilePreview.Text(text, if (markdown == null) CodeLines(text) else null, markdown)
    }
}

@Composable
private fun rememberRemoteMediaSource(api: ApiClient, path: String, cwd: String, size: Long): RemoteMediaSource =
    remember(api, path, cwd, size) { RemoteMediaSource(api, path, cwd, size) }

@Composable
private fun AudioPlayerCard(source: RemoteMediaSource) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    var isPrepared by remember(source) { mutableStateOf(false) }
    var isPlaying by remember(source) { mutableStateOf(false) }
    var durationMs by remember(source) { mutableIntStateOf(0) }
    var positionMs by remember(source) { mutableIntStateOf(0) }
    var playerError by remember(source) { mutableStateOf<String?>(null) }

    val mediaPlayer = remember(source) { MediaPlayer() }

    DisposableEffect(source) {
        try {
            mediaPlayer.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            mediaPlayer.setDataSource(source)
            mediaPlayer.setOnPreparedListener { mp ->
                durationMs = mp.duration.coerceAtLeast(1)
                isPrepared = true
                mp.start()
                isPlaying = true
            }
            mediaPlayer.setOnCompletionListener {
                isPlaying = false
                positionMs = durationMs
            }
            mediaPlayer.setOnErrorListener { _, what, extra ->
                playerError = s.audioPlaybackError(what, extra)
                isPlaying = false
                true
            }
            mediaPlayer.prepareAsync()
        } catch (e: Exception) {
            playerError = e.message ?: s.couldNotStartAudio
        }

        onDispose {
            source.close() // Unblocks a pending read, which release() would otherwise wait for
            mediaPlayer.release()
        }
    }

    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            runCatching { positionMs = mediaPlayer.currentPosition }
            delay(250)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (playerError != null) {
            Text(playerError!!, color = palette.rose, fontSize = 13.5.sp)
        } else if (!isPrepared) {
            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
            Text(s.bufferingAudio, fontSize = 13.sp, color = palette.textSecondary)
        } else {
            Slider(
                value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat().coerceAtLeast(1f)),
                onValueChange = { pos ->
                    positionMs = pos.toInt()
                    runCatching { mediaPlayer.seekTo(pos.toInt()) }
                },
                valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                colors = SliderDefaults.colors(
                    thumbColor = palette.accent,
                    activeTrackColor = palette.accent,
                    inactiveTrackColor = palette.surfaceSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(formatDuration(positionMs), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = palette.textSecondary)
                Text(formatDuration(durationMs), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = palette.textSecondary)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                IconButton(onClick = {
                    val target = (positionMs - 10_000).coerceAtLeast(0)
                    positionMs = target
                    runCatching { mediaPlayer.seekTo(target) }
                }) {
                    Icon(Icons.Rounded.Replay10, contentDescription = s.back10s, tint = palette.textPrimary, modifier = Modifier.size(28.dp))
                }
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(palette.accent)
                        .clickable {
                            runCatching {
                                if (mediaPlayer.isPlaying) {
                                    mediaPlayer.pause()
                                    isPlaying = false
                                } else {
                                    mediaPlayer.start()
                                    isPlaying = true
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) s.pause else s.play,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(onClick = {
                    val target = (positionMs + 10_000).coerceAtMost(durationMs)
                    positionMs = target
                    runCatching { mediaPlayer.seekTo(target) }
                }) {
                    Icon(Icons.Rounded.Forward10, contentDescription = s.forward10s, tint = palette.textPrimary, modifier = Modifier.size(28.dp))
                }
            }
        }
    }
}

@Composable
private fun ZoomableImageCard(bitmap: ImageBitmap?) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    if (bitmap == null) {
        Text(s.couldNotDecodeImage, color = palette.rose, fontSize = 14.sp)
        return
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp, max = 460.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.codeBg)
            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = s.previewImage,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
        )
    }
}

@Composable
private fun TextFileViewer(content: FilePreview.Text) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.pill)
                    .clickable {
                        clipboard.setText(AnnotatedString(content.raw))
                        copied = true
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) palette.emerald else palette.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
                Text(if (copied) s.copied else s.copy, fontSize = 12.5.sp, color = palette.textPrimary)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = 460.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.codeBg)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
        ) {
            when {
                content.markdown != null -> MarkdownFile(content.markdown)
                content.code != null -> {
                    val panel = rememberCodePanel(content.code)
                    LazyColumn(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp)) { codeLines(panel, key = "file") }
                }
            }
        }
    }
}

@Composable
private fun MarkdownFile(blocks: List<RenderedMdBlock>) {
    MarkdownLinks(onLinkClick = {}) {
        SelectionContainer {
            LazyColumn(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(blocks) { MarkdownBlock(it) }
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1_048_576 -> "${String.format("%.1f", bytes / 1_048_576.0)} MB"
    bytes >= 1024 -> "${String.format("%.1f", bytes / 1024.0)} KB"
    else -> "$bytes B"
}

private fun formatDuration(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%02d:%02d".format(min, sec)
}
