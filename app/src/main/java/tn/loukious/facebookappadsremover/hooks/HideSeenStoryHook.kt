package tn.loukious.facebookappadsremover.hooks

import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Method

/**
 * M2.8 hide-seen-story block — port of the original mod's edEtjRgjEmsdyz4jjDIB
 * callback (libnc.so.c 1153068–1153390), installed on X.AI9.A0F.
 *
 * X.AI9 is `StoryViewerFragment` (`__redex_internal_original_name` survives
 * in the mod's build; jadx file AI9.java). A0F is its static
 * `initializeNonCriticalControllers`-style setup method (the literal
 * "StoryviewerFragment.initializeNonCriticalControllers" sits inside the
 * body) — on 576.0.0.42.73 the same method is C22592BAi.A0C, on fb571
 * LX/9sO;.A0B; the literal is unique in each build. The method configures
 * the viewer's non-critical controllers — including the
 * SeenMutationController ("configureSeenMutationController") on 576.
 *
 * The mod's replacement returned null whenever its toggle was on, so the
 * whole controller setup is skipped. (Its log line "Đã ẩn Story đã xem" —
 * "Hid already-viewed Story" — was dead scaffolding, built and discarded.)
 * Gated on the mod's own toggle, hideSeenStory (default off).
 */
object HideSeenStoryHook {

    private const val TAG = "FBAR.Feed"
    private const val LABEL = "story viewer setup"

    /** Cache key — stored in MethodCache's methods map, not its class map. */
    const val CACHE_KEY = "stories.hideSeenStory"

    /** The setup method's own QPL marker literal — unique per build. */
    private const val SETUP_ANCHOR = "StoryviewerFragment.initializeNonCriticalControllers"

    /** Discovery target — resolved through the shared Discovery pipeline. */
    val target = HookTarget(
        key = CACHE_KEY,
        description = "StoryViewerFragment non-critical controller setup (mod: edEtjRgj, X.AI9.A0F)",
        multi = true,
    ) { bridge: DexKitBridge ->
        bridge.findMethod {
            matcher {
                usingStrings(SETUP_ANCHOR)
            }
        }
    }

    /** DexKit path. @return the hooked methods for the discovery cache, or null if none. */
    fun install(module: XposedInterface, bridge: DexKitBridge, classLoader: ClassLoader): List<Method>? =
        hook(module, MethodHooks.discover(bridge, classLoader, TAG, LABEL, listOf(target)))

    /** Cache-hit path: hook the previously discovered methods directly. */
    fun installCached(module: XposedInterface, methods: List<Method>): Boolean =
        hook(module, methods) != null

    private fun hook(module: XposedInterface, methods: List<Method>): List<Method>? =
        MethodHooks.hookAll(module, TAG, LABEL, methods, BlockSetupHook)

    /** edEtjRgj port: return null (skip the void setup) while the toggle is on. */
    private object BlockSetupHook : Hooker {
        private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!enabled()) return chain.proceed()
            if (!logged) {
                logged = true
                L.i(TAG, "story viewer setup blocked: ${chain.executable.name}")
            }
            return null
        }
    }

    private fun enabled(): Boolean =
        Settings.getBoolean(Settings.STORIES_HIDE_SEEN, false)
}
