package com.adblocker.ytmusic.domain.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest

/** Entre dos canciones hay un instante sin sonido: dormir la pagina ahi cortaria la siguiente. */
const val PAGE_REST_GRACE_MS = 30_000L

/** Ordenes que haran sonar algo: la pagina tiene que estar despierta para atenderlas. */
val PlayerCommand.needsAwakePage: Boolean
    get() = when (this) {
        PlayerCommand.Play, PlayerCommand.Next, PlayerCommand.Previous -> true
        PlayerCommand.Pause, PlayerCommand.Stop, is PlayerCommand.SeekTo -> false
    }

/**
 * `true` mientras la pagina deba seguir activa aunque la app no se vea: suena algo, acaba de
 * dejar de sonar o se pidio reproducir. Despues, `false`: Chromium ya puede frenarla.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun PlaybackCoordinator.pageAwake(graceMs: Long = PAGE_REST_GRACE_MS): Flow<Boolean> =
    merge(
        metadata.map { it.isPlaying }.distinctUntilChanged(),
        commands.filter { it.needsAwakePage },
    ).transformLatest {
        emit(true)
        if (!metadata.value.isPlaying) {
            delay(graceMs)
            emit(false)
        }
    }.distinctUntilChanged()
