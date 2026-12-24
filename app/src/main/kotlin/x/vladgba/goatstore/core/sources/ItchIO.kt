package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class ItchIO : AppSource() {
    override var hosts = listOf("itch.io")
    override val name = "itch.io"
    override val id = "ItchIO"
    override val allowSubDomains = true
    override val appIdInferIsOptional = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "[a-z0-9-]+\\.", "/[^/]+", name)

    private data class Dl(val name: String, val id: String, val android: Boolean)

    private val dot = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)

    private fun findCsrf(body: String): String? =
        Regex("""name="csrf_token" value="([^"]+)"""").find(body)?.groupValues?.get(1)
            ?: Regex("""csrf_token":"([^"]+)"""").find(body)?.groupValues?.get(1)

    private fun cookiesOf(res: HttpResponse): String? {
        val list = res.headers.entries.filter { it.key.equals("set-cookie", true) }.flatMap { it.value }
        return list.map { it.substringBefore(';') }.filter { it.isNotEmpty() }.joinToString("; ").ifEmpty { null }
    }

    private fun extractDownloads(body: String): List<Dl> {
        val out = mutableListOf<Dl>()
        for (div in parseHtml(body).select("div.upload")) {
            val nm = div.selectFirst("div.upload_name strong.name")?.attr("title")?.takeIf { it.isNotEmpty() } ?: "App title"
            val android = div.selectFirst("span.download_platforms span.icon-android") != null
            val uid = div.selectFirst("a.download_btn")?.takeIf { it.hasAttr("data-upload_id") }?.attr("data-upload_id") ?: continue
            out += Dl(nm, uid, android)
        }
        return out
    }

    private fun cmp(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p.compareTo(q)
        }
        return 0
    }

    private fun parseVersion(doc: org.jsoup.nodes.Document): String? {
        val area = doc.selectFirst("div.page_widget")?.html() ?: return null
        val found = linkedSetOf<String>()
        for (re in listOf(Regex("""[vV](\d+\.\d+(?:\.\d+)*)"""), Regex("""Version (\d+\.\d+(?:\.\d+)*)"""))) {
            re.findAll(area).forEach { found += it.groupValues[1] }
        }
        return found.reduceOrNull { a, b -> if (cmp(a, b) > 0) a else b }
    }

    private fun dateVersion(doc: org.jsoup.nodes.Document): String? {
        val fmt = SimpleDateFormat("dd MMMM yyyy '@' HH:mm 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
        val dates = doc.select("abbr").filter { it.hasAttr("title") }
            .mapNotNull { runCatching { fmt.parse(it.attr("title"))?.time }.getOrNull() }
        val latest = dates.maxOrNull() ?: return null
        return SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(latest)
    }

    private fun parseTitle(doc: org.jsoup.nodes.Document): String =
        doc.getElementsByTag("title").firstOrNull()?.wholeText()?.split(" by ")?.first()?.trim() ?: ""

    private fun parseAuthor(doc: org.jsoup.nodes.Document, standardUrl: String): String {
        doc.selectFirst("span.on_follow span.full_label")?.let { span ->
            Regex("Follow (.+)").find(span.wholeText())?.groupValues?.get(1)?.trim()?.let { return it }
        }
        return URI(standardUrl).host.split('.').first()
    }

    private fun base(url: String) = url.replace(Regex("/$"), "")

    private fun form(token: String?) = "csrf_token=" + (token ?: "").urlEncode()
    private val formHeader = mapOf("Content-Type" to "application/x-www-form-urlencoded")

    private fun setup(standardUrl: String, settings: Map<String, Any?>): Pair<String?, String?> {
        val res = sourceRequest(base(standardUrl), settings)
        if (res.code != 200) return null to null
        return findCsrf(res.body) to cookiesOf(res)
    }

    private fun downloadPageBody(standardUrl: String, settings: Map<String, Any?>, initial: String, csrf0: String?, cookies0: String?): String {
        var body = initial
        var csrf = csrf0; var cookies = cookies0
        if (extractDownloads(body).isEmpty()) {
            if (csrf == null || cookies == null) { val p = setup(standardUrl, settings); csrf = p.first; cookies = p.second }
            val h = mutableMapOf("X-Requested-With" to "XMLHttpRequest").also { m -> cookies?.let { m["Cookie"] = it } } + formHeader
            val bypass = sourceRequest("${base(standardUrl)}/download_url", settings, method = "POST", body = form(csrf), headers = h)
            if (bypass.code == 200) {
                val tokenized = JSONObject(bypass.body).optString("url").takeIf { it.isNotEmpty() }
                if (tokenized != null) {
                    val r = sourceRequest(tokenized, settings, headers = cookies?.let { mapOf("Cookie" to it) } ?: emptyMap())
                    if (r.code == 200) body = r.body
                }
            }
        }
        return body
    }

    private fun cloudflareUrl(uploadId: String, standardUrl: String, settings: Map<String, Any?>, csrf0: String?, cookies0: String?): String? {
        var csrf = csrf0; var cookies = cookies0
        val b = base(standardUrl)
        if (csrf == null || cookies == null) {
            val p = setup(standardUrl, settings); csrf = p.first; cookies = p.second
            if (csrf == null || cookies == null) return null
        }
        val res = sourceRequest(
            "$b/file/$uploadId?as_props=1&source=game_download", settings, method = "POST", body = form(csrf),
            headers = mapOf("X-Requested-With" to "XMLHttpRequest", "Referer" to "$b/download/$uploadId", "Cookie" to cookies) + formHeader,
        )
        if (res.code != 200) return null
        return JSONObject(res.body).optString("url").takeIf { it.isNotEmpty() }
    }

    private fun realFileName(uploadId: String, standardUrl: String, settings: Map<String, Any?>, csrf: String?, cookies: String?): String? {
        val direct = cloudflareUrl(uploadId, standardUrl, settings, csrf, cookies) ?: return null
        val (conn, _) = Http.open(direct, headers = mapOf("Referer" to "${base(standardUrl)}?download"), allowInsecure = TypedSettings(settings).bool("allowInsecure"))
        try {
            val cd = conn.getHeaderField("Content-Disposition") ?: return null
            return Regex("""filename="?([^";]+)"?""").find(cd)?.groupValues?.get(1)
        } finally { conn.disconnect() }
    }

    override fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String =
        cloudflareUrl(assetUrl.split('/').last(), standardUrl, settings, null, null) ?: assetUrl

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val b = base(standardUrl)
        val res = sourceRequest(standardUrl, settings).requireOk()
        val body = res.body
        val csrf = findCsrf(body)
        val cookies = cookiesOf(res)
        val store = parseHtml(body)
        val title = parseTitle(store)
        val author = parseAuthor(store, standardUrl)
        var dv = dateVersion(store)
        var version = parseVersion(store)
        val dlBody = downloadPageBody(standardUrl, settings, body, csrf, cookies)
        val dlDoc = parseHtml(dlBody)
        if (dv == null) dv = dateVersion(dlDoc)
        if (version == null) version = parseVersion(dlDoc)
        version = version ?: dv ?: "latest"
        val links = mutableListOf<Pair<String, String>>()
        for (d in extractDownloads(dlBody)) {
            if (d.android) {
                val real = realFileName(d.id, standardUrl, settings, csrf, cookies)
                links += (real ?: d.name) to "$b/download/${d.id}"
            }
        }
        if (links.isEmpty()) throw NoApkError()
        return APKDetails(version, links, AppNames(author, title))
    }
}
