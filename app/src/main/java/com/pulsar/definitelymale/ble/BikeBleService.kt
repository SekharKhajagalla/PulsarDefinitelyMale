package com.pulsar.definitelymale.ble

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.provider.ContactsContract
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import com.pulsar.definitelymale.data.BikeProfile
import com.pulsar.definitelymale.data.LocalGarageStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

@SuppressLint("MissingPermission")
class BikeBleService : Service() {

    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private lateinit var store: LocalGarageStore
    private var activeBike: BikeProfile? = null

    private var gatt: BluetoothGatt? = null
    private var tbtChar: BluetoothGattCharacteristic? = null
    private var telemetryChar: BluetoothGattCharacteristic? = null
    private var alertsChar: BluetoothGattCharacteristic? = null
    private var missedCallChar: BluetoothGattCharacteristic? = null
    private var buttonChar: BluetoothGattCharacteristic? = null

    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null
    private var scanJob: Job? = null
    private var startupJob: Job? = null
    private var heartbeatJob: Job? = null
    private var buttonPollJob: Job? = null
    private var isScanning = false
    private var isGattBusy = false
    private var lastPolledHex = ""

    // Live telephony
    private var telephonyManager: TelephonyManager? = null
    private var telephonyCallback: TelephonyCallback? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null
    private var liveSignalBars = 4

    // Live call state
    private var callMode = 0 // 0 = IDLE, 1 = RINGING, 2 = ACTIVE
    private var activeCallerName = ""
    private var lastIncomingNumber = ""
    private var missedCallCount = 0

    // Exposed UI State
    private val _status = MutableStateFlow("DISCONNECTED")
    val status = _status.asStateFlow()

    private val _isLinked = MutableStateFlow(false)
    val isLinked = _isLinked.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow("")
    val connectedDeviceName = _connectedDeviceName.asStateFlow()

    private val _activeBikeLabel = MutableStateFlow("My NS200")
    val activeBikeLabel = _activeBikeLabel.asStateFlow()

    private val _batteryPercent = MutableStateFlow(0)
    val batteryPercent = _batteryPercent.asStateFlow()

    private val _batteryBars = MutableStateFlow(4)
    val batteryBars = _batteryBars.asStateFlow()

    private val _signalBars = MutableStateFlow(4)
    val signalBars = _signalBars.asStateFlow()

    private val _callStateText = MutableStateFlow("Idle")
    val callStateText = _callStateText.asStateFlow()

    private val _lastAlert = MutableStateFlow("Waiting for SMS / WhatsApp...")
    val lastAlert = _lastAlert.asStateFlow()

    private val _navStatus = MutableStateFlow("Google Maps idle")
    val navStatus = _navStatus.asStateFlow()

    private val _lastButtonHex = MutableStateFlow("Connect bike & press Mode...")
    val lastButtonHex = _lastButtonHex.asStateFlow()

    inner class LocalBinder : Binder() {
        fun getService(): BikeBleService = this@BikeBleService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = LocalGarageStore(applicationContext)
        store.ensureDefaultProfile()
        reloadActiveBike()

        startForegroundSafe("Ready to connect to ${_activeBikeLabel.value}")
        updateBatterySnapshot()
        registerTelephonyListeners()
        tryAttachAlreadyConnected()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        reloadActiveBike()
        startForegroundSafe(
            if (_isLinked.value) "Connected to ${_connectedDeviceName.value}"
            else "Ready for ${_activeBikeLabel.value}"
        )
        if (!_isLinked.value) {
            tryAttachAlreadyConnected()
        }
        return START_STICKY
    }

    private fun reloadActiveBike() {
        activeBike = store.getActiveBike()
        _activeBikeLabel.value = activeBike?.let { "${it.nickname} (${it.bleName.ifBlank { it.model }})" }
            ?: "Pulsar Cluster"
    }

