package com.pulsar.definitelymale

import android.Manifest
import android.annotation.SuppressLint
import android.content.*
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.WindowCompat
import com.google.android.gms.location.*
import com.pulsar.definitelymale.ble.BikeBleService
import com.pulsar.definitelymale.ble.BikeNotificationListener
import com.pulsar.definitelymale.ble.OtcBleProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Calendar

private val BgDark = Color(0xFF0B0E14)
private val CardDark = Color(0xFF141923)
private val AccentRed = Color(0xFFFF2E4C)
private val AccentGreen = Color(0xFF22C55E)
private val TextPrimary = Color(0xFFF3F4F6)
private val TextMuted = Color(0xFF9CA3AF)

class MainActivity : ComponentActivity() {

    private var bleService: BikeBleService? = null
    private var isBound = false
    private val bleStatus = MutableStateFlow("DISCONNECTED")
    private val bleLinked = MutableStateFlow(false)
    private val lastAlert = MutableStateFlow("No alerts sent yet")
    private val probeIndex = MutableStateFlow(0)
    private val probeValue = MutableStateFlow(3)
    private val probeStatus = MutableStateFlow("Ready to test byte 0 = 3")
    private val speedKmh = MutableStateFlow(0)
    private val peakSpeedKmh = MutableStateFlow(0)

    private lateinit var fusedClient: FusedLocationProviderClient

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val svc = (service as BikeBleService.LocalBinder).getService()
            bleService = svc
            isBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bleService = null
            isBound = false
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startGpsUpdates()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        fusedClient = LocationServices.getFusedLocationProviderClient(this)

        val intent = Intent(this, BikeBleService::class.java)
        startForegroundService(intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)

        BikeNotificationListener.onAlertReceived = { type, title, text ->
            bleService?.sendAlert(type, title, text)
        }

        BikeNotificationListener.onCallEnded = {
            bleService?.clearCallState()
        }

        BikeNotificationListener.onNavUpdate = { title, text ->
            val cal = Calendar.getInstance()
            val hour = cal.get(Calendar.HOUR).let { if (it == 0) 12 else it }
            val min = cal.get(Calendar.MINUTE)
            val isPm = cal.get(Calendar.AM_PM) == Calendar.PM
            val frame = OtcBleProtocol.buildTbtFrame(
                maneuverOpcode = 0x42,
                nextTurnMeters = 200,
                totalMeters = 1000,
                etaHour = hour,
                etaMin = min,
                isPm = isPm,
                streetName = title.ifBlank { text }
            )
            bleService?.sendTurnByTurn(frame)
        }

        requestAppPermissions()

        setContent {
            LaunchedEffect(bleService) {
                bleService?.let { svc -> svc.status.collect { bleStatus.value = it } }
            }
            LaunchedEffect(bleService) {
                bleService?.let { svc -> svc.isLinked.collect { bleLinked.value = it } }
            }
            LaunchedEffect(bleService) {
                bleService?.let { svc -> svc.lastAlert.collect { lastAlert.value = it } }
            }
            LaunchedEffect(bleService) {
                bleService?.let { svc -> svc.probeIndex.collect { probeIndex.value = it } }
            }
            LaunchedEffect(bleService) {
                bleService?.let { svc -> svc.probeValue.collect { probeValue.value = it } }
            }
            LaunchedEffect(bleService) {
                bleService?.let { svc -> svc.probeStatus.collect { probeStatus.value = it } }
            }

            val status by bleStatus.collectAsState()
            val linked by bleLinked.collectAsState()
            val alertText by lastAlert.collectAsState()
            val pIdx by probeIndex.collectAsState()
            val pVal by probeValue.collectAsState()
            val pStat by probeStatus.collectAsState()
            val speed by speedKmh.collectAsState()
            val peak by peakSpeedKmh.collectAsState()

            PulsarCockpitApp(
                status = status,
                isLinked = linked,
                speed = speed,
                peakSpeed = peak,
                lastAlert = alertText,
                probeIndex = pIdx,
                probeValue = pVal,
                probeStatus = pStat,
                onResetPeak = { peakSpeedKmh.value = 0 },
                onScanClick = { bleService?.startScanAndConnect() },
                onTestAlert = { bleService?.sendAlert("CALL", "Test Rider", "Incoming call") },
                onClearCall = { bleService?.clearCallState() },
                onStepIndex = { d -> bleService?.stepProbeIndex(d) },
                onStepValue = { d -> bleService?.stepProbeValue(d) },
                onSendProbe = { bleService?.fireProbePacket() }
            )
        }
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        try {
            fusedClient.requestLocationUpdates(req, object : LocationCallback() {
                override fun onLocationResult(res: LocationResult) {
                    val loc = res.lastLocation ?: return
                    if (loc.accuracy > 18f) return
                    val mps = if (loc.hasSpeed() && loc.speed > 1.2f) loc.speed else 0f
                    val kmh = (mps * 3.6f).toInt().coerceAtMost(220)
                    speedKmh.value = kmh
                    if (kmh > peakSpeedKmh.value) peakSpeedKmh.value = kmh
                }
            }, mainLooper)
        } catch (_: SecurityException) {}
    }

    override fun onDestroy() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onDestroy()
    }
}

