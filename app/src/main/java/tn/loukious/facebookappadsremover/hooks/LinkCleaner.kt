package tn.loukious.facebookappadsremover.hooks

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Takes tracking out of addresses. Knows nothing about Android, so it can be tested. */
internal object LinkCleaner {
    /** Added by ad and mail services to links of any website; never needed to open them. */
    private val EVERYWHERE = setOf(
        "fbclid", "mibextid", "igsh", "igshid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "yclid",
        "twclid", "ttclid", "srsltid", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "mkt_tok", "vero_id",
        "oly_anon_id", "oly_enc_id",
    )

    /** Short or common names that only mean tracking on Meta's own sites. */
    private val ON_META = setOf(
        "rdid", "share_url", "fs", "sfnsn", "wtsid", "extid", "eav", "paipv", "ref", "refid", "refsrc", "ref_src",
        "fref", "hc_ref", "hc_location", "acontext", "tracking", "comment_tracking", "notif_id", "notif_ids",
        "notif_t", "_rdr", "_rdc", "_ft_", "app", "ig_rid", "xmt", "slof",
    )
    private val META = listOf("facebook.com", "fb.com", "fb.watch", "messenger.com", "instagram.com", "threads.net", "threads.com")
    private val FACEBOOK = listOf("facebook.com", "fb.com", "fb.watch")
    private val SHARE_ID_HOSTS = listOf("youtube.com", "youtu.be", "spotify.com")

    private val ADDRESS = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)

    /** Every address inside [text] without its tracking; the rest stays as it is. */
    fun cleanText(text: String): String = ADDRESS.replace(text) { clean(it.value) }

    /** The address without tracking, or exactly [url] if there is none. */
    fun clean(url: String): String {
        val target = ExternalBrowserPolicy.unwrap(url) ?: url
        val host = hostOf(target) ?: return target
        val query = target.substringBefore('#').substringAfter('?', "")
        if (query.isEmpty()) return target
        val kept = query.split('&').filterNot { isTracking(nameOf(it), host) }
        if (kept.size == query.split('&').size) return target
        return buildString {
            append(target.substringBefore('#').substringBefore('?'))
            if (kept.isNotEmpty()) append('?').append(kept.joinToString("&"))
            if ('#' in target) append('#').append(target.substringAfter('#'))
        }
    }

    /** `facebook.com/share/…` and `fb.watch/…`: made for one share, they only redirect to the post. */
    fun isShareLink(url: String): Boolean {
        val uri = parse(url) ?: return false
        return isOn(uri.host, listOf("fb.watch")) && uri.path.orEmpty().length > 1 ||
            isOn(uri.host, listOf("facebook.com")) && uri.path.orEmpty().startsWith("/share/")
    }

    /**
     * What a share link stands for, given where it redirects to; null if that
     * isn't a post. Posts that aren't public redirect to the login page, which
     * names the post as the next page.
     */
    fun sharedPost(redirect: String): String? {
        var uri = parse(redirect) ?: return null
        if (uri.path.orEmpty().startsWith("/login")) uri = parse(parameter(uri, "next") ?: return null) ?: return null
        val path = uri.path.orEmpty()
        if (!isOn(uri.host, FACEBOOK) || path.length < 2 || isShareLink(uri.toString())) return null
        if (listOf("/login", "/checkpoint", "/unsupportedbrowser", "/common/", "/cookie").any(path::startsWith)) return null
        return clean(uri.toString()).replaceFirst(Regex("^https?://(m|web|mbasic|touch)\\.facebook\\.com/"), "https://www.facebook.com/")
    }

    fun isFacebook(url: String): Boolean = isOn(hostOf(url), FACEBOOK)

    private fun isTracking(name: String, host: String): Boolean =
        name in EVERYWHERE || name.startsWith("utm_") ||
            isOn(host, META) && (name in ON_META || name.startsWith("__") && name.endsWith("__")) ||
            name == "si" && isOn(host, SHARE_ID_HOSTS)

    /** `__cft__[0]=…` counts as `__cft__`. */
    private fun nameOf(parameter: String): String = decode(parameter.substringBefore('=')).substringBefore('[').lowercase(Locale.ROOT)

    private fun parameter(uri: URI, name: String): String? =
        uri.rawQuery?.split('&')?.firstOrNull { it.substringBefore('=') == name && '=' in it }?.let { decode(it.substringAfter('=')) }

    private fun decode(text: String): String = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

    /** Addresses in the wild aren't always valid, so the host is read without [URI]. */
    private fun hostOf(url: String): String? =
        Regex("^https?://(?:[^/?#@]*@)?([^/?#:]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)

    private fun parse(url: String): URI? = runCatching { URI(url) }.getOrNull()?.takeIf { it.host != null }

    private fun isOn(host: String?, domains: List<String>): Boolean {
        val name = host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return domains.any { name == it || name.endsWith(".$it") }
    }
}
