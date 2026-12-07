package com.makibaby.sleep.cast

import android.content.Context
import android.view.View
import com.makibaby.sleep.data.remote.CastSessionInfo

/**
 * TV build flavor nema Google Cast sender UI.
 */
object CastHelper {
    fun isCastAvailable(remoteCastAppId: String): Boolean = false
    fun buildMediaRouteButton(context: Context): View = View(context)
    fun sendStartCastCommand(
        context: Context,
        sessionInfo: CastSessionInfo,
        cameraName: String,
        onStatus: (String) -> Unit
    ) {
        onStatus("Cast slanje je dostupno samo sa mobilnog telefona.")
    }
}
