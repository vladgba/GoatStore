package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import android.os.Build
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.APKDetails
import x.vladgba.goatstore.core.ApkFilter
import x.vladgba.goatstore.core.AppNames
import x.vladgba.goatstore.core.AppSource
import x.vladgba.goatstore.core.FormHeader
import x.vladgba.goatstore.core.FormItem
import x.vladgba.goatstore.core.FormSwitch
import x.vladgba.goatstore.core.FormText
import x.vladgba.goatstore.core.Http
import x.vladgba.goatstore.core.HttpError
import x.vladgba.goatstore.core.NoReleasesError
import x.vladgba.goatstore.core.NoVersionError
import x.vladgba.goatstore.core.ObtainiumError
import x.vladgba.goatstore.core.TypedSettings
import x.vladgba.goatstore.core.VersionPlan
import x.vladgba.goatstore.core.stripTags
import x.vladgba.goatstore.core.urlEncode
import java.io.InputStreamReader
import java.net.URI

/** Shared logic for the F-Droid packages API (f-droid.org and IzzyOnDroid). */
object FDroidApi {
    val versionItems: List<FormItem> = listOf(
        FormHeader("Version selection"),
        FormText("filterVersionsByRegEx", "Filter versions by regular expression", isRegex = true),
        FormSwitch("trySelectingSuggestedVersionCode", "Try selecting the suggested versionCode APK", value = true),
        FormSwitch("autoSelectHighestVersionCode", "Auto-select highest versionCode APK"),
    )

    fun fromPackagesApi(
        src: AppSource, apiUrl: String, apkPrefix: String, standardUrl: String, sourceName: String,
        settings: Map<String, Any?>, nativecodePageUrl: String? = null,
    ): APKDetails {
        val res = src.sourceRequest(apiUrl, settings)
        if (!res.ok) throw HttpError(res.code, apiUrl)
        val s = TypedSettings(settings)
        val o = JSONObject(res.body)
        val suggested = if (o.has("suggestedVersionCode")) o.optLong("suggestedVersionCode") else null
        var releases = o.optJSONArray("packages")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
        s.strOrNull("apkFilterRegEx")?.let { re -> val r = Regex(re); releases = releases.filter { r.containsMatchIn("${apkPrefix}_${it.optLong("versionCode")}.apk") } }
        if (releases.isEmpty()) throw NoReleasesError()
        var version: String? = null
        var choices: List<JSONObject> = emptyList()
        val vFilter = s.strOrNull("filterVersionsByRegEx")
        val trySuggested = s.bool("trySelectingSuggestedVersionCode", true)
        if (trySuggested && suggested != null && vFilter == null) {
            releases.filter { it.optLong("versionCode") == suggested }.takeIf { it.isNotEmpty() }?.let { choices = it; version = it.first().optString("versionName") }
        }
        if (vFilter != null) {
            choices = emptyList()
            version = releases.firstOrNull { Regex(vFilter).containsMatchIn(it.optString("versionName")) }?.optString("versionName") ?: throw NoVersionError()
        }
        val v = version ?: releases.first().optString("versionName").ifEmpty { throw NoVersionError() }
        if (choices.isEmpty()) choices = releases.filter { it.optString("versionName") == v }
        var releaseDate: Long? = null
        if (nativecodePageUrl != null) runCatching {
            val html = src.getText(nativecodePageUrl, settings)
            // Each package version block lists "Added on <date>" and native code.
            val blocks = html.split("package-version-header").drop(1)
            val codeToAbi = mutableMapOf<Long, List<String>>()
            for (b in blocks) {
                val code = Regex("""versionCode[^0-9]*(\d+)""").find(b)?.groupValues?.get(1)?.toLongOrNull()
                    ?: Regex("""_(\d+)\.apk""").find(b)?.groupValues?.get(1)?.toLongOrNull() ?: continue
                val nat = Regex("""package-version-nativecode[^>]*>([^<]+)<""").find(b)?.groupValues?.get(1)?.trim()?.split(Regex("[,\\s]+"))?.filter { it.isNotEmpty() }
                if (nat != null) codeToAbi[code] = nat
                if (releaseDate == null && choices.any { it.optLong("versionCode") == code }) {
                    Regex("""(\d{4}-\d{2}-\d{2})""").find(b)?.groupValues?.get(1)?.let { releaseDate = x.vladgba.goatstore.core.parseIsoDate(it) }
                }
            }
            if (s.bool("autoApkFilterByArch") && choices.size > 1 && codeToAbi.isNotEmpty()) {
                choices = ApkFilter.bestForDevice(choices) { codeToAbi[it.optLong("versionCode")].orEmpty() }
            }
        }
        if (choices.size > 1) {
            if (s.bool("autoSelectHighestVersionCode")) choices = listOf(choices.maxBy { it.optLong("versionCode") })
            else if (trySuggested && suggested != null) choices.filter { it.optLong("versionCode") == suggested }.takeIf { it.isNotEmpty() }?.let { choices = it }
        }
        if (choices.isEmpty()) throw NoReleasesError()
        val finalVersion = if (VersionPlan.usesVersionCode(settings)) choices.first().optLong("versionCode").toString() else v
        val urls = choices.map { "${apkPrefix}_${it.optLong("versionCode")}.apk" }.distinct()
        return APKDetails(finalVersion, AppSource.apkUrlsFromUrls(urls), AppNames(sourceName, URI(standardUrl).path.trimEnd('/').substringAfterLast('/')), releaseDate = releaseDate)
    }
}

