package tn.loukious.facebookappadsremover.hooks

import android.app.Activity
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Back on the News Feed leaves Facebook at once.
 *
 * Facebook's own Back on the feed scrolls to the top and refreshes, and only
 * at the top lets the press leave the app. With the switch on the first press
 * puts Facebook in the background, the way its own last press does, and the
 * feed stays where it was.
 *
 * NewsFeedFragment.onBackPressed first offers the press to whatever is open
 * above the feed and only then asks itself `isAtTop()` to choose what to do.
 * At that point the hook tries to background the task. If Android accepts
 * the move, the hook suppresses the rest of the feed's Back handling:
 *
 * - `isAtTop()` answers no, which takes the "scroll up" branch, not the
 *   "refresh and ask again" one;
 * - `scrollToTop()` does nothing;
 * - the refresh "because of the Back button" that follows the scroll does
 *   nothing, whether the fragment starts it or its data controller does.
 *
 * When `FEED_AUTO_REFRESH_BLOCK` is on (even with `FEED_BACK_EXITS` off),
 * the `BACK_BUTTON_MANUAL` refresh is also skipped so pressing Back does not
 * reload the feed.
 *
 * Nothing obfuscated is named. The fragment is recognised when it is created,
 * by the original class name Facebook's build leaves in every class
 * (`__redex_internal_original_name`); `onBackPressed`, `isAtTop` and
 * `scrollToTop` are interface methods and keep their names; the refresh is
 * found by its shape.
 */
object BackExitHook {
    private const val TAG = "FBAR.Back"
    private const val FRAGMENT = "androidx.fragment.app.Fragment"
    private const val ORIGINAL_NAME = "__redex_internal_original_name"
    private const val FEED = "NewsFeedFragment"
    private const val BACK_REASON = "BACK_BUTTON_MANUAL"

    fun install(module: XposedInterface, classLoader: ClassLoader): Boolean {
        val fragment = runCatching { classLoader.loadClass(FRAGMENT) }.getOrNull() ?: return false
        val created = Created(module)
        var hooked = false
        for (constructor in fragment.declaredConstructors) {
            runCatching {
                module.hook(constructor).intercept(created)
                hooked = true
            }.onFailure { L.w(TAG, "fragment constructor not hooked", it) }
        }
        if (hooked) L.i(TAG, "waiting for the News Feed fragment")
        return hooked
    }

