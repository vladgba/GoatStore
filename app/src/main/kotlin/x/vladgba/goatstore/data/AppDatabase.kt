package x.vladgba.goatstore.data

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.model.FDroidRepo
import x.vladgba.goatstore.model.StoreAppItem
import java.io.File

class AppDatabase(private val context: Context) {
    private val prefs = context.getSharedPreferences("goatstore_prefs", Context.MODE_PRIVATE)
    private val storeCacheFile = File(context.filesDir, "store_cache.json")

    fun getRepos(): List<FDroidRepo> {
        val presets = listOf(
            FDroidRepo("izzy", "IzzyOnDroid", "https://apt.izzysoft.de/fdroid/repo", true),
            FDroidRepo("fdroid", "F-Droid", "https://f-droid.org/repo", true),
            FDroidRepo("guardian", "Guardian Project", "https://guardianproject.info/fdroid/repo", false),
            FDroidRepo("microg", "microG", "https://microg.org/fdroid/repo", false),
            FDroidRepo("newpipe", "NewPipe", "https://archive.newpipe.net/fdroid/repo", false),
            FDroidRepo("molly", "Molly", "https://molly.im/fdroid/repo", false),
            FDroidRepo("cromite", "Cromite", "https://www.cromite.org/fdroid/repo", false),
        )
        val json = prefs.getString("fdroid_repos", null)
        if (json == null) {
            saveRepos(presets)
            return presets
        }
        val existing = runCatching {
            val arr = JSONArray(json)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        FDroidRepo(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            baseUrl = o.optString("baseUrl"),
                            enabled = o.optBoolean("enabled", true),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
        val existingIds = existing.map { it.id }.toSet()
        val missing = presets.filter { it.id !in existingIds }
        if (missing.isNotEmpty()) {
            val merged = existing + missing
            saveRepos(merged)
            return merged
        }
        return existing
    }

    fun saveRepos(repos: List<FDroidRepo>) {
        val arr = JSONArray()
        for (r in repos) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("baseUrl", r.baseUrl)
                    put("enabled", r.enabled)
                },
            )
        }
        prefs.edit().putString("fdroid_repos", arr.toString()).apply()
    }

    fun getCachedStoreApps(): List<StoreAppItem> {
        if (!storeCacheFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(storeCacheFile.readText())
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val catsArr = o.optJSONArray("categories")
                    val cats = if (catsArr != null) {
                        List(catsArr.length()) { idx -> catsArr.optString(idx) }.filter { it.isNotEmpty() }
                    } else {
                        emptyList()
                    }
                    add(
                        StoreAppItem(
                            packageName = o.optString("packageName"),
                            name = o.optString("name"),
                            summary = o.optString("summary", ""),
                            description = o.optString("description", ""),
                            categories = cats,
                            iconUrl = o.optString("iconUrl", ""),
                            latestVersion = o.optString("latestVersion", ""),
                            versionCode = o.optLong("versionCode", 0L),
                            apkUrl = o.optString("apkUrl", ""),
                            apkSizeBytes = o.optLong("apkSizeBytes", -1L),
                            repoName = o.optString("repoName", ""),
                            sourceUrl = o.optString("sourceUrl", ""),
                            added = o.optLong("added", 0L),
                            lastUpdated = o.optLong("lastUpdated", 0L),
                            offerType = o.optInt("offerType", 1),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveCachedStoreApps(items: List<StoreAppItem>) {
        runCatching {
            val arr = JSONArray()
            for (item in items) {
                arr.put(
                    JSONObject().apply {
                        put("packageName", item.packageName)
                        put("name", item.name)
                        put("summary", item.summary)
                        put("description", item.description)
                        put("categories", JSONArray(item.categories))
                        put("iconUrl", item.iconUrl)
                        put("latestVersion", item.latestVersion)
                        put("versionCode", item.versionCode)
                        put("apkUrl", item.apkUrl)
                        put("apkSizeBytes", item.apkSizeBytes)
                        put("repoName", item.repoName)
                        put("sourceUrl", item.sourceUrl)
                        put("offerType", item.offerType)
                        put("added", item.added)
                        put("lastUpdated", item.lastUpdated)
                    },
                )
            }
            storeCacheFile.writeText(arr.toString())
        }
    }

    fun getInstalledVersion(packageName: String): String? {
        if (packageName.isBlank()) return null
        return try {
            val info = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            info.versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
