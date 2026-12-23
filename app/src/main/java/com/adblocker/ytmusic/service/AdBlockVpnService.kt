package com.adblocker.ytmusic.service

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.adblocker.ytmusic.data.dns.DnsFilterTunnel
import com.adblocker.ytmusic.di.appContainer
import com.adblocker.ytmusic.domain.model.FilterStats
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * VPN local (sin ROOT) que solo captura el trafico DNS del dispositivo.
 * No hay servidor remoto: el tunel empieza y termina en este proceso.
 *
 * Cada arranque es una [Session] independiente, duena de su tunel: al parar se la despierta y es
 * ella la que cierra su descriptor cuando el bucle termina, sin tocar el de un arranque posterior.
 */
class AdBlockVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Protegidos por `this`: onRevoke y los fallos del tunel llegan fuera del hilo principal.
    private var session: Session? = null
    private var lastStartId = 0

    @Synchronized
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                stopFiltering()
                return START_NOT_STICKY
            }
            else -> startFiltering()
        }
        return START_STICKY
    }

    private fun startFiltering() {
        if (session != null) return

        FilterNotifications.ensureChannel(this)
        startInForeground()

        val current = Session(SystemUpstream(this) { socket -> protect(socket) })
        session = current
        current.job = scope.launch {
            runCatching { runTunnel(current) }.onFailure { error ->
                if (error !is CancellationException) {
                    Log.e(TAG, "El tunel de filtrado se detuvo", error)
                }
            }
            // Termino por su cuenta (fallo o TUN cerrado): se apaga si sigue siendo la actual.
            stopIfCurrent(current)
        }
    }

    private suspend fun runTunnel(current: Session) {
        try {
            current.upstream.start()
            val evaluateDomain = appContainer.evaluateDomain
            evaluateDomain.prepare()
            val descriptor = current.establishUnlessStopped {
                establishTunnel() ?: error("VpnService.establish devolvio null")
            } ?: return
            try {
                TunInput(descriptor.fileDescriptor).use { input ->
                    if (!current.attach(input)) return
                    // El flujo no es dueno del descriptor: solo se cierra el ParcelFileDescriptor.
                    DnsFilterTunnel(
                        tunInput = input,
                        tunOutput = FileOutputStream(descriptor.fileDescriptor),
                        evaluateDomain = evaluateDomain,
                        upstream = current.upstream,
                        onStats = { _stats.value = it },
                    ).run()
                }
            } finally {
                runCatching { descriptor.close() }
            }
        } finally {
            current.upstream.stop()
        }
    }

    private fun startInForeground() {
        val notification = FilterNotifications.build(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                FilterNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(FilterNotifications.NOTIFICATION_ID, notification)
        }
    }

    private fun establishTunnel(): ParcelFileDescriptor? = Builder()
        .setSession(getString(com.adblocker.ytmusic.R.string.app_name))
        .setMtu(MTU)
        .addAddress(TUN_ADDRESS, TUN_PREFIX)
        .addDnsServer(VIRTUAL_DNS)
        // Solo se enruta el DNS virtual: el resto del trafico no entra al tunel.
        .addRoute(VIRTUAL_DNS, HOST_PREFIX)
        .setBlocking(true)
        .establish()

    @Synchronized
    private fun stopIfCurrent(finished: Session) {
        if (session === finished) stopFiltering()
    }

    @Synchronized
    private fun stopFiltering() {
        releaseSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Con el startId: un arranque que ya venga en camino no se pierde.
        stopSelf(lastStartId)
    }

    @Synchronized
    private fun releaseSession() {
        session?.stop()
        session = null
        _isRunning.value = false
    }

    override fun onRevoke() {
        stopFiltering()
        super.onRevoke()
    }

    override fun onDestroy() {
        releaseSession()
        scope.cancel()
        super.onDestroy()
    }

    /** Un arranque del filtro. [stop] se puede llamar en cualquier momento de su vida. */
    private class Session(val upstream: SystemUpstream) {
        var job: Job? = null
        private var input: TunInput? = null
        private var stopped = false

        /**
         * `establish()` sustituye a la interfaz anterior, asi que una sesion ya parada no debe
         * llamarlo: tumbaria el tunel de la siguiente.
         */
        @Synchronized
        fun establishUnlessStopped(establish: () -> ParcelFileDescriptor): ParcelFileDescriptor? =
            if (stopped) null else establish()

        /** Registra la lectura que habra que despertar. `false` si la sesion ya esta parada. */
        @Synchronized
        fun attach(tun: TunInput): Boolean {
            if (stopped) return false
            input = tun
            _isRunning.value = true
            return true
        }

        @Synchronized
        fun stop() {
            stopped = true
            upstream.stop()
            input?.wake()
            job?.cancel()
        }
    }

    companion object {
        private const val TAG = "AdBlockVpnService"
        private const val MTU = 1500
        private const val TUN_ADDRESS = "10.215.173.1"
        private const val TUN_PREFIX = 32
        private const val VIRTUAL_DNS = "10.215.173.2"
        private const val HOST_PREFIX = 32

        const val ACTION_START = "com.adblocker.ytmusic.action.START"
        const val ACTION_STOP = "com.adblocker.ytmusic.action.STOP"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _stats = MutableStateFlow(FilterStats())
        val stats: StateFlow<FilterStats> = _stats.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
