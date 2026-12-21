package tn.loukious.facebookappadsremover.core

import android.content.Context
import android.os.Build

/** Facebook's own versionCode: the build whose obfuscated names a cache holds. */
internal object HostVersion {

    /** -1 when Facebook's package info can't be read; no cache may match that. */
    fun code(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(-1)
}
