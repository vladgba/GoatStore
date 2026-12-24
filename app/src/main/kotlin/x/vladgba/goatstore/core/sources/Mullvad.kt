package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.*

class Mullvad : AppSource() {
    override val name = "Mullvad"
    override val id = "Mullvad"
    override var hosts: List<String> = listOf("mullvad.net")

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "", name)

    override fun changeLogPageFromStandardUrl(standardUrl: String) =
        "https://github.com/mullvad/mullvadvpn-app/blob/master/CHANGELOG.md"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val body = getText("$standardUrl/en/download/android", settings)
        val version = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(body)
            .map { it.groupValues[1] }
            .filter { it.contains("Latest version: ") }
            .mapNotNull { Regex("[0-9]+(\\.[0-9]+)*").find(it)?.value }
            .firstOrNull() ?: throw NoVersionError()
        val changeLog = runCatching {
            GitHub().apply { hostChanged = true }
                .getLatestApkDetails("https://github.com/mullvad/mullvadvpn-app", mapOf("fallbackToOlderReleases" to true)).changeLog
        }.getOrNull()
        return APKDetails(version, apkUrlsFromUrls(listOf("https://mullvad.net/download/app/apk/latest")), AppNames(name, "Mullvad-VPN"), changeLog = changeLog)
    }
}
