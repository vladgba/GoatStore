package x.vladgba.goatstore.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Inflater

/** The version can't be read from this file. Hashes are set when the server sent the whole file instead of a part. */
class ApkVersionUnsupported(val reason: String, val partialHash: String? = null, val etagHash: String? = null) : Exception(reason)

/** The server misbehaved or the file changed while it was being read; worth one retry. */
class RangeReadException(message: String) : java.io.IOException(message)

/** Random access to a remote (or in-memory) file. [end] is inclusive. */
interface RangeSource {
    fun length(): Long
    fun read(start: Long, end: Long): ByteArray
}

object ApkHash {
    const val PREFIX_BYTES = 1025

    private fun sha(bytes: ByteArray, chars: Int) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(chars)

    /** Same result as Obtainium's partialApkHash: a hash over the JSON list of byte values. */
    fun partial(prefix: ByteArray): String = sha(prefix.joinToString(",", "[[", "]]") { (it.toInt() and 0xff).toString() }.toByteArray(), 8)

    fun etag(raw: String): String = sha(raw.replace("\"", "").toByteArray(), 12)

    fun readPrefix(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(max)
        val buf = ByteArray(minOf(8192, max))
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

/** Reads parts of a remote file with HTTP range requests, without downloading the rest. */
class HttpRangeSource(private val url: String, headers: Map<String, String>, private val allowInsecure: Boolean) : RangeSource {
    private val headers = headers.filterKeys { it.lowercase() !in setOf("range", "if-range", "accept-encoding") }
    private var total = -1L

    override fun length(): Long {
        if (total < 0) read(0, 0)
        return total
    }

    override fun read(start: Long, end: Long): ByteArray {
        if (start < 0 || end < start || (total >= 0 && end >= total)) throw RangeReadException("range is out of bounds")
        val (conn, finalUrl) = Http.open(
            url, headers = headers + mapOf("Range" to "bytes=$start-$end", "Accept-Encoding" to "identity", "Cache-Control" to "no-store"),
            allowInsecure = allowInsecure,
        )
        try {
            when (val code = conn.responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> {}
                200 -> throw ApkVersionUnsupported(
                    "rangeUnsupported", ApkHash.partial(ApkHash.readPrefix(conn.inputStream, ApkHash.PREFIX_BYTES)),
                    conn.getHeaderField("ETag")?.let { ApkHash.etag(it) },
                )
                416 -> throw ApkVersionUnsupported("rangeUnsupported")
                else -> throw HttpError(code, finalUrl)
            }
            val range = conn.getHeaderField("Content-Range") ?: throw ApkVersionUnsupported("rangeUnsupported")
            val m = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$").find(range.trim()) ?: throw RangeReadException("invalid Content-Range header")
            if (m.groupValues[1].toLong() != start || m.groupValues[2].toLong() != end) throw RangeReadException("server returned a different range")
            val size = m.groupValues[3].toLongOrNull() ?: throw ApkVersionUnsupported("rangeUnsupported")
            if (end >= size) throw RangeReadException("range is out of bounds")
            if (total >= 0 && total != size) throw RangeReadException("file changed while reading")
            total = size
            val want = (end - start + 1).toInt()
            val bytes = ApkHash.readPrefix(conn.inputStream, want)
            if (bytes.size != want) throw RangeReadException("response body is truncated")
            return bytes
        } finally {
            conn.disconnect()
        }
    }
}

/** Reads the version of an APK (or XAPK/APKS/APKM bundle) by fetching only its directory and manifest. */
object ApkVersionReader {
    private const val MAX_DIRECTORY = 16L * 1024 * 1024
    private const val MAX_MANIFEST = 8L * 1024 * 1024
    private const val MAX_JSON = 1024L * 1024

    fun read(url: String, headers: Map<String, String>, allowInsecure: Boolean, wantCode: Boolean): String = try {
        read(HttpRangeSource(url, headers, allowInsecure), wantCode)
    } catch (_: RangeReadException) {
        read(HttpRangeSource(url, headers, allowInsecure), wantCode)
    }

    fun read(src: RangeSource, wantCode: Boolean): String {
        val total = src.length()
        val entries = directory(src, 0, total)
        entries.find("androidmanifest.xml")?.let { return pick(manifest(src, it), wantCode) }

        val json = (entries.find("manifest.json") ?: entries.firstOrNull { it.name.lowercase().endsWith("/manifest.json") })?.let { e ->
            try { JSONObject(String(entryBytes(src, e, MAX_JSON), Charsets.UTF_8)) } catch (_: ApkVersionUnsupported) { null } catch (_: org.json.JSONException) { null }
        }
        fun field(vararg keys: String) = keys.firstNotNullOfOrNull { k -> json?.takeIf { !it.isNull(k) }?.optString(k)?.trim()?.ifEmpty { null } }
        val jsonCode = field("version_code", "versionCode")?.toLongOrNull()
        if (wantCode && jsonCode != null) return jsonCode.toString()
        if (!wantCode) field("version_name", "versionName")?.let { return it }

        val base = baseApk(entries, json) ?: throw ApkVersionUnsupported("notAnApk")
        if (base.encrypted || base.method != 0 || base.size <= 0 || base.size != base.rawSize) throw ApkVersionUnsupported("compressedBundle")
        val start = dataOffset(src, base)
        val end = start + base.size
        if (end > total) throw ApkVersionUnsupported("malformedArchive")
        val inner = directory(src, start, end).find("androidmanifest.xml") ?: throw ApkVersionUnsupported("notAnApk")
        return pick(manifest(src, inner), wantCode)
    }

    private fun pick(info: BinaryManifest.Info, wantCode: Boolean): String {
        if (wantCode && info.versionCode != null) return info.versionCode.toString()
        return info.versionName ?: throw ApkVersionUnsupported(if (info.nameIsReference) "resourceReference" else "noVersion")
    }

    private fun baseApk(entries: List<Entry>, json: JSONObject?): Entry? {
        val apks = entries.filter { it.name.lowercase().endsWith(".apk") && !it.encrypted }
        val splits = json?.optJSONArray("split_apks")
        val preferred = (0 until (splits?.length() ?: 0)).mapNotNull { splits!!.optJSONObject(it) }.firstOrNull {
            val f = it.optString("file").replace('\\', '/').lowercase()
            f.isNotEmpty() && (it.optString("id").equals("base", true) || f == "base.apk" || f.endsWith("/base.apk"))
        }?.optString("file")?.replace('\\', '/')
        apks.firstOrNull { it.name.equals(preferred, true) }?.let { return it }
        if (apks.size <= 1) return apks.firstOrNull()
        fun score(name: String): Int {
            val n = name.lowercase().substringAfterLast('/')
            return when {
                n == "universal.apk" -> 0
                n == "base.apk" -> 1
                n == "base-master.apk" -> 2
                n.startsWith("base-master") -> 3
                n.startsWith("base") -> 4
                !n.contains("config.") && !n.contains("split_config") && !name.lowercase().contains("/config") -> 5
                else -> 6
            }
        }
        val ranked = apks.groupBy { score(it.name) }.minBy { it.key }
        return if (ranked.key >= 5 && ranked.value.size > 1) null else ranked.value.first()
    }

    // ---- ZIP ----

    private class Entry(val name: String, val method: Int, val size: Long, val rawSize: Long, val offset: Long, val encrypted: Boolean)

    private fun List<Entry>.find(lowerName: String) = firstOrNull { it.name.lowercase() == lowerName }

    private fun bad(reason: String = "malformedArchive"): Nothing = throw ApkVersionUnsupported(reason)
    private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xffff
    private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xffffffffL
    private fun buffer(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    /** Entries of the archive stored between [start] and [end] (exclusive) of the file. */
    private fun directory(src: RangeSource, start: Long, end: Long): List<Entry> {
        if (end - start < 22) bad()
        val tailStart = maxOf(start, end - 65557)
        val tail = src.read(tailStart, end - 1)
        val b = buffer(tail)
        val at = (tail.size - 22 downTo 0).firstOrNull { b.getInt(it) == 0x06054b50 && it + 22 + b.u16(it + 20) == tail.size } ?: bad()
        val count = b.u16(at + 10)
        val size = b.u32(at + 12)
        val offset = b.u32(at + 16)
        if (b.u16(at + 4) != 0 || b.u16(at + 6) != 0 || b.u16(at + 8) != count) bad("unsupportedZip")
        if (size == 0xffffffffL || offset == 0xffffffffL || count == 0xffff || size > MAX_DIRECTORY) bad("unsupportedZip")
        if (size == 0L) return emptyList()
        // Data may be prepended to the archive, which shifts every offset by the same amount.
        val dirStart = tailStart + at - size
        val shift = dirStart - (start + offset)
        if (dirStart < start || shift < 0) bad()
        val dir = src.read(dirStart, dirStart + size - 1)
        val d = buffer(dir)
        val out = ArrayList<Entry>(count)
        var p = 0
        while (p + 46 <= dir.size) {
            if (d.getInt(p) != 0x02014b50) bad()
            val nameLen = d.u16(p + 28)
            val next = p + 46 + nameLen + d.u16(p + 30) + d.u16(p + 32)
            if (next > dir.size) bad()
            out += Entry(
                String(dir, p + 46, nameLen, Charsets.UTF_8).replace('\\', '/'), d.u16(p + 10), d.u32(p + 20), d.u32(p + 24),
                start + shift + d.u32(p + 42), d.u16(p + 8) and 1 != 0,
            )
            p = next
        }
        return out
    }

    private fun dataOffset(src: RangeSource, e: Entry): Long {
        if (e.offset + 30 > src.length()) bad()
        val h = buffer(src.read(e.offset, e.offset + 29))
        if (h.getInt(0) != 0x04034b50) bad()
        return e.offset + 30 + h.u16(26) + h.u16(28)
    }

    private fun entryBytes(src: RangeSource, e: Entry, max: Long): ByteArray {
        if (e.encrypted || e.size <= 0 || e.size > max || e.rawSize > max) bad()
        val start = dataOffset(src, e)
        if (start + e.size > src.length()) bad()
        val data = src.read(start, start + e.size - 1)
        return when (e.method) {
            0 -> data
            8 -> inflate(data, e.rawSize.toInt())
            else -> bad()
        }
    }

    private fun inflate(data: ByteArray, size: Int): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val out = ByteArray(size)
            var n = 0
            while (n < size) {
                val r = inflater.inflate(out, n, size - n)
                if (r == 0) bad("malformedManifest")
                n += r
            }
            return out
        } catch (_: java.util.zip.DataFormatException) {
            bad("malformedManifest")
        } finally {
            inflater.end()
        }
    }

    private fun manifest(src: RangeSource, e: Entry): BinaryManifest.Info {
        val bytes = entryBytes(src, e, MAX_MANIFEST)
        return try { BinaryManifest.parse(bytes) } catch (_: RuntimeException) { bad("malformedManifest") }
    }
}

/** Minimal reader for the root element of a compiled AndroidManifest.xml. */
object BinaryManifest {
    data class Info(val packageName: String?, val versionCode: Long?, val versionName: String?, val nameIsReference: Boolean)

