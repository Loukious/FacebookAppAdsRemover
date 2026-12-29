package tn.loukious.facebookappadsremover.hooks

import io.github.libxposed.api.XposedInterface
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

/**
 * Chats open inside Facebook instead of the Messenger app.
 *
 * Facebook contains a complete Messenger. One class decides whether to use it:
 * always when the Messenger app isn't installed, and otherwise only for phones
 * with little memory. Everything that opens a chat or the inbox asks it.
 */
object BuiltInMessengerHook {
    private const val TAG = "FBAR.Messenger"
    private const val KEY = "messenger.useBuiltIn"
    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"

    /** The rest of the name is the source file; it changes when that is moved. */
    private const val LOW_END_CHECK = "isLowEndDevice\$fbandroid_java_com_facebook_messaginginblue"

    val targets: List<HookTarget> = listOf(
        HookTarget(KEY, "Built-in Messenger decision", multi = true) { bridge ->
            bridge.findMethod { matcher { name(LOW_END_CHECK, StringMatchType.StartsWith) } }
                .map { it.declaredClassName }.distinct()
                .flatMap { owner ->
                    bridge.findMethod {
                        matcher {
                            declaredClass(owner)
                            returnType = "boolean"
                            paramTypes(SESSION)
                        }
                    }
                }
        },
    )

    fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.getBoolean(Settings.MESSENGER_BUILT_IN, false)) return
        val methods = found[KEY].orEmpty()
        if (methods.isEmpty()) return L.w(TAG, "decision not found in this Facebook version")
        MethodHooks.hookAll(module, TAG, "built-in Messenger", methods) { true }
    }
}
