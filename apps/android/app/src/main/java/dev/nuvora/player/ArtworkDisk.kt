package dev.nuvora.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

internal fun artworkDiskBudget(memoryMiB: Int) = when {
    memoryMiB <= 8 -> 64
    memoryMiB >= 24 -> 384
    else -> 192
} * 1024L * 1024L

// One byte limit across the installation. Access order is kept in memory
// and checkpointed in file times. The authenticated download time never moves.
internal class ArtworkDisk(private val root: File, private val budget: () -> Long) {
    companion object {
        private var shared: ArtworkDisk? = null
        @Synchronized fun open(cache: File): ArtworkDisk {
            val directory = File(cache,"catalog-art-v1")
            return shared?.takeIf { it.root == directory } ?: ArtworkDisk(directory) {
                CinemaNetwork.diskBudget
            }.also { shared = it }
        }

        private fun digest(value: String) = positionDigest(value).replace('/','_').replace('+','-')
    }

    private val sizes = LinkedHashMap<File,Long>(64,.75f,true)
    private val revisions = ConcurrentHashMap<String,Int>()
    private var initialized = false
    private var bytes = 0L

    private fun prepare() {
        if (!initialized) {
            // One stat per timestamp, even with thousands of entries on a slow TV.
            val files = root.listFiles().orEmpty().map { it to it.lastModified() }
            for ((file, _) in files.sortedBy { it.second }) {
                if (file.extension != "art") { file.delete(); continue }
                val size = file.length()
                sizes[file] = size
                bytes += size
            }
            initialized = true
        }
        while (bytes > budget() || sizes.size > 4096) {
            val oldest = sizes.entries.firstOrNull() ?: break
            discard(oldest.key)
        }
    }

    private fun discard(file: File) {
        bytes -= sizes.remove(file) ?: 0L
        file.delete()
    }

    @Synchronized fun remove(scope: String) {
        val prefix = digest(scope)
        revisions[prefix] = (revisions[prefix] ?: 0) + 1
        prepare()
        sizes.keys.filter { it.name.startsWith("$prefix.") }.forEach(::discard)
    }

    inner class Library(scope: String, private val key: SecretKey) {
        private val prefix = digest(scope)
        private val generation = revisions[prefix]
        val namespace = "$prefix.${generation ?: 0}"
        val active get() = generation == revisions[prefix]
        private fun file(id: String) = File(root,"$prefix.${digest(id)}.art")
        private fun binding(id: String, stamp: Long) = "art:$prefix:$id:$stamp".toByteArray()

        fun read(id: String): Pair<Long,ByteArray>? {
            val file = file(id)
            val length: Long
            val input = synchronized(this@ArtworkDisk) {
                prepare()
                if (!active || sizes[file] == null) return null
                length = file.length()
                if (length !in 37L..(MAX_CATALOG_ART+36L)) {
                    discard(file)
                    return null
                }
                // Throttle metadata writes for repeated access during scrolling.
                val now = System.currentTimeMillis()
                if (now - file.lastModified() > 60_000) file.setLastModified(now)
                runCatching { file.inputStream() }.getOrNull() ?: return null
            }
            return try {
                DataInputStream(input).use {
                    val stamp = it.readLong()
                    val payload = ByteArray(length.toInt() - 8)
                    it.readFully(payload)
                    stamp to Envelope.decrypt(key,payload,binding(id,stamp))
                }
            } catch (_: Exception) {
                // Android may reclaim cache files at any time. Treat bad
                // records as misses and replace them on the next valid fetch.
                null
            }
        }

        fun write(id: String, data: ByteArray, stamp: Long = System.currentTimeMillis()) {
            if (data.isEmpty() || data.size > MAX_CATALOG_ART || data.size + 36L > budget()) return
            val file = file(id)
            val payload = Envelope.encrypt(key,data,binding(id,stamp))
            val temp = synchronized(this@ArtworkDisk) {
                prepare()
                if (!active) return
                root.mkdirs()
                File.createTempFile("art-", ".tmp",root)
            }
            try {
                DataOutputStream(temp.outputStream()).use {
                    it.writeLong(stamp)
                    it.write(payload)
                }
                synchronized(this@ArtworkDisk) {
                    if (!active || !temp.renameTo(file)) return
                    val size = file.length()
                    bytes += size - (sizes.put(file,size) ?: 0L)
                    prepare()
                }
            } finally {
                temp.delete()
            }
        }
    }
}
