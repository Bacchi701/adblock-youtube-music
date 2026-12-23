package com.adblocker.ytmusic.data.dns

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsResponseMatchTest {

    private val query = DnsTestFixtures.query("music.youtube.com")

    private fun response(
        of: ByteArray = query,
        change: ByteArray.() -> Unit = {},
    ): ByteArray = of.copyOf().apply {
        this[2] = (this[2].toInt() or 0x80).toByte()
        change()
    }

    private fun matches(response: ByteArray, length: Int = response.size, asked: ByteArray = query) =
        DnsMessage.isResponseTo(asked, response, length)

    @Test
    fun `acepta la respuesta a la misma pregunta`() {
        assertTrue(matches(response()))
    }

    @Test
    fun `el nombre se compara sin distinguir mayusculas`() {
        assertTrue(matches(response(DnsTestFixtures.query("MUSIC.YouTube.Com"))))
    }

    @Test
    fun `solo cuenta la longitud indicada y no el resto del buffer`() {
        val buffer = response().copyOf(512)
        assertTrue(matches(buffer, length = query.size))
        assertFalse(matches(buffer, length = query.size - 1))
    }

    @Test
    fun `rechaza otro ID`() {
        assertFalse(matches(response { this[1] = (this[1] + 1).toByte() }))
    }

    @Test
    fun `rechaza un mensaje sin el bit QR`() {
        assertFalse(matches(query.copyOf()))
    }

    @Test
    fun `rechaza otro nombre, tipo o clase`() {
        assertFalse(matches(response(DnsTestFixtures.query("music.youtube.net"))))
        assertFalse(matches(response(DnsTestFixtures.query("music.youtube.com", DnsQuestion.TYPE_AAAA))))
        assertFalse(matches(response { this[size - 1] = 3 }))
    }

    @Test
    fun `rechaza un numero de preguntas distinto de uno`() {
        assertFalse(matches(response { this[5] = 2 }))
    }

    @Test
    fun `acepta un error sin pregunta pero no un exito sin pregunta`() {
        val header = response().copyOf(DnsMessage.HEADER_SIZE).apply { this[5] = 0 }
        assertFalse(matches(header))
        header[3] = 2 // SERVFAIL
        assertTrue(matches(header))
    }

    @Test
    fun `nunca lanza con datos truncados`() {
        val full = response()
        for (length in 0 until full.size) {
            assertFalse(matches(full.copyOf(length)))
            assertFalse(matches(full, length = length))
        }
        assertFalse(matches(full, length = full.size + 100))
        assertFalse(matches(full, length = -1))
        for (length in 0 until DnsMessage.HEADER_SIZE) {
            assertFalse(matches(full, asked = query.copyOf(length)))
        }
    }

    @Test
    fun `si la consulta no se puede leer bastan el ID y el bit QR`() {
        val unreadable = query.copyOf(DnsMessage.HEADER_SIZE + 2)
        assertTrue(matches(response(unreadable), asked = unreadable))
        assertFalse(matches(response(unreadable) { this[0] = 0 }, asked = unreadable))
        assertFalse(matches(unreadable.copyOf(), asked = unreadable))
    }
}
