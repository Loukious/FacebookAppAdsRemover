package tn.loukious.facebookappadsremover.ui

import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/**
 * Keeps the framework's service for the whole process. [XposedServiceHelper]
 * delivers it to one listener only, once per process, so an activity reopened
 * in a process that is still alive would otherwise never be told about it.
 */
internal object ModuleServiceConnection {
    private var service: XposedService? = null
    private var observer: ((XposedService?) -> Unit)? = null
    private var registered = false

    /** Reports the current service, if any, then every change; null means it died. */
    fun observe(onService: (XposedService?) -> Unit) {
        val (current, register) = synchronized(this) {
            observer = onService
            (service to !registered).also { registered = true }
        }
        // Outside the lock: the helper calls back while holding its own.
        if (register) XposedServiceHelper.registerListener(listener) else current?.let(onService)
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
}
