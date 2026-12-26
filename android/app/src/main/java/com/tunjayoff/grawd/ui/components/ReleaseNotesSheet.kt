package com.tunjayoff.grawd.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.tunjayoff.grawd.data.Release
import com.tunjayoff.grawd.ui.theme.AppStrings
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.parseInstant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What is new in [release]. The app does not update itself: that is done from the page on GitHub. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReleaseNotesSheet(
    release: Release,
    currentVersion: String,
    isSkipped: Boolean,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val context = LocalContext.current
    var isBrowserMissing by remember { mutableStateOf(false) }
    val openPage: (String) -> Unit = remember(context) { { url -> isBrowserMissing = !context.openWebPage(url) } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.canvas,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SheetHeader(release.heading())
                Text(
                    text = listOf("v$currentVersion → ${release.tagName}", release.publishDate(s))
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    fontSize = 13.5.sp,
                    color = palette.textSecondary,
                )
            }
            // Only the notes scroll, so that the buttons stay in reach below long ones
            Column(modifier = Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (release.body.isBlank()) {
                    Text(s.noReleaseNotes, fontSize = 14.sp, color = palette.textSecondary)
                } else {
                    MarkdownView(
                        text = release.body,
                        onLinkClick = { target ->
                            // Notes can also name files, which are nowhere on this phone
                            if (target.startsWith("https://") || target.startsWith("http://")) openPage(target)
                        },
                    )
                }
            }
            if (isBrowserMissing) Text(s.noBrowserApp, fontSize = 13.5.sp, color = palette.rose)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(
                    onClick = { openPage(release.htmlUrl) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.canvas),
                ) { Text(s.openOnGitHub, fontWeight = FontWeight.SemiBold) }
                if (isSkipped) {
                    Text(
                        text = s.versionIsSkipped,
                        fontSize = 13.sp,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    )
                } else {
                    TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(s.skipThisVersion, color = palette.textSecondary)
                    }
                }
            }
        }
    }
}

/** The tag, and the name unless it says nothing more. */
private fun Release.heading(): String = when {
    title.isEmpty() -> tagName
    tagName.trimStart('v', 'V') in title -> title
    else -> "$tagName · $title"
}

private fun Release.publishDate(s: AppStrings): String =
    parseInstant(publishedAt)?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofPattern("d MMM yyyy", s.locale)).orEmpty()

/** Returns false when there is no app for it. */
private fun Context.openWebPage(url: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    true
} catch (_: ActivityNotFoundException) {
    false
}
