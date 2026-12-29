package tn.loukious.facebookappadsremover.hooks

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Recognizes outbound links from the four normal Facebook browser activities. */
internal object ExternalBrowserPolicy {
    private const val FACEBOOK_PACKAGE = "com.facebook.katana"
    private val browserActivities = setOf(
        "com.facebook.browser.lite.BrowserLiteActivity",
        "com.facebook.browser.lite.BrowserLiteInMainProcessBottomSheetActivity",
        "com.facebook.browser.litev2.lite.BrowserLiteDIActivity",
        "com.facebook.browser.litev2.lite.BrowserLiteDITransparentActivity",
    )
    private val internalDomains = setOf("facebook.com", "fb.com", "messenger.com", "meta.com")

    fun destination(
        packageName: String?,
        className: String?,
        url: String?,
        hostPackage: String = FACEBOOK_PACKAGE,
    ): String? {
        if (packageName != hostPackage || className !in browserActivities) return null
        val target = webUri(unwrap(url) ?: return null) ?: return null
        return target.toString().takeUnless { internalHost(target.host) }
    }

    /** The address inside Facebook's link shims, or the address itself; null if it isn't a usable one. */
    fun unwrap(url: String?): String? {
        var target = webUri(url) ?: return null
        // Decode only known link shims, never a random Facebook page's query.
        repeat(4) {
            if (internalHost(target.host) &&
                (target.path == "/l.php" || target.path == "/flx/warn/")) {
                target = webUri(queryParameter(target, "u")) ?: return null
            }
        }
        return target.toString()
    }

    fun isInternal(url: String): Boolean = webUri(url)?.let { internalHost(it.host) } ?: false

    private fun webUri(url: String?): URI? = runCatching {
        val uri = URI(url ?: return null)
        uri.takeIf {
            it.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
                !it.host.isNullOrBlank() && it.rawUserInfo == null
        }
    }.getOrNull()

    private fun internalHost(host: String): Boolean {
        val normalized = host.lowercase(Locale.ROOT).trimEnd('.')
        return internalDomains.any { normalized == it || normalized.endsWith(".$it") }
    }

    private fun queryParameter(uri: URI, key: String): String? = runCatching {
        uri.rawQuery?.split('&')?.firstNotNullOfOrNull { part ->
            val pair = part.split('=', limit = 2)
            if (pair.size == 2 && URLDecoder.decode(pair[0], "UTF-8") == key)
                URLDecoder.decode(pair[1], "UTF-8") else null
        }
    }.getOrNull()
}
