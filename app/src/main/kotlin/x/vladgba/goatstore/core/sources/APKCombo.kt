package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.core.*

/** Tombstone (ObtainX): APKCombo is retired; tracked apps load but checks fail. */
class APKCombo : AppSource() {
    override val name = "APKCombo"
    override val id = "APKCombo"
    override var hosts: List<String> = listOf("apkcombo.com")
    override val allowOverride = false
    override val showReleaseDateAsVersionToggle = true
    override val inferAppIdFromUrlPath = true

    private fun retired() = ObtainiumError(Loc.t("APKCombo is no longer available (the site was retired). Move this app to another source."))

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/+[^/]+/+[^/]+", name)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails = throw retired()

    override fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String = throw retired()
}
