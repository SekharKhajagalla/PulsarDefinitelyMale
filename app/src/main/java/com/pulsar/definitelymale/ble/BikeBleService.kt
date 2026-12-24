package com.pulsar.definitelymale.ble

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Intent
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@SuppressLint("MissingPermission")
class BikeBleService : Service() {

    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var gatt: BluetoothGatt? = null
    private var tbtChar: BluetoothGattCharacteristic? = null
    private var telemetryChar: BluetoothGattCharacteristic? = null
    private var alertsChar: BluetoothGattCharacteristic? = null
    private var missedCallChar: BluetoothGattCharacteristic? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null
    private var scanJob: Job? = null
    private var heartbeatJob: Job? = null
    private var isScanning = false

    // Live SIM signal tracking
    private var telephonyManager: TelephonyManager? = null
    private var telephonyCallback: TelephonyCallback? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null
    private var liveSignalBars = 4

    // 0 = IDLE, 1 = RINGING (blink only), 2 = LIFTED (duration timer)
    private var callMode = 0
    private var activeCallerName = ""

    private val _status = MutableStateFlow("DISCONNECTED")
    val status = _status.asStateFlow()

    private val _isLinked = MutableStateFlow(false)
    val isLinked = _isLinked.asStateFlow()

    private val _lastAlert = MutableStateFlow("No alerts sent yet")
    val lastAlert = _lastAlert.asStateFlow()

    private val _heartbeatPaused = MutableStateFlow(false)
    val heartbeatPaused = _heartbeatPaused.asStateFlow()

    private val _testBatteryBars = MutableStateFlow(3)
    val testBatteryBars = _testBatteryBars.asStateFlow()

    private val _testSignalBars = MutableStateFlow(4)
    val testSignalBars = _testSignalBars.asStateFlow()

    private val _useManualLevels = MutableStateFlow(false)
    val useManualLevels = _useManualLevels.asStateFlow()

    private val _callerOffset = MutableStateFlow(5)
    val callerOffset = _callerOffset.asStateFlow()

    private val _probeTarget = MutableStateFlow("0410")
    val probeTarget = _probeTarget.asStateFlow()

    private val _probeIndex = MutableStateFlow(0)
    val probeIndex = _probeIndex.asStateFlow()

    private val _probeValue = MutableStateFlow(3)
    val probeValue = _probeValue.asStateFlow()

    private val _probeStatus = MutableStateFlow("Ready to test 0410 byte[0] = 3")
    val probeStatus = _probeStatus.asStateFlow()

    inner class LocalBinder : Binder() {
        fun getService(): BikeBleService = this@BikeBleService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        startForeground(101, buildNotification("Ready to connect to PULSAR9779"))
        registerSignalListener()
        tryAttachAlreadyConnected()
    }

    private fun buildNotification(text: String): Notification {
        val chId = "pulsar_ble_channel"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(chId, "Pulsar BLE Link", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, chId)
            .setContentTitle("Pulsar Definitely Male")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .build()
    }

