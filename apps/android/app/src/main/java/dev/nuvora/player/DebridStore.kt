package dev.nuvora.player

import android.content.Context
import android.util.Base64
import javax.crypto.SecretKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal class CloudAccount(val profile: CloudProfile, val token: CloudToken)

internal class DebridStore(context: Context, private val key: () -> SecretKey) {
    private val preferences = context.getSharedPreferences("debrid", Context.MODE_PRIVATE)
    val positions = DevicePositions(context, "debrid-positions")

    @Synchronized private fun read(scope: String): List<CloudAccount> {
        val data = preferences.getString(scope, null) ?: return emptyList()
        val rows = JSONArray(String(Envelope.decrypt(key(), Base64.decode(data, Base64.NO_WRAP), scope.toByteArray())))
        var legacy = false
        val accounts = List(rows.length()) {
            val row = rows.getJSONObject(it)
            fun optional(field: String) = if (row.isNull(field)) null else row.getString(field)
            val service = DebridService.valueOf(row.getString("service"))
            val binding = optional("binding") ?: run {
                legacy = true
                positionDigest(service.name, row.getString("id"))
            }
            CloudAccount(CloudProfile(service, binding, row.getString("plan"), row.optLong("until").takeIf { it > 0 },
                row.getBoolean("enabled")), CloudToken(row.getString("access"), optional("client"),
                optional("secret"), optional("refresh"), row.getLong("expires")))
        }
        if (legacy) save(scope, accounts)
        return accounts
    }

    @android.annotation.SuppressLint("UseKtx")
    private fun save(scope: String, records: List<CloudAccount>) {
        if (records.size > 12) throw CloudFailure(R.string.cloud_full)
        val rows = JSONArray()
        for (record in records) {
            val p = record.profile
            val t = record.token
            rows.put(JSONObject().put("service", p.service.name).put("binding", p.binding)
                .put("plan", p.plan).put("until", p.until).put("enabled", p.enabled).put("access", t.access)
                .put("client", t.client).put("secret", t.secret).put("refresh", t.refresh).put("expires", t.expires))
        }
        val encrypted = Envelope.encrypt(key(), rows.toString().toByteArray(), scope.toByteArray())
        check(preferences.edit().putString(scope, Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
    }

    // Migrate inactive account scopes too. An unavailable key in one scope must not block others.
    fun migrateProfiles() {
        for (scope in preferences.all.keys) runCatching { read(scope) }
    }

    @Synchronized fun portable(scope:String)=JSONArray().apply {
        for(record in this@DebridStore.read(scope))if(record.profile.service!=DebridService.REAL)put(JSONObject()
            .put("service",record.profile.service.name).put("enabled",record.profile.enabled).put("token",record.token.access))
    }

    @Synchronized fun applyOrder(scope:String,rows:List<JSONObject>) {
        val saved=read(scope)
        val choices=rows.map { it.getString("label") }
        val ordered=saved.map { account ->
            val label=account.profile.service.label
            val rank=choices.indexOf(label)
            if(rank<0 || choices.count { it==label }!=1 || saved.count { it.profile.service.label==label }!=1)
                Int.MAX_VALUE to account
            else rank to CloudAccount(account.profile.copy(enabled=rows[rank].getBoolean("enabled")),account.token)
        }.sortedBy { it.first }.map { it.second }
        if(ordered.map { it.profile }!=saved.map { it.profile })save(scope,ordered)
    }

    fun profiles(scope: String) = read(scope).map { it.profile }

    @Synchronized fun link(scope: String, profile: CloudProfile, token: CloudToken) {
        val rows = read(scope).toMutableList()
        val index = rows.indexOfFirst { it.profile.matches(profile) }
        if (index >= 0) rows[index] = CloudAccount(profile.copy(enabled = rows[index].profile.enabled), token)
        else rows.add(CloudAccount(profile, token))
        save(scope, rows)
    }

    @Synchronized fun edit(scope: String, reviewed: List<CloudProfile>, profile: CloudProfile, edit: CloudEdit) {
        val rows = read(scope).toMutableList()
        // A plan or expiry refresh does not change the reviewed order or enabled state.
        require(rows.size == reviewed.size && rows.indices.all { i ->
            rows[i].profile.matches(reviewed[i]) && rows[i].profile.enabled == reviewed[i].enabled
        })
        val index = reviewed.indexOf(profile)
        val account = rows.removeAt(index)
        when (edit) {
            CloudEdit.UP -> rows.add(index - 1, account)
            CloudEdit.DOWN -> rows.add(index + 1, account)
            CloudEdit.TOGGLE -> rows.add(index, CloudAccount(account.profile.copy(enabled = !profile.enabled), account.token))
            CloudEdit.REMOVE -> Unit
        }
        save(scope, rows)
        if (edit == CloudEdit.REMOVE) positions.clear(profile.prefix(scope))
    }

    // Serialized on the library's cloud dispatcher. Always reload the latest rotated credentials.
    suspend fun api(scope: String, profile: CloudProfile, transport: DebridTransport): DebridApi {
        val account = read(scope).single { it.profile.matches(profile) && it.profile.enabled }
        var token = account.token
        if (profile.service == DebridService.REAL && token.expires <= epochSeconds() + 30) {
            token = transport.token(requireNotNull(token.client), requireNotNull(token.secret), requireNotNull(token.refresh))
            link(scope, account.profile, token)
        }
        val api = DebridApi(profile.service, token, transport)
        val fresh = api.profile()
        if (!fresh.matches(profile)) throw CloudFailure(R.string.cloud_denied)
        currentCoroutineContext().ensureActive()
        if (fresh != account.profile) link(scope, fresh, token)
        return api
    }
}

internal fun CloudProfile.prefix(scope: String) = "$scope." + binding
internal fun CloudProfile.positionKey(scope: String, file: CloudItem) =
    prefix(scope) + "." + positionDigest(file.parent, file.id, file.name, file.size.toString())
