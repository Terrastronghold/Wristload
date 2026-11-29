package com.elisalas.wristload

import android.content.Context
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * ADB client that talks to the watch's wireless-debugging daemon.
 * Keeps one RSA key + certificate for the life of the install, so the watch
 * only needs to be paired once.
 */
class WatchAdb private constructor(context: Context) : AbsAdbConnectionManager() {

    private val key: PrivateKey
    private val cert: Certificate

    init {
        // Wear OS 3+ watches all run modern adbd.
        setApi(30)
        setTimeout(15, TimeUnit.SECONDS)

        val keyFile = File(context.filesDir, "adb_key.pk8")
        val certFile = File(context.filesDir, "adb_cert.der")
        if (keyFile.exists() && certFile.exists()) {
            key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            cert = certFile.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
        } else {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048)
            val kp = kpg.generateKeyPair()
            val now = System.currentTimeMillis()
            val name = X500Name("CN=WristLoad")
            val builder = JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86_400_000L),
                Date(now + 25L * 365 * 86_400_000L), name, kp.public
            )
            val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
            key = kp.private
            cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
            keyFile.writeBytes(key.encoded)
            certFile.writeBytes(cert.encoded)
        }
    }

    override fun getPrivateKey(): PrivateKey = key
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "WristLoad"

    /** Runs a command on the watch and returns everything it printed. */
    fun exec(command: String): String {
        val stream = openStream("exec:$command")
        return readAll(stream)
    }

    /**
     * Streams an APK straight into the watch's package manager
     * (same thing `adb install` does under the hood).
     */
    fun install(apk: File, onProgress: (Float) -> Unit): String {
        val size = apk.length()
        val stream = openStream("exec:cmd package install -r -t -S $size")
        val out = stream.openOutputStream()
        val buf = ByteArray(CHUNK)
        var sent = 0L
        apk.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                // One chunk per write so we always wait for the watch's OKAY.
                out.write(buf, 0, n)
                sent += n
                onProgress(sent.toFloat() / size)
            }
        }
        return readAll(stream).trim()
    }

    /**
     * Installs a split-APK app (base + config splits) as one package, the way
     * `adb install-multiple` does: create a session, stream each part in, commit.
     */
    fun installMultiple(parts: List<File>, onProgress: (Float) -> Unit): String {
        val total = parts.sumOf { it.length() }
        val created = exec("cmd package install-create -r -t -S $total")
        val session = Regex("\\[(\\d+)]").find(created)?.groupValues?.get(1)
            ?: return created.ifBlank { "Couldn't start install session" }
        var sent = 0L
        try {
            parts.forEachIndexed { i, part ->
                val name = "${i}_" + part.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val stream = openStream("exec:cmd package install-write -S ${part.length()} $session $name -")
                val out = stream.openOutputStream()
                val buf = ByteArray(CHUNK)
                part.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        sent += n
                        onProgress(sent.toFloat() / total)
                    }
                }
                val result = readAll(stream)
                if (!result.contains("Success")) {
                    runCatching { exec("cmd package install-abandon $session") }
                    return result.trim().ifBlank { "Failed sending ${part.name}" }
                }
            }
            return exec("cmd package install-commit $session").trim()
        } catch (e: IOException) {
            runCatching { exec("cmd package install-abandon $session") }
            throw e
        }
    }

    /** Size in bytes of a file on the watch, or -1 if unknown. */
    fun remoteSize(path: String): Long =
        exec("stat -c %s '${path.replace("'", "")}'").trim().toLongOrNull() ?: -1

    /** Copies a file off the watch using ADB's sync protocol (what `adb pull` uses). */
    fun pull(remote: String, dest: File) {
        val stream = openStream("sync:")
        val out = stream.openOutputStream()
        val inp = stream.openInputStream()
        try {
            val path = remote.toByteArray(Charsets.UTF_8)
            out.write(syncPacket("RECV", path.size) + path)
            val hdr = ByteArray(8)
            val buf = ByteArray(64 * 1024)
            dest.parentFile?.mkdirs()
            dest.outputStream().use { fo ->
                while (true) {
                    readFully(inp, hdr, 8)
                    val id = String(hdr, 0, 4, Charsets.US_ASCII)
                    val len = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    when (id) {
                        "DATA" -> {
                            var left = len
                            while (left > 0) {
                                val n = inp.read(buf, 0, minOf(left, buf.size))
                                if (n < 0) throw IOException("Watch closed the transfer early")
                                fo.write(buf, 0, n)
                                left -= n
                            }
                        }
                        "DONE" -> break
                        "FAIL" -> {
                            val msg = ByteArray(len); readFully(inp, msg, len)
                            throw IOException(String(msg))
                        }
                        else -> throw IOException("Unexpected reply from watch: $id")
                    }
                }
            }
            runCatching { out.write(syncPacket("QUIT", 0)) }
        } finally {
            runCatching { stream.close() }
        }
    }

    private fun syncPacket(id: String, len: Int): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .put(id.toByteArray(Charsets.US_ASCII)).putInt(len).array()

    private fun readFully(inp: java.io.InputStream, b: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = inp.read(b, off, len - off)
            if (n < 0) throw IOException("Watch closed the transfer early")
            off += n
        }
    }

    private fun readAll(stream: AdbStream): String {
        val bytes = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = stream.read(buf, 0, buf.size)
                if (n < 0) break
                bytes.write(buf, 0, n)
            }
        } catch (e: IOException) {
            // libadb throws "Stream closed" once the watch has hung up; that's our EOF.
        } finally {
            runCatching { stream.close() }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val CHUNK = 128 * 1024

        @Volatile
        private var instance: WatchAdb? = null

        fun get(context: Context): WatchAdb =
            instance ?: synchronized(this) {
                instance ?: WatchAdb(context.applicationContext).also { instance = it }
            }
    }
}
