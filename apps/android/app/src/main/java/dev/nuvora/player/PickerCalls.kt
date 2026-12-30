package dev.nuvora.player

import java.net.HttpURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement

// A picker can be closed while a blocking read is in progress. Propagate its
// own connection set across dispatchers, leaving playback and sync alone.
internal class PickerCalls {
    private val active = mutableSetOf<HttpURLConnection>()
    private var closed = false
    val context = current.asContextElement(this)

    @Synchronized private fun add(connection: HttpURLConnection) {
        if (closed) throw CancellationException("Source picker closed")
        active.add(connection)
    }

    fun cancel() {
        val pending = synchronized(this) {
            closed = true
            active.toList().also { active.clear() }
        }
        // A platform disconnect may itself wait for a socket lock.
        for (connection in pending) Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            runCatching { connection.disconnect() }
        }
    }

    companion object {
        private val current = ThreadLocal<PickerCalls?>()

        fun register(connection: HttpURLConnection) {
            current.get()?.add(connection)
        }

        fun close(connection: HttpURLConnection) {
            current.get()?.let { calls -> synchronized(calls) { calls.active.remove(connection) } }
            connection.disconnect()
        }
    }
}
