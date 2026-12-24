package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class TelegramApp : AppSource() {
    override var hosts = listOf("telegram.org")
    override val name = "Telegram App"
    override val id = "TelegramApp"

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) = "https://${hosts[0]}"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val doc = parseHtml(getText("https://t.me/s/TAndroidAPK", settings))
        val version = doc.select(".tgme_widget_message_text.js-message_text").lastOrNull()
            ?.html()?.split('\n')?.first()?.trim()?.split(' ')?.first()
        if (version.isNullOrEmpty()) throw NoVersionError()
        return APKDetails(version, listOf("telegram-$version.apk" to "https://telegram.org/dl/android/apk"), AppNames("Telegram", "Telegram"))
    }
}
