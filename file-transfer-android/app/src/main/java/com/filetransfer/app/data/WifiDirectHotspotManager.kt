package com.filetransfer.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

data class InstantHotspotState(
    val isActive: Boolean = false,
    val isStarting: Boolean = false,
    val ssid: String? = null,
    val passphrase: String? = null,
    val error: String? = null
) {
    val wifiQrString: String?
        get() = if (!ssid.isNullOrBlank() && !passphrase.isNullOrBlank()) {
            buildWifiQrString(ssid, passphrase)
        } else {
            null
        }

    companion object {
        fun buildWifiQrString(ssid: String, passphrase: String): String {
            val escSsid = ssid.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:")
            val escPass = passphrase.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:")
            return "WIFI:T:WPA;S:$escSsid;P:$escPass;;"
        }
    }
}

data class HotspotConnectionResult(
    val network: Network,
    val gatewayIp: String? = null
)

/**
 * Zero-data offline Wi-Fi Direct / Local-Only Hotspot coordinator.
 *
 * Uses Android's `WifiManager.startLocalOnlyHotspot` (API 26+) on the sender so ANY nearby
 * Android, iPhone, macOS, or Windows PC can join a temporary WPA2 peer link when no shared
 * Wi-Fi router exists or when public Wi-Fi AP Client Isolation blocks LAN sockets.
 *
 * Enforces strict single-reservation ownership and cleanup so no hotspot or ConnectivityManager
 * callback ever leaks when transfers finish or screen closes.
 */