    fun switchActiveBike(bikeId: String) {
        store.activeBikeId = bikeId
        reloadActiveBike()
        disconnect()
        startScanAndConnect()
    }

    private fun startForegroundSafe(text: String) {
        try {
            val notif = buildNotification(text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    101,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(101, notif)
            }
        } catch (_: Exception) {
        }
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(101, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(text: String): Notification {
        val chId = "pulsar_ble_channel"
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(chId, "Pulsar BLE Link", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, chId)
            .setContentTitle("Pulsar Definitely Male")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }

    private fun updateBatterySnapshot(): Int {
        val bm = getSystemService(BatteryManager::class.java) ?: return _batteryBars.value
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        val bars = when {
            pct <= 25 -> 1
            pct <= 50 -> 2
            pct <= 75 -> 3
            else -> 4
        }
        _batteryPercent.value = pct
        _batteryBars.value = bars
        return bars
    }

    private fun lookupContactName(phoneNumber: String?): String {
        if (phoneNumber.isNullOrBlank()) return "Incoming Call"
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber)
            )
            contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else phoneNumber
            } ?: phoneNumber
        } catch (_: Exception) {
            phoneNumber
        }
    }

    private fun handleCallStateChanged(state: Int, incomingNumber: String?) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (!incomingNumber.isNullOrBlank()) {
                    lastIncomingNumber = incomingNumber
                }
                val display = lookupContactName(lastIncomingNumber.ifBlank { incomingNumber })
                callMode = 1
                activeCallerName = display
                _callStateText.value = "Ringing: $display"
                sendTelemetryNow()
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                val display = activeCallerName.ifBlank {
                    lookupContactName(lastIncomingNumber.ifBlank { incomingNumber })
                }
                callMode = 2
                activeCallerName = display
                _callStateText.value = "Active: $display"
                sendTelemetryNow()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                val wasRinging = (callMode == 1)
                val missedName = activeCallerName.ifBlank { lastIncomingNumber.ifBlank { "Missed Call" } }
                val missedNum = lastIncomingNumber

                callMode = 0
                activeCallerName = ""
                lastIncomingNumber = ""
                _callStateText.value = "Idle"
                sendTelemetryNow()

                if (wasRinging) {
                    missedCallCount = (missedCallCount + 1).coerceAtMost(99)
                    scope.launch {
                        delay(350L)
                        sendMissedCall(missedName, missedNum)
                    }
                }
            }
        }
    }
    private fun registerTelephonyListeners() {
        val tm = getSystemService(TelephonyManager::class.java) ?: return
        telephonyManager = tm
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(),
                    TelephonyCallback.SignalStrengthsListener,
                    TelephonyCallback.CallStateListener {
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                        val lvl = signalStrength.level.coerceIn(0, 4)
                        liveSignalBars = lvl
                        _signalBars.value = lvl
                    }

                    override fun onCallStateChanged(state: Int) {
                        handleCallStateChanged(state, null)
                    }
                }
                telephonyCallback = cb
                tm.registerTelephonyCallback(mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                        signalStrength?.let {
                            val lvl = it.level.coerceIn(0, 4)
                            liveSignalBars = lvl
                            _signalBars.value = lvl
                        }
                    }

                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        handleCallStateChanged(state, phoneNumber)
                    }
                }
                legacyPhoneStateListener = listener
                @Suppress("DEPRECATION")
                tm.listen(
                    listener,
                    PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_CALL_STATE
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun unregisterTelephonyListeners() {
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

    fun refreshPermissionsAndListeners() {
        reloadActiveBike()
        unregisterTelephonyListeners()
        registerTelephonyListeners()
        updateBatterySnapshot()
        if (!_isLinked.value) {
            tryAttachAlreadyConnected()
        }
    }

    private fun matchesActiveBike(device: BluetoothDevice): Boolean {
        val target = activeBike
        val devAddr = device.address.orEmpty()
        val devName = device.name.orEmpty()

        if (target != null && target.bleAddress.isNotBlank() &&
            devAddr.equals(target.bleAddress, ignoreCase = true)
        ) {
            return true
        }
        if (target != null && target.bleName.isNotBlank() &&
            devName.contains(target.bleName, ignoreCase = true)
        ) {
            return true
        }
        return devName.contains("PULSAR", ignoreCase = true) ||
            devName.contains("PULSOR", ignoreCase = true) ||
            devName.contains("BAJAJ", ignoreCase = true) ||
            devName.contains("9779", ignoreCase = true)
    }

    private fun rememberConnectedDeviceOnActiveBike(device: BluetoothDevice) {
        val target = activeBike ?: return
        val newName = device.name.orEmpty().ifBlank { target.bleName }
        val newAddr = device.address.orEmpty().ifBlank { target.bleAddress }
        if (newName != target.bleName || newAddr != target.bleAddress) {
            val updated = target.copy(bleName = newName, bleAddress = newAddr)
            activeBike = updated
            store.saveBike(updated)
            _activeBikeLabel.value = "${updated.nickname} (${updated.bleName.ifBlank { updated.model }})"
        }
    }

    fun tryAttachAlreadyConnected(): Boolean {
        if (gatt != null && telemetryChar != null) {
            _isLinked.value = true
            val label = _connectedDeviceName.value.ifBlank { activeBike?.bleName.orEmpty().ifBlank { "PULSAR" } }
            _status.value = "CONNECTED TO $label"
            return true
        }

        val bm = getSystemService(BluetoothManager::class.java) ?: return false
        val alreadyConnected = try {
            bm.getConnectedDevices(BluetoothProfile.GATT)
        } catch (_: Exception) {
            emptyList()
        }

        val bike = alreadyConnected.firstOrNull { matchesActiveBike(it) } ?: return false
        stopScan()
        val label = bike.name.orEmpty().ifBlank { bike.address }
        _connectedDeviceName.value = label
        _status.value = "LINKING $label..."
        gatt?.close()
        gatt = bike.connectGatt(
            this@BikeBleService,
            false,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE
        )
        return true
    }

    private fun stopBackgroundJobs() {
        startupJob?.cancel()
        startupJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        buttonPollJob?.cancel()
        buttonPollJob = null
        isGattBusy = false
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _isLinked.value) {
                if (!isGattBusy) {
                    sendTelemetryNow()
                }
                delay(3000L)
            }
        }
    }

    private fun startButtonPolling() {
        buttonPollJob?.cancel()
        val ch = buttonChar ?: run {
            _lastButtonHex.value = "0a10 characteristic not found"
            return
        }
        val canRead = (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0
        if (!canRead) {
            _lastButtonHex.value = "0a10 listening (notify only)"
            return
        }
        _lastButtonHex.value = "Polling 0a10 every 700ms..."
        buttonPollJob = scope.launch {
            while (isActive && _isLinked.value) {
                val g = gatt ?: break
                if (!isGattBusy) {
                    try {
                        isGattBusy = true
                        val started = g.readCharacteristic(ch)
                        if (!started) isGattBusy = false
                    } catch (_: Exception) {
                        isGattBusy = false
                    }
                }
                delay(700L)
            }
        }
    }

    private fun sendTelemetryNow() {
        val g = gatt ?: return
        val ch = telemetryChar ?: return
        val bat = updateBatterySnapshot()
        val sig = liveSignalBars.coerceIn(0, 4)
        val frame = OtcBleProtocol.buildTelemetryFrame(
            batteryBars = bat,
            signalBars = sig,
            callMode = callMode,
            callerName = activeCallerName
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
        @Suppress("DEPRECATION")
        ch.value = data
        return try {
            isGattBusy = true
            @Suppress("DEPRECATION")
            val ok = g.writeCharacteristic(ch)
            if (!ok) isGattBusy = false
            ok
        } catch (_: Exception) {
            isGattBusy = false
            false
        }
    }

    private suspend fun subscribeAllNotifyCharsSequential(g: BluetoothGatt, svc: BluetoothGattService) {
        val notifyChars = svc.characteristics.filter {
            (it.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                (it.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        }

        for (ch in notifyChars) {
            if (!_isLinked.value || gatt != g) break
            try {
                g.setCharacteristicNotification(ch, true)
                val cccd = ch.getDescriptor(CCCD_UUID) ?: continue
                val isIndicate = (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0
                val value = if (isIndicate) {
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                } else {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                }
                isGattBusy = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, value)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = value
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
                delay(300L)
                isGattBusy = false
            } catch (_: Exception) {
                isGattBusy = false
            }
        }
    }

    private fun shortUuid(uuid: UUID): String {
        val s = uuid.toString().uppercase()
        return if (s.length >= 8) s.substring(4, 8) else s
    }

    private fun handleButtonBytes(uuid: UUID, data: ByteArray, source: String) {
        if (data.isEmpty()) return
        val hex = data.joinToString(" ") { "%02X".format(it) }
        if (source == "POLL" && hex == lastPolledHex) return
        lastPolledHex = hex
        _lastButtonHex.value = "${shortUuid(uuid)} $source: $hex"
    }

    fun stopScan() {
        scanJob?.cancel()
        activeCallback?.let { cb ->
            try {
                activeScanner?.stopScan(cb)
            } catch (_: Exception) {
            }
        }
        activeCallback = null
        isScanning = false
    }

    fun startScanAndConnect() {
        if (isScanning) return
        reloadActiveBike()
        if (tryAttachAlreadyConnected()) return

        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: run {
            _status.value = "BLUETOOTH OFF"
            return
        }
        if (!adapter.isEnabled) {
            _status.value = "TURN ON BLUETOOTH"
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            _status.value = "BLE UNAVAILABLE"
            return
        }

        stopBackgroundJobs()
        gatt?.close()
        gatt = null
        _isLinked.value = false
        activeScanner = scanner
        isScanning = true
        _status.value = "SCANNING FOR ${activeBike?.nickname?.uppercase() ?: "PULSAR"}..."

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name.orEmpty()
                val hasOtcUuid = result.scanRecord?.serviceUuids?.any {
                    it.uuid == OtcBleProtocol.SERVICE_UUID
                } == true

                if (matchesActiveBike(result.device) || (activeBike?.bleAddress.isNullOrBlank() && hasOtcUuid)) {
                    stopScan()
                    val label = name.ifBlank { result.device.address }
                    _connectedDeviceName.value = label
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
                _status.value = "SCAN ERROR ($errorCode)"
            }
        }

        activeCallback = callback
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, callback)

        scanJob = scope.launch {
            delay(15000L)
            if (isScanning) {
                stopScan()
                _status.value = "NOT FOUND — TAP CONNECT"
            }
        }
    }

    fun disconnect() {
        stopBackgroundJobs()
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _isLinked.value = false
        _status.value = "DISCONNECTED"
        updateNotification("Disconnected")
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                val label = g.device?.name.orEmpty().ifBlank { _connectedDeviceName.value.ifBlank { "PULSAR" } }
                _connectedDeviceName.value = label
                _status.value = "DISCOVERING $label..."
                scope.launch {
                    delay(400L)
                    if (gatt == g) g.discoverServices()
                }
            } else {
                stopBackgroundJobs()
                g.close()
                if (gatt == g) gatt = null
                _isLinked.value = false
                _status.value = "DISCONNECTED"
                updateNotification("Disconnected")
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
            buttonChar = svc.getCharacteristic(BUTTON_EVENT_UUID)

            g.device?.let { rememberConnectedDeviceOnActiveBike(it) }

            val label = g.device?.name.orEmpty().ifBlank { _connectedDeviceName.value.ifBlank { "PULSAR" } }
            _connectedDeviceName.value = label
            _isLinked.value = true
            _status.value = "CONNECTED TO $label"
            updateNotification("Connected to $label")

            // Staggered startup so Android's BLE queue never collides
            stopBackgroundJobs()
            startupJob = scope.launch {
                subscribeAllNotifyCharsSequential(g, svc)
                delay(1500L)
                if (_isLinked.value && gatt == g) {
                    startHeartbeat()
                }
                delay(1000L)
                if (_isLinked.value && gatt == g) {
                    startButtonPolling()
                }
            }
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            isGattBusy = false
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            isGattBusy = false
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            handleButtonBytes(characteristic.uuid, characteristic.value ?: return, "RX")
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleButtonBytes(characteristic.uuid, value, "RX")
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            isGattBusy = false
            if (status == BluetoothGatt.GATT_SUCCESS) {
                @Suppress("DEPRECATION")
                handleButtonBytes(characteristic.uuid, characteristic.value ?: return, "POLL")
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            isGattBusy = false
            if (status == BluetoothGatt.GATT_SUCCESS) {
                handleButtonBytes(characteristic.uuid, value, "POLL")
            }
        }
    }

    fun sendMissedCall(callerName: String, callerNumber: String) {
        val g = gatt ?: return
        val ch = missedCallChar ?: return
        val frame = OtcBleProtocol.buildMissedCallPacket(callerName, callerNumber)
        writeChar(g, ch, frame)
    }

    fun updateCallerNameFromNotification(name: String) {
        val clean = name.trim()
        if (
            clean.isBlank() ||
            clean.equals("Incoming call", ignoreCase = true) ||
            clean.contains("missed call", ignoreCase = true) ||
            clean.contains("call ended", ignoreCase = true) ||
            clean.contains("ongoing call", ignoreCase = true)
        ) {
            return
        }
        if (callMode == 0) return

        activeCallerName = clean
        _callStateText.value = if (callMode == 2) "Active: $clean" else "Ringing: $clean"
        sendTelemetryNow()
    }

    fun sendAlert(type: String, title: String, text: String) {
        val summary = "[$type] ${title.take(20)}: ${text.take(26)}"
        _lastAlert.value = summary
        val g = gatt ?: return
        val ch = alertsChar ?: return
        val frame = OtcBleProtocol.buildAlertFrame(type, title, text)
        writeChar(g, ch, frame)
    }

    fun sendNavigationUpdate(
        maneuverOpcode: Int,
        stepMeters: Int,
        totalMeters: Int,
        etaHour: Int,
        etaMin: Int,
        isPm: Boolean,
        streetName: String
    ) {
        _navStatus.value = "$streetName (${stepMeters}m)"
        val g = gatt ?: return
        val ch = tbtChar ?: return
        val frame = OtcBleProtocol.buildTbtFrame(
            maneuverOpcode = maneuverOpcode,
            nextTurnMeters = stepMeters,
            totalMeters = totalMeters,
            etaHour = etaHour,
            etaMin = etaMin,
            isPm = isPm,
            streetName = streetName
        )
        writeChar(g, ch, frame)
    }

    fun stopNavigation() {
        _navStatus.value = "Google Maps idle"
        val g = gatt ?: return
        val ch = tbtChar ?: return
        writeChar(g, ch, OtcBleProtocol.buildTbtStopFrame())
    }

    override fun onDestroy() {
        unregisterTelephonyListeners()
        stopBackgroundJobs()
        stopScan()
        scope.cancel()
        gatt?.close()
        if (instance == this) instance = null
        super.onDestroy()
    }

    companion object {
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val BUTTON_EVENT_UUID: UUID = UUID.fromString("0a10676e-6972-6565-6e69-676e4543544f")

        @Volatile
        var instance: BikeBleService? = null
    }
}
