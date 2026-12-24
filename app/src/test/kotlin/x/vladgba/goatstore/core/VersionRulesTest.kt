package x.vladgba.goatstore.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VersionRulesTest {
    private val git = VersionCapabilities(supportsReleaseTitle = true, supportsReleaseDate = true)
    private val html = VersionCapabilities(html = true, supportsReleaseDate = true, nativeCodeMatching = true)
    private fun app(installed: String?, latest: String, settings: Map<String, Any?> = emptyMap(), skipped: String? = null) =
        App("a.b", "https://e.com", "a", "n", installed, latest, additionalSettings = settings, skippedVersion = skipped)

    @Test fun legacySwitchesChooseTheVersionSource() {
        assertEquals(VersionSource.SOURCE, VersionPlan.sourceOf(git, emptyMap()))
        assertEquals(VersionSource.RELEASE_TITLE, VersionPlan.sourceOf(git, mapOf("releaseTitleAsVersion" to true)))
        assertEquals(VersionSource.RELEASE_DATE, VersionPlan.sourceOf(git, mapOf("releaseDateAsVersion" to true)))
        assertEquals(VersionSource.APK, VersionPlan.sourceOf(html, emptyMap()))
        assertEquals(VersionSource.REGEX, VersionPlan.sourceOf(html, mapOf("versionExtractionRegEx" to "1")))
        assertEquals(VersionSource.PSEUDO, VersionPlan.sourceOf(html, mapOf("extractVersionFromApk" to false)))
        // An unknown choice for this source is ignored.
        assertEquals(VersionSource.SOURCE, VersionPlan.sourceOf(git, mapOf("versionSource" to "apk")))
    }

    @Test fun normalizeKeepsLegacyChoicesAndDropsFormState() {
        val off = VersionPlan.normalize(mapOf("versionDetection" to false, "releaseTitleAsVersion" to true), git)
        assertEquals("off", off["installedVersionMatch"])
        assertEquals("releaseTitle", off["versionSource"])
        assertEquals(off, VersionPlan.normalize(off, git))
        assertEquals(off, VersionPlan.normalize(VersionPlan.seedForm(off, git), git))
        val code = VersionPlan.normalize(mapOf(VersionKeys.UI_MATCH_CHOICE to "code"), html)
        assertEquals("code", code["installedVersionMatch"])
        assertEquals(true, code["useVersionCodeAsOSVersion"])
        assertTrue(VersionKeys.uiOnly.none { it in code })
        assertEquals("off", VersionPlan.normalize(emptyMap(), git.copy(matchingDisallowed = true))["installedVersionMatch"])
    }

    @Test fun noticesAreShownOnlyWhileRelevant() {
        val s = VersionPlan.withNotice(emptyMap(), VersionKeys.EXTRACT_FROM_APK, "noVersion")
        assertEquals(setOf(VersionKeys.EXTRACT_FROM_APK), VersionPlan.activeNotices(app("1", "1", s)).keys)
        // The stored form survives a JSON round trip.
        assertEquals(VersionPlan.notices(s), VersionPlan.notices(App.fromJson(app("1", "1", s).toJson()).additionalSettings))
        assertTrue(VersionPlan.activeNotices(app("1", "1", s + ("versionSource" to "pseudo"))).isEmpty())
        assertFalse(VersionKeys.NOTICES in VersionPlan.normalizeEdited(s + ("versionSource" to "pseudo"), html))
    }

    @Test fun skippedVersionIsNotAnUpdate() {
        assertTrue(VersionService.isUpdateable(app("1.0", "1.1"), true))
        assertFalse(VersionService.isUpdateable(app("1.0", "1.1", skipped = "1.1"), true))
        assertTrue(VersionService.canSkip(app("1.0", "1.1", skipped = "1.1"), true))
        assertTrue(VersionService.isUpdateable(app("1.0", "1.2", skipped = "1.1"), true))
        assertEquals("1.1", App.fromJson(app("1.0", "1.1", skipped = "1.1").toJson()).skippedVersion)
    }

    @Test fun channelLabelBeforeTheVersionIsIgnored() {
        assertTrue(VersionService.installedMatchesRemote("1.81", "beta-1.81"))
        assertTrue(VersionService.installedMatchesRemote("1.81", "beta-v1.81"))
        assertFalse(VersionService.installedMatchesRemote("1.81", "1.81-beta"))
        assertFalse(VersionService.installedMatchesRemote("1.80", "beta-1.81"))
        // Tailscale: only the commit hash differs.
        assertTrue(VersionService.installedMatchesRemote("1.106.3-tcd47bbd27-g546ee14c9", "1.106.3"))
    }

    @Test fun universalInTheAppNameIsNotAnArchitecture() {
        val abis = listOf("arm64-v8a", "armeabi-v7a")
        fun names(vararg n: String) = ApkFilter.filterByArch(n.map { it to it }, abis).map { it.first }
        assertEquals(listOf("UniversalApp-arm64-v8a.apk"), names("UniversalApp-arm64-v8a.apk", "UniversalApp-x86.apk", "UniversalApp-armeabi-v7a.apk"))
        assertEquals(listOf("app-universal.apk", "app-arm64-v8a.apk"), names("app-arm64-v8a.apk", "app-universal.apk", "app-x86.apk"))
    }

    @Test fun universalBuildsRankAfterThePrimaryAbi() {
        val abis = listOf("arm64-v8a", "armeabi-v7a")
        fun best(vararg n: List<String>) = ApkFilter.bestForDevice(n.toList(), abis) { it }
        assertEquals(listOf(listOf("arm64-v8a")), best(emptyList(), listOf("arm64-v8a"), listOf("armeabi-v7a")))
        assertEquals(listOf(emptyList<String>()), best(emptyList(), listOf("armeabi-v7a")))
        assertEquals(listOf(listOf("armeabi-v7a")), best(listOf("armeabi-v7a"), listOf("x86")))
    }

    @Test fun batchSharesRequestsButNotFailures() = runBlocking {
        val calls = AtomicInteger()
        val key = UpdateRequestCache.Key("u", "", true, false)
        val fetch = { Thread.sleep(50); HttpResponse(200, "${calls.incrementAndGet()}", emptyMap(), "u") }
        withContext(UpdateRequestCache.batch()) { List(4) { async(Dispatchers.IO) { UpdateRequestCache.get(key, fetch).body } }.awaitAll() }
            .let { assertEquals(listOf("1", "1", "1", "1"), it) }
        assertEquals("2", UpdateRequestCache.get(key, fetch).body)
        withContext(UpdateRequestCache.batch()) {
            assertThrows(NoApkError::class.java) { UpdateRequestCache.get(key) { throw NoApkError() } }
            assertEquals("3", UpdateRequestCache.get(key, fetch).body)
        }
    }

    @Test fun hiddenFormItemsAreNotValidated() {
        val item = FormText("a", "A").apply { visibleWhen = { it["on"] == true }; requiredWhen = { true } }
        assertEquals(null, validateForm(listOf(item), emptyMap()))
        assertTrue(validateForm(listOf(item), mapOf("on" to true)) != null)
    }
}
