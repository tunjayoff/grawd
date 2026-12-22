package com.tunjayoff.grawd.ui.components

import com.tunjayoff.grawd.data.ToolCallItem
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityThumbnailsTest {

    @Test
    fun recognizesSupportedImageExtensionsAndIgnoresCodeFiles() {
        assertTrue(isImagePath("/tmp/contact-sheet-1.jpg"))
        assertTrue(isImagePath("file:///home/me/frame.PNG#L1"))
        assertTrue(isImagePath("""C:\Users\me\render.webp"""))
        assertFalse(isImagePath("/home/me/ChatScreen.kt"))
        assertFalse(isImagePath("/home/me/README.md"))
    }

    @Test
    fun extractsDeduplicatedImagesFromReadAndGeneratedTools() {
        val tools = listOf(
            ToolCallItem(
                id = "1",
                name = "read_file",
                kind = "read",
                title = "Read contact-sheet-1.jpg",
                args = mapOf("Path" to JsonPrimitive("/work/contact-sheet-1.jpg")),
            ),
            ToolCallItem(
                id = "2",
                name = "read_file",
                kind = "read",
                title = "Read notes.md",
                args = mapOf("Path" to JsonPrimitive("/work/notes.md")),
            ),
            ToolCallItem(
                id = "3",
                name = "read_file",
                kind = "read",
                title = "Read contact-sheet-1.jpg",
                args = mapOf("Path" to JsonPrimitive("/work/contact-sheet-1.jpg")),
            ),
            ToolCallItem(
                id = "4",
                name = "image-generator",
                kind = "agent",
                title = "Generate cover",
                output = "Saved to /work/cover_01.png and /work/cover_02.webp.",
            ),
        )

        assertEquals(
            listOf("/work/contact-sheet-1.jpg", "/work/cover_01.png", "/work/cover_02.webp"),
            extractActivityImages(tools),
        )
    }
}
