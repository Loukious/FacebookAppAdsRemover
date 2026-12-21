package tn.loukious.facebookappadsremover.hooks

import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Method

/**
 * Stories-tray hide — port of the original mod's hideTagStory ("Remove 'Stories'
 * card at top", installer `GhTa.JvXXhNaRKzGCpkFxz5M` @119816–120968).
 *
 * The mod findClass'd `X.1Yo` + `X.2dd`, walked getDeclaredMethods, kept
 * static 2-param methods named `A00`, and hooked each with
 * `WmSptztYYqIQqwkfDShG.replaceHookedMethod` (@1042017): pref TRUE → return
 * null, FALSE → invokeOriginalMethod; success log `Đã ẩn khay Story tray —
 * Bảng tin` ("Hid Story tray — News Feed").
 *
 * RE detail (2026-09-06): in the mod build only **X.2dd.A00** matches that
 * filter — X.1Yo's statics are 0/1-param (the tray *gate*,
 * `MobileConfigUnsafeContext.AtC(36316104561272407L) || AtC(36316104570840687L)`),
 * so the "X.1Yo" findClass was effectively a no-op. The real site:
 * X.2dd = `NewsFeedAdapterConfiguration`, static
 * `A00(config, ImmutableList.Builder) → C69902c1` = **addStoriesAdapter** —
 * checks the gate, then `builder.add(trayAdapter)`; nulling it keeps the
 * stories tray adapter out of the feed's adapter list, hiding the tray card.
 *
 * 576 equivalent (verified in the decompile 2026-09-06): `C2ML.A00` —
 * structurally identical, anchored on its own QPL literal
 * "NewsFeedAdapterConfiguration.addStoriesAdapter" (the only occurrence in
 * the dex; "stories_tray_create_adapter_start" appears in C2ML + C19171nM,
 * so it is NOT unique). Gate = `C19171nM.CaI()`; tray adapter object =
 * `C20071ou`; return type is an object, so the mod's return null maps
 * directly to skipping the original.
 */
object StoriesTrayHook {

    private const val TAG = "FBAR.Tray"
    private const val LABEL = "stories tray site"

    /** Cache key — methods map; the class map doubles as sentinel. */
    const val CACHE_KEY = "stories.hideTray"

    private val targets = listOf(
        HookTarget(
            key = CACHE_KEY,
            description = "NewsFeedAdapterConfiguration.addStoriesAdapter (mod: JvXX/X.2dd site)",
        ) { bridge: DexKitBridge ->
            bridge.findMethod { matcher { usingStrings("NewsFeedAdapterConfiguration.addStoriesAdapter") } }
        },
    )

    /** DexKit path. @return the hooked methods for the discovery cache, or null if none. */
    fun install(module: XposedInterface, bridge: DexKitBridge, classLoader: ClassLoader): List<Method>? =
        hook(module, MethodHooks.discover(bridge, classLoader, TAG, LABEL, targets))

    /** Cache-hit path: hook the previously discovered methods directly. */
    fun installCached(module: XposedInterface, methods: List<Method>): Boolean =
        hook(module, methods) != null

    private fun hook(module: XposedInterface, methods: List<Method>): List<Method>? =
        MethodHooks.hookAll(module, TAG, LABEL, methods, HideHook)

    /**
     * While the toggle is on, skip addStoriesAdapter entirely — the tray
     * adapter never lands in the feed's builder (mod: return null).
     * The return type is an object, so no primitive coercion is needed.
     */
    private object HideHook : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!Settings.getBoolean(Settings.STORIES_HIDE_TRAY, false)) {
                return chain.proceed()
            }
            L.i(TAG, "HIDE stories tray adapter (mod: hideTagStory)")
            return null
        }
    }
}
