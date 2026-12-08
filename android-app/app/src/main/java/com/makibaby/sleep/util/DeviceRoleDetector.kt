package com.makibaby.sleep.util

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import com.makibaby.sleep.BuildConfig

object DeviceRoleDetector {

    /**
     * Pouzdano razlikuje Android TV / Google TV uređaje od telefona, tableta i preklopnih uređaja.
     * Tableti i veliki ekrani se nikada ne klasifikuju kao TV jer nemaju UI_MODE_TYPE_TELEVISION ni LEANBACK.
     */
    fun isTvDevice(context: Context): Boolean {
        if (BuildConfig.IS_TV_FLAVOR) return true
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isTvMode = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val pm = context.packageManager
        val hasLeanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        val hasTouch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        return isTvMode || (hasLeanback && !hasTouch)
    }

    fun isAggressiveBatteryOem(): Boolean {
        val m = Build.MANUFACTURER.lowercase()
        return m in setOf(
            "xiaomi", "redmi", "poco", "huawei", "honor",
            "oppo", "realme", "vivo", "oneplus", "samsung"
        )
    }
}
