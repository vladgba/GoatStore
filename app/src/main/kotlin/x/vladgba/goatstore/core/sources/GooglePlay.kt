package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.core.*
import java.net.URI

/** Google Play via APKPure mirror (ObtainiumPlus). */
class GooglePlay : AppSource() {
    override val name = "Google Play"
    override val id = "GooglePlay"
    override var hosts: List<String> = listOf("play.google.com")
    override val allowSubDomains = true
    override val naiveStandardVersionDetection = true

    private fun idParam(url: String): String? {
        val q = runCatching { URI(url).rawQuery }.getOrNull() ?: url.substringAfter('?', "")
        return q.split('&').firstOrNull { it.startsWith("id=") }?.substringAfter("id=")?.takeIf { it.isNotEmpty() }
    }

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        val appId = idParam(url) ?: throw InvalidUrlError(name)
        return "https://play.google.com/store/apps/details?id=$appId"
    }

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? = idParam(standardUrl)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = idParam(standardUrl) ?: throw InvalidUrlError(name)
        try {
            return APKPure().getLatestApkDetails("https://apkpure.com/any-name/$appId", settings)
        } catch (e: ObtainiumError) {
            throw ObtainiumError(Loc.t("Google Play mirror error: %1\$s", e.message))
        }
    }
}
