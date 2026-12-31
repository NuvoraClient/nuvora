package dev.nuvora.player

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

// Shared file framing with Nuvora Server. The purpose distinguishes a vault from a backup.
internal class PortableArchive private constructor(val material:ByteArray,private val purpose:String) {
    private val secret:SecretKey=SecretKeySpec(material,16,32,"AES")
    private val header=purpose.toByteArray()
    fun encrypt(value:JSONObject)=encrypt(value.toString().toByteArray())
    fun encrypt(value:ByteArray):String {
        val bytes=Envelope.encrypt(secret,value,header)
        return Base64.encodeToString(header+material.copyOf(16)+bytes,Base64.NO_WRAP)
    }
    fun decrypt(file:String):JSONObject {
        val raw=Base64.decode(file,Base64.NO_WRAP)
        require(raw.size>=53 && raw.copyOfRange(0,8).contentEquals(header))
        require(raw.copyOfRange(8,24).contentEquals(material.copyOf(16)))
        return JSONObject(String(Envelope.decrypt(secret,raw.copyOfRange(24,raw.size),header)))
            .also { require(it.getInt("version")==1 || purpose==FILE && it.getInt("version")==2 && it.optString("kind")=="offline") }
    }
    companion object {
        const val FILE="Nuvora01"
        const val VAULT="NVault01"
        fun fromKey(material:ByteArray,purpose:String=FILE):PortableArchive {
            require(material.size==48)
            return PortableArchive(material,purpose)
        }
        fun derive(password:String,file:String?=null,purpose:String=FILE):PortableArchive {
            require(password.length in 12..256)
            val salt=if(file==null)ByteArray(16).also { SecureRandom().nextBytes(it) }
                else Base64.decode(file.take(32),Base64.NO_WRAP).also {
                    require(it.size==24 && String(it.copyOf(8))==purpose)
                }.copyOfRange(8,24)
            val spec=PBEKeySpec(password.toCharArray(),salt,600000,256)
            try {
                val key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
                return fromKey(salt+key.encoded,purpose)
            }finally{spec.clearPassword()}
        }
    }
}
