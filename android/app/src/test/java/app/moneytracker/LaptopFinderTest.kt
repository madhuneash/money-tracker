package app.moneytracker

import app.moneytracker.ui.laptop.LaptopFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class LaptopFinderTest {
    private fun ip(s: String) = InetAddress.getByName(s) as Inet4Address

    @Test fun homeNetworkNeighbours() {
        val list = LaptopFinder.neighbours(ip("192.168.1.22"), 24).map { it.hostAddress }
        assertEquals(253, list.size) // 1 to 254, less the phone itself
        assertEquals("192.168.1.1", list.first())
        assertEquals("192.168.1.254", list.last())
        assertFalse("192.168.1.22" in list)
        assert("192.168.1.100" in list)
    }

    @Test fun largeNetworksAreCut() {
        assertEquals(253, LaptopFinder.neighbours(ip("10.0.5.9"), 8).size)
        assertEquals(1021, LaptopFinder.neighbours(ip("10.0.5.9"), 22).size)
    }
}
