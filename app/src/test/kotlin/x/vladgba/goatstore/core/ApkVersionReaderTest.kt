package x.vladgba.goatstore.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

class ApkVersionReaderTest {
    // Compiled manifest of a GoatStore 1.0.0 release (versionCode is checked against the same file).
    private val manifest = javaClass.getResourceAsStream("/AndroidManifest.bin")!!.readBytes()

    private fun zip(vararg files: Pair<String, ByteArray>, stored: Boolean = false): ByteArray = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z ->
            files.forEach { (name, data) ->
                z.putNextEntry(ZipEntry(name).apply {
                    if (stored) { method = ZipEntry.STORED; size = data.size.toLong(); crc = CRC32().apply { update(data) }.value }
                })
                z.write(data); z.closeEntry()
            }
        }
    }.toByteArray()

    private class Memory(val data: ByteArray) : RangeSource {
        var bytesRead = 0
        override fun length() = data.size.toLong()
        override fun read(start: Long, end: Long) = data.copyOfRange(start.toInt(), end.toInt() + 1).also { bytesRead += it.size }
    }

    private val filler = "lib/x.so" to ByteArray(300_000).also { java.util.Random(1).nextBytes(it) }
    private val apk = zip(filler, "AndroidManifest.xml" to manifest)

    @Test fun readsNameAndCodeWithoutTheWholeFile() {
        val src = Memory(apk)
        assertEquals("1.0.0", ApkVersionReader.read(src, false))
        assertTrue("read ${src.bytesRead} of ${apk.size}", src.bytesRead < apk.size / 2)
        assertEquals(BinaryManifest.parse(manifest).versionCode.toString(), ApkVersionReader.read(Memory(apk), true))
        assertEquals("x.vladgba.goatstore", BinaryManifest.parse(manifest).packageName)
    }

    @Test fun readsPrefixedArchive() = assertEquals("1.0.0", ApkVersionReader.read(Memory(ByteArray(500) { 7 } + apk), false))

    @Test fun readsBundles() {
        val json = """{"version_name":"3.2","version_code":"32"}""".toByteArray()
        assertEquals("3.2", ApkVersionReader.read(Memory(zip("manifest.json" to json, "a.apk" to apk)), false))
        assertEquals("32", ApkVersionReader.read(Memory(zip("manifest.json" to json, "a.apk" to apk)), true))
        assertEquals("1.0.0", ApkVersionReader.read(Memory(zip("config.en.apk" to byteArrayOf(1), "base.apk" to apk, stored = true)), false))
        assertEquals("compressedBundle", reason(zip("base.apk" to apk)))
    }

    private fun reason(data: ByteArray) = assertThrows(ApkVersionUnsupported::class.java) { ApkVersionReader.read(Memory(data), false) }.reason

    @Test fun rejectsBrokenFiles() {
        assertEquals("malformedArchive", reason(ByteArray(5000)))
        assertEquals("malformedArchive", reason(ByteArray(3)))
        assertEquals("notAnApk", reason(zip("readme.txt" to byteArrayOf(1))))
        assertEquals("malformedManifest", reason(zip("AndroidManifest.xml" to manifest.copyOf(200))))
        assertEquals("malformedManifest", reason(zip("AndroidManifest.xml" to ByteArray(50))))
    }

    /** One-thread HTTP server; answers ranges only when [ranges] is set. */
    private fun serve(data: ByteArray, ranges: Boolean, block: (String) -> Unit) {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use { c ->
                        val head = generateSequence(c.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                        val r = head.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.trim()?.split('-')?.map { it.toInt() }
                        val body = if (ranges && r != null) data.copyOfRange(r[0], r[1] + 1) else data
                        val status = if (ranges && r != null) "206 Partial Content\r\nContent-Range: bytes ${r[0]}-${r[1]}/${data.size}" else "200 OK\r\nETag: \"abc\""
                        runCatching {
                            c.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                        }
                    }
                }
            }
            block("http://127.0.0.1:${server.localPort}/app.apk")
        }
    }

    @Test fun readsOverHttp() = serve(apk, true) { assertEquals("1.0.0", ApkVersionReader.read(it, emptyMap(), false, false)) }

    @Test fun fallsBackToHashesWithoutRangeSupport() = serve(apk, false) { url ->
        val e = assertThrows(ApkVersionUnsupported::class.java) { ApkVersionReader.read(url, emptyMap(), false, false) }
        assertEquals("rangeUnsupported", e.reason)
        assertEquals(ApkHash.partial(apk.copyOf(ApkHash.PREFIX_BYTES)), e.partialHash)
        assertEquals(ApkHash.etag("abc"), e.etagHash)
    }
}
