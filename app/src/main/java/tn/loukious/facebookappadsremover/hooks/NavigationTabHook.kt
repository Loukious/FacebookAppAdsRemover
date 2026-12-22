package tn.loukious.facebookappadsremover.hooks

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.Optional
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hide *buttons* and skip hidden tabs on horizontal swipes, while keeping
 * Facebook's TabTag/navigation config and ViewPager destinations intact so
 * menu/search/deep links can still open these pages.
 *
 * Primary FB 580+ path: named TabBarContainerLayout.onChildViewAdded(View,View)
 * (a ViewGroup.OnHierarchyChangeListener) receives each icon BEFORE first
 * layout/draw. Icon has one long tab identifier (TabTag.A03). No dependency
 * on obfuscated `X.27i`/`A0E` names or fixed tab positions.
 *
 * Swipe guard: observes NavigationConfig (and falls back to the tab bar) for
 * the exact ViewPager page order, then intercepts ViewPager.setCurrentItemInternal
 * only while TabBarViewPager.onTouchEvent is active so sideways swipes skip
 * disabled tabs while programmatic navigation (Menu/Search/deep links) still works.
 *
 * Fallback: a bounded Android LinearLayout.onMeasure observer recognizes the
 * actual top/bottom Home tab bar by *all* its sibling accessibility labels.
 * The fallback cannot touch a Reels post, Marketplace menu shortcut, Games
 * content or a non-divisible Litho host simply because it mentions the name.
 */
object NavigationTabHook {
    private const val TAG = "FBAR.NavTabs"
    private const val TAB_BAR_CLASS = "com.facebook.navigation.tabbar.ui.TabBarContainerLayout"
    private const val TAB_PAGER_CLASS = "com.facebook.navigation.viewpager.TabBarViewPager"
    private const val NAV_CONFIG_CLASS = "com.facebook.navigation.tabbar.state.model.NavigationConfig"
    private const val VIEW_PAGER_CLASS = "androidx.viewpager.widget.ViewPager"

    private data class OriginalVisibility(
        val destination: NavigationTabPolicy.Destination,
        val value: Int,
    )

    private data class Enabled(val reels: Boolean, val marketplace: Boolean, val games: Boolean) {
        val any get() = reels || marketplace || games
        fun hide(destination: NavigationTabPolicy.Destination) =
            NavigationTabPolicy.hide(destination, reels, marketplace, games)
    }

    private val hidden = Collections.synchronizedMap(WeakHashMap<View, OriginalVisibility>())
    private val settingsLongPressArmed = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val armingSettingsTrigger = ThreadLocal<Boolean>()
    private val tabIdFields = ConcurrentHashMap<Class<*>, Optional<Field>>()
    private val hides = AtomicInteger()
    private val nativeLayouts = AtomicInteger()
    private val swipeSkips = AtomicInteger()
    private val lastPagerPage = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val swipeStartPage = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val activeTouchSwipe = ThreadLocal<View>()
    @Volatile private var tabPagerClass: Class<*>? = null
    @Volatile private var navConfigListField: Field? = null
    @Volatile private var smoothScrollArgIndex: Int = -1
    @Volatile private var configDestinations: List<NavigationTabPolicy.Destination?> = emptyList()
    @Volatile private var barDestinations: List<NavigationTabPolicy.Destination?> = emptyList()
    @Volatile private var frameworkInstalled = false
    @Volatile private var nativeInstalled = false
    @Volatile private var pagerSwipeInstalled = false

    private val HEADER_MENU_DESCRIPTIONS = setOf("facebook logo")
    private val settingsLongClickListener = View.OnLongClickListener { view ->
        L.i(TAG, "settings long-press triggered on ${view.contentDescription ?: view.javaClass.simpleName}")
        EmbeddedSettings.open(view.context)
    }

