package com.adblocker.ytmusic

import android.app.Application
import com.adblocker.ytmusic.di.AppContainer

/** Los canales de notificacion los crea cada servicio al arrancar, no la app al abrirse. */
class AdBlockerApplication : Application() {

    val container: AppContainer by lazy { AppContainer(this) }
}
