package com.tunjayoff.grawd.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Bundle
import android.speech.RecognizerIntent
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ImageAttachmentPayload
import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.data.UnsentDraft
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.decodeScaled
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Large enough to read a screenshot, small enough to send over a mobile connection. */
private const val MAX_UPLOAD_DIM = 1600
private const val THUMBNAIL_DIM = 360

/** Android ends an app that saves more than about half a million characters, all screens together. */
internal const val MAX_SAVED_DRAFT_CHARS = 50_000

/** What the user is about to send. Only [ChatComposer] reads it, so that typing does not recompose the messages. */
@Stable
class ChatDraft(initialText: String = "", private var returned: UnsentDraft? = null) {
    val text = TextFieldState(initialText)
    var images by mutableStateOf<List<ImageAttachmentPayload>>(emptyList())

    /** The id of the prompt that came back, as long as this is still the same prompt. */
    fun clientIdFor(text: String, images: List<ImageAttachmentPayload>): String? =
        returned?.takeIf { it.text == text.trim() && it.images == images }?.clientId

    /** Puts prompts that were not sent before what has been typed since. */
    fun putBack(unsent: List<UnsentDraft>) {
        if (unsent.isEmpty()) return
        val texts = unsent.map { it.text } + text.text.toString()
        text.setTextAndPlaceCursorAtEnd(texts.filter { it.isNotBlank() }.joinToString("\n"))
        images = unsent.flatMap { it.images } + images
        returned = unsent.singleOrNull()
    }

    fun append(spoken: String) {
        val current = text.text.toString()
        text.setTextAndPlaceCursorAtEnd(if (current.isBlank()) spoken else "$current $spoken")
    }

    fun clear() {
        text.clearText()
        images = emptyList()
        returned = null
    }
}

/** Keeps what has been typed when the screen is rotated, and the text of it also when Android ends the process. */
internal class ChatDrafts(state: SavedStateHandle) : ViewModel() {
    private val drafts = HashMap<String, ChatDraft>()

    init {
        val saved = state.get<Bundle>(KEY)
        for (sessionId in saved?.keySet().orEmpty()) {
            val (text, clientId) = saved?.getStringArray(sessionId) ?: continue
            drafts[sessionId] = ChatDraft(text, UnsentDraft(sessionId, text.trim(), emptyList(), clientId))
        }
        state.setSavedStateProvider(KEY) { save() }
    }

    fun of(sessionId: String): ChatDraft = drafts.getOrPut(sessionId) { ChatDraft() }

    private fun save() = Bundle().apply {
        var left = MAX_SAVED_DRAFT_CHARS
        for ((sessionId, draft) in drafts) {
            val text = draft.text.text.toString()
            if (text.isBlank() || text.length > left) continue
            left -= text.length
            // Images are too large for this, and without them it is another prompt
            val clientId = if (draft.images.isEmpty()) draft.clientIdFor(text, emptyList()) else null
            putStringArray(sessionId, arrayOf(text, clientId))
        }
    }

    private companion object {
        const val KEY = "drafts"
    }
}

/** Returns what opens the photo picker. Remember it outside the composer, which may be gone when the photo arrives. */
@Composable
internal fun rememberPhotoAttacher(draft: ChatDraft): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            encodeForUpload(ImageDecoder.createSource(resolver, uri))?.let { draft.images += it }
        }
    }
    return remember(picker) {
        { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    }
}

/** Listens in the language chosen in the settings; without a choice the speech app uses that of the phone. */
internal fun speechIntent(language: AppLanguage): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .apply { if (language != AppLanguage.SYSTEM) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.key) }

