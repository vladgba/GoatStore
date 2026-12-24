package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import x.vladgba.goatstore.core.*
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** The APKMirror maintainers do not allow directly downloading APKs, so this source is track-only. */
class APKMirror : AppSource() {
    override var hosts = listOf("apkmirror.com")
    override val name = "APKMirror"
    override val id = "APKMirror"
    override val enforceTrackOnly = true
    override val naiveStandardVersionDetection = true
    override val showReleaseDateAsVersionToggle = true
    override val changeLogIfAnyIsMarkDown = false
    override val inferAppIdEvenWhenTrackOnly = true
    override val maxConcurrentRequestsPerHost = 2

    private val fallbackVersion = "1.0.0"
    // APKUpdater's public API credential, as used by Obtainium.
    private val apiBasicAuth = "Basic YXBpLWFwa3VwZGF0ZXI6cm01cmNmcnVVakt5MDRzTXB5TVBKWFc4"
    private val apiUrl = "https://www.apkmirror.com/wp-json/apkm/v1/app_exists/"
    private val apiBatchSize = 100
    private val apiCacheTtlMs = 5 * 60_000L
    private val apiAuthBlockMs = 24 * 3_600_000L
    private val apiTransientBlockMs = 5 * 60_000L
    private val packagePattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    private class ApiAppInfo(
        val pname: String, val exists: Boolean, val appName: String?, val appLink: String?, val developerName: String?,
        val version: String?, val releaseDate: Long?, val whatsNew: String?, val releaseLink: String?,
    )

    private class ReleaseScrape(val changeLog: String?, val sizeBytes: Long?)

