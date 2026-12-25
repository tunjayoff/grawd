package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ApiException
import com.tunjayoff.grawd.data.ChatMatch
import com.tunjayoff.grawd.data.ChatMatchesResponse
import com.tunjayoff.grawd.data.HTTP_NOT_FOUND
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val SEARCH_DEBOUNCE_MS = 250L
private const val FOCUS_DELAY_MS = 120L

/** The search in one chat: what is looked for, and which of the matches is shown. */
@Stable
internal class ChatSearch(initialQuery: String? = null) {
    /** Null while the chat is not searched. */
    var query by mutableStateOf(initialQuery)
        private set
    var matches by mutableStateOf<List<ChatMatch>>(emptyList())
        private set

    /** The older ones of too many matches are missing. */
    var isTruncated by mutableStateOf(false)
        private set
    var isSearching by mutableStateOf(false)
        private set
    var error by mutableStateOf<Throwable?>(null)
        private set
    private var position by mutableIntStateOf(-1)

    val isOpen get() = query != null
    val current: ChatMatch? get() = matches.getOrNull(position)

    /** Counts from the oldest match, like the chat goes. */
    val number get() = position + 1
    val hasOlder get() = position > 0
    val hasNewer get() = position < matches.lastIndex

    /** A workstation from before this search answers that there is no such address. */
    val isUnsupported get() = (error as? ApiException)?.statusCode == HTTP_NOT_FOUND

    fun open() {
        query = ""
    }

    fun close() {
        query = null
        forgetMatches()
    }

    fun type(text: String) {
        query = text
    }

    fun showOlder() {
        if (hasOlder) position--
        error = null
    }

    fun showNewer() {
        if (hasNewer) position++
        error = null
    }

    /** The match is known, but the chat could not be loaded back to it. */
    fun fail(e: Throwable) {
        error = e
    }

    /** Begins with the latest match, which is the closest to where a chat opens. */
    suspend fun run(search: suspend (String) -> ChatMatchesResponse) {
        val wanted = query?.trim().orEmpty()
        if (wanted.isEmpty()) return forgetMatches()
        isSearching = true
        try {
            delay(SEARCH_DEBOUNCE_MS)
            val found = search(wanted)
            matches = found.matches
            isTruncated = found.truncated
            position = matches.lastIndex
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            forgetMatches()
            error = e
        }
        isSearching = false
    }

    private fun forgetMatches() {
        matches = emptyList()
        isTruncated = false
        position = -1
        isSearching = false
        error = null
    }

    companion object {
        /** The matches are looked up again. */
        val Saver = Saver<ChatSearch, String>(save = { it.query }, restore = { ChatSearch(it) })
    }
}

/** Takes the place of the title while the chat is searched. */
@Composable
internal fun ChatSearchBar(search: ChatSearch, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(FOCUS_DELAY_MS) // Until the menu it was opened from is gone
        runCatching { focusRequester.requestFocus() }
    }
    val query = search.query.orEmpty()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(palette.pill)
                    .border(1.dp, palette.border, RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(s.searchInChat, color = palette.textMuted, fontSize = 15.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = search::type,
                        singleLine = true,
                        textStyle = TextStyle(color = palette.textPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(palette.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = s.searchInChat },
                    )
                }
                if (search.isSearching) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = palette.textMuted)
                } else if (search.matches.isNotEmpty()) {
                    Text(
                        text = "${search.number}/${search.matches.size}${if (search.isTruncated) "+" else ""}",
                        fontSize = 13.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else if (query.isNotBlank() && search.error == null) {
                    Text(s.noMatches, fontSize = 13.sp, color = palette.textMuted, maxLines = 1)
                }
            }
            SearchButton(Icons.Rounded.KeyboardArrowUp, s.olderMatch, enabled = search.hasOlder) {
                focusManager.clearFocus()
                search.showOlder()
            }
            SearchButton(Icons.Rounded.KeyboardArrowDown, s.newerMatch, enabled = search.hasNewer) {
                focusManager.clearFocus()
                search.showNewer()
            }
            SearchButton(Icons.Rounded.Close, s.closeSearch, onClick = onClose)
        }
        search.error?.let { error ->
            Text(
                text = if (search.isUnsupported) s.searchUnsupported else s.errorText(error),
                fontSize = 13.sp,
                color = palette.textSecondary,
                modifier = Modifier.padding(start = 16.dp, top = 6.dp),
            )
        }
    }
}

@Composable
private fun SearchButton(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = LocalGrawdPalette.current
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled) palette.textPrimary else palette.textMuted.copy(alpha = 0.5f),
            modifier = Modifier.size(22.dp),
        )
    }
}
