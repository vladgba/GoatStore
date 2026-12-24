package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class NeutronCode : AppSource() {
    override var hosts = listOf("neutroncode.com")
    override val name = "NeutronCode"
    override val id = "NeutronCode"
    override val showReleaseDateAsVersionToggle = true
    override val changeLogPageIsStandardUrl = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/downloads/file/[^/]+", name)

    private val months = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")

    private fun formatDate(s: String): Long? {
        val parts = s.split(' ')
        if (parts.size != 3) return null
        val mi = parts.indexOfFirst { it.toIntOrNull() == null }
        if (mi < 0) return null
        val month = months.indexOf(parts[mi].lowercase()).takeIf { it >= 0 }?.plus(1) ?: throw IllegalArgumentException(Loc.t("Invalid month name: %1\$s", parts[mi]))
        val nums = parts.filterIndexed { i, _ -> i != mi }.map { it.toIntOrNull() }
        if (nums.any { it == null } || nums.size != 2) return null
        val a = nums[0]!!; val b = nums[1]!!
        val year = if (a > 31) a else if (b > 31) b else if (a.toString().length == 4) a else b
        val day = if (a == year) b else a
        return parseIsoDate("$year-%02d-%02d".format(month, day))
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val doc = parseHtml(getText(standardUrl, settings))
        val appName = doc.selectFirst(".pd-title")?.html()
        val filename = doc.selectFirst(".pd-filename .pd-float")?.html()?.trim() ?: throw NoReleasesError()
        val version = doc.selectFirst(".pd-version-txt")?.nextElementSibling()?.html()
        if (version.isNullOrEmpty()) throw NoVersionError()
        val date = doc.selectFirst(".pd-date-txt")?.nextElementSibling()?.html()?.let { formatDate(it) }
        val changelog = doc.select(".pd-fdesc p").lastOrNull()?.html()
        return APKDetails(
            version, apkUrlsFromUrls(listOf("https://${hosts[0]}/download/$filename")),
            AppNames(name, appName ?: standardUrl.split('/').last()), releaseDate = date, changeLog = changelog,
        )
    }
}
