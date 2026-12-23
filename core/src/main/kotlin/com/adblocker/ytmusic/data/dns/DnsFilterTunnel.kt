package com.adblocker.ytmusic.data.dns

import com.adblocker.ytmusic.data.net.Ipv4UdpCodec
import com.adblocker.ytmusic.data.net.Ipv4UdpDatagram
import com.adblocker.ytmusic.domain.model.FilterStats
import com.adblocker.ytmusic.domain.usecase.EvaluateDomainUseCase
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Bucle de filtrado: lee paquetes del TUN, resuelve localmente lo bloqueado y
 * reenvia el resto al DNS del sistema. Todo el procesamiento ocurre en el dispositivo.
 *
 * Notas de rendimiento (es la ruta mas caliente de la app y corre con la pantalla apagada):
 *  - El bucle entero vive en `Dispatchers.IO`, no un `withContext` por paquete.
 *  - Una consulta bloqueada se resuelve en el propio bucle: no cuesta ninguna corrutina.
 *  - Los contadores son atomicos y se publican como mucho cada [STATS_INTERVAL_MS].
 *  - Como mucho [MAX_IN_FLIGHT] reenvios a la vez; lo que no cabe se descarta.
 *  - El buffer de recepcion se reutiliza por hilo de E/S.
 */
class DnsFilterTunnel(
    private val tunInput: InputStream,
    private val tunOutput: OutputStream,
    private val evaluateDomain: EvaluateDomainUseCase,
    private val upstream: UpstreamSockets,
    private val onStats: (FilterStats) -> Unit = {},
    private val upstreamTimeoutMs: Int = UPSTREAM_TIMEOUT_MS,
) {

    private val writeMutex = Mutex()
    private val inFlight = Semaphore(MAX_IN_FLIGHT)
    private val openSockets: MutableSet<DatagramSocket> = ConcurrentHashMap.newKeySet()

    /** Hilos propios: cada reenvio bloquea uno y no debe dejar sin ellos a la lectura del TUN. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val forwardDispatcher = Dispatchers.IO.limitedParallelism(MAX_IN_FLIGHT)

    private val inspected = AtomicLong()
    private val blocked = AtomicLong()

    @Volatile
    private var lastStatsAt = 0L

    /**
     * Bloquea hasta que [tunInput] devuelve fin de datos o se cancela la corrutina. Al cancelar se
     * cierran los sockets en vuelo, de modo que no se espera al plazo del resolutor. La lectura del
     * TUN la tiene que despertar quien cancela.
     */
    suspend fun run() {
        try {
            coroutineScope {
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        openSockets.forEach { it.close() }
                    }
                }
                // Scope propio: espera a los reenvios pendientes antes de retirar el vigilante.
                coroutineScope {
                    val forwards = this
                    withContext(Dispatchers.IO) { readLoop(forwards) }
                }
                closer.cancel()
            }
        } finally {
            // Publica el recuento definitivo aunque la ultima consulta cayera dentro del intervalo.
            publishStats(force = true)
        }
    }

    private suspend fun readLoop(scope: CoroutineScope) {
        val buffer = ByteArray(MAX_PACKET_SIZE)
        while (scope.isActive) {
            val read = tunInput.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            val datagram = Ipv4UdpCodec.parse(buffer, read) ?: continue
            if (datagram.destinationPort != DNS_PORT) continue
            handleQuery(datagram, scope)
        }
    }

    private suspend fun handleQuery(datagram: Ipv4UdpDatagram, scope: CoroutineScope) {
        val question = DnsMessage.parseQuestion(datagram.payload)
        if (question == null) {
            launchForward(datagram, scope)
            return
        }

        val decision = evaluateDomain(question.name)
        inspected.incrementAndGet()
        if (decision.isBlocked) blocked.incrementAndGet()
        publishStats()

        if (decision.isBlocked) {
            // Trabajo puramente local: responder aqui evita despachar una corrutina por anuncio.
            writePacket(datagram.reply(DnsMessage.buildBlockedResponse(datagram.payload, question)))
        } else {
            launchForward(datagram, scope)
        }
    }

    /** Lanza el reenvio si queda hueco; si no, se descarta y el cliente DNS reintentara. */
    private fun launchForward(datagram: Ipv4UdpDatagram, scope: CoroutineScope) {
        if (!inFlight.tryAcquire()) return
        scope.launch(forwardDispatcher) {
            try {
                forward(datagram)
            } finally {
                inFlight.release()
            }
        }
    }

    /** Reenvia la consulta al resolutor real usando un socket protegido (fuera del tunel). */
    private suspend fun forward(datagram: Ipv4UdpDatagram) {
        val response = runCatching {
            upstream.open()?.use { socket ->
                openSockets.add(socket)
                try {
                    // Cancelado entre medias: el vigilante pudo no ver este socket.
                    if (!currentCoroutineContext().isActive) return@use null
                    exchange(socket, datagram.payload)
                } finally {
                    openSockets.remove(socket)
                }
            }
        }.getOrNull()
        if (response != null) writePacket(datagram.reply(response))
    }

    /**
     * Envia [query] y espera su respuesta. Lo que no le corresponda se ignora sin reiniciar el
     * plazo total; al agotarse devuelve `null`.
     */
    private fun exchange(socket: DatagramSocket, query: ByteArray): ByteArray? {
        val deadline = System.nanoTime() + upstreamTimeoutMs * NANOS_PER_MS
        socket.send(DatagramPacket(query, query.size))
        val buffer = receiveBuffer.get()
        while (true) {
            val remainingMs = (deadline - System.nanoTime()) / NANOS_PER_MS
            if (remainingMs <= 0) return null // soTimeout = 0 significaria esperar sin limite
            socket.soTimeout = remainingMs.toInt()
            val incoming = DatagramPacket(buffer, buffer.size)
            socket.receive(incoming)
            if (DnsMessage.isResponseTo(query, buffer, incoming.length)) {
                return buffer.copyOf(incoming.length)
            }
        }
    }

    private suspend fun writePacket(reply: Ipv4UdpDatagram) {
        val packet = Ipv4UdpCodec.build(reply)
        writeMutex.withLock {
            withContext(Dispatchers.IO) {
                tunOutput.write(packet)
                tunOutput.flush()
            }
        }
    }

    /**
     * Publica el recuento sin crear un [FilterStats] por consulta: una rafaga de DNS no debe
     * traducirse en una recomposicion de Compose por paquete.
     */
    private fun publishStats(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastStatsAt < STATS_INTERVAL_MS) return
        lastStatsAt = now
        onStats(FilterStats(queriesInspected = inspected.get(), queriesBlocked = blocked.get()))
    }

    private companion object {
        const val DNS_PORT = 53
        const val MAX_PACKET_SIZE = 4096
        const val UPSTREAM_TIMEOUT_MS = 5_000
        const val NANOS_PER_MS = 1_000_000L
        const val MAX_IN_FLIGHT = 64
        const val STATS_INTERVAL_MS = 250L

        /** Un buffer por hilo del pool de E/S en lugar de 4 KB por consulta reenviada. */
        val receiveBuffer: ThreadLocal<ByteArray> =
            ThreadLocal.withInitial { ByteArray(MAX_PACKET_SIZE) }
    }
}
