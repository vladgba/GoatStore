package x.vladgba.goatstore.core.sources

import org.json.JSONObject

/**
 * Port of ObtainX's gradle_app_id.dart: shared Android application id extraction
 * from Gradle build files (Groovy and Kotlin DSL, flavours, variables, elvis).
 *
 * Hook: in a forge source call [GradleAppId.infer] with a callback that returns the
 * text of a repo file (or null) instead of scraping build.gradle by hand. For
 * GitHub/Forgejo pass `listRepoFilePaths = { GradleAppId.repoFilePathsFromTreeApiBody(json) }`.
 */
object GradleAppId {
    val candidatePaths = listOf(
        "app/build.gradle.kts", "app/build.gradle",
        "android/app/build.gradle.kts", "android/app/build.gradle",
        "src/app/build.gradle.kts", "src/app/build.gradle",
    )

    private val nonApplicationModulePlugin =
        Regex("""(?<![A-Za-z0-9_])android\.(?:library|test|dynamic[-.]feature)(?![A-Za-z0-9_])""")
    private val packageIdPattern = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")

    private fun declarationPattern(keyword: String) = Regex(
        "(?<![A-Za-z0-9_])" + keyword + "(?![A-Za-z0-9_])\\s*=?\\s*" +
            "(?:\"([^\"]*)\"|'([^']*)'|([A-Za-z_][A-Za-z0-9_]*))",
    )

