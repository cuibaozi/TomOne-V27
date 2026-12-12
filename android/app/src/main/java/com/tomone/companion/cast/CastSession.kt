package com.tomone.companion.cast

import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Each worker and all its child threads can only access their own TMV1 transport. */
internal class CastSession(val id: Long) {
    val stopReq = AtomicBoolean()
    val pausedFlag = AtomicBoolean()
    val seekReqMs = AtomicLong(-1L)
    @Volatile var worker: Thread? = null

    private val socket = AtomicReference<Socket?>()
    private val request = AtomicReference<HttpURLConnection?>()
    private val writeLock = Any()
    @Volatile private var out: BufferedOutputStream? = null

    fun checkRunning() {
        if (stopReq.get()) throw InterruptedException()
    }

    // Called before a chat/URL request first touches the network and again in its finally.
    fun trackRequest(connection: HttpURLConnection?) {
        request.set(connection)
        if (connection != null) checkRunning()
    }

    fun connectAndAuth(host: String, token: String) {
        checkRunning()
        val sock = Socket()
        // Register before connect. If cancellation raced registration, finally closes the socket.
        socket.set(sock)
        checkRunning()
        try {
            sock.connect(InetSocketAddress(host.trim(), 8081), 6000)
        } catch (e: Exception) {
            checkRunning()
            throw IllegalStateException("无法连接汤姆猫 ${host.trim()}:8081，请确认手机和猫在同一局域网", e)
        }
        sock.tcpNoDelay = true
        sock.soTimeout = 10000
        synchronized(writeLock) {
            checkRunning()
            out = BufferedOutputStream(sock.getOutputStream(), 32768)
            sendFrameLocked(0x05, 0, token.trim().toByteArray(Charsets.UTF_8))
        }
        Thread.sleep(120)
    }

    fun sendFrameLocked(ftype: Int, flags: Int, payload: ByteArray, length: Int = payload.size) {
        synchronized(writeLock) {
            checkRunning()
            val writer = out ?: throw IllegalStateException("连接已断开")
            val hdr = byteArrayOf(
                'T'.code.toByte(), 'M'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte(),
                ftype.toByte(), flags.toByte(), length.toByte(), (length ushr 8).toByte(),
            )
            writer.write(hdr)
            if (length > 0) writer.write(payload, 0, length)
            writer.flush()
        }
    }

    /** Empty control frames are ignored by the receiver and keep its read deadline alive. */
    fun waitWhilePaused(): Long {
        if (!pausedFlag.get()) return 0L
        val started = System.nanoTime()
        var lastBeat = started
        while (pausedFlag.get() && !stopReq.get()) {
            val now = System.nanoTime()
            if (now - lastBeat >= 3_000_000_000L) {
                sendFrameLocked(0x04, 0, byteArrayOf())
                lastBeat = now
            }
            Thread.sleep(25)
        }
        checkRunning()
        return System.nanoTime() - started
    }

    fun cancel() {
        if (!stopReq.compareAndSet(false, true)) return
        // Never wait for a blocked write/flush on the caller (often the Android UI thread).
        thread(name = "tom-cast-close-$id") {
            closeTransport()
            worker?.interrupt()
            try { request.getAndSet(null)?.disconnect() } catch (_: Exception) {}
        }
    }

    fun closeTransport() {
        out = null
        try { socket.getAndSet(null)?.close() } catch (_: Exception) {}
    }
}