    private val apiCache = HashMap<String, Pair<ApiAppInfo, Long>>()
    private var apiBlockedUntil = 0L

    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Release selection"),
        FormSwitch("fallbackToOlderReleases", "Fall back to older releases", value = true),
        FormText("filterReleaseTitlesByRegEx", "Filter release titles by regular expression", isRegex = true),
        FormSwitch("invertReleaseTitlesFilter", "Invert regular expression (Filter release titles by regular expression)"),
    )

    private fun appVersion(): String = runCatching {
        val ctx = AppContext.ctx
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull() ?: fallbackVersion

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val h = mutableMapOf("User-Agent" to "Obtainium/${appVersion()} (+https://github.com/ImranR98/Obtainium)")
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri != null && apiHostAllowed(uri) && (uri.path ?: "").startsWith("/wp-json/apkm/v1/")) h["Authorization"] = apiBasicAuth
        return h
    }

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/apk/[^/]+/[^/]+", name)

    override fun changeLogPageFromStandardUrl(standardUrl: String): String? = "$standardUrl/#whatsnew"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails =
        getLatestApkDetailsWithContext(standardUrl, settings, null)

    override fun getLatestApkDetailsWithContext(standardUrl: String, settings: Map<String, Any?>, currentApp: App?): APKDetails =
        apiDetailsIfAvailable(standardUrl, settings, currentApp) ?: feedDetails(standardUrl, settings, currentApp)

    private fun passesFilter(re: Regex, text: String, invert: Boolean) = re.containsMatchIn(text) != invert

    private fun apiDetailsIfAvailable(standardUrl: String, settings: Map<String, Any?>, currentApp: App?): APKDetails? {
        val s = TypedSettings(settings)
        val pname = packageIdFor(currentApp, settings) ?: return null
        val uri = runCatching { URI(standardUrl) }.getOrNull()
        if (uri == null || !apiHostAllowed(uri)) return null
        if (hostChanged && !hostIdenticalDespiteAnyChange) return null
        apiBlockedMinutes()?.let { throw RateLimitError(it) }
        val info = getApiInfo(pname, settings)
        if (info == null) {
            apiBlockedMinutes()?.let { throw RateLimitError(it) }
            return null
        }
        if (!info.exists || info.version.isNullOrEmpty() || info.releaseLink == null) throw NoReleasesError()
        if (!apiEntryMatchesStandardUrl(info.appLink, standardUrl)) return null
        val fallback = s.bool("fallbackToOlderReleases")
        val regexFilter = s.strOrNull("filterReleaseTitlesByRegEx")
        if (regexFilter != null) {
            val title = "${info.appName ?: ""} ${info.version} by ${info.developerName ?: ""}".trim()
            if (!passesFilter(Regex(regexFilter), title, s.bool("invertReleaseTitlesFilter"))) {
                if (fallback) return null
                throw NoReleasesError()
            }
        }
        val releaseUrl = absoluteApiLink(info.releaseLink, standardUrl)
        val releaseUri = runCatching { URI(releaseUrl) }.getOrNull()
        if (releaseUri == null || !apiHostAllowed(releaseUri)) return null
        val isNew = releaseUrl != currentApp?.releaseUrl
        val minAge = SourceProvider.effectiveMinAgeDays(settings)
        val tooYoung = SourceProvider.isReleaseTooYoung(info.releaseDate, minAge)
        if (tooYoung && fallback) return null
        val scrape = if (isNew && !tooYoung) scrapeReleaseDetails(releaseUrl, settings) else null
        return APKDetails(
            info.version, emptyList(), getAppNames(standardUrl),
            releaseDate = info.releaseDate,
            changeLog = if (isNew) info.whatsNew ?: scrape?.changeLog else info.whatsNew ?: currentApp?.changeLog,
            releaseUrl = releaseUrl, appId = pname,
            apkSizeBytes = if (isNew) scrape?.sizeBytes else currentApp?.apkSizeBytes,
        )
    }

    private fun feedItems(body: String): List<Element> = Jsoup.parse(body).select("item")

    private fun itemText(item: Element, tag: String): String? = item.selectFirst(tag)?.html()

    private fun feedDate(item: Element): Long? {
        val raw = itemText(item, "pubDate") ?: return null
        val ds = raw.split(' ').take(5).joinToString(" ")
        return runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.parse("$ds GMT")?.time
        }.getOrNull()
    }

    /** The html parser drops <link> text, so the release URL is read from the raw XML of the Nth item. */
    private fun releaseUrlFromFeedBody(body: String, index: Int): String? {
        val segments = body.split(Regex("<item\\b[^>]*>", RegexOption.IGNORE_CASE))
        if (index < 0 || index + 1 >= segments.size) return null
        val after = segments[index + 1]
        val close = after.lowercase().indexOf("</item>")
        val xml = if (close >= 0) after.substring(0, close) else after
        val url = Regex("<link>\\s*([^<]+?)\\s*</link>", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1) ?: return null
        return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun feedDetails(standardUrl: String, settings: Map<String, Any?>, currentApp: App?): APKDetails {
        val s = TypedSettings(settings)
        val fallback = s.bool("fallbackToOlderReleases")
        val regexFilter = s.strOrNull("filterReleaseTitlesByRegEx")
        val res = sourceRequest("$standardUrl/feed/", settings)
        if (res.code != 200) throw HttpError(res.code, res.finalUrl)
        val items = feedItems(res.body)
        val minAge = SourceProvider.effectiveMinAgeDays(settings)
        var target: Element? = null; var targetIdx: Int? = null
        var young: Element? = null; var youngIdx: Int? = null
        var skipped = 0
        for (i in items.indices) {
            if (!fallback && i > skipped) break
            val nameToFilter = itemText(items[i], "title")
            if (regexFilter != null && nameToFilter != null && !passesFilter(Regex(regexFilter), nameToFilter.trim(), s.bool("invertReleaseTitlesFilter"))) continue
            if (SourceProvider.isReleaseTooYoung(feedDate(items[i]), minAge)) {
                if (young == null) { young = items[i]; youngIdx = i }
                skipped++
                continue
            }
            target = items[i]; targetIdx = i
            break
        }
        if (target == null) { target = young; targetIdx = youngIdx }
        if (target == null) throw NoReleasesError(Loc.t("No matching release found"))
        val titleString = itemText(target, "title")
        val releaseDate = feedDate(target)
        val releaseUrl = targetIdx?.let { releaseUrlFromFeedBody(res.body, it) }
        var version: String? = null
        if (titleString != null) version = versionFromTitle(titleString) ?: cleanReleaseTitle(titleString)
        if (version.isNullOrEmpty()) version = titleString
        if (version.isNullOrEmpty()) throw NoVersionError()
        val isNew = !releaseUrl.isNullOrEmpty() && releaseUrl != currentApp?.releaseUrl
        val tooYoung = SourceProvider.isReleaseTooYoung(releaseDate, minAge)
        val scrape = if (isNew && !tooYoung) scrapeReleaseDetails(releaseUrl!!, settings) else null
        return APKDetails(
            version, emptyList(), getAppNames(standardUrl),
            releaseDate = releaseDate,
            changeLog = if (isNew) scrape?.changeLog else currentApp?.changeLog,
            releaseUrl = releaseUrl,
            appId = packageFromFeedBody(res.body),
            apkSizeBytes = if (isNew) scrape?.sizeBytes else currentApp?.apkSizeBytes,
        )
    }

    private fun scrapeReleaseDetails(releaseUrl: String, settings: Map<String, Any?>): ReleaseScrape? = try {
        val res = sourceRequest(releaseUrl, settings)
        if (res.code != 200) null else {
            val changeLog = changeLogFromReleasePageHtml(res.body)
            var size = sizeBytesFromPageText(Jsoup.parse(res.body).body().text())
            if (size == null) {
                val dl = downloadPageUrlFromReleasePage(res.body, releaseUrl)
                if (dl != null) {
                    val r2 = sourceRequest(dl, settings)
                    if (r2.code == 200) size = sizeBytesFromPageText(Jsoup.parse(r2.body).body().text())
                }
            }
            ReleaseScrape(changeLog, size)
        }
    } catch (e: Exception) { null }

    override fun prefetchUpdateInfo(apps: List<App>) {
        if (apiBlockedMinutes() != null) return
        val pnames = LinkedHashSet<String>()
        var settings: Map<String, Any?>? = null
        for (app in apps) {
            val uri = runCatching { URI(app.url) }.getOrNull()
            if (uri == null || !apiHostAllowed(uri)) continue
            if (!packagePattern.matches(app.id)) continue
            pnames += app.id
            if (settings == null) settings = app.additionalSettings
        }
        if (pnames.isEmpty()) return
        val list = pnames.toList()
        var i = 0
        while (i < list.size) {
            try { fetchAppInfoBatch(list.subList(i, minOf(i + apiBatchSize, list.size)), settings ?: emptyMap()) } catch (e: Exception) { return }
            if (apiBlockedMinutes() != null) return
            i += apiBatchSize
        }
    }

    private fun packageIdFor(currentApp: App?, settings: Map<String, Any?>): String? {
        currentApp?.id?.takeIf { packagePattern.matches(it) }?.let { return it }
        (settings["appId"] as? String)?.takeIf { packagePattern.matches(it) }?.let { return it }
        return null
    }

    private fun apiHostAllowed(uri: URI) = uri.host == "www.apkmirror.com" || uri.host == "apkmirror.com"

    private fun apiBlockedMinutes(): Int? {
        val until = apiBlockedUntil
        if (until == 0L) return null
        val now = System.currentTimeMillis()
        if (now >= until) { apiBlockedUntil = 0L; return null }
        return maxOf(1, Math.ceil((until - now) / 60000.0).toInt())
    }

    private fun recordApiFailure(code: Int, res: HttpResponse) {
        val now = System.currentTimeMillis()
        apiBlockedUntil = when {
            res.header("cf-mitigated")?.lowercase()?.trim() == "challenge" -> now + apiTransientBlockMs
            code == 401 || code == 403 -> now + apiAuthBlockMs
            code == 429 || code == 503 -> {
                val ra = res.header("retry-after")?.trim()?.toIntOrNull()
                now + (if (ra != null && ra > 0) ra else 300) * 1000L
            }
            else -> now + apiTransientBlockMs
        }
    }

    private fun getApiInfo(pname: String, settings: Map<String, Any?>): ApiAppInfo? {
        apiCache[pname]?.let { (info, at) ->
            if (System.currentTimeMillis() - at <= apiCacheTtlMs) return info else apiCache.remove(pname)
        }
        return fetchAppInfoBatch(listOf(pname), settings)[pname]
    }

    private fun jstr(o: JSONObject?, k: String): String? = if (o == null || o.isNull(k)) null else o.opt(k) as? String

    private fun fetchAppInfoBatch(pnames: List<String>, settings: Map<String, Any?>): Map<String, ApiAppInfo> {
        val body = JSONObject().put("pnames", JSONArray(pnames)).toString()
        val res = sourceRequest(apiUrl, settings, method = "POST", body = body, headers = mapOf("Content-Type" to "application/json"))
        if (res.code != 200) { recordApiFailure(res.code, res); return emptyMap() }
        val data = JSONObject(res.body).optJSONArray("data") ?: JSONArray()
        val result = LinkedHashMap<String, ApiAppInfo>()
        for (i in 0 until data.length()) {
            val raw = data.optJSONObject(i) ?: continue
            val app = raw.optJSONObject("app"); val dev = raw.optJSONObject("developer"); val rel = raw.optJSONObject("release")
            val info = ApiAppInfo(
                pname = raw.optString("pname"), exists = raw.optBoolean("exists", false),
                appName = jstr(app, "name"), appLink = jstr(app, "link"), developerName = jstr(dev, "name"),
                version = jstr(rel, "version"), releaseDate = apiDate(jstr(rel, "publish_date")),
                whatsNew = plainTextFromHtml(jstr(rel, "whats_new")), releaseLink = jstr(rel, "link"),
            )
            result[info.pname] = info
            apiCache[info.pname] = info to System.currentTimeMillis()
        }
        return result
    }

    private fun absoluteApiLink(link: String, standardUrl: String): String =
        if (link.startsWith("http://") || link.startsWith("https://")) link else URI(standardUrl).resolve(link).toString()

    private fun getAppNames(standardUrl: String): AppNames {
        val temp = standardUrl.substring(standardUrl.indexOf("://") + 3)
        val pathStart = temp.indexOf('/')
        if (pathStart < 0 || pathStart + 1 >= temp.length) throw InvalidUrlError(name)
        val names = temp.substring(pathStart + 1).split('/')
        if (names.size < 3) throw InvalidUrlError(name)
        return AppNames(names[1], names[2])
    }

    // ---- parsing helpers (ports of the top-level apkMirror* functions) ----

    private fun apiDate(raw: String?): Long? {
        if (raw == null || raw.isBlank()) return null
        var n = raw.trim().replaceFirst(' ', 'T')
        if (!n.endsWith("Z")) n += "Z"
        return parseIsoDate(n)
    }

    private fun plainTextFromHtml(html: String?): String? {
        if (html == null || html.isBlank()) return null
        val withBreaks = html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</(?:p|div|li|ul|ol|h[1-6])\\s*>", RegexOption.IGNORE_CASE), "\n")
        val text = Jsoup.parse(withBreaks).body().wholeText()
        val normalized = text.split('\n').map { it.replace(Regex("[ \\t]+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n").trim()
        return normalized.ifEmpty { null }
    }

    private fun apiEntryMatchesStandardUrl(appLink: String?, standardUrl: String): Boolean {
        if (appLink == null || appLink.isBlank()) return false
        val tracked = runCatching { URI(standardUrl).path }.getOrNull()
        if (tracked.isNullOrEmpty()) return false
        fun norm(path: String): String {
            var p = path.trim()
            if (!p.startsWith("/")) p = "/$p"
            while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
            return p.lowercase()
        }
        return norm(appLink) == norm(tracked)
    }

    private fun packageFromFeedBody(body: String): String? =
        Regex("<img[^>]+src=\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.let { packageFromIconUrl(it) }

    private fun cleanReleaseTitle(title: String): String {
        var c = title
        val by = c.lowercase().lastIndexOf(" by ")
        if (by > 0) c = c.substring(0, by)
        c = c.replace(Regex("\\([^)]*\\)"), " ").replace(Regex("\\[[^\\]]*\\]"), " ")
        return c.replace(Regex("\\s+"), " ").trim()
    }

    private fun versionFromTitle(title: String): String? =
        Regex("(?:^|\\s)v?(\\d[\\d.\\-+_]*)(?=\\s|$)").find(cleanReleaseTitle(title))?.groupValues?.get(1)

    private fun packageFromIconUrl(iconUrl: String?): String? {
        if (iconUrl == null || iconUrl.isBlank()) return null
        val path = runCatching { URI(iconUrl.trim()).path }.getOrNull() ?: return null
        val fileName = path.split('/').lastOrNull { it.isNotEmpty() } ?: return null
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val unsized = stem.replaceFirst(Regex("-\\d+x\\d+$"), "")
        for (seg in unsized.split('_').reversed()) {
            if (!packagePattern.matches(seg)) continue
            if (seg.lowercase().contains("apkmirror")) continue
            return seg
        }
        return null
    }

    private fun sizeBytesFromPageText(text: String): Long? {
        val m = Regex("File size:\\s*([0-9][0-9.]*)\\s*(B|KB|MB|GB)\\b", RegexOption.IGNORE_CASE).find(text) ?: return null
        val size = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].uppercase()) { "GB" -> 1L shl 30; "MB" -> 1L shl 20; "KB" -> 1L shl 10; else -> 1L }
        return Math.round(size * mult)
    }

    private fun downloadPageUrlFromReleasePage(html: String, releasePageUrl: String): String? {
        val releaseUri = runCatching { URI(releasePageUrl) }.getOrNull() ?: return null
        val port = if (releaseUri.port >= 0) ":${releaseUri.port}" else ""
        val releaseBase = "${releaseUri.scheme}://${releaseUri.host}$port${releaseUri.path ?: ""}"
        val validPrefix = if (releaseBase.endsWith("/")) releaseBase else "$releaseBase/"
        for (link in Jsoup.parse(html).select("a[href]")) {
            val href = link.attr("href").trim()
            if (href.isEmpty()) continue
            val abs = runCatching { releaseUri.resolve(href.replace(" ", "%20")) }.getOrNull() ?: continue
            val path = (abs.path ?: "").let { if (it.endsWith("/")) it else "$it/" }
            if (!path.endsWith("-apk-download/")) continue
            val p2 = if (abs.port >= 0) ":${abs.port}" else ""
            val url = "${abs.scheme}://${abs.host}$p2$path" + (abs.rawQuery?.let { "?$it" } ?: "")
            if (!url.startsWith(validPrefix)) continue
            return url
        }
        return null
    }

    // ---- change log extraction ----

    private fun norm(t: String) = t.replace(Regex("\\s+"), " ").trim()

    private fun blockText(el: Element): String {
        val parts = mutableListOf<String>()
        for (c in el.children()) {
            if (c.tagName() == "ul" || c.tagName() == "ol") {
                for (li in c.select("li")) {
                    val t = norm(li.text())
                    if (t.isNotEmpty()) parts += "- $t"
                }
            } else {
                val t = norm(c.text())
                if (t.isNotEmpty()) parts += t
            }
        }
        if (parts.isNotEmpty()) return parts.joinToString("\n")
        return norm(el.text())
    }

    private fun isStop(t: String): Boolean {
        val l = t.lowercase()
        return l.startsWith("about ") || l.startsWith("download ") || l.contains(" screenshots") || l.contains(" trailer")
    }

    private fun isNoise(t: String): Boolean {
        val l = t.lowercase()
        return l == "advertisement" || l.startsWith("verified safe to install") || l == "scroll to available downloads" ||
            l == "a more recent upload may be available below!"
    }

    private fun changeLogFromReleasePageHtml(html: String): String? {
        val doc = Jsoup.parse(html)
        val heading = doc.select("h1,h2,h3,h4,h5,h6").firstOrNull { norm(it.text()).lowercase().startsWith("what's new in ") } ?: return null
        val parts = mutableListOf<String>()
        var sib = heading.nextElementSibling()
        while (sib != null) {
            val text = blockText(sib)
            if (isStop(text)) break
            if (text.isNotEmpty() && !isNoise(text)) parts += text
            sib = sib.nextElementSibling()
        }
        return parts.joinToString("\n\n").trim().ifEmpty { null }
    }
}
