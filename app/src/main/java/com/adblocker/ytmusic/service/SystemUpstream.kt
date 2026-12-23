package com.adblocker.ytmusic.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.adblocker.ytmusic.data.dns.UpstreamNetwork
import com.adblocker.ytmusic.data.dns.UpstreamNetworks
import com.adblocker.ytmusic.data.dns.UpstreamSockets
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * DNS de la red fisica en uso, al dia mientras el filtro corre (p. ej. al pasar de Wi-Fi a datos).
 * Solo resolutores del sistema; nunca un DNS de terceros elegido por la app.
 *
 * Es de un solo uso: despues de [stop] ya no se puede volver a arrancar.
 */
class SystemUpstream(
    context: Context,
    private val protect: (DatagramSocket) -> Boolean,
) : UpstreamSockets {

    private class Seen(
        var capabilities: NetworkCapabilities? = null,
        var link: LinkProperties? = null,
    )

    private class Target(val network: Network, val dns: InetAddress)

    private val manager = context.getSystemService(ConnectivityManager::class.java)

    /** En orden de llegada: [UpstreamNetworks.best] desempata con la ultima. */
    private val networks = LinkedHashMap<Network, Seen>()

    @Volatile
    private var target: Target? = null
    private var registered = false
    private var stopped = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            update(network) { it.capabilities = networkCapabilities }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            update(network) { it.link = linkProperties }
        }

        override fun onLost(network: Network) {
            synchronized(this@SystemUpstream) {
                networks.remove(network)
                publish()
            }
        }
    }

    @Synchronized
    fun start() {
        if (registered || stopped) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            // Ya viene por defecto; explicito porque elegir la propia VPN haria un bucle.
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        manager.registerNetworkCallback(request, callback)
        registered = true
    }

    @Synchronized
    fun stop() {
        stopped = true
        if (registered) {
            registered = false
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
        networks.clear()
        target = null
    }

    override fun open(): DatagramSocket? {
        val current = target ?: return null
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            check(protect(socket)) { "No se pudo proteger el socket" }
            current.network.bindSocket(socket)
            socket.connect(InetSocketAddress(current.dns, DNS_PORT))
            // connect() de DatagramSocket no lanza en todas las versiones si falla.
            check(socket.isConnected) { "No se pudo conectar el socket" }
            socket
        } catch (_: Exception) {
            socket?.close()
            null
        }
    }

    @Synchronized
    private fun update(network: Network, change: (Seen) -> Unit) {
        if (stopped) return
        change(networks.getOrPut(network) { Seen() })
        publish()
    }

    private fun publish() {
        val candidates = networks.map { (network, seen) ->
            UpstreamNetwork(
                network = network,
                dnsServers = seen.link?.dnsServers.orEmpty(),
                validated = seen.capabilities
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
                metered = seen.capabilities
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true,
            )
        }
        target = UpstreamNetworks.best(candidates)?.let { best ->
            UpstreamNetworks.dnsServer(best.dnsServers)?.let { Target(best.network, it) }
        }
    }

    private companion object {
        const val DNS_PORT = 53
    }
}
