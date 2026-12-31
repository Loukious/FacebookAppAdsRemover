package tn.loukious.facebookappadsremover.hooks

import com.facebook.graphql.model.FeedStoryContract
import com.facebook.graphql.model.GraphQLStory
import com.facebook.graphql.model.SponsoredData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePostsHookTest {
    @Suppress("unused")
    private class Component(val session: String, val post: FeedStoryContract?, val position: Int)

    @Test fun findsThePostOfAComponent() {
        val story = GraphQLStory()
        assertSame(story, ProfilePostsHook.storyOf(Component("session", story, 1)))
        assertNull(ProfilePostsHook.storyOf(Component("session", null, 1)))
        assertNull(ProfilePostsHook.storyOf(Component("session", object : FeedStoryContract {}, 1)))
    }

    @Test fun onlyAStoryThatReportsImpressionsIsAnAd() {
        assertTrue(AiTransparencyInspector.isSponsoredStory(GraphQLStory(sponsoredData = SponsoredData("https://example.com"))))
        assertFalse(AiTransparencyInspector.isSponsoredStory(GraphQLStory(sponsoredData = SponsoredData(""))))
        assertFalse(AiTransparencyInspector.isSponsoredStory(GraphQLStory(sponsoredData = SponsoredData(null))))
        assertFalse(AiTransparencyInspector.isSponsoredStory(GraphQLStory()))
        assertFalse(AiTransparencyInspector.isSponsoredStory("a string"))
    }

    @Test fun adsOnProfilesDontNeedTheExtraFeedProtection() {
        val config = FeedFilterConfig(ads = true, feedGuard = false, enabledCategories = emptySet(), aiContent = false, keywords = emptyList())
        val signals = object : FeedItemSignals {
            override fun category(item: Any): String? = null
            override fun sponsored(item: Any) = AiTransparencyInspector.isSponsoredStory(item)
            override fun aiContent(item: Any) = false
            override fun searchableText(item: Any): String? = null
        }
        val ad = GraphQLStory(sponsoredData = SponsoredData("https://example.com"))
        assertEquals("SPONSORED", FeedContentRules.engine(FeedPipeline.PROFILE, signals, config).decide(ad).ruleId)
        assertNull(FeedContentRules.engine(FeedPipeline.PROFILE, signals, config.copy(ads = false)).decide(ad).ruleId)
    }
}
