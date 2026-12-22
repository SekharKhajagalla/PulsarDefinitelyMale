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

    private val _status = MutableStateFlow("DISCONNECTED")
    val status = _status.asStateFlow()

    inner class LocalBinder : Binder() {
        fun getService(): BikeBleService = this@BikeBleService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        startForeground(101, buildNotification("Waiting for Pulsar cluster..."))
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

    fun startScanAndConnect() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val scanner = adapter.bluetoothLeScanner ?: return
        _status.value = "SCANNING..."

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner.startScan(null, settings, object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name ?: return
                if (name.contains("PULSAR", ignoreCase = true) ||
                    name.contains("BAJAJ", ignoreCase = true)
                ) {
                    scanner.stopScan(this)
                    _status.value = "CONNECTING TO $name..."
                    gatt = result.device.connectGatt(
                        this@BikeBleService,
                        false,
                        gattCallback,
                        BluetoothDevice.TRANSPORT_LE
                    )
                }
            }
        })
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _status.value = "CONNECTED (MTU...)"
                g.requestMtu(256)
            } else {
                _status.value = "DISCONNECTED — RETRYING"
                scope.launch {
                    delay(4000)
                    startScanAndConnect()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(OtcBleProtocol.SERVICE_UUID) ?: return
            tbtChar = svc.getCharacteristic(OtcBleProtocol.TBT_NAV_UUID)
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

    override fun onDestroy() {
        scope.cancel()
        gatt?.close()
        super.onDestroy()
    }
}
