package com.tunjayoff.grawd.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ImagesTest {
    @Test
    fun `images shrink to the limit, keep their shape and never grow`() {
        assertEquals(1600 to 1200, fitInto(8160, 6120, 1600))
        assertEquals(900 to 1600, fitInto(4500, 8000, 1600))
        assertEquals(640 to 480, fitInto(640, 480, 1600))
        assertEquals("a line stays visible", 1600 to 1, fitInto(100_000, 2, 1600))
    }
}
