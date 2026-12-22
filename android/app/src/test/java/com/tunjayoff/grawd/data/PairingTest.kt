package com.tunjayoff.grawd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private val pin = "A".repeat(43)

    @Test
    fun `reads a link the way the daemon writes it`() {
        val link = "grawd://pair?name=%C3%A7al%C4%B1%C5%9Fma+pc&token=abc&pin=$pin" +
            "&endpoints=https%3A%2F%2F192.168.1.2%3A7337%2Chttps%3A%2F%2F127.0.0.1%3A7337"
        assertEquals(
            PairingConfig("çalışma pc", "abc", pin, listOf("https://192.168.1.2:7337", "https://127.0.0.1:7337")),
            parsePairingLink("  $link\n"),
        )
    }

    @Test
    fun `refuses links that cannot establish a trusted connection`() {
        val refused = listOf(
            "grawd://pair?token=abc&endpoints=http://10.0.0.1:7337", // Pre-TLS link without a fingerprint
            "grawd://pair?token=abc&pin=short&endpoints=https://10.0.0.1:7337",
            "grawd://pair?token=&pin=$pin&endpoints=https://10.0.0.1:7337",
            "grawd://pair?token=abc&pin=$pin&endpoints=",
            "grawd://pair?token=abc&pin=%ZZ&endpoints=https://10.0.0.1:7337",
            "grawd://pair?token=abc%0Adef&pin=$pin&endpoints=https://10.0.0.1:7337", // No header can carry it
            "grawd://pair?token=abc%E2%80%8B&pin=$pin&endpoints=https://10.0.0.1:7337",
            "grawd://pairing?token=abc&pin=$pin&endpoints=https://10.0.0.1:7337",
            "https://example.com",
            "",
        )
        refused.forEach { assertNull(it, parsePairingLink(it)) }
    }

    @Test
    fun `endpoints always use https`() {
        assertEquals(
            listOf("https://192.168.1.2:7337", "https://pc.ts.net:8000", "https://[::1]:7337"),
            normalizeEndpoints(
                listOf(" http://192.168.1.2:7337/ ", "192.168.1.2", "pc.ts.net:8000", "[::1]:7337", "", "a b", "host/path", "u@host"),
            ),
        )
    }

    @Test
    fun `only uuids are conversation ids`() {
        assertTrue(isConversationId("3f2504e0-4f89-11d3-9a0c-0305e82c3301"))
        listOf("", "-y", "../../x", "3f2504e0-4f89-11d3-9a0c-0305e82c3301/../x").forEach { assertFalse(isConversationId(it)) }
    }

    @Test
    fun `the token does not appear in logs`() {
        assertFalse("s3cret" in PairingConfig("pc", "s3cret", pin, listOf("https://a:1")).toString())
    }
}