@Composable
private fun PulsarCockpitApp(
    status: String,
    isLinked: Boolean,
    speed: Int,
    peakSpeed: Int,
    lastAlert: String,
    probeIndex: Int,
    probeValue: Int,
    probeStatus: String,
    onResetPeak: () -> Unit,
    onScanClick: () -> Unit,
    onTestAlert: () -> Unit,
    onClearCall: () -> Unit,
    onStepIndex: (Int) -> Unit,
    onStepValue: (Int) -> Unit,
    onSendProbe: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val notifEnabled = remember(selectedTab, lastAlert) {
        NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "PULSAR",
                    color = TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 3.sp
                )
                Text(
                    text = "DEFINITELY MALE",
                    color = AccentRed,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.5.sp
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(CardDark)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isLinked) AccentGreen else AccentRed)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = if (isLinked) "BLE LINKED" else "BLE OFF",
                    color = TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            when (selectedTab) {
                0 -> CockpitTab(speed, peakSpeed, status, lastAlert, onResetPeak)
                1 -> AlertsTab(
                    notifEnabled = notifEnabled,
                    lastAlert = lastAlert,
                    probeIndex = probeIndex,
                    probeValue = probeValue,
                    probeStatus = probeStatus,
                    onTestAlert = onTestAlert,
                    onClearCall = onClearCall,
                    onStepIndex = onStepIndex,
                    onStepValue = onStepValue,
                    onSendProbe = onSendProbe
                ) {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                2 -> BleTab(status, isLinked, onScanClick)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(CardDark)
                .padding(6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("COCKPIT", "ALERTS", "BLE").forEachIndexed { idx, label ->
                val active = selectedTab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(26.dp))
                        .background(if (active) AccentRed else Color.Transparent)
                        .clickable { selectedTab = idx }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (active) Color.White else TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun CockpitTab(
    speed: Int,
    peakSpeed: Int,
    status: String,
    lastAlert: String,
    onResetPeak: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(250.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 18.dp.toPx()
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(stroke / 2f, stroke / 2f)
                drawArc(
                    color = Color(0xFF1F2633),
                    startAngle = 150f,
                    sweepAngle = 240f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
                val sweep = (speed.coerceIn(0, 160) / 160f) * 240f
                drawArc(
                    brush = Brush.horizontalGradient(listOf(AccentRed, Color(0xFFFF7A00))),
                    startAngle = 150f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "$speed",
                    color = TextPrimary,
                    fontSize = 68.sp,
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = "KM/H • GPS",
                    color = TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                title = "PEAK SPEED",
                value = "$peakSpeed km/h",
                subtitle = "Tap to reset",
                modifier = Modifier
                    .weight(1f)
                    .clickable { onResetPeak() }
            )
            StatCard(
                title = "CLUSTER",
                value = if (status.contains("LINKED")) "READY" else "IDLE",
                subtitle = "PULSAR9779",
                modifier = Modifier.weight(1f)
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "LATEST ALERT FORWARDED",
                    color = AccentRed,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
                Spacer(Modifier.height(6.dp))
                Text(text = lastAlert, color = TextPrimary, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun AlertsTab(
    notifEnabled: Boolean,
    lastAlert: String,
    probeIndex: Int,
    probeValue: Int,
    probeStatus: String,
    onTestAlert: () -> Unit,
    onClearCall: () -> Unit,
    onStepIndex: (Int) -> Unit,
    onStepValue: (Int) -> Unit,
    onSendProbe: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(4.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "NOTIFICATION ACCESS",
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (notifEnabled) {
                        "ON — Incoming Calls, SMS, and WhatsApp alerts will be forwarded to PULSAR9779."
                    } else {
                        "OFF — Enable Notification Access so the app can read Calls, SMS, and WhatsApp."
                    },
                    color = if (notifEnabled) AccentGreen else TextMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (notifEnabled) Color(0xFF232B3A) else AccentRed
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (notifEnabled) "OPEN NOTIFICATION SETTINGS" else "ENABLE NOTIFICATION ACCESS",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "LAST ALERT SENT TO BIKE",
                    color = TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(text = lastAlert, color = TextPrimary, fontSize = 14.sp)
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onTestAlert,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "TEST CALL", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = onClearCall,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232B3A)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "CLEAR CALL", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "CLUSTER BYTE CALIBRATOR (0210)",
                    color = AccentRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(text = probeStatus, color = TextPrimary, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Byte Index: $probeIndex", color = TextMuted, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onStepIndex(-1) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232B3A))
                        ) { Text("-") }
                        Button(
                            onClick = { onStepIndex(1) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232B3A))
                        ) { Text("+") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Value (0–4): $probeValue", color = TextMuted, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onStepValue(-1) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232B3A))
                        ) { Text("-") }
                        Button(
                            onClick = { onStepValue(1) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232B3A))
                        ) { Text("+") }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onSendProbe,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("SEND TEST BYTE", fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun BleTab(status: String, isLinked: Boolean, onScanClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(22.dp)) {
                Text(
                    text = "OTC BLE DAEMON",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Status: $status",
                    color = if (isLinked) AccentGreen else TextMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onScanClick,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    Text(
                        text = "SCAN & PAIR BIKE CLUSTER",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCard(
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                color = TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.3.sp
            )
            Spacer(Modifier.height(6.dp))
            Text(text = value, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Black)
            Text(text = subtitle, color = TextMuted, fontSize = 11.sp)
        }
    }
}
