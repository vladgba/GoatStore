package x.vladgba.goatstore.core

/**
 * Version extraction, standard format classification, comparison and
 * install-status reconciliation. Port of Obtainium's version_service.dart and
 * version_normalization.dart. Everything here is pure.
 */
object VersionService {
    fun extractVersion(regex: String?, matchGroup: String?, input: String): String? {
        if (regex.isNullOrEmpty()) return null
        val matches = Regex(regex).findAll(input).toList()
        if (matches.isEmpty()) throw NoVersionError()
        val group = matchGroup?.trim().orEmpty().ifEmpty { "0" }
        val v = replaceMatchGroups(matches.last(), group)
        if (v.isNullOrEmpty()) throw NoVersionError()
        return v
    }

    private fun replaceMatchGroups(match: MatchResult, groupSpec: String): String? {
        var spec = groupSpec
        if (Regex("^\\d+$").matches(spec)) spec = "$$spec"
        val numbers = Regex("\\$\\d+").findAll(spec).toList()
        if (numbers.isEmpty()) return null
        var out = spec
        for (n in numbers) {
            val token = n.value
            val idx = token.substring(1).toInt()
            val value = (if (idx < match.groups.size) match.groups[idx]?.value else null) ?: ""
            out = if (out.contains("\\$token")) out.replace("\\$token", token) else out.replace(token, value)
        }
        return out
    }

    private val standardPatterns: List<String> by lazy {
        val basics = listOf("[0-9]+", "[0-9]+\\.[0-9]+", "[0-9]+\\.[0-9]+\\.[0-9]+", "[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")
        val pre = listOf("-", "\\+")
        val suffixes = listOf("alpha", "beta", "rc", "pre", "dev", "snapshot", "nightly", "ose", "[0-9]+")
        val finals = listOf("\\+[0-9]+", "[0-9]+")
        val r = linkedSetOf<String>()
        for (b in basics) {
            r += b
            for (p in pre) for (s in suffixes) {
                r += "$b$s"; r += "$b$p$s"
                for (f in finals) { r += "$b$s$f"; r += "$b$p$s$f" }
            }
        }
        r.toList()
    }
    private val strictRes by lazy { standardPatterns.map { it to Regex("^$it$") } }
    private val looseRes by lazy { standardPatterns.map { it to Regex(it) } }
    private val strictCache = HashMap<String, Set<String>>()
    private val looseCache = HashMap<String, Set<String>>()

    @Synchronized
    fun formatsFor(version: String, strict: Boolean): Set<String> {
        val cache = if (strict) strictCache else looseCache
        cache[version]?.let { return it }
        val res = (if (strict) strictRes else looseRes).filter { it.second.containsMatchIn(version) }.map { it.first }.toSet()
        if (cache.size > 4096) cache.clear()
        cache[version] = res
        return res
    }

    private fun matchUnder(pattern: String, a: String, b: String): Boolean {
        val re = Regex(pattern)
        val m1 = re.find(a) ?: return false
        val m2 = re.find(b) ?: return false
        return m1.value == m2.value
    }

    /** Negative when v1 older, positive when newer, 0 equal, null when not comparable. */
    fun compareNumerically(v1: String, v2: String): Int? {
        val common = formatsFor(v1, false).intersect(formatsFor(v2, false))
        if (common.isEmpty()) return null
        val digit = Regex("[0-9]+")
        val best = common.maxWithOrNull(compareBy<String>({ digit.findAll(it).count() }, { it.length }))!!
        val bestRe = Regex(best)
        fun runs(v: String) = digit.findAll(bestRe.find(v)!!.value).map { it.value.toBigInteger() }.toList()
        val r1 = runs(v1); val r2 = runs(v2)
        for (i in r1.indices) {
            if (i >= r2.size) break
            if (r1[i] != r2[i]) return if (r1[i] > r2[i]) 1 else -1
        }
        return 0
    }

    data class Reconciled(val areEqual: Boolean, val version: String)

    fun reconcileVersionDifferences(template: String, comparison: String): Reconciled? {
        val t = formatsFor(template, true)
        var c = formatsFor(comparison, true)
        if (c.isEmpty()) c = formatsFor(comparison, false)
        val common = t.intersect(c)
        if (common.isEmpty()) return null
        for (p in common) if (matchUnder(p, comparison, template)) return Reconciled(true, comparison)
        return Reconciled(false, template)
    }

    // ---- normalization ----
    private val ignorable = setOf("strip", "debug", "release", "stable", "final", "standard", "build", "signed", "unsigned", "universal", "nogms")
    private val preQualifiers = listOf("alpha", "beta", "rc", "pre", "dev", "snapshot", "nightly", "ose")
    private val leadingV = Regex("^v(?=\\d)")
    private val tokenSep = Regex("[^\\p{L}\\p{N}]+")
    private val segments = Regex("\\p{L}+|\\p{N}+")
    private val majorOnlyPre = Regex("^(\\d+)(?:[._\\-\\s]?(${preQualifiers.joinToString("|")})\\w*)$")

    private data class Parts(val core: List<String>, val packaging: Set<String>, val metadata: List<String>)

    private fun analyze(version: String): Parts {
        var v = version.trim().lowercase().replace('_', '-').replaceFirst(leadingV, "")
        val plus = v.indexOf('+')
        val main = if (plus >= 0) v.substring(0, plus) else v
        val meta = if (plus >= 0) v.substring(plus + 1) else ""
        val core = mutableListOf<String>(); val pack = mutableSetOf<String>()
        main.split(tokenSep).filter { it.isNotEmpty() }.forEachIndexed { i, t ->
            if (t in ignorable) pack += t
            else if (i > 0 && isBuildHash(t)) Unit // commit hashes (g1a2b3c4, tcd47bbd27) are not part of the version
            else core += segments.findAll(t).map { it.value }
        }
        val md = mutableListOf<String>()
        meta.split(tokenSep).filter { it.isNotEmpty() && it !in ignorable }.forEach { md += segments.findAll(it).map { m -> m.value } }
        return Parts(core, pack, md)
    }

