package Models

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Persists only verified server entries so startup does not need to rescan every source. */
object VerifiedServerStore {
    private const val PREFERENCES = "verified_server_list"
    private const val SERVERS = "servers"

    /** Loads the last known verified list, returning an empty list for absent/corrupt data. */
    fun load(context: Context): List<VpnServer> {
        val serialized = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(SERVERS, null)
            ?: return emptyList()
        if (serialized.isBlank()) return emptyList()

        return try {
            val array = JSONArray(serialized)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val title = item.optString("title").takeIf(String::isNotBlank)
                    ?: return@mapNotNull null
                val configLink = item.optString("configLink").takeIf(String::isNotBlank)
                    ?: return@mapNotNull null
                val ping = item.optLong("configPingMs", -1L).takeIf { it >= 0L }
                VpnServer(title, configLink, ping)
            }
        } catch (error: JSONException) {
            Log.e("VPN_DIAG", "Could not read the saved verified server list", error)
            emptyList()
        }
    }

    fun save(context: Context, servers: List<VpnServer>) {
        val array = JSONArray()
        servers.forEach { server ->
            array.put(
                JSONObject()
                    .put("title", server.title)
                    .put("configLink", server.configLink)
                    .put("configPingMs", server.configPingMs ?: -1L)
            )
        }
        val saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(SERVERS, array.toString())
            .commit()
        if (!saved) {
            Log.e("VPN_DIAG", "Could not save the verified server list")
        }
    }
}
