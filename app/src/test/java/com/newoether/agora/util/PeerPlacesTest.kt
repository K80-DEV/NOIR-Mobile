package com.newoether.agora.util

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerPlacesTest {
    private fun ip(text: String) = InetAddress.getByName(text)

    @Test fun onePeerCannotTakeAllPlaces() {
        val places = PeerPlaces(most = 5, each = 3)
        assertEquals(3, (1..200).count { places.take(ip("2001:db8:1:2::${it.toString(16)}")) })
        assertTrue(places.take(ip("192.168.1.5")))
        assertTrue(places.take(ip("192.168.1.6")))
        assertFalse(places.take(ip("192.168.1.7")))
        places.leave(ip("2001:db8:1:2:ffff::9"))
        assertTrue(places.take(ip("192.168.1.7")))
        places.leave(ip("10.0.0.1"))       // was never here
        assertFalse(places.take(ip("192.168.1.8")))
    }
}
