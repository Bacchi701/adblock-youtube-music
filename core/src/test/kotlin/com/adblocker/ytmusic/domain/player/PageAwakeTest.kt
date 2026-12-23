package com.adblocker.ytmusic.domain.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PageAwakeTest {

    private val coordinator = PlaybackCoordinator()
    private val states = mutableListOf<Boolean>()

    private fun TestScope.observe() {
        backgroundScope.launch { coordinator.pageAwake(GRACE_MS).collect(states::add) }
        runCurrent()
    }

    private fun TestScope.playing(playing: Boolean) {
        coordinator.updateMetadata { it.copy(isPlaying = playing) }
        runCurrent()
    }

    private fun TestScope.waitMs(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun `sin musica la pagina descansa tras el margen`() = runTest {
        observe()
        assertEquals(listOf(true), states)
        waitMs(GRACE_MS)
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun `mientras suena no descansa nunca`() = runTest {
        observe()
        playing(true)
        waitMs(GRACE_MS * 100)
        assertEquals(listOf(true), states)
    }

    @Test
    fun `el silencio entre dos canciones no la duerme`() = runTest {
        observe()
        playing(true)
        playing(false)
        waitMs(GRACE_MS - 1)
        playing(true)
        waitMs(GRACE_MS * 10)
        assertEquals(listOf(true), states)
    }

    @Test
    fun `una orden de reproducir la despierta y vuelve a descansar si nada suena`() = runTest {
        observe()
        waitMs(GRACE_MS)
        coordinator.send(PlayerCommand.Play)
        runCurrent()
        assertEquals(listOf(true, false, true), states)
        waitMs(GRACE_MS)
        assertEquals(listOf(true, false, true, false), states)
    }

    @Test
    fun `pausar desde la notificacion no la despierta`() = runTest {
        observe()
        waitMs(GRACE_MS)
        coordinator.send(PlayerCommand.Pause)
        coordinator.send(PlayerCommand.Stop)
        runCurrent()
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun `cambiar la posicion no reinicia el margen`() = runTest {
        observe()
        waitMs(GRACE_MS - 1)
        coordinator.updateMetadata { it.copy(positionMs = 5_000) }
        waitMs(1)
        assertEquals(listOf(true, false), states)
    }

    private companion object {
        const val GRACE_MS = 1_000L
    }
}
