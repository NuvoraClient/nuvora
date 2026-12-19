package dev.nuvora.player

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class Viewer(val id:String,val name:String,val avatar:String,val protected:Boolean)
internal fun String.offlineScope() = this=="local" || matches(Regex("local-[a-f0-9-]{36}"))

internal class LocalProfiles(context: Context) {
    private val store=context.getSharedPreferences("offline-profiles",Context.MODE_PRIVATE)
    private fun entries()=JSONObject(store.getString("entries",null) ?: """{"local":{"name":"Offline","avatar":"violet"}}""")
    fun list()=entries().let { data -> data.keys().asSequence().map { id ->
        val item=data.getJSONObject(id)
        Viewer(id,item.getString("name"),item.getString("avatar"),item.has("verifier"))
    }.toList() }

    private fun derive(pin:String,salt:ByteArray):ByteArray {
        val spec=PBEKeySpec(pin.toCharArray(),salt,210000,256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
    fun save(id:String?,name:String,pin:String?) {
        val data=entries()
        require(name.trim().length in 1..48 && (id==null || data.has(id)))
        val row=data.optJSONObject(id ?: "") ?: JSONObject().put("avatar",listOf("mint","rose","sky","amber","blue")[data.length()%5])
        row.put("name",name.trim())
        if(pin!=null) {
            if(pin.isBlank())row.remove("verifier") else {
                require(pin.matches(Regex("[0-9]{4,6}")))
                val salt=ByteArray(16).also { SecureRandom().nextBytes(it) }
                row.put("verifier",Base64.encodeToString(salt+derive(pin,salt),Base64.NO_WRAP))
            }
        }
        data.put(id ?: "local-"+UUID.randomUUID(),row)
        store.edit { putString("entries",data.toString()) }
    }
    fun unlock(id:String,pin:String):Boolean {
        val row=entries().getJSONObject(id)
        if(!row.has("verifier"))return true
        val now=System.currentTimeMillis()
        if(store.getLong("blocked.$id",0)>now)return false
        val bytes=Base64.decode(row.getString("verifier"),Base64.NO_WRAP)
        val ok=MessageDigest.isEqual(bytes.copyOfRange(16,bytes.size),derive(pin,bytes.copyOfRange(0,16)))
        val count=if(ok)0 else store.getInt("attempts.$id",0)+1
        store.edit { putInt("attempts.$id",count).putLong("blocked.$id",if(count>=5)now+60000 else 0) }
        return ok
    }
}
