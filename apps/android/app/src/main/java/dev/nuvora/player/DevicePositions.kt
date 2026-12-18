package dev.nuvora.player

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.MessageDigest

internal fun positionDigest(vararg values: String): String = Base64.encodeToString(
    MessageDigest.getInstance("SHA-256").digest(values.joinToString("\u0000").toByteArray()), Base64.NO_WRAP)

internal class DevicePositions(context: Context, name: String) {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun clear(scope: String) {
        val keys = preferences.all.keys.filter { it.startsWith("$scope.") }
        preferences.edit { keys.forEach { remove(it) } }
    }

    fun position(key: String) = preferences.getLong(key, 0).coerceAtLeast(0)
    fun record(key: String, position: Position): Position {
        preferences.edit {
            if (position.seconds == 0.0) remove(key) else putLong(key, (position.seconds * 1000).toLong())
        }
        return position
    }
}
