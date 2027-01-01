package dev.nuvora.player

import kotlin.math.abs

// Translate one monotonic clock into another using the lowest latency sample
// of the last eight round trips. Neither device's time zone or wall clock matters.
internal class PartyClock {
    private val samples = ArrayDeque<Pair<Long, Long>>()
    private var offset = 0L
    private var driftSince: Long? = null
    private var lastSeek: Long? = null

    fun observe(sent: Long, received: Long, server: Long) {
        val elapsed = received - sent
        if (elapsed < 0) return
        if (samples.size == 8) samples.removeFirst()
        samples.addLast(elapsed to (server - received + elapsed / 2))
        offset = samples.minBy { it.first }.second
    }

    fun serverTime(local: Long) = local + offset

    fun correct(now: Long, actual: Long, target: Long, immediate: Boolean): Boolean {
        val drift = abs(actual - target)
        if (immediate || drift <= 500) {
            driftSince = null
            if (!immediate || drift < 75) return false
        } else {
            val since = driftSince ?: now.also { driftSince = it }
            if (now - since < 600 || lastSeek?.let { now - it < 3000 } == true) return false
        }
        driftSince = null
        lastSeek = now
        return true
    }
}