    /** Fragment(): the first fragment of each class is checked for being the feed. */
    private class Created(private val module: XposedInterface) : Hooker {
        private val seen = ConcurrentHashMap.newKeySet<Class<*>>()

        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val cls = chain.thisObject?.javaClass ?: return result
            if (seen.add(cls) && isFeed(cls)) hookFeed(module, cls)
            return result
        }
    }

    internal fun isFeed(cls: Class<*>): Boolean = runCatching {
        val field = cls.getDeclaredField(ORIGINAL_NAME)
        Modifier.isStatic(field.modifiers) && field.apply { isAccessible = true }.get(null) == FEED
    }.getOrDefault(false)

    private fun hookFeed(module: XposedInterface, cls: Class<*>) {
        val back = own(cls, "onBackPressed", java.lang.Boolean.TYPE)
        val atTop = own(cls, "isAtTop", java.lang.Boolean.TYPE)
        val scroll = own(cls, "scrollToTop", java.lang.Void.TYPE)
        val refreshes = cls.declaredMethods.filter { isRefresh(it, cls) }
        if (back == null || atTop == null || scroll == null) {
            L.w(
                TAG,
                "${cls.name}: onBackPressed=${back != null} isAtTop=${atTop != null} " +
                    "scrollToTop=${scroll != null} refresh=${refreshes.size}, not hooked",
            )
            return
        }
        val hooks = FeedHooks()
        val handles = mutableListOf<XposedInterface.HookHandle>()
        val byReason = refreshes + controllerRefreshes(cls, refreshes)
        try {
            handles += module.hook(atTop).intercept(hooks::isAtTop)
            handles += module.hook(scroll).intercept(hooks::scrollToTop)
            byReason.forEach { handles += module.hook(it).intercept(hooks::refresh) }
            handles += module.hook(back).intercept(hooks::onBackPressed)
        } catch (failure: Throwable) {
            handles.asReversed().forEach { handle ->
                runCatching { handle.unhook() }
                    .onFailure { L.w(TAG, "could not remove partial Back hook", it) }
            }
            L.w(TAG, "feed Back not hooked", failure)
            return
        }
        if (refreshes.isEmpty()) L.w(TAG, "${cls.name}: refresh not found, Back may still refresh the feed")
        // Compiled code can inline the small callees into onBackPressed.
        if (!runCatching { module.deoptimize(back) }.getOrDefault(false)) {
            L.w(TAG, "onBackPressed not deoptimized")
        }
        L.i(TAG, "hooked ${cls.name}: onBackPressed, isAtTop, scrollToTop, ${byReason.size} refresh")
    }

    private fun own(cls: Class<*>, name: String, returns: Class<*>): Method? = cls.declaredMethods.singleOrNull {
        it.name == name && it.parameterCount == 0 && it.returnType == returns && !Modifier.isStatic(it.modifiers)
    }

    /**
     * `static void (reason: Enum, fragment)`: the feed's "refresh, because ...".
     * The reason type is the enum that has the Back button among its reasons.
     */
    internal fun isRefresh(method: Method, cls: Class<*>): Boolean {
        if (!Modifier.isStatic(method.modifiers) || method.returnType != java.lang.Void.TYPE) return false
        val params = method.parameterTypes
        return params.size == 2 && params[1] == cls && params[0].enumConstants.orEmpty().any(::isBackReason)
    }

    internal fun isBackReason(reason: Any?): Boolean = (reason as? Enum<*>)?.name == BACK_REASON

    /**
     * The same refresh one level down. The fragment hands out its data
     * controller through a static `(fragment)` accessor, and the controller's
     * methods that start with the same reason type are what a "press again to
     * exit" Back calls directly, past the fragment's own method.
     */
    internal fun controllerRefreshes(cls: Class<*>, refreshes: List<Method>): List<Method> {
        val reasons = refreshes.map { it.parameterTypes[0] }.toSet()
        return cls.declaredMethods.asSequence()
            .filter { Modifier.isStatic(it.modifiers) && it.parameterTypes.contentEquals(arrayOf(cls)) }
            .map { it.returnType }
            .filter { !it.isPrimitive && it != cls && it.classLoader === cls.classLoader }
            .distinct()
            .flatMap { owner -> owner.declaredMethods.asSequence() }
            .filter { it.returnType == java.lang.Void.TYPE && it.parameterTypes.firstOrNull() in reasons }
            .toList()
    }

    private class Press(val fragment: Any) {
        var movedToBack: Boolean? = null
    }

    private class FeedHooks {
        private val press = ThreadLocal<Press>()

        // Facebook can post the manual Back refresh to run after onBackPressed
        // returns. Keep the last decision until this feed handles another Back.
        @Volatile private var lastPressMovedToBack = false

        fun onBackPressed(chain: XposedInterface.Chain): Any? {
            if (press.get() != null) return chain.proceed()
            lastPressMovedToBack = false
            if (!Settings.getBoolean(Settings.FEED_BACK_EXITS, false)) return chain.proceed()
            val fragment = chain.thisObject ?: return chain.proceed()
            val mine = Press(fragment)
            press.set(mine)
            val result = try {
                chain.proceed()
            } finally {
                press.remove()
            }
            return if (mine.movedToBack == true) true else result
        }

        fun isAtTop(chain: XposedInterface.Chain): Any? {
            val mine = press.get() ?: return chain.proceed()
            if (chain.thisObject !== mine.fragment) return chain.proceed()
            if (mine.movedToBack == null) {
                // Set the initial decision before calling out to the activity.
                mine.movedToBack = false
                val moved = runCatching { activityOf(mine.fragment)?.moveTaskToBack(true) == true }
                    .onFailure { L.w(TAG, "could not move the feed task to the background", it) }
                    .getOrDefault(false)
                mine.movedToBack = moved
                lastPressMovedToBack = moved
                if (moved) L.i(TAG, "Back on the feed: leaving")
            }
            return if (mine.movedToBack == true) false else chain.proceed()
        }

        fun scrollToTop(chain: XposedInterface.Chain): Any? {
            val mine = press.get()
            if (mine?.movedToBack == true && chain.thisObject === mine.fragment) return null
            return chain.proceed()
        }

        fun refresh(chain: XposedInterface.Chain): Any? {
            if (!isBackReason(chain.args.firstOrNull())) return chain.proceed()
            val blockAutoRefresh = Settings.getBoolean(Settings.FEED_AUTO_REFRESH_BLOCK, false)
            val current = press.get()
            val moved = if (current == null) lastPressMovedToBack else current.movedToBack == true
            val backExitBlock = moved && Settings.getBoolean(Settings.FEED_BACK_EXITS, false)
            if (!blockAutoRefresh && !backExitBlock) {
                return chain.proceed()
            }
            L.i(TAG, "Back refresh skipped: ${chain.executable.declaringClass.name}.${chain.executable.name}")
            return null
        }
    }

    private fun activityOf(fragment: Any?): Activity? = runCatching {
        var cls: Class<*>? = fragment?.javaClass
        while (cls != null && cls.name != FRAGMENT) cls = cls.superclass
        cls?.getMethod("getActivity")?.invoke(fragment) as? Activity
    }.getOrNull()
}
