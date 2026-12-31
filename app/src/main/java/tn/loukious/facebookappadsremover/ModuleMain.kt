package tn.loukious.facebookappadsremover

import android.app.Application
import android.content.Context
import tn.loukious.facebookappadsremover.core.AdTargets
import tn.loukious.facebookappadsremover.core.Discovery
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.MethodCache
import tn.loukious.facebookappadsremover.core.ProbeTargets
import tn.loukious.facebookappadsremover.core.Settings
import tn.loukious.facebookappadsremover.core.SessionBackup
import tn.loukious.facebookappadsremover.hooks.AccountHook
import tn.loukious.facebookappadsremover.hooks.ActiveStatusHook
import tn.loukious.facebookappadsremover.hooks.ActivityListHook
import tn.loukious.facebookappadsremover.hooks.AdFilterHook
import tn.loukious.facebookappadsremover.hooks.MenuHideHook
import tn.loukious.facebookappadsremover.hooks.MenuResponseHook
import tn.loukious.facebookappadsremover.hooks.AdsOptOutHook
import tn.loukious.facebookappadsremover.hooks.AmoledThemeHook
import tn.loukious.facebookappadsremover.hooks.AutoRefreshHook
import tn.loukious.facebookappadsremover.hooks.BackExitHook
import tn.loukious.facebookappadsremover.hooks.BackgroundPlaybackHook
import tn.loukious.facebookappadsremover.hooks.BuiltInMessengerHook
import tn.loukious.facebookappadsremover.hooks.ChatMediaHook
import tn.loukious.facebookappadsremover.hooks.ChatPrivacyHook
import tn.loukious.facebookappadsremover.hooks.ChatViewOnceHook
import tn.loukious.facebookappadsremover.hooks.ChatVoiceSaveHook
import tn.loukious.facebookappadsremover.hooks.CleanUrlHook
import tn.loukious.facebookappadsremover.hooks.CopiedLinksHook
import tn.loukious.facebookappadsremover.hooks.ExternalBrowserHook
import tn.loukious.facebookappadsremover.hooks.ContextualDownloadHook
import tn.loukious.facebookappadsremover.hooks.DownloadHook
import tn.loukious.facebookappadsremover.hooks.DarkModeHook
import tn.loukious.facebookappadsremover.hooks.EmbeddedSettings
import tn.loukious.facebookappadsremover.hooks.FeedFilterDiagnostics
import tn.loukious.facebookappadsremover.hooks.FeedGuardHook
import tn.loukious.facebookappadsremover.hooks.GameAdsHook
import tn.loukious.facebookappadsremover.hooks.HdrHook
import tn.loukious.facebookappadsremover.hooks.HideSeenStoryHook
import tn.loukious.facebookappadsremover.hooks.InternalMenu
import tn.loukious.facebookappadsremover.hooks.MarketplaceAdsHook
import tn.loukious.facebookappadsremover.hooks.NewsfeedFilterHook
import tn.loukious.facebookappadsremover.hooks.NavigationTabHook
import tn.loukious.facebookappadsremover.hooks.PrivacyHook
import tn.loukious.facebookappadsremover.hooks.ProfilePostsHook
import tn.loukious.facebookappadsremover.hooks.RawUploadHook
import tn.loukious.facebookappadsremover.hooks.RestartPrompt
import tn.loukious.facebookappadsremover.hooks.SharedPermissionNames
import tn.loukious.facebookappadsremover.hooks.SignatureBypass
import tn.loukious.facebookappadsremover.hooks.StoryFeedViewerHook
import tn.loukious.facebookappadsremover.hooks.StoriesTrayHook
import tn.loukious.facebookappadsremover.hooks.TelemetryHook
import tn.loukious.facebookappadsremover.hooks.VideoColorRangeHook
import tn.loukious.facebookappadsremover.hooks.VideoResumeHook
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import org.luckypray.dexkit.DexKitBridge
import tn.loukious.facebookappadsremover.core.ProcessFilter
import java.io.File
import java.lang.reflect.Method
import kotlin.concurrent.thread

/**
 * Modern (libxposed API) module entry point.
 *
 * Rewrite of the original mod as a standalone LSPosed module targeting stock
 * com.facebook.katana.
 *
 * Facebook ships nearly all of its code in secondary dex archives that are
 * superpack-compressed inside the APK and only extracted/loaded at runtime
 * (data/dex/z-*.zip → split classloaders). Consequences:
 *
 *  1. onPackageReady fires BEFORE the secondary dex classloaders exist, so
 *     nothing beyond the bootstrap dex is hookable there.
 *  2. The secondary dex classes keep their real com.facebook.* names (only
 *     the bootstrap dex is name-obfuscated), so once the app is created we
 *     can resolve stable classes directly.
 *
 * Therefore: hook FacebookApplication.onCreate (its concrete class name
 * survives in the bootstrap dex) and run discovery after it completes.
 */
class ModuleMain : XposedModule() {

