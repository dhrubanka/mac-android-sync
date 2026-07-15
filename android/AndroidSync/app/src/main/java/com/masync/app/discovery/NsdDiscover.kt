package com.masync.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.util.concurrent.atomic.AtomicReference

class NsdDiscover(context: Context) {
    private val nsd: NsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val discoveryListenerRef = AtomicReference<NsdManager.DiscoveryListener?>(null)

    fun browse(onFound: (String, String, Int) -> Unit) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, error: Int) {
                Log.e("masync", "NSD discovery start failed: error=$error")
            }
            override fun onStopDiscoveryFailed(serviceType: String?, error: Int) {
                Log.e("masync", "NSD discovery stop failed: error=$error")
            }
            override fun onDiscoveryStarted(serviceType: String?) {
                Log.i("masync", "NSD discovery started: $serviceType")
            }
            override fun onDiscoveryStopped(serviceType: String?) {
                Log.i("masync", "NSD discovery stopped: $serviceType")
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                Log.i("masync", "NSD service found: ${info.serviceName} type=${info.serviceType}")
                resolve(info, onFound)
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                Log.w("masync", "NSD service lost: ${info.serviceName}")
            }
        }
        discoveryListenerRef.set(listener)
        nsd.discoverServices("_masync._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun resolve(info: NsdServiceInfo, onResolved: (String, String, Int) -> Unit) {
        Log.i("masync", "NSD resolving: ${info.serviceName}")
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                Log.e("masync", "NSD resolve FAILED: ${info?.serviceName} error=$errorCode")
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host?.hostAddress
                val port = info.port
                Log.i("masync", "NSD resolved OK: ${info.serviceName} host=$host port=$port")
                if (host != null) {
                    onResolved(info.serviceName, host, port)
                } else {
                    Log.e("masync", "NSD resolved but host is null for ${info.serviceName}")
                }
            }
        }
        nsd.resolveService(info, resolveListener)
    }

    fun stop() { discoveryListenerRef.get()?.let { nsd.stopServiceDiscovery(it) } }
}