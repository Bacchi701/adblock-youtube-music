package com.adblocker.ytmusic.data.dns

import com.adblocker.ytmusic.data.net.Ipv4UdpCodec
import com.adblocker.ytmusic.data.net.Ipv4UdpDatagram
import com.adblocker.ytmusic.domain.model.BlocklistRules
import com.adblocker.ytmusic.domain.model.BlocklistSource
import com.adblocker.ytmusic.domain.model.FilterStats
import com.adblocker.ytmusic.domain.repository.BlocklistRepository
import com.adblocker.ytmusic.domain.usecase.EvaluateDomainUseCase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prueba de integracion del camino completo: TUN -> IPv4/UDP -> DNS -> decision. */
class DnsFilterTunnelTest {

    private val clientAddress = Ipv4UdpCodec.addressToInt("10.215.173.1")
    private val dnsAddress = Ipv4UdpCodec.addressToInt("10.215.173.2")

    private class FakeRepository(private val rules: BlocklistRules) : BlocklistRepository {
        override suspend fun loadRules() = rules
        override suspend fun sources(): List<BlocklistSource> = emptyList()
    }

    private fun queryPacket(domain: String, type: Int = DnsQuestion.TYPE_A): ByteArray =
        Ipv4UdpCodec.build(
            Ipv4UdpDatagram(
                sourceAddress = clientAddress,
                destinationAddress = dnsAddress,
                sourcePort = 51234,
                destinationPort = 53,
                payload = DnsTestFixtures.query(domain, type),
            ),
        )

    private suspend fun useCase(blocked: Set<String>): EvaluateDomainUseCase =
        EvaluateDomainUseCase(FakeRepository(BlocklistRules(blocked)))
            .also { it.prepare() }

    @Test
    fun `una consulta bloqueada se responde localmente`() = runTest {
        val output = ByteArrayOutputStream()
        var lastStats = FilterStats()

        DnsFilterTunnel(
            tunInput = ByteArrayInputStream(queryPacket("googleads.g.doubleclick.net")),
            tunOutput = output,
            evaluateDomain = useCase(setOf("doubleclick.net")),
            upstream = { null },
            onStats = { lastStats = it },
        ).run()

        val reply = requireNotNull(Ipv4UdpCodec.parse(output.toByteArray()))
        assertEquals(dnsAddress, reply.sourceAddress)
        assertEquals(clientAddress, reply.destinationAddress)
        assertEquals(53, reply.sourcePort)
        assertEquals(51234, reply.destinationPort)

        val question = DnsQuestion(
            name = "googleads.g.doubleclick.net",
            type = DnsQuestion.TYPE_A,
            dnsClass = 1,
            endOffset = reply.payload.size - 16,
        )
        assertEquals(1, DnsTestFixtures.readUShort(reply.payload, 6)) // ANCOUNT
        val rdata = reply.payload.copyOfRange(question.endOffset + 12, question.endOffset + 16)
        assertEquals(listOf<Byte>(0, 0, 0, 0), rdata.toList())

        assertEquals(FilterStats(queriesInspected = 1, queriesBlocked = 1), lastStats)
    }

    @Test
    fun `una consulta permitida no se responde localmente`() = runTest {
        val output = ByteArrayOutputStream()
        var lastStats = FilterStats()

        DnsFilterTunnel(
            tunInput = ByteArrayInputStream(queryPacket("music.youtube.com")),
            tunOutput = output,
            evaluateDomain = useCase(setOf("doubleclick.net")),
            // Evita salir a la red durante la prueba: sin red, el reenvio se aborta.
            upstream = { null },
            onStats = { lastStats = it },
        ).run()

        assertTrue(output.toByteArray().isEmpty())
        assertEquals(FilterStats(queriesInspected = 1, queriesBlocked = 0), lastStats)
    }

    @Test
    fun `el trafico que no es DNS se ignora`() = runTest {
        val output = ByteArrayOutputStream()
        val packet = Ipv4UdpCodec.build(
            Ipv4UdpDatagram(clientAddress, dnsAddress, 51234, 443, ByteArray(8)),
        )

        DnsFilterTunnel(
            tunInput = ByteArrayInputStream(packet),
            tunOutput = output,
            evaluateDomain = useCase(setOf("doubleclick.net")),
            upstream = { null },
        ).run()

        assertTrue(output.toByteArray().isEmpty())
    }

    /** El TUN entrega un paquete por lectura; un `ByteArrayInputStream` los uniria. */
    private class PacketInputStream(private vararg val packets: ByteArray) : InputStream() {
        private var next = 0

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            if (next >= packets.size) return -1
            val packet = packets[next++]
            packet.copyInto(destination, offset)
            return packet.size
        }

