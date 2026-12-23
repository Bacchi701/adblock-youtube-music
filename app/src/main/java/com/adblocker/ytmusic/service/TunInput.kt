package com.adblocker.ytmusic.service

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream

/**
 * Lectura del TUN que se puede despertar. Espera con `poll` sin plazo (sin sondeos periodicos)
 * sobre el TUN y sobre una tuberia propia: [wake] escribe en ella y [read] devuelve -1.
 *
 * No es dueno de [descriptor]: lo cierra quien lo abrio, cuando ya no se esta leyendo.
 */
class TunInput(private val descriptor: FileDescriptor) : InputStream() {

    private val pipe: Array<FileDescriptor> = Os.pipe()
    private val wakeRead get() = pipe[0]
    private val wakeWrite get() = pipe[1]

    // Protegidos por `this`.
    private var woken = false
    private var closed = false
    private var readers = 0

    /** Termina la lectura en curso y las siguientes. Se puede llamar desde cualquier hilo. */
    @Synchronized
    fun wake() {
        if (woken || closed) return
        woken = true
        // El byte no se consume: la tuberia queda legible para siempre.
        Os.write(wakeWrite, byteArrayOf(1), 0, 1)
    }

    override fun read(destination: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        synchronized(this) {
            if (woken || closed) return -1
            readers++
        }
        try {
            return pollAndRead(destination, offset, length)
        } catch (error: ErrnoException) {
            throw IOException("Fallo al leer del TUN", error)
        } finally {
            synchronized(this) {
                readers--
                if (closed && readers == 0) closePipe()
            }
        }
    }

    override fun read(): Int = throw UnsupportedOperationException()

    /** Si hay una lectura en curso, la despierta y la tuberia la cierra ella al salir. */
    @Synchronized
    override fun close() {
        if (closed) return
        wake()
        closed = true
        if (readers == 0) closePipe()
    }

    private fun pollAndRead(destination: ByteArray, offset: Int, length: Int): Int {
        val tun = pollIn(descriptor)
        val wake = pollIn(wakeRead)
        val fds = arrayOf(tun, wake)
        while (true) {
            try {
                Os.poll(fds, NO_TIMEOUT)
                if (wake.revents.toInt() != 0) return -1
                val events = tun.revents.toInt()
                if (events and OsConstants.POLLIN != 0) {
                    val read = Os.read(descriptor, destination, offset, length)
                    return if (read > 0) read else -1
                }
                // Error o cierre del TUN sin datos pendientes: no habra mas paquetes.
                if (events != 0) return -1
            } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EINTR && error.errno != OsConstants.EAGAIN) throw error
            }
        }
    }

    private fun pollIn(target: FileDescriptor) = StructPollfd().apply {
        fd = target
        events = OsConstants.POLLIN.toShort()
    }

    /** Se llama una sola vez: al cerrar sin lectores o al salir el ultimo. */
    private fun closePipe() {
        pipe.forEach { runCatching { Os.close(it) } }
    }

    private companion object {
        const val NO_TIMEOUT = -1
    }
}
