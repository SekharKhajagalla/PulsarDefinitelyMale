package com.pulsar.definitelymale.ble

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Intent
import android.os.Binder
import android.os.IBinder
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
    private var alertsChar: BluetoothGattCharacteristic? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null
    private var scanJob: Job? = null
    private var isScanning = false

    private val _status = MutableStateFlow("DISCONNECTED")
    val status = _status.asStateFlow()

    private val _isLinked = MutableStateFlow(false)
    val isLinked = _isLinked.asStateFlow()

    private val _lastAlert = MutableStateFlow("No alerts sent yet")
    val lastAlert = _lastAlert.asStateFlow()

    inner class LocalBinder : Binder() {
        fun getService(): BikeBleService = this@BikeBleService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        startForeground(101, buildNotification("Ready to connect to PULSAR9779"))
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
            alertsChar = svc.getCharacteristic(OtcBleProtocol.ALERTS_UUID)
            _isLinked.value = true
            _status.value = "LINKED TO OTC CLUSTER"
        }
    }

    fun sendTurnByTurn(frame: ByteArray) {
        val g = gatt ?: return
        val ch = tbtChar ?: return
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        ch.value = frame
        g.writeCharacteristic(ch)
    }

    fun sendAlert(type: String, title: String, text: String) {
        val cleanTitle = title.replace(Regex("[^\\x20-\\x7E]"), "").take(18)
        val cleanText = text.replace(Regex("[^\\x20-\\x7E]"), "").take(24)
        val summary = "[$type] $cleanTitle: $cleanText"
        _lastAlert.value = summary

        val g = gatt ?: return
        val ch = alertsChar ?: return
        val payload = summary.take(48).toByteArray(Charsets.US_ASCII)
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        ch.value = payload
        g.writeCharacteristic(ch)
    }

    override fun onDestroy() {
        stopScan()
        scope.cancel()
        gatt?.close()
        super.onDestroy()
    }
}
