package com.filetransfer.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class BleEndpointPayload(
    val code: String,
    val ip: String,
    val port: Int,
    val name: String,
    val avatarId: String,
    val hotspotSsid: String? = null,
    val hotspotPassphrase: String? = null
)

data class BleServiceBeacon(
    val version: Int,
    val capabilities: Int,
    val code: String
)

/**
 * AirDrop-style BLE 5.0 / 4.x Proximity Discovery & Endpoint Exchange Driver.
 *
 * - Broadcasts compact 8-byte Service Data under a single 128-bit UUID (<= 29 bytes total, fits legacy ADV PDU).
 * - Exposes a lightweight GATT Read characteristic so nearby Android / iOS / Windows / macOS peers
 *   can fetch LAN WebSocket endpoints or Local-Only Hotspot credentials even across isolated subnets.
 * - Strictly enforces runtime permissions, serialized GATT reads, and automatic 45s scan timeout for battery safety.
 */
class BleProximityManager(private val context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val advertisingActive = AtomicBoolean(false)
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var gattServer: BluetoothGattServer? = null
    private val serverClientMtu = ConcurrentHashMap<String, Int>()
    private val gattConnectMutex = Mutex()
    private var endpointJsonBytes: ByteArray = ByteArray(0)

    fun isBluetoothReady(): Boolean {
        val adapter = getAdapter() ?: return false
        return adapter.isEnabled
    }

    /**
     * On Android 11 and below (API <= 30), and some Android 12 OEMs, BLE scanning requires
     * the system Location master toggle to be enabled or scan results stay empty.
     */
    fun needsLocationServiceEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return false
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                !lm.isLocationEnabled
            } else {
                !lm.isProviderEnabled(LocationManager.GPS_PROVIDER) &&
                    !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun hasAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPerm(Manifest.permission.BLUETOOTH_ADVERTISE) && hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPerm(Manifest.permission.BLUETOOTH_SCAN) && hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    fun startAdvertising(
        code: String,
        ip: String,
        port: Int,
        deviceName: String,
        avatarId: String,
        hotspotSsid: String? = null,
        hotspotPassphrase: String? = null
    ): Boolean {
        stopAdvertising()
        val adapter = getAdapter() ?: return false
        if (!adapter.isEnabled || !hasAdvertisePermission()) return false

        val cleanCode = code.filter { it.isDigit() }.take(6)
        if (cleanCode.length != 6) return false

        val payloadJson = JSONObject().apply {
            put("v", 1)
            put("c", cleanCode)
            put("ip", ip)
            put("p", port)
            put("n", deviceName.take(32))
            put("a", avatarId)
            if (!hotspotSsid.isNullOrBlank()) put("ssid", hotspotSsid)
            if (!hotspotPassphrase.isNullOrBlank()) put("pw", hotspotPassphrase)
        }.toString()
        endpointJsonBytes = payloadJson.toByteArray(Charsets.UTF_8)

        val capMask = CAP_LAN_WS or (if (!hotspotSsid.isNullOrBlank()) CAP_HOTSPOT else 0)
        val serviceData = encodeServiceData(cleanCode, capMask) ?: return false

        val bm = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
        return try {
            val server = bm.openGattServer(appContext, object : BluetoothGattServerCallback() {
                override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        serverClientMtu.remove(device.address)
                    }
                }

                override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
                    if (mtu >= 23) {
                        serverClientMtu[device.address] = mtu
                    }
                }

                override fun onCharacteristicReadRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    offset: Int,
                    characteristic: BluetoothGattCharacteristic
                ) {
                    val data = endpointJsonBytes
                    if (characteristic.uuid == GATT_ENDPOINT_UUID) {
                        val mtu = serverClientMtu[device.address] ?: 23
                        val maxChunk = (mtu - 1).coerceAtLeast(20)
                        val slice = if (offset >= data.size) {
                            ByteArray(0)
                        } else {
                            data.copyOfRange(offset, minOf(data.size, offset + maxChunk))
                        }
                        try {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                        } catch (_: Throwable) {}
                    } else {
                        try {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                        } catch (_: Throwable) {}
                    }
                }
            })
            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
                addCharacteristic(
                    BluetoothGattCharacteristic(
                        GATT_ENDPOINT_UUID,
                        BluetoothGattCharacteristic.PROPERTY_READ,
                        BluetoothGattCharacteristic.PERMISSION_READ
                    )
                )
            }
            server?.addService(service)
            gattServer = server

            val bleAdv = adapter.bluetoothLeAdvertiser ?: return false
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
                .build()
            // Keep primary ADV packet <= 31 bytes (3 flags + 18 UUID = 21 bytes) and place
            // Service Data (26 bytes) in the Scan Response to prevent ADVERTISE_FAILED_DATA_TOO_LARGE.
            val advData = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()
            val scanResponse = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceData(ParcelUuid(SERVICE_UUID), serviceData)
                .build()

            val cb = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    advertisingActive.set(true)
                }
                override fun onStartFailure(errorCode: Int) {
                    advertisingActive.set(false)
                }
            }
            advertiseCallback = cb
            advertiser = bleAdv
            bleAdv.startAdvertising(settings, advData, scanResponse, cb)
            true
        } catch (_: Throwable) {
            stopAdvertising()
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopAdvertising() {
        advertisingActive.set(false)
        serverClientMtu.clear()
        val adv = advertiser
        val cb = advertiseCallback
        if (adv != null && cb != null && hasAdvertisePermission()) {
            try { adv.stopAdvertising(cb) } catch (_: Throwable) {}
        }
        advertiser = null
        advertiseCallback = null
        try {
            gattServer?.close()
        } catch (_: Throwable) {}
        gattServer = null
    }

    @SuppressLint("MissingPermission")
    fun scanNearbyBlePeers(maxDurationMs: Long = LocalPeerDiscovery.RADAR_SCAN_WINDOW_MS): Flow<List<DiscoveredNearbyPeer>> = flow {
        val adapter = getAdapter()
        if (adapter == null || !adapter.isEnabled || !hasScanPermission()) {
            emit(emptyList())
            return@flow
        }
        val scanner: BluetoothLeScanner? = try { adapter.bluetoothLeScanner } catch (_: Throwable) { null }
        if (scanner == null) {
            emit(emptyList())
            return@flow
        }

        val discovered = ConcurrentHashMap<String, DiscoveredNearbyPeer>()
        val gattLastAttemptMs = ConcurrentHashMap<String, Long>()
        val activeGattConnections = ConcurrentHashMap<String, BluetoothGatt>()
        val scanStopped = AtomicBoolean(false)

        fun fetchGattEndpoint(device: BluetoothDevice, rssi: Int, advCode: String) {
            val addr = device.address ?: return
            val now = System.currentTimeMillis()
            val prev = gattLastAttemptMs[addr] ?: 0L
            if (now - prev < 12_000L) return
            gattLastAttemptMs[addr] = now
            if (!hasScanPermission() || scanStopped.get()) return

            scope.launch {
                // Serialize GATT connections across OnePlus / Samsung / Xiaomi to eliminate status 133 collisions
                gattConnectMutex.withLock {
                    for (attempt in 0..1) {
                        if (scanStopped.get() || !hasScanPermission()) break
                        val done = CompletableDeferred<Boolean>()
                        var gatt: BluetoothGatt? = null

                        fun closeGattConn(g: BluetoothGatt?) {
                            if (g != null) {
                                try { g.disconnect() } catch (_: Throwable) {}
                                try { g.close() } catch (_: Throwable) {}
                            }
                            activeGattConnections.remove(addr)
                        }

                        try {
                            val readStarted = AtomicBoolean(false)
                            val readHandled = AtomicBoolean(false)

                            @Suppress("DEPRECATION")
                            fun triggerRead(g: BluetoothGatt) {
                                if (!readStarted.compareAndSet(false, true) || scanStopped.get()) return
                                val ch = g.getService(SERVICE_UUID)?.getCharacteristic(GATT_ENDPOINT_UUID)
                                if (ch == null) {
                                    closeGattConn(g)
                                    done.complete(false)
                                    return
                                }
                                try {
                                    if (!g.readCharacteristic(ch)) {
                                        closeGattConn(g)
                                        done.complete(false)
                                    }
                                } catch (_: Throwable) {
                                    closeGattConn(g)
                                    done.complete(false)
                                }
                            }

                            fun handleEndpointBytes(g: BluetoothGatt, bytes: ByteArray?, status: Int) {
                                if (!readHandled.compareAndSet(false, true)) return
                                var parsedOk = false
                                if (status == BluetoothGatt.GATT_SUCCESS && bytes != null && bytes.isNotEmpty()) {
                                    parseEndpointJson(String(bytes, Charsets.UTF_8))?.let { info ->
                                        parsedOk = true
                                        discovered[info.code] = DiscoveredNearbyPeer(
                                            code = info.code.ifBlank { advCode },
                                            name = info.name.ifBlank { "BLE Nearby Device" },
                                            avatar = AvatarChoice.fromId(info.avatarId),
                                            ip = info.ip,
                                            port = info.port,
                                            lastSeenMs = System.currentTimeMillis(),
                                            source = if (!info.hotspotSsid.isNullOrBlank()) "BLE + Instant Hotspot" else "BLE Proximity",
                                            rssi = rssi,
                                            hotspotSsid = info.hotspotSsid,
                                            hotspotPassphrase = info.hotspotPassphrase
                                        )
                                    }
                                }
                                closeGattConn(g)
                                done.complete(parsedOk)
                            }

                            @Suppress("DEPRECATION")
                            gatt = device.connectGatt(
                                appContext,
                                false,
                                object : BluetoothGattCallback() {
                                    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                                        if (scanStopped.get() || status != BluetoothGatt.GATT_SUCCESS) {
                                            closeGattConn(g)
                                            done.complete(false)
                                            return
                                        }
                                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                                            try {
                                                if (!g.discoverServices()) {
                                                    closeGattConn(g)
                                                    done.complete(false)
                                                }
                                            } catch (_: Throwable) {
                                                closeGattConn(g)
                                                done.complete(false)
                                            }
                                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                                            closeGattConn(g)
                                            done.complete(false)
                                        }
                                    }

                                    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                                        if (status != BluetoothGatt.GATT_SUCCESS || scanStopped.get()) {
                                            closeGattConn(g)
                                            done.complete(false)
                                            return
                                        }
                                        val requestedMtu = try { g.requestMtu(512) } catch (_: Throwable) { false }
                                        if (!requestedMtu) {
                                            triggerRead(g)
                                        }
                                    }

                                    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                                        triggerRead(g)
                                    }

                                    override fun onCharacteristicRead(
                                        g: BluetoothGatt,
                                        characteristic: BluetoothGattCharacteristic,
                                        value: ByteArray,
                                        status: Int
                                    ) {
                                        handleEndpointBytes(g, value, status)
                                    }

                                    @Deprecated("Deprecated in API 33")
                                    @Suppress("DEPRECATION")
                                    override fun onCharacteristicRead(
                                        g: BluetoothGatt,
                                        characteristic: BluetoothGattCharacteristic,
                                        status: Int
                                    ) {
                                        handleEndpointBytes(g, characteristic.value, status)
                                    }
                                },
                                BluetoothDevice.TRANSPORT_LE
                            )
                            if (gatt != null) {
                                activeGattConnections[addr] = gatt
                            } else {
                                done.complete(false)
                            }
                            val ok = withTimeoutOrNull(7_000L) { done.await() } == true
                            if (ok) break
                        } catch (_: Throwable) {
                            closeGattConn(gatt)
                        } finally {
                            closeGattConn(gatt)
                        }
                        if (attempt == 0 && !scanStopped.get()) {
                            delay(650)
                        }
                    }
                }
            }
        }

        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val rawData = record.getServiceData(ParcelUuid(SERVICE_UUID))
                val beacon = rawData?.let { decodeServiceData(it) } ?: run {
                    // iOS CoreBluetooth peripheral omits ServiceData; parse FT_<code> from Local Name
                    val devName = record.deviceName?.trim().orEmpty()
                    if (devName.startsWith("FT_")) {
                        val digits = devName.removePrefix("FT_").filter { it.isDigit() }
                        if (digits.length == 6) {
                            BleServiceBeacon(PROTOCOL_VERSION, CAP_LAN_WS, digits)
                        } else null
                    } else null
                } ?: return
                val now = System.currentTimeMillis()
                val existing = discovered[beacon.code]
                if (existing == null || existing.ip.isBlank() || existing.port <= 0) {
                    // Populate preliminary proximity row even before GATT endpoint fetch completes
                    discovered[beacon.code] = DiscoveredNearbyPeer(
                        code = beacon.code,
                        name = existing?.name ?: "Nearby Device (${beacon.code})",
                        avatar = existing?.avatar ?: AvatarChoice.BOY_BEARD,
                        ip = existing?.ip.orEmpty(),
                        port = existing?.port ?: 0,
                        lastSeenMs = now,
                        source = existing?.source ?: "BLE Proximity",
                        rssi = result.rssi,
                        hotspotSsid = existing?.hotspotSsid,
                        hotspotPassphrase = existing?.hotspotPassphrase
                    )
                    fetchGattEndpoint(result.device, result.rssi, beacon.code)
                } else {
                    discovered[beacon.code] = existing.copy(
                        lastSeenMs = now,
                        rssi = result.rssi
                    )
                }
            }

            override fun onScanFailed(errorCode: Int) {
                scanStopped.set(true)
            }
        }

        try {
            val filters = listOf(
                ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
            )
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0L)
                .build()
            scanner.startScan(filters, settings, scanCallback)

            val startedAt = System.currentTimeMillis()
            while (!scanStopped.get() && System.currentTimeMillis() - startedAt < maxDurationMs) {
                val now = System.currentTimeMillis()
                discovered.entries.removeIf { now - it.value.lastSeenMs > 12_000L }
                emit(discovered.values.sortedByDescending { it.rssi ?: -120 })
                delay(750)
            }
        } catch (_: Throwable) {
            emit(emptyList())
        } finally {
            scanStopped.set(true)
            if (hasScanPermission()) {
                try { scanner.stopScan(scanCallback) } catch (_: Throwable) {}
            }
            activeGattConnections.values.forEach { g ->
                try { g.disconnect() } catch (_: Throwable) {}
                try { g.close() } catch (_: Throwable) {}
            }
            activeGattConnections.clear()
        }
    }.flowOn(Dispatchers.IO)

    private fun getAdapter(): BluetoothAdapter? {
        return try {
            (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasPerm(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("F17E0001-4B2A-4D8C-9E3A-102030405060")
        val GATT_ENDPOINT_UUID: UUID = UUID.fromString("F17E0002-4B2A-4D8C-9E3A-102030405060")

        const val PROTOCOL_VERSION = 1
        const val CAP_LAN_WS = 0x01
        const val CAP_HOTSPOT = 0x02
        const val CAP_WEBRTC_CLOUD = 0x04

        /**
         * Packs version + capabilities + 6-digit pair code into an 8-byte payload so
         * 128-bit UUID + flags + Service Data never exceeds Android/iOS 31-byte legacy ADV PDU limit.
         */
        fun encodeServiceData(code: String, capabilities: Int): ByteArray? {
            val digits = code.filter { it.isDigit() }
            if (digits.length != 6) return null
            val out = ByteArray(8)
            out[0] = PROTOCOL_VERSION.toByte()
            out[1] = (capabilities and 0xFF).toByte()
            for (i in 0 until 6) {
                out[2 + i] = digits[i].code.toByte()
            }
            return out
        }

        fun decodeServiceData(bytes: ByteArray): BleServiceBeacon? {
            if (bytes.size < 8) return null
            val ver = bytes[0].toInt() and 0xFF
            if (ver != PROTOCOL_VERSION) return null
            val cap = bytes[1].toInt() and 0xFF
            val sb = StringBuilder(6)
            for (i in 0 until 6) {
                val c = bytes[2 + i].toInt().toChar()
                if (!c.isDigit()) return null
                sb.append(c)
            }
            return BleServiceBeacon(version = ver, capabilities = cap, code = sb.toString())
        }

        fun parseEndpointJson(jsonText: String): BleEndpointPayload? {
            return try {
                val obj = JSONObject(jsonText)
                val code = obj.optString("c").filter { it.isDigit() }.take(6)
                val ip = obj.optString("ip").trim()
                val port = obj.optInt("p", 0)
                if (code.length != 6) return null
                BleEndpointPayload(
                    code = code,
                    ip = ip,
                    port = port,
                    name = obj.optString("n", "Nearby Device"),
                    avatarId = obj.optString("a", AvatarChoice.BOY_BEARD.id),
                    hotspotSsid = obj.optString("ssid", "").ifBlank { null },
                    hotspotPassphrase = obj.optString("pw", "").ifBlank { null }
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
