package com.adblocker.ytmusic.macrobenchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Genera el perfil que Android compila de antemano al instalar la app. El resultado se copia a
 * `app/src/main/baseline-prof.txt` y `app/src/main/baselineProfiles/startup-prof.txt`
 * (los pasos estan en el README).
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val profileRule = BaselineProfileRule()

    @Test
    fun startup() = profileRule.collect(
        packageName = TARGET_PACKAGE,
        includeInStartupProfile = true,
        filterPredicate = ::belongsToApp,
    ) {
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.text("Principal")), UI_TIMEOUT_MS)
    }

    /** Lo que se usa despues de arrancar: las pestañas y la hoja del bloqueador. */
    @Test
    fun navigation() = profileRule.collect(
        packageName = TARGET_PACKAGE,
        filterPredicate = ::belongsToApp,
    ) {
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.text("Principal")), UI_TIMEOUT_MS)
        device.findObject(By.text("Explorar"))?.click()
        device.waitForIdle()
        device.findObject(By.text("Bloqueador"))?.click()
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
    }

    private companion object {
        const val TARGET_PACKAGE = "com.adblocker.ytmusic.benchmark"
        const val UI_TIMEOUT_MS = 5_000L

        /** Las bibliotecas AndroidX ya traen su propio perfil dentro. */
        fun belongsToApp(rule: String): Boolean = "Lcom/adblocker/ytmusic/" in rule
    }
}
