package tn.loukious.facebookappadsremover.hooks

import com.facebook.graphql.model.AiLabelInfo
import com.facebook.graphql.model.GraphQLFeedUnitEdge
import com.facebook.graphql.model.GraphQLStory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiTransparencyInspectorTest {
    private open class FakeTree(private val values: Map<Int, Boolean> = emptyMap()) {
        fun hasFieldValue(hash: Int): Boolean = hash in values
        fun getCachedBoolean(hash: Int): Boolean = values[hash] ?: false
    }

    private class ObfuscatedTransparency(values: Map<Int, Boolean>) : FakeTree(values)
    private class Story(private val disclosure: ObfuscatedTransparency?) : FakeTree() {
        fun getTransparency(): ObfuscatedTransparency? = disclosure
    }
    private class Edge(private val story: Story) : FakeTree() {
        fun getStory(): Story = story
    }

    private class GraphEdge(private val story: GraphQLStory) : FakeTree() {
        fun getStory(): GraphQLStory = story
    }

    @Test fun acceptsSelfDisclosureAndDetectedTransparency() {
        val self = "was_self_disclosed_as_ai_generated".hashCode()
        val detected = "was_detected_as_ai_generated".hashCode()
        assertTrue(AiTransparencyInspector.isAiContent(
            Edge(Story(ObfuscatedTransparency(mapOf(self to true))))))
        assertTrue(AiTransparencyInspector.isAiContent(
            Edge(Story(ObfuscatedTransparency(mapOf(detected to true))))))
    }

    @Test fun presentButFalseIsNotAiContent() {
        val detected = "was_detected_as_ai_generated".hashCode()
        assertFalse(AiTransparencyInspector.isAiContent(
            Edge(Story(ObfuscatedTransparency(mapOf(detected to false))))))
    }

    @Test fun missingDisclosureIsNotAiContentEvenAfterPositivePathWasCached() {
        assertFalse(AiTransparencyInspector.isAiContent(Edge(Story(null))))
        assertFalse(AiTransparencyInspector.isAiContent(Edge(Story(ObfuscatedTransparency(emptyMap())))))
    }

    @Test fun graphQlLabelTextAloneDoesNotRemoveAnOrdinaryStory() {
        assertFalse(AiTransparencyInspector.isAiContent(
            GraphEdge(GraphQLStory(AiLabelInfo("AI content")))))
        // Presence alone is insufficient: Facebook populates a default
        // transparency subtree on ordinary feed stories as well.
        assertFalse(AiTransparencyInspector.isAiContent(
            GraphEdge(GraphQLStory(AiLabelInfo(null)))))
        assertFalse(AiTransparencyInspector.isAiContent(
            GraphEdge(GraphQLStory(AiLabelInfo("AI info")))))
    }

    @Test fun nullGraphQlTransparencyLabelFailsOpenEvenIfFieldPresent() {
        assertFalse(AiTransparencyInspector.isAiContent(
            GraphEdge(GraphQLStory(labelFieldIsPresent = true))))
        assertFalse(AiTransparencyInspector.isAiContent(
            GraphEdge(GraphQLStory(labelFieldIsPresent = false))))
    }

    @Test fun primaryFeedStoryWinsOverAiLabeledRelatedStory() {
        val primary = GraphQLStory()
        val unrelated = GraphQLStory(AiLabelInfo("AI content"), detected = true)
        assertFalse(AiTransparencyInspector.isAiContent(
            GraphQLFeedUnitEdge(primary, unrelated)))
        assertTrue(AiTransparencyInspector.isAiContent(
            GraphQLFeedUnitEdge(GraphQLStory(AiLabelInfo("AI content"), detected = true), primary)))
    }

    @Test fun primaryStoryDetectedAndDisclosureMetadataWorkWithoutHasFieldValue() {
        assertTrue(AiTransparencyInspector.isAiContent(
            GraphQLFeedUnitEdge(GraphQLStory(detected = true))))
        assertTrue(AiTransparencyInspector.isAiContent(
            GraphQLFeedUnitEdge(GraphQLStory(disclosed = true))))
    }

    private class FakeTextTree(
        private val strings: Map<Int, String> = emptyMap(),
        private val trees: Map<Int, Any> = emptyMap(),
        private val treeLists: Map<Int, List<Any>> = emptyMap(),
        private val repr: String = "",
    ) {
        fun getCachedString(hash: Int): String? = strings[hash]
        fun getTree(hash: Int): Any? = trees[hash]
        fun getTreeList(hash: Int): List<Any>? = treeLists[hash]
        override fun toString(): String = repr
    }

    @Test fun extractStoryTextIncludesPhotoAccessibilityCaptionsAndSharedPosts() {
        val media = FakeTextTree(
            strings = mapOf("accessibility_caption".hashCode() to "May be an image of Ironman and text that says Avengers Doomsday"),
        )
        val subMedia = FakeTextTree(
            strings = mapOf("accessibility_caption".hashCode() to "May be an image of Thor holding Mjolnir"),
        )
        val connMedia = FakeTextTree(
            strings = mapOf("photo_accessibility_caption".hashCode() to "May be an image of text that says Odin"),
        )
        val subAttachment = FakeTextTree(trees = mapOf("media".hashCode() to subMedia))
        val connNode = FakeTextTree(trees = mapOf("media".hashCode() to connMedia))
        val allSubattachments = FakeTextTree(treeLists = mapOf("nodes".hashCode() to listOf(connNode)))
        val attachment = FakeTextTree(
            trees = mapOf(
                "media".hashCode() to media,
                "all_subattachments".hashCode() to allSubattachments,
            ),
            treeLists = mapOf("subattachments".hashCode() to listOf(subAttachment)),
        )
        val sharedStory = FakeTextTree(
            repr = "Shared story body",
            treeLists = mapOf("attachments".hashCode() to listOf(attachment)),
        )
        val rootStory = FakeTextTree(
            repr = "Top caption",
            trees = mapOf("attached_story".hashCode() to sharedStory),
        )

        val parts = ArrayList<String>()
        AiTransparencyInspector.extractStoryText(rootStory, parts)
        val combined = parts.joinToString("\n")
        assertTrue(combined.contains("Top caption"))
        assertTrue(combined.contains("Shared story body"))
        assertTrue(combined.contains("Avengers Doomsday"))
        assertTrue(combined.contains("Thor holding Mjolnir"))
        assertTrue(combined.contains("text that says Odin"))
    }
}
