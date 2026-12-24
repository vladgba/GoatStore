package x.vladgba.goatstore.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant

/** Port of services/pinned_certificates.dart. */
data class PinnedCertificate(
    val assetPath: String? = null,
    val pem: String? = null,
    val displayName: String,
    val subject: String,
    val issuer: String,
    val notBefore: Long,
    val notAfter: Long,
    val sha256: String,
) {
    val isBuiltIn get() = assetPath != null

    fun loadPem(ctx: Context): String = pem ?: ctx.assets.open(assetPath!!).bufferedReader().use { it.readText() }

    val exportFileName: String get() {
        val base = if (assetPath != null) assetPath.substringAfterLast('/').substringBeforeLast('.')
        else {
            val safe = displayName.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-')
            "${safe.ifEmpty { "certificate" }}-${sha256.replace(":", "").take(12).lowercase()}"
        }
        return "$base.pem"
    }

    fun toJson() = JSONObject().put("pem", pem).put("displayName", displayName).put("subject", subject).put("issuer", issuer)
        .put("notBefore", Instant.ofEpochMilli(notBefore).toString()).put("notAfter", Instant.ofEpochMilli(notAfter).toString())

    companion object {
        fun fromUserJson(o: JSONObject): PinnedCertificate {
            val pem = o.getString("pem")
            return PinnedCertificate(
                pem = pem, displayName = o.optString("displayName", "Certificate").ifEmpty { "Certificate" },
                subject = o.optString("subject"), issuer = o.optString("issuer"),
                notBefore = Instant.parse(o.getString("notBefore")).toEpochMilli(),
                notAfter = Instant.parse(o.getString("notAfter")).toEpochMilli(),
                sha256 = fingerprintFromPem(pem),
            )
        }

        /** Builds a user certificate entry from an X.509 certificate. */
        fun fromX509(c: X509Certificate): PinnedCertificate = PinnedCertificate(
            pem = derToPem(c.encoded), displayName = c.subjectX500Principal.name.let { Regex("CN=([^,]+)").find(it)?.groupValues?.get(1) ?: it },
            subject = c.subjectX500Principal.name, issuer = c.issuerX500Principal.name,
            notBefore = c.notBefore.time, notAfter = c.notAfter.time, sha256 = certificateFingerprint(c.encoded),
        )
    }
}

data class PinHostRule(val host: String, val includeSubdomains: Boolean = false) {
    fun matches(requestHost: String): Boolean {
        val n = requestHost.lowercase()
        return n == host || (includeSubdomains && n.endsWith(".$host"))
    }
    val specificity get() = host.length
    val display get() = if (includeSubdomains) "*.$host" else host
    fun toJson() = JSONObject().put("host", host).put("includeSubdomains", includeSubdomains)
}

data class UserPinSet(val id: String, val label: String, val hosts: List<PinHostRule>, val certificates: List<PinnedCertificate>) {
    val displayLabel get() = label.trim().ifEmpty { hosts.firstOrNull()?.display ?: id }
    fun toJson() = JSONObject().put("id", id).put("label", label)
        .put("hosts", JSONArray(hosts.map { it.toJson() })).put("certificates", JSONArray(certificates.map { it.toJson() }))

    companion object {
        fun newId() = "user-" + java.lang.Long.toString(System.currentTimeMillis() * 1000, 36)
        fun fromJson(o: JSONObject) = UserPinSet(
            o.getString("id"), o.optString("label"),
            List(o.optJSONArray("hosts")?.length() ?: 0) { i -> o.getJSONArray("hosts").getJSONObject(i).let { PinHostRule(it.getString("host").lowercase(), it.optBoolean("includeSubdomains")) } },
            List(o.optJSONArray("certificates")?.length() ?: 0) { i -> PinnedCertificate.fromUserJson(o.getJSONArray("certificates").getJSONObject(i)) },
        )
    }
}

data class BuiltInPinnedHost(val host: String, val certificates: List<PinnedCertificate>, val includeSubdomains: Boolean = true)

data class ResolvedPinSet(val id: String, val revision: Int, val certificates: List<PinnedCertificate>, val builtIn: Boolean)

fun certificateFingerprint(der: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }

private fun pemBody(pem: String) = pem.replace(Regex("-----[^-]+-----"), "").replace(Regex("\\s"), "")
fun fingerprintFromPem(pem: String): String = certificateFingerprint(java.util.Base64.getDecoder().decode(pemBody(pem)))

