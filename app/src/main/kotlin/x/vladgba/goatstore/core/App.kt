package x.vladgba.goatstore.core

import org.json.JSONArray
import org.json.JSONObject

data class AppNames(val author: String, val name: String)

/** Result of a source lookup, mirrors Obtainium's APKDetails. */
data class APKDetails(
    val version: String,
    val apkUrls: List<Pair<String, String>>,
    val names: AppNames,
    val releaseDate: Long? = null,
    val changeLog: String? = null,
    val releaseUrl: String? = null,
    val allAssetUrls: List<Pair<String, String>> = emptyList(),
    val appId: String? = null,
    val apkSizeBytes: Long? = null,
    val isArchived: Boolean? = null,
    val newerReleasesFilteredOut: Int? = null,
    val iconUrl: String? = null,
    /** Per-app settings the source changed while checking; null removes a key. */
    val settingsUpdates: Map<String, Any?> = emptyMap(),
)

/**
 * Tracked app. Field names and JSON shape match Obtainium so exports can be
 * exchanged between the two apps. Dates are epoch milliseconds in memory and
 * epoch microseconds in JSON (Obtainium's format).
 */
data class App(
    val id: String,
    val url: String,
    val author: String,
    val name: String,
    val installedVersion: String? = null,
    val latestVersion: String,
    val apkUrls: List<Pair<String, String>> = emptyList(),
    val otherAssetUrls: List<Pair<String, String>> = emptyList(),
    val preferredApkIndex: Int = 0,
    val additionalSettings: Map<String, Any?> = emptyMap(),
    val lastUpdateCheck: Long? = null,
    val pinned: Boolean = false,
    val disabled: Boolean = false,
    val categories: List<String> = emptyList(),
    val releaseDate: Long? = null,
    val changeLog: String? = null,
    val releaseUrl: String? = null,
    val overrideSource: String? = null,
    val allowIdChange: Boolean = false,
    val pendingRepoRenameUrl: String? = null,
    val apkSizeBytes: Long? = null,
    val latestVersionChangedAt: Long? = null,
    val consecutiveFailedChecks: Int = 0,
    val isArchived: Boolean? = null,
    val newerReleasesFilteredOut: Int? = null,
    val updateHealthEnabled: Boolean = true,
    val updateHealthDismissedVersion: String? = null,
    /** The user chose not to be offered this version. */
    val skippedVersion: String? = null,
    // GoatStore extensions (ignored by Obtainium on import)
    val iconUrl: String? = null,
    val lastError: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
) {
    val settings: TypedSettings get() = TypedSettings(additionalSettings)
    val finalName: String get() = settings.str("appName").ifBlank { name }
    val finalAuthor: String get() = settings.str("appAuthor").ifBlank { author }
    val trackOnly: Boolean get() = settings.bool("trackOnly")
    val hasPendingRepoRename: Boolean get() = !pendingRepoRenameUrl.isNullOrEmpty()
    val isTempId: Boolean get() = Regex("^[0-9]+$").matches(id) || Regex("^[0-9a-f]{12}$").matches(id)
    val isVersionPseudo: Boolean
        get() = trackOnly || usesReleaseDateVersion || usesPseudoVersionOnly ||
            if (additionalSettings[VersionKeys.LATEST_IS_PSEUDO] != null) settings.bool(VersionKeys.LATEST_IS_PSEUDO)
            else installedVersion != null && VersionPlan.matchOf(additionalSettings) == InstalledVersionMatch.OFF
    val usesReleaseDateVersion: Boolean
        get() = settings.strOrNull(VersionKeys.SOURCE)?.let { it == VersionSource.RELEASE_DATE.key } ?: settings.bool("releaseDateAsVersion")
    val usesPseudoVersionOnly: Boolean get() = settings.str(VersionKeys.SOURCE) == VersionSource.PSEUDO.key
    /** Added without a successful check; the real download links are not known yet. */
    val hasPlaceholderApks: Boolean get() = apkUrls.firstOrNull()?.second == "placeholder"
    val isLatestSkipped: Boolean get() = skippedVersion != null && skippedVersion == latestVersion
    val preferredApk: Pair<String, String>?
        get() = apkUrls.getOrNull(preferredApkIndex) ?: apkUrls.lastOrNull()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("author", author)
        put("name", name)
        put("installedVersion", installedVersion ?: JSONObject.NULL)
        put("latestVersion", latestVersion)
        put("apkUrls", pairsToJson(apkUrls).toString())
        put("otherAssetUrls", pairsToJson(otherAssetUrls).toString())
        put("preferredApkIndex", preferredApkIndex)
        put("additionalSettings", mapToJson(additionalSettings).toString())
        put("lastUpdateCheck", lastUpdateCheck?.times(1000) ?: JSONObject.NULL)
        put("pinned", pinned)
        put("disabled", disabled)
        put("categories", JSONArray(categories))
        put("releaseDate", releaseDate?.times(1000) ?: JSONObject.NULL)
        put("changeLog", changeLog ?: JSONObject.NULL)
        put("releaseUrl", releaseUrl ?: JSONObject.NULL)
        put("overrideSource", overrideSource ?: JSONObject.NULL)
        put("allowIdChange", allowIdChange)
        put("pendingRepoRenameUrl", pendingRepoRenameUrl ?: JSONObject.NULL)
        put("apkSizeBytes", apkSizeBytes ?: JSONObject.NULL)
        put("latestVersionChangedAt", latestVersionChangedAt?.times(1000) ?: JSONObject.NULL)
        put("consecutiveFailedChecks", consecutiveFailedChecks)
        put("isArchived", isArchived ?: JSONObject.NULL)
        put("newerReleasesFilteredOut", newerReleasesFilteredOut ?: JSONObject.NULL)
        put("updateHealthEnabled", updateHealthEnabled)
        put("updateHealthDismissedVersion", updateHealthDismissedVersion ?: JSONObject.NULL)
        put("skippedVersion", skippedVersion ?: JSONObject.NULL)
        put("iconUrl", iconUrl ?: JSONObject.NULL)
        put("lastError", lastError ?: JSONObject.NULL)
        put("addedAt", addedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): App {
            fun optStr(k: String): String? = if (o.isNull(k)) null else o.optString(k)
            fun optMicros(k: String): Long? = if (o.isNull(k) || !o.has(k)) null else o.optLong(k) / 1000
            val settingsRaw = o.opt("additionalSettings")
            val settings = when (settingsRaw) {
                is JSONObject -> jsonToMap(settingsRaw)
                is String -> runCatching { jsonToMap(JSONObject(settingsRaw)) }.getOrDefault(emptyMap())
                else -> emptyMap()
            }
            val cats = o.optJSONArray("categories")?.let { a -> List(a.length()) { a.optString(it) } }
                ?: optStr("category")?.let { listOf(it) } ?: emptyList()
            val migrated = migrateLegacySettings(settings)
            return App(
                id = o.getString("id"),
                url = o.getString("url"),
                author = o.optString("author", ""),
                name = o.optString("name", ""),
                installedVersion = optStr("installedVersion"),
                latestVersion = optStr("latestVersion") ?: "Unknown",
                apkUrls = parsePairs(o.opt("apkUrls")),
                otherAssetUrls = parsePairs(o.opt("otherAssetUrls")),
                preferredApkIndex = o.optInt("preferredApkIndex", -1).let { if (it < 0) 0 else it },
                additionalSettings = migrated,
                lastUpdateCheck = optMicros("lastUpdateCheck"),
                pinned = o.optBoolean("pinned", false),
                disabled = o.optBoolean("disabled", false),
                categories = cats,
                releaseDate = optMicros("releaseDate"),
                changeLog = optStr("changeLog"),
                releaseUrl = optStr("releaseUrl"),
                overrideSource = optStr("overrideSource"),
                allowIdChange = o.optBoolean("allowIdChange", false),
                pendingRepoRenameUrl = optStr("pendingRepoRenameUrl"),
                apkSizeBytes = if (o.isNull("apkSizeBytes") || !o.has("apkSizeBytes")) null else o.optLong("apkSizeBytes"),
                latestVersionChangedAt = optMicros("latestVersionChangedAt"),
                consecutiveFailedChecks = o.optInt("consecutiveFailedChecks", 0),
                isArchived = if (o.isNull("isArchived") || !o.has("isArchived")) null else o.optBoolean("isArchived"),
                newerReleasesFilteredOut = if (o.isNull("newerReleasesFilteredOut") || !o.has("newerReleasesFilteredOut")) null else o.optInt("newerReleasesFilteredOut"),
                updateHealthEnabled = o.optBoolean("updateHealthEnabled", true),
                updateHealthDismissedVersion = optStr("updateHealthDismissedVersion"),
                skippedVersion = optStr("skippedVersion"),
                iconUrl = optStr("iconUrl"),
                lastError = optStr("lastError"),
                addedAt = o.optLong("addedAt", System.currentTimeMillis()),
            )
        }

        /** Older Obtainium exports kept settings as a list of strings, or used legacy keys. */
        private fun migrateLegacySettings(s: Map<String, Any?>): Map<String, Any?> {
            val m = s.toMutableMap()
            // Legacy: versionDetection used to be a dropdown string.
            when (val vd = m["versionDetection"]) {
                is String -> m["versionDetection"] = vd == "standardVersionDetection" || vd == "true"
            }
            if (m["noVersionDetection"] == true) {
                m["versionDetection"] = false
                m.remove("noVersionDetection")
            }
            if (m.containsKey("about") && m["about"] == null) m["about"] = ""
            // Old text fields of the HTML / Direct APK link sources became sub-forms.
            (m["requestHeaders"] as? String)?.let { text ->
                if (!m.containsKey("requestHeader")) m["requestHeader"] = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { mapOf("requestHeader" to it) }
                m.remove("requestHeaders")
            }
            (m["intermediateLinks"] as? String)?.let { text ->
                if (!m.containsKey("intermediateLink")) m["intermediateLink"] = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map {
                    mapOf("customLinkFilterRegex" to it, "autoLinkFilterByArch" to (m["autoLinkFilterByArch"] == true))
                }
                m.remove("intermediateLinks")
            }
            return m
        }

        fun parsePairs(raw: Any?): List<Pair<String, String>> {
            val arr = when (raw) {
                is JSONArray -> raw
                is String -> runCatching { JSONArray(raw) }.getOrNull()
                else -> null
            } ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONArray(i) ?: continue
                    if (e.length() >= 2) add(e.optString(0) to e.optString(1))
                }
            }
        }

        fun pairsToJson(p: List<Pair<String, String>>): JSONArray =
            JSONArray().apply { p.forEach { put(JSONArray().put(it.first).put(it.second)) } }
    }
}

