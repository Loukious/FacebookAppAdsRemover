package tn.loukious.facebookappadsremover.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.MethodData
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * What the people you chat with see in the Messenger built into Facebook.
 *
 * "Seen" is only hidden in encrypted chats, see [NativeChat]. In regular chats
 * Facebook has at least five independent ways to report it.
 */
object ChatPrivacyHook {
    private const val TAG = "FBAR.Chat"
    private const val KEY_TYPING = "chat.typing"
    private const val KEY_TYPING_STATE = "chat.typingState"
    private const val KEY_INSTANT = "chat.instantSeen"
    private const val WATCHER = "android.text.TextWatcher"

    val targets: List<HookTarget> = listOf(
        // (thread id, typing) -> future; the one that reaches the server.
        HookTarget(KEY_TYPING, "Typing sender") { it.typingSenders() },
        // The message box reports typing through one of several watchers. They
        // share an interface and each has a (watcher, typing) method. Looking for
        // callers of the sender instead makes DexKit index all of Facebook first.
        HookTarget(KEY_TYPING_STATE, "Typing watchers", multi = true) { bridge ->
            bridge.findClass { matcher { modifiers = Modifier.INTERFACE; addInterface(WATCHER) } }
                .filter { !it.name.startsWith("com.facebook") }
                .flatMap { type -> bridge.findClass { matcher { addInterface(type.name) } } }
                .flatMap { type -> type.methods.filter { it.isStaticSwitch(type.name) } }
        },
        HookTarget(KEY_INSTANT, "Instants view report") { bridge ->
            bridge.usersOf("FBQuicksnapMarkSeenMutation").filter { it.returnTypeName == "java.lang.Object" }
        },
    )

    private fun DexKitBridge.typingSenders(): List<MethodData> = usersOf("setTypingIndicatorForThreadWithThreadIdentifier")
        .filter { it.paramTypeNames == listOf("java.lang.String", "boolean") }

    private fun MethodData.isStaticSwitch(owner: String): Boolean =
        Modifier.isStatic(modifiers) && returnTypeName == "void" && paramTypeNames == listOf(owner, "boolean")

    private fun DexKitBridge.usersOf(text: String): List<MethodData> =
        findMethod { matcher { addUsingString(text, StringMatchType.Equals) } }

    fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (Settings.getBoolean(Settings.CHAT_HIDE_TYPING, false)) {
            val senders = found[KEY_TYPING].orEmpty() + found[KEY_TYPING_STATE].orEmpty()
            if (found[KEY_TYPING].isNullOrEmpty()) L.w(TAG, "typing sender not found in this Facebook version")
            MethodHooks.hookAll(module, TAG, "typing", senders, NeverTyping)
        }
        if (Settings.getBoolean(Settings.CHAT_HIDE_SEEN, false)) NativeChat.hideSeen()
        if (Settings.getBoolean(Settings.CHAT_HIDE_INSTANT_SEEN, false)) {
            val reports = found[KEY_INSTANT].orEmpty()
            if (reports.isEmpty()) return L.w(TAG, "Instants view report not found in this Facebook version")
            // A suspend function: Unit is its "finished" answer.
            val unit = Class.forName("kotlin.Unit", false, reports.first().declaringClass.classLoader).getField("INSTANCE").get(null)
            MethodHooks.hookAll(module, TAG, "Instants view", reports) {
                L.i(TAG, "blocked: Instants view")
                unit
            }
        }
    }

    /** Callers use the result, so the call goes through as "not typing". The switch is the last argument. */
    private object NeverTyping : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (chain.args.last() != true) return chain.proceed()
            L.i(TAG, "blocked: typing")
            return chain.proceed(chain.args.toTypedArray().also { it[it.size - 1] = false })
        }
    }
}
