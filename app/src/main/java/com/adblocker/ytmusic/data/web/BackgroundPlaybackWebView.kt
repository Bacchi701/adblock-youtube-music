package com.adblocker.ytmusic.data.web

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.WebView

/**
 * WebView que no deja que Chromium suspenda el reproductor al ocultarse la ventana.
 *
 * Cuando se bloquea la pantalla o se pasa a otra app, el sistema notifica `GONE` y el motor
 * detiene los elementos `<video>`/`<audio>`. Mientras [keepAwake] sea `true` se le sigue
 * informando de ventana visible para que el audio continue. Con la musica parada se le dice la
 * verdad, y Chromium frena los temporizadores y las animaciones de la pagina.
 */
@SuppressLint("ViewConstructor")
class BackgroundPlaybackWebView(context: Context) : WebView(context) {

    /** Lo ultimo que dijo el sistema, sin maquillar. */
    private var systemVisibility: Int? = null

    var keepAwake: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            val current = systemVisibility ?: return
            // Con la app en pantalla no hay nada que cambiar.
            if (current != View.VISIBLE) super.onWindowVisibilityChanged(reported(current))
        }

    override fun onWindowVisibilityChanged(visibility: Int) {
        systemVisibility = visibility
        super.onWindowVisibilityChanged(reported(visibility))
    }

    private fun reported(visibility: Int): Int = if (keepAwake) View.VISIBLE else visibility
}
