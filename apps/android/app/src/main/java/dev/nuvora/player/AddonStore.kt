package dev.nuvora.player

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.MessageDigest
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
    private val positions = context.getSharedPreferences("addon-positions", Context.MODE_PRIVATE)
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
        val binding = listOf(scope, source.origin, source.id, type, video).joinToString("\u0000")
        return "$scope." + Base64.encodeToString(MessageDigest.getInstance("SHA-256")
            .digest(binding.toByteArray()), Base64.NO_WRAP)
    }

    fun clearPositions(scope: String) {
        val keys = positions.all.keys.filter { it.startsWith("$scope.") }
        positions.edit { keys.forEach { remove(it) } }
    }

    fun position(key: String) = positions.getLong(key, 0).coerceAtLeast(0)
    fun record(key: String, position: Position): Position {
        positions.edit {
            if (position.seconds == 0.0) remove(key) else putLong(key, (position.seconds * 1000).toLong())
        }
        return position
    }
}
