package com.pulsar.definitelymale

import android.Manifest
import android.annotation.SuppressLint
import android.content.*
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.location.*
import com.pulsar.definitelymale.ble.BikeBleService
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private var bleService by mutableStateOf<BikeBleService?>(null)
    private var speedKmh by mutableStateOf(0)
    private var peakSpeed by mutableStateOf(0)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startBikeServices() }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bleService = (service as BikeBleService.LocalBinder).getService()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            bleService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        setContent {
            val bleState by (bleService?.status?.collectAsState()
                ?: remember { mutableStateOf("WAITING") })
            val isLinked = bleState.contains("LINKED", ignoreCase = true) ||
                bleState.contains("CONNECTED", ignoreCase = true)

            PulsarCockpitScreen(
                speedKmh = speedKmh,
                peakSpeed = peakSpeed,
                bleState = bleState,
                isLinked = isLinked,
                onScanClick = { bleService?.startScanAndConnect() },
                onResetPeak = { peakSpeed = 0 }
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBikeServices() {
        val svcIntent = Intent(this, BikeBleService::class.java)
        startForegroundService(svcIntent)
        bindService(svcIntent, conn, Context.BIND_AUTO_CREATE)

        val fused = LocationServices.getFusedLocationProviderClient(this)
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 500L).build()
        fused.requestLocationUpdates(req, object : LocationCallback() {
            override fun onLocationResult(res: LocationResult) {
                val mps = res.lastLocation?.speed ?: 0f
                val kmh = (mps * 3.6f).toInt()
                speedKmh = kmh
                if (kmh > peakSpeed) peakSpeed = kmh
            }
        }, Looper.getMainLooper())
    }

    override fun onDestroy() {
        try { unbindService(conn) } catch (_: Exception) {}
        super.onDestroy()
    }
}

private val BgDark = Color(0xFF090B10)
private val CardDark = Color(0xFF121620)
private val BorderSubtle = Color(0xFF232A3A)
private val PulsarRed = Color(0xFFE52030)
private val NeonCyan = Color(0xFF00D4FF)
private val NeonGreen = Color(0xFF00E676)
private val MutedText = Color(0xFF7B879E)

@Composable
fun PulsarCockpitScreen(
    speedKmh: Int,
    peakSpeed: Int,
    bleState: String,
    isLinked: Boolean,
    onScanClick: () -> Unit,
    onResetPeak: () -> Unit
) {
    var activeTab by remember { mutableStateOf(0) }
    var unzipStarted by remember { mutableStateOf(false) }

    val unzipProgress by animateFloatAsState(
        targetValue = if (unzipStarted) 1f else 0f,
        animationSpec = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
        label = "unzip"
    )

    val animatedSpeed by animateFloatAsState(
        targetValue = speedKmh.toFloat().coerceIn(0f, 160f),
        animationSpec = tween(durationMillis = 350, easing = LinearOutSlowInEasing),
        label = "speed"
    )

    LaunchedEffect(Unit) { unzipStarted = true }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF141925), BgDark, Color(0xFF06070A))
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "PULSAR",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp
                    )
                    Text(
                        text = "DEFINITELY MALE",
                        color = PulsarRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.5.sp
                    )
                }

                StatusPill(
                    label = if (isLinked) "BLE LINKED" else "BLE OFFLINE",
                    dotColor = if (isLinked) NeonGreen else PulsarRed
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                when (activeTab) {
                    0 -> CockpitTab(
                        speed = animatedSpeed,
                        rawSpeed = speedKmh,
                        peakSpeed = peakSpeed,
                        bleState = bleState,
                        isLinked = isLinked,
                        onScanClick = onScanClick,
                        onResetPeak = onResetPeak
                    )
                    1 -> NavTab(isLinked = isLinked)
                    2 -> BleTab(
                        bleState = bleState,
                        isLinked = isLinked,
                        onScanClick = onScanClick
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(CardDark)
                    .padding(6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                DockButton("COCKPIT", activeTab == 0) { activeTab = 0 }
                DockButton("NAV", activeTab == 1) { activeTab = 1 }
                DockButton("BLE", activeTab == 2) { activeTab = 2 }
            }
        }

        if (unzipProgress < 0.99f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val curtainHeight = size.height * (1f - unzipProgress)
                drawRect(
                    color = Color(0xFF0A0C12),
                    topLeft = Offset.Zero,
                    size = Size(size.width, curtainHeight)
                )
                drawLine(
                    color = PulsarRed,
                    start = Offset(0f, curtainHeight),
                    end = Offset(size.width, curtainHeight),
                    strokeWidth = 6f
                )
            }
        }
    }
}

