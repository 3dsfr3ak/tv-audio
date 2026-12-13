package com.hkfuertes.shairport

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/** Resolves the DACP service selected by the current AirPlay 1 session. Main thread only. */
@Suppress("DEPRECATION") // The listener-based NSD API supports Android 9.
internal class DacpDiscovery(
    private val nsd: NsdManager,
    private val reportPort: (String, Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val services = mutableMapOf<String, NsdServiceInfo>()
    private var target: String? = null
    private var browser: Browser? = null
    private var resolving = false
    private var resolved: NsdServiceInfo? = null

    fun setTarget(id: String?) {
        val next = id?.takeIf(ID::matches)
        if (target != next) {
            target = next
            resolved = null
        }
        if (next == null) {
            browser?.let { active ->
                browser = null
                runCatching { nsd.stopServiceDiscovery(active) }
            }
            services.clear()
            return
        }
        if (browser == null) {
            val active = Browser()
            browser = active
            runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, active) }
                .onFailure { active.reset() }
        }
        resolveTarget()
    }

    private fun resolveTarget() {
        val id = target ?: return
        val candidate = services[key(id)] ?: return
        if (resolving || resolved === candidate) return

        resolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) = complete(0)
            override fun onServiceResolved(info: NsdServiceInfo) = complete(info.port)

            private fun complete(port: Int) {
                main.post {
                    resolving = false
                    val current = target == id && services[key(id)] === candidate
                    if (current && port in 1..65535) {
                        resolved = candidate
                        reportPort(id, port)
                    } else if (!current) {
                        resolveTarget()
                    }
                }
            }
        }
        runCatching { nsd.resolveService(candidate, listener) }.onFailure { resolving = false }
    }

    private inner class Browser : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (browser !== this) return@post
                val id = serviceId(info) ?: return@post
                services.putIfAbsent(id, info)
                resolveTarget()
            }
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
                if (browser !== this) return@post
                val id = serviceId(info) ?: return@post
                val removed = services.remove(id)
                if (removed != null && resolved === removed) {
                    resolved = null
                    target?.let { reportPort(it, 0) }
                }
            }
        }

        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) { main.post { reset() } }
        override fun onStartDiscoveryFailed(type: String, error: Int) { main.post { reset() } }
        override fun onStopDiscoveryFailed(type: String, error: Int) { main.post { reset() } }

        fun reset() {
            if (browser !== this) return
            browser = null
            services.clear()
            if (resolved != null) target?.let { reportPort(it, 0) }
            resolved = null
        }
    }

    private companion object {
        const val TYPE = "_dacp._tcp."
        val ID = Regex("[0-9a-fA-F]{1,16}")
        val NAME = Regex("iTunes_Ctrl_([0-9a-f]{1,16})", RegexOption.IGNORE_CASE)

        fun key(id: String): String = id.lowercase().trimStart('0')
        fun serviceId(info: NsdServiceInfo): String? =
            NAME.matchEntire(info.serviceName)?.groupValues?.get(1)?.let(::key)
    }
}