    private fun variablePattern(name: String) = Regex(
        "(?<![A-Za-z0-9_])(?:def|val|var)\\s+" + Regex.escape(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')",
    )

    private fun isComment(line: String) = line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")

    private fun declaredVariableValue(name: String, lines: List<String>): String? {
        val re = variablePattern(name)
        for (line in lines) {
            if (isComment(line)) continue
            val m = re.find(line)
            if (m != null) return m.groupValues[1].ifEmpty { m.groupValues[2] }
        }
        return null
    }

    private val interpolationRef = Regex("""^\$\{?([A-Za-z_][A-Za-z0-9_]*)\}?$""")

    private fun resolveInterpolation(raw: String, lines: List<String>): String? {
        if (!raw.contains('$')) return raw
        val ref = interpolationRef.find(raw) ?: return null
        return declaredVariableValue(ref.groupValues[1], lines)
    }

    private val elvisFallback = Regex("""\?:\s*(?:"([^"]*)"|'([^']*)')\s*(?://.*)?$""")

    private fun valueOnLine(keyword: String, line: String, lines: List<String>): String? {
        val m = declarationPattern(keyword).find(line) ?: return null
        val quoted = m.groups[1]?.value ?: m.groups[2]?.value
        val variable = m.groups[3]?.value
        if (quoted != null) return if (quoted.isEmpty()) null else resolveInterpolation(quoted, lines)
        if (variable == null) return null
        declaredVariableValue(variable, lines)?.let { return it }
        val fb = elvisFallback.find(line.substring(m.range.last + 1))
        val fv = fb?.groups?.get(1)?.value ?: fb?.groups?.get(2)?.value
        return if (fv.isNullOrEmpty()) null else resolveInterpolation(fv, lines)
    }

    private fun collectDeclaredValues(keyword: String, lines: List<String>): Set<String> {
        val found = linkedSetOf<String>()
        for (line in lines) {
            if (isComment(line)) continue
            val v = valueOnLine(keyword, line, lines)
            if (v != null && packageIdPattern.containsMatchIn(v)) found += v
        }
        return found
    }

    private val stringLiteralOrComment = Regex("\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'|//.*$")
    private val productFlavorsHeader = Regex("""(?<![A-Za-z0-9_])productFlavors(?![A-Za-z0-9_])[^{]*\{""")
    private val flavorHeader = Regex(
        "^(?:create|register|maybeCreate|getByName)\\s*\\(\\s*[\"'](\\w+)[\"']\\s*\\)\\s*\\{|^(\\w+)\\s*\\{",
    )

    private class Flavor(val name: String) {
        var dimension: String? = null
        var applicationId: String? = null
        var applicationIdSuffix: String? = null
    }

    private fun parseProductFlavors(lines: List<String>): List<Flavor> {
        val flavors = mutableListOf<Flavor>()
        var depth = 0
        var flavorsBodyDepth: Int? = null
        var currentBodyDepth: Int? = null
        var current: Flavor? = null
        for (line in lines) {
            if (isComment(line)) continue
            if (current == null && flavorsBodyDepth != null && depth == flavorsBodyDepth) {
                val h = flavorHeader.find(line)
                if (h != null) {
                    current = Flavor(h.groups[1]?.value ?: h.groups[2]!!.value)
                    currentBodyDepth = depth + 1
                }
            } else if (current == null && productFlavorsHeader.containsMatchIn(line)) {
                flavorsBodyDepth = depth + 1
            }
            current?.let {
                if (it.dimension == null) it.dimension = valueOnLine("dimension", line, lines)
                if (it.applicationId == null) it.applicationId = valueOnLine("applicationId", line, lines)
                if (it.applicationIdSuffix == null) it.applicationIdSuffix = valueOnLine("applicationIdSuffix", line, lines)
            }
            val structure = line.replace(stringLiteralOrComment, "")
            depth += structure.count { it == '{' } - structure.count { it == '}' }
            if (current != null && depth < currentBodyDepth!!) {
                flavors += current; current = null; currentBodyDepth = null
            }
            if (flavorsBodyDepth != null && depth < flavorsBodyDepth) flavorsBodyDepth = null
        }
        current?.let { flavors += it }
        return flavors
    }

    private fun preferredFlavor(flavors: List<Flavor>, names: Set<String>): Flavor? {
        val dims = flavors.filter { it.applicationId != null || it.applicationIdSuffix != null }.map { it.dimension }.toSet()
        if (dims.size > 1) return null
        val matches = flavors.filter { it.name.lowercase() in names }
        return if (matches.size == 1) matches[0] else null
    }

    fun appIdFromGradleFileContents(contents: String, preferredFlavorNames: Set<String> = emptySet()): String? {
        val lines = contents.split('\n').map { it.trim() }
        val preferred = if (preferredFlavorNames.isEmpty()) null else preferredFlavor(parseProductFlavors(lines), preferredFlavorNames)
        val flavorAppId = preferred?.applicationId
        if (flavorAppId != null && packageIdPattern.containsMatchIn(flavorAppId)) return flavorAppId
        val default = defaultVariantAppId(lines)
        val suffix = preferred?.applicationIdSuffix
        if (default == null || suffix == null) return default
        val suffixed = default + suffix
        return if (packageIdPattern.containsMatchIn(suffixed)) suffixed else default
    }

    private fun defaultVariantAppId(lines: List<String>): String? {
        val ids = collectDeclaredValues("applicationId", lines)
        val namespaces = collectDeclaredValues("namespace", lines)
        if (ids.size == 1) return ids.first()
        if (ids.size > 1) {
            return if (namespaces.size == 1 && ids.contains(namespaces.first())) namespaces.first() else null
        }
        if (namespaces.size != 1) return null
        for (line in lines) {
            if (isComment(line) || line.contains("apply false")) continue
            if (nonApplicationModulePlugin.containsMatchIn(line)) return null
        }
        return namespaces.first()
    }

    fun gradleBuildFilePathsByLikelihood(paths: Iterable<String>): List<String> {
        val files = paths.filter { p ->
            val seg = p.split('/')
            (seg.last() == "build.gradle" || seg.last() == "build.gradle.kts") &&
                seg.dropLast(1).none { it == "build" || it == "buildSrc" }
        }
        fun isApp(p: String): Boolean { val s = p.split('/'); return s.size > 1 && s[s.size - 2].lowercase().contains("app") }
        return files.sortedWith(Comparator { l, r ->
            val la = isApp(l); val ra = isApp(r)
            if (la != ra) return@Comparator if (la) -1 else 1
            val ld = l.split('/').size; val rd = r.split('/').size
            if (ld != rd) ld - rd else l.compareTo(r)
        })
    }

    /** Paths of blobs from a GitHub-style git/trees?recursive payload. */
    fun repoFilePathsFromTreeApiBody(body: String): List<String>? = runCatching {
        val tree = JSONObject(body).optJSONArray("tree") ?: return null
        buildList {
            for (i in 0 until tree.length()) {
                val e = tree.optJSONObject(i) ?: continue
                if (e.optString("type") == "blob") e.optString("path").takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
    }.getOrNull()

    /** Decodes the base64 `content` of a GitHub/Forgejo repo contents API response. */
    fun decodeRepoContentsApiBody(body: String): String? = runCatching {
        val content = JSONObject(body).optString("content")
        if (content.isEmpty()) null
        else String(android.util.Base64.decode(content.replace("\n", ""), android.util.Base64.DEFAULT), Charsets.UTF_8)
    }.getOrNull()

    fun infer(
        candidatePaths: List<String> = GradleAppId.candidatePaths,
        preferredFlavorNames: Set<String> = emptySet(),
        maxDiscoveredFilesToRead: Int = 5,
        listRepoFilePaths: (() -> List<String>?)? = null,
        fetchFileContents: (String) -> String?,
    ): String? {
        fun firstAmong(paths: Iterable<String>): String? {
            for (p in paths) {
                val c = runCatching { fetchFileContents(p) }.getOrNull()
                if (c.isNullOrEmpty()) continue
                appIdFromGradleFileContents(c, preferredFlavorNames)?.let { return it }
            }
            return null
        }
        val conventional = firstAmong(candidatePaths)
        if (conventional != null || listRepoFilePaths == null) return conventional
        val all = runCatching { listRepoFilePaths() }.getOrNull() ?: return null
        return firstAmong(gradleBuildFilePathsByLikelihood(all).filter { it !in candidatePaths }.take(maxDiscoveredFilesToRead))
    }
}
