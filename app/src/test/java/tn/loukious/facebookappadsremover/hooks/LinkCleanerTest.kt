package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCleanerTest {
    private fun same(url: String) = assertEquals(url, LinkCleaner.clean(url))

    @Test fun removesTrackingFromFacebookLinks() {
        assertEquals("https://www.facebook.com/share/p/1AbC/", LinkCleaner.clean("https://www.facebook.com/share/p/1AbC/?mibextid=wwXIfr"))
        assertEquals(
            "https://www.facebook.com/watch/?v=123&t=5",
            LinkCleaner.clean("https://www.facebook.com/watch/?v=123&mibextid=rS40aB&rdid=x7Yz&t=5&__cft__[0]=AZX&__tn__=%2CO%2CP-R"),
        )
        assertEquals(
            "https://www.facebook.com/a/posts/1#c",
            LinkCleaner.clean("https://www.facebook.com/a/posts/1?__cft__%5B0%5D=AZX&_rdr#c"),
        )
    }

    @Test fun keepsWhatFindsTheContent() {
        same("https://www.facebook.com/permalink.php?story_fbid=pfbid0a&id=100")
        same("https://www.facebook.com/photo/?fbid=1&set=a.2&comment_id=3")
        same("https://example.org/?ref=home&app=1&__x=2&share_url=y")
        same("https://example.org/search?q=a+b%26c&utmost=1#utm_source=x")
        same("https://example.org/a?b")
    }

    @Test fun removesAdTagsFromOtherSites() {
        assertEquals("https://example.org/a?id=7", LinkCleaner.clean("https://example.org/a?utm_source=fb&id=7&fbclid=IwAR&UTM_Medium=x"))
        assertEquals("https://youtu.be/abc", LinkCleaner.clean("https://youtu.be/abc?si=123"))
        same("https://example.org/?si=5")
    }

    @Test fun unwrapsLinkShims() {
        assertEquals(
            "https://example.org/a?id=7",
            LinkCleaner.clean("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.org%2Fa%3Fid%3D7%26fbclid%3DIwAR&h=AT0&s=1"),
        )
    }

    @Test fun cleansEveryLinkInAText() {
        assertEquals(
            "See https://example.org/a and\nhttps://www.facebook.com/reel/1/ now",
            LinkCleaner.cleanText("See https://example.org/a?fbclid=x and\nhttps://www.facebook.com/reel/1/?mibextid=y now"),
        )
        assertEquals("no link: fbclid=1", LinkCleaner.cleanText("no link: fbclid=1"))
        assertEquals("https://bad host/?fbclid", LinkCleaner.cleanText("https://bad host/?fbclid"))
    }

    @Test fun recognizesShareLinks() {
        assertTrue(LinkCleaner.isShareLink("https://www.facebook.com/share/v/1AbC/"))
        assertTrue(LinkCleaner.isShareLink("https://www.facebook.com/share/1AbC/"))
        assertTrue(LinkCleaner.isShareLink("https://fb.watch/abc/"))
        assertFalse(LinkCleaner.isShareLink("https://www.facebook.com/sharer/sharer.php?u=x"))
        assertFalse(LinkCleaner.isShareLink("https://example.org/share/p/1"))
        assertFalse(LinkCleaner.isShareLink("look: https://www.facebook.com/share/p/1/"))
    }

    @Test fun findsThePostBehindAShareLink() {
        assertEquals(
            "https://www.facebook.com/reel/123/",
            LinkCleaner.sharedPost("https://www.facebook.com/reel/123/?fs=e&rdid=abc&share_url=https%3A%2F%2Fwww.facebook.com%2Fshare%2Fr%2F1%2F"),
        )
        assertEquals(
            "https://www.facebook.com/groups/5/permalink/6/",
            LinkCleaner.sharedPost("https://m.facebook.com/login/?next=https%3A%2F%2Fm.facebook.com%2Fgroups%2F5%2Fpermalink%2F6%2F%3Frdid%3Dq&x=1"),
        )
        for (other in listOf(
            "https://www.facebook.com/share/p/1/?_rdr", "https://www.facebook.com/", "https://www.facebook.com/login/",
            "https://www.facebook.com/checkpoint/1", "https://example.org/a", "nonsense",
        )) assertNull(other, LinkCleaner.sharedPost(other))
    }
}
