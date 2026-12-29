package tn.loukious.facebookappadsremover.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.MethodData
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Others see you as offline while you still see them: only what is sent
 * changes. If a sender is missing in this Facebook version, its Active Status
 * is treated as switched off altogether, which hides both directions.
 */
object ActiveStatusHook {
    private const val TAG = "FBAR.ActiveStatus"
    private const val KEY_SETTING = "status.isOn"
    private const val KEY_SENDERS = "status.senders"
    private const val KEY_APP_STATE = "status.reportAppState"

    private const val SETTING_SENDER = "make_user_available_when_in_foreground"
    private const val MQTT_DELEGATE = "com.facebook.push.mqtt.service.xplat.MqttXplatServiceDelegate"
    private const val MQTT_CONFIG = "com.facebook.mqtt.service.ConnectionConfig"
    private const val PRESENCE_WRITE = "com.facebook.presence.model.upi.PresenceWriteRequest"

    val targets: List<HookTarget> = listOf(
        // Facebook's own Active Status setting: the check that every sender of it calls.
        HookTarget(KEY_SETTING, "Active Status setting") { bridge -> listOfNotNull(bridge.settingCheck()) },
        // The methods that pass that setting on to the server.
        HookTarget(KEY_SENDERS, "Active Status senders", multi = true) { bridge ->
            val check = bridge.settingCheck()?.descriptor ?: return@HookTarget emptyList()
            (bridge.usersOf(SETTING_SENDER) + bridge.streamMethods().filter { method -> method.invokes.any { it.descriptor == check } })
                .distinctBy { it.descriptor }
        },
        // One transport reports "app open" without asking the setting.
        HookTarget(KEY_APP_STATE, "App open report") { bridge ->
            bridge.usersOf("UnifiedPresenceMailboxImpl.reportUserStatus")
                .filter { it.returnTypeName == "void" && it.paramTypeNames == listOf("boolean") }
        },
    )

    private fun DexKitBridge.usersOf(text: String): List<MethodData> =
        findMethod { matcher { addUsingString(text, StringMatchType.Equals) } }
            .filterNot { Modifier.isStatic(it.modifiers) && it.returnTypeName == "java.lang.String" }

    private fun DexKitBridge.streamMethods(): List<MethodData> =
        usersOf("PresenceStreamRequest serialization error").map { it.declaredClassName }.distinct()
            .flatMap { name -> findMethod { matcher { declaredClass(name) } } }

    /** The one no-argument check that both kinds of sender have in common. */
    private fun DexKitBridge.settingCheck(): MethodData? {
        fun checksIn(methods: List<MethodData>) = methods.flatMap { it.invokes }
            .filter { it.returnTypeName == "boolean" && it.paramTypeNames.isEmpty() && !Modifier.isStatic(it.modifiers) }
            .associateBy { it.descriptor }
        val stream = checksIn(streamMethods())
        val common = checksIn(usersOf(SETTING_SENDER)).filterKeys { it in stream }.values
        if (common.size != 1) L.w(TAG, "setting not identified: ${common.map { it.descriptor }}")
        return common.singleOrNull()
    }

    fun install(module: XposedInterface, found: Map<String, List<Method>>, loader: ClassLoader) {
        if (!Settings.getBoolean(Settings.PRIVACY_HIDE_ACTIVE, false)) return
        val checks = found[KEY_SETTING].orEmpty()
        val senders = found[KEY_SENDERS].orEmpty()
        for (report in found[KEY_APP_STATE].orEmpty()) {
            attempt("app open report") {
                module.hook(report).intercept { chain ->
                    if (chain.args[0] == true) L.i(TAG, "blocked: app open report")
                    chain.proceed(arrayOf<Any?>(false))
                }
            }
        }
        runCatching {
            check(checks.isNotEmpty() && senders.isNotEmpty()) { "senders not found" }
            val config = Class.forName(MQTT_CONFIG, false, loader)
            val chatOn = config.getDeclaredField("chatOnEnabled").apply { isAccessible = true }
            val builders = Class.forName(MQTT_DELEGATE, false, loader).declaredMethods.filter { it.returnType == config }
            check(builders.isNotEmpty()) { "no MQTT configuration" }
            val writes = Class.forName(PRESENCE_WRITE, false, loader).declaredConstructors
                .filter { made -> made.parameterTypes.count { it.isEnum } >= 3 }
            check(writes.isNotEmpty()) { "no presence request" }

            for (write in writes) module.hook(write).intercept(AppearOffline)
            for (builder in builders) module.hook(builder).intercept(ChatOff(chatOn))
            for (sender in senders) module.hook(sender).intercept(SendingScope)
            for (status in checks) module.hook(status).intercept(OffWhileSending)
        }.onSuccess {
            L.i(TAG, "active status hidden; others stay visible (${senders.size} senders)")
        }.onFailure {
            L.w(TAG, "can't hide only your own status; turning Active Status off", it)
            for (status in checks) attempt("active status") { module.hook(status).intercept { false } }
        }
    }

    private fun attempt(what: String, hook: () -> Unit) {
        runCatching(hook).onFailure { L.w(TAG, "hook failed for $what", it) }
    }

    /** Set while a method that reports the setting to the server is running. */
    private val sending = ThreadLocal<Int>()

    private object SendingScope : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val depth = sending.get() ?: 0
            sending.set(depth + 1)
            try {
                return chain.proceed()
            } finally {
                if (depth == 0) sending.remove() else sending.set(depth)
            }
        }
    }

    private object OffWhileSending : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (sending.get() == null) return chain.proceed()
            L.i(TAG, "sent: active status off")
            return false
        }
    }

    /** The MQTT connection announces whether you are available. */
    private class ChatOff(private val chatOn: Field) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val config = chain.proceed() ?: return null
            runCatching { chatOn.setBoolean(config, false) }
                .onSuccess { L.i(TAG, "sent: MQTT connection as unavailable") }
                .onFailure { L.w(TAG, "MQTT connection still announces you", it) }
            return config
        }
    }

    /** Presence requests keep the stream of others' status, but never say you are here. */
    private object AppearOffline : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            L.i(TAG, "sent: status offline")
            return chain.proceed(quiet(chain.args))
        }
    }

    /** DISABLED is kept: it belongs to turning Active Status off in Facebook. */
    internal fun quiet(args: List<Any?>): Array<Any?> = args.map { arg ->
        val replacement = when ((arg as? Enum<*>)?.name) {
            "FOREGROUND" -> "BACKGROUND"
            "ACTIVE", "IDLE" -> "OFFLINE"
            else -> null
        }
        if (replacement == null) arg
        else (arg as Enum<*>).declaringJavaClass.enumConstants?.firstOrNull { it.name == replacement } ?: arg
    }.toTypedArray()
}
