package com.adblocker.ytmusic.di

import android.content.Context
import com.adblocker.ytmusic.AdBlockerApplication
import com.adblocker.ytmusic.data.blocklist.AssetBlocklistDataSource
import com.adblocker.ytmusic.data.blocklist.AssetBlocklistRepository
import com.adblocker.ytmusic.data.net.ConnectivityPrivateDnsMonitor
import com.adblocker.ytmusic.domain.filter.FilterController
import com.adblocker.ytmusic.domain.player.PlaybackCoordinator
import com.adblocker.ytmusic.domain.repository.BlocklistRepository
import com.adblocker.ytmusic.domain.repository.PrivateDnsMonitor
import com.adblocker.ytmusic.domain.usecase.EvaluateDomainUseCase
import com.adblocker.ytmusic.domain.usecase.FilterPlayerResponseUseCase
import com.adblocker.ytmusic.service.VpnFilterController

/**
 * Objetos compartidos por las pantallas y los servicios. Cada uno se crea la primera vez que se
 * usa: abrir la app no paga por el bloqueador si no se abre su hoja.
 */
class AppContainer(private val context: Context) {

    val blocklistRepository: BlocklistRepository by lazy {
        AssetBlocklistRepository(AssetBlocklistDataSource(context.assets))
    }

    val evaluateDomain: EvaluateDomainUseCase by lazy { EvaluateDomainUseCase(blocklistRepository) }

    /** El WebView y la hoja del bloqueador leen las mismas estadisticas. */
    val filterPlayerResponse: FilterPlayerResponseUseCase by lazy { FilterPlayerResponseUseCase() }

    /** Une el reproductor con el servicio de la MediaSession. */
    val playbackCoordinator: PlaybackCoordinator by lazy { PlaybackCoordinator() }

    val privateDnsMonitor: PrivateDnsMonitor by lazy { ConnectivityPrivateDnsMonitor(context) }

    val filterController: FilterController by lazy { VpnFilterController(context) }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as AdBlockerApplication).container
