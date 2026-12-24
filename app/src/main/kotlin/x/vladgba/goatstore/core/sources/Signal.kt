package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*

class Signal : AppSource() {
    override val name = "Signal"
    override val id = "Signal"
    override var hosts: List<String> = listOf("signal.org")
    override val allowOverride = false

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) = "https://signal.org/android/apk/"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val json = JSONObject(getText("https://updates.signal.org/android/latest.json", settings))
        val version = json.optString("versionName").ifEmpty { throw NoVersionError() }
        val apkUrl = json.optString("url").ifEmpty { throw NoVersionError() }
        val changeLog = runCatching {
            val notes = JSONObject(getText("https://updates.signal.org/android/release-notes.json", settings)).optJSONArray("releases")
            var found: String? = null
            if (notes != null) for (i in 0 until notes.length()) {
                val r = notes.getJSONObject(i)
                if (r.optString("version") == version || r.optString("versionName") == version) { found = r.optString("notes").ifEmpty { null }; break }
            }
            found
        }.getOrNull()
        return APKDetails(version, listOf("Signal-$version.apk" to apkUrl), AppNames("Signal Foundation", "Signal"), changeLog = changeLog)
    }
}