    companion object {
        const val TAG = "FacebookAppAdsRemover"
        const val FACEBOOK_PACKAGE = "com.facebook.katana"
        private const val APP_CLASS = "com.facebook.katana.app.FacebookApplication"

        /** Class-map key of the newsfeed filter's Runnable. */
        private const val FEED_RUNNABLE_KEY = "feed.processNewStories"

        /** Class-map values for "anchor not found on this build" and "see the method map". */
        private const val ABSENT = "absent"
        private const val CACHED = "cached"

        /** Class-map key of [EXTRA_TARGETS]; their methods are in the method map under their own keys. */
        private const val EXTRAS_KEY = "extras"
        private val EXTRA_TARGETS =
            ActiveStatusHook.targets + TelemetryHook.targets + RawUploadHook.targets + ProfilePostsHook.targets

        /** The same for chats. They come first: until then, chats open in the Messenger app. */
        private val CHAT_TARGETS =
            ChatPrivacyHook.targets + ChatMediaHook.targets + ChatVoiceSaveHook.targets + ChatViewOnceHook.targets +
                BuiltInMessengerHook.targets

        /** Class-map entries a complete discovery snapshot always has. */
        private val REQUIRED_CACHE_KEYS = listOf(
            FEED_RUNNABLE_KEY,
            AdsOptOutHook.CACHE_KEY,
            DownloadHook.CACHE_KEY,
            DownloadHook.MEDIA_CACHE_KEY,
            ContextualDownloadHook.STORY_CACHE_KEY,
            ContextualDownloadHook.REEL_CACHE_KEY,
            StoryFeedViewerHook.CACHE_KEY,
            HideSeenStoryHook.CACHE_KEY,
            DarkModeHook.CACHE_KEY,
            AmoledThemeHook.CACHE_KEY,
            AutoRefreshHook.CACHE_KEY,
            StoriesTrayHook.CACHE_KEY,
            VideoResumeHook.CACHE_KEY,
            VideoResumeHook.POSITION_CACHE_KEY,
            BackgroundPlaybackHook.CACHE_KEY,
            BackgroundPlaybackHook.PAUSE_CACHE_KEY,
            MarketplaceAdsHook.CACHE_KEY,
            GameAdsHook.CACHE_KEY,
            FeedGuardHook.CACHE_KEY,
            EXTRAS_KEY,
        )
    }

    private var processName: String? = null
    private var hostPackageName: String = FACEBOOK_PACKAGE
    private val isMainProcess get() = processName == hostPackageName

    /** False in background processes, which only get [beforeAppCreate]. */
    private var uiProcess = true

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        L.module = this
        processName = param.processName
        L.i(TAG, "Module loaded in process: ${param.processName}")
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        L.i(TAG, "Package loaded: ${param.packageName} (first=${param.isFirstPackage})")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return
        // Accept both official com.facebook.katana and renamed/cloned packages
        // (e.g. App Cloner / LSPatch clones) by checking for FacebookApplication
        // in the bootstrap classloader instead of hardcoding the package name.
        val appClass = runCatching {
            Class.forName(APP_CLASS, false, param.classLoader)
        }.getOrNull()
        if (appClass == null) {
            if (param.packageName == FACEBOOK_PACKAGE) {
                L.e(TAG, "$APP_CLASS not found in bootstrap classloader — aborting")
            }
            return
        }
        hostPackageName = param.packageName
        uiProcess = !ProcessFilter.isSkipped(processName, hostPackageName)
        if (!uiProcess && !ProcessFilter.isReporting(processName, hostPackageName)) {
            L.i(TAG, "Skipping background process $processName — nothing to patch")
            return
        }

        L.i(TAG, "Facebook ready (${param.packageName}) — hooking app onCreate")

        // Authentication preferences live in the bootstrap dex. Observe the
        // factory before onCreate can cache a ViewerContext; install() retries
        // this observer later if the class is not yet available.
        if (uiProcess) runCatching { AccountHook.installSessionSource(this, param.classLoader) }
            .onFailure { L.w(TAG, "early account store observer failed", it) }

        // onCreate is declared on the abstract parent (NonBlockingApp); the
        // concrete class inherits it. Walk up until we find the declaration.
        var cls: Class<*> = appClass
        var onCreate: Method? = null
        while (cls != Any::class.java) {
            onCreate = runCatching {
                cls.getDeclaredMethod("onCreate")
            }.getOrNull()
            if (onCreate != null) break
            cls = cls.superclass ?: break
        }

        if (onCreate == null) {
            L.e(TAG, "No onCreate declaration found on $APP_CLASS hierarchy — aborting")
            return
        }