class WifiDirectHotspotManager(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(false)

    @Volatile
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null

    @Volatile
    private var p2pManagerRef: WifiP2pManager? = null

    @Volatile
    private var p2pChannel: WifiP2pManager.Channel? = null

    @Volatile
    private var joinedNetworkCallback: ConnectivityManager.NetworkCallback? = null

    fun hasHotspotPermission(): Boolean {
        val changeWifi = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CHANGE_WIFI_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val proximityPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
        return changeWifi && proximityPerm
    }

    @SuppressLint("MissingPermission")
    suspend fun startLocalHotspot(): InstantHotspotState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return InstantHotspotState(error = "Instant Hotspot requires Android 8.0 or higher")
        }
        if (!hasHotspotPermission()) {
            return InstantHotspotState(error = "Allow Nearby Wi-Fi permission to start Instant Hotspot")
        }
        stopLocalHotspot()

        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return InstantHotspotState(error = "Wi-Fi service unavailable on this device")
        if (!wifi.isWifiEnabled) {
            return InstantHotspotState(error = "Turn ON Wi-Fi first to create Instant Hotspot")
        }

        val result = CompletableDeferred<InstantHotspotState>()
        try {
            @Suppress("DEPRECATION")
            wifi.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                        hotspotReservation = reservation
                        active.set(true)
                        val ssid: String?
                        val pass: String?
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val softAp = reservation.softApConfiguration
                            @Suppress("DEPRECATION")
                            ssid = softAp.ssid
                            pass = softAp.passphrase
                        } else {
                            @Suppress("DEPRECATION")
                            val cfg = reservation.wifiConfiguration
                            @Suppress("DEPRECATION")
                            ssid = cfg?.SSID?.removeSurrounding("\"")
                            @Suppress("DEPRECATION")
                            pass = cfg?.preSharedKey?.removeSurrounding("\"")
                        }
                        if (!ssid.isNullOrBlank()) {
                            result.complete(
                                InstantHotspotState(
                                    isActive = true,
                                    ssid = ssid,
                                    passphrase = pass
                                )
                            )
                        } else {
                            stopLocalHotspot()
                            result.complete(InstantHotspotState(error = "Hotspot started without readable SSID"))
                        }
                    }

                    override fun onStopped() {
                        active.set(false)
                        hotspotReservation = null
                    }

                    override fun onFailed(reason: Int) {
                        active.set(false)
                        val reasonMsg = when (reason) {
                            ERROR_TETHERING_DISALLOWED -> "Hotspot tethering blocked by system policy"
                            ERROR_INCOMPATIBLE_MODE -> "Turn off Mobile Hotspot tethering first, then retry"
                            ERROR_NO_CHANNEL -> "No free Wi-Fi channel available right now"
                            else -> "Could not start Instant Hotspot (code $reason)"
                        }
                        if (!result.isCompleted) {
                            result.complete(InstantHotspotState(error = reasonMsg))
                        }
                    }
                },
                mainHandler
            )
        } catch (t: Throwable) {
            stopLocalHotspot()
            val p2pFallback = startWifiDirectGroupFallback()
            if (p2pFallback.isActive) return p2pFallback
            return InstantHotspotState(
                error = t.message ?: p2pFallback.error ?: "Turn off existing Mobile Hotspot and allow Nearby permission"
            )
        }

        val primary = withTimeoutOrNull(8_000L) { result.await() }
        if (primary != null && primary.isActive) {
            return primary
        }
        stopLocalHotspot()
        // Cross-OEM fallback (OnePlus ColorOS / Xiaomi / Vivo / Samsung): Wi-Fi Direct SoftAP Group (`DIRECT-...`)
        val p2pFallback = startWifiDirectGroupFallback()
        if (p2pFallback.isActive) {
            return p2pFallback
        }
        return primary ?: InstantHotspotState(
            error = p2pFallback.error ?: "Instant Hotspot unavailable — turn off regular Mobile Hotspot and retry"
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun startWifiDirectGroupFallback(): InstantHotspotState {
        if (!hasHotspotPermission()) {
            return InstantHotspotState(error = "Nearby permission required")
        }
        val mgr = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            ?: return InstantHotspotState(error = "Wi-Fi Direct unavailable on this device")
        val ch = try {
            mgr.initialize(appContext, Looper.getMainLooper(), null)
        } catch (_: Throwable) {
            null
        } ?: return InstantHotspotState(error = "Could not open Wi-Fi Direct channel")

        p2pManagerRef = mgr
        p2pChannel = ch

        val created = CompletableDeferred<Boolean>()
        try {
            // Clear any stale orphaned group before creating a fresh one
            val cleared = CompletableDeferred<Boolean>()
            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { cleared.complete(true) }
                override fun onFailure(reason: Int) { cleared.complete(false) }
            })
            withTimeoutOrNull(1_200L) { cleared.await() }

            mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { if (!created.isCompleted) created.complete(true) }
                override fun onFailure(reason: Int) { if (!created.isCompleted) created.complete(false) }
            })
        } catch (t: Throwable) {
            stopLocalHotspot()
            return InstantHotspotState(error = t.message ?: "Wi-Fi Direct group creation blocked")
        }

        val ok = withTimeoutOrNull(5_000L) { created.await() } == true
        if (!ok) {
            stopLocalHotspot()
            return InstantHotspotState(error = "Turn off Mobile Hotspot (and allow Location on Android <=12), then retry")
        }

        for (attempt in 0 until 4) {
            val infoDeferred = CompletableDeferred<WifiP2pGroup?>()
            try {
                mgr.requestGroupInfo(ch) { group ->
                    if (!infoDeferred.isCompleted) infoDeferred.complete(group)
                }
            } catch (_: Throwable) {
                if (!infoDeferred.isCompleted) infoDeferred.complete(null)
            }
            val group = withTimeoutOrNull(1_500L) { infoDeferred.await() }
            val ssid = group?.networkName
            val pass = group?.passphrase
            if (!ssid.isNullOrBlank() && !pass.isNullOrBlank()) {
                active.set(true)
                return InstantHotspotState(
                    isActive = true,
                    ssid = ssid,
                    passphrase = pass
                )
            }
            delay(250)
        }
        stopLocalHotspot()
        return InstantHotspotState(error = "Wi-Fi Direct created without readable SSID")
    }

    /**
     * Connects an Android 10+ receiver directly to a peer's temporary Local-Only Hotspot
     * (credentials received over BLE GATT or QR) and returns the Network + dynamically allocated AP gateway IP.
     */
    suspend fun joinTemporaryHotspot(ssid: String, passphrase: String): HotspotConnectionResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi != null && !wifi.isWifiEnabled) return null
        leaveTemporaryHotspot()
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null

        val deferred = CompletableDeferred<Network?>()
        return try {
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(passphrase)
                .build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!deferred.isCompleted) deferred.complete(network)
                }

                override fun onUnavailable() {
                    if (!deferred.isCompleted) deferred.complete(null)
                }
            }
            joinedNetworkCallback = cb
            cm.requestNetwork(request, cb)
            val net = withTimeoutOrNull(25_000L) { deferred.await() }
            if (net == null) {
                leaveTemporaryHotspot()
                return null
            }
            val lp = try { cm.getLinkProperties(net) } catch (_: Throwable) { null }
            val gw = lp?.routes
                ?.firstOrNull { it.gateway != null && it.gateway is java.net.Inet4Address }
                ?.gateway?.hostAddress
                ?: lp?.dhcpServerAddress?.hostAddress
                ?: lp?.linkAddresses
                    ?.firstOrNull { it.address is java.net.Inet4Address }
                    ?.address?.hostAddress
                    ?.let { ip ->
                        val parts = ip.split(".")
                        if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}.1" else null
                    }
            HotspotConnectionResult(network = net, gatewayIp = gw)
        } catch (_: Throwable) {
            leaveTemporaryHotspot()
            null
        }
    }

    fun leaveTemporaryHotspot() {
        val cb = joinedNetworkCallback ?: return
        joinedNetworkCallback = null
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        try {
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {}
    }

    fun stopLocalHotspot() {
        active.set(false)
        val res = hotspotReservation
        hotspotReservation = null
        try {
            res?.close()
        } catch (_: Throwable) {}

        val mgr = p2pManagerRef
        val ch = p2pChannel
        p2pManagerRef = null
        p2pChannel = null
        if (mgr != null && ch != null) {
            try {
                mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            try { ch.close() } catch (_: Throwable) {}
                        }
                    }
                    override fun onFailure(reason: Int) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            try { ch.close() } catch (_: Throwable) {}
                        }
                    }
                })
            } catch (_: Throwable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    try { ch.close() } catch (_: Throwable) {}
                }
            }
        }
    }

    fun release() {
        stopLocalHotspot()
        leaveTemporaryHotspot()
    }
}
