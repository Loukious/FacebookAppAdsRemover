package tn.loukious.facebookappadsremover.hooks

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.FacebookProcesses
import tn.loukious.facebookappadsremover.core.Settings
import tn.loukious.facebookappadsremover.ui.DEBUG_TOGGLES
import tn.loukious.facebookappadsremover.ui.TOGGLE_SECTIONS

/**
 * Offers to restart Facebook when it is opened with settings that differ from
 * the ones this process started with. Most hooks read their toggle only once.
 */
internal object RestartPrompt {
    private const val TAG = "FBAR.Restart"

    private val defaults = (TOGGLE_SECTIONS.flatMap { it.toggles } + DEBUG_TOGGLES)
        .associate { it.key to it.default }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var state: RestartPromptState
    private var resumed: Activity? = null
    private var dialog: AlertDialog? = null

    /** Call in Facebook's main process, right after Settings.init. */
    fun init(app: Application) {
        state = RestartPromptState(Settings.saved(defaults))
        app.registerActivityLifecycleCallbacks(ActivityTracker)
        // A cached process can receive the edits just after its activity resumes.
        Settings.onSavedChanged { main.post(::askIfNeeded) }
    }

    private fun askIfNeeded() {
        val activity = resumed ?: return
        if (dialog != null || activity.isFinishing || activity.isDestroyed) return
        val current = Settings.saved(defaults)
        if (!state.shouldAsk(current)) return
        runCatching {
            dialog = AlertDialog.Builder(activity)
                .setTitle("Ads Remover")
                .setMessage("Restart Facebook to apply changes?")
                .setPositiveButton("Restart") { _, _ -> restart(activity) }
                .setNegativeButton("Later") { _, _ -> state.postpone(current) }
                .setOnCancelListener { state.postpone(current) }
                .setOnDismissListener { dialog = null }
                .show()
        }.onFailure { L.e(TAG, "restart dialog failed", it) }
    }

    private fun restart(activity: Activity) {
        runCatching {
            val launch = checkNotNull(activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.component)
            activity.startActivity(Intent.makeRestartActivityTask(launch).setPackage(activity.packageName))
            L.i(TAG, "restarting Facebook to apply changed settings")
            // Hooked child processes (games, ads) loaded the old settings too.
            FacebookProcesses.killHooked(activity)
        }.onFailure { L.e(TAG, "restart failed", it) }
    }

    private object ActivityTracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumed = activity
            askIfNeeded()
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed !== activity) return
            resumed = null
            // Not an answer: ask again on the next screen.
            dialog?.let { runCatching { it.dismiss() } }
            dialog = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}

/** Decides when to ask, given the settings Facebook [loaded] at startup. */
internal class RestartPromptState(private val loaded: Map<String, Any>) {
    private var postponed: Map<String, Any>? = null

    fun shouldAsk(current: Map<String, Any>): Boolean {
        if (current == postponed) return false
        postponed = null
        return current != loaded
    }

    /** Stay quiet until the settings change again. */
    fun postpone(current: Map<String, Any>) {
        postponed = current
    }
}
