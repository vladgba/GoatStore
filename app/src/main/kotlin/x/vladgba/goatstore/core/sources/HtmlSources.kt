package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.APKDetails
import x.vladgba.goatstore.core.ApkHash
import x.vladgba.goatstore.core.ApkVersionReader
import x.vladgba.goatstore.core.ApkVersionUnsupported
import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.core.Logs
import x.vladgba.goatstore.core.VersionCapabilities
import x.vladgba.goatstore.core.VersionKeys
import x.vladgba.goatstore.core.VersionPlan
import x.vladgba.goatstore.core.VersionSource
import x.vladgba.goatstore.core.ApkFilter
import x.vladgba.goatstore.core.AppNames
import x.vladgba.goatstore.core.AppSource
import x.vladgba.goatstore.core.FormHeader
import x.vladgba.goatstore.core.FormItem
import x.vladgba.goatstore.core.FormSubForm
import x.vladgba.goatstore.core.FormSwitch
import x.vladgba.goatstore.core.FormText
import x.vladgba.goatstore.core.Http
import x.vladgba.goatstore.core.HttpError
import x.vladgba.goatstore.core.InvalidUrlError
import x.vladgba.goatstore.core.NoReleasesError
import x.vladgba.goatstore.core.NoVersionError
import x.vladgba.goatstore.core.TypedSettings
import x.vladgba.goatstore.core.VersionService
import x.vladgba.goatstore.core.ObtainiumError
import x.vladgba.goatstore.core.ensureAbsoluteUrl
import x.vladgba.goatstore.core.parseHtml
import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale

/** Link scraping helpers shared by HTML-like sources. */
object LinkScraper {
    private val urlInLines = Regex("""(?:(?:http|https|ftp)://)[^\s"'<>\[\]{}]+""")

    private fun collectStrings(v: Any?, out: MutableList<String>) {
        when (v) {
            is JSONObject -> v.keys().forEach { collectStrings(v.opt(it), out) }
            is JSONArray -> for (i in 0 until v.length()) collectStrings(v.opt(i), out)
            is String -> out += v
        }
    }

    fun trimTrailingUrlPunctuation(url: String): String {
        var r = url
        while (true) {
            r = r.replace(Regex("[.,;:!?]+$"), "")
            if (r.endsWith(")") && r.count { it == '(' } < r.count { it == ')' }) { r = r.dropLast(1); continue }
            return r
        }
    }

    fun linksInLines(lines: String): List<Pair<String, String>> =
        urlInLines.findAll(lines).map { trimTrailingUrlPunctuation(it.value) }.filter { it.isNotEmpty() }.map { it to it.split('/').last() }.toList()

    fun linksInHtmlAttributes(doc: org.jsoup.nodes.Document, baseUrl: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val abs = Regex("^(https?|ftp)://", RegexOption.IGNORE_CASE)
        for (el in doc.getAllElements()) for (attr in el.attributes()) {
            val v = attr.value.trim()
            if (v.isEmpty() || (!abs.containsMatchIn(v) && !v.startsWith("/"))) continue
            val resolved = ensureAbsoluteUrl(v, baseUrl)
            val scheme = runCatching { URI(resolved.replace(" ", "%20")).scheme?.lowercase() }.getOrNull() ?: continue
            if (scheme !in listOf("http", "https", "ftp")) continue
            out += resolved to resolved.split('/').last()
        }
        return out
    }

    private fun decodeFull(u: String) = runCatching { URLDecoder.decode(u.replace("+", "%2B"), "UTF-8") }.getOrDefault(u)

