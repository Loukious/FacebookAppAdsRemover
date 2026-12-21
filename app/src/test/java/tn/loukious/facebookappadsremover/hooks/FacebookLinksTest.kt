package tn.loukious.facebookappadsremover.hooks

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FacebookLinksTest {
    @Test fun onlyFacebookLinksAreFetched() {
        assertTrue(FacebookLinks.isPage("https://www.facebook.com/reel/1"))
        assertTrue(FacebookLinks.isPage("https://fb.watch/abc/"))
        assertFalse(FacebookLinks.isPage("https://example.com/?u=https://www.facebook.com/"))
        assertFalse(FacebookLinks.isPage("https://video.xx.fbcdn.net/v.mp4"))
        assertFalse(FacebookLinks.isPage("not a link"))
    }

    @Test fun theSessionOnlyGoesToFacebookOverHttps() {
        assertTrue(FacebookLinks.maySendSession("https://www.facebook.com/watch/?v=1".toHttpUrl()))
        assertTrue(FacebookLinks.maySendSession("https://facebook.com/".toHttpUrl()))
        for (url in listOf(
            "http://www.facebook.com/", "https://fb.watch/abc/", "https://notfacebook.com/",
            "https://facebook.com.example.com/", "https://facebook.com@example.com/",
        )) assertFalse(url, FacebookLinks.maySendSession(url.toHttpUrl()))
    }
}
