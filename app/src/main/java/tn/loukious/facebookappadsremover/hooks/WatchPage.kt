package tn.loukious.facebookappadsremover.hooks

import java.util.Base64

/**
 * The videos on a downloaded Facebook page.
 *
 * A video's page also carries videos that Facebook suggests next, each with its
 * own list of qualities. Only the wanted video's may be offered: otherwise a
 * quality it doesn't have, often the highest, comes from another video.
 *
 * Per video, the page has the list (an MPD), then SD and HD addresses, then
 * `"id":"<video id>"`. Most addresses also name their video inside `efg`.
 */
internal class WatchPage(html: String) {
    class Rendition(val label: String, val url: String)
    class Video(val hd: String?, val sd: String?, val audio: String?, val renditions: List<Rendition>)

    private class Manifest(val ids: Set<String>, val assets: Set<String>, val audio: String?, val renditions: List<Rendition>)

    private val text = SCRIPT_TAGS.replace(unescape(html), "")

    private val manifests: List<Manifest> = MPD.findAll(text).map { match ->
        val urls = BASE_URL.findAll(match.value).map { cleanUrl(it.groupValues[1]) }.toList()
        Manifest(
            // A reposted video can have one id here and another in its addresses.
            ids = (urls.mapNotNull(::videoIdOf) + listOfNotNull(idAfter(match.range.last + 1))).toSet(),
            assets = urls.mapNotNull(::assetOf).toSet(),
            audio = AUDIO.find(match.value)?.let { cleanUrl(it.groupValues[1]) }?.takeIf { it.startsWith("http") },
            renditions = RENDITION.findAll(match.value).map { Rendition(it.groupValues[1], cleanUrl(it.groupValues[2])) }
                .filter { it.url.startsWith("http") }.distinctBy { it.url }.toList(),
        )
    }.toList()

    /** How many different videos have a list of qualities here. */
    val videoCount: Int get() = manifests.distinctBy { it.ids }.size

    /**
     * The video with one of the [ids]. Without any, the page's first one, which
     * is the video the page is about. Null when the page doesn't have it.
     */
    fun video(ids: Collection<String>): Video? {
        val wanted = ids.ifEmpty { manifests.firstOrNull()?.ids.orEmpty() }
        val own = manifests.filter { manifest -> manifest.ids.any { it in wanted } }
        val assets = own.flatMap { it.assets }.toSet()
        fun address(key: String): String? = Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(text)
            .firstNotNullOfOrNull { match ->
                val url = cleanUrl(match.groupValues[1]).takeIf { it.startsWith("http") } ?: return@firstNotNullOfOrNull null
                val asset = assetOf(url)
                val isOwn = when {
                    asset != null && asset in assets -> true
                    else -> (videoIdOf(url) ?: idAfter(match.range.last + 1)) in wanted
                }
                url.takeIf { isOwn }
            }
        val video = Video(
            hd = address("browser_native_hd_url"),
            sd = address("browser_native_sd_url") ?: address("progressive_url"),
            audio = own.firstNotNullOfOrNull { it.audio },
            renditions = own.flatMap { it.renditions }.distinctBy { it.url },
        )
        return video.takeIf { it.hd != null || it.sd != null || it.renditions.isNotEmpty() }
    }

    /** The id closing the data of the video that [from] is in. */
    private fun idAfter(from: Int): String? = ID.find(text, from.coerceAtMost(text.length))?.groupValues?.get(1)

    companion object {
        private val SCRIPT_TAGS = Regex("<script[^>]+>|</script>|amp;")
        private val MPD = Regex("<MPD .+?</MPD>", RegexOption.DOT_MATCHES_ALL)
        private val BASE_URL = Regex("<BaseURL>([^<]+)</BaseURL>")
        private val RENDITION = Regex("FBQualityLabel=\"([^\"]+)\"><BaseURL>([^<]+)</BaseURL>")
        private val AUDIO = Regex("mimeType=\"audio/mp4\".+?<BaseURL>([^<]+)</BaseURL>", RegexOption.DOT_MATCHES_ALL)
        private val ID = Regex("\"id\"\\s*:\\s*\"(\\d{6,})\"")
        private val EFG = Regex("[?&]efg=([^&]+)")
        private val VIDEO_ID = Regex("\"video_id\"\\s*:\\s*\"?(\\d+)")
        private val ASSET_ID = Regex("\"xpv_asset_id\"\\s*:\\s*\"?(\\d+)")
        private val PAGE_ID = Regex("(?:/reel/|/videos/(?:[^/?]+/)?|[?&]v=)(\\d{6,})")

        /** The video a page address is about, or null for other pages. */
        fun videoIdInAddress(address: String): String? = PAGE_ID.find(address)?.groupValues?.get(1)

        private fun videoIdOf(url: String): String? = VIDEO_ID.find(details(url))?.groupValues?.get(1)

        /** Shared by all files of one video, also by those that don't name the video. */
        private fun assetOf(url: String): String? = ASSET_ID.find(details(url))?.groupValues?.get(1)

        /** Base64 with JSON inside; the end can be cut off. */
        private fun details(url: String): String {
            val encoded = EFG.find(url)?.groupValues?.get(1) ?: return ""
            val plain = encoded.replace("%2B", "-", true).replace("%2F", "_", true).substringBefore('%').trimEnd('=')
                .replace('+', '-').replace('/', '_')
            return runCatching { String(Base64.getUrlDecoder().decode(plain.take(plain.length / 4 * 4)), Charsets.ISO_8859_1) }.getOrDefault("")
        }

        /** Undoes the escaping of addresses in JSON and HTML. */
        fun cleanUrl(raw: String): String = (if (raw.startsWith("//")) "https:$raw" else raw)
            .replace("\\/", "/").replace("\\u0026", "&").replace("\\u0025", "%").replace("&amp;", "&")

        /** The page keeps the lists inside JSON strings, so their tags only appear once decoded. */
        fun unescape(text: String): String = buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\\' && i + 1 < text.length) {
                    when (text[i + 1]) {
                        // Mostly < > & and the % of addresses.
                        'u' -> if (i + 5 < text.length) {
                            val code = text.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null && code in 0x20..0x7e) { append(code.toChar()); i += 6; continue }
                        }
                        '"' -> { append('"'); i += 2; continue }
                        '/' -> { append('/'); i += 2; continue }
                        'n' -> { append('\n'); i += 2; continue }
                        '\\' -> { append('\\'); i += 2; continue }
                    }
                }
                append(c); i++
            }
        }
    }
}
