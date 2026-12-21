package tn.loukious.facebookappadsremover.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.DexKitBridge
import tn.loukious.facebookappadsremover.core.Discovery
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import java.lang.reflect.Method

/** Discover-then-hook steps shared by the hooks that own their DexKit targets. */
internal object MethodHooks {

    /** Methods of every target that resolved; the others are logged and skipped. */
    fun discover(
        bridge: DexKitBridge,
        classLoader: ClassLoader,
        tag: String,
        label: String,
        targets: List<HookTarget>,
    ): List<Method> {
        val reports = try {
            Discovery().discover(bridge, classLoader, targets)
        } catch (t: Throwable) {
            L.w(tag, "DexKit query failed for $label", t)
            return emptyList()
        }
        return reports.flatMap { report ->
            if (report.status == Discovery.Status.FOUND) return@flatMap report.methods
            L.w(tag, "${report.status} $label: ${report.key}")
            emptyList()
        }
    }

    /** Hooks each method, returning the ones that took, or null when none did. */
    fun hookAll(
        module: XposedInterface,
        tag: String,
        label: String,
        methods: List<Method>,
        hooker: Hooker,
    ): List<Method>? = methods.filter { method ->
        val name = "${method.declaringClass.name}.${method.name}/${method.parameterCount}"
        // R8 can move an anchor literal into a string dispatch table, which
        // half of Facebook calls: never hook one.
        if (AdFilterHook.isStringDispatchTable(method)) {
            L.w(tag, "skipping string-table method for $label: $name")
            return@filter false
        }
        try {
            module.hook(method).intercept(hooker)
            L.i(tag, "hooked $label: $name")
            true
        } catch (t: Throwable) {
            L.w(tag, "hook failed on $name", t)
            false
        }
    }.takeIf { it.isNotEmpty() }
}
