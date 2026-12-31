package com.newoether.agora.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WeighedCacheTest {
    private fun cache(most: Int = 4, weight: Long = 100) = WeighedCache<String, String>(most, weight) { _, value -> value.length.toLong() }

    @Test fun `large entries push out old ones before the count does`() {
        val cache = cache()
        cache["a"] = "x".repeat(60)
        cache["b"] = "x".repeat(30)
        assertNotNull(cache["a"])
        cache["c"] = "x".repeat(30)
        assertNull("the one not used for longest goes", cache["b"])
        assertNotNull(cache["a"])
        assertNotNull(cache["c"])
    }

    @Test fun `the count still holds and the newest always stays`() {
        val cache = cache()
        repeat(9) { cache["$it"] = "x" }
        assertEquals(4, cache.size)
        cache["huge"] = "x".repeat(500)
        assertEquals(1, cache.size)
        assertNotNull(cache["huge"])
        cache["small"] = "x"
        assertNull(cache["huge"])
    }

    @Test fun `replacing and clearing keep the count of the weight right`() {
        val cache = cache()
        repeat(20) { cache["same"] = "x".repeat(90) }
        cache["other"] = "x".repeat(10)
        assertEquals(2, cache.size)
        cache.clear()
        assertEquals(0, cache.size)
        cache["a"] = "x".repeat(50); cache["b"] = "x".repeat(50)
        assertEquals(2, cache.size)
    }
}
