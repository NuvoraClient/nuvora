package dev.nuvora.player

import android.content.Context
import android.util.Base64
import javax.crypto.SecretKey
import org.json.JSONArray
import org.json.JSONObject

internal data class Installation(val addon: Addon, val enabled: Boolean = true,
    val success: Long = System.currentTimeMillis(), val failed: Boolean = false)

internal class AddonStore(context: Context, private val key: () -> SecretKey = { keystoreKey("nuvora.addons.v1") }) {
    private val positions = DevicePositions(context, "addon-positions")
    private val preferences = context.getSharedPreferences("addons", Context.MODE_PRIVATE)

    fun read(scope: String): List<Installation> {
        val data = preferences.getString(scope, null) ?: return emptyList()
        val rows = JSONArray(String(Envelope.decrypt(key(), Base64.decode(data, Base64.NO_WRAP), scope.toByteArray())))
        return (0 until rows.length()).mapNotNull {
            val row = rows.getJSONObject(it)
            // Ignore manifests previously installed by a server rule.
            if (row.optBoolean("managed")) return@mapNotNull null
            Installation(Addon(row.getString("address"), row.getJSONObject("manifest"),row.strings("hidden"),playlist=row.optString("playlist").ifBlank { null }),
                row.getBoolean("enabled"), row.getLong("success"), row.getBoolean("failed"))
        }
    }

    @android.annotation.SuppressLint("UseKtx")
    fun save(scope: String, records: List<Installation>) {
        require(records.size <= 12)
        val rows = JSONArray()
        for (row in records) rows.put(JSONObject().put("address", row.addon.address)
            .put("manifest", row.addon.raw).put("playlist",row.addon.playlist).put("hidden",JSONArray(row.addon.hidden)).put("enabled", row.enabled)
            .put("success", row.success).put("failed", row.failed))
        val data = Envelope.encrypt(key(), rows.toString().toByteArray(), scope.toByteArray())
        val editor = preferences.edit()
        editor.putString(scope, Base64.encodeToString(data, Base64.NO_WRAP))
        check(editor.commit())
    }

    // Never use a transient stream URL or a numeric playlist media ID for addon progress.
    fun progressKey(scope: String, source: Addon, type: String, video: String): String {
        return "$scope." + positionDigest(scope, source.origin, source.id, type, video)
    }

    fun clearPositions(scope: String) = positions.clear(scope)
    fun position(key: String) = positions.position(key)
    fun record(key: String, position: Position) = positions.record(key, position)
}