    /** Port of Obtainium's grabLinksCommon. Pairs are (url, link text). */
    fun grabLinks(body: String, baseUrl: String, s: TypedSettings, filterRegex: String? = s.strOrNull("customLinkFilterRegex")): List<Pair<String, String>> {
        val outside = s.bool("matchLinksOutsideATags")
        val doc = parseHtml(body)
        var links: List<Pair<String, String>> = doc.select("a").map { a ->
            val href = a.attr("href")
            val text = a.wholeText()
            href to if (text.isNotEmpty()) text else href.split('/').last()
        }.filter { it.first.isNotEmpty() }.map { ensureAbsoluteUrl(it.first, baseUrl) to it.second }
        if (links.isEmpty() || outside) {
            val merged = LinkedHashMap<String, Pair<String, String>>()
            links.forEach { merged[it.first] = it }
            fun addAll(l: List<Pair<String, String>>) = l.forEach { merged.putIfAbsent(it.first, it) }
            if (links.isEmpty()) {
                val parsed = runCatching {
                    val t = body.trimStart()
                    if (t.startsWith("[")) JSONArray(body) else if (t.startsWith("{")) JSONObject(body) else null
                }.getOrNull()
                if (parsed != null) {
                    val strings = mutableListOf<String>().also { collectStrings(parsed, it) }
                    var jl = linksInLines(strings.joinToString("\n"))
                    if (jl.isEmpty()) jl = linksInLines(strings.joinToString("\n") { ensureAbsoluteUrl(it, baseUrl) })
                    addAll(jl)
                } else addAll(linksInLines(body))
            }
            if (outside) {
                addAll(linksInLines(body))
                addAll(linksInHtmlAttributes(doc, baseUrl))
            }
            links = merged.values.toList()
        }
        val byText = s.bool("filterByLinkText")
        var result = if (!filterRegex.isNullOrEmpty()) {
            val re = Regex(filterRegex)
            links.filter { re.containsMatchIn(if (byText) it.second else decodeFull(it.first)) }
        } else {
            links.filter {
                val t = (if (byText) it.second else decodeFull(it.first)).trim()
                AppSource.isApkOrContainer(runCatching { URI(t.replace(" ", "%20")).path }.getOrNull() ?: t)
            }
        }
        if (!s.bool("skipSort")) {
            fun last(u: String) = u.split('/').lastOrNull { it.isNotEmpty() } ?: ""
            result = result.sortedWith { a, b ->
                if (s.bool("sortByLastLinkSegment")) compareAlphaNumeric(last(a.first), last(b.first)) else compareAlphaNumeric(a.first, b.first)
            }
        }
        if (s.bool("reverseSort")) result = result.reversed()
        return result
    }

