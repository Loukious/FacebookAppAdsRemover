package tn.loukious.facebookappadsremover.hooks

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings

/**
 * Opens Facebook's own internal settings when asked from the settings app.
 *
 * Their code is an optional download that only employees normally get. This
 * runs as Facebook, whose own download screen fetches the code and then moves
 * on to the menu. No root.
 *
 * The menu closes itself while it is created, and whenever it comes back to
 * the front, if the account doesn't belong to an employee. Other parts of Facebook ask the same question, so the
 * answer isn't changed; only that closing is refused.
 */
object InternalMenu {
    private const val TAG = "FBAR.Internal"
    private const val MODULE = "internsettings"
    private const val PACKAGE = "com.facebook.katana.internsettingsactivity"
    private const val MENU = "$PACKAGE.InternSettingsActivity"
    private const val DOWNLOAD = "com.facebook.voltron.ui.impl.AppModuleDownloadActivity2"

    /** A request is dropped if Facebook doesn't come to the front in time. */
    private const val VALID_MS = 60_000L
    private const val PREFS = "fbar_internal"
    private const val HANDLED = "handledRequest"

    private var resumed: Activity? = null

    /** [resumed] once its own code for coming to the front is through, too. */
    private var inFront: Activity? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Call in Facebook's main process after [Settings.init]. */
    fun init(module: XposedInterface, app: Application) {
        module.hook(Activity::class.java.getDeclaredMethod("finish")).intercept { chain ->
            val screen = chain.thisObject as? Activity
            // In front means that the user closes it, for example with Back.
            if (screen == null || !isInternal(screen.javaClass.name) || screen === inFront) return@intercept chain.proceed()
            L.i(TAG, "kept open: ${screen.javaClass.simpleName}")
            null
        }
        runCatching { GatekeeperEditor.install(module, app) }
            .onFailure { L.w(TAG, "the gatekeeper editor may crash on unknown names", it) }
        app.registerActivityLifecycleCallbacks(OpenWhenVisible)
        Settings.onSavedChanged { resumed?.let { it.runOnUiThread { openIfAsked(it) } } }
    }

    internal fun isInternal(className: String): Boolean = className.startsWith("$PACKAGE.")

    internal fun isDue(request: Long, handled: Long, now: Long): Boolean =
        request > handled && now - request in 0..VALID_MS

    private fun openIfAsked(activity: Activity) {
        val request = Settings.internalMenuRequest()
        if (request == 0L || activity.isFinishing) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!isDue(request, prefs.getLong(HANDLED, 0), System.currentTimeMillis())) return
        prefs.edit().putLong(HANDLED, request).apply()
        openFrom(activity)
    }

    fun openFrom(activity: Activity) {
        runCatching { open(activity) }.onFailure {
            L.w(TAG, "can't open the internal menu", it)
            Toast.makeText(activity, "This Facebook version has no internal menu", Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun open(activity: Activity) {
        val manager = activity.packageManager
        val own = activity.packageName
        val screens = manager.getPackageInfo(own, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS)
            .activities.orEmpty()
        check(screens.any { it.name == MENU }) { "not in the manifest" }
        // The menu links to other screens; some versions have them switched off.
        val off = screens.filter { it.name.startsWith("$PACKAGE.") || it.name == DOWNLOAD }
            .map { ComponentName(own, it.name) to it }
            .filter { (name, info) ->
                when (manager.getComponentEnabledSetting(name)) {
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> !info.enabled
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> false
                    else -> true
                }
            }
        for ((name, _) in off) {
            manager.setComponentEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        }
        val present = MODULE in activity.applicationInfo.splitNames.orEmpty()
        L.i(TAG, "opening: ${off.size} screens switched on, code ${if (present) "present" else "has to be downloaded"}")
        if (!present) Toast.makeText(activity, "Downloading Facebook's internal menu…", Toast.LENGTH_LONG).show()
        // Also needed when present: it loads the code, then opens the menu.
        activity.startActivity(
            Intent().setClassName(own, DOWNLOAD)
                .putExtra("app_module_names", arrayOf(MODULE))
                .putExtra("redirect_intent", Intent().setClassName(own, MENU)),
        )
    }

    private object OpenWhenVisible : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumed = activity
            main.post { if (resumed === activity) inFront = activity }
            openIfAsked(activity)
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed === activity) resumed = null
            if (inFront === activity) inFront = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (isInternal(activity.javaClass.name)) MobileConfigNames.prepare(activity.application)
        }

        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
