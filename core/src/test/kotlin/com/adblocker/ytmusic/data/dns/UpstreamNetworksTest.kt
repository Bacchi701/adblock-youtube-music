package com.adblocker.ytmusic.data.dns

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpstreamNetworksTest {

    private val ipv4 = InetAddress.getByName("192.0.2.1")
    private val ipv6 = InetAddress.getByName("2001:db8::1")

    private fun network(
        name: String,
        validated: Boolean = true,
        metered: Boolean = false,
        dns: List<InetAddress> = listOf(ipv4),
    ) = UpstreamNetwork(name, dns, validated, metered)

    private fun best(vararg networks: UpstreamNetwork<String>) =
        UpstreamNetworks.best(networks.toList())?.network

    @Test
    fun `sin redes no hay eleccion`() {
        assertNull(best())
    }

    @Test
    fun `se descartan las redes sin DNS`() {
        assertNull(best(network("wifi", dns = emptyList())))
        assertEquals(
            "datos",
            best(network("wifi", dns = emptyList()), network("datos", validated = false, metered = true)),
        )
    }

    @Test
    fun `una red validada gana a una sin validar aunque tenga limite de datos`() {
        assertEquals(
            "datos",
            best(network("datos", metered = true), network("portal", validated = false)),
        )
    }

    @Test
    fun `a igual validacion gana la que no tiene limite de datos`() {
        assertEquals("wifi", best(network("wifi"), network("datos", metered = true)))
    }

    @Test
    fun `en caso de empate gana la ultima anadida`() {
        assertEquals("segunda", best(network("primera"), network("segunda")))
    }

    @Test
    fun `se prefiere IPv4 y si no hay se usa IPv6`() {
        assertEquals(ipv4, UpstreamNetworks.dnsServer(listOf(ipv6, ipv4)))
        assertEquals(ipv6, UpstreamNetworks.dnsServer(listOf(ipv6)))
        assertNull(UpstreamNetworks.dnsServer(emptyList()))
    }
}