    /** Parses custom headers from the multiline "requestHeaders" field or Obtainium's requestHeader list. */
    fun customHeaders(settings: Map<String, Any?>): Map<String, String> {
        val lines = mutableListOf<String>()
        TypedSettings(settings).str("requestHeaders").lines().forEach { lines += it }
        (settings["requestHeader"] as? List<*>)?.forEach { e ->
            when (e) {
                is Map<*, *> -> e["requestHeader"]?.toString()?.let { lines += it }
                is JSONObject -> lines += e.optString("requestHeader")
                is String -> lines += e
            }
        }
        return lines.mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim() to l.substring(it + 1).trim() } }
            .filter { it.first.isNotEmpty() }.toMap()
    }

    /** Hash of the first bytes of the file; uses less of it when the server returns varying data. */
    fun partialHash(url: String, headers: Map<String, String>, allowInsecure: Boolean): String {
        for (size in 1024 downTo 128 step 256) {
            val a = hashRange(url, headers, size, allowInsecure)
            if (a == hashRange(url, headers, size, allowInsecure)) return a
        }
        throw NoVersionError()
    }

    private fun hashRange(url: String, headers: Map<String, String>, bytes: Int, allowInsecure: Boolean): String {
        val (conn, finalUrl) = Http.open(url, headers = headers + mapOf("Range" to "bytes=0-$bytes", "Accept-Encoding" to "identity"), allowInsecure = allowInsecure)
        try {
            if (conn.responseCode !in 200..299) throw HttpError(conn.responseCode, finalUrl)
            return ApkHash.partial(ApkHash.readPrefix(conn.inputStream, bytes + 1))
        } finally { conn.disconnect() }
    }

    fun etag(url: String, headers: Map<String, String>, allowInsecure: Boolean): String? {
        val (conn, _) = Http.open(url, "HEAD", headers, allowInsecure = allowInsecure)
        try { return conn.getHeaderField("ETag")?.ifEmpty { null }?.let { ApkHash.etag(it) } } finally { conn.disconnect() }
    }

    fun pseudoVersion(method: String, url: String, headers: Map<String, String>, allowInsecure: Boolean): String = when (method) {
        "ETag" -> etag(url, headers, allowInsecure)?.ifEmpty { null } ?: throw NoVersionError()
        "APKLinkHash" -> url.hashCode().toString()
        else -> partialHash(url, headers, allowInsecure)
    }

    /** Version of a linked APK plus the settings that record how it was found. */
    class LinkVersion(val version: String, val settingsUpdates: Map<String, Any?>)

    /**
     * Applies the version source of HTML-like sources to one APK link. Release-date versions are
     * filled in later from the details, so they return an empty version here.
     */
    fun linkVersion(caps: VersionCapabilities, settings: Map<String, Any?>, url: String, headers: Map<String, String>, regexInput: () -> String): LinkVersion {
        val s = TypedSettings(settings)
        val insecure = s.bool("allowInsecure")
        val method = s.str(VersionKeys.PSEUDO_METHOD).ifEmpty { "partialAPKHash" }
        fun result(version: String, pseudo: Boolean, updated: Map<String, Any?> = settings) =
            LinkVersion(version, mapOf(VersionKeys.LATEST_IS_PSEUDO to pseudo, VersionKeys.NOTICES to updated[VersionKeys.NOTICES]))
        val readable by lazy { VersionPlan.withoutNotice(settings, VersionKeys.EXTRACT_FROM_APK) }
        when (VersionPlan.sourceOf(caps, settings)) {
            VersionSource.RELEASE_DATE -> return result("", true)
            VersionSource.REGEX -> {
                val v = try { VersionService.extractVersion(s.str(VersionKeys.REGEX), s.str("matchGroupToUse"), regexInput()) } catch (_: NoVersionError) { null }
                return result(v ?: throw NoVersionError(Loc.t("Version regex didn't match the APK link or page.")), false, readable)
            }
            VersionSource.APK -> if (VersionKeys.EXTRACT_FROM_APK !in VersionPlan.notices(settings)) {
                try {
                    return result(ApkVersionReader.read(url, headers, insecure, VersionPlan.usesVersionCode(settings)), false, readable)
                } catch (e: ApkVersionUnsupported) {
                    Logs.info("Can't read the version from $url (${e.reason}), using a pseudo-version")
                    // A server without range support already sent enough to hash; no need to ask again.
                    val known = when (method) { "ETag" -> e.etagHash; "APKLinkHash" -> null; else -> e.partialHash }
                    return result(known ?: pseudoVersion(method, url, headers, insecure), true, VersionPlan.withNotice(settings, VersionKeys.EXTRACT_FROM_APK, e.reason))
                }
            }
            else -> {}
        }
        return result(pseudoVersion(method, url, headers, insecure), true)
    }

    private fun parseReleaseText(regex: String?, group: String?, format: String?, text: String): Long? {
        if (regex.isNullOrEmpty()) return null
        val raw = try { VersionService.extractVersion(regex, group, text) } catch (e: ObtainiumError) { return null }
        if (raw.isNullOrEmpty()) return null
        val norm = raw.replace(Regex("(\\d+)(st|nd|rd|th)\\b", RegexOption.IGNORE_CASE)) { it.groupValues[1] }
            .replace(Regex("(?<=\\d)\\s*([ap]m)\\b", RegexOption.IGNORE_CASE)) { it.groupValues[1].uppercase() }
        val f = format?.trim()
        if (!f.isNullOrEmpty()) runCatching { SimpleDateFormat(f, Locale.US).parse(norm)?.time }.getOrNull()?.let { return it }
        return x.vladgba.goatstore.core.parseIsoDate(norm.replace(' ', 'T')) ?: x.vladgba.goatstore.core.parseIsoDate(norm)
    }

    private fun sameLink(a: String, b: String): Boolean {
        fun n(x: String) = runCatching { URI(x.substringBefore('#')).normalize().toString() }.getOrDefault(x)
        return n(a) == n(b)
    }

    /** Port of extractHtmlReleaseDate: scoped to the selected link's own block first, then the whole text. */
    fun releaseDate(regex: String?, group: String?, format: String?, whole: String, pageHtml: String? = null, selectedLink: String? = null, baseUrl: String? = null): Long? {
        if (regex.isNullOrEmpty()) return null
        if (pageHtml != null && selectedLink != null) {
            val doc = runCatching { parseHtml(pageHtml) }.getOrNull()
            for (a in doc?.select("a").orEmpty()) {
                val href = a.attr("href").trim()
                if (href.isEmpty()) continue
                if (!sameLink(ensureAbsoluteUrl(href, baseUrl ?: selectedLink), selectedLink)) continue
                var el: org.jsoup.nodes.Element? = a
                var depth = 0
                while (depth < 4 && el != null) {
                    val text = el.wholeText().trim().replace("\r\n", "\n").replace("\n", "\\n") + "\\n"
                    parseReleaseText(regex, group, format, text)?.let { return it }
                    el = el.parent(); depth++
                }
            }
        }
        return parseReleaseText(regex, group, format, whole)
    }
}