/** Returns what starts voice input. */
@Composable
internal fun rememberDictation(draft: ChatDraft, language: AppLanguage): () -> Unit {
    val context = LocalContext.current
    val s = LocalStrings.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) draft.append(spoken)
        }
    }
    return remember(launcher, context, s, language) {
        {
            try {
                launcher.launch(speechIntent(language))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, s.noSpeechApp, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** Takes images pasted from the keyboard or the clipboard. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberImageReceiver(draft: ChatDraft): ReceiveContentListener {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    return remember(resolver, draft) {
        ReceiveContentListener { content ->
            if (!content.hasMediaType(MediaType.Image)) return@ReceiveContentListener content
            // The keyboard's permission ends with this call. A stream that is open by then can still be read
            val streams = mutableListOf<InputStream>()
            val remaining = content.consume { item ->
                item.uri?.let { uri -> runCatching { resolver.openInputStream(uri) }.getOrNull()?.let(streams::add) }
                item.uri != null
            }
            scope.launch {
                for (stream in streams) {
                    val bytes = withContext(Dispatchers.IO) { runCatching { stream.use { it.readBytes() } }.getOrNull() }
                    if (bytes == null || bytes.isEmpty()) continue
                    encodeForUpload(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))?.let { draft.images += it }
                }
            }
            remaining
        }
    }
}

private suspend fun encodeForUpload(source: ImageDecoder.Source): ImageAttachmentPayload? {
    val bitmap = decodeScaled(source, MAX_UPLOAD_DIM) ?: return null
    return withContext(Dispatchers.Default) {
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        ImageAttachmentPayload(data = Base64.encodeToString(jpeg, Base64.NO_WRAP), mimeType = "image/jpeg")
    }
}

@Composable
private fun rememberThumbnail(image: ImageAttachmentPayload): ImageBitmap? =
    produceState<ImageBitmap?>(initialValue = null, image) {
        val bytes = withContext(Dispatchers.Default) { Base64.decode(image.data, Base64.DEFAULT) }
        value = decodeScaled(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), THUMBNAIL_DIM)?.asImageBitmap()
    }.value

/** The part after the slash, as long as the text is nothing but the beginning of a command. */
internal fun slashQuery(text: CharSequence): String? =
    if (text.startsWith("/") && text.none { it == ' ' || it == '\n' }) text.substring(1).lowercase() else null

/** The commands that the phone answers with a sheet of its own: agy would only open a panel in the terminal for them. */
internal enum class SheetCommand(val command: String) {
    MODEL("/model"),
    MODE("/mode"),
    USAGE("/usage"),
    DIFF("/diff"),
    TASKS("/tasks"),
    AGENTS("/agents"),
    ARTIFACT("/artifact"),
}

/** Only the command on its own: with an argument, like "/model <id>", it is up to agy. */
internal fun sheetCommand(text: String): SheetCommand? =
    SheetCommand.entries.firstOrNull { it.command.equals(text.trim(), ignoreCase = true) }

/** Commands that begin with the query first, then those that contain it, then those that only mention it. */
internal fun matchCommands(query: String, commands: List<SlashCommandInfo>): List<SlashCommandInfo> {
    if (query.isEmpty()) return commands
    val (byName, others) = commands.partition { query in it.name.lowercase() }
    val (byPrefix, byInfix) = byName.partition { it.name.lowercase().startsWith(query) }
    return byPrefix + byInfix + others.filter { query in it.description.lowercase() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatComposer(
    draft: ChatDraft,
    commands: List<SlashCommandInfo>,
    isRunning: Boolean,
    modeId: String,
    modelLabel: String,
    effortLabel: String,
    onAttach: () -> Unit,
    onDictate: () -> Unit,
    onPickMode: () -> Unit,
    onPickModel: () -> Unit,
    onStop: () -> Unit,
    onSend: (text: String, images: List<ImageAttachmentPayload>, clientId: String?) -> Unit,
    onOpenSheet: ((SheetCommand) -> Unit)? = null,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val receiveContentListener = rememberImageReceiver(draft)
    val canSend by remember(draft) { derivedStateOf { draft.text.text.isNotBlank() || draft.images.isNotEmpty() } }
    val query by remember(draft) { derivedStateOf { slashQuery(draft.text.text) } }
    val slashMatches = remember(query, commands, s) {
        // The names are list keys, and a live update may contain the same command twice
        query?.let { matchCommands(it, commands.ifEmpty { s.fallbackCommands }).distinctBy(SlashCommandInfo::name) }.orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .imePadding()
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Slash command floating popup (scrollable full command & skill catalog)
        if (slashMatches.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(vertical = 4.dp),
            ) {
                items(slashMatches, key = { it.name }) { cmd ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val sheet = sheetCommand("/${cmd.name}")
                                if (sheet != null && onOpenSheet != null) {
                                    draft.text.clearText()
                                    onOpenSheet(sheet)
                                } else {
                                    draft.text.setTextAndPlaceCursorAtEnd("/${cmd.name} ")
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "/${cmd.name}",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = palette.accent,
                            maxLines = 1,
                        )
                        if (cmd.description.isNotBlank()) {
                            Text(
                                text = cmd.description,
                                fontSize = 13.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // Solid capsule composer with native clipboard/Gboard image paste support
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(24.dp))
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (draft.images.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    draft.images.forEachIndexed { idx, img ->
                        val thumbBitmap = rememberThumbnail(img)
                        Box(modifier = Modifier.size(60.dp)) {
                            if (thumbBitmap != null) {
                                Image(
                                    bitmap = thumbBitmap,
                                    contentDescription = s.attachedImage(idx + 1),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(1.dp, palette.border, RoundedCornerShape(12.dp)),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(palette.pill),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Image, contentDescription = null, tint = palette.accent, modifier = Modifier.size(20.dp))
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(palette.chrome.copy(alpha = 0.85f))
                                    .clickable { draft.images = draft.images.filterIndexed { i, _ -> i != idx } },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = s.removeImage,
                                    tint = palette.textPrimary,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Borderless input with ReceiveContentListener for Gboard/Clipboard image paste
            BasicTextField(
                state = draft.text,
                textStyle = TextStyle(color = palette.textPrimary, fontSize = 16.sp, lineHeight = 22.sp),
                cursorBrush = SolidColor(palette.accent),
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 6),
                decorator = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    ) {
                        if (draft.text.text.isEmpty()) {
                            Text(
                                text = s.typeSlashForCommands,
                                color = palette.textMuted,
                                fontSize = 16.sp,
                            )
                        }
                        innerTextField()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .contentReceiver(receiveContentListener),
            )

            // Inline controls row inside capsule
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Attach photo
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(palette.pill)
                        .clickable(onClick = onAttach),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = s.attachImage, tint = palette.textPrimary, modifier = Modifier.size(20.dp))
                }

                // Execution mode button
                val modeIcon = when (modeId) {
                    "bypass", "auto", "accept-edits" -> Icons.Rounded.WarningAmber
                    "plan" -> Icons.Rounded.AutoAwesome
                    else -> Icons.Rounded.Shield
                }
                val modeTint = when (modeId) {
                    "bypass" -> palette.amber
                    "auto", "accept-edits" -> palette.emerald
                    "plan" -> palette.accent
                    else -> palette.textSecondary
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(palette.pill)
                        .clickable(onClick = onPickMode),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(modeIcon, contentDescription = s.executionMode, tint = modeTint, modifier = Modifier.size(19.dp))
                }

                // Model + Effort pill. It only gets what the buttons leave over, or a long name would push Send out
                Box(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(19.dp))
                            .background(palette.pill)
                            .clickable(onClick = onPickModel)
                            .padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = modelLabel,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (effortLabel.isNotBlank()) {
                            Text(
                                text = s.effortLabel(effortLabel),
                                fontSize = 13.5.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                }

                // Voice dictation
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(palette.pill)
                        .clickable(onClick = onDictate),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = s.voiceInput, tint = palette.textSecondary, modifier = Modifier.size(19.dp))
                }

                // Single action button: typing turns Stop cleanly into Send/Queue arrow
                if (isRunning && !canSend) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(palette.rose)
                            .clickable(onClick = onStop),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = s.stop, tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (canSend) palette.textPrimary else palette.pill)
                            .clickable(enabled = canSend) {
                                val text = draft.text.text.toString()
                                val images = draft.images
                                val clientId = draft.clientIdFor(text, images)
                                val sheet = if (images.isEmpty()) sheetCommand(text) else null
                                draft.clear()
                                if (sheet != null && onOpenSheet != null) onOpenSheet(sheet) else onSend(text, images, clientId)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowUpward,
                            contentDescription = if (isRunning) s.queueMessage else s.send,
                            tint = if (canSend) palette.chrome else palette.textMuted,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
        }
    }
}
