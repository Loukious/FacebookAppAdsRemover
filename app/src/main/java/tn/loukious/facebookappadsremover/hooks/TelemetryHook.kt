package tn.loukious.facebookappadsremover.hooks

import android.content.Context
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.query.enums.StringMatchType
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.io.IOException
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stops Facebook from collecting and sending usage data. Events are refused
 * where they are created, and the uploaders are blocked as well, so what still
 * slips through doesn't leave the phone. Runs in every process that has code of
 * Facebook's own: push and background processes report too.
 */
object TelemetryHook {
    private const val TAG = "FBAR.Telemetry"
    private const val KEY_SAMPLED = "telemetry.isSampled"
    private const val KEY_EVENT = "telemetry.finishEvent"
    private const val KEY_TRACE = "telemetry.startTrace"
    private const val NO_AD_ID = "00000000-0000-0000-0000-000000000000"

    /** Reports sent without Facebook's own network code: usage events and crash reports. */
    private val PATHS = listOf("/logging_client_events", "reliability_event_log_upload", "/mobile/extra_data_collector")

    /** The native event store: nothing goes in, and it never gets a connection to send with. */
    private val NATIVE_LOGGER = setOf(
        "logEvent", "logRealtimeEvent", "logCounter", "flush", "kickOffUpload", "resumeUploading", "updateTigonInstance",
    )

    val targets: List<HookTarget> = listOf(
        // Every event asks this before it is filled in; "no" is an everyday answer.
        // Performance markers are left alone: some features wait for them.
        HookTarget(KEY_SAMPLED, "Event sampling", multi = true) { bridge ->
            bridge.findMethod { matcher { name = "isSampled"; returnType = "boolean"; paramCount = 0 } }.filter { method ->
                !Modifier.isAbstract(method.modifiers) && !method.className.startsWith("com.facebook.") &&
                    method.declaredClass?.superClass?.name?.startsWith("com.facebook.quicklog.") != true
            }
        },
        // Hands a finished event to storage.
        HookTarget(KEY_EVENT, "Finished events", multi = true) { bridge ->
            bridge.findMethod {
                matcher {
                    returnType = "void"
                    paramCount = 0
                    addUsingString("EventBuilder was not acquired: BaseParameters null.", StringMatchType.Equals)
                }
            }.filter { Modifier.isPrivate(it.modifiers) }
        },
        HookTarget(KEY_TRACE, "Performance traces", multi = true) { bridge ->
            bridge.findMethod { matcher { returnType = "boolean"; addUsingString("START PROFILO_TRACEID: ", StringMatchType.Equals) } }
        },
    )

    private fun enabled() = Settings.getBoolean(Settings.PRIVACY_BLOCK_TELEMETRY, false)

    private var addressesBlocked = false
    private val installed = HashSet<String>()

    /** Crash reports can be sent before Facebook's own code starts, so this comes first. Needs only [Settings]. */
    @Synchronized
    fun blockAddresses(module: XposedInterface) {
        if (addressesBlocked || !enabled()) return
        addressesBlocked = true
        for (open in URL::class.java.declaredMethods.filter { it.name == "openConnection" }) {
            hook(module, "connection", open) { chain ->
                val url = chain.thisObject as URL
                if (!isReport(url.path)) return@hook chain.proceed()
                count("report address")
                throw IOException("blocked")
            }
        }
    }

    internal fun isReport(path: String?): Boolean = PATHS.any { it in path.orEmpty() }

