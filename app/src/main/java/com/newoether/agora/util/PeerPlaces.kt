package com.newoether.agora.util

import java.net.Inet6Address
import java.net.InetAddress

/** How many connections a port on this phone holds at once: [most] in all, and [each] for one peer. */
internal class PeerPlaces(private val most: Int, private val each: Int) {
    private val held = mutableMapOf<String, Int>()
    private var all = 0

    @Synchronized
    fun take(peer: InetAddress): Boolean {
        val name = nameOf(peer)
        val own = held.getOrDefault(name, 0)
        if (all >= most || own >= each) return false
        held[name] = own + 1
        all++
        return true
    }

    @Synchronized
    fun leave(peer: InetAddress) {
        val name = nameOf(peer)
        val own = held[name] ?: return
        if (own > 1) held[name] = own - 1 else held.remove(name)
        all--
    }

    companion object {
        /** Whoever has one IPv6 address has the whole /64 around it, so that counts as one peer. */
        fun nameOf(peer: InetAddress): String =
            if (peer is Inet6Address) peer.address.take(8).joinToString("") { "%02x".format(it) } else peer.hostAddress.orEmpty()
    }
}