        override fun read(): Int = throw UnsupportedOperationException()
    }

    @Test
    fun `los contadores finales se publican aunque lleguen en rafaga`() = runTest {
        var lastStats = FilterStats()

        DnsFilterTunnel(
            tunInput = PacketInputStream(
                queryPacket("googleads.g.doubleclick.net"),
                queryPacket("pixel.doubleclick.net"),
            ),
            tunOutput = ByteArrayOutputStream(),
            evaluateDomain = useCase(setOf("doubleclick.net")),
            upstream = { null },
            onStats = { lastStats = it },
        ).run()

        // La segunda consulta cae dentro de la ventana de agrupacion: el cierre debe volcarla.
        assertEquals(FilterStats(queriesInspected = 2, queriesBlocked = 2), lastStats)
    }

    /** Resolutor falso en 127.0.0.1: por cada consulta envia los mensajes que devuelva [replies]. */
    private class FakeDns(private val replies: (ByteArray) -> List<ByteArray>) : Closeable {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val server = DatagramSocket(0, loopback)
        val received = AtomicInteger()
        val opened = CopyOnWriteArrayList<DatagramSocket>()

        init {
            thread(isDaemon = true) {
                val buffer = ByteArray(4096)
                runCatching {
                    while (true) {
                        val incoming = DatagramPacket(buffer, buffer.size)
                        server.receive(incoming)
                        received.incrementAndGet()
                        for (reply in replies(buffer.copyOf(incoming.length))) {
                            server.send(DatagramPacket(reply, reply.size, incoming.socketAddress))
                        }
                    }
                }
            }
        }

        val sockets = UpstreamSockets {
            DatagramSocket().also {
                it.connect(loopback, server.localPort)
                opened += it
            }
        }

        override fun close() = server.close()
    }

    /** Respuesta minima: la propia consulta con el bit QR activado y una marca al final. */
    private fun answer(query: ByteArray, mark: Int): ByteArray =
        query.copyOf(query.size + 1).also {
            it[2] = (it[2].toInt() or 0x80).toByte()
            it[query.size] = mark.toByte()
        }

    private suspend fun tunnel(
        input: InputStream,
        output: OutputStream,
        upstream: UpstreamSockets,
        timeoutMs: Int,
    ) = DnsFilterTunnel(
        tunInput = input,
        tunOutput = output,
        evaluateDomain = useCase(emptySet()),
        upstream = upstream,
        upstreamTimeoutMs = timeoutMs,
    )

    @Test
    fun `una respuesta valida del resolutor se entrega al cliente`() = runBlocking {
        val output = ByteArrayOutputStream()

        FakeDns { listOf(answer(it, 7)) }.use { dns ->
            tunnel(PacketInputStream(queryPacket("music.youtube.com")), output, dns.sockets, 2_000).run()
        }

        val reply = requireNotNull(Ipv4UdpCodec.parse(output.toByteArray()))
        assertEquals(dnsAddress, reply.sourceAddress)
        assertEquals(51234, reply.destinationPort)
        assertArrayEquals(answer(DnsTestFixtures.query("music.youtube.com"), 7), reply.payload)
    }

    @Test
    fun `una respuesta con otro ID se ignora y despues se entrega la buena`() = runBlocking {
        val output = ByteArrayOutputStream()
        val forged: (ByteArray) -> ByteArray = { query ->
            answer(query, 1).also { it[0] = (it[0] + 1).toByte() }
        }

        FakeDns { listOf(forged(it), answer(it, 2)) }.use { dns ->
            tunnel(PacketInputStream(queryPacket("music.youtube.com")), output, dns.sockets, 2_000).run()
        }

        val reply = requireNotNull(Ipv4UdpCodec.parse(output.toByteArray()))
        assertArrayEquals(answer(DnsTestFixtures.query("music.youtube.com"), 2), reply.payload)
    }

    @Test
    fun `las respuestas ajenas no alargan el plazo total`() = runBlocking {
        val output = ByteArrayOutputStream()
        val stop = AtomicBoolean()
        val server = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val noise = thread(isDaemon = true) {
            runCatching {
                val incoming = DatagramPacket(ByteArray(4096), 4096)
                server.receive(incoming)
                // Ruido continuo: si cada paquete reiniciara el plazo, el tunel no terminaria.
                val junk = ByteArray(12)
                val end = System.nanoTime() + 3_000_000_000L
                while (!stop.get() && System.nanoTime() < end) {
                    server.send(DatagramPacket(junk, junk.size, incoming.socketAddress))
                    Thread.sleep(20)
                }
            }
        }
        val sockets = UpstreamSockets {
            DatagramSocket().also { it.connect(server.localSocketAddress) }
        }

        val started = System.nanoTime()
        tunnel(PacketInputStream(queryPacket("music.youtube.com")), output, sockets, 300).run()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        stop.set(true)
        noise.join()
        server.close()

        assertTrue(output.toByteArray().isEmpty())
        assertTrue("tardo $elapsedMs ms", elapsedMs < 2_000)
    }

    @Test
    fun `sin red la consulta no se responde ni falla`() = runBlocking {
        val output = ByteArrayOutputStream()

        tunnel(PacketInputStream(queryPacket("music.youtube.com")), output, { null }, 2_000).run()

        assertTrue(output.toByteArray().isEmpty())
    }

    @Test
    fun `no se reenvian mas de 64 consultas a la vez`() = runBlocking {
        val packets = Array(80) { queryPacket("host$it.youtube.com") }

        FakeDns { emptyList() }.use { dns ->
            tunnel(PacketInputStream(*packets), ByteArrayOutputStream(), dns.sockets, 1_000).run()

            assertEquals(64, dns.opened.size)
            assertEquals(64, dns.received.get())
        }
    }

    @Test
    fun `al cancelar no se espera al plazo del resolutor`() = runBlocking {
        FakeDns { emptyList() }.use { dns ->
            val input = PacketInputStream(queryPacket("music.youtube.com"))
            val tunnel = tunnel(input, ByteArrayOutputStream(), dns.sockets, 4_000)
            val job = launch(Dispatchers.Default) { tunnel.run() }
            withTimeout(2_000) { while (dns.received.get() == 0) delay(10) }

            withTimeout(1_500) { job.cancelAndJoin() }

            assertTrue(dns.opened.single().isClosed)
        }
    }

    @Test
    fun `respuesta de bloqueo coherente con el parser DNS`() {
        val query = DnsTestFixtures.query("ads.example.com")
        val question = requireNotNull(DnsMessage.parseQuestion(query))
        val response = DnsMessage.buildBlockedResponse(query, question)
        assertEquals(query.size + 16, response.size)
    }
}
