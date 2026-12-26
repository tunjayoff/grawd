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
    fun `stopping and looking at the terminal explain themselves in both languages`() {
        val codes = listOf(
            "terminal_screen_changed", "key_not_allowed", "task_not_running", "stop_not_supported", "stop_ambiguous", "stop_unconfirmed",
            "terminal_approval_open", "terminal_panel_open", "terminal_tab_outdated",
        )
        val texts = codes.map { TurkishStrings.errorText(ApiException(409, "English", it)) }
        assertEquals(codes.size, (texts - "English").distinct().size)
        assertEquals("Bu zaten sona ermiş.", texts[2])
        assertEquals("\"npm run dev\" durdurulsun mu?" to "Stop \"npm run dev\"?", TurkishStrings.stopTitle("npm run dev") to EnglishStrings.stopTitle("npm run dev"))
        assertEquals("PC'de bir panel açık: Tasks" to "A panel is open on PC: Tasks", TurkishStrings.terminalPanelOpen("Tasks") to EnglishStrings.terminalPanelOpen("Tasks"))
        assertEquals("A panel is open on PC", EnglishStrings.terminalPanelOpen(""))
        assertEquals("Stops the current turn, background tasks, and subagents of this session.", EnglishStrings.stopAllBody)
    }

    @Test
    fun `rewinding explains itself in both languages`() {
        val codes = listOf(
            "rewind_not_offered", "rewind_target_gone", "rewind_unconfirmed", "terminal_busy", "terminal_draft", "terminal_panel_open",
            "terminal_tab_outdated", "session_running",
        )
        val texts = codes.map { TurkishStrings.errorText(ApiException(409, "English", it)) }
        assertEquals(codes.size, (texts - "English").distinct().size)
        assertEquals("agy burada bu mesaja geri sarmayı sunmuyor. Hiçbir şey değişmedi.", texts[0])
        assertEquals("agy did not confirm", EnglishStrings.errorText(ApiException(409, "agy did not confirm", "rewind_unconfirmed")))
        assertEquals("Buraya geri sar" to "Rewind here", TurkishStrings.rewindHere to EnglishStrings.rewindHere)
        assertEquals(
            listOf("No messages after this", "Removes 1 message after this", "Removes 4 messages after this"),
            listOf(0, 1, 4).map(EnglishStrings::rewindRemoves),
        )
        assertEquals("Sonrasındaki 4 mesaj kaldırılır", TurkishStrings.rewindRemoves(4))
        assertEquals("Files edited by the agent after this message. Changes made by commands may not be listed.", EnglishStrings.rewindFilesCaveat)
        assertEquals("Terminal başka bir oturuma geçti" to "Terminal switched to another session", TurkishStrings.terminalMoved to EnglishStrings.terminalMoved)
        val pairs = with(TurkishStrings) {
            listOf(rewindTitle, rewindConfirm, rewindStartsNewSession, rewindChatOnly, rewindChatOnlyHint, rewindChatAndFiles, rewindFilesCaveat,
                rewindLosesOwnEdits, rewindNoFiles, rewindFilesInherited, rewinding, rewindBoxNotClear, openMoved, moreFiles(2))
        } zip with(EnglishStrings) {
            listOf(rewindTitle, rewindConfirm, rewindStartsNewSession, rewindChatOnly, rewindChatOnlyHint, rewindChatAndFiles, rewindFilesCaveat,
                rewindLosesOwnEdits, rewindNoFiles, rewindFilesInherited, rewinding, rewindBoxNotClear, openMoved, moreFiles(2))
        }
        for ((turkish, english) in pairs) assertNotEquals(english, turkish)
    }

    @Test
    fun `what lies outside the accessible folders can be a folder itself`() {
        val text = TurkishStrings.errorText(ApiException(403, "English", "outside_accessible_folders"))
        assertEquals("Burası ev dizininin ve oturumlarının klasörlerinin dışında.", text)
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
