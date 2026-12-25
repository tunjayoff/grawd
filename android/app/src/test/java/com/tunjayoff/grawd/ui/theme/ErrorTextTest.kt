package com.tunjayoff.grawd.ui.theme

import com.tunjayoff.grawd.data.ApiException
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ErrorTextTest {
    @Test
    fun `every reason the workstation can give is translated`() {
        val codes = File("../../daemon/src").listFiles { file -> file.extension == "js" }.orEmpty()
            .flatMap { file -> Regex("""(?:\bcode: |\bsessionId, |\bterm,\s+)'([a-z]+(?:_[a-z]+)+)'""").findAll(file.readText()).map { it.groupValues[1] } }
            .toSet() - setOf(
                "invalid_client_id", // Only a faulty app could cause it
                "thought_level", // Not an error, but the name of an option
            )
        assertTrue("codes found: $codes", codes.size > 15)
        for (code in codes) {
            assertEquals("English", EnglishStrings.errorText(ApiException(409, "English", code)))
            assertNotEquals(code, "English", TurkishStrings.errorText(ApiException(409, "English", code)))
        }
    }

    @Test
    fun `renaming and forking explain themselves in both languages`() {
        val codes = listOf("title_empty", "session_missing", "session_running", "fork_not_supported", "fork_target_gone", "fork_mismatch")
        val texts = codes.map { TurkishStrings.errorText(ApiException(409, "English", it)) }
        assertEquals(codes.size, (texts - "English").distinct().size)
        assertEquals("Bu mesaj artık oturumda yok.", texts[4])
        assertEquals("‘A’ oturumundan dallandı" to "Forked from ‘A’", TurkishStrings.forkedFrom("A") to EnglishStrings.forkedFrom("A"))
        assertEquals("Forked from another session", EnglishStrings.forkedFrom(" "))
    }

    @Test
    fun `a translation keeps the details`() {
        val folder = ApiException(400, "Folder not found: /a", "folder_not_found", buildJsonObject { put("path", "/a") })
        assertEquals("Klasör bulunamadı: /a", TurkishStrings.errorText(folder))
        val command = ApiException(409, "/rewind only works", "terminal_only_command", buildJsonObject { put("command", "rewind") })
        assertEquals("/rewind yalnızca PC'deki terminalde çalışır. Hiçbir şey gönderilmedi.", TurkishStrings.errorText(command))
        assertEquals("/rewind only works", EnglishStrings.errorText(command))
        val texts = buildJsonObject { put("texts", buildJsonArray { add("bir"); add("iki") }) }
        assertTrue(TurkishStrings.errorText(ApiException(502, "x", "queue_restore_incomplete", texts)).endsWith("bir | iki"))
    }

    @Test
    fun `failures without a code are explained as well`() {
        assertEquals("Bulunamadı; taşınmış veya silinmiş olabilir.", TurkishStrings.errorText(ApiException(404, "File not found")))
        assertEquals("agy could not be started", TurkishStrings.errorText(ApiException(500, "agy could not be started")))
        assertEquals("Could not reach the PC. Check the connection.", EnglishStrings.errorText(IOException("Not connected")))
        assertEquals("Bilgisayara ulaşılamadı. Bağlantıyı kontrol et.", TurkishStrings.errorText(IOException("timeout")))
    }
}