        hook(onCreate).intercept(AppCreatedHooker)
        L.i(TAG, "Hooked ${onCreate.declaringClass.name}.onCreate")
    }

    /** Runs after FacebookApplication.onCreate: the secondary dexes are loaded. */
    object AppCreatedHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val module = L.module
            val app = chain.thisObject
            if (module != null && app is Application) {
                runCatching { module.beforeAppCreate(app) }
                    .onFailure { L.e(TAG, "early hooks failed", it) }
            }
            val result = chain.proceed()
            if (module != null && module.uiProcess && app is Context) {
                try {
                    module.onAppCreated(app)
                } catch (t: Throwable) {
                    L.e(TAG, "onAppCreated failed", t)
                }
            }
            return result
        }
    }

    private var earlyDone = false

    /** What has to be in place before Facebook's own startup code; in every process that reports usage. */
    internal fun beforeAppCreate(app: Application) {
        if (earlyDone) return
        earlyDone = true
        Settings.init(this, app)
        // For a Facebook that was signed again; both do nothing in an original one.
        attempt("Signature bypass") { SignatureBypass.install(this, app) }
        attempt("Shared permission names") { SharedPermissionNames.install(this, app) }
        attempt("Telemetry addresses") { TelemetryHook.blockAddresses(this) }
        attempt("Telemetry") {
            if (!TelemetryHook.installNamed(this, app.classLoader) && !uiProcess) {
                // UI processes look again whenever they probe for new classes.
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                for (delay in longArrayOf(1000, 5000, 20000)) {
                    main.postDelayed({ attempt("Telemetry") { TelemetryHook.installNamed(this, app.classLoader) } }, delay)
                }
            }
        }
    }

    internal fun onAppCreated(context: Context) {
        L.i(TAG, "App onCreate completed — running discovery")

        // Toggle source FIRST: the settings UI (module app) writes remote
        // preferences; every hook reads them through core.Settings.
        runCatching { Settings.init(this, context) }
            .onFailure { L.e(TAG, "Settings init failed — toggles fall back to defaults", it) }

        if (context is Application && isMainProcess) {
            runCatching { EmbeddedSettings.init(context) }
                .onFailure { L.e(TAG, "Embedded settings init failed", it) }
            runCatching { RestartPrompt.init(context) }
                .onFailure { L.e(TAG, "Restart prompt failed", it) }
            runCatching { InternalMenu.init(this, context) }
                .onFailure { L.e(TAG, "Internal menu failed", it) }
        }

        // Morphe-style AMOLED theme. Framework seams are available as soon as
        // the app process exists; Facebook's own colour resolvers arrive with
        // the secondary dexes and are attached by the retry probe below.
        runCatching { AmoledThemeHook.installFramework(this, context) }
            .onFailure { L.e(TAG, "AMOLED framework hooks failed", it) }

        // Platform methods only, and Facebook may ask about the screen once and keep the
        // answer: these go in before any of its UI exists.
        runCatching { HdrHook.install(this) }
            .onFailure { L.e(TAG, "HDR hooks failed", it) }

        try {
            System.loadLibrary("dexkit")
        } catch (t: Throwable) {
            L.e(TAG, "Failed to load dexkit native library", t)
        }

        probeStableClasses(context.classLoader)

        // M3: account capture needs no DexKit (ViewerContext is a stable
        // com.facebook.* class), but it only resolves once the secondary
        // dexes attach — so it rides the same retry cadence as the probe.
        AccountHook.init(context)

        // M4: media download — the quick-link overlay + activity tracker need
        // only the app context; the capture hook rides the discovery paths.
        // (Capture is throttled to ≤1 full pass/sec + params-class gating, so
        // the 46-method hook-all stays cheap on the UI thread.)
        DownloadHook.init(context)

        // Discovery now runs alongside the first activity. Count activity
        // starts before it can finish and install the playback hooks; a late
        // tracker would mistake that visible activity for a background app.
        runCatching { BackgroundPlaybackHook.init(context) }
            .onFailure { L.e(TAG, "Background-playback foreground tracker failed", it) }

        // Game ads: framework seams only (activity lifecycle closer, launch
        // blockers, JS-interface + script watchers) — they need no DexKit,
        // so they arm immediately and close the cold-start window before
        // discovery finds the bridge classes.
        runCatching { GameAdsHook.installEarly(this, context) }
            .onFailure { L.e(TAG, "Game-ads early arm failed", it) }

        // Privacy: FLAG_SECURE removal (per-activity lifecycle callbacks) and
        // the capture-detection block (boot-classloader hooks, no DexKit).
        // Both default OFF — see PrivacyHook for the mod evidence.
        if (context is Application) {
            runCatching { PrivacyHook.init(context) }
                .onFailure { L.e(TAG, "Privacy init failed", it) }
        }
        runCatching { PrivacyHook.install(this) }
            .onFailure { L.e(TAG, "Privacy hooks failed", it) }

        // Hide only selected top/bottom navigation icons, not the backing
        // navigation routes. Framework fallback is ready before FB inflates
        // the bar; stable TabBarContainerLayout callback is armed on the same
        // secondary-dex retry cadence as other Facebook-specific hooks.
        runCatching { NavigationTabHook.installFramework(this) }
            .onFailure { L.e(TAG, "Navigation tab framework hook failed", it) }

        // Activity list: framework-class observer on
        // Activity.startActivityForResult — no DexKit, installed at boot like
        // the mod's "Hook Start Activity" installer. Dump output is gated on
        // the navigation.activityList toggle inside the callback.
        runCatching { ActivityListHook.install(this) }
            .onFailure { L.e(TAG, "Activity-list hook failed", it) }

        // Clean URL: l.php unwrap on Activity.startActivity — same boot-time
        // framework-class family as the activity-list hook (mod:
        // O1EMPB7OWX4fymeZ5Qom, swFbclid gate). Toggle is read in-callback.
        runCatching { CleanUrlHook.install(this) }
            .onFailure { L.e(TAG, "Clean-URL hook failed", it) }

        runCatching { CopiedLinksHook.install(this) }
            .onFailure { L.e(TAG, "Copied-links hook failed", it) }

        runCatching { ExternalBrowserHook.install(this, context) }
            .onFailure { L.e(TAG, "External-browser hook failed", it) }

        // Session export/import (ShareAccounts port): the module app's buttons
        // drive this receiver; it copies FB's authentication/logged_in session
        // files through MediaStore Downloads.
        if (isMainProcess) {
            runCatching { SessionBackup.install(context) }
                .onFailure { L.e(TAG, "Session backup receiver failed", it) }
        }

        // The secondary dexes are injected into the app classloader's
        // dexElements some time after onCreate (dextricks async init). Retry
        // the probe until all stable classes resolve, then run discovery.
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        // Keep probing for slow cold starts (e.g. the first launch after a
        // Facebook update re-extracts the secondary dex); discovery runs once.
        val delays = longArrayOf(1000, 3000, 7000, 15000, 30000, 60000, 120000, 240000)
        for (d in delays) {
            main.postDelayed({ probeAndMaybeDiscover(context) }, d)
        }
        probeAndMaybeDiscover(context)
    }

    private var accountHookTried = false
    private var paramsHookTried = false
    private var clipboardHookTried = false
    private var darkActivityHookTried = false
    private var amoledResolversReady = false
    private var newsfeedUiFallbackReady = false
    private var menuHideReady = false
    private var backExitReady = false
    private var menuResponseReady = false
    private var navigationTabNativeReady = false
    private var videoColorRangeReady = false
    private var discoveryRan = false

    private fun probeAndMaybeDiscover(context: Context) {
        val classLoader = context.classLoader ?: return
        if (!accountHookTried) {
            accountHookTried = AccountHook.install(this, classLoader)
            if (accountHookTried) L.i(TAG, "Account capture hook installed")
        }
        // Dark mode, stable-name arm: FbFragmentActivity.isDarkMode needs only
        // the secondary dexes to attach (same cadence as the account hook).
        if (!darkActivityHookTried) {
            darkActivityHookTried = DarkModeHook.installActivityHook(this, classLoader)
            if (darkActivityHookTried) L.i(TAG, "Dark-mode activity hook installed")
        }
        if (!amoledResolversReady) {
            amoledResolversReady = AmoledThemeHook.installFacebookResolvers(this, classLoader)
            if (amoledResolversReady) L.i(TAG, "AMOLED Facebook colour resolvers installed")
        }
        if (!newsfeedUiFallbackReady) {
            newsfeedUiFallbackReady = NewsfeedFilterHook.installUiFallback(this, classLoader)
        }
        if (!navigationTabNativeReady) {
            navigationTabNativeReady = NavigationTabHook.installNative(this, classLoader)
        }
        attempt("Telemetry") { TelemetryHook.installNamed(this, classLoader) }
        if (!videoColorRangeReady) {
            videoColorRangeReady = VideoColorRangeHook.install(this, classLoader)
        }
        if (!menuHideReady) {
            menuHideReady = MenuHideHook.install(this, classLoader)
        }
        if (!backExitReady) {
            backExitReady = BackExitHook.install(this, classLoader)
        }
        if (!menuResponseReady) {
            menuResponseReady = MenuResponseHook.install(this, classLoader)
        }
        // M4: video params capture — stable class name, needs only the
        // secondary dexes to attach (same cadence as the account hook).
        if (!paramsHookTried) {
            paramsHookTried = DownloadHook.installVideoParamsHook(this, classLoader)
            if (paramsHookTried) L.i(TAG, "Video params capture hook installed")
        }
        // M4: the mod's clipboard trigger for the qualities fetch — copying
        // any http(s) link (FB's "Copy link" on a video) opens the picker.
        // Framework class, installable immediately.
        if (!clipboardHookTried) {
            clipboardHookTried = DownloadHook.installClipboardHook(this)
        }
        val found = probeStableClasses(classLoader) == ProbeTargets.stableClasses.size

        val current = Thread.currentThread().contextClassLoader
        if (current != null && current !== classLoader) {
            L.i(TAG, "Thread contextClassLoader: $current")
            probeStableClasses(current)
        }

        if (found && !discoveryRan) {
            discoveryRan = true
            // Fast path: cached discovery results (same FB version) install in
            // ~1s. The full DexKit scan runs only on cache miss — during the
            // minutes-long scan no hooks exist, which is exactly when ads slip
            // through on every cold start without the cache.
            if (installFromCache(classLoader, context)) return
            // The scan must stay off the main thread: this path runs inside
            // Application.onCreate, and blocking it for the whole scan gets the
            // process killed for "failed to complete startup" before any hook
            // or cache write lands.
            L.i(TAG, "No discovery cache — running full DexKit scan")
            thread(name = "FBAR-Discovery", isDaemon = true) {
                FeedFilterDiagnostics.discovering = true
                runCatching { runDiscovery(classLoader, context) }
                    .onFailure { L.e(TAG, "Discovery thread failed", it) }
                FeedFilterDiagnostics.discovering = false
            }
        }
    }

    /** Runs one hook's installer; a failure is logged and never stops the others. */
    private inline fun <T> attempt(name: String, install: () -> T): T? =
        runCatching(install).onFailure { L.e(TAG, "$name installation failed", it) }.getOrNull()

    /** Cache-hit path: resolve stored hook methods directly, no DexKit. */
    private fun installFromCache(classLoader: ClassLoader, context: Context): Boolean {
        val methods = try {
            MethodCache.loadMethods(context, classLoader)
        } catch (t: Throwable) {
            L.w(TAG, "discovery cache read failed", t); null
        } ?: return false
        // Every key is written by a complete scan ([ABSENT] when its anchor
        // wasn't found, which must NOT rescan on every launch). A missing one
        // means an older or invalidated snapshot: scan again.
        val states = REQUIRED_CACHE_KEYS.associateWith { key ->
            runCatching { MethodCache.loadClass(context, key) }
                .onFailure { L.w(TAG, "discovery cache class read failed", it) }
                .getOrNull()
                ?: run {
                    L.i(TAG, "Discovery cache has no $key entry — rescanning")
                    return false
                }
        }
        /** The cached value, or null when the anchor wasn't found on this build. */
        fun found(key: String): String? = states.getValue(key).takeIf { it != ABSENT }

        if (states[FeedGuardHook.CACHE_KEY] == FeedGuardHook.RETRY) {
            L.i(TAG, "Feed guard discovery failed last time — rescanning")
            return false
        }
        val storyState = found(ContextualDownloadHook.STORY_CACHE_KEY)
        if (storyState != null && storyState != ContextualDownloadHook.STORY_CACHE_VERSION) {
            L.i(TAG, "Contextual story cache predates native-menu hook — rescanning")
            return false
        }
        val reelState = states.getValue(ContextualDownloadHook.REEL_CACHE_KEY)
        if (ContextualDownloadHook.reelCacheNeedsRescan(reelState)) {
            L.i(TAG, "Contextual reel cache expired or predates native-sidebar hook — rescanning")
            return false
        }
        val reelAbsent = ContextualDownloadHook.isReelAbsent(reelState)
        if (!reelAbsent && methods[ContextualDownloadHook.REEL_CACHE_KEY]?.size != 4) {
            L.i(TAG, "Contextual reel cache missing native-sidebar methods — rescanning")
            return false
        }

        /** Installs from a hook's cached class-map value, unless its anchor is absent. */
        fun <T> fromClass(key: String, name: String, install: (String) -> T): T? {
            val state = found(key)
            if (state == null) L.i(TAG, "$name anchor not found on this build — skipping")
            return state?.let { attempt(name) { install(it) } }
        }
        fun fromMethods(key: String, name: String, install: (List<Method>) -> Unit) {
            fromClass(key, name) { install(methods[key].orEmpty()) }
        }

        L.i(TAG, "Discovery cache HIT: ${methods.size} target(s), installing without DexKit")
        try {
            installChats(methods, context)
            AdFilterHook.init(context)
            AdFilterHook.install(this, AdTargets.all, methods)
            attempt("Banner scan") {
                // The banner class set has its own prefs cache; bridge is only
                // needed when that cache is empty (first launch).
                AdFilterHook.installBannerScan(this, null, classLoader, context)
            }
            fromClass(FEED_RUNNABLE_KEY, "Newsfeed filter") {
                NewsfeedFilterHook.init(context)
                if (!NewsfeedFilterHook.installCached(this, classLoader, it)) {
                    L.w(TAG, "Cached classic-feed hook invalid — rediscovering next FB start")
                    MethodCache.invalidateClass(context, FEED_RUNNABLE_KEY)
                }
            }
            fromClass(AdsOptOutHook.CACHE_KEY, "Ads opt-out") {
                AdsOptOutHook.installCached(this, classLoader, it)
            }
            fromClass(MarketplaceAdsHook.CACHE_KEY, "Marketplace ads") {
                MarketplaceAdsHook.installCached(this, classLoader, it.split(',').toSet())
            }
            fromClass(GameAdsHook.CACHE_KEY, "Game ads") {
                GameAdsHook.installCached(this, classLoader, context, it.split(',').toSet())
            }
            FeedGuardHook.installFromCache(this, classLoader, context)
            fromMethods(StoryFeedViewerHook.CACHE_KEY, "Story viewer") {
                StoryFeedViewerHook.installCached(this, it)
            }
            fromMethods(HideSeenStoryHook.CACHE_KEY, "Hide-seen-story") {
                HideSeenStoryHook.installCached(this, it)
            }
            fromMethods(DarkModeHook.CACHE_KEY, "Dark-mode") {
                DarkModeHook.installCached(this, it)
            }
            fromMethods(AmoledThemeHook.CACHE_KEY, "AMOLED view resolver") {
                AmoledThemeHook.installViewResolverCached(this, it)
            }
            fromMethods(AutoRefreshHook.CACHE_KEY, "Auto-refresh") {
                AutoRefreshHook.installCached(this, it)
            }
            fromMethods(StoriesTrayHook.CACHE_KEY, "Stories-tray") {
                StoriesTrayHook.installCached(this, it)
            }
            fromClass(DownloadHook.CACHE_KEY, "Download hook") {
                DownloadHook.installCached(this, classLoader, it)
            }
            fromClass(DownloadHook.MEDIA_CACHE_KEY, "Media-setup hook") {
                DownloadHook.installMediaSetupCached(this, classLoader, it)
            }
            fromMethods(ContextualDownloadHook.STORY_CACHE_KEY, "Contextual story download") {
                ContextualDownloadHook.installStoryCached(this, it)
            }
            if (!reelAbsent) {
                val installed = attempt("Contextual reel download") {
                    ContextualDownloadHook.installReelsCached(
                        this,
                        classLoader,
                        methods[ContextualDownloadHook.REEL_CACHE_KEY].orEmpty(),
                        reelState,
                    )
                } ?: false
                if (!installed) {
                    // Other hooks are already active: rescanning everything
                    // right here could duplicate them. Invalidate just this
                    // sentinel so the next Facebook process does a clean
                    // full scan instead of silently skipping reels forever.
                    L.w(TAG, "Cached reel hook failed; rediscovering on next Facebook start")
                    MethodCache.invalidateClass(context, ContextualDownloadHook.REEL_CACHE_KEY)
                }
            }
            fromClass(VideoResumeHook.CACHE_KEY, "Video playback hooks") { player ->
                VideoResumeHook.init(context)
                // Background playback first, then resume: the stale-seek
                // clamp must run before the resume's seek observer (the
                // mod registered them at default priority vs 10000).
                if (found(BackgroundPlaybackHook.CACHE_KEY) != null) {
                    val pauses = found(BackgroundPlaybackHook.PAUSE_CACHE_KEY)
                        ?.split(',')?.filter { it.isNotBlank() }.orEmpty()
                    BackgroundPlaybackHook.install(this, classLoader, player, context, pauses)
                }
                VideoResumeHook.hookPlayerClass(
                    this, classLoader, player, found(VideoResumeHook.POSITION_CACHE_KEY))
            }
            installExtras(methods, classLoader, context)
            L.i(TAG, "Hooks installed from cache")
            return true
        } catch (t: Throwable) {
            L.e(TAG, "Cache install failed — falling back to full discovery", t)
            return false
        }
    }

    /** Features whose methods are all found by [EXTRA_TARGETS]. */
    private fun installExtras(methods: Map<String, List<Method>>, classLoader: ClassLoader, context: Context) {
        attempt("Telemetry") { TelemetryHook.install(this, methods) }
        attempt("Active status") { ActiveStatusHook.install(this, methods, classLoader) }
        attempt("Raw uploads") { RawUploadHook.install(this, methods, context) }
        attempt("Posts on profiles") { ProfilePostsHook.install(this, methods) }
    }

    /** Features for chats, found by [CHAT_TARGETS]. */
    private fun installChats(methods: Map<String, List<Method>>, context: Context) {
        if (isMainProcess) {
            attempt("Chat privacy") { ChatPrivacyHook.install(this, methods) }
            attempt("Chat media") { ChatMediaHook.install(this, methods, context) }
            attempt("Saving voice messages") { ChatVoiceSaveHook.install(this, methods, context) }
            attempt("View-once photos") { ChatViewOnceHook.install(this, methods) }
        }
        // Last: it leads into those chats, and what they report must be blocked by then.
        attempt("Built-in Messenger") { BuiltInMessengerHook.install(this, methods) }
    }

    /** Sanity probe: stable (non-obfuscated) classes resolvable directly. */
    private fun probeStableClasses(classLoader: ClassLoader?): Int {
        if (classLoader == null) return 0
        var found = 0
        for (name in ProbeTargets.stableClasses) {
            val ok = runCatching { Class.forName(name, false, classLoader) }.isSuccess
            if (ok) found++
            L.i(TAG, "STABLE_CLASS $name -> ${if (ok) "FOUND" else "NOT_FOUND"}")
        }
        return found
    }

    /** M1+M2: run probe + ad-filter targets through discovery, then install hooks. */
    private fun runDiscovery(classLoader: ClassLoader, context: Context?) {
        val discovery = Discovery()

        // Scan sources in order until one yields resolvable targets. The
        // extracted secondary dex archive is preferred when fresh, but it is
        // only regenerated lazily after an app update — an archive older than
        // the installed APK holds the previous version's class names, whose
        // methods resolve against nothing. The installed APK is always current.
        val secondary = findSecondaryDexZip(context)
        val apk = context?.applicationInfo?.sourceDir
        val sources = listOfNotNull(secondary, apk).distinct()

        var bridge: DexKitBridge? = null
        for (src in sources) {
            val candidate = runCatching { DexKitBridge.create(src) }.getOrNull() ?: continue
            val reports = discovery.discover(candidate, classLoader, ProbeTargets.all)
            val ok = reports.count { it.status == Discovery.Status.FOUND }
            L.i(TAG, "DexKit scanning: $src -> $ok/${reports.size} probe targets resolvable")
            if (ok > 0) {
                bridge = candidate
                break
            }
            candidate.close()
        }

        if (bridge == null) {
            L.e(TAG, "No dex source produced resolvable targets (tried: $sources)")
            return
        }

        try {
            // M2: ad/feed filters (ported from the original mod's hook map).
            if (context != null) {
                installAdFilters(bridge, classLoader, context)
            }
        } catch (t: Throwable) {
            L.e(TAG, "Discovery failed", t)
        } finally {
            bridge.close()
        }
    }

    /** Discovers and installs the DexKit-resolved hooks, then caches the results. */
    private fun installAdFilters(bridge: DexKitBridge, classLoader: ClassLoader, context: Context) {
        try {
            val chats = Discovery().discover(bridge, classLoader, CHAT_TARGETS)
                .filter { it.status == Discovery.Status.FOUND }
                .associate { it.key to it.methods }
            installChats(chats, context)

            AdFilterHook.init(context)

            val targets = AdTargets.all
            val methods = Discovery().discover(bridge, classLoader, targets)
                .filter { it.status == Discovery.Status.FOUND }
                .associate { it.key to it.methods }
            AdFilterHook.install(this, targets, methods)

            attempt("Banner scan") {
                AdFilterHook.installBannerScan(this, bridge, classLoader, context)
            }

            // Methods per cache key; null when a hook found nothing on this
            // build. The class map records that as [ABSENT].
            val found = linkedMapOf<String, List<Method>?>()

            // M2.5: newsfeed content filter (mod's content-filter installer,
            // category-based row removal on the processNewStories Runnable).
            val runnableClass = attempt("Newsfeed filter") {
                NewsfeedFilterHook.init(context)
                NewsfeedFilterHook.install(this, bridge, classLoader)
            }

            // M2.6: ads-opt-out spoof (mod's EQRQ hook #1, X.1wO.A03 →
            // Boolean.TRUE): makes FB itself believe an ad-free session is
            // active, so sponsored content — incl. story-tray ads — is never
            // served.
            val adsOptOutClass = attempt("Ads opt-out") {
                AdsOptOutHook.install(this, bridge, classLoader)
            }

            // M2.7: stories-in-feed viewer render block (mod's N38Ias3
            // callback, X.91I.A17 → null), gated on the stories-in-feed
            // toggle (mod: Story24hInNewsFeed) — same pref as the feed
            // filter's MULTI_FB_STORIES_TRAY category.
            found[StoryFeedViewerHook.CACHE_KEY] = attempt("Story viewer hook") {
                StoryFeedViewerHook.install(this, bridge, classLoader)
            }

            // M2.8: hide-seen-story block (mod's edEtjRgj callback, X.AI9.A0F
            // → null), gated on the mod's hideSeenStory toggle. X.AI9 =
            // StoryViewerFragment (real name survives via
            // __redex_internal_original_name); the anchor literal sits inside
            // the hooked setup method itself.
            found[HideSeenStoryHook.CACHE_KEY] = attempt("Hide-seen-story") {
                HideSeenStoryHook.install(this, bridge, classLoader)
            }

            // Dark mode, theme-manager arm (mod's hzCa installer on
            // X.1XO.A04 → ThemePreferences.isDarkMode forced true).
            found[DarkModeHook.CACHE_KEY] = attempt("Dark-mode hook") {
                DarkModeHook.install(this, bridge, classLoader)
            }

            // Morphe AMOLED route 1: discover the obfuscated FDS resolver
            // reached by ordinary Android Views from stable FdsColorScheme.
            found[AmoledThemeHook.CACHE_KEY] = attempt("AMOLED view resolver") {
                AmoledThemeHook.discoverViewResolver(this, bridge, classLoader)
            }

            // M2.9: News Feed auto-refresh block (mod's AdjzonOq installer on
            // the four refresh trigger methods, gated on swNewsFeedAutoReload —
            // each blocker skips the original entirely).
            found[AutoRefreshHook.CACHE_KEY] = attempt("Auto-refresh hook") {
                AutoRefreshHook.install(this, bridge, classLoader)
            }

            // M2.10: stories-tray hide (mod's JvXX installer nulling
            // X.2dd.addStoriesAdapter so the tray adapter never joins the
            // feed's adapter list), gated on the hideTagStory toggle.
            found[StoriesTrayHook.CACHE_KEY] = attempt("Stories-tray hook") {
                StoriesTrayHook.install(this, bridge, classLoader)
            }

            // M4: media download capture hook (mod's oRfibdnyvv3dEUIoNSY0$Hk8o
            // installer on the RichVideoPlayer container).
            val playerClass = attempt("Download hook") {
                DownloadHook.install(this, bridge, classLoader)
            }

            // M4b: 576-renamed capture site — the video-setup controller that
            // BUILDS the {GraphQLMedia=…, NeedCenteringKey=…} map the mod's
            // callback regexed (C90164w8 in 576.0.0.42.73).
            val mediaSetupClass = attempt("Media-setup hook") {
                DownloadHook.installMediaSetup(this, bridge, classLoader)
            }

            // Morphe-style native download actions. Stories reuse Facebook's
            // Save row; reels append a real button to Facebook's own sidebar.
            val contextualDownloads = attempt("Contextual download") {
                ContextualDownloadHook.install(this, bridge, classLoader)
            }

            // M5: video playback trio, resume + background arms (mod:
            // qV2f0EclUxE76gtr3YEb + nlYTzRDfkAYF5jojqBcx). Both hook the
            // same player controller (X.4Qc = FbGrootPlayer, found via the
            // "FbGrootPlayer.pause" quicklog literal); the floating player
            // (kRbFm7USGDhCvFgJ8BvY) is not ported.
            // Background installs first so its Dz2 clamp runs before the
            // resume observer (mod priority: default vs 10000).
            var videoPlayerClass: String? = null
            var backgroundInstalled = false
            var positionName: String? = null
            var pauseNames: List<String> = emptyList()
            attempt("Video playback hooks") {
                VideoResumeHook.init(context)
                val ctl = VideoResumeHook.findPlayerClass(bridge)
                if (ctl != null) {
                    // DexKit-resolved player members (names rotate per release,
                    // so they're cached alongside the class name).
                    positionName = VideoResumeHook.findPositionGetter(bridge, ctl)
                    pauseNames = VideoResumeHook.findPauseMethods(bridge, ctl)
                    backgroundInstalled =
                        BackgroundPlaybackHook.install(this, classLoader, ctl, context, pauseNames)
                    if (VideoResumeHook.hookPlayerClass(this, classLoader, ctl, positionName)) {
                        videoPlayerClass = ctl
                    }
                }
            }

            val extras = Discovery().discover(bridge, classLoader, EXTRA_TARGETS)
                .filter { it.status == Discovery.Status.FOUND }
                .associate { it.key to it.methods }
            installExtras(extras, classLoader, context)

            val classes = buildMap {
                put(EXTRAS_KEY, CACHED)
                // Every REQUIRED_CACHE_KEYS entry must be written here: without
                // it each launch is a miss and rescans.
                for ((key, hooked) in found) put(key, if (hooked != null) CACHED else ABSENT)
                put(FEED_RUNNABLE_KEY, runnableClass ?: ABSENT)
                put(AdsOptOutHook.CACHE_KEY, adsOptOutClass ?: ABSENT)
                put(DownloadHook.CACHE_KEY, playerClass ?: ABSENT)
                put(DownloadHook.MEDIA_CACHE_KEY, mediaSetupClass ?: ABSENT)
                put(
                    ContextualDownloadHook.STORY_CACHE_KEY,
                    if (contextualDownloads?.storyMethods != null)
                        ContextualDownloadHook.STORY_CACHE_VERSION
                    else ABSENT,
                )
                put(
                    ContextualDownloadHook.REEL_CACHE_KEY,
                    contextualDownloads?.reelMetadata
                        ?: ContextualDownloadHook.reelDiscoveryFailedEntry(),
                )
                put(VideoResumeHook.CACHE_KEY, videoPlayerClass ?: ABSENT)
                put(BackgroundPlaybackHook.CACHE_KEY, if (backgroundInstalled) CACHED else ABSENT)
                put(VideoResumeHook.POSITION_CACHE_KEY, positionName ?: ABSENT)
                put(BackgroundPlaybackHook.PAUSE_CACHE_KEY,
                    pauseNames.joinToString(",").ifEmpty { ABSENT })
                // Ported ad guards from the pre-rewrite module: marketplace
                // ads, game ads/rewards, and the CSR-experiment feed filter.
                // Each entry is a class CSV, or [ABSENT].
                put(MarketplaceAdsHook.CACHE_KEY,
                    attempt("Marketplace ads") {
                        MarketplaceAdsHook.install(this@ModuleMain, bridge, classLoader)
                    }.orEmpty().joinToString(",").ifEmpty { ABSENT })
                put(GameAdsHook.CACHE_KEY,
                    attempt("Game ads") {
                        GameAdsHook.install(this@ModuleMain, bridge, classLoader, context)
                    }.orEmpty().joinToString(",").ifEmpty { ABSENT })
                put(FeedGuardHook.CACHE_KEY,
                    FeedGuardHook.installAndCache(this@ModuleMain, bridge, classLoader, context))
            }
            found[ContextualDownloadHook.STORY_CACHE_KEY] = contextualDownloads?.storyMethods
            found[ContextualDownloadHook.REEL_CACHE_KEY] = contextualDownloads?.reelMethods

            // Cache everything so the next launch of this FB version skips the
            // minutes-long DexKit scan and installs hooks in ~1s.
            runCatching {
                MethodCache.store(
                    context,
                    methods + chats + extras + found.mapNotNull { (key, hooked) -> hooked?.let { key to it } },
                    classes,
                )
                L.i(TAG, "Discovery results cached for this FB version")
            }.onFailure { L.w(TAG, "Failed to cache discovery results", it) }
        } catch (t: Throwable) {
            L.e(TAG, "Ad filter installation failed", t)
        }
    }

    /**
     * Locates FB's extracted secondary dex archive (data/dex/z-*.zip).
     * Archives older than the installed APK belong to a previous app version
     * (the archive is regenerated lazily, sometimes never) and are ignored —
     * their class names no longer resolve in the current classloader.
     */
    internal fun findSecondaryDexZip(context: Context?): String? {
        if (context == null) return null
        return runCatching {
            val installedAt = context.applicationInfo?.sourceDir
                ?.let(::File)?.takeIf { it.exists() }?.lastModified() ?: 0L
            File(context.dataDir, "dex").listFiles { f ->
                f.name.startsWith("z-") && f.name.endsWith(".zip") &&
                        (installedAt == 0L || f.lastModified() >= installedAt)
            }?.maxByOrNull { it.length() }?.absolutePath
        }.getOrNull()
    }
}
