package com.pulsar.definitelymale

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pulsar.definitelymale.ble.BikeBleService

class MainActivity : ComponentActivity() {

    private var bleService by mutableStateOf<BikeBleService?>(null)
    private var isBound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as BikeBleService.LocalBinder
            bleService = binder.getService()
            isBound = true
            bleService?.refreshPermissionsAndListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bleService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PulsarDashboardScreen(
                    service = bleService,
                    onPermissionsGranted = { startAndBindBleService() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasBlePermissions()) {
            startAndBindBleService()
            bleService?.refreshPermissionsAndListeners()
        }
    }

    override fun onDestroy() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onDestroy()
    }

    private fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun startAndBindBleService() {
        val intent = Intent(this, BikeBleService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
            try { startService(intent) } catch (_: Exception) {}
        }
        if (!isBound) {
            bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
    }
}

@Composable
private fun PulsarDashboardScreen(
    service: BikeBleService?,
    onPermissionsGranted: () -> Unit
) {
    val context = LocalContext.current

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.READ_CALL_LOG)
            add(Manifest.permission.READ_CONTACTS)
        }.toTypedArray()
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onPermissionsGranted()
    }

    LaunchedEffect(Unit) {
        val missing = requiredPermissions.any {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing) {
            permLauncher.launch(requiredPermissions)
        } else {
            onPermissionsGranted()
        }
    }

    val isLinked by (service?.isLinked ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
    val status by (service?.status ?: remember { kotlinx.coroutines.flow.MutableStateFlow("INITIALIZING...") }).collectAsState()
    val deviceName by (service?.connectedDeviceName ?: remember { kotlinx.coroutines.flow.MutableStateFlow("") }).collectAsState()
    val batteryPct by (service?.batteryPercent ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0) }).collectAsState()
    val batteryBars by (service?.batteryBars ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0) }).collectAsState()
    val signalBars by (service?.signalBars ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0) }).collectAsState()
    val callState by (service?.callStateText ?: remember { kotlinx.coroutines.flow.MutableStateFlow("Idle") }).collectAsState()
    val navStatus by (service?.navStatus ?: remember { kotlinx.coroutines.flow.MutableStateFlow("Google Maps idle") }).collectAsState()
    val lastAlert by (service?.lastAlert ?: remember { kotlinx.coroutines.flow.MutableStateFlow("Waiting for SMS / WhatsApp...") }).collectAsState()

    val statusColor = when {
        isLinked -> Color(0xFF00E676)
        status.contains("SCAN", ignoreCase = true) || status.contains("CONNECT", ignoreCase = true) || status.contains("LINK", ignoreCase = true) -> Color(0xFFFFB300)
        else -> Color(0xFFFF5252)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0E14))
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Pulsar Ride Connect",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        // BLE Connection Hero Card
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF151A24)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = if (isLinked) "BLE CONNECTED" else status,
                        color = statusColor,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (deviceName.isNotBlank()) {
                    Text(
                        text = "Cluster: $deviceName",
                        color = Color(0xFFB0BEC5),
                        fontSize = 14.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { service?.startScanAndConnect() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isLinked) "Reconnect" else "Connect Bike", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                    if (isLinked) {
                        OutlinedButton(
                            onClick = { service?.disconnect() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Disconnect", color = Color(0xFFFF5252))
                        }
                    }
                }
            }
        }

        // Live Telemetry Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            InfoCard(
                title = "Phone Battery",
                value = "$batteryPct%",
                subtitle = "$batteryBars / 4 bars",
                modifier = Modifier.weight(1f)
            )
            InfoCard(
                title = "SIM Signal",
                value = "$signalBars / 4",
                subtitle = "Live tower",
                modifier = Modifier.weight(1f)
            )
        }

        InfoCard(
            title = "Live Call Status",
            value = callState,
            subtitle = "Auto Caller ID to cluster",
            modifier = Modifier.fillMaxWidth()
        )

        InfoCard(
            title = "Google Maps Turn-by-Turn",
            value = navStatus,
            subtitle = "Auto-synced when navigation starts",
            modifier = Modifier.fillMaxWidth()
        )

        InfoCard(
            title = "Last SMS / WhatsApp Alert",
            value = lastAlert,
            subtitle = "Auto-forwarded to cluster envelope icon",
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E88E5)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Enable Notification Access (Maps, WhatsApp, SMS)", color = Color.White)
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF151A24)),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(text = title, color = Color(0xFF90A4AE), fontSize = 12.sp)
            Text(text = value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, color = Color(0xFF607D8B), fontSize = 11.sp)
        }
    }
}
