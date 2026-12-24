package x.vladgba.goatstore.core

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

open class ObtainiumError(message: String) : Exception(message)
class InvalidUrlError(sourceName: String) : ObtainiumError(Loc.t("Not a valid %1\$s app URL", sourceName))
class UnsupportedUrlError(url: String) : ObtainiumError(Loc.t("URL not supported: %1\$s", url))
class NoReleasesError(val note: String? = null) : ObtainiumError(Loc.t("Could not find a suitable release") + if (note.isNullOrEmpty()) "" else ": $note")
class NoApkError : ObtainiumError(Loc.t("Could not find a suitable APK"))
class NoVersionError(message: String = Loc.t("Could not determine release version")) : ObtainiumError(message)
class NoReleaseDateError : ObtainiumError(Loc.t("Version source is Release date, but no release date was found. Configure Release date extraction or choose another Version source."))
class RateLimitError(val minutes: Int) : ObtainiumError(Loc.plural("tooManyRequestsTryAgainInMinutes", minutes))
/** A background update waits because the app is being used; it is tried again at the next check. */
class UpdateHeldError(app: String) : ObtainiumError(Loc.t("%1\$s is in use, the update will be tried again later", app))
class DowngradeError : ObtainiumError(Loc.t("Cannot install an older version of an app"))
class IdChangedError(val newId: String) : ObtainiumError(Loc.t("Downloaded package ID does not match existing app ID (%1\$s)", newId))
class MinUpdateAgeError(days: Int) : ObtainiumError(Loc.t("Latest release is younger than the minimum update age of %1\$s", Loc.plural("day", days)))
class HttpError(val code: Int, url: String) : ObtainiumError(Loc.t("HTTP %1\$s for %2\$s", code, url))

data class HttpResponse(
    val code: Int,
    val body: String,
    val headers: Map<String, List<String>>,
    val finalUrl: String,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    val ok: Boolean get() = code in 200..299
    fun requireOk(): HttpResponse { if (!ok) throw HttpError(code, finalUrl); return this }
}

