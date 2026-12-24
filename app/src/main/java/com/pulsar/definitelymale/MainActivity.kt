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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pulsar.definitelymale.ble.BikeBleService
import com.pulsar.definitelymale.data.BikeProfile
import com.pulsar.definitelymale.data.FuelLog
import com.pulsar.definitelymale.data.LocalGarageStore
import com.pulsar.definitelymale.data.UserProfile
import com.pulsar.definitelymale.ui.IntroScreen
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// Cockpit Theme Palette
private val BgDark = Color(0xFF070A0F)
private val SurfaceCard = Color(0xFF121722)
private val SurfaceElevated = Color(0xFF1A2232)
private val BorderSubtle = Color(0xFF263042)
private val AccentGreen = Color(0xFF00E676)
private val AccentCyan = Color(0xFF00E5FF)
private val AccentAmber = Color(0xFFFFB300)
private val AccentRed = Color(0xFFFF5252)
private val TextMuted = Color(0xFF8C9BB5)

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
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = BgDark,
                    surface = SurfaceCard,
                    primary = AccentCyan,
                    secondary = AccentGreen
                )
            ) {
                var showIntro by remember { mutableStateOf(true) }
                if (showIntro) {
                    IntroScreen(onFinished = { showIntro = false })
                } else {
                    PulsarCockpitApp(
                        service = bleService,
                        onPermissionsGranted = { startAndBindBleService() }
                    )
                }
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

private enum class CockpitTab(val label: String, val badge: String) {
    HOME("Home", "◉"),
    NAV("Nav", "➤"),
    GARAGE("Garage", "◈"),
    SETUP("Setup", "⚙")
}

@Composable
private fun PulsarCockpitApp(
    service: BikeBleService?,
    onPermissionsGranted: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { LocalGarageStore(context).also { it.ensureDefaultProfile() } }
    var currentTab by remember { mutableStateOf(CockpitTab.HOME) }
    var storeTick by remember { mutableIntStateOf(0) }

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

    val isLinked by (service?.isLinked ?: remember { MutableStateFlow(false) }).collectAsState()
    val status by (service?.status ?: remember { MutableStateFlow("INITIALIZING...") }).collectAsState()
    val deviceName by (service?.connectedDeviceName ?: remember { MutableStateFlow("") }).collectAsState()
    val activeBikeLabel by (service?.activeBikeLabel ?: remember { MutableStateFlow("My NS200") }).collectAsState()
    val batteryPct by (service?.batteryPercent ?: remember { MutableStateFlow(0) }).collectAsState()
    val batteryBars by (service?.batteryBars ?: remember { MutableStateFlow(0) }).collectAsState()
    val signalBars by (service?.signalBars ?: remember { MutableStateFlow(0) }).collectAsState()
    val callState by (service?.callStateText ?: remember { MutableStateFlow("Idle") }).collectAsState()
    val navStatus by (service?.navStatus ?: remember { MutableStateFlow("Google Maps idle") }).collectAsState()
    val lastAlert by (service?.lastAlert ?: remember { MutableStateFlow("Waiting for SMS / WhatsApp...") }).collectAsState()
    val lastButtonHex by (service?.lastButtonHex ?: remember { MutableStateFlow("Connect bike & press Mode...") }).collectAsState()

    val statusColor by animateColorAsState(
        targetValue = when {
            isLinked -> AccentGreen
            status.contains("SCAN", true) || status.contains("CONNECT", true) || status.contains("LINK", true) -> AccentAmber
            else -> AccentRed
        },
        label = "statusColor"
    )

    Scaffold(
        containerColor = BgDark,
        bottomBar = {
            NavigationBar(
                containerColor = Color(0xFF0E131D),
                tonalElevation = 8.dp
            ) {
                CockpitTab.entries.forEach { tab ->
                    val selected = currentTab == tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { currentTab = tab },
                        icon = {
                            Text(
                                text = tab.badge,
                                fontSize = 18.sp,
                                color = if (selected) AccentCyan else TextMuted
                            )
                        },
                        label = {
                            Text(
                                text = tab.label,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) AccentCyan else TextMuted
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = SurfaceElevated
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "PULSAR DEFINITELY MALE",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = activeBikeLabel,
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = statusColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Text(
                            text = if (isLinked) "ONLINE" else "OFFLINE",
                            color = statusColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            when (currentTab) {
                CockpitTab.HOME -> HomeTab(
                    isLinked = isLinked,
                    status = status,
                    statusColor = statusColor,
                    deviceName = deviceName,
                    batteryPct = batteryPct,
                    batteryBars = batteryBars,
                    signalBars = signalBars,
                    callState = callState,
                    onConnect = { service?.startScanAndConnect() },
                    onDisconnect = { service?.disconnect() }
                )

                CockpitTab.NAV -> NavAndAlertsTab(
                    navStatus = navStatus,
                    lastAlert = lastAlert,
                    onOpenNotifSettings = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                )

                CockpitTab.GARAGE -> GarageTrackerTab(
                    store = store,
                    storeTick = storeTick,
                    onStoreChanged = { storeTick++ },
                    onSwitchBike = { bikeId ->
                        store.activeBikeId = bikeId
                        storeTick++
                        service?.switchActiveBike(bikeId)
                    }
                )

                CockpitTab.SETUP -> SetupTab(
                    context = context,
                    store = store,
                    isLinked = isLinked,
                    deviceName = deviceName,
                    lastButtonHex = lastButtonHex,
                    onRequestPermissions = { permLauncher.launch(requiredPermissions) },
                    onOpenNotifSettings = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun HomeTab(
    isLinked: Boolean,
    status: String,
    statusColor: Color,
    deviceName: String,
    batteryPct: Int,
    batteryBars: Int,
    signalBars: Int,
    callState: String,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(statusColor.copy(alpha = 0.12f), Color.Transparent)
                    )
                )
                .padding(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .alpha(if (isLinked) pulseAlpha else 1f)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Column {
                        Text(
                            text = if (isLinked) "BLE CONNECTED" else status,
                            color = statusColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = if (isLinked) {
                                "Synced live with ${deviceName.ifBlank { "Pulsar Cluster" }}"
                            } else {
                                "Turn ignition ON and tap Connect"
                            },
                            color = TextMuted,
                            fontSize = 12.sp
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onConnect,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Text(
                            text = if (isLinked) "RE-SYNC" else "CONNECT BIKE",
                            color = Color.Black,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    if (isLinked) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.7f)),
                            modifier = Modifier.weight(1f).height(46.dp)
                        ) {
                            Text("DISCONNECT", color = AccentRed, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BarGaugeCard(
            title = "PHONE BATTERY",
            value = "$batteryPct%",
            bars = batteryBars,
            activeColor = when {
                batteryBars <= 1 -> AccentRed
                batteryBars == 2 -> AccentAmber
                else -> AccentGreen
            },
            modifier = Modifier.weight(1f)
        )
        BarGaugeCard(
            title = "SIM SIGNAL",
            value = "$signalBars / 4",
            bars = signalBars,
            activeColor = AccentCyan,
            modifier = Modifier.weight(1f)
        )
    }

    val isCallActive = !callState.equals("Idle", ignoreCase = true)
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, if (isCallActive) AccentGreen.copy(alpha = 0.6f) else BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("CALLER ID STATUS", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = callState,
                    color = if (isCallActive) AccentGreen else Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text("Auto-forwards contact name to cluster", color = TextMuted, fontSize = 11.sp)
            }
            Text(
                text = if (isCallActive) "LIVE" else "READY",
                color = if (isCallActive) AccentGreen else AccentCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceElevated),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "\"Four wheels move the body. Two wheels move the soul.\"",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(text = "Ride safe • Keep eyes on the road", color = AccentCyan, fontSize = 11.sp)
        }
    }
}

@Composable
private fun BarGaugeCard(
    title: String,
    value: String,
    bars: Int,
    activeColor: Color,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = title, color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(text = value, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                for (i in 1..4) {
                    val lit = i <= bars
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((10 + i * 5).dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (lit) activeColor else Color(0xFF232C3D))
                    )
                }
            }
        }
    }
}

@Composable
private fun NavAndAlertsTab(
    navStatus: String,
    lastAlert: String,
    onOpenNotifSettings: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("GOOGLE MAPS TURN-BY-TURN", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(navStatus, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "Start any route in Google Maps and turn arrows, distance, and street names sync automatically to your cluster.",
                color = TextMuted,
                fontSize = 12.sp
            )
        }
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("LAST SMS / WHATSAPP ALERT", color = AccentAmber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(lastAlert, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text("Triggers the envelope icon on the cluster automatically.", color = TextMuted, fontSize = 12.sp)
        }
    }

    Button(
        onClick = onOpenNotifSettings,
        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().height(48.dp)
    ) {
        Text("OPEN NOTIFICATION ACCESS", color = Color.Black, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun GarageTrackerTab(
    store: LocalGarageStore,
    storeTick: Int,
    onStoreChanged: () -> Unit,
    onSwitchBike: (String) -> Unit
) {
    val users = remember(storeTick) { store.getUsers() }
    val activeUser = remember(storeTick, users) {
        users.firstOrNull { it.id == store.activeUserId } ?: users.firstOrNull()
    }
    val userBikes = remember(storeTick, activeUser) {
        if (activeUser != null) store.getBikes(activeUser.id) else store.getBikes()
    }
    val activeBike = remember(storeTick, userBikes) {
        userBikes.firstOrNull { it.id == store.activeBikeId } ?: userBikes.firstOrNull()
    }
    val logs = remember(storeTick, activeBike) {
        activeBike?.let { store.getFuelLogs(it.id) } ?: emptyList()
    }

    var showAddUserDialog by remember { mutableStateOf(false) }
    var showAddBikeDialog by remember { mutableStateOf(false) }
    var odoInput by remember { mutableStateOf("") }
    var fuelInput by remember { mutableStateOf("") }
    var priceInput by remember { mutableStateOf("109") }

    // Users & Bikes Switcher Card
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("RIDER & BIKE PROFILES", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "+ User",
                        color = AccentGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { showAddUserDialog = true }
                    )
                    Text(
                        text = "+ Bike",
                        color = AccentCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { showAddBikeDialog = true }
                    )
                }
            }

            // User chips
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                users.forEach { user ->
                    val selected = user.id == activeUser?.id
                    FilterChip(
                        selected = selected,
                        onClick = {
                            store.activeUserId = user.id
                            val firstBike = store.getBikes(user.id).firstOrNull()
                            if (firstBike != null) onSwitchBike(firstBike.id) else onStoreChanged()
                        },
                        label = { Text(user.name, fontSize = 12.sp) }
                    )
                }
            }

            // Bike list
            userBikes.forEach { bike ->
                val isSelected = bike.id == activeBike?.id
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) SurfaceElevated else Color.Transparent,
                    border = BorderStroke(1.dp, if (isSelected) AccentGreen else BorderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSwitchBike(bike.id) }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = bike.nickname,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${bike.model} • ${bike.bleName.ifBlank { "No BLE name" }} • ${bike.tankCapacityLiters.roundToInt()}L tank",
                                color = TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = if (isSelected) "ACTIVE" else "SELECT",
                            color = if (isSelected) AccentGreen else AccentCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }

    // Active Bike Mileage Summary
    if (activeBike != null) {
        val estDte = (activeBike.lastMileageKmpl * activeBike.tankCapacityLiters).roundToInt()
        val serviceLeft = (activeBike.nextServiceOdoKm - activeBike.lastOdometerKm).roundToInt().coerceAtLeast(0)

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${activeBike.nickname.uppercase()} STATS", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("MILEAGE", color = TextMuted, fontSize = 11.sp)
                        Text("${activeBike.lastMileageKmpl.roundToInt()} km/L", color = AccentGreen, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("EST. RANGE", color = TextMuted, fontSize = 11.sp)
                        Text("~$estDte km", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("NEXT SVC", color = TextMuted, fontSize = 11.sp)
                        Text("$serviceLeft km", color = AccentAmber, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
                Text(
                    "Last logged odometer: ${activeBike.lastOdometerKm.roundToInt()} km",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
        }

        // Fuel Fill Form
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("LOG FUEL FILL", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = odoInput,
                    onValueChange = { odoInput = it },
                    label = { Text("Current Odometer (km)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = fuelInput,
                        onValueChange = { fuelInput = it },
                        label = { Text("Liters Filled") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = priceInput,
                        onValueChange = { priceInput = it },
                        label = { Text("₹ / Liter") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    onClick = {
                        val odo = odoInput.toFloatOrNull() ?: return@Button
                        val liters = fuelInput.toFloatOrNull() ?: return@Button
                        val price = priceInput.toFloatOrNull() ?: 0f
                        if (store.addFuelLog(activeBike.id, odo, liters, price) != null) {
                            odoInput = ""
                            fuelInput = ""
                            onStoreChanged()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) {
                    Text("SAVE FILL & CALCULATE", color = Color.Black, fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        // Recent Fuel History
        if (logs.isNotEmpty()) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("RECENT FUEL LOGS", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    val fmt = remember { SimpleDateFormat("dd MMM", Locale.getDefault()) }
                    logs.take(5).forEach { log: FuelLog ->
                        val cost = (log.liters * log.pricePerLiter).roundToInt()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${fmt.format(Date(log.timestampMs))} • ${log.odometerKm.roundToInt()} km (${log.liters}L)",
                                color = Color.White,
                                fontSize = 12.sp
                            )
                            Text(
                                "${log.mileageKmpl.roundToInt()} km/L • ₹$cost",
                                color = AccentGreen,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddUserDialog) {
        AddUserDialog(
            onDismiss = { showAddUserDialog = false },
            onSave = { name, phone ->
                val user = UserProfile(name = name, emergencyPhone = phone)
                store.saveUser(user)
                store.activeUserId = user.id
                showAddUserDialog = false
                onStoreChanged()
            }
        )
    }

    if (showAddBikeDialog && activeUser != null) {
        AddBikeDialog(
            onDismiss = { showAddBikeDialog = false },
            onSave = { nickname, model, bleName, tank ->
                val bike = BikeProfile(
                    userId = activeUser.id,
                    nickname = nickname,
                    model = model,
                    bleName = bleName,
                    tankCapacityLiters = tank
                )
                store.saveBike(bike)
                showAddBikeDialog = false
                onSwitchBike(bike.id)
            }
        )
    }
}

@Composable
private fun AddUserDialog(onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Rider Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Rider Name") }, singleLine = true)
                OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("Emergency Phone (optional)") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(onClick = { if (name.isNotBlank()) onSave(name.trim(), phone.trim()) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun AddBikeDialog(onDismiss: () -> Unit, onSave: (String, String, String, Float) -> Unit) {
    var nickname by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("Pulsar 150") }
    var bleName by remember { mutableStateOf("") }
    var tank by remember { mutableStateOf("15") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Bike Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = nickname, onValueChange = { nickname = it }, label = { Text("Nickname (e.g. Mentor 150)") }, singleLine = true)
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model") }, singleLine = true)
                OutlinedTextField(value = bleName, onValueChange = { bleName = it }, label = { Text("BLE Name (e.g. PULSAR9779)") }, singleLine = true)
                OutlinedTextField(
                    value = tank,
                    onValueChange = { tank = it },
                    label = { Text("Tank Capacity (Liters)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                if (nickname.isNotBlank()) {
                    onSave(nickname.trim(), model.trim(), bleName.trim(), tank.toFloatOrNull() ?: 12f)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SetupTab(
    context: Context,
    store: LocalGarageStore,
    isLinked: Boolean,
    deviceName: String,
    lastButtonHex: String,
    onRequestPermissions: () -> Unit,
    onOpenNotifSettings: () -> Unit
) {
    val activeBike = store.getActiveBike()
    val btGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else true
    val phoneGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    val contactsGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    // Live Handlebar Button (0a10) Readout Card
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("HANDLEBAR BUTTON (0a10) HEX", color = AccentAmber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(
                text = lastButtonHex,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                "While connected, press your Mode (M) button short & long and note the hex code shown here.",
                color = TextMuted,
                fontSize = 11.sp
            )
        }
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("PERMISSION CHECKLIST", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            StatusRow("Bluetooth Connect & Scan", btGranted)
            StatusRow("Phone State (Calls & Signal)", phoneGranted)
            StatusRow("Contacts (Caller Name Lookup)", contactsGranted)
            StatusRow("Bike BLE Link (${deviceName.ifBlank { "PULSAR" }})", isLinked)
        }
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("ACTIVE BIKE BLE INFO", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Name: ${activeBike?.nickname ?: "—"} (${activeBike?.model ?: "—"})", color = Color.White, fontSize = 13.sp)
            Text("BLE ID: ${activeBike?.bleName?.ifBlank { "Auto" } ?: "Auto"}", color = TextMuted, fontSize = 12.sp)
            Text("Saved MAC: ${activeBike?.bleAddress?.ifBlank { "Will auto-save on connect" } ?: "—"}", color = TextMuted, fontSize = 12.sp)
        }
    }

    Button(
        onClick = onRequestPermissions,
        colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().height(46.dp)
    ) {
        Text("GRANT MISSING PERMISSIONS", color = Color.Black, fontWeight = FontWeight.ExtraBold)
    }

    OutlinedButton(
        onClick = onOpenNotifSettings,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, AccentCyan),
        modifier = Modifier.fillMaxWidth().height(46.dp)
    ) {
        Text("NOTIFICATION ACCESS SETTINGS", color = AccentCyan, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color.White, fontSize = 13.sp)
        Text(
            text = if (ok) "OK" else "NEEDED",
            color = if (ok) AccentGreen else AccentAmber,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}