    private const val NS = "http://schemas.android.com/apk/res/android"

    /** Throws a RuntimeException when the data is not a valid manifest. */
    fun parse(bytes: ByteArray): Info {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(at: Int) = b.getShort(at).toInt() and 0xffff
        require(u16(0) == 0x0003) { "not a binary XML file" }
        var strings: List<String>? = null
        var p = u16(2)
        while (p + 8 <= bytes.size) {
            val header = u16(p + 2)
            val size = b.getInt(p + 4)
            require(header >= 8 && size >= header && size <= bytes.size - p) { "invalid chunk" }
            when (u16(p)) {
                0x0001 -> strings = stringPool(bytes, b, p, header, size)
                0x0102 -> return root(b, checkNotNull(strings), p + header)
            }
            p += size
        }
        error("no root element")
    }

    private fun stringPool(bytes: ByteArray, b: ByteBuffer, at: Int, header: Int, size: Int): List<String> {
        val count = b.getInt(at + 8)
        val utf8 = b.getInt(at + 16) and 0x100 != 0
        val base = at + b.getInt(at + 20)
        require(count in 0..100_000 && header + count.toLong() * 4 <= size) { "invalid string pool" }
        return List(count) { i ->
            var p = base + b.getInt(at + header + i * 4)
            if (utf8) {
                fun len(): Int {
                    val x = bytes[p++].toInt() and 0xff
                    return if (x and 0x80 != 0) ((x and 0x7f) shl 8) or (bytes[p++].toInt() and 0xff) else x
                }
                len() // length in characters, then length in bytes
                val n = len()
                String(bytes, p, n, Charsets.UTF_8)
            } else {
                var n = b.getShort(p).toInt() and 0xffff
                p += 2
                if (n and 0x8000 != 0) { n = ((n and 0x7fff) shl 16) or (b.getShort(p).toInt() and 0xffff); p += 2 }
                String(bytes, p, n * 2, Charsets.UTF_16LE)
            }
        }
    }