fun derToPem(der: ByteArray): String =
    "-----BEGIN CERTIFICATE-----\n" + java.util.Base64.getEncoder().encodeToString(der).chunked(64).joinToString("\n") + "\n-----END CERTIFICATE-----\n"

fun pemBlocksToDers(text: String): List<ByteArray> =
    Regex("-----BEGIN CERTIFICATE-----([\\s\\S]*?)-----END CERTIFICATE-----").findAll(text)
        .map { java.util.Base64.getMimeDecoder().decode(it.groupValues[1].replace(Regex("\\s"), "")) }.toList()

fun parseX509(der: ByteArray): X509Certificate =
    CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

fun normalizePinHost(input: String): String? {
    var v = input.trim()
    if (v.isEmpty() || Regex("\\s").containsMatchIn(v)) return null
    if ("://" in v) v = runCatching { java.net.URI(v).host }.getOrNull() ?: return null
    v = v.lowercase().removePrefix("*.").trimEnd('.')
    if (v.isEmpty()) return null
    return runCatching { java.net.URI("https://$v").host }.getOrNull()?.takeIf { it.isNotEmpty() }
}

private fun builtIn(file: String, name: String, subject: String, from: String, to: String, sha: String) = PinnedCertificate(
    assetPath = "ca-certs/$file", displayName = name, subject = subject, issuer = subject,
    notBefore = Instant.parse(from).toEpochMilli(), notAfter = Instant.parse(to).toEpochMilli(), sha256 = sha,
)

private val sectigoR46 = builtIn("sectigo-pub-serv-auth-r46.crt", "Sectigo Public Server Authentication Root R46", "C=GB, O=Sectigo Limited, CN=Sectigo Public Server Authentication Root R46", "2021-03-22T00:00:00Z", "2046-03-21T23:59:59Z", "7B:B6:47:A6:2A:EE:AC:88:BF:25:7A:A5:22:D0:1F:FE:A3:95:E0:AB:45:C7:3F:93:F6:56:54:EC:38:F2:5A:06")
private val sectigoE46 = builtIn("sectigo-pub-serv-auth-e46.crt", "Sectigo Public Server Authentication Root E46", "C=GB, O=Sectigo Limited, CN=Sectigo Public Server Authentication Root E46", "2021-03-22T00:00:00Z", "2046-03-21T23:59:59Z", "C9:0F:26:F0:FB:1B:40:18:B2:22:27:51:9B:5C:A2:B5:3E:2C:A5:B3:BE:5C:F1:8E:FE:1B:EF:47:38:0C:53:83")
private val isrgX1 = builtIn("isrg-root-x1.crt", "ISRG Root X1", "C=US, O=Internet Security Research Group, CN=ISRG Root X1", "2015-06-04T11:04:38Z", "2035-06-04T11:04:38Z", "96:BC:EC:06:26:49:76:F3:74:60:77:9A:CF:28:C5:A7:CF:E8:A3:C0:AA:E1:1A:8F:FC:EE:05:C0:BD:DF:08:C6")
private val isrgX2 = builtIn("isrg-root-x2.crt", "ISRG Root X2", "C=US, O=Internet Security Research Group, CN=ISRG Root X2", "2020-09-04T00:00:00Z", "2040-09-17T16:00:00Z", "69:72:9B:8E:15:A8:6E:FC:17:7A:57:AF:B7:17:1D:FC:64:AD:D2:8C:2F:CA:8C:F1:50:7E:34:45:3C:CB:14:70")
private val isrgYe = builtIn("isrg-root-ye.crt", "ISRG Root YE", "C=US, O=ISRG, CN=Root YE", "2025-09-03T00:00:00Z", "2045-09-02T23:59:59Z", "E1:4F:FC:AD:5B:00:25:73:10:06:CA:A4:3A:12:1A:22:D8:E9:70:0F:4F:B9:CF:85:2F:02:A7:08:AA:5D:56:66")
private val isrgYr = builtIn("isrg-root-yr.crt", "ISRG Root YR", "C=US, O=ISRG, CN=Root YR", "2025-09-03T00:00:00Z", "2045-09-02T23:59:59Z", "E5:7B:7E:6F:15:0C:41:91:02:E8:D5:C0:55:72:9F:F9:67:B9:D1:A8:29:BF:00:CE:C8:9C:A6:04:EB:F4:A8:6F")
private val haricaRsa = builtIn("harica-tls-root-2021-rsa.crt", "HARICA TLS RSA Root CA 2021", "C=GR, O=Hellenic Academic and Research Institutions CA, CN=HARICA TLS RSA Root CA 2021", "2021-02-19T10:55:38Z", "2045-02-13T10:55:37Z", "D9:5D:0E:8E:DA:79:52:5B:F9:BE:B1:1B:14:D2:10:0D:32:94:98:5F:0C:62:D9:FA:BD:9C:D9:99:EC:CB:7B:1D")
private val haricaEcc = builtIn("harica-tls-root-2021-ecc.crt", "HARICA TLS ECC Root CA 2021", "C=GR, O=Hellenic Academic and Research Institutions CA, CN=HARICA TLS ECC Root CA 2021", "2021-02-19T11:01:10Z", "2045-02-13T11:01:09Z", "3F:99:CC:47:4A:CF:CE:4D:FE:D5:87:94:66:5E:47:8D:15:47:73:9F:2E:78:0F:1B:B4:CA:9B:13:30:97:D4:01")
private val mintsifry = builtIn("russian-mintsifry-root.crt", "Russian Trusted Root CA (Mintsifry)", "C=RU, O=The Ministry of Digital Development and Communications, CN=Russian Trusted Root CA", "2022-03-01T21:04:15Z", "2032-02-27T21:04:15Z", "D2:6D:2D:02:31:B7:C3:9F:92:CC:73:85:12:BA:54:10:35:19:E4:40:5D:68:B5:BD:70:3E:97:88:CA:8E:CF:31")

