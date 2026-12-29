package dev.rift.archive

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager

internal fun Context.searchConstrained(): Boolean =
    getSystemService(ActivityManager::class.java)?.isLowRamDevice == true ||
        getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
