package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.*

class VLC : AppSource() {
    override val name = "VLC"
    override val id = "VLC"
    override var hosts: List<String> = listOf("get.videolan.org", "videolan.org")
    override val allowOverride = false

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) = "https://get.videolan.org/vlc-android/"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val baseUrl = "https://get.videolan.org/vlc-android/"
        val body = getText(baseUrl, settings)
        val versions = Regex("""href="([0-9]+\.[0-9]+\.[0-9]+)/"""").findAll(body).map { it.groupValues[1] }.toList()
        if (versions.isEmpty()) throw NoReleasesError()
        val latest = versions.sortedWith { a, b ->
            val ap = a.split('.').map { it.toInt() }; val bp = b.split('.').map { it.toInt() }
            var c = 0
            for (i in 0 until minOf(ap.size, bp.size)) { c = bp[i].compareTo(ap[i]); if (c != 0) break }
            if (c != 0) c else bp.size.compareTo(ap.size)
        }.first()
        val versionUrl = "$baseUrl$latest/"
        val vbody = getText(versionUrl, settings)
        val apks = Regex("""href="([^"]*\.apk)"""", RegexOption.IGNORE_CASE).findAll(vbody).map { it.groupValues[1] }.map { it to "$versionUrl$it" }.toList()
        if (apks.isEmpty()) throw NoApkError()
        val date = Regex("""<td[^>]*>\s*([0-9]{4}-[0-9]{2}-[0-9]{2})""").find(vbody)?.groupValues?.get(1)?.let { parseIsoDate(it) }
        return APKDetails(latest, apks, AppNames("VideoLAN", "VLC"), releaseDate = date)
    }
}
