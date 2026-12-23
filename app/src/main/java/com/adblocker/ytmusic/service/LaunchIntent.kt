package com.adblocker.ytmusic.service

import android.content.Context
import android.content.Intent

/** Abre la pantalla de la app sin que los servicios tengan que conocerla. */
internal fun launchIntent(context: Context): Intent =
    requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
