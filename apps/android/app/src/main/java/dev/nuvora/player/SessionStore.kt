package dev.nuvora.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.edit
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Preference identity survives sign-out, independently of the encrypted session.
@Synchronized internal fun installation(context: Context, origin: String): String {
    val preferences = context.getSharedPreferences("installations", Context.MODE_PRIVATE)
    val key = MessageDigest.getInstance("SHA-256").digest(serverOrigin(origin).toByteArray())
        .joinToString("") { "%02x".format(it) }
    preferences.getString(key, null)?.let { return it }
    val id = UUID.randomUUID().toString().replace("-", "")
    preferences.edit { putString(key, id) }
    return id
}

internal object Envelope {
    fun encrypt(key: SecretKey, payload: ByteArray, binding: ByteArray? = null,
                cipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")): ByteArray {
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        binding?.let { cipher.updateAAD(it) }
        return cipher.iv + cipher.doFinal(payload)
    }

    fun decrypt(key: SecretKey, bytes: ByteArray, binding: ByteArray? = null): ByteArray {
        require(bytes.size >= 29)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        binding?.let { cipher.updateAAD(it) }
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    fun seal(key: SecretKey, session: Session) = encrypt(key,
        listOfNotNull(session.origin, session.token, session.refresh).joinToString("\n").toByteArray())

    fun open(key: SecretKey, bytes: ByteArray): Session {
        require(bytes.size in 29..4096)
        val data = String(decrypt(key, bytes), Charsets.UTF_8)
        val fields = data.split('\n')
        require(fields.size in 2..3)
        return Session(fields[0], fields[1], fields.getOrNull(2))
    }
}

class SessionStore private constructor(context: Context, private val key: () -> SecretKey) {
    constructor(context: Context) : this(context, { keystoreKey("nuvora.connect.v1") })
    internal constructor(context: Context, secret: SecretKey) : this(context, { secret })
    private val file = AtomicFile(File(context.noBackupFilesDir, "connect.v1"))
    private val cache=AtomicFile(File(context.noBackupFilesDir,"managed-home.v1"))
    internal fun remember(api:Connect)=synchronized(Companion) {
        if(active.get()!==api || !api.supportsSync)return@synchronized
        val data=org.json.JSONObject().put("member",api.profile ?: return@synchronized)
            .put("home",api.shelves ?: return@synchronized)
        val bytes=Envelope.encrypt(key(),data.toString().toByteArray(),api.session.token.toByteArray())
        val stream=cache.startWrite()
        try { stream.write(bytes); cache.finishWrite(stream) }
        catch(e:Exception) { cache.failWrite(stream);throw e }
    }
    internal fun cached(api:Connect)=synchronized(Companion) {
        if(active.get()!==api || !cache.baseFile.exists())return@synchronized null
        val data=org.json.JSONObject(String(Envelope.decrypt(key(),cache.readFully(),api.session.token.toByteArray())))
        val member=data.getJSONObject("member")
        if(member.has("profileId") && (api.session.selected==0 || api.session.selected!=member.optInt("profileId")))return@synchronized null
        Screen.Home(api.bind(member),api.decodeHome(data.getJSONObject("home")),api.origin)
    }
    // A worker and the activity must share a single rotating token chain. The lock
    // protects only local state and disk writes, never an HTTP request.
    private companion object {
        var active = java.lang.ref.WeakReference<Connect>(null)
        var activePath: File? = null
    }

    internal fun client(login: Session? = null): Connect? = synchronized(Companion) {
        if (login != null) save(login)
        val current = login ?: restore() ?: return null
        active.get()?.let {
            if (activePath == file.baseFile && login == null) return it
        }
        lateinit var client: Connect
        client = Connect(current) { rotated ->
            synchronized(Companion) {
                check(active.get() === client)
                write(rotated)
            }
        }
        activePath = file.baseFile
        active = java.lang.ref.WeakReference(client)
        client
    }

    fun save(session: Session) = synchronized(Companion) {
        write(session)
        active.clear()
    }

    private fun write(session: Session) {
        val encrypted = Envelope.seal(key(), session)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun restore(): Session? = synchronized(Companion) {
        if (!file.baseFile.exists()) return null
        return try {
            Envelope.open(key(), file.readFully())
        } catch (e: Exception) {
            clear()
            throw e
        }
    }

    fun clear() = synchronized(Companion) {
        active.clear()
        file.delete()
        cache.delete()
    }
}

@Synchronized internal fun keystoreKey(alias: String): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(alias,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        .apply { init(spec) }.generateKey()
}
