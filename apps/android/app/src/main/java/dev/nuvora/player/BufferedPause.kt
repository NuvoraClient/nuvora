package dev.nuvora.player

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.InterruptedIOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

// Guard every upstream request, including adaptive manifests. A loader waiting for
// authorization must still be interruptible by Media3 on a seek or player release.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class BufferedPause {
    private val lock=ReentrantLock()
    private val allowed=lock.newCondition()
    private val active=mutableSetOf<Reader>()
    @Volatile private var paused=false
    private var released=false

    fun wrap(factory:DataSource.Factory)=DataSource.Factory { Reader(factory.createDataSource()) }

    fun pause()=lock.withLock { paused=true }

    // Only restart a byte-range transfer on a server that advertised support.
    // Continuous transports retain their reservation until the connection closes.
    fun drain():Boolean {
        val readers=lock.withLock { active.toList() }
        for(reader in readers) {
            // A transport can fail while closing an already consumed range.
            // Keep the reservation until the next check confirms the reader is idle.
            try { reader.suspendRange() } catch (_:java.io.IOException) { return false }
        }
        return lock.withLock { paused && !released && active.isEmpty() }
    }

    fun resume()=lock.withLock { paused=false; allowed.signalAll() }
    fun release()=lock.withLock { released=true; allowed.signalAll() }

    private inner class Reader(private val upstream:DataSource):DataSource by upstream {
        private var request:DataSpec?=null
        private var consumed=0L
        private var length=-1L
        private var open=false

        private fun start(spec:DataSpec):Long {
            lock.withLock {
                try { while(paused && !released)allowed.await() }
                catch(_:InterruptedException){ throw InterruptedIOException() }
                if(released)throw InterruptedIOException()
                active.add(this)
            }
            open=true
            return upstream.open(spec)
        }

        @Synchronized override fun open(dataSpec:DataSpec):Long {
            request=dataSpec
            consumed=0
            length=start(dataSpec)
            return length
        }

        @Synchronized override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
            if(this.length>=0 && consumed>=this.length)return -1
            if(!open)start(requireNotNull(request).subrange(consumed))
            val count=upstream.read(buffer,offset,length)
            if(count>0)consumed+=count
            return count
        }

        @Synchronized fun suspendRange() {
            if(!paused || !open || length<0)return
            if(upstream.responseHeaders.any { (key,values) ->
                key.equals("Accept-Ranges",true) && values.any { it.equals("bytes",true) } ||
                    key.equals("Content-Range",true) && values.any { it.startsWith("bytes ",true) }
            }) disconnect()
        }

        private fun disconnect() {
            if(!open)return
            open=false
            try { upstream.close() } finally { lock.withLock { active.remove(this) } }
        }

        @Synchronized override fun close() {
            request=null
            disconnect()
        }
    }
}
