package com.example.web

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.example.data.local.DiscoveredLanRoom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address

/**
 * Uses Android's built-in NsdManager (DNS-SD / mDNS) to advertise hosted local Wi-Fi rooms
 * and automatically discover nearby Host rooms on the same Wi-Fi network.
 */
class LanRoomDiscovery(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val _discoveredRooms = MutableStateFlow<List<DiscoveredLanRoom>>(emptyList())
    val discoveredRooms: StateFlow<List<DiscoveredLanRoom>> = _discoveredRooms.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun registerHostRoom(roomCode: String, hostName: String, port: Int) {
        unregisterHostRoom()
        val mgr = nsdManager ?: return
        val safeHost = hostName
            .replace(Regex("[^A-Za-z0-9 ]"), "")
            .trim()
            .take(18)
            .ifBlank { "Host" }
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "Aegis_${roomCode}_${safeHost}"
            serviceType = SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.d(TAG, "Registered LAN room service: ${info.serviceName} on port $port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "LAN room registration failed: code=$errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.d(TAG, "Unregistered LAN room service: ${info.serviceName}")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "LAN room unregistration failed: code=$errorCode")
            }
        }
        registrationListener = listener
        try {
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register NSD service: ${e.message}")
            registrationListener = null
        }
    }

    fun unregisterHostRoom() {
        val mgr = nsdManager ?: return
        val listener = registrationListener ?: return
        registrationListener = null
        try {
            mgr.unregisterService(listener)
        } catch (_: Exception) {
        }
    }

    fun startDiscovery() {
        stopDiscovery()
        val mgr = nsdManager ?: return
        _discoveredRooms.value = emptyList()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _isScanning.value = true
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("aegisquiz", ignoreCase = true)) return
                resolveFoundService(mgr, serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                _discoveredRooms.value = _discoveredRooms.value.filterNot {
                    it.serviceName == serviceInfo.serviceName
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isScanning.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isScanning.value = false
                try {
                    mgr.stopServiceDiscovery(this)
                } catch (_: Exception) {
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isScanning.value = false
            }
        }
        discoveryListener = listener
        try {
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start NSD discovery: ${e.message}")
            discoveryListener = null
            _isScanning.value = false
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveFoundService(mgr: NsdManager, serviceInfo: NsdServiceInfo) {
        try {
            mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "Resolve failed for ${info.serviceName}: $errorCode")
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val hostAddr = resolved.host?.let { addr ->
                        if (addr is Inet4Address) addr.hostAddress else addr.hostAddress
                    } ?: return
                    val port = resolved.port
                    if (port <= 0) return

                    val parsed = parseServiceName(resolved.serviceName)
                    val entry = DiscoveredLanRoom(
                        serviceName = resolved.serviceName,
                        roomCode = parsed.first,
                        hostName = parsed.second,
                        hostAddress = hostAddr,
                        port = port
                    )
                    val current = _discoveredRooms.value.filterNot {
                        it.baseUrl == entry.baseUrl || it.serviceName == entry.serviceName
                    }
                    _discoveredRooms.value = current + entry
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Error invoking resolveService: ${e.message}")
        }
    }

    fun stopDiscovery() {
        val mgr = nsdManager ?: return
        val listener = discoveryListener ?: return
        discoveryListener = null
        _isScanning.value = false
        try {
            mgr.stopServiceDiscovery(listener)
        } catch (_: Exception) {
        }
    }

    private fun parseServiceName(raw: String): Pair<String, String> {
        // Expected: Aegis_<CODE>_<HostName> (may have trailing " (2)" from mDNS collision resolution)
        val clean = raw.replace(Regex("""\s*\(\d+\)$"""), "")
        val parts = clean.split("_", limit = 3)
        return if (parts.size >= 3 && parts[0] == "Aegis") {
            parts[1].uppercase().take(6) to parts[2].ifBlank { "Host" }
        } else {
            "LOCAL" to clean.ifBlank { "Aegis Host" }
        }
    }

    companion object {
        private const val TAG = "LanRoomDiscovery"
        private const val SERVICE_TYPE = "_aegisquiz._tcp."
    }
}
