package tn.loukious.facebookappadsremover.hooks

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import tn.loukious.facebookappadsremover.BuildConfig
import tn.loukious.facebookappadsremover.core.AdSettingsMigration
import tn.loukious.facebookappadsremover.core.FacebookProcesses
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import tn.loukious.facebookappadsremover.ui.DEBUG_TOGGLES
import tn.loukious.facebookappadsremover.ui.SectionExtra
import tn.loukious.facebookappadsremover.ui.TOGGLE_SECTIONS
import tn.loukious.facebookappadsremover.ui.ToggleSection
import tn.loukious.facebookappadsremover.ui.ToggleSpec
import tn.loukious.facebookappadsremover.ui.VIDEO_SPEED_CHOICES

/**
 * In-Facebook settings UI for rootless embedded / integrated patching
 * (e.g. LSPatch Embedded mode, where the companion Settings app is absent or
 * cannot reach the host-local preference database).
 *
 * Activation:
 *  - JingMatrix LSPatch Embedded mode delivers an in-process [XposedService]
 *    into the hooked app via [XposedServiceHelper]. Rooted frameworks
 *    (LSPosed / Vector) and LSPatch Manager mode never deliver it to the host
 *    process, so observing it cleanly distinguishes embedded mode.
 *  - Legacy embedded patchers that do not support `getRemotePreferences()` at
 *    all (`!Settings.hasRemotePreferences`) also enable embedded settings,
 *    writing directly to Facebook-local `fbar_prefs`.
 *
 * Opening the settings:
 *  - Long-pressing the **Facebook logo** at the top of the News Feed opens
 *    module settings (standalone app on rooted/manager setups, built-in dialog
 *    in embedded mode; armed via [NavigationTabHook]).
 */
internal object EmbeddedSettings {
    private const val TAG = "FBAR.Embedded"

    @Volatile var enabled: Boolean = false
        private set

    @Volatile private var currentActivity: Activity? = null
    @Volatile private var listenerRegistered = false
    @Volatile private var activeDialog: AlertDialog? = null

    /** Call in Facebook's main process right after [Settings.init]. */
    @Synchronized
    fun init(app: Application) {
        if (listenerRegistered) return
        listenerRegistered = true
        app.registerActivityLifecycleCallbacks(ActivityTracker)

        // Legacy embedded patchers lack remote preferences altogether: fall back
        // to host-local `fbar_prefs` and expose the in-Facebook settings dialog.
        if (!Settings.hasRemotePreferences) {
            enabled = true
            L.i(TAG, "remote preferences unavailable — enabling in-Facebook embedded settings")
        }

        // JingMatrix LSPatch Embedded mode delivers a writable XposedService in-process.
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    val writable = runCatching { service.getRemotePreferences(Settings.NAME) }.getOrNull()
                    if (writable != null) {
                        Settings.attachWritableRemote(writable)
                        migrateSplitAdToggles(writable)
                    }
                    enabled = true
                    L.i(
                        TAG,
                        "in-process XposedService received (${service.frameworkName} ${service.frameworkVersion}) — " +
                            "in-Facebook embedded settings active (long-press the Facebook logo to open)",
                    )
                }

