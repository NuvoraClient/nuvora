package dev.nuvora.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ArtPriority { FOCUS, VISIBLE, NEARBY, BACKGROUND }

// Serialize by original, not decoded size. A second caller can reuse either the
// decoded image or the encrypted original before starting another HTTP request.
internal class ArtworkQueue(private val parallelism: () -> Int) {
    private class Ticket(val source: String, val priority: ArtPriority) {
        val ready = CompletableDeferred<Unit>()
    }
    private val waiting = mutableListOf<Ticket>()
    private val running = mutableMapOf<String, Ticket>()

    private fun advance() {
        while (running.size < parallelism()) {
            val allowExtra = running.values.none { it.priority >= ArtPriority.NEARBY }
            val next = waiting.asSequence()
                .filter { it.source !in running && (allowExtra || it.priority < ArtPriority.NEARBY) }
                .minByOrNull { it.priority } ?: return
            waiting.remove(next)
            running[next.source] = next
            next.ready.complete(Unit)
        }
    }

    suspend fun <T> run(source: String, priority: ArtPriority, action: suspend () -> T): T {
        val ticket = Ticket(source, priority)
        synchronized(this) {
            waiting.add(ticket)
            advance()
        }
        try {
            ticket.ready.await()
            currentCoroutineContext().ensureActive()
            return action()
        } finally {
            synchronized(this) {
                if (running[source] === ticket) running.remove(source) else waiting.remove(ticket)
                advance()
            }
        }
    }
}
