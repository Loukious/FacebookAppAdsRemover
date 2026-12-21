package tn.loukious.facebookappadsremover.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.File

/** Durable UI work shared with the manifest receiver when the activity is absent. */
internal class SettingsUiStore(context: Context) {
    val preferences: SharedPreferences = context.getSharedPreferences("fbar_ui_state", Context.MODE_PRIVATE)
    private val reportDirectory = File(context.cacheDir, "reports")

    var report: DiagnosticsRequest?
        get() = DiagnosticsRequest.decode(preferences.getString("report_request", null))
        set(value) { preferences.edit().putString("report_request", value?.encode()).commit() }

    fun reportFile(request: DiagnosticsRequest): File? =
        request.fileName?.let { File(reportDirectory, it) }

    /** Persist the report before notifying a recreated settings activity. */
    fun receiveReport(nonce: String?, kind: SessionRequestKind, text: String): Boolean {
        val request = report ?: return false
        if (!request.accepts(nonce, kind)) return false
        reportDirectory.mkdirs()
        val fileName = "FBAR-diagnostics-${request.nonce}.txt"
        val file = File(reportDirectory, fileName)
        val temporary = File(reportDirectory, "$fileName.tmp")
        return runCatching {
            temporary.writeText(text)
            check(temporary.renameTo(file))
            report = request.copy(phase = ReportPhase.READY, fileName = fileName)
            true
        }.onFailure { temporary.delete() }.getOrDefault(false)
    }

    fun clearReport(deleteFile: Boolean = true) {
        if (deleteFile) report?.let { reportFile(it)?.delete() }
        report = null
    }
}

/** Survives rotation; its store also restores pending work after process death. */
internal class SettingsUiViewModel(application: Application) : AndroidViewModel(application) {
    val store = SettingsUiStore(application)
    var report by mutableStateOf(store.report)
        private set

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }

    init { store.preferences.registerOnSharedPreferenceChangeListener(listener) }

    fun refresh() {
        report = store.report
    }

    override fun onCleared() {
        store.preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
