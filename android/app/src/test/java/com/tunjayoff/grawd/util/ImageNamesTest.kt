package com.tunjayoff.grawd.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageNamesTest {
    // The same cases as in image-names.test.js
    private val names = mapOf(
        "IMG_1234.jpg" to "IMG_1234.jpg",
        "Ekran görüntüsü 2026 (1).png" to "Ekran görüntüsü 2026 (1).png",
        "/sdcard/DCIM/a.jpg" to "a.jpg",
        "C:\\Users\\me\\b.jpg" to "b.jpg",
        "../../etc/passwd" to "passwd",
        "/clear" to "clear",
        "!rm -rf ~" to "rm -rf ~",
        "@secret.txt" to "secret.txt",
        " ! @!@ x.jpg" to "x.jpg",
        "photo @secret.txt" to "photo secret.txt",
        "a (@b).jpg" to "a (b).jpg",
        "a-@b@@c.jpg" to "a-b@c.jpg",
        "icon@2x.png" to "icon@2x.png",
        "a\u200b\n\t@b\r.jpg" to "a b .jpg",
        "\u001b[201~\rx.jpg" to "[201~ x.jpg",
        "\u202egpj.exe" to "gpj.exe",
        "half\ud83d.jpg" to "half.jpg",
        "😀.jpg" to "😀.jpg",
        "line\u2028two.jpg" to "line two.jpg",
    )

    @Test
    fun `the name of an image is nothing but text to agy`() {
        for ((name, expected) in names) assertEquals(name, expected, imagePromptText(listOf(name)))
        assertEquals("😀".repeat(120), imagePromptText(listOf("😀".repeat(200) + ".jpg")))
    }

    @Test
    fun `an image without a usable name still gets one, and equal names are listed once`() {
        for (name in listOf("", " ", "/", "@!/", "dir/", "\n")) assertEquals(name, "image.jpg", imagePromptText(listOf(name)))
        assertEquals("a.jpg, image.jpg, b.jpg", imagePromptText(listOf("a.jpg", "", "a.jpg", "", "b.jpg")))
    }
}