    private fun registerSignalListener() {
        val tm = getSystemService(TelephonyManager::class.java) ?: return
        telephonyManager = tm
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                        liveSignalBars = signalStrength.level.coerceIn(0, 4)
                    }
                }
                telephonyCallback = cb
                tm.registerTelephonyCallback(mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                        signalStrength?.let {
                            liveSignalBars = it.level.coerceIn(0, 4)
                        }
                    }
                }
                legacyPhoneStateListener = listener
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
            }
        } catch (_: SecurityException) {
            // Permission not granted yet; keep default bar level
        } catch (_: Exception) {
        }
    }

    private fun unregisterSignalListener() {
        val tm = telephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephonyCallback?.let { tm.unregisterTelephonyCallback(it) }
                telephonyCallback = null
            } else {
                @Suppress("DEPRECATION")
                legacyPhoneStateListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
                legacyPhoneStateListener = null
            }
        } catch (_: Exception) {
        }
    }

    private fun getPhoneBatteryBars(): Int {
        val bm = getSystemService(BatteryManager::class.java) ?: return 3
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        return when {
            pct <= 25 -> 1 // 0-25%  -> 1 point
            pct <= 50 -> 2 // 26-50% -> 2 points
            pct <= 75 -> 3 // 51-75% -> 3 points
            else -> 4      // 76-100% -> 4 points (full)
        }
    }

    private fun matchesPulsar(device: BluetoothDevice): Boolean {
        val name = device.name.orEmpty()
        return name.contains("PULSAR", ignoreCase = true) ||
            name.contains("PULSOR", ignoreCase = true) ||
            name.contains("BAJAJ", ignoreCase = true) ||
            name.contains("9779", ignoreCase = true)
    }

    private fun tryAttachAlreadyConnected(): Boolean {
        val bm = getSystemService(BluetoothManager::class.java) ?: return false
        val alreadyConnected = try {
            bm.getConnectedDevices(BluetoothProfile.GATT)
        } catch (_: Exception) {
            emptyList()
        }

        val bike = alreadyConnected.firstOrNull { matchesPulsar(it) } ?: return false
        stopScan()
        val label = bike.name.orEmpty().ifBlank { bike.address }
        _status.value = "ALREADY CONNECTED — LINKING $label..."
        gatt?.close()
        gatt = bike.connectGatt(
            this@BikeBleService,
            false,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE
        )
        return true
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _isLinked.value) {
                if (!_heartbeatPaused.value) {
                    sendTelemetryNow()
                }
                delay(3000L)
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun sendTelemetryNow() {
        val g = gatt ?: return
        val ch = telemetryChar ?: return
        val bat = if (_useManualLevels.value) _testBatteryBars.value else getPhoneBatteryBars()
        val sig = if (_useManualLevels.value) _testSignalBars.value else liveSignalBars
        val frame = OtcBleProtocol.buildTelemetryFrame(
            batteryBars = bat,
            signalBars = sig,
            callMode = callMode,
            callerName = activeCallerName,
            callerOffset = _callerOffset.value
        )
        writeChar(g, ch, frame)
    }

    private fun writeChar(g: BluetoothGatt, ch: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val supportsDefault = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        ch.writeType = if (supportsDefault) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        ch.value = data
        return try {
            g.writeCharacteristic(ch)
        } catch (_: Exception) {
            false
        }
    }

    // --- Call Test Controls ---
    fun triggerIncomingCallTest(name: String = "Test Rider") {
        callMode = 1
        activeCallerName = name
        _heartbeatPaused.value = false
        sendTelemetryNow()
        _lastAlert.value = "RINGING: $name (offset ${_callerOffset.value})"
    }

    fun triggerLiftCallTest() {
        callMode = 2
        if (activeCallerName.isBlank()) activeCallerName = "Test Rider"
        _heartbeatPaused.value = false
        sendTelemetryNow()
        _lastAlert.value = "CALL LIFTED (DURATION): $activeCallerName"
    }

    fun clearCallState() {
        callMode = 0
        activeCallerName = ""
        _heartbeatPaused.value = false
        sendTelemetryNow()
        _lastAlert.value = "Call cleared"
    }

    fun stepCallerOffset(delta: Int) {
        val next = (_callerOffset.value + delta).coerceIn(5, 25)
        _callerOffset.value = next
        _lastAlert.value = "Caller name offset set to byte[$next]"
    }

    // --- Battery & Tower Controls ---
    fun stepTestBattery(delta: Int) {
        _useManualLevels.value = true
        val next = (_testBatteryBars.value + delta).coerceIn(0, 4)
        _testBatteryBars.value = next
        _heartbeatPaused.value = false
        sendTelemetryNow()
        _probeStatus.value = "Sent manual Battery = $next bars"
    }

    fun stepTestSignal(delta: Int) {
        _useManualLevels.value = true
        val next = (_testSignalBars.value + delta).coerceIn(0, 4)
        _testSignalBars.value = next
        _heartbeatPaused.value = false
        sendTelemetryNow()
        _probeStatus.value = "Sent manual Tower = $next bars"
    }

    fun resetToAutoLevels() {
        _useManualLevels.value = false
        _heartbeatPaused.value = false
        sendTelemetryNow()
        _probeStatus.value = "Auto mode: Bat=${getPhoneBatteryBars()} bars, Tower=$liveSignalBars bars"
    }

    // --- Byte Calibrator Controls ---
    fun toggleHeartbeatPause() {
        val paused = !_heartbeatPaused.value
        _heartbeatPaused.value = paused
        _probeStatus.value = if (paused) {
            "Heartbeat PAUSED — test packets stay on meter"
        } else {
            "Heartbeat RUNNING (every 3s)"
        }
    }

    fun toggleProbeTarget() {
        val next = if (_probeTarget.value == "0410") "0210" else "0410"
        _probeTarget.value = next
        _probeStatus.value = "Target $next: byte[${_probeIndex.value}] = ${_probeValue.value}"
    }

    fun stepProbeIndex(delta: Int) {
        val next = (_probeIndex.value + delta).coerceIn(0, 15)
        _probeIndex.value = next
        _probeStatus.value = "Target ${_probeTarget.value}: byte[$next] = ${_probeValue.value}"
    }

    fun stepProbeValue(delta: Int) {
        val next = (_probeValue.value + delta).coerceIn(0, 4)
        _probeValue.value = next
        _probeStatus.value = "Target ${_probeTarget.value}: byte[${_probeIndex.value}] = $next"
    }

    fun fireProbePacket() {
        val g = gatt
        val target = _probeTarget.value
        val ch = if (target == "0210") telemetryChar else alertsChar
        val idx = _probeIndex.value
        val v = _probeValue.value

        if (g == null || ch == null) {
            _probeStatus.value = "BLE NOT LINKED (missing $target char)"
            return
        }

        _heartbeatPaused.value = true
        val size = if (target == "0210") 89 else 48
        val frame = ByteArray(size)
        frame[idx] = v.toByte()
        val ok = writeChar(g, ch, frame)
        _probeStatus.value = if (ok) {
            "SENT $target: byte[$idx] = $v (HB paused)"
        } else {
            "FAILED to send $target byte[$idx] = $v"
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        activeCallback?.let { cb ->
            try { activeScanner?.stopScan(cb) } catch (_: Exception) {}
        }
        activeCallback = null
        isScanning = false
    }

    fun startScanAndConnect() {
        if (isScanning) return
        if (tryAttachAlreadyConnected()) return

        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: run {
            _status.value = "BLUETOOTH OFF"
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            _status.value = "BLE UNAVAILABLE"
            return
        }

        stopHeartbeat()
        gatt?.close()
        gatt = null
        _isLinked.value = false
        activeScanner = scanner
        isScanning = true
        _status.value = "SCANNING (15s)..."

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name.orEmpty()
                val hasOtcUuid = result.scanRecord?.serviceUuids?.any {
                    it.uuid == OtcBleProtocol.SERVICE_UUID
                } == true

                if (hasOtcUuid || matchesPulsar(result.device)) {
                    stopScan()
                    val label = name.ifBlank { result.device.address }
                    _status.value = "CONNECTING TO $label..."
                    gatt = result.device.connectGatt(
                        this@BikeBleService,
                        false,
                        gattCallback,
                        BluetoothDevice.TRANSPORT_LE
                    )
                }
            }

            override fun onScanFailed(errorCode: Int) {
                stopScan()
                _status.value = "SCAN ERROR ($errorCode) — TAP TO RETRY"
            }
        }

        activeCallback = callback
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, callback)

        scanJob = scope.launch {
            delay(15000)
            if (isScanning) {
                stopScan()
                _status.value = "NOT FOUND — TAP TO RETRY"
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _status.value = "CONNECTED — DISCOVERING..."
                g.discoverServices()
            } else {
                stopHeartbeat()
                g.close()
                if (gatt == g) gatt = null
                _isLinked.value = false
                _status.value = "DISCONNECTED (code $status) — TAP TO RETRY"
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _status.value = "SERVICE ERROR ($status)"
                return
            }
            val svc = g.getService(OtcBleProtocol.SERVICE_UUID)
            if (svc == null) {
                _status.value = "CONNECTED (NO OTC SERVICE)"
                return
            }
            tbtChar = svc.getCharacteristic(OtcBleProtocol.TBT_NAV_UUID)
            telemetryChar = svc.getCharacteristic(OtcBleProtocol.TELEMETRY_UUID)
            missedCallChar = svc.getCharacteristic(OtcBleProtocol.MISSED_CALL_UUID)
            alertsChar = svc.getCharacteristic(OtcBleProtocol.ALERTS_UUID)

            _isLinked.value = true
            _status.value = if (telemetryChar != null && alertsChar != null) {
                "LINKED TO OTC CLUSTER"
            } else {
                "LINKED (PARTIAL OTC CHARS)"
            }
            startHeartbeat()
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid == OtcBleProtocol.ALERTS_UUID) {
                val tag = if (status == BluetoothGatt.GATT_SUCCESS) "ACK OK" else "ACK ERR $status"
                _lastAlert.value = "${_lastAlert.value.substringBefore(" | ")} | $tag"
            }
        }
    }

    fun sendTurnByTurn(frame: ByteArray) {
        val g = gatt ?: return
        val ch = tbtChar ?: return
        writeChar(g, ch, frame)
    }

    fun sendAlert(type: String, title: String, text: String) {
        val summary = "[$type] ${title.take(18)}: ${text.take(24)}"
        val g = gatt
        val ch = alertsChar

        if (type.equals("CALL", ignoreCase = true)) {
            callMode = 1
            activeCallerName = title.ifBlank { "Incoming" }
            _heartbeatPaused.value = false
            sendTelemetryNow()
        }

        if (g == null || ch == null) {
            _lastAlert.value = "$summary | TX FAIL (no char)"
            return
        }

        val frame = OtcBleProtocol.buildAlertFrame(type, title, text)
        val ok = writeChar(g, ch, frame)
        _lastAlert.value = if (ok) "$summary | TX SENT" else "$summary | TX FAILED"
    }

    override fun onDestroy() {
        unregisterSignalListener()
        stopHeartbeat()
        stopScan()
        scope.cancel()
        gatt?.close()
        super.onDestroy()
    }
}
