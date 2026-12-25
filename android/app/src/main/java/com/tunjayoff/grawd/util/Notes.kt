package com.tunjayoff.grawd.util

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shows a line that needs no answer, whichever thread the news arrived on. */
internal suspend fun Context.showNote(text: String) = withContext(Dispatchers.Main) {
    Toast.makeText(this@showNote, text, Toast.LENGTH_LONG).show()
}