class HTML : AppSource() {
    override val name = "HTML"
    override val id = "HTML"
    override val allowIncludeZips = true
    override val suppressStandardVersionExtraction = true
    override val versionCapabilities = VersionCapabilities(html = true, supportsReleaseDate = true, nativeCodeMatching = true)

    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Link options"),
        FormSubForm(
            "intermediateLink", "Intermediate link",
            listOf(
                FormText("customLinkFilterRegex", "Intermediate link regular expression", required = true, isRegex = true, hint = "([0-9]+.)*[0-9]+/$"),
                FormSwitch("autoLinkFilterByArch", "Filter intermediate links by CPU architecture"),
                FormSwitch("filterByLinkText", "Filter links by link text"),
                FormSwitch("matchLinksOutsideATags", "Match links outside <a> tags"),
                FormSwitch("skipSort", "Skip sorting"),
                FormSwitch("reverseSort", "Take the first link (reverse sort)"),
                FormSwitch("sortByLastLinkSegment", "Sort by only the last segment of the link"),
            ),
        ),
        FormText("customLinkFilterRegex", "Custom APK link filter by regular expression", isRegex = true, hint = "Default: \\.apk$"),
        FormSwitch("filterByLinkText", "Filter links by link text"),
        FormSwitch("matchLinksOutsideATags", "Match links outside <a> tags"),
        FormSwitch("skipSort", "Skip sorting"),
        FormSwitch("reverseSort", "Take the first link (reverse sort)"),
        FormSwitch("sortByLastLinkSegment", "Sort by only the last segment of the link"),
        FormSwitch("directAPKLink", "Treat the URL itself as the APK link"),
        FormHeader("Request headers"),
        FormSubForm("requestHeader", "Request header", listOf(FormText("requestHeader", "Request header (Name: value)")), listOf(mapOf("requestHeader" to "User-Agent: ${Http.DEFAULT_UA}"))),
    )

    override val itemsAfterVersion: List<FormItem> = listOf(
        FormHeader("Release date"),
        FormText("releaseDateRegEx", "Release date regular expression", isRegex = true).apply {
            requiredWhen = { VersionPlan.sourceOf(versionCapabilities, it) == VersionSource.RELEASE_DATE }
        },
        FormText("releaseDateMatchGroup", "Match group for release date"),
        FormText("releaseDateDateFormat", "Release date format (e.g. yyyy-MM-dd)"),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String = url

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean) = LinkScraper.customHeaders(settings)

    /** Intermediate steps, each with its own settings as Obtainium stores them in `intermediateLink`. */
    private fun intermediateSteps(settings: Map<String, Any?>): List<TypedSettings> {
        val out = mutableListOf<Map<String, Any?>>()
        (settings["intermediateLink"] as? List<*>)?.forEach { e ->
            val m = when (e) { is Map<*, *> -> e.mapKeys { it.key.toString() }; is JSONObject -> x.vladgba.goatstore.core.jsonToMap(e); else -> null } ?: return@forEach
            if (m["customLinkFilterRegex"]?.toString().orEmpty().isNotEmpty()) out += m
        }
        val top = TypedSettings(settings)
        top.str("intermediateLinks").lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach {
            out += mapOf("customLinkFilterRegex" to it, "autoLinkFilterByArch" to top.bool("autoLinkFilterByArch"))
        }
        return out.take(10).map { TypedSettings(it) }
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val s = TypedSettings(settings)
        var current = standardUrl
        for (step in intermediateSteps(settings)) {
            val res = sourceRequest(current, settings).requireOk()
            var links = LinkScraper.grabLinks(res.body, res.finalUrl, step)
            if (step.bool("autoLinkFilterByArch")) links = ApkFilter.filterByArch(links)
            if (links.isEmpty()) throw NoReleasesError(current)
            current = links.last().first
        }
        var links: List<Pair<String, String>>
        var whole = current
        var pageHtml: String? = null
        if (!s.bool("directAPKLink")) {
            val res = sourceRequest(current, settings).requireOk()
            pageHtml = res.body
            whole = res.body.replace("\r\n", "\n").replace("\n", "\\n")
            links = LinkScraper.grabLinks(res.body, res.finalUrl, s)
            links = ApkFilter.filter(links, s.str("apkFilterRegEx"), s.bool("invertAPKFilter"))
            if (links.isEmpty()) throw NoReleasesError(current)
        } else links = listOf(current to current)
        val rel = links.last().first
        val relDecoded = runCatching { URLDecoder.decode(rel.replace("+", "%2B"), "UTF-8") }.getOrDefault(rel)
        val v = LinkScraper.linkVersion(versionCapabilities, settings, rel, requestHeaders(settings, rel, true)) { if (s.bool("versionExtractWholePage")) whole else relDecoded }
        val date = LinkScraper.releaseDate(s.str("releaseDateRegEx"), s.str("releaseDateMatchGroup"), s.str("releaseDateDateFormat"), whole, pageHtml, rel, current)
        val file = runCatching { URI(rel).path.trimEnd('/').substringAfterLast('/') }.getOrNull().orEmpty().ifEmpty { URI(rel).host }
        return APKDetails(v.version, listOf("${rel.hashCode()}-$file" to rel), AppNames(URI(standardUrl).host, "App"), releaseDate = date, settingsUpdates = v.settingsUpdates)
    }
}

