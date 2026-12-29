package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class WatchPageTest {
    private fun url(name: String, details: String) =
        "https://video.example/$name.mp4?efg=${Base64.getUrlEncoder().withoutPadding().encodeToString(details.toByteArray())}&amp;x=1"

    /** One video as Facebook writes it: the list, the HD address, then the id. */
    private fun video(id: String, asset: String, vararg labels: String, hd: Boolean = true, named: Boolean = true): String {
        val details = if (named) """{"video_id":$id,"xpv_asset_id":$asset,"s":1}""" else """{"s":1}"""
        val list = labels.joinToString("") { """<Representation FBQualityLabel="$it"><BaseURL>${url("$id-$it", details)}</BaseURL></Representation>""" } +
            """<Representation mimeType="audio/mp4"><BaseURL>${url("$id-audio", details)}</BaseURL></Representation>"""
        val escaped = "<MPD a=\"b\">$list</MPD>".replace("\"", "\\\"").replace("<", "\\u003C").replace(">", "\\u003E").replace("/", "\\/")
        val address = if (hd) "\"${url("$id-hd", """{"xpv_asset_id":$asset}""").replace("/", "\\/")}\"" else "null"
        return """{"dash_manifest_xml_string":"$escaped","browser_native_hd_url":$address},"id":"$id"}"""
    }

    private fun name(url: String?) = url?.substringAfterLast("example/")?.substringBefore(".mp4")

    @Test fun suggestedVideosDoNotAddQualities() {
        val page = WatchPage(video("1000001", "71", "720p", "1080p") + video("1000002", "72", "1080p", "1440p"))
        val video = page.video(listOf("1000001"))!!
        assertEquals(2, page.videoCount)
        assertEquals(listOf("1000001-720p", "1000001-1080p"), video.renditions.map { name(it.url) })
        assertEquals("1000001-audio", name(video.audio))
        assertEquals("1000001-hd", name(video.hd))
    }

    @Test fun theWantedVideoNeedNotComeFirst() {
        val video = WatchPage(video("1000002", "72", "1440p") + video("1000001", "71", "720p")).video(listOf("1000001"))!!
        assertEquals(listOf("1000001-720p"), video.renditions.map { name(it.url) })
        assertEquals("1000001-audio", name(video.audio))
        assertEquals("1000001-hd", name(video.hd))
    }

    @Test fun missingHdIsNotTakenFromAnotherVideo() {
        val video = WatchPage(video("1000001", "71", "720p", hd = false) + video("1000002", "72", "1080p")).video(listOf("1000001"))!!
        assertNull(video.hd)
    }

    @Test fun videosAreToldApartWithoutIdsInTheirAddresses() {
        val video = WatchPage(video("1000001", "71", "720p", named = false) + video("1000002", "72", "1440p", named = false)).video(listOf("1000002"))!!
        assertEquals(listOf("1000002-1440p"), video.renditions.map { name(it.url) })
    }

    @Test fun withoutAnIdThePagesFirstVideoCounts() {
        val page = WatchPage(video("1000001", "71", "720p") + video("1000002", "72", "1440p"))
        assertEquals(listOf("720p"), page.video(emptyList())!!.renditions.map { it.label })
        assertNull(page.video(listOf("1000003")))
        assertNull(WatchPage("").video(emptyList()))
    }

    @Test fun escapedCharactersInAddressesAreDecoded() {
        assertEquals("<a href=\"x/y?z=1%3D&b\">", WatchPage.unescape("\\u003Ca href=\\\"x\\/y?z=1\\u00253D\\u0026b\\\"\\u003E"))
        assertEquals("caf\\u00e9", WatchPage.unescape("caf\\u00e9"))
        assertEquals("https://a/b?c=%3D&d", WatchPage.cleanUrl("https:\\/\\/a\\/b?c=\\u00253D\\u0026d"))
    }

    @Test fun addressesNameTheirVideo() {
        assertEquals("1000000000000001", WatchPage.videoIdInAddress("https://www.facebook.com/watch/?v=1000000000000001"))
        assertEquals("1000000000000001", WatchPage.videoIdInAddress("https://www.facebook.com/reel/1000000000000001/?s=1"))
        assertEquals("1000000000000001", WatchPage.videoIdInAddress("https://www.facebook.com/some.page/videos/1000000000000001/"))
        assertEquals("1000000000000001", WatchPage.videoIdInAddress("https://www.facebook.com/some.page/videos/a-title/1000000000000001/"))
        assertNull(WatchPage.videoIdInAddress("https://www.facebook.com/some.page/posts/123456789"))
    }
}
