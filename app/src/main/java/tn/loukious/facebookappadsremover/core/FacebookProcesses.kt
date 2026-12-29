package tn.loukious.facebookappadsremover.core

import android.app.ActivityManager
import android.content.Context
import android.os.Process

internal object FacebookProcesses {
    /** Ends every process holding hooks, settings or the session; this one goes last. */
    fun killHooked(context: Context) {
        runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val hostPackage = context.packageName
            manager.runningAppProcesses.orEmpty()
                .filter {
                    it.uid == Process.myUid() && it.pid != Process.myPid() &&
                        (!ProcessFilter.isSkipped(it.processName, hostPackage) ||
                            ProcessFilter.isReporting(it.processName, hostPackage))
                }
                .forEach { Process.killProcess(it.pid) }
        }.onFailure { L.w("FBAR.Restart", "child processes could not be listed", it) }
        Process.killProcess(Process.myPid())
    }
}
