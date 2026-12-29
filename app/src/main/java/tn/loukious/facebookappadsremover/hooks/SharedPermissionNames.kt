package tn.loukious.facebookappadsremover.hooks

import android.app.Application
import android.content.pm.PackageManager
import io.github.libxposed.api.XposedInterface
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.SharedPermissions

/**
 * In an APK prepared with core/ApkPermissions.kt, Facebook's own broadcasts
 * would still ask for the permission names it no longer has, and get lost.
 * Android's functions that take a permission get the new names instead.
 */
internal object SharedPermissionNames {
    private const val TAG = "FBAR.Resigned"
    private val PREFIXES = listOf("registerReceiver", "sendBroadcast", "sendOrderedBroadcast", "check", "enforce")

    fun install(module: XposedInterface, app: Application) {
        val declared = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).permissions.orEmpty().map { it.name }
        if (SharedPermissions.RENAMED.getValue(SharedPermissions.COMMUNICATION) !in declared) return
        val methods = Class.forName("android.app.ContextImpl").declaredMethods.filter { method ->
            PREFIXES.any(method.name::startsWith) && method.parameterTypes.any { it == String::class.java || it == Array<String>::class.java }
        }
        var hooked = 0
        for (method in methods) {
            runCatching {
                module.hook(method).intercept { chain ->
                    if (chain.args.none(::isOld)) chain.proceed()
                    else chain.proceed(chain.args.map(::renamed).toTypedArray())
                }
            }.onSuccess { ++hooked }.onFailure { L.w(TAG, "${method.name} keeps the old permission names", it) }
        }
        L.i(TAG, "renamed permissions: $hooked of ${methods.size} functions")
    }

    private fun isOld(argument: Any?): Boolean = when (argument) {
        is String -> argument in SharedPermissions.RENAMED
        is Array<*> -> argument.any { it is String && it in SharedPermissions.RENAMED }
        else -> false
    }

    private fun renamed(argument: Any?): Any? = when {
        !isOld(argument) -> argument
        argument is String -> SharedPermissions.RENAMED.getValue(argument)
        else -> (argument as Array<*>).map { SharedPermissions.RENAMED[it] ?: it as String? }.toTypedArray()
    }
}