    /** What was found by its code; see [installNamed] for the rest. */
    fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!enabled()) return
        for (method in found[KEY_SAMPLED].orEmpty()) hook(module, "events", method) { false }
        for (method in found[KEY_EVENT].orEmpty()) hook(module, "finished events", method) { count("event"); null }
        for (method in found[KEY_TRACE].orEmpty()) hook(module, "traces", method) { count("performance trace"); false }
    }

    /**
     * Hooks the classes that keep their names in every version. Safe to repeat:
     * it only looks for the ones that weren't loaded yet. True when done.
     */
    @Synchronized
    fun installNamed(module: XposedInterface, loader: ClassLoader): Boolean {
        if (!enabled()) return true
        var complete = true
        fun named(name: String, hooks: (Class<*>) -> List<Executable>) {
            if (name in installed) return
            val type = runCatching { Class.forName(name, false, loader) }.getOrNull()
            if (type == null) {
                complete = false
                return
            }
            installed += name
            runCatching { check(hooks(type).isNotEmpty()) { "method not found" } }
                .onFailure { L.w(TAG, "not in this version: ${name.substringAfterLast('.')}", it) }
        }
        named("com.facebook.analytics2.uploader.fbhttp.FbHttpUploader") { uploader ->
            // The private step that sends; its caller already handles a failed connection.
            uploader.declaredMethods.filter { Modifier.isPrivate(it.modifiers) && it.returnType == Void.TYPE && it.parameterCount == 4 }
                .onEach { hook(module, "event upload", it) { count("event upload"); throw IOException("blocked") } }
        }
        named("com.facebook.falco.sampling.FFSamplingBridgeJava") { bridge ->
            bridge.declaredMethods.filter { it.name == "doUpload" && it.returnType == Void.TYPE }
                .onEach { hook(module, "native event upload", it) { count("native event upload"); null } }
        }
        named("com.facebook.xanalytics.XAnalyticsNative") { logger ->
            logger.declaredMethods.filter { it.name in NATIVE_LOGGER && !Modifier.isStatic(it.modifiers) }.onEach { method ->
                val answer: Any? = when (method.returnType) {
                    Void.TYPE -> null
                    java.lang.Long.TYPE -> 0L
                    else -> return@onEach
                }
                hook(module, "native logger", method) { count("native logger"); answer }
            }
        }
        named("com.google.android.gms.ads.identifier.AdvertisingIdClient") { client ->
            // The answer Google gives when the ad id was deleted.
            client.declaredMethods.filter {
                Modifier.isStatic(it.modifiers) && it.parameterTypes.contentEquals(arrayOf(Context::class.java)) &&
                    it.returnType.name.endsWith("AdvertisingIdClient\$Info")
            }.onEach { get ->
                val answer = get.returnType.getConstructor(String::class.java, java.lang.Boolean.TYPE).newInstance(NO_AD_ID, true)
                hook(module, "advertising id", get) { count("advertising id"); answer }
            }
        }
        named("com.facebook.attribution.LatStatusJob") { job ->
            job.declaredMethods.filter { Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.firstOrNull() == job }
                .onEach { hook(module, "ad attribution", it) { count("ad attribution"); null } }
        }
        named("com.facebook.ppml.enigma.EnigmaSQLite") { store ->
            store.declaredMethods.filter { it.name.startsWith("insert") && it.returnType == java.lang.Boolean.TYPE && !Modifier.isNative(it.modifiers) }
                .onEach { hook(module, "install tracking", it) { count("install tracking"); false } }
        }
        return complete
    }

    /** Exceptions have to reach Facebook: they are how an upload fails. */
    private fun hook(module: XposedInterface, label: String, target: Executable, hooker: Hooker) {
        runCatching { module.hook(target).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(hooker) }
            .onSuccess { L.i(TAG, "hooked $label: ${target.declaringClass.name}.${target.name}") }
            .onFailure { L.w(TAG, "hook failed for $label", it) }
    }

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    /** Logs the 1st, 10th, 100th… time, never what was in it. */
    private fun count(what: String) {
        val n = counts.getOrPut(what) { AtomicInteger() }.incrementAndGet()
        if (generateSequence(1) { it * 10 }.takeWhile { it in 1..1_000_000 }.any { it == n }) L.i(TAG, "blocked $what ($n)")
    }
}