    private fun root(b: ByteBuffer, strings: List<String>, at: Int): Info {
        require(strings.getOrNull(b.getInt(at + 4)) == "manifest") { "root element is not manifest" }
        val first = at + (b.getShort(at + 8).toInt() and 0xffff)
        val step = b.getShort(at + 10).toInt() and 0xffff
        val count = b.getShort(at + 12).toInt() and 0xffff
        require(step >= 20) { "invalid attributes" }
        var pkg: String? = null
        var code: Long? = null
        var name: String? = null
        var reference = false
        for (i in 0 until count) {
            val a = first + i * step
            val ns = strings.getOrNull(b.getInt(a))
            val type = b.get(a + 15).toInt() and 0xff
            val data = b.getInt(a + 16)
            val text = (if (type == 0x03) strings.getOrNull(data) else null) ?: strings.getOrNull(b.getInt(a + 8))
            when (strings.getOrNull(b.getInt(a + 4))) {
                "package" -> if (ns == null) pkg = text
                "versionCode" -> if (ns == NS) code = if (type == 0x10 || type == 0x11) data.toLong() and 0xffffffffL else text?.toLongOrNull()
                "versionName" -> if (ns == NS) {
                    reference = type == 0x01 || type == 0x07
                    if (!reference) name = text?.trim()?.ifEmpty { null }
                }
            }
        }
        return Info(pkg, code, name, reference)
    }
}
