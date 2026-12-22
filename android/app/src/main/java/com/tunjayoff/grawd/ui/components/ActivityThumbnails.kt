package com.tunjayoff.grawd.ui.components

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tunjayoff.grawd.data.ApiClient
import com.tunjayoff.grawd.data.ApiException
import com.tunjayoff.grawd.data.ToolCallItem
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.util.WeightedLruCache
import com.tunjayoff.grawd.util.decodeScaled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.ByteBuffer

private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif")
private val IMAGE_ARG_KEYS = listOf(
    "Path",
    "path",
    "file_path",
    "filePath",
    "TargetFile",
    "AbsolutePath",
    "outputPath",
    "output_path",
    "ImagePath",
    "imagePath",
    "image_path",
)
private val IMAGE_PATH_REGEX = Regex(
    """(?:file://[^\s"'`)\]>]+|(?:[A-Za-z]:\\|/|~/)[^\s"'`)\]>]+\.(?:png|jpe?g|webp|gif))""",
    RegexOption.IGNORE_CASE,
)

private const val MAX_THUMB_FETCH_BYTES = 12 * 1024 * 1024
private const val MAX_THUMB_DIM_PX = 360
private const val MAX_STRIP_IMAGES = 24
private const val MAX_CACHE_BYTES = 16L * 1024 * 1024
private const val MIN_ENTRY_BYTES = 1024L

/** For a thumbnail that is on screen while the connection is down. */
private const val RETRY_DELAY_MS = 4_000L
private const val MAX_ATTEMPTS_TO_FIND = 8
private const val HTTP_NOT_FOUND = 404

internal fun isImagePath(raw: String): Boolean {
    val clean = raw.trim().removePrefix("file://").substringBefore('#').substringBefore('?')
    val dot = clean.lastIndexOf('.')
    if (dot < 0 || dot == clean.lastIndex) return false
    return clean.substring(dot + 1).lowercase() in IMAGE_EXTS
}

private fun normalizePathCandidate(raw: String): String =
    raw.trim().removePrefix("file://").substringBefore('#')

internal fun extractToolImagePaths(toolCall: ToolCallItem): List<String> {
    val found = LinkedHashSet<String>()

    fun maybeAdd(raw: String?) {
        if (raw.isNullOrBlank()) return
        val candidate = normalizePathCandidate(raw)
        if (candidate.isNotBlank() && isImagePath(candidate)) {
            found.add(candidate)
        }
    }

    for (key in IMAGE_ARG_KEYS) {
        val el = toolCall.args[key] ?: continue
        when (el) {
            is JsonPrimitive -> if (el.isString) maybeAdd(el.content)
            is JsonArray -> el.forEach { item ->
                if (item is JsonPrimitive && item.isString) maybeAdd(item.content)
            }
            else -> Unit
        }
    }

    maybeAdd(toolCall.diff?.path)

    // Generated or inspected image paths returned in tool output (e.g. image-generator)
    if (found.isEmpty() && toolCall.output.isNotBlank()) {
        val shouldScanOutput = toolCall.kind == "read" ||
            toolCall.kind == "agent" ||
            toolCall.name.contains("image", ignoreCase = true) ||
            toolCall.name.contains("read", ignoreCase = true) ||
            toolCall.name.contains("view", ignoreCase = true)
        if (shouldScanOutput) {
            IMAGE_PATH_REGEX.findAll(toolCall.output).take(8).forEach { match ->
                maybeAdd(match.value.trimEnd('.', ',', ';', ':'))
            }
        }
    }

    return found.toList()
}

internal fun extractActivityImages(toolCalls: List<ToolCallItem>): List<String> {
    val out = LinkedHashSet<String>()
    for (tc in toolCalls) {
        for (p in extractToolImagePaths(tc)) {
            out.add(p)
            if (out.size >= MAX_STRIP_IMAGES) return out.toList()
        }
    }
    return out.toList()
}

internal object ActivityThumbnailCache {
    /** [bitmap] is null when a file of this size could not be decoded. */
    private class Entry(val fileSize: Long, val bitmap: ImageBitmap?)

    private val entries = WeightedLruCache<String, Entry>(MAX_CACHE_BYTES) { _, entry ->
        entry.bitmap?.let { it.width * it.height * 4L } ?: MIN_ENTRY_BYTES
    }
    private val fetchGate = Semaphore(permits = 4)

    private fun key(cwd: String, path: String) = "$cwd\u0000$path"

    /** What is known without asking the workstation; the file may have been replaced since. */
    fun peek(cwd: String, path: String): ImageBitmap? = entries[key(cwd, path)]?.bitmap

    /** Agents write to the same path again and again, so the file is only reused while its size is the same. */
    suspend fun load(api: ApiClient, cwd: String, path: String): ImageBitmap? = fetchGate.withPermit {
        val k = key(cwd, path)
        val fileSize = api.getFileMeta(path, cwd).size
        entries[k]?.takeIf { it.fileSize == fileSize }?.let { return@withPermit it.bitmap }
        val bytes = api.readFileBytes(path, cwd, MAX_THUMB_FETCH_BYTES)
        val decoded = decodeScaled(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), MAX_THUMB_DIM_PX)?.asImageBitmap()
        entries[k] = Entry(fileSize, decoded)
        decoded
    }
}

@Composable
fun RemoteImageThumbnail(
    path: String,
    api: ApiClient?,
    cwd: String,
    width: Dp,
    height: Dp,
    cornerRadius: Dp = 10.dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalGrawdPalette.current
    val shape = RoundedCornerShape(cornerRadius)
    var bitmap by remember(path, cwd) { mutableStateOf(ActivityThumbnailCache.peek(cwd, path)) }

    var isUnavailable by remember(path, cwd) { mutableStateOf(false) }
    LaunchedEffect(path, cwd, api) {
        if (api == null) return@LaunchedEffect
        var attemptsToFind = MAX_ATTEMPTS_TO_FIND
        while (true) {
            try {
                bitmap = ActivityThumbnailCache.load(api, cwd, path)
                isUnavailable = bitmap == null
                return@LaunchedEffect
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An agent names a file before it has written it, and a connection comes back; other answers are final
                val isNotFound = e is ApiException && e.statusCode == HTTP_NOT_FOUND
                val isOffline = e is IOException && e !is ApiException
                isUnavailable = !isOffline
                if (!isOffline && !(isNotFound && --attemptsToFind > 0)) return@LaunchedEffect
            }
            delay(RETRY_DELAY_MS)
        }
    }
    // The link in the text still leads to the file, or to the reason why it cannot be shown
    if (isUnavailable) return

    val clickableMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(palette.surfaceSubtle)
            .border(1.dp, palette.border.copy(alpha = 0.85f), shape)
            .then(clickableMod),
    ) {
        bitmap?.let { img ->
            Image(
                bitmap = img,
                contentDescription = path,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun ActivityImageStrip(
    images: List<String>,
    api: ApiClient?,
    cwd: String,
    onOpenImage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(images, key = { it }) { path ->
            RemoteImageThumbnail(
                path = path,
                api = api,
                cwd = cwd,
                width = 104.dp,
                height = 84.dp,
                cornerRadius = 12.dp,
                onClick = { onOpenImage(path) },
            )
        }
    }
}
