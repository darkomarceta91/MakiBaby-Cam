package com.makibaby.sleep.cast

import android.content.Context
import android.view.View
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.data.remote.CastSessionInfo
import org.json.JSONObject
import java.util.concurrent.Executors

object CastHelper {
    const val CAST_NAMESPACE = "urn:x-cast:com.makibaby.sleep"
    private val castExecutor = Executors.newSingleThreadExecutor()

    /**
     * Cast dugme se prikazuje ISKLJUČIVO kada je CAST_APP_ID zaista konfigurisan i na serveru i u aplikaciji.
     */
    fun isCastAvailable(remoteCastAppId: String): Boolean {
        return BuildConfig.CAST_APP_ID.isNotBlank() && remoteCastAppId.isNotBlank()
    }

    fun bindMediaRouteButton(context: Context, button: MediaRouteButton) {
        runCatching {
            CastButtonFactory.setUpMediaRouteButton(context, button)
        }
    }

    fun sendStartCastCommand(
        context: Context,
        sessionInfo: CastSessionInfo,
        cameraName: String,
        onStatus: (String) -> Unit
    ) {
        runCatching {
            CastContext.getSharedInstance(context, castExecutor)
                .addOnSuccessListener { castCtx ->
                    val session = castCtx.sessionManager.currentCastSession
                    if (session == null || !session.isConnected) {
                        onStatus("Prvo izaberite TV uređaj pomoću Cast ikonice.")
                        return@addOnSuccessListener
                    }
                    val payload = JSONObject().apply {
                        put("type", "START_CAST_MONITOR")
                        put("castToken", sessionInfo.castToken)
                        put("signalingWsUrl", sessionInfo.signalingWsUrl)
                        put("iceEndpoint", sessionInfo.iceEndpoint)
                        put("cameraName", cameraName)
                    }.toString()

                    session.sendMessage(CAST_NAMESPACE, payload)
                        .setResultCallback { status ->
                            if (status.isSuccess) {
                                onStatus("Slika je poslata na vaš TV.")
                            } else {
                                onStatus("Slanje na TV nije uspelo.")
                            }
                        }
                }
                .addOnFailureListener {
                    onStatus("Google Cast servis trenutno nije dostupan na ovom telefonu.")
                }
        }.onFailure {
            onStatus("Google Cast servis trenutno nije dostupan na ovom telefonu.")
        }
    }

    fun createSessionListener(onConnected: () -> Unit): SessionManagerListener<CastSession> {
        return object : SessionManagerListener<CastSession> {
            override fun onSessionStarted(session: CastSession, sessionId: String) = onConnected()
            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = onConnected()
            override fun onSessionStarting(session: CastSession) {}
            override fun onSessionStartFailed(session: CastSession, error: Int) {}
            override fun onSessionEnding(session: CastSession) {}
            override fun onSessionEnded(session: CastSession, error: Int) {}
            override fun onSessionResuming(session: CastSession, sessionId: String) {}
            override fun onSessionResumeFailed(session: CastSession, error: Int) {}
            override fun onSessionSuspended(session: CastSession, reason: Int) {}
        }
    }

    fun buildMediaRouteButton(context: Context): View {
        return MediaRouteButton(context).apply {
            bindMediaRouteButton(context, this)
        }
    }
}
