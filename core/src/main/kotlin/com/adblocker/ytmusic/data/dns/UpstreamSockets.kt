package com.adblocker.ytmusic.data.dns

import java.net.DatagramSocket

/** Sockets hacia el resolutor del sistema, por fuera del tunel. */
fun interface UpstreamSockets {

    /**
     * Devuelve un socket ya protegido y conectado al puerto 53 del DNS del sistema, o `null` si no
     * hay red. Al estar conectado, el kernel descarta lo que llegue de otro origen. Quien lo pide
     * lo cierra.
     */
    fun open(): DatagramSocket?
}
