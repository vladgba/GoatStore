package x.vladgba.goatstore.core

/** Where an app's version string comes from. [key] is the value Obtainium stores. */
enum class VersionSource(val key: String, val label: String) {
    SOURCE("source", "Version from source"),
    RELEASE_TITLE("releaseTitle", "Version from release title"),
    RELEASE_DATE("releaseDate", "Version from release date"),
    REGEX("regex", "Version from APK link/page regex"),
    APK("apk", "Version from APK"),
    PSEUDO("pseudo", "Pseudo-version only"),
}

/** How the installed app is compared with the source version. */
enum class InstalledVersionMatch(val key: String) { NAME("name"), CODE("code"), OFF("off") }

/** Setting keys shared with Obtainium. Keys starting with "_" are internal state. */
object VersionKeys {
    const val SOURCE = "versionSource"
    const val MATCH = "installedVersionMatch"
    const val DETECTION = "versionDetection"
    const val USE_CODE = "useVersionCodeAsOSVersion"
    const val EXTRACT_FROM_APK = "extractVersionFromApk"
    const val LATEST_IS_PSEUDO = "_latestVersionIsPseudo"
    const val NOTICES = "_autoDisabledSettingNotices"
    const val REGEX = "versionExtractionRegEx"
    const val PSEUDO_METHOD = "defaultPseudoVersioningMethod"

    // Only used while a form is open; never stored.
    const val UI_ADVANCED = "_versionExtractionAdvanced"
    const val UI_COMPARE = "_compareInstalledVersion"
    const val UI_MATCH_CHOICE = "_installedVersionMatchChoice"
    val uiOnly = setOf(UI_ADVANCED, UI_COMPARE, UI_MATCH_CHOICE)
}

/** Which version options a source offers. */
data class VersionCapabilities(
    val html: Boolean = false,
    val directApk: Boolean = false,
    val supportsReleaseTitle: Boolean = false,
    val supportsReleaseDate: Boolean = false,
    val matchingDisallowed: Boolean = false,
    val nativeCodeMatching: Boolean = false,
    val regexAvailable: Boolean = true,
) {
    val isHtmlLike get() = html || directApk
    val availableSources: List<VersionSource>
        get() = when {
            directApk -> listOf(VersionSource.APK, VersionSource.PSEUDO)
            html -> listOfNotNull(VersionSource.APK, VersionSource.REGEX, VersionSource.PSEUDO, VersionSource.RELEASE_DATE.takeIf { supportsReleaseDate })
            else -> listOfNotNull(
                VersionSource.SOURCE, VersionSource.RELEASE_TITLE.takeIf { supportsReleaseTitle }, VersionSource.RELEASE_DATE.takeIf { supportsReleaseDate },
            )
        }
    val defaultSource get() = availableSources.first()
}