    private fun enabled() = Enabled(
        reels = Settings.getBoolean(Settings.NAV_HIDE_REELS_TAB, false),
        marketplace = Settings.getBoolean(Settings.NAV_HIDE_MARKETPLACE_TAB, false),
        games = Settings.getBoolean(Settings.NAV_HIDE_GAMES_TAB, false),
    )

    @Synchronized
    fun installFramework(module: XposedInterface): Boolean {
        if (frameworkInstalled) return true
        var installed = 0
        runCatching {
            val method = LinearLayout::class.java.getDeclaredMethod(
                "onMeasure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )
            method.isAccessible = true
            module.hook(method).intercept(MeasureHooker)
            installed++
        }.onFailure { L.w(TAG, "measure fallback unavailable", it) }
        runCatching {
            module.hook(View::class.java.getDeclaredMethod(
                "setContentDescription", CharSequence::class.java,
            )).intercept(DescriptionHooker)
            installed++
        }.onFailure { L.w(TAG, "semantic-label fallback unavailable", it) }
        runCatching {
            module.hook(View::class.java.getDeclaredMethod(
                "setOnLongClickListener", View.OnLongClickListener::class.java,
            )).intercept(PreserveLongClickHooker)
            installed++
        }.onFailure { L.w(TAG, "long-click preservation hook unavailable", it) }
        runCatching {
            module.hook(View::class.java.getDeclaredMethod(
                "setLongClickable", Boolean::class.javaPrimitiveType,
            )).intercept(PreserveLongClickableHooker)
            installed++
        }.onFailure { L.w(TAG, "long-clickable preservation hook unavailable", it) }
        runCatching {
            module.hook(View::class.java.getDeclaredMethod(
                "performLongClick", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            )).intercept(PerformLongClickHooker)
            installed++
        }.onFailure { L.w(TAG, "performLongClick hook unavailable", it) }
        frameworkInstalled = installed > 0
        L.i(TAG, "navigation tab fallback: $installed framework hooks")
        return frameworkInstalled
    }

    /** Stable class resolved on the existing secondary-DEX retry cadence. */
    @Synchronized
    fun installNative(module: XposedInterface, classLoader: ClassLoader): Boolean {
        if (nativeInstalled) return true
        val owner = runCatching {
            Class.forName(TAB_BAR_CLASS, false, classLoader)
        }.getOrNull() ?: return false
        val callback = runCatching {
            owner.getDeclaredMethod("onChildViewAdded", View::class.java, View::class.java)
        }.getOrNull()
        val layout = runCatching {
            owner.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        if (callback == null && layout == null) return false
        var installed = 0
        callback?.let { method -> runCatching {
            method.isAccessible = true
            module.hook(method).intercept(TabAddedHooker)
            installed++
            L.i(TAG, "pre-render nav icon hook: ${owner.name}.${method.name}")
        }.onFailure { L.w(TAG, "tab-added hook failed", it) } }
        layout?.let { method -> runCatching {
            method.isAccessible = true
            module.hook(method).intercept(TabLayoutHooker)
            installed++
            L.i(TAG, "pre-draw nav bar layout hook: ${owner.name}.${method.name}")
        }.onFailure { L.w(TAG, "tab layout hook failed", it) } }
        nativeInstalled = installed > 0
        if (nativeInstalled) {
            installPagerSwipeHooks(module, classLoader)
            val options = enabled()
            L.i(TAG, "nav prefs: reels=${options.reels} marketplace=${options.marketplace} " +
                "games=${options.games}")
        }
        return nativeInstalled
    }

    private fun installPagerSwipeHooks(module: XposedInterface, classLoader: ClassLoader) {
        if (pagerSwipeInstalled) return
        val pagerCls = runCatching {
            Class.forName(TAB_PAGER_CLASS, false, classLoader)
        }.getOrNull() ?: return
        val viewPagerCls = runCatching {
            Class.forName(VIEW_PAGER_CLASS, false, classLoader)
        }.getOrNull() ?: return
        tabPagerClass = pagerCls

        // Observe NavigationConfig constructors to capture exact ViewPager page order (including RTL).
        runCatching {
            val navConfigCls = Class.forName(NAV_CONFIG_CLASS, false, classLoader)
            val listField = navConfigCls.declaredFields.singleOrNull {
                !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type)
            }
            if (listField != null) {
                listField.isAccessible = true
                navConfigListField = listField
                var ctors = 0
                for (ctor in navConfigCls.declaredConstructors) {
                    runCatching {
                        ctor.isAccessible = true
                        module.hook(ctor).intercept(NavConfigCtorHooker)
                        ctors++
                    }
                }
                if (ctors > 0) L.i(TAG, "nav config observer: $ctors constructors")
            }
        }.onFailure { L.w(TAG, "nav config observer unavailable", it) }

        val setCurrentItemInternal = findSetCurrentItemInternal(viewPagerCls)
        if (setCurrentItemInternal == null) {
            L.w(TAG, "ViewPager.setCurrentItemInternal not found; swipe guard disabled")
            return
        }

        var installed = 0
        runCatching {
            val interceptMethod = runCatching {
                pagerCls.getDeclaredMethod("onInterceptTouchEvent", MotionEvent::class.java)
            }.getOrElse {
                viewPagerCls.getDeclaredMethod("onInterceptTouchEvent", MotionEvent::class.java)
            }
            interceptMethod.isAccessible = true
            module.hook(interceptMethod).intercept(PagerInterceptTouchHooker)
            installed++
        }.onFailure { L.w(TAG, "pager onInterceptTouchEvent hook failed", it) }

        runCatching {
            val touchMethod = viewPagerCls.getDeclaredMethod("onTouchEvent", MotionEvent::class.java)
            touchMethod.isAccessible = true
            module.hook(touchMethod).intercept(PagerTouchHooker)
            installed++
        }.onFailure { L.w(TAG, "pager onTouchEvent hook failed", it) }

        runCatching {
            setCurrentItemInternal.isAccessible = true
            module.hook(setCurrentItemInternal).intercept(PagerSetCurrentItemHooker)
            installed++
            L.i(TAG, "pager swipe guard: ${viewPagerCls.name}.${setCurrentItemInternal.name} " +
                "(smoothArg=$smoothScrollArgIndex)")
        }.onFailure { L.w(TAG, "pager setCurrentItemInternal hook failed", it) }

        pagerSwipeInstalled = installed >= 2
    }

    /**
     * Structurally locates ViewPager.setCurrentItemInternal (the unique non-private
     * 4-arg void method taking item, velocity, smoothScroll, always in either
     * R8-reordered (I,I,Z,Z) or standard AndroidX (I,Z,Z,I) order).
     */
    private fun findSetCurrentItemInternal(viewPagerCls: Class<*>): Method? {
        val intType = Int::class.javaPrimitiveType
        val boolType = Boolean::class.javaPrimitiveType
        val candidates = viewPagerCls.declaredMethods.filter { method ->
            !Modifier.isStatic(method.modifiers) &&
                !Modifier.isPrivate(method.modifiers) &&
                method.returnType == Void.TYPE &&
                method.parameterCount == 4 && (
                (method.parameterTypes[0] == intType &&
                    method.parameterTypes[1] == intType &&
                    method.parameterTypes[2] == boolType &&
                    method.parameterTypes[3] == boolType) ||
                    (method.parameterTypes[0] == intType &&
                        method.parameterTypes[1] == boolType &&
                        method.parameterTypes[2] == boolType &&
                        method.parameterTypes[3] == intType)
                )
        }
        val method = candidates.singleOrNull() ?: return null
        smoothScrollArgIndex = if (method.parameterTypes[1] == boolType) 1 else 2
        return method
    }

    private fun isTabBarViewPager(obj: Any?): Boolean {
        if (obj == null) return false
        val cls = tabPagerClass
        return if (cls != null) cls.isInstance(obj) else obj.javaClass.name == TAB_PAGER_CLASS
    }

    private fun currentPageOf(pager: View): Int {
        lastPagerPage[pager]?.let { return it }
        val width = pager.width
        return if (width > 0) (pager.scrollX.toFloat() / width).roundToInt().coerceAtLeast(0) else 0
    }

    private fun resolvePagerDestinations(): List<NavigationTabPolicy.Destination?> {
        val fromConfig = configDestinations
        val fromBar = barDestinations
        if (fromConfig.isNotEmpty() && (fromBar.isEmpty() || fromConfig.size == fromBar.size)) {
            return fromConfig
        }
        return fromBar
    }

    private fun updateBarDestinations(
        bar: ViewGroup,
        destinations: List<NavigationTabPolicy.Destination?>,
    ) {
        if (destinations.size !in 3..8) return
        val ordered = if (bar.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            destinations.asReversed()
        } else {
            destinations
        }
        barDestinations = ordered
    }

    private object NavConfigCtorHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val instance = chain.thisObject ?: return result
            val field = navConfigListField ?: return result
            val list = runCatching { field.get(instance) as? List<*> }.getOrNull() ?: return result
            if (list.size !in 3..8) return result
            val resolved = list.map { entry -> entry?.let(::tabId)?.let(NavigationTabPolicy::fromId) }
            if (resolved.any { it != null }) {
                configDestinations = resolved
            }
            return result
        }
    }

    private object PagerInterceptTouchHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val pager = chain.thisObject as? View
            val event = chain.args.firstOrNull() as? MotionEvent
            if (pager != null && event != null &&
                event.actionMasked == MotionEvent.ACTION_DOWN &&
                isTabBarViewPager(pager)
            ) {
                swipeStartPage[pager] = currentPageOf(pager)
            }
            return chain.proceed()
        }
    }

    private object PagerTouchHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val pager = chain.thisObject as? View
            if (pager == null || !isTabBarViewPager(pager)) return chain.proceed()
            val event = chain.args.firstOrNull() as? MotionEvent
            val action = event?.actionMasked ?: -1
            if (action == MotionEvent.ACTION_DOWN || swipeStartPage[pager] == null) {
                swipeStartPage[pager] = currentPageOf(pager)
            }
            val previous = activeTouchSwipe.get()
            activeTouchSwipe.set(pager)
            return try {
                chain.proceed()
            } finally {
                if (previous != null) activeTouchSwipe.set(previous) else activeTouchSwipe.remove()
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    swipeStartPage.remove(pager)
                }
            }
        }
    }

    private object PagerSetCurrentItemHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val pager = chain.thisObject as? View
            if (pager == null || !isTabBarViewPager(pager)) return chain.proceed()
            val requested = chain.args.firstOrNull() as? Int ?: return chain.proceed()
            if (activeTouchSwipe.get() === pager) {
                val options = enabled()
                val destinations = resolvePagerDestinations()
                if (options.any && destinations.isNotEmpty()) {
                    val start = swipeStartPage[pager] ?: currentPageOf(pager)
                    val resolved = NavigationTabPolicy.resolveSwipeTarget(
                        currentPage = start,
                        requestedPage = requested,
                        destinations = destinations,
                        hideReels = options.reels,
                        hideMarketplace = options.marketplace,
                        hideGames = options.games,
                    )
                    if (resolved != requested) {
                        val newArgs = chain.args.toTypedArray()
                        newArgs[0] = resolved
                        val smoothIdx = smoothScrollArgIndex
                        if (abs(resolved - start) > 1 &&
                            smoothIdx in newArgs.indices &&
                            newArgs[smoothIdx] is Boolean
                        ) {
                            newArgs[smoothIdx] = false
                        }
                        lastPagerPage[pager] = resolved
                        val count = swipeSkips.incrementAndGet()
                        if (count <= 12 || count % 50 == 0) {
                            L.i(TAG, "skipped hidden tab on swipe: start=$start " +
                                "requested=$requested -> resolved=$resolved total=$count")
                        }
                        return chain.proceed(newArgs)
                    }
                }
            }
            lastPagerPage[pager] = requested
            return chain.proceed()
        }
    }

    /** Handles tabs restored/reused by Facebook without onChildViewAdded. */
    private object TabLayoutHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val bar = chain.thisObject as? ViewGroup ?: return result
            if (bar.childCount !in 3..8) return result
            val options = enabled()
            if (!options.any && !hasHiddenChild(bar)) return result
            val count = nativeLayouts.incrementAndGet()
            var resolved = 0
            val destinations = ArrayList<NavigationTabPolicy.Destination?>(bar.childCount)
            for (index in 0 until bar.childCount) {
                val child = bar.getChildAt(index)
                val destination = tabId(child)?.let(NavigationTabPolicy::fromId)
                destinations.add(destination)
                if (destination != null) {
                    resolved++
                    setHidden(child, destination, options, "native-layout")
                }
            }
            if (resolved > 0) updateBarDestinations(bar, destinations)
            if (count <= 3 || count % 100 == 0) {
                L.i(TAG, "native layout: children=${bar.childCount} knownTabs=$resolved " +
                    "reels=${options.reels} marketplace=${options.marketplace} games=${options.games}")
            }
            return result
        }
    }

    private fun armSettingsTrigger(view: View, source: String) {
        val isNew = settingsLongPressArmed.put(view, true) == null
        runCatching {
            armingSettingsTrigger.set(true)
            try {
                view.isLongClickable = true
                view.setOnLongClickListener(settingsLongClickListener)
            } finally {
                armingSettingsTrigger.remove()
            }
            if (isNew) L.i(TAG, "settings long-press trigger armed ($source)")
        }.onFailure { L.w(TAG, "failed to arm settings trigger ($source)", it) }
    }

    private fun isSettingsTriggerView(view: View): Boolean {
        if (settingsLongPressArmed.containsKey(view)) return true
        val desc = view.contentDescription?.toString()?.trim()?.lowercase() ?: return false
        return desc in HEADER_MENU_DESCRIPTIONS
    }

    /** Prevents Facebook from clearing/overwriting our long-click listener after we arm it. */
    private object PreserveLongClickHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (armingSettingsTrigger.get() == true) return chain.proceed()
            val view = chain.thisObject as? View ?: return chain.proceed()
            if (isSettingsTriggerView(view)) {
                settingsLongPressArmed[view] = true
                armingSettingsTrigger.set(true)
                try {
                    view.isLongClickable = true
                } finally {
                    armingSettingsTrigger.remove()
                }
                return chain.proceed(arrayOf(settingsLongClickListener))
            }
            return chain.proceed()
        }
    }

    /** Prevents Facebook from resetting longClickable=false on our trigger views. */
    private object PreserveLongClickableHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (armingSettingsTrigger.get() == true) return chain.proceed()
            val view = chain.thisObject as? View ?: return chain.proceed()
            if (chain.args.firstOrNull() == false && isSettingsTriggerView(view)) {
                return chain.proceed(arrayOf(true))
            }
            return chain.proceed()
        }
    }

    /** Catches long-presses on trigger views even if Facebook bypassed the listener field. */
    private object PerformLongClickHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val view = chain.thisObject as? View
            if (view != null && isSettingsTriggerView(view)) {
                L.i(TAG, "settings performLongClick intercepted on ${view.contentDescription ?: view.javaClass.simpleName}")
                if (EmbeddedSettings.open(view.context)) return true
            }
            return chain.proceed()
        }
    }

    private object TabAddedHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            // Facebook must assign its own selection/context before we hide
            // the icon. The hierarchy callback still precedes first draw.
            val result = chain.proceed()
            val child = chain.args.getOrNull(1) as? View ?: return result
            val options = enabled()
            if (!options.any) return result
            val destination = tabId(child)?.let(NavigationTabPolicy::fromId)
                ?: return result
            setHidden(child, destination, options, "native")
            return result
        }
    }

    private fun tabId(target: Any): Long? {
        val cls = target.javaClass
        val field = tabIdFields.computeIfAbsent(cls) { type ->
            var current: Class<*>? = type
            var resolved: Field? = null
            while (current != null &&
                current != View::class.java &&
                current != Any::class.java &&
                resolved == null
            ) {
                val fields = current.declaredFields.filter {
                    it.type == Long::class.javaPrimitiveType &&
                        !Modifier.isStatic(it.modifiers)
                }
                if (fields.size == 1) resolved = fields.single()
                else if (fields.size > 1) break // Ambiguous; don't guess.
                current = current.superclass
            }
            resolved?.let { runCatching { it.isAccessible = true } }
            Optional.ofNullable(resolved)
        }.orElse(null) ?: return null
        return runCatching { field.getLong(target) }.getOrNull()
    }

    private object MeasureHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val layout = chain.thisObject as? LinearLayout ?: return chain.proceed()
            if (layout.childCount !in 3..8) return chain.proceed()
            val options = enabled()
            if (!options.any && !hasHiddenChild(layout)) return chain.proceed()
            reconcile(layout, options)
            return chain.proceed()
        }
    }

    private object DescriptionHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val view = chain.thisObject as? View ?: return result
            val description = view.contentDescription?.toString()?.trim() ?: return result
            // Long-pressing the Facebook logo in the top header opens module settings.
            if (description.lowercase() in HEADER_MENU_DESCRIPTIONS) {
                armSettingsTrigger(view, "header:$description")
            }
            // Only navigation-specific labels can trigger a parent scan. This
            // avoids walking the actual feed on every description assignment.
            if (NavigationTabPolicy.parse(description) == null) return result
            val layout = view.parent as? LinearLayout ?: return result
            if (layout.childCount in 3..8) reconcile(layout, enabled())
            return result
        }
    }

    private fun hasHiddenChild(layout: ViewGroup): Boolean {
        for (index in 0 until layout.childCount) {
            if (hidden.containsKey(layout.getChildAt(index))) return true
        }
        return false
    }

    private fun reconcile(layout: LinearLayout, options: Enabled) {
        val count = layout.childCount
        if (count !in 3..8) return
        val children = (0 until count).map(layout::getChildAt)
        val destinations = NavigationTabPolicy.identify(
            children.map { it.contentDescription?.toString() },
        ) ?: return
        updateBarDestinations(layout, destinations)
        for (index in children.indices) {
            setHidden(children[index], destinations[index], options, "semantic")
        }
    }

    private fun setHidden(
        view: View,
        destination: NavigationTabPolicy.Destination,
        options: Enabled,
        path: String,
    ) {
        val previous = hidden[view]
        if (!options.hide(destination)) {
            if (previous != null) {
                hidden.remove(view)
                view.visibility = previous.value
                L.i(TAG, "restored tab=${previous.destination} path=$path")
            }
            return
        }
        if (previous != null && previous.destination != destination) {
            // Facebook reused a View for a different tab. Restore first so
            // a change of identity doesn't leave the wrong destination gone.
            hidden.remove(view)
            view.visibility = previous.value
        }
        if (hidden[view] == null) {
            if (view.visibility == View.GONE) return // FB already owns this GONE.
            hidden[view] = OriginalVisibility(destination, view.visibility)
            val count = hides.incrementAndGet()
            if (count <= 12 || count % 50 == 0) {
                L.i(TAG, "hidden tab=$destination path=$path total=$count")
            }
        }
        if (view.visibility != View.GONE) view.visibility = View.GONE
    }
}