class FDroid : AppSource() {
    override var hosts = listOf("f-droid.org")
    override val name = "F-Droid"
    override val id = "FDroid"
    override val canSearch = true
    override val naiveStandardVersionDetection = true
    override val nativeVersionCodeMatching = true
    override val inferAppIdFromUrlPath = true
    override val appSettingItems = FDroidApi.versionItems

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        // Every spelling (www, language prefix, trailing parts) becomes the one canonical address.
        val page = regexMatches(url, hosts, "(www\\.)?", "/+(?:[^/?#]+/+)?packages/+[^/?#]+", name)
        return "https://${hosts.first()}/packages/${page.substringAfterLast('/')}/"
    }

    override fun standardizeUrl(url: String): String =
        if (hostIdenticalDespiteAnyChange) sourceSpecificStandardizeUrl(preStandardizeUrl(url), false) else super.standardizeUrl(url)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoReleasesError()
        val host = URI(standardUrl).host
        val official = !hostChanged || hostIdenticalDespiteAnyChange
        var d = FDroidApi.fromPackagesApi(
            this, "https://$host/api/v1/packages/$appId", "https://$host/repo/$appId", standardUrl, name, settings,
            if (official) "https://$host/en/packages/$appId/" else null,
        )
        if (official) runCatching {
            val yml = getText("https://gitlab.com/fdroid/fdroiddata/-/raw/master/metadata/$appId.yml", settings).lines()
            yml.firstOrNull { it.startsWith("AuthorName: ") }?.let { d = d.copy(names = d.names.copy(author = it.substringAfter(": "))) }
            yml.firstOrNull { it.startsWith("Changelog: ") }?.substringAfter(": ")?.trim()?.let { cl ->
                d = d.copy(changeLog = cl)
                if (("github.com" in cl || "gitlab.com" in cl) && "/blob/" in cl) {
                    d = d.copy(changeLog = getText(cl.replaceFirst("/blob/", "/raw/"), settings).take(4000))
                }
            }
            val icon = "https://$host/repo/$appId/en-US/icon.png"
            d = d.copy(iconUrl = icon)
        }
        return d
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val html = getText("https://search.${hosts[0]}/?q=${query.urlEncode()}", emptyMap())
        val out = linkedMapOf<String, List<String>>()
        Regex("""<a[^>]+href="(https://f-droid\.org/[^"]*packages/[^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).forEach { m ->
            val name = Regex("""package-name[^>]*>(.*?)<""", RegexOption.DOT_MATCHES_ALL).find(m.groupValues[2])?.groupValues?.get(1)?.let { stripTags(it) } ?: return@forEach
            val desc = Regex("""package-summary[^>]*>(.*?)<""", RegexOption.DOT_MATCHES_ALL).find(m.groupValues[2])?.groupValues?.get(1)?.let { stripTags(it) } ?: ""
            out[m.groupValues[1].replace("/en/packages/", "/packages/").trimEnd('/')] = listOf(name, desc)
        }
        return out
    }
}

class IzzyOnDroid : AppSource() {
    override var hosts = listOf("izzysoft.de")
    override val name = "IzzyOnDroid"
    override val id = "IzzyOnDroid"
    override val allowSubDomains = true
    override val inferAppIdFromUrlPath = true
    override val appSettingItems = FDroidApi.versionItems

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        val host = URI(url).host ?: ""
        return if (host.startsWith("android.")) regexMatches(url, hosts, "android\\.", "/repo/apk/[^/]+", name)
        else regexMatches(url, hosts, "apt\\.", "/fdroid/index/apk/[^/]+", name)
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoReleasesError()
        return FDroidApi.fromPackagesApi(
            this, "https://apt.izzysoft.de/fdroid/api/v1/packages/$appId", "https://android.izzysoft.de/frepo/$appId",
            standardUrl, name, settings,
        ).copy(iconUrl = "https://android.izzysoft.de/frepo/$appId/en-US/icon.png")
    }
}

/** Any third-party F-Droid repository (index-v2.json or legacy index.xml). */
class FDroidRepo : AppSource() {
    override val name = "F-Droid third-party repo"
    override val id = "FDroidRepo"
    override val canSearch = true
    override val neverAutoSelect = true
    override val showReleaseDateAsVersionToggle = true
    override val nativeVersionCodeMatching = true
    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("App identifier"),
        FormText("appIdOrName", "App ID or name", hint = "Repos can contain multiple apps", required = true),
        FormHeader("Version selection"),
        FormSwitch("pickHighestVersionCode", "Auto-select highest versionCode APK"),
        FormSwitch("trySelectingSuggestedVersionCode", "Try selecting the suggested versionCode APK", value = true),
    )
    override val searchQueryItems: List<FormItem> = listOf(FormText("url", "F-Droid repo URL", required = true))

    data class Entry(
        val id: String, val name: String, val summary: String, val author: String, val icon: String?,
        val suggestedCode: Long?, val versions: List<Ver>, val changelog: String?, val sourceCode: String?,
    )
    data class Ver(val name: String, val code: Long, val file: String, val added: Long?, val nativecode: List<String>, val size: Long)
    data class Index(val baseUrl: String, val entries: List<Entry>)

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        var u = url.substringBefore('#')
        val appId = Regex("[?&]appId=([^&]+)").find(u)?.groupValues?.get(1)
        u = u.substringBefore('?').removeSuffix("/index.xml").removeSuffix("/index-v2.json").removeSuffix("/index-v1.json").trimEnd('/')
        return if (appId != null) "$u?appId=$appId" else u
    }

    override fun postProcessApp(app: x.vladgba.goatstore.core.App): x.vladgba.goatstore.core.App {
        val appId = Regex("[?&]appId=([^&]+)").find(app.url)?.groupValues?.get(1) ?: return app
        return app.copy(url = app.url.substringBefore('?'), additionalSettings = app.additionalSettings + ("appIdOrName" to appId))
    }

    private fun locStr(o: Any?): String = when (o) {
        is JSONObject -> o.optString("en-US").ifEmpty { o.optString("en") }.ifEmpty { o.keys().asSequence().firstOrNull()?.let { o.optString(it) } ?: "" }
        is String -> o
        else -> ""
    }

    private val cache = HashMap<String, Pair<Long, Index>>()

    fun fetchIndex(url: String, settings: Map<String, Any?>): Index {
        val base = url.substringBefore('?').trimEnd('/')
        synchronized(cache) { cache[base]?.let { if (System.currentTimeMillis() - it.first < 10 * 60_000) return it.second } }
        val candidates = listOf(base, "$base/repo", "$base/fdroid/repo")
        var lastErr: Throwable? = null
        for (c in candidates) {
            try {
                val idx = parseV2("$c/index-v2.json", c)
                synchronized(cache) { cache[base] = System.currentTimeMillis() to idx }
                return idx
            } catch (t: Throwable) { lastErr = t }
            try {
                val idx = parseXml(getText("$c/index.xml", settings), c)
                synchronized(cache) { cache[base] = System.currentTimeMillis() to idx }
                return idx
            } catch (t: Throwable) { lastErr = t }
        }
        throw ObtainiumError(Loc.t("Could not read F-Droid repo index: %1\$s", lastErr?.message))
    }

    private fun parseV2(url: String, base: String): Index = Http.withStream(url) { stream, _ ->
        val entries = mutableListOf<Entry>()
        JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() != "packages") { r.skipValue(); continue }
                r.beginObject()
                while (r.hasNext()) {
                    val id = r.nextName()
                    val p = readObj(r)
                    val meta = p.optJSONObject("metadata") ?: continue
                    val vs = p.optJSONObject("versions") ?: JSONObject()
                    val vers = vs.keys().asSequence().mapNotNull { k ->
                        val v = vs.optJSONObject(k) ?: return@mapNotNull null
                        val m = v.optJSONObject("manifest") ?: return@mapNotNull null
                        val f = v.optJSONObject("file") ?: return@mapNotNull null
                        Ver(
                            m.optString("versionName"), m.optLong("versionCode"), f.optString("name").trimStart('/'),
                            v.optLong("added").takeIf { it > 0 },
                            m.optJSONArray("nativecode")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
                            f.optLong("size", -1),
                        )
                    }.sortedByDescending { it.code }.toList()
                    val iconObj = meta.optJSONObject("icon")
                    val icon = (iconObj?.optJSONObject("en-US") ?: iconObj?.keys()?.asSequence()?.firstOrNull()?.let { iconObj.optJSONObject(it) })?.optString("name")
                    entries += Entry(
                        id, locStr(meta.opt("name")).ifEmpty { id }, locStr(meta.opt("summary")), meta.optString("authorName"),
                        icon?.let { "$base/${it.trimStart('/')}" }, meta.optLong("suggestedVersionCode", -1).takeIf { it > 0 },
                        vers, meta.optString("changelog").ifEmpty { null }, meta.optString("sourceCode").ifEmpty { null },
                    )
                }
                r.endObject()
            }
            r.endObject()
        }
        Index(base, entries)
    }

    private fun parseXml(xml: String, base: String): Index {
        val apps = Regex("<application id=\"([^\"]+)\">(.*?)</application>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { m ->
            val body = m.groupValues[2]
            fun tag(t: String, s: String = body) = Regex("<$t>(.*?)</$t>", RegexOption.DOT_MATCHES_ALL).find(s)?.groupValues?.get(1)?.trim()
            val vers = Regex("<package>(.*?)</package>", RegexOption.DOT_MATCHES_ALL).findAll(body).map { pm ->
                val pb = pm.groupValues[1]
                Ver(
                    tag("version", pb) ?: "", tag("versioncode", pb)?.toLongOrNull() ?: 0, tag("apkname", pb) ?: "",
                    tag("added", pb)?.let { x.vladgba.goatstore.core.parseIsoDate(it) },
                    tag("nativecode", pb)?.split(',')?.filter { it.isNotBlank() } ?: emptyList(), tag("size", pb)?.toLongOrNull() ?: -1,
                )
            }.sortedByDescending { it.code }.toList()
            Entry(
                m.groupValues[1], tag("name") ?: m.groupValues[1], tag("summary") ?: "", tag("author") ?: "",
                tag("icon")?.let { "$base/icons/$it" }, tag("marketvercode")?.toLongOrNull(), vers, tag("changelog"), tag("source"),
            )
        }.toList()
        if (apps.isEmpty()) throw ObtainiumError(Loc.t("Empty index"))
        return Index(base, apps)
    }

    private fun readObj(r: JsonReader): JSONObject {
        val o = JSONObject(); r.beginObject()
        while (r.hasNext()) o.put(r.nextName(), readVal(r))
        r.endObject(); return o
    }
    private fun readVal(r: JsonReader): Any? = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> readObj(r)
        JsonToken.BEGIN_ARRAY -> { val a = JSONArray(); r.beginArray(); while (r.hasNext()) a.put(readVal(r)); r.endArray(); a }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextString().let { it.toLongOrNull() ?: it.toDoubleOrNull() ?: it }
        JsonToken.BOOLEAN -> r.nextBoolean()
        else -> { r.skipValue(); JSONObject.NULL }
    }

    fun findEntry(index: Index, q: String): Entry =
        index.entries.firstOrNull { it.id == q } ?: index.entries.firstOrNull { it.name.equals(q, true) }
            ?: index.entries.firstOrNull { it.name.contains(q, true) } ?: throw ObtainiumError(Loc.t("App %1\$s not found in repo", q))

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        runCatching { findEntry(fetchIndex(standardUrl, settings), TypedSettings(settings).str("appIdOrName")).id }.getOrNull()

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val s = TypedSettings(settings)
        val q = s.strOrNull("appIdOrName") ?: Regex("[?&]appId=([^&]+)").find(standardUrl)?.groupValues?.get(1) ?: throw NoReleasesError()
        val idx = fetchIndex(standardUrl, settings)
        val e = findEntry(idx, q)
        if (e.versions.isEmpty()) throw NoReleasesError()
        val abis = Build.SUPPORTED_ABIS.toList()
        var candidates = e.versions.filter { it.nativecode.isEmpty() || it.nativecode.any { n -> n in abis } }.ifEmpty { e.versions }
        s.strOrNull("apkFilterRegEx")?.let { re -> candidates = candidates.filter { Regex(re).containsMatchIn(it.file) != s.bool("invertAPKFilter") }.ifEmpty { candidates } }
        var chosen = candidates.first()
        if (!s.bool("pickHighestVersionCode") && s.bool("trySelectingSuggestedVersionCode", true) && e.suggestedCode != null) {
            candidates.firstOrNull { it.code == e.suggestedCode }?.let { chosen = it }
        }
        // Newest build per architecture; the list is sorted by version code.
        var sameVersion = candidates.filter { it.name == chosen.name }.distinctBy { it.nativecode.sorted() }
        if (s.bool("autoApkFilterByArch", true)) sameVersion = ApkFilter.bestForDevice(sameVersion) { it.nativecode }
        if (chosen !in sameVersion) chosen = sameVersion.first()
        val version = if (VersionPlan.usesVersionCode(settings)) chosen.code.toString() else chosen.name
        return APKDetails(
            version,
            (if (s.bool("pickHighestVersionCode")) listOf(chosen) else sameVersion).map { it.file.substringAfterLast('/') to "${idx.baseUrl}/${it.file}" },
            AppNames(e.author.ifEmpty { URI(idx.baseUrl).host }, e.name),
            releaseDate = chosen.added, changeLog = e.changelog, appId = e.id, apkSizeBytes = chosen.size.takeIf { it > 0 }, iconUrl = e.icon,
        )
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val url = querySettings["url"]?.toString()?.takeIf { it.isNotBlank() } ?: throw ObtainiumError(Loc.t("Repo URL required"))
        val idx = fetchIndex(sourceSpecificStandardizeUrl(preStandardizeUrl(url), false), emptyMap())
        return idx.entries.filter { query.isBlank() || it.id.contains(query, true) || it.name.contains(query, true) || it.summary.contains(query, true) }
            .associate { "${idx.baseUrl}?appId=${it.id}" to listOf(it.name, it.summary) }
    }
}
