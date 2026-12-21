package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Test

class FeedCategoryOwnershipTest {
    /** The ad switch once removed friend suggestions whose own toggle was off. */
    @Test fun categoriesWithTheirOwnToggleAreNotAds() {
        assertEquals(
            emptySet<String>(),
            FeedGuardHook.FEED_AD_CATEGORY_VALUES intersect FeedContentRules.toggledCategories,
        )
    }
}
