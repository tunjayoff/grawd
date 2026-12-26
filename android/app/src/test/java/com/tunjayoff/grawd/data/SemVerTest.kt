package com.tunjayoff.grawd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {
    private fun compare(a: String, b: String) = Integer.signum(SemVer.parse(a)!!.compareTo(SemVer.parse(b)!!))

    @Test
    fun `each version is newer than all before it, by number and not by letter`() {
        val ascending = listOf(
            "0.9", "1.2.1", "v1.2.2", "1.9.9", "1.10.0", "v2.0.0-alpha", "2.0.0-alpha.1", "2.0.0-alpha.beta",
            "2.0.0-beta.2", "2.0.0-beta.11", "2.0.0-rc.1", "2.0.0", "V2.0.1", "2.0.1.1", "10.0.0",
        )
        for (i in ascending.indices) for (j in ascending.indices) {
            assertEquals("${ascending[i]} and ${ascending[j]}", Integer.signum(i.compareTo(j)), compare(ascending[i], ascending[j]))
        }
    }

    @Test
    fun `the prefix, missing zeros and build data make no difference`() {
        for (same in listOf("v2.0.0", "V2.0.0", "2.0", "2", " 2.0.0 ", "2.0.0+build.7")) assertEquals(same, 0, compare(same, "2.0.0"))
    }

    @Test
    fun `what is no version is refused and never an update`() {
        for (raw in listOf("", "v", "latest", "2.", "2..0", "2.0.0-", "2.0.x", "version 2", "99999999999999999999.0")) {
            assertNull(raw, SemVer.parse(raw))
            assertFalse(SemVer.isNewer(raw, "1.2.1"))
            assertFalse(SemVer.isNewer("2.0.0", raw))
        }
    }

    @Test
    fun `only a higher version is an update`() {
        assertTrue(SemVer.isNewer("v1.10.0", "1.2.1"))
        assertFalse(SemVer.isNewer("v1.2.1", "1.2.1"))
        assertFalse(SemVer.isNewer("v1.2.0", "1.2.1"))
        assertFalse(SemVer.isNewer("v1.2.1-rc.1", "1.2.1"))
        assertTrue(SemVer.isNewer("v2.0.0", "2.0.0-rc.1"))
    }
}