object Http {
    const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private val insecureSsl by lazy {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }.socketFactory
    }

    private val pinnedFactories = java.util.concurrent.ConcurrentHashMap<String, javax.net.ssl.SSLSocketFactory>()
    fun clearPinnedCache() = pinnedFactories.clear()

    /** Socket factory trusting only the pinned certificates for [host], or null when pinning does not apply. */
    private fun pinnedFactory(host: String): javax.net.ssl.SSLSocketFactory? {
        val enabled = runCatching { Settings.current.enableCertificatePinning }.getOrDefault(false)
        if (!enabled) return null
        val set = PinStore.resolve(host) ?: return null
        return pinnedFactories.getOrPut("${set.id}#${set.revision}") {
            val ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply { load(null, null) }
            set.certificates.forEachIndexed { i, c ->
                pemBlocksToDers(PinStore.pemOf(c)).forEachIndexed { j, der -> ks.setCertificateEntry("pin-$i-$j", parseX509(der)) }
            }
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
            SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, SecureRandom()) }.socketFactory
        }
    }

    fun open(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        followRedirects: Boolean = true,
        allowInsecure: Boolean = false,
        maxRedirects: Int = 10,
    ): Pair<HttpURLConnection, String> {
        var current = url
        var curMethod = method
        var curBody = body
        repeat(maxRedirects + 1) {
            val conn = (URL(current).openConnection() as HttpURLConnection)
            if (allowInsecure && conn is HttpsURLConnection) {
                conn.sslSocketFactory = insecureSsl
                conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            else if (conn is HttpsURLConnection) pinnedFactory(conn.url.host)?.let { conn.sslSocketFactory = it }
            conn.requestMethod = curMethod
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", DEFAULT_UA)
            conn.setRequestProperty("Accept-Encoding", "gzip")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (curBody != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(curBody) }
            }
            val code = conn.responseCode
            if (followRedirects && code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (!loc.isNullOrBlank()) {
                    val next = URI(current).resolve(loc.replace(" ", "%20")).toString()
                    if (!allowInsecure && current.startsWith("https://") && next.startsWith("http://")) {
                        throw ObtainiumError(Loc.t("Insecure redirect blocked: %1\$s", next))
                    }
                    current = next
                    if (code == 303 || ((code == 301 || code == 302) && curMethod == "POST")) {
                        curMethod = "GET"; curBody = null
                    }
                    return@repeat
                }
            }
            return conn to current
        }
        throw ObtainiumError(Loc.t("Too many redirects for %1\$s", url))
    }

    private fun stream(conn: HttpURLConnection): InputStream? {
        val s = (if (conn.responseCode >= 400) conn.errorStream else conn.inputStream) ?: return null
        return if ("gzip".equals(conn.contentEncoding, true)) GZIPInputStream(s) else s
    }

    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        followRedirects: Boolean = true,
        allowInsecure: Boolean = false,
    ): HttpResponse {
        val (conn, finalUrl) = open(url, method, headers, body?.toByteArray(), followRedirects, allowInsecure)
        try {
            val text = stream(conn)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return HttpResponse(conn.responseCode, text, conn.headerFields.filterKeys { it != null }, finalUrl)
        } finally {
            conn.disconnect()
        }
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), allowInsecure: Boolean = false): HttpResponse =
        request(url, headers = headers, allowInsecure = allowInsecure)

    fun getText(url: String, headers: Map<String, String> = emptyMap()): String =
        get(url, headers).requireOk().body

    fun <T> withStream(url: String, headers: Map<String, String> = emptyMap(), block: (InputStream, Long) -> T): T {
        val (conn, finalUrl) = open(url, headers = headers)
        try {
            if (conn.responseCode !in 200..299) throw HttpError(conn.responseCode, finalUrl)
            return stream(conn)!!.use { block(it, conn.contentLengthLong) }
        } finally {
            conn.disconnect()
        }
    }

    fun headContentLength(url: String, headers: Map<String, String> = emptyMap()): Long = runCatching {
        val (conn, _) = open(url, "HEAD", headers)
        try { if (conn.responseCode in 200..299) conn.contentLengthLong else -1L } finally { conn.disconnect() }
    }.getOrDefault(-1L)

    /** Downloads with resume support when a partial file exists. */
    fun download(
        url: String,
        out: File,
        headers: Map<String, String> = emptyMap(),
        allowInsecure: Boolean = false,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): File {
        val existing = if (out.exists()) out.length() else 0L
        val h = headers.toMutableMap()
        h["Accept-Encoding"] = "identity"
        if (existing > 0) h["Range"] = "bytes=$existing-"
        val (conn, finalUrl) = open(url, headers = h, allowInsecure = allowInsecure)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpError(code, finalUrl)
            val append = code == 206
            val total = conn.contentLengthLong.let { if (it > 0 && append) it + existing else it }
            var done = if (append) existing else 0L
            conn.inputStream.use { input ->
                FileOutputStream(out, append).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (done - lastReport > 256 * 1024) { onProgress(done, total); lastReport = done }
                    }
                }
            }
            onProgress(done, total)
            return out
        } finally {
            conn.disconnect()
        }
    }
}

fun String.urlEncode(): String = java.net.URLEncoder.encode(this, "UTF-8")

/** Parses HTML without pretty printing, so innerHtml/text match Dart's html package output. */
fun parseHtml(body: String, baseUrl: String = ""): org.jsoup.nodes.Document =
    org.jsoup.Jsoup.parse(body, baseUrl).also { it.outputSettings().prettyPrint(false) }

/** Port of Obtainium's ensureAbsoluteUrl: keeps URLs that already have a scheme, resolves the rest against [base]. */
fun ensureAbsoluteUrl(url: String, base: String): String {
    val t = url.trim()
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(t)) return t
    return runCatching { URI(base).resolve(t.replace(" ", "%20")).toString() }.getOrDefault(t)
}

/** Anchor links (href resolved against baseUrl) with their text, parsed with jsoup. */
fun extractLinks(html: String, baseUrl: String): List<Pair<String, String>> =
    parseHtml(html).select("a").mapNotNull { a ->
        val href = a.attr("href")
        if (href.isEmpty() || href.startsWith("javascript:") || href.startsWith("mailto:")) return@mapNotNull null
        ensureAbsoluteUrl(href, baseUrl) to a.text().trim()
    }

fun stripTags(s: String): String = decodeHtmlEntities(s.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")).trim()

fun decodeHtmlEntities(s: String): String = s
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&nbsp;", " ")
    .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: it.value }

fun parseIsoDate(s: String?): Long? {
    if (s.isNullOrBlank()) return null
    return runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        .recoverCatching { java.time.Instant.parse(s).toEpochMilli() }
        .recoverCatching { java.time.LocalDate.parse(s.take(10)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }
        .getOrNull()
}