                override fun onServiceDied(service: XposedService) {}
            })
        }.onFailure { L.w(TAG, "in-process XposedService listener failed", it) }
    }

    /**
     * Opens module settings from inside Facebook.
     *
     *  - In embedded / integrated mode ([enabled] == true, where the companion
     *    Settings app cannot write to Facebook's local store), opens the
     *    built-in in-Facebook settings dialog.
     *  - On rooted LSPosed/Vector or LSPatch Manager mode, launches the
     *    standalone module Settings activity (`MainActivity`), falling back to
     *    the built-in dialog if the standalone app cannot be opened.
     */
    fun open(context: Context? = null): Boolean {
        val activity = (context as? Activity)?.takeUnless { it.isFinishing || it.isDestroyed }
            ?: currentActivity?.takeUnless { it.isFinishing || it.isDestroyed }
            ?: return false
        if (!enabled && openCompanionSettings(activity)) {
            return true
        }
        val prefs = Settings.embeddedWritablePrefs(activity) ?: run {
            Toast.makeText(activity, "Settings storage unavailable", Toast.LENGTH_SHORT).show()
            return false
        }
        runCatching {
            activeDialog?.dismiss()
            showHomeDialog(activity, prefs)
        }.onFailure {
            L.w(TAG, "failed to open embedded settings dialog", it)
            return false
        }
        return true
    }

    private fun openCompanionSettings(activity: Activity): Boolean = runCatching {
        val intent = Intent()
            .setClassName(BuildConfig.APPLICATION_ID, "${BuildConfig.APPLICATION_ID}.ui.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
        L.i(TAG, "opened standalone Ads Remover settings from Facebook")
        true
    }.getOrElse {
        L.w(TAG, "standalone settings launch failed; falling back to embedded dialog", it)
        false
    }

    private fun showHomeDialog(activity: Activity, prefs: SharedPreferences) {
        val sections = TOGGLE_SECTIONS.filter { it.toggles.isNotEmpty() || it.extra == SectionExtra.SPEED }
        val labels = sections.map { section ->
            val summary = sectionSummary(prefs, section)
            if (summary.isEmpty()) section.title else "${section.title} ($summary)"
        } + "Internal menu" + "Debug"

        activeDialog = AlertDialog.Builder(activity)
            .setTitle("Ads Remover v${BuildConfig.VERSION_NAME}")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < sections.size) {
                    showSectionDialog(activity, prefs, sections[which])
                } else if (which == sections.size) {
                    InternalMenu.openFrom(activity)
                } else {
                    showDebugDialog(activity, prefs)
                }
            }
            .setNeutralButton("Restart Facebook") { _, _ -> restartFacebook(activity) }
            .setNegativeButton("Close", null)
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun showSectionDialog(activity: Activity, prefs: SharedPreferences, section: ToggleSection) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }

        var lastGroup: String? = null
        for (spec in section.toggles) {
            if (spec.group != null && spec.group != lastGroup) {
                lastGroup = spec.group
                root.addView(TextView(activity).apply {
                    text = spec.group
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(12), 0, dp(4))
                })
            }
            root.addView(buildSwitchRow(activity, prefs, spec, ::dp))
            if (section.extra == SectionExtra.KEYWORDS && spec.key == Settings.FEED_KEYWORDS_ENABLED) {
                root.addView(buildKeywordsRow(activity, prefs, ::dp))
            }
        }

        if (section.extra == SectionExtra.SPEED) {
            root.addView(buildSpeedRow(activity, prefs, ::dp))
        }

        val scroll = ScrollView(activity).apply { addView(root) }
        activeDialog = AlertDialog.Builder(activity)
            .setTitle(section.title)
            .setView(scroll)
            .setPositiveButton("Back") { _, _ -> showHomeDialog(activity, prefs) }
            .setNeutralButton("Restart Facebook") { _, _ -> restartFacebook(activity) }
            .setNegativeButton("Done", null)
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun showDebugDialog(activity: Activity, prefs: SharedPreferences) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        for (spec in DEBUG_TOGGLES) {
            root.addView(buildSwitchRow(activity, prefs, spec, ::dp))
        }
        activeDialog = AlertDialog.Builder(activity)
            .setTitle("Debug")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton("Back") { _, _ -> showHomeDialog(activity, prefs) }
            .setNegativeButton("Done", null)
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun buildSwitchRow(
        activity: Activity,
        prefs: SharedPreferences,
        spec: ToggleSpec,
        dp: (Int) -> Int,
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val textCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, dp(12), 0)
        }
        textCol.addView(TextView(activity).apply {
            text = spec.title
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        })
        textCol.addView(TextView(activity).apply {
            text = spec.subtitle
            textSize = 12f
            alpha = 0.78f
        })
        val toggle = Switch(activity).apply {
            isChecked = prefs.getBoolean(spec.key, spec.default)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(spec.key, checked).apply()
                Settings.notifyLocalEdit()
            }
        }
        row.addView(textCol)
        row.addView(toggle)
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
        return row
    }

    private fun buildKeywordsRow(
        activity: Activity,
        prefs: SharedPreferences,
        dp: (Int) -> Int,
    ): View {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        box.addView(TextView(activity).apply {
            text = "Keywords (comma-separated)"
            textSize = 13f
            alpha = 0.85f
        })
        box.addView(EditText(activity).apply {
            hint = "giveaway, crypto, follow me on"
            setText(prefs.getString(Settings.FEED_KEYWORDS, "") ?: "")
            maxLines = 3
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString(Settings.FEED_KEYWORDS, s?.toString().orEmpty()).apply()
                    Settings.notifyLocalEdit()
                }
            })
        })
        return box
    }

    private fun buildSpeedRow(
        activity: Activity,
        prefs: SharedPreferences,
        dp: (Int) -> Int,
    ): View {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(8))
        }
        box.addView(TextView(activity).apply {
            text = "Video speed"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        })
        box.addView(TextView(activity).apply {
            text = "Every video starts at this speed instead of 1×."
            textSize = 12f
            alpha = 0.78f
            setPadding(0, dp(2), 0, dp(6))
        })
        val current = prefs.getString(Settings.VIDEO_SPEED, "off") ?: "off"
        val group = RadioGroup(activity).apply { orientation = RadioGroup.VERTICAL }
        for ((value, label) in VIDEO_SPEED_CHOICES) {
            val button = RadioButton(activity).apply {
                id = View.generateViewId()
                text = label
                isChecked = value == current
                setOnClickListener {
                    prefs.edit().putString(Settings.VIDEO_SPEED, value).apply()
                    Settings.notifyLocalEdit()
                }
            }
            group.addView(button)
        }
        box.addView(group)
        return box
    }

    private fun sectionSummary(prefs: SharedPreferences, section: ToggleSection): String {
        val speed = if (section.extra == SectionExtra.SPEED) 1 else 0
        val on = section.toggles.count { prefs.getBoolean(it.key, it.default) } +
            if (speed == 1 && (prefs.getString(Settings.VIDEO_SPEED, "off") ?: "off") != "off") 1 else 0
        val total = section.toggles.size + speed
        return when {
            total == 0 -> ""
            on == 0 -> "Off"
            total == 1 -> "On"
            else -> "$on/$total on"
        }
    }

    private fun restartFacebook(activity: Activity) {
        runCatching {
            val launch = checkNotNull(activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.component)
            activity.startActivity(Intent.makeRestartActivityTask(launch).setPackage(activity.packageName))
            L.i(TAG, "restarting Facebook from embedded settings")
            FacebookProcesses.killHooked(activity)
        }.onFailure { L.e(TAG, "embedded restart failed", it) }
    }

    private fun migrateSplitAdToggles(writable: SharedPreferences) {
        runCatching {
            val updates = AdSettingsMigration.updates(writable.all)
            if (updates.isEmpty() && !writable.contains(AdSettingsMigration.RETIRED_SHOPPING)) return
            writable.edit().apply {
                for ((key, value) in updates) putBoolean(key, value)
                remove(AdSettingsMigration.RETIRED_SHOPPING)
                remove(Settings.LEGACY_ADS_ENABLED)
            }.apply()
        }.onFailure { L.w(TAG, "embedded ad toggle migration failed", it) }
    }

    private object ActivityTracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            currentActivity = activity
        }

        override fun onActivityPaused(activity: Activity) {
            if (currentActivity === activity) currentActivity = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