val builtInPinnedHosts: List<BuiltInPinnedHost> = listOf(
    BuiltInPinnedHost("github.com", listOf(sectigoR46, sectigoE46, isrgX1, isrgX2, isrgYe, isrgYr)),
    BuiltInPinnedHost("codeberg.org", listOf(isrgX1, isrgX2, isrgYe, isrgYr)),
    BuiltInPinnedHost("gitlab.com", listOf(sectigoR46, sectigoE46)),
    BuiltInPinnedHost("rustore.ru", listOf(haricaRsa, haricaEcc, mintsifry)),
)

/** Port of services/pin_store.dart. Stored as JSON in the app files dir. */
object PinStore {
    private const val FILE = "pinned_certificates.json"
    private const val SCHEMA = 1
    private var file: File? = null
    private var appCtx: Context? = null
    @Volatile var revision = 0; private set
    @Volatile var userSets: List<UserPinSet> = emptyList(); private set
    private var disabledHosts = setOf<String>()
    private var disabledCerts = mapOf<String, Set<String>>()
    @Volatile var loadError: String? = null; private set

    @Synchronized fun init(ctx: Context) {
        if (file != null) return
        appCtx = ctx.applicationContext
        val f = File(ctx.filesDir, FILE).also { file = it }
        if (!f.exists()) return
        try {
            val o = JSONObject(f.readText())
            require(o.optInt("version") == SCHEMA) { "Unsupported pin store version ${o.opt("version")}" }
            val sets = mutableListOf<UserPinSet>()
            o.optJSONArray("userSets")?.let { a -> for (i in 0 until a.length()) runCatching { UserPinSet.fromJson(a.getJSONObject(i)) }.getOrNull()?.takeIf { it.hosts.isNotEmpty() && it.certificates.isNotEmpty() }?.let(sets::add) }
            userSets = sets
            disabledHosts = o.optJSONArray("disabledBuiltInHosts")?.let { a -> List(a.length()) { a.getString(it) }.toSet() } ?: emptySet()
            disabledCerts = o.optJSONObject("disabledBuiltInCerts")?.let { d -> d.keys().asSequence().associateWith { k -> d.getJSONArray(k).let { a -> List(a.length()) { a.getString(it) }.toSet() } }.filterValues { it.isNotEmpty() } } ?: emptyMap()
        } catch (t: Throwable) {
            loadError = t.message ?: t.toString()
            runCatching { f.renameTo(File(f.path + ".corrupt-" + System.currentTimeMillis())) }
        }
    }

    private fun save() {
        val f = file ?: return
        val o = JSONObject().put("version", SCHEMA).put("userSets", JSONArray(userSets.map { it.toJson() }))
            .put("disabledBuiltInHosts", JSONArray(disabledHosts.sorted()))
            .put("disabledBuiltInCerts", JSONObject().also { d -> disabledCerts.forEach { (k, v) -> if (v.isNotEmpty()) d.put(k, JSONArray(v.sorted())) } })
        val tmp = File(f.path + ".tmp"); tmp.writeText(o.toString()); tmp.renameTo(f)
        revision++
        Http.clearPinnedCache()
    }

