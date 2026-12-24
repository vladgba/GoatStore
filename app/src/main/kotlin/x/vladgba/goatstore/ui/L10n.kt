package x.vladgba.goatstore.ui

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

private val JAVA_KEYWORDS = setOf("abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "null", "package", "private", "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "true", "false", "try", "void", "volatile", "while")

/** Resource name for an English source string (must match the generator's slug rule). */
private fun resName(text: String): String {
    val s = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40).trim('_').ifEmpty { "str" }
    val r = if (s[0].isDigit()) "s_$s" else s
    return if (r in JAVA_KEYWORDS) r + "_" else r
}

/** Looks up a localized version of an English string coming from core/ (form labels, hints). */
fun Context.tr(english: String): String {
    if (english.isBlank()) return english
    val base = resName(english)
    for (name in listOf(base)) {
        val id = resources.getIdentifier(name, "string", packageName)
        if (id != 0) {
            val v = resources.getString(id)
            // Hash-suffixed collisions fall back to English.
            return v
        }
    }
    val md = java.security.MessageDigest.getInstance("MD5").digest(english.toByteArray())
    val suffix = md.take(2).joinToString("") { "%02x".format(it) }
    val id2 = resources.getIdentifier(base + "_" + suffix, "string", packageName)
    if (id2 != 0) return resources.getString(id2)
    // Long texts are stored under the shorter name that core/ uses.
    val id3 = resources.getIdentifier(x.vladgba.goatstore.core.Loc.resName(english), "string", packageName)
    return if (id3 != 0) resources.getString(id3) else english
}

@Composable
fun tr(english: String): String = LocalContext.current.tr(english)

/** Applies Obtainium's forcedLocale ("" = system language). Android 13+ only; older versions use MainActivity.attachBaseContext. */
fun applyForcedLocale(context: Context, tag: String) {
    if (Build.VERSION.SDK_INT >= 33) {
        context.getSystemService(LocaleManager::class.java)?.applicationLocales =
            if (tag.isBlank()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }
}

/** Language tags offered in the language picker (all bundled translations). */
val supportedLocaleTags = listOf(
    "ar", "bn", "bs", "ca", "cs", "da", "de", "el", "en", "es", "fa", "fr", "gl", "hu", "id", "it", "ja",
    "ko", "ml", "nl", "pl", "pt", "pt-BR", "ru", "sv", "tr", "uk", "vi", "zh-CN", "zh-TW",
)

fun localeDisplayName(tag: String): String =
    if (tag.isBlank()) "" else Locale.forLanguageTag(tag).let { it.getDisplayName(it).replaceFirstChar { c -> c.uppercase() } }
