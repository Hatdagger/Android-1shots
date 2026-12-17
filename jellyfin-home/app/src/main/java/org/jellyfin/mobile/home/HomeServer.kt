package org.jellyfin.mobile.home

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.jellyfin.mobile.setup.ConnectionHelper
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.extensions.systemApi
import timber.log.Timber

/**
 * Our own server: the app always starts on the internet address, looks for the same server on the
 * home network (Wi-Fi), and offers to switch to it. If the address in use stops answering, it falls
 * back to the other one.
 */
class HomeServer(
    context: Context,
    private val jellyfin: Jellyfin,
    private val connectionHelper: ConnectionHelper,
) {
    private val prefs = context.getSharedPreferences("home_server", Context.MODE_PRIVATE)

    /** The address used away from home. */
    val remoteUrl: String get() = REMOTE_URL

    /** The last home network address that worked, if any. */
    var lanUrl: String?
        get() = prefs.getString(KEY_LAN_URL, null)
        set(value) = prefs.edit { putString(KEY_LAN_URL, value) }

    /** Switch to the home network without asking. */
    var alwaysSwitch: Boolean
        get() = prefs.getBoolean(KEY_ALWAYS_SWITCH, false)
        set(value) = prefs.edit { putBoolean(KEY_ALWAYS_SWITCH, value) }

    fun isOurs(hostname: String?): Boolean =
        hostname != null && (same(hostname, remoteUrl) || same(hostname, lanUrl))

    fun isRemote(hostname: String?): Boolean = hostname != null && same(hostname, remoteUrl)

    /**
     * Looks for our server on the local network. Returns its address when it answers there, otherwise null.
     */
    suspend fun findOnHomeNetwork(): Found? = withContext(Dispatchers.IO) {
        val serverId = publicInfo(remoteUrl, REMOTE_TIMEOUT_MS)?.first

        // The address that worked last time is the quickest to check
        lanUrl?.let { saved ->
            val info = publicInfo(saved, LAN_TIMEOUT_MS)
            if (info != null && (serverId == null || info.first == serverId)) return@withContext Found(saved, info.second)
        }

        val discovered = withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) {
            connectionHelper.discoverServersAsFlow().toList()
        }.orEmpty()
        Timber.i("Home network scan found %s", discovered.map { it.address })

        for (server in discovered) {
            if (serverId != null && server.id != serverId) continue
            val info = publicInfo(server.address, LAN_TIMEOUT_MS) ?: continue
            if (serverId != null && info.first != serverId) continue
            return@withContext Found(server.address.trimEnd('/'), server.name.ifBlank { info.second })
        }
        null
    }

    /** The other address to try when [hostname] stops answering, or null when there isn't one. */
    fun fallbackFor(hostname: String): String? = when {
        same(hostname, remoteUrl) -> lanUrl
        same(hostname, lanUrl) -> remoteUrl
        else -> null
    }

    private suspend fun publicInfo(url: String, timeoutMs: Long): Pair<String?, String>? =
        withTimeoutOrNull(timeoutMs) {
            try {
                val info by jellyfin.createApi(baseUrl = url).systemApi.getPublicSystemInfo()
                info.id to (info.serverName ?: "Jellyfin")
            } catch (e: Exception) {
                Timber.i("No answer from %s: %s", url, e.message)
                null
            }
        }

    data class Found(val address: String, val name: String)

    companion object {
        const val REMOTE_URL = "https://24-4-51-249.sslip.io"

        private const val KEY_LAN_URL = "lan_url"
        private const val KEY_ALWAYS_SWITCH = "always_switch"
        private const val REMOTE_TIMEOUT_MS = 8_000L
        private const val LAN_TIMEOUT_MS = 3_000L
        private const val DISCOVERY_TIMEOUT_MS = 4_000L

        /** Sign-in carried over to the next address, so switching doesn't ask for the password again. */
        @Volatile
        private var carriedCredentials: Pair<String, String>? = null

        fun carryCredentials(targetHost: String, credentials: String?) {
            carriedCredentials = credentials?.let { targetHost to it }
        }

        /** JavaScript that stores the carried sign-in for [host], or null when there's nothing to carry. */
        fun takeCredentialScript(host: String): String? {
            val (target, credentials) = carriedCredentials ?: return null
            if (!same(target, host)) return null
            carriedCredentials = null
            val rewritten = try {
                val json = Json.parseToJsonElement(credentials).jsonObject
                val servers = json["Servers"]?.jsonArray ?: return null
                val updated = JsonArray(
                    servers.map { server ->
                        JsonObject(server.jsonObject + ("ManualAddress" to JsonPrimitive(host.trimEnd('/'))))
                    },
                )
                JsonObject(json + ("Servers" to updated)).toString()
            } catch (e: Exception) {
                Timber.e(e, "Could not read sign-in to carry over")
                return null
            }
            return "try{window.localStorage.setItem('jellyfin_credentials'," +
                JsonPrimitive(rewritten).toString() + ");}catch(e){}\n"
        }

        private val failedHosts = mutableSetOf<String>()

        /** Remembers that [host] stopped answering. */
        @Synchronized
        fun markFailed(host: String) {
            failedHosts.add(host.trimEnd('/').lowercase())
        }

        @Synchronized
        fun hasFailed(host: String): Boolean = host.trimEnd('/').lowercase() in failedHosts

        /** A working connection clears the failures, so later drops can fall back again. */
        @Synchronized
        fun connected(@Suppress("UNUSED_PARAMETER") host: String) {
            failedHosts.clear()
        }

        private fun same(a: String?, b: String?): Boolean =
            a != null && b != null && a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)
    }
}
