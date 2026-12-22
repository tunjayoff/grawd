package com.tunjayoff.grawd.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeightedLruCacheTest {
    private val cache = WeightedLruCache<String, String>(maxWeight = 10) { _, value -> value.length.toLong() }

    @Test
    fun `drops what was not used for the longest time`() {
        cache["a"] = "1234"
        cache["b"] = "1234"
        assertEquals("1234", cache["a"])
        cache["c"] = "1234"
        assertNull(cache["b"])
        assertEquals(2, cache.size)
    }

    @Test
    fun `replacing, removing and clearing free the space`() {
        cache["a"] = "123456789"
        cache["a"] = "1"
        cache["b"] = "123456789"
        assertEquals("1", cache["a"])
        cache.update("a") { it + "2" }
        assertNull("too heavy together", cache["b"])
        cache.remove("a")
        cache["c"] = "1234567890"
        assertEquals("1234567890", cache["c"])
        cache.clear()
        assertEquals(0, cache.size)
        cache.update("c") { "x" }
        assertNull(cache["c"])
    }

    @Test
    fun `something too large does not push out the rest`() {
        cache["a"] = "1"
        cache["huge"] = "x".repeat(11)
        assertNull(cache["huge"])
        assertEquals("1", cache["a"])
    }
}
