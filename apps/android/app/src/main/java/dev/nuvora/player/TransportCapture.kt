package dev.nuvora.player

import android.os.SystemClock
import java.io.EOFException
import java.io.InputStream

// Split a continuous 188-byte transport stream without holding the recording in RAM.
// Use the programme clock for duration, including when a server sends a burst of data.
internal fun captureTransport(input: InputStream, files: CaptureFiles, check: () -> Unit, ready: () -> Unit) {
    files.configure(listOf(CaptureTrack("ts")))
    val packet = ByteArray(188)
    fun octet(i: Int) = packet[i].toInt() and 255
    var readBytes = 0
    fun readPacket(): Boolean {
        var offset = 0
        while (offset < packet.size) {
            val n = input.read(packet, offset, packet.size - offset)
            if (n < 0) {
                if (offset > 0) throw EOFException()
                return false
            }
            offset += n
        }
        supported(octet(0) == 0x47 && octet(3) and 0xc0 == 0)
        readBytes += 188
        if (readBytes >= 65536) {
            check()
            readBytes = 0
        }
        return true
    }

    var pat: ByteArray? = null
    var pmt: ByteArray? = null
    var pmtPid = -1
    var clockPid = -1
    var clock = -1L
    var cut = files.count > 0
    var more = readPacket()
    if (!more) throw EOFException()
    while (more) {
        check()
        files.raw(cut, check) { out ->
            var start = clock
            val opened = SystemClock.elapsedRealtime()
            var packets = 0
            var duration = 0.0
            while (more) {
                val pid = (octet(1) and 31) * 256 + octet(2)
                val adaptation = octet(3) and 32 != 0
                val flags = if (adaptation && octet(4) > 0) octet(5) else 0
                if (flags and 16 != 0 && octet(4) >= 7 && (clockPid == -1 || clockPid == pid)) {
                    clockPid = pid
                    clock = (octet(6).toLong() shl 25) + (octet(7) shl 17) + (octet(8) shl 9) +
                        (octet(9) shl 1) + (octet(10) shr 7)
                    if (start < 0) start = clock
                }
                val elapsed = if (start < 0) 0.0 else ((clock - start) and 0x1ffffffffL) / 90000.0
                if (elapsed in 0.001..30.0) duration = elapsed
                else if (packets % 128 == 0) duration = (SystemClock.elapsedRealtime() - opened) / 1000.0

                // Prefer a table or random access boundary. Repeat the programme
                // tables when a new segment would start on an elementary stream.
                val payloadStart = octet(1) and 64 != 0 && octet(3) and 16 != 0
                if (packets > 0 && duration >= 2.0 &&
                    (pid == 0 || flags and 64 != 0 || duration >= 5 && payloadStart || duration >= 10)) break
                if (packets == 0 && pid != 0) {
                    pat?.let { out.write(it) }
                    pmt?.let { out.write(it) }
                }
                if (payloadStart && pid == 0) {
                    val offset = if (adaptation) 5 + octet(4) else 4
                    if (offset < 188) {
                        val table = offset + 1 + octet(offset)
                        if (table + 12 <= 188 && octet(table) == 0) {
                            pat = packet.clone()
                            pmtPid = (octet(table + 10) and 31) * 256 + octet(table + 11)
                        }
                    }
                }
                if (payloadStart && pid == pmtPid) pmt = packet.clone()
                out.write(packet)
                packets++
                more = readPacket()
            }
            duration.coerceAtLeast(0.25)
        }
        ready()
        cut = false
    }
}