class DirectAPKLink : AppSource() {
    override val name = "Direct APK link"
    override val id = "DirectAPKLink"
    override val versionDetectionDisallowed = true
    override val suppressStandardVersionExtraction = true
    override val versionCapabilities = VersionCapabilities(directApk = true, matchingDisallowed = true, regexAvailable = false)
    override val excludeCommonSettingKeys = listOf("versionExtractionRegEx", "matchGroupToUse", "apkFilterRegEx", "autoApkFilterByArch")
    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Request headers"),
        FormSubForm("requestHeader", "Request header", listOf(FormText("requestHeader", "Request header (Name: value)")), listOf(mapOf("requestHeader" to "User-Agent: ${Http.DEFAULT_UA}"))),
        FormHeader("ZIP options"),
        FormText("zippedApkFilterRegEx", "Filter APKs inside ZIP", isRegex = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        if (!forSelection) return url
        val path = runCatching { URI(url).path }.getOrNull() ?: throw InvalidUrlError(name)
        if (!isApkOrContainer(path, true)) throw InvalidUrlError(name)
        return url
    }

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean) = LinkScraper.customHeaders(settings)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val v = LinkScraper.linkVersion(versionCapabilities, settings, standardUrl, requestHeaders(settings, standardUrl, true)) { standardUrl }
        val file = URI(standardUrl).path.substringAfterLast('/')
        return APKDetails(v.version, listOf(file to standardUrl), AppNames(URI(standardUrl).host, file.substringBeforeLast('.')), settingsUpdates = v.settingsUpdates)
    }
}