@Composable
private fun CockpitTab(
    speed: Float,
    rawSpeed: Int,
    peakSpeed: Int,
    bleState: String,
    isLinked: Boolean,
    onScanClick: () -> Unit,
    onResetPeak: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(260.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 20.dp.toPx()
                val startAngle = 150f
                val maxSweep = 240f
                val progressSweep = (speed / 160f) * maxSweep

                drawArc(
                    color = Color(0xFF1E2534),
                    startAngle = startAngle,
                    sweepAngle = maxSweep,
                    useCenter = false,
                    topLeft = Offset(stroke, stroke),
                    size = Size(size.width - stroke * 2, size.height - stroke * 2),
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )

                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(NeonCyan, NeonCyan, PulsarRed, PulsarRed)
                    ),
                    startAngle = startAngle,
                    sweepAngle = progressSweep,
                    useCenter = false,
                    topLeft = Offset(stroke, stroke),
                    size = Size(size.width - stroke * 2, size.height - stroke * 2),
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )

                val center = Offset(size.width / 2f, size.height / 2f)
                val outerR = size.minDimension / 2f - stroke * 1.9f
                for (i in 0..8) {
                    val angleRad = Math.toRadians((startAngle + (maxSweep / 8f) * i).toDouble())
                    val p1 = Offset(
                        x = center.x + (outerR * cos(angleRad)).toFloat(),
                        y = center.y + (outerR * sin(angleRad)).toFloat()
                    )
                    val p2 = Offset(
                        x = center.x + ((outerR - 14f) * cos(angleRad)).toFloat(),
                        y = center.y + ((outerR - 14f) * sin(angleRad)).toFloat()
                    )
                    drawLine(
                        color = if (i >= 6) PulsarRed else Color(0xFF475569),
                        start = p1,
                        end = p2,
                        strokeWidth = 3f
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "$rawSpeed",
                    color = Color.White,
                    fontSize = 72.sp,
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = "KM/H  •  GPS",
                    color = NeonCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MetricCard(
                modifier = Modifier.weight(1f),
                title = "PEAK SPEED",
                value = "$peakSpeed km/h",
                subtitle = "Tap to reset",
                accent = NeonCyan,
                onClick = onResetPeak
            )
            MetricCard(
                modifier = Modifier.weight(1f),
                title = "CLUSTER",
                value = if (isLinked) "ONLINE" else "PAIR",
                subtitle = bleState.take(18),
                accent = if (isLinked) NeonGreen else PulsarRed,
                onClick = onScanClick
            )
        }
    }
}

@Composable
private fun NavTab(isLinked: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "TURN-BY-TURN BRIDGE",
                color = NeonCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp
            )
            Text(
                if (isLinked) "Ready to push Google Maps arrows to your cluster."
                else "Pair your Pulsar cluster in the BLE tab to enable arrow projection.",
                color = MutedText,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun BleTab(
    bleState: String,
    isLinked: Boolean,
    onScanClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "OTC BLE DAEMON",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            Text(
                text = "Status: $bleState",
                color = if (isLinked) NeonGreen else MutedText,
                fontSize = 13.sp
            )
            Button(
                onClick = onScanClick,
                colors = ButtonDefaults.buttonColors(containerColor = PulsarRed),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text(
                    if (isLinked) "RE-SCAN CLUSTER" else "SCAN & PAIR BIKE CLUSTER",
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            }
        }
    }
}

@Composable
private fun StatusPill(label: String, dotColor: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(CardDark)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
    }
}

@Composable
private fun MetricCard(
    modifier: Modifier,
    title: String,
    value: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, color = MutedText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(value, color = accent, fontSize = 20.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(4.dp))
            Text(subtitle, color = MutedText, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun DockButton(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) PulsarRed else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else MutedText,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
    }
}
