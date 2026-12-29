@file:Suppress("DEPRECATION")

package tn.loukious.facebookappadsremover.hooks

import android.app.Application
import android.preference.EditTextPreference
import android.preference.Preference
import android.preference.PreferenceActivity
import android.preference.PreferenceCategory
import android.preference.PreferenceScreen
import io.github.libxposed.api.XposedInterface
import tn.loukious.facebookappadsremover.core.L
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * Repairs "Override A Gk" in Facebook's internal menu.
 *
 * It lists some names twice, the second time for a store that doesn't have
 * them, and crashes when it looks those up. Such rows are left out. Its search
 * also wants three characters; here fewer are enough, and none lists everything.
 */
internal object GatekeeperEditor {
    private const val TAG = "FBAR.Internal"
    private const val EDITOR = "com.facebook.abtest.gkprefs.GkSettingsListActivityLike"

    private const val PROVIDER = "javax.inject.Provider"

    /** From here on Facebook's own search does the work. */
    private const val FACEBOOK_MINIMUM = 3

    /** Stands in for a row that Facebook can't make. */
    private class Unknown(app: Application) : Preference(app)

    /** The short search of an open editor; none if it wasn't searched or Facebook handles it. */
    private val searches = WeakHashMap<Any, String>()

    fun install(module: XposedInterface, app: Application) {
        val editor = Class.forName(EDITOR, false, app.classLoader)
        // (name, sessionless) -> its row; (editor) -> builds the whole screen.
        val row = editor.declaredMethods.single {
            it.returnType == Preference::class.java &&
                it.parameterTypes.contentEquals(arrayOf(String::class.java, java.lang.Boolean.TYPE))
        }.apply { isAccessible = true }
        val build = editor.declaredMethods.single {
            Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(editor))
        }.apply { isAccessible = true }

        module.hook(row).intercept { chain ->
            try {
                chain.proceed()
            } catch (_: IllegalArgumentException) {
                Unknown(app)
            }
        }
        module.hook(build).intercept { chain ->
            val result = chain.proceed()
            chain.args[0]?.let { open ->
                runCatching { improve(open, row, build) }.onFailure { L.w(TAG, "gatekeeper search stays as Facebook made it", it) }
            }
            result
        }
    }

    private fun improve(editor: Any, row: Method, build: Method) {
        val screen = activityOf(editor).preferenceScreen ?: return
        val all = (0 until screen.preferenceCount).map(screen::getPreference)
        all.filterIsInstance<Unknown>().forEach(screen::removePreference)
        val search = all.firstNotNullOf { it as? EditTextPreference }
        val facebooks = search.onPreferenceChangeListener
        search.setOnPreferenceChangeListener { preference, value ->
            val text = value.toString().trim()
            if (text.length >= FACEBOOK_MINIMUM) {
                searches.remove(editor)
                facebooks?.onPreferenceChange(preference, value) ?: false
            } else {
                searches[editor] = text
                build.invoke(null, editor)
                false
            }
        }
        val text = searches[editor]
        if (text == null) {
            if (search.text.orEmpty().length < FACEBOOK_MINIMUM) search.summary = "Tap to search, or leave it empty to list all"
            return
        }
        search.text = text
        search.summary = text.ifEmpty { "All gatekeepers" }
        val rows = matching(names(editor), text)
            .flatMap { name -> listOf(false, true).map { row.invoke(editor, name, it) as Preference } }
            .filter { it !is Unknown }
        L.i(TAG, "gatekeeper search: ${rows.size} rows")
        val heading = PreferenceCategory(activityOf(editor)).apply {
            title = if (rows.isEmpty()) "Nothing found" else "${rows.size} found"
        }
        // The results go between the search field and the rest.
        val rest = all.filter { it !== search && it !is Unknown }
        arrange(screen, listOf(search, heading) + rows + rest)
    }

    private fun arrange(screen: PreferenceScreen, rows: List<Preference>) {
        screen.removeAll()
        rows.forEachIndexed { index, preference ->
            preference.order = index
            screen.addPreference(preference)
        }
    }

    internal fun matching(names: List<String>, text: String): List<String> =
        names.distinct().filter { it.contains(text, ignoreCase = true) }.sorted()

    private fun activityOf(editor: Any): PreferenceActivity =
        generateSequence<Class<*>>(editor.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) }
            .firstNotNullOf { field -> field.isAccessible = true; field.get(editor) as? PreferenceActivity }

    /** Every name, from the lists that Facebook's own search goes through. */
    private fun names(editor: Any): List<String> = editor.javaClass.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) && PROVIDER in interfacesOf(it.type) }
        .mapNotNull { field ->
            field.isAccessible = true
            val lazy = field.get(editor) ?: return@mapNotNull null
            lazy.javaClass.getMethod("get").invoke(lazy)
        }
        .flatMap { source -> listMethod(source.javaClass)?.invoke(source) as? List<*> ?: emptyList<Any>() }
        .filterIsInstance<String>()

    /** A list of names offers three things: the names, a checksum and how many there are. */
    internal fun listMethod(type: Class<*>): Method? {
        val methods = type.declaredMethods.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
        if (methods.size != 3 || methods.any { it.parameterCount != 0 }) return null
        if (methods.map { it.returnType }.toSet() != setOf(ArrayList::class.java, String::class.java, Integer.TYPE)) return null
        return methods.single { it.returnType == ArrayList::class.java }.apply { isAccessible = true }
    }

    private fun interfacesOf(type: Class<*>): Set<String> =
        setOf(type.name) + type.interfaces.flatMap(::interfacesOf)
}
