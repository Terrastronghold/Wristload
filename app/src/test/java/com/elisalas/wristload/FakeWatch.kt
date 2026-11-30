package com.elisalas.wristload

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * A tiny pretend watch that speaks the ADB wire protocol (no TLS) and answers instantly —
 * the timing that used to make WristLoad hang at 0%.
 */
class FakeWatch(port: Int = 0) {
    private val server = ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress("127.0.0.1", port)) }
    @Volatile private var client: Socket? = null
    val port get() = server.localPort

    /** Bytes each install stream received, by destination. */
    val received = mutableMapOf<String, ByteArrayOutputStream>()
    val commands = mutableListOf<String>()
    /** Files served to sync RECV. */
    val files = mutableMapOf<String, ByteArray>()
    var sessionCommitted = false

    private lateinit var out: OutputStream
    private var nextId = 1

    private inner class Stream(val remote: Int, val local: Int, val dest: String) {
        val buf = ByteArrayOutputStream()
        var expect = -1L
        var done = false
    }
    private val streams = mutableMapOf<Int, Stream>()

    fun start() = thread(isDaemon = true) {
        val s: Socket = server.accept()
        client = s
        out = s.getOutputStream()
        val inp = DataInputStream(s.getInputStream())
        try {
            while (true) {
                val h = ByteArray(24); inp.readFully(h)
                val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                val cmd = bb.int; val a0 = bb.int; val a1 = bb.int; val len = bb.int
                val data = ByteArray(len); inp.readFully(data)
                when (cmd) {
                    CNXN -> send(CNXN, 0x01000001, 1024 * 1024, "device::ro.product.model=Galaxy Watch9;\u0000".toByteArray())
                    OPEN -> onOpen(a0, String(data).trimEnd('\u0000'))
                    WRTE -> onWrite(a1, data)
                    CLSE -> streams.remove(a1)
                    OKAY -> Unit
                }
            }
        } catch (_: Exception) { }
    }

    private fun onOpen(clientId: Int, dest: String) {
        val st = Stream(clientId, nextId++, dest)
        streams[st.local] = st
        commands += dest
        send(OKAY, st.local, clientId) // instant OKAY
        when {
            dest.startsWith("exec:cmd package install-create") ->
                reply(st, "Success: created install session [42]\n")
            dest.startsWith("exec:cmd package install-commit") -> { sessionCommitted = true; reply(st, "Success\n") }
            dest.startsWith("exec:cmd package install-abandon") -> reply(st, "Success\n")
            dest.startsWith("exec:cmd package install") || dest.startsWith("exec:cmd package install-write") ->
                st.expect = Regex("-S (\\d+)").find(dest)!!.groupValues[1].toLong()
            dest == "sync:" -> Unit
            dest.startsWith("exec:getprop ro.product.model") -> reply(st, "Galaxy Watch9\n")
            dest.startsWith("exec:getprop ro.product.cpu.abilist") -> reply(st, "arm64-v8a,armeabi-v7a,armeabi\n")
            dest.startsWith("exec:") -> reply(st, "ok\n")
        }
    }

    private fun onWrite(localId: Int, data: ByteArray) {
        val st = streams[localId] ?: return
        send(OKAY, st.local, st.remote) // ready for more
        st.buf.write(data)
        if (st.dest == "sync:") return handleSync(st)
        if (st.expect >= 0 && st.buf.size().toLong() >= st.expect) {
            received[st.dest] = st.buf
            reply(st, "Success\n")
        }
    }

    private fun handleSync(st: Stream) {
        val b = st.buf.toByteArray()
        if (b.size < 8) return
        val id = String(b, 0, 4); val n = ByteBuffer.wrap(b, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (id == "RECV" && b.size >= 8 + n) {
            val path = String(b, 8, n)
            st.buf.reset()
            val content = files[path]
            val o = ByteArrayOutputStream()
            if (content == null) { o.write(hdr("FAIL", 9)); o.write("not found".toByteArray()) }
            else {
                var off = 0
                while (off < content.size) {
                    val c = minOf(64 * 1024, content.size - off)
                    o.write(hdr("DATA", c)); o.write(content, off, c); off += c
                }
                o.write(hdr("DONE", 0))
            }
            // Send in WRTE packets the way adbd does
            val all = o.toByteArray(); var p = 0
            while (p < all.size) { val c = minOf(256 * 1024, all.size - p); send(WRTE, st.local, st.remote, all.copyOfRange(p, p + c)); p += c }
        } else if (id == "QUIT") send(CLSE, st.local, st.remote)
    }

    private fun hdr(id: String, n: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put(id.toByteArray()).putInt(n).array()

    private fun reply(st: Stream, text: String) {
        send(WRTE, st.local, st.remote, text.toByteArray())
        send(CLSE, st.local, st.remote)
    }

    @Synchronized
    private fun send(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
        val bb = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(cmd.inv()).put(data)
        out.write(bb.array()); out.flush()
    }

    fun close() = runCatching { client?.close(); server.close() }

    /** Simulates the watch's Wi-Fi dropping: the connection dies without a goodbye. */
    fun dropConnection() = runCatching { client?.close() }

    companion object {
        const val CNXN = 0x4e584e43; const val OPEN = 0x4e45504f; const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43; const val WRTE = 0x45545257
    }
}
