package tn.loukious.facebookappadsremover.hooks

import android.app.Application
import android.content.Context
import org.json.JSONArray
import tn.loukious.facebookappadsremover.core.HostVersion
import tn.loukious.facebookappadsremover.core.L
import java.io.File
import kotlin.concurrent.thread

/**
 * Makes every setting in "MobileConfig" of Facebook's internal menu findable.
 *
 * Facebook leaves the names of most settings out of its APK. Its screen would
 * download them, but the server only gives them to employees, and without a name
 * all of those settings end up in one blank entry. The screen also reads names
 * from a file, so this writes one. A setting gets its real name where another
 * Meta app reveals it. Otherwise it's called by its number, if possible with a
 * hint where Facebook uses it: `_11888 (media gallery menu helper)`. Both come from
 * `scripts/mobileconfig_names.py`. Only the labels change, never a value.
 */
internal object MobileConfigNames {
    private const val TAG = "FBAR.Internal"
    private const val FOLDER = "mobileconfig"
    private const val FILE = "id_name_mapping.json"
    private const val ASSET = "params_map.txt"
    private const val LABELS = "/mobileconfig/names.txt"
    private const val PREFS = "fbar_internal"

    /** Facebook version and labels, then size and time of the file written here. */
    private const val WRITTEN = "configNames"

    @Volatile private var started = false

    fun prepare(app: Application) {
        if (started) return
        started = true
        thread(name = "fbar-config-names", isDaemon = true) {
            runCatching { write(app) }.onFailure { L.w(TAG, "MobileConfig settings without a name stay hidden", it) }
        }
    }

    private fun write(app: Application) {
        val folder = File(app.filesDir, FOLDER)
        if (!folder.isDirectory) return L.w(TAG, "no MobileConfig folder")
        val file = File(folder, FILE)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = HostVersion.code(app)
        val labels = MobileConfigNames::class.java.getResourceAsStream(LABELS)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (labels.isEmpty()) L.w(TAG, "no labels for MobileConfig, only numbers")
        // Includes the labels, so that an update of this module writes the file again.
        fun mark() = "$version-${labels.hashCode()}:${file.length()}:${file.lastModified()}"
        val written = prefs.getString(WRITTEN, null)
        if (file.exists()) {
            if (written == mark()) return
            // Facebook's real names, if they were ever downloaded.
            if (written?.substringAfter(':') != mark().substringAfter(':')) return L.i(TAG, "MobileConfig names: not ours, kept")
        }
        val names = app.assets.open(ASSET).bufferedReader().useLines { mapping(it, labels(labels.lineSequence())) }
        check(names.isNotEmpty()) { "no settings in $ASSET" }
        val part = File(folder, "$FILE.part")
        part.writeText(JSONArray(names).toString())
        check(part.renameTo(file)) { "can't save $FILE" }
        prefs.edit().putString(WRITTEN, mark()).apply()
        L.i(TAG, "MobileConfig names: ${names.size} settings")
    }

    /** What to call a setting and its parameters. */
    internal class Label(val name: String?, val parameters: Map<Int, String>)

    /** Reads `58766=real_name` or `58766~hint`, followed by the same for each parameter after a tab. */
    internal fun labels(lines: Sequence<String>): Map<Int, Label> = buildMap {
        for (line in lines) {
            val entries = line.split('\t').mapNotNull(::label)
            val (setting, name) = entries.firstOrNull() ?: continue
            put(setting, Label(name, entries.drop(1).mapNotNull { (key, value) -> value?.let { key to it } }.toMap()))
        }
    }

    private fun label(entry: String): Pair<Int, String?>? {
        val end = entry.indexOfFirst { it == '=' || it == '~' }
        val key = entry.take(end.coerceAtLeast(0)).toIntOrNull() ?: return null
        val text = entry.substring(end + 1)
        return key to when {
            text.isEmpty() -> null
            entry[end] == '=' -> text
            else -> "_$key ($text)"
        }
    }

    /**
     * Reads Facebook's list of settings. `*_58766,…` starts a setting and `_2,…`
     * is one of its parameters; the few with a name have it instead of a number,
     * and Facebook knows those already. Returns `58766:_58766:2:_2:…`.
     */
    internal fun mapping(lines: Sequence<String>, labels: Map<Int, Label> = emptyMap()): List<String> {
        val result = mutableListOf<String>()
        var current: StringBuilder? = null
        var label: Label? = null
        for (line in lines.drop(1)) {
            val name = line.substringBefore(',')
            if (name.startsWith("*")) {
                current?.let { result += it.toString() }
                val key = number(name.drop(1))
                label = labels[key]
                current = key?.let { StringBuilder("$it:${label?.name ?: "_$it"}") }
            } else {
                number(name)?.let { current?.append(":$it:${label?.parameters?.get(it) ?: "_$it"}") }
            }
        }
        current?.let { result += it.toString() }
        return result
    }

    private fun number(name: String): Int? = if (name.startsWith("_")) name.drop(1).toIntOrNull() else null
}
