package x.vladgba.goatstore.core

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import java.security.MessageDigest
import java.util.Locale


/**
 * Runtime localization for strings that live in core/, workers and installers.
 * The English text (a format template using %1$s style placeholders) is the key; the
 * resource name is derived from it (see [resName]) and generated into res/values-xx.
 */
object Loc {
    /** Resource name for an English template; must match tools that generate strings.xml. */
    fun resName(text: String): String {
        val s = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(32).trim('_').ifEmpty { "str" }
        val md = MessageDigest.getInstance("MD5").digest(text.toByteArray())
        val h = md.take(2).joinToString("") { "%02x".format(it) }
        return (if (s[0].isDigit()) "s_$s" else s) + "_" + h
    }

    private fun resources(): Resources? {
        if (!AppContext.isSet) return null
        val ctx = AppContext.ctx
        val tag = runCatching { Settings.get(ctx).forcedLocale }.getOrDefault("")
        if (tag.isBlank() || Build.VERSION.SDK_INT >= 33) return ctx.resources
        val conf = Configuration(ctx.resources.configuration)
        conf.setLocale(Locale.forLanguageTag(tag))
        return ctx.createConfigurationContext(conf).resources
    }

    /** Translates [english] (optionally a template with %1$s placeholders) and formats it with [args]. */
    fun t(english: String, vararg args: Any?): String {
        val res = resources()
        val localized = res?.let {
            val id = it.getIdentifier(resName(english), "string", AppContext.ctx.packageName)
            if (id != 0) it.getString(id) else null
        } ?: english
        if (args.isEmpty()) return localized
        return runCatching { String.format(res?.configuration?.locales?.get(0) ?: Locale.getDefault(), localized, *args) }
            .getOrElse { runCatching { String.format(english, *args) }.getOrDefault(english) }
    }

    /** Plural for keys "minute", "hour", "day" (e.g. "3 days"). */
    fun plural(key: String, n: Int): String {
        val res = resources()
        val id = res?.getIdentifier("plural_$key", "plurals", AppContext.ctx.packageName) ?: 0
        if (res != null && id != 0) return res.getQuantityString(id, n, n)
        return when (key) {
            "tooManyRequestsTryAgainInMinutes" -> "Too many requests (rate limited) - try again in $n minute" + if (n == 1) "" else "s"
            else -> "$n $key" + if (n == 1) "" else "s"
        }
    }
}