    fun pemOf(c: PinnedCertificate): String = c.loadPem(appCtx ?: error("PinStore not initialised"))

    fun builtInHostEnabled(host: String) = host !in disabledHosts
    fun builtInCertEnabled(host: String, c: PinnedCertificate) = disabledCerts[host]?.contains(c.sha256) != true
    fun enabledBuiltInCertificates(h: BuiltInPinnedHost) = h.certificates.filter { builtInCertEnabled(h.host, it) }
    val hasBuiltInOverrides get() = disabledHosts.isNotEmpty() || disabledCerts.values.any { it.isNotEmpty() }

    @Synchronized fun addUserSet(set: UserPinSet) {
        validateUserSet(set)
        require(userSets.none { it.id == set.id }) { "A pin set with this ID already exists" }
        userSets = userSets + set; save()
    }
    @Synchronized fun updateUserSet(set: UserPinSet) {
        validateUserSet(set, set.id)
        val i = userSets.indexOfFirst { it.id == set.id }
        require(i >= 0) { "Pin set not found" }
        userSets = userSets.toMutableList().also { it[i] = set }; save()
    }
    @Synchronized fun deleteUserSet(id: String) { userSets = userSets.filter { it.id != id }; save() }
    @Synchronized fun setBuiltInHostEnabled(host: String, enabled: Boolean) { disabledHosts = if (enabled) disabledHosts - host else disabledHosts + host; save() }
    @Synchronized fun setBuiltInCertEnabled(host: String, sha: String, enabled: Boolean) {
        val cur = disabledCerts[host] ?: emptySet()
        val next = if (enabled) cur - sha else cur + sha
        disabledCerts = if (next.isEmpty()) disabledCerts - host else disabledCerts + (host to next); save()
    }
    @Synchronized fun restoreBuiltInHost(host: String) { disabledHosts = disabledHosts - host; disabledCerts = disabledCerts - host; save() }
    @Synchronized fun restoreAllBuiltIn() { disabledHosts = emptySet(); disabledCerts = emptyMap(); save() }

    private fun hostMatches(rule: String, sub: Boolean, req: String) = req == rule || (sub && req.endsWith(".$rule"))

    fun resolve(host: String): ResolvedPinSet? {
        val h = host.lowercase()
        var bestId: String? = null; var bestScore = -1; var bestBuiltIn = false; var bestCerts: List<PinnedCertificate> = emptyList()
        for (set in userSets) {
            if (set.certificates.isEmpty()) continue
            for (r in set.hosts) if (r.matches(h) && r.specificity > bestScore) { bestId = set.id; bestScore = r.specificity; bestBuiltIn = false; bestCerts = set.certificates }
        }
        for (b in builtInPinnedHosts) {
            if (!hostMatches(b.host, b.includeSubdomains, h) || !builtInHostEnabled(b.host)) continue
            val certs = enabledBuiltInCertificates(b)
            if (certs.isEmpty()) continue
            if (b.host.length > bestScore || (b.host.length == bestScore && bestBuiltIn)) { bestId = "builtin:${b.host}"; bestScore = b.host.length; bestBuiltIn = true; bestCerts = certs }
        }
        return bestId?.let { ResolvedPinSet(it, revision, bestCerts, bestBuiltIn) }
    }

    fun overlappingUserSets(host: String, ignoreId: String? = null) = userSets.filter { it.id != ignoreId && it.hosts.any { r -> r.matches(host) } }

    fun validateUserSet(set: UserPinSet, ignoreId: String? = null) {
        require(set.hosts.isNotEmpty()) { "Add at least one host" }
        require(set.certificates.isNotEmpty()) { "Add at least one certificate" }
        val seen = mutableSetOf<String>()
        for (r in set.hosts) {
            require(r.host.isNotBlank()) { "Invalid host" }
            require(seen.add("${r.host}|${r.includeSubdomains}")) { "Duplicate host: ${r.host}" }
        }
        for (other in userSets) {
            if (other.id == ignoreId) continue
            for (a in set.hosts) for (b in other.hosts) {
                if ((a.matches(b.host) || b.matches(a.host)) && a.specificity == b.specificity) throw IllegalArgumentException(Loc.t("Host %1\$s overlaps another pin set", a.host))
            }
        }
    }
}
