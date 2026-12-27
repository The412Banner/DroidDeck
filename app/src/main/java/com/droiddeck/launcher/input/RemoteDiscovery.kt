package com.droiddeck.launcher.input

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.compose.runtime.mutableStateMapOf
import java.net.InetSocketAddress

@Suppress("DEPRECATION")
internal class RemoteDiscovery(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    val hosts = mutableStateMapOf<String, InetSocketAddress>()
    private val pending = LinkedHashMap<String, NsdServiceInfo>()
    private var resolving = false
    @Volatile private var closed = false
    private val type = "_ddpad._tcp."

    private val registration = object : NsdManager.RegistrationListener {
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
    }

    fun advertise(port: Int) {
        val service = NsdServiceInfo().also {
            it.serviceName = "DroidDeck · " + Build.MODEL
            it.serviceType = type
            it.port = port
        }
        runCatching { nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration) }
    }

    private fun resolveNext() {
        if (closed || resolving) return
        val next = pending.values.firstOrNull() ?: return
        resolving = true
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) = finish(null)
            override fun onServiceResolved(info: NsdServiceInfo) = finish(info)
            private fun finish(info: NsdServiceInfo?) {
                if (pending.remove(next.serviceName, next) && info?.host != null && !closed)
                    hosts[next.serviceName] = InetSocketAddress(info.host, info.port)
                resolving = false
                resolveNext()
            }
        })
    }

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            pending[info.serviceName] = info
            resolveNext()
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            pending.remove(info.serviceName)
            hosts.remove(info.serviceName)
        }
    }

    fun search() {
        runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery) }
    }

    fun close() {
        closed = true
        runCatching { nsd.stopServiceDiscovery(discovery) }
        runCatching { nsd.unregisterService(registration) }
    }
}