/** Resolved version behaviour of an app. Port of Obtainium's version_plan.dart. */
data class VersionPlan(
    val source: VersionSource,
    val match: InstalledVersionMatch,
    val matchingAvailable: Boolean,
    val canChooseVersionCode: Boolean,
) {
    val matchingEnabled get() = matchingAvailable && match != InstalledVersionMatch.OFF

    companion object {
        /** Reads the explicit choice, or derives it from the older separate switches. */
        fun sourceOf(caps: VersionCapabilities, settings: Map<String, Any?>): VersionSource {
            val s = TypedSettings(settings)
            val raw = s.str(VersionKeys.SOURCE)
            caps.availableSources.firstOrNull { it.key == raw }?.let { return it }
            if (caps.supportsReleaseDate && s.bool("releaseDateAsVersion")) return VersionSource.RELEASE_DATE
            if (caps.isHtmlLike) {
                if (caps.html && s.str(VersionKeys.REGEX).isNotBlank()) return VersionSource.REGEX
                if (!s.bool(VersionKeys.EXTRACT_FROM_APK, true) && VersionKeys.EXTRACT_FROM_APK !in notices(settings)) return VersionSource.PSEUDO
                return VersionSource.APK
            }
            if (caps.supportsReleaseTitle && s.bool("releaseTitleAsVersion")) return VersionSource.RELEASE_TITLE
            return VersionSource.SOURCE
        }

        fun matchOf(settings: Map<String, Any?>): InstalledVersionMatch {
            val s = TypedSettings(settings)
            InstalledVersionMatch.entries.firstOrNull { it.key == s.str(VersionKeys.MATCH) }?.let { return it }
            return when {
                !s.bool(VersionKeys.DETECTION, true) -> InstalledVersionMatch.OFF
                s.bool(VersionKeys.USE_CODE) -> InstalledVersionMatch.CODE
                else -> InstalledVersionMatch.NAME
            }
        }

        fun usesVersionCode(settings: Map<String, Any?>) = matchOf(settings) == InstalledVersionMatch.CODE

        /** Like [matchOf], but prefers the values of an open form. */
        fun formMatch(values: Map<String, Any?>): InstalledVersionMatch {
            val s = TypedSettings(values)
            val stored = matchOf(values)
            if (!s.bool(VersionKeys.UI_COMPARE, stored != InstalledVersionMatch.OFF)) return InstalledVersionMatch.OFF
            return when (s.str(VersionKeys.UI_MATCH_CHOICE)) {
                "code" -> InstalledVersionMatch.CODE
                "name" -> InstalledVersionMatch.NAME
                else -> if (stored == InstalledVersionMatch.CODE) stored else InstalledVersionMatch.NAME
            }
        }

        fun resolve(caps: VersionCapabilities, settings: Map<String, Any?>): VersionPlan {
            val s = TypedSettings(settings)
            val source = sourceOf(caps, settings)
            val match = formMatch(settings)
            val available = !caps.matchingDisallowed && source != VersionSource.RELEASE_DATE && source != VersionSource.PSEUDO && !s.bool("trackOnly")
            val hasRegex = s.str(VersionKeys.REGEX).isNotBlank()
            val canCode = available && when {
                match == InstalledVersionMatch.CODE || caps.nativeCodeMatching -> true
                caps.html -> source == VersionSource.APK || (source == VersionSource.REGEX && hasRegex)
                else -> hasRegex
            }
            return VersionPlan(source, match, available, canCode)
        }

        fun withMatch(settings: Map<String, Any?>, match: InstalledVersionMatch): Map<String, Any?> = settings + mapOf(
            VersionKeys.MATCH to match.key,
            VersionKeys.DETECTION to (match != InstalledVersionMatch.OFF),
            VersionKeys.USE_CODE to (match == InstalledVersionMatch.CODE),
        )

        /** Sets the version source and keeps the older switches in sync, so exports stay readable by older Obtainium versions. */
        fun withSource(settings: Map<String, Any?>, source: VersionSource, caps: VersionCapabilities): Map<String, Any?> {
            val m = settings.toMutableMap()
            m[VersionKeys.SOURCE] = source.key
            m["releaseDateAsVersion"] = source == VersionSource.RELEASE_DATE
            if (caps.supportsReleaseTitle || "releaseTitleAsVersion" in m) m["releaseTitleAsVersion"] = source == VersionSource.RELEASE_TITLE
            if (caps.isHtmlLike) m[VersionKeys.EXTRACT_FROM_APK] = source != VersionSource.PSEUDO
            return m
        }

        /** Turns form values (or legacy settings) into stored settings. Safe to apply repeatedly. */
        fun normalize(values: Map<String, Any?>, caps: VersionCapabilities): Map<String, Any?> {
            val match = if (caps.matchingDisallowed) InstalledVersionMatch.OFF else formMatch(values)
            return withMatch(withSource(values, sourceOf(caps, values), caps), match) - VersionKeys.uiOnly
        }

        /** Prepares stored settings for editing in a form. */
        fun seedForm(settings: Map<String, Any?>, caps: VersionCapabilities): Map<String, Any?> {
            val match = matchOf(settings)
            return settings + mapOf(
                VersionKeys.UI_COMPARE to (match != InstalledVersionMatch.OFF),
                VersionKeys.UI_MATCH_CHOICE to if (match == InstalledVersionMatch.CODE) "code" else "name",
                VersionKeys.SOURCE to sourceOf(caps, settings).key,
            )
        }

        /** [normalize] for an edited app: also drops notices the new choices made irrelevant. */
        fun normalizeEdited(values: Map<String, Any?>, caps: VersionCapabilities): Map<String, Any?> {
            var m = normalize(values, caps)
            val source = sourceOf(caps, m)
            val noMatching = source == VersionSource.RELEASE_DATE || source == VersionSource.PSEUDO
            if (source != VersionSource.APK) m = withoutNotice(m, VersionKeys.EXTRACT_FROM_APK)
            if (noMatching || matchOf(m) != InstalledVersionMatch.OFF) m = withoutNotice(m, VersionKeys.DETECTION)
            return m
        }

        // ---- settings GoatStore turned off by itself, with the reason ----

        fun notices(settings: Map<String, Any?>): Map<String, String> = when (val raw = settings[VersionKeys.NOTICES]) {
            is Map<*, *> -> raw.entries.associate { it.key.toString() to it.value.toString() }
            is org.json.JSONObject -> jsonToMap(raw).mapValues { it.value.toString() }
            else -> emptyMap()
        }

        fun withNotice(settings: Map<String, Any?>, setting: String, reason: String): Map<String, Any?> =
            settings + (VersionKeys.NOTICES to (notices(settings) + (setting to reason)))

        fun withoutNotice(settings: Map<String, Any?>, setting: String): Map<String, Any?> {
            val n = notices(settings) - setting
            return if (n.isEmpty()) settings - VersionKeys.NOTICES else settings + (VersionKeys.NOTICES to n)
        }

        /** Notices that still matter for the app's current version settings. */
        fun activeNotices(app: App): Map<String, String> {
            if (app.usesReleaseDateVersion || app.usesPseudoVersionOnly) return emptyMap()
            return notices(app.additionalSettings).filterKeys {
                when (it) {
                    VersionKeys.DETECTION -> matchOf(app.additionalSettings) == InstalledVersionMatch.OFF && !app.trackOnly
                    VersionKeys.EXTRACT_FROM_APK -> true
                    else -> false
                }
            }
        }

        fun pseudoMethodLabel(settings: Map<String, Any?>): String = when (TypedSettings(settings).str(VersionKeys.PSEUDO_METHOD)) {
            "APKLinkHash" -> "APK link hash"
            "ETag" -> "ETag"
            else -> "Partial APK hash"
        }
    }
}
