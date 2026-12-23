package com.adblocker.ytmusic.data.dns

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Red fisica candidata. [N] es el identificador de la plataforma, para no depender de Android. */
data class UpstreamNetwork<N>(
    val network: N,
    val dnsServers: List<InetAddress>,
    val validated: Boolean,
    val metered: Boolean,
)

/** Elige la red y el servidor DNS a los que reenviar. Logica pura. */
object UpstreamNetworks {

    /**
     * La mejor red con DNS: validada antes que sin validar y, despues, sin limite de datos antes
     * que con el. En caso de empate gana la ultima de [networks] (la anadida mas tarde).
     */
    fun <N> best(networks: Collection<UpstreamNetwork<N>>): UpstreamNetwork<N>? =
        networks
            .filter { it.dnsServers.isNotEmpty() }
            .asReversed()
            .maxWithOrNull(compareBy<UpstreamNetwork<N>> { it.validated }.thenBy { !it.metered })

    /** El primer servidor IPv4; si no hay ninguno, el primero IPv6. */
    fun dnsServer(servers: List<InetAddress>): InetAddress? =
        servers.firstOrNull { it is Inet4Address } ?: servers.firstOrNull { it is Inet6Address }
}
