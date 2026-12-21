package dev.nuvora.player

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal fun providerOrigin(address: String): String {
    val uri = URI(address)
    require(address.length <= 16384 && uri.scheme in listOf("https", "http") && uri.rawFragment == null &&
        uri.rawUserInfo == null && uri.host != null && !uri.host.endsWith('.') &&
        uri.port in -1..65535 && uri.port != 0 && uri.rawAuthority.length <= 504)
    return mediaOrigin("${uri.scheme}://${uri.rawAuthority}")
}

// Reject excessive nesting and duplicate keys. Android's JSONObject(String)
// alone also accepts comments and trailing data.
internal fun providerJson(text: String): Any = JsonReader(text.reader()).use { reader ->
    var remaining = 60000
    fun value(depth: Int): Any {
        require(depth <= 24 && --remaining >= 0)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val row = JSONObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(key.length <= 256 && !row.has(key))
                    row.put(key, value(depth + 1))
                }
                reader.endObject()
                row
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                val list = JSONArray()
                while (reader.hasNext()) list.put(value(depth + 1))
                reader.endArray()
                list
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) } }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> throw IOException()
        }
    }
    val result = value(0)
    require(reader.peek() == JsonToken.END_DOCUMENT)
    result
}