    private val buildHash = Regex("^[a-z]?[0-9a-f]{7,40}$")
    private fun isBuildHash(t: String) = buildHash.matches(t) && t.any { it.isDigit() } && t.drop(1).any { it in 'a'..'f' }

    /** Compares only the normalized numeric cores (hashes and packaging words dropped). */
    fun compareCores(a: String, b: String): Int? {
        val ca = analyze(a).core.takeWhile { it.all(Char::isDigit) }.map { it.toBigInteger() }
        val cb = analyze(b).core.takeWhile { it.all(Char::isDigit) }.map { it.toBigInteger() }
        if (ca.isEmpty() || cb.isEmpty()) return null
        for (i in 0 until maxOf(ca.size, cb.size)) {
            val x = ca.getOrNull(i) ?: java.math.BigInteger.ZERO; val y = cb.getOrNull(i) ?: java.math.BigInteger.ZERO
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    fun normalize(version: String): String = analyze(version).core.joinToString(".")

    fun cosmeticallyEqual(a: String, b: String): Boolean {
        val pa = analyze(a); val pb = analyze(b)
        if (pa.core.isEmpty() || pb.core.isEmpty() || pa.core != pb.core) return false
        if (pa.metadata.isNotEmpty() && pb.metadata.isNotEmpty() && pa.metadata != pb.metadata) return false
        return true
    }

    fun installedMatchesRemote(installed: String, remote: String): Boolean {
        val pi = analyze(installed); val pr = analyze(remote)
        if (pi.core.isEmpty() || pr.core.isEmpty()) return false
        if (pi.core != pr.core && pi.core != withoutChannelLabel(pr.core)) return false
        if (!pi.packaging.containsAll(pr.packaging)) return false
        if (pr.metadata.isNotEmpty() && pi.metadata != pr.metadata) return false
        return true
    }

    /** Drops a channel name before the version number: the APK of tag "beta-1.81" reports "1.81". */
    private fun withoutChannelLabel(core: List<String>): List<String> {
        val rest = core.dropWhile { it in preQualifiers }
        val number = if (rest.size < core.size && rest.size > 1 && rest[0] == "v") rest.drop(1) else rest
        return if (rest.size == core.size || number.firstOrNull()?.all(Char::isDigit) != true) core else number
    }

    fun isPreReleaseMajorMatch(tag: String, installed: String): Boolean {
        val t = tag.trim().lowercase().replace('_', '-').replaceFirst(leadingV, "")
        val m = majorOnlyPre.find(t) ?: return false
        val core = analyze(installed).core
        if (core.isEmpty()) return false
        return Regex("\\d+").find(core.joinToString("."))?.value == m.groupValues[1]
    }

    fun versionDetectionPossible(
        trackOnly: Boolean,
        releaseDateAsVersion: Boolean,
        versionDetectionDisallowed: Boolean,
        realInstalled: String?,
        tracked: String?,
        latest: String,
        naive: Boolean,
    ): Boolean {
        if (trackOnly || releaseDateAsVersion || versionDetectionDisallowed) return false
        if (realInstalled == null || tracked == null) return false
        val rolling = isPreReleaseMajorMatch(latest, realInstalled) || isPreReleaseMajorMatch(latest, tracked)
        if (rolling && !naive) return false
        return reconcileVersionDifferences(realInstalled, tracked) != null || compareCores(realInstalled, tracked) != null ||
            cosmeticallyEqual(realInstalled, tracked) || cosmeticallyEqual(realInstalled, latest) || naive
    }

    fun reconcileTrackedVersion(
        tracked: String?,
        realInstalled: String?,
        latest: String,
        standardDetection: Boolean,
        naive: Boolean,
    ): String? {
        if (tracked == null) return null
        var current: String = tracked
        var changed = false
        fun collapse(v: String) {
            if (current == latest) return
            if (installedMatchesRemote(v, latest)) { current = latest; changed = true }
        }
        collapse(current)
        if (realInstalled != null) collapse(realInstalled)
        if (realInstalled != null && current != realInstalled && standardDetection) {
            val corrected = reconcileVersionDifferences(realInstalled, current)
            val coreDiff = compareCores(realInstalled, current)
            if (coreDiff != null && coreDiff != 0) {
                current = realInstalled; changed = true
            } else if (corrected != null && !corrected.areEqual) {
                current = corrected.version; changed = true
            } else if (naive && !cosmeticallyEqual(realInstalled, current)) {
                current = realInstalled; changed = true
            }
        }
        collapse(current)
        return if (changed) current else null
    }

    /** Whether the latest version would be offered as an update if it was not skipped. */
    fun canSkip(app: App, hideDowngrades: Boolean) = !app.trackOnly && isUpdateable(app.copy(skippedVersion = null), hideDowngrades)

    fun isUpdateable(app: App, hideDowngrades: Boolean): Boolean {
        val installed = app.installedVersion ?: return false
        if (installed == app.latestVersion || app.isLatestSkipped) return false
        if (!app.isVersionPseudo && installedMatchesRemote(installed, app.latestVersion)) return false
        if (app.trackOnly && app.settings.bool("trackOnlyNoUpdateBadge")) return false
        if (!hideDowngrades || app.isVersionPseudo) return true
        val c = compareCores(installed, app.latestVersion)?.takeIf { it != 0 } ?: compareNumerically(installed, app.latestVersion)
        return c == null || c <= 0
    }
}