fun mapToJson(m: Map<String, Any?>): JSONObject = JSONObject().apply {
    m.forEach { (k, v) ->
        put(k, when (v) {
            null -> JSONObject.NULL
            is Map<*, *> -> @Suppress("UNCHECKED_CAST") mapToJson(v as Map<String, Any?>)
            is List<*> -> JSONArray(v)
            else -> v
        })
    }
}

fun jsonToMap(o: JSONObject): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>()
    val keys = o.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        out[k] = when (val v = o.opt(k)) {
            JSONObject.NULL -> null
            is JSONObject -> jsonToMap(v)
            is JSONArray -> List(v.length()) { v.opt(it) }
            else -> v
        }
    }
    return out
}

/** Type-safe accessor over additionalSettings, tolerant to string/bool/number mixes. */
class TypedSettings(val raw: Map<String, Any?>) {
    fun str(key: String): String = when (val v = raw[key]) {
        null -> ""
        is String -> v
        else -> v.toString()
    }
    fun strOrNull(key: String): String? = str(key).takeIf { it.isNotEmpty() }
    fun bool(key: String, default: Boolean = false): Boolean = when (val v = raw[key]) {
        null -> default
        is Boolean -> v
        is String -> v.equals("true", true)
        is Number -> v.toInt() != 0
        else -> default
    }
    fun int(key: String, default: Int = 0): Int = when (val v = raw[key]) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: default
        else -> default
    }
}
