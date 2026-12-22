package tn.loukious.facebookappadsremover.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/**
 * Keeps the framework's service for the whole process. [XposedServiceHelper]
 * delivers it to one listener only, once per process, so an activity reopened
 * in a process that is still alive would otherwise never be told about it.
 *
 * Also triggers JingMatrix LSPatch's optional on-demand push service
 * (`org.lsposed.lspatch.action.REQUEST_PUSH`) when no service is bound yet, so
 * rootless LSPatch Manager mode delivers its writable service immediately even
 * when Shizuku is absent.
 */
internal object ModuleServiceConnection {
    private const val TAG = "FBAR.Service"
    private const val LSPATCH_PULL_ACTION = "org.lsposed.lspatch.action.REQUEST_PUSH"
    private const val LSPATCH_PULL_DESCRIPTOR = "org.lsposed.lspatch.IXposedServicePull"

    private var service: XposedService? = null
    private var observer: ((XposedService?) -> Unit)? = null
    private var registered = false

    /** Reports the current service, if any, then every change; null means it died. */
    fun observe(context: Context, onService: (XposedService?) -> Unit) {
        val (current, register) = synchronized(this) {
            observer = onService
            (service to !registered).also { registered = true }
        }
        // Outside the lock: the helper calls back while holding its own.
        if (register) XposedServiceHelper.registerListener(listener) else current?.let(onService)
        if (current == null) requestLspatchPush(context.applicationContext)
    }

    @Synchronized
    fun stopObserving(onService: (XposedService?) -> Unit) {
        if (observer === onService) observer = null
    }

    private val listener = object : XposedServiceHelper.OnServiceListener {
        override fun onServiceBind(service: XposedService) = update(service)
        override fun onServiceDied(service: XposedService) = update(null)
    }

    private fun update(current: XposedService?) {
        synchronized(this) {
            service = current
            observer
        }?.invoke(current)
    }

    /**
     * Asks JingMatrix LSPatch Manager (if installed) to push our writable
     * [XposedService] into our ordinary libxposed provider. Resolves by action
     * so cloaked managers are still found; silently no-ops when absent.
     */
    private fun requestLspatchPush(app: Context) {
        runCatching {
            val probe = Intent(LSPATCH_PULL_ACTION)
            val resolved = app.packageManager.queryIntentServices(probe, 0)
            if (resolved.isEmpty()) return
            for (info in resolved) {
                val target = Intent(LSPATCH_PULL_ACTION)
                    .setClassName(info.serviceInfo.packageName, info.serviceInfo.name)
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        runCatching {
                            if (binder != null) {
                                val data = Parcel.obtain()
                                val reply = Parcel.obtain()
                                try {
                                    data.writeInterfaceToken(LSPATCH_PULL_DESCRIPTOR)
                                    binder.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)
                                    reply.readException()
                                } finally {
                                    reply.recycle()
                                    data.recycle()
                                }
                            }
                        }.onFailure { Log.d(TAG, "LSPatch push request failed: ${it.message}") }
                        runCatching { app.unbindService(this) }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {}
                }
                if (!app.bindService(target, conn, Context.BIND_AUTO_CREATE)) {
                    runCatching { app.unbindService(conn) }
                }
            }
        }.onFailure { Log.d(TAG, "LSPatch pull probe skipped: ${it.message}") }
    }
}
