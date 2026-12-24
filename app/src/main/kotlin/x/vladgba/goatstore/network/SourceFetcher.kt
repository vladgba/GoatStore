package x.vladgba.goatstore.network

import android.os.Build
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.model.FDroidRepo
import x.vladgba.goatstore.model.StoreAppItem
import java.io.InputStreamReader

object SourceFetcher {
    suspend fun fetchFDroidRepoCatalog(
        repo: FDroidRepo,
        maxItems: Int = 800,
    ): List<StoreAppItem> = withContext(Dispatchers.IO) {
        val cleanBase = repo.baseUrl.trimEnd('/')
        val items = mutableListOf<StoreAppItem>()
        x.vladgba.goatstore.core.Http.withStream("$cleanBase/index-v2.json") { stream, _ ->
            JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_OBJECT) return@use
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "packages") {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val pkg = reader.nextName()
                            if (items.size < maxItems) {
                                val pkgObj = readJsonObject(reader)
                                parseV2Package(pkg, pkgObj, cleanBase, repo.name)?.let {
                                    items.add(it)
                                }
                            } else {
                                reader.skipValue()
                            }
                        }
                        reader.endObject()
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
            }
        }
        items
    }

    private fun readJsonObject(reader: JsonReader): JSONObject {
        val obj = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            obj.put(key, readJsonValue(reader))
        }
        reader.endObject()
        return obj
    }

    private fun readJsonArray(reader: JsonReader): JSONArray {
        val arr = JSONArray()
        reader.beginArray()
        while (reader.hasNext()) {
            arr.put(readJsonValue(reader))
        }
        reader.endArray()
        return arr
    }

    private fun readJsonValue(reader: JsonReader): Any? = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> readJsonObject(reader)
        JsonToken.BEGIN_ARRAY -> readJsonArray(reader)
        JsonToken.STRING -> reader.nextString()
        JsonToken.NUMBER -> {
            val s = reader.nextString()
            s.toLongOrNull() ?: s.toDoubleOrNull() ?: s
        }
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NULL -> {
            reader.nextNull()
            JSONObject.NULL
        }
        else -> {
            reader.skipValue()
            JSONObject.NULL
        }
    }

    private fun parseV2Package(
        pkg: String,
        pkgObj: JSONObject,
        baseUrl: String,
        repoName: String,
    ): StoreAppItem? {
        val meta = pkgObj.optJSONObject("metadata") ?: return null
        val name = localizedText(meta.optJSONObject("name")) ?: pkg
        val summary = localizedText(meta.optJSONObject("summary")) ?: ""
        val description = localizedText(meta.optJSONObject("description")) ?: ""
        val sourceCode = meta.optString("sourceCode", "")
        val catsArr = meta.optJSONArray("categories")
        val categories = if (catsArr != null) {
            List(catsArr.length()) { i -> catsArr.optString(i) }.filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
        val iconPath = localizedIconPath(meta.optJSONObject("icon"))
        val iconUrl = if (iconPath != null) "$baseUrl/${iconPath.trimStart('/')}" else ""

        val versionsObj = pkgObj.optJSONObject("versions") ?: return null
        val abis = Build.SUPPORTED_ABIS.toSet()

        var bestVersionName = ""
        var bestVersionCode = -1L
        var bestApkPath = ""
        var bestApkSize = -1L

        val keys = versionsObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val vObj = versionsObj.optJSONObject(k) ?: continue
            val manifest = vObj.optJSONObject("manifest") ?: continue
            if (!manifest.has("versionCode")) continue
            val vCode = manifest.optLong("versionCode", -1L)
            if (vCode < 0L) continue
            val vName = manifest.optString("versionName", "").ifBlank { vCode.toString() }
            val nativeArr = manifest.optJSONArray("nativecode")
            val nativeCode = if (nativeArr != null) {
                List(nativeArr.length()) { i -> nativeArr.optString(i) }.filter { it.isNotEmpty() }
            } else {
                emptyList()
            }
            if (nativeCode.isNotEmpty() && nativeCode.none { it in abis }) {
                continue
            }
            val fileObj = vObj.optJSONObject("file") ?: continue
            val fileName = fileObj.optString("name", "").takeIf { it.isNotBlank() } ?: continue
            val fileSize = fileObj.optLong("size", -1L)
            if (vCode > bestVersionCode) {
                bestVersionCode = vCode
                bestVersionName = vName
                bestApkPath = fileName
                bestApkSize = fileSize
            }
        }

        if (bestApkPath.isBlank()) return null
        val apkUrl = "$baseUrl/${bestApkPath.trimStart('/')}"
        return StoreAppItem(
            packageName = pkg,
            name = name,
            summary = summary,
            description = description,
            categories = categories,
            iconUrl = iconUrl,
            latestVersion = bestVersionName,
            versionCode = bestVersionCode,
            apkUrl = apkUrl,
            apkSizeBytes = bestApkSize,
            repoName = repoName,
            sourceUrl = sourceCode,
            added = meta.optLong("added", 0L),
            lastUpdated = meta.optLong("lastUpdated", 0L),
        )
    }

    private fun localizedText(obj: JSONObject?): String? {
        if (obj == null) return null
        obj.optString("en-US", "").takeIf { it.isNotEmpty() }?.let { return it }
        obj.optString("en", "").takeIf { it.isNotEmpty() }?.let { return it }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val v = obj.optString(keys.next(), "")
            if (v.isNotEmpty()) return v
        }
        return null
    }

    private fun localizedIconPath(obj: JSONObject?): String? {
        if (obj == null) return null
        val entry = obj.optJSONObject("en-US")
            ?: obj.optJSONObject("en")
            ?: run {
                val keys = obj.keys()
                if (keys.hasNext()) obj.optJSONObject(keys.next()) else null
            }
        return entry?.optString("name", "")?.takeIf { it.isNotBlank() }
    }

}
