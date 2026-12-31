package tn.loukious.facebookappadsremover.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.query.enums.StringMatchType
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Removes ads and AI posts from the posts on a profile.
 *
 * A profile loads its posts by itself, so nothing that filters the News Feed
 * sees them. One component draws each of them; it already draws nothing for
 * posts it can't show, and does the same here for the ones to hide.
 *
 * The other feed filters aren't used: they are about what Facebook suggests,
 * while a profile was opened on purpose.
 */
internal object ProfilePostsHook {
    private const val TAG = "FBAR.Profile"
    private const val KEY_RENDER = "profile.renderPost"
    private const val STORY = "com.facebook.graphql.model.GraphQLStory"

    val targets: List<HookTarget> = listOf(
        // The component names its test tag differently for ads.
        HookTarget(KEY_RENDER, "Posts on a profile") { bridge ->
            bridge.findMethod {
                matcher {
                    paramCount = 1
                    addUsingString("sponsored_timeline_stories_test_key", StringMatchType.Equals)
                }
            }.filter { !Modifier.isStatic(it.modifiers) && it.returnTypeName != "void" }
        },
    )

    private val signals = object : FeedItemSignals {
        override fun category(item: Any): String? = null
        override fun sponsored(item: Any): Boolean = AiTransparencyInspector.isSponsoredStory(item)
        override fun aiContent(item: Any): Boolean = AiTransparencyInspector.isAiContent(item)
        override fun searchableText(item: Any): String? = null
    }

    fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        val render = found[KEY_RENDER]?.singleOrNull() ?: return L.w(TAG, "posts on profiles not found")
        module.hook(render).intercept(HidePost)
        FeedFilterDiagnostics.installed(FeedPipeline.PROFILE)
        L.i(TAG, "hooked posts on profiles: ${render.declaringClass.name}.${render.name}")
    }

    private object HidePost : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            FeedFilterDiagnostics.invoked(FeedPipeline.PROFILE)
            val config = FeedContentRules.config().copy(enabledCategories = emptySet(), keywords = emptyList())
            val filter = FeedContentRules.engine(FeedPipeline.PROFILE, signals, config)
            val story = chain.thisObject?.takeIf { filter.active }?.let(::storyOf) ?: return chain.proceed()
            val decision = filter.decide(story)
            FeedFilterDiagnostics.renderInspected(FeedPipeline.PROFILE, decision, config.aiContent)
            if (!decision.remove) return chain.proceed()
            FeedFilterDiagnostics.blocked(FeedPipeline.PROFILE, decision)
            return null
        }
    }

    private val fields = ConcurrentHashMap<Class<*>, List<Field>>()

    /** The post that a component draws; its field is declared as an interface with a changing name. */
    internal fun storyOf(component: Any): Any? = fields.getOrPut(component.javaClass) {
        component.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
            .onEach { it.isAccessible = true }
    }.firstNotNullOfOrNull { field -> field.get(component)?.takeIf { it.javaClass.name == STORY } }
}
