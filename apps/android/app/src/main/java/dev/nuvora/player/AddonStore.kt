package dev.nuvora.player

import android.content.Context
import android.util.Base64
import javax.crypto.SecretKey
import org.json.JSONArray
import org.json.JSONObject

internal data class AddonPolicy(val revision: Int = 0, val personal: Boolean = true,
    val rules: Map<String, String> = emptyMap()) {
    val required get() = rules.filterValues { it == "required" }.keys.map { "$it/manifest.json" }
    fun permits(origin: String) = rules[origin]?.let { it != "blocked" } ?: personal
}

internal data class Installation(val addon: Addon, val enabled: Boolean = true, val managed: Boolean = false,
    val success: Long = System.currentTimeMillis(), val failed: Boolean = false)

internal class AddonStore(context: Context, private val key: () -> SecretKey = { keystoreKey("nuvora.addons.v1") }) {
    private val positions = DevicePositions(context, "addon-positions")
    private val preferences = context.getSharedPreferences("addons", Context.MODE_PRIVATE)

    fun read(scope: String): List<Installation> {
        val data = preferences.getString(scope, null) ?: return emptyList()
        val rows = JSONArray(String(Envelope.decrypt(key(), Base64.decode(data, Base64.NO_WRAP), scope.toByteArray())))
        return List(rows.length()) {
            val row = rows.getJSONObject(it)
            Installation(Addon(row.getString("address"), row.getJSONObject("manifest")),
                row.getBoolean("enabled"), row.getBoolean("managed"), row.getLong("success"), row.getBoolean("failed"))
        }
    }

    @android.annotation.SuppressLint("UseKtx")
    fun save(scope: String, records: List<Installation>) {
        require(records.count { !it.managed } <= 12 && records.count { it.managed } <= 12)
        val rows = JSONArray()
        for (row in records) rows.put(JSONObject().put("address", row.addon.address)
            .put("manifest", row.addon.raw).put("enabled", row.enabled).put("managed", row.managed)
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
