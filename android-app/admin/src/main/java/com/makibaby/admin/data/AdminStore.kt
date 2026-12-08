package com.makibaby.admin.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.makibaby.admin.BuildConfig
import com.makibaby.sleep.data.local.MonitorSettings
import com.makibaby.sleep.data.remote.AdminAuthSession
import java.util.UUID

class AdminStore(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        runCatching {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                "makibaby_admin_secure_store",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse {
            appContext.getSharedPreferences("makibaby_admin_fallback_store", Context.MODE_PRIVATE)
        }
    }

    fun getOrCreatePeerId(): String {
        val existing = prefs.getString("admin_peer_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "admin-${UUID.randomUUID()}"
        prefs.edit().putString("admin_peer_id", created).apply()
        return created
    }

    fun saveSession(session: AdminAuthSession) {
        prefs.edit()
            .putString("admin_token", session.token)
            .putString("admin_session_id", session.sessionId)
            .putString("admin_username", session.username)
            .putLong("admin_expires_at", session.expiresAtMillis)
            .apply()
    }

    fun clearSession() {
        prefs.edit()
            .remove("admin_token")
            .remove("admin_session_id")
            .remove("admin_username")
            .remove("admin_expires_at")
            .apply()
    }

    fun getToken(): String = prefs.getString("admin_token", null).orEmpty()

    fun getUsername(): String = prefs.getString("admin_username", "admin").orEmpty().ifBlank { "admin" }

    fun getBackendUrlOverride(): String = prefs.getString("backend_url_override", "").orEmpty()

    fun setBackendUrlOverride(url: String) {
        prefs.edit().putString("backend_url_override", url.trim()).apply()
    }

    fun getMonitorSettings(): MonitorSettings {
        return MonitorSettings(
            signalingUrl = getBackendUrlOverride(),
            defaultBackendUrl = BuildConfig.DEFAULT_BACKEND_URL
        )
    }

    fun resolveBaseUrl(): String = getMonitorSettings().resolveBackendBaseUrl()

    fun resolveWsUrl(): String = getMonitorSettings().effectiveSignalingUrl()
}
