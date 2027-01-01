package com.blockbuddy.ui

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.data.ShieldStats
import com.blockbuddy.engine.MuseGatekeeper
import com.blockbuddy.engine.ScheduleEvaluator
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.BlockSchedule
import com.blockbuddy.model.MuseAuditEntry
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.security.BlockBuddyDeviceAdminReceiver
import com.blockbuddy.security.MuseCrypto
import com.blockbuddy.service.BlockBuddyAccessibilityService
import com.blockbuddy.service.BlockBuddyVpnService
import com.blockbuddy.service.BrowserUrlExtractor
import com.blockbuddy.service.LocalMuseHttpServer
import com.blockbuddy.service.PrivateDnsGuardian
import com.blockbuddy.service.UnlockExpiryReceiver
import com.blockbuddy.ui.theme.AmberWarning
import com.blockbuddy.ui.theme.BlockBuddyTheme
import com.blockbuddy.ui.theme.CrimsonAlert
import com.blockbuddy.ui.theme.EmeraldPrimary
import com.blockbuddy.ui.theme.MuseViolet
import com.blockbuddy.ui.theme.ObsidianBg
import com.blockbuddy.ui.theme.ObsidianSurface
import com.blockbuddy.ui.theme.ObsidianSurfaceAlt
import com.blockbuddy.ui.theme.TextPrimary
import com.blockbuddy.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale

data class InstalledAppInfo(
    val packageName: String,
    val label: String
)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleMuseDeepLink(intent)

        setContent {
            BlockBuddyTheme {
                MainDashboard()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleMuseDeepLink(intent)
    }

    private fun handleMuseDeepLink(intent: Intent?) {
        val data: Uri = intent?.data ?: return
        if (data.scheme != "blockbuddy" || data.host != "muse" || data.path != "/unlock") return

        val target = data.getQueryParameter("target")?.trim().orEmpty()
        val duration = data.getQueryParameter("duration")?.toIntOrNull() ?: 0
        val ts = data.getQueryParameter("ts")?.toLongOrNull() ?: 0L
        val nonce = data.getQueryParameter("nonce")?.trim().orEmpty()
        val sig = data.getQueryParameter("sig")?.trim().orEmpty()
        val reason = data.getQueryParameter("reason")?.trim().orEmpty().ifBlank { "Approved by Muse" }
        val typeStr = data.getQueryParameter("type")?.uppercase(Locale.ROOT)
        val targetType = if (typeStr == "APP") TargetType.APP else TargetType.DOMAIN

        val app = BlockBuddyApp.instance
        val secret = app.policyStore.currentSnapshot().museConfig.sharedSecretHex
        val verifyStatus = MuseCrypto.verify(secret, target, duration, ts, nonce, sig)
        if (verifyStatus != MuseCrypto.VerificationStatus.VALID) {
            Toast.makeText(this, "Muse unlock rejected: $verifyStatus", Toast.LENGTH_LONG).show()
            return
        }

        when (val res = app.policyStore.grantMuseUnlock(
            target = target,
            targetType = targetType,
            durationMinutes = duration,
            grantedBy = "Muse (Deep Link)",
            reason = reason
        )) {
            is UnlockGrantResult.Granted -> {
                UnlockExpiryReceiver.scheduleExpiry(this, res.grant.id, res.grant.expiresAtEpochMs, res.grant.target)
                Toast.makeText(this, "Muse unlocked $target for ${duration}m", Toast.LENGTH_LONG).show()
                if (targetType == TargetType.APP) {
                    packageManager.getLaunchIntentForPackage(target)?.let { launch ->
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                    }
                }
            }
            is UnlockGrantResult.Rejected -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun MainDashboard() {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val snapshot by app.policyStore.snapshotFlow.collectAsState()
    val auditLog by app.policyStore.auditLogFlow.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var editingSchedule by remember { mutableStateOf<BlockSchedule?>(null) }
    var showCreateScheduleDialog by remember { mutableStateOf(false) }

    val installedApps by produceState(initialValue = emptyList<InstalledAppInfo>(), key1 = context) {
        value = withContext(Dispatchers.IO) { loadInstalledApps(context) }
    }
    val appLabelMap = remember(installedApps) {
        installedApps.associate { it.packageName to it.label }
    }

    LaunchedEffect(Unit) {
        app.policyStore.pruneExpired()
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            BlockBuddyVpnService.start(context)
        }
    }

    Scaffold(
        containerColor = ObsidianBg,
        bottomBar = {
            NavigationBar(containerColor = ObsidianSurface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Shield, contentDescription = "Shield") },
                    label = { Text("Shield") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Schedule, contentDescription = "Schedules") },
                    label = { Text("Schedules") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Timer, contentDescription = "Timers") },
                    label = { Text("Timers") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.AutoAwesome, contentDescription = "Muse") },
                    label = { Text("Muse AI") }
                )
            }
        },
        floatingActionButton = {
            if (selectedTab == 1) {
                FloatingActionButton(
                    onClick = {
                        editingSchedule = null
                        showCreateScheduleDialog = true
                    },
                    containerColor = EmeraldPrimary,
                    contentColor = Color(0xFF042F2E)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "New Schedule")
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> ShieldOverviewTab(
                    snapshot = snapshot,
                    installedApps = installedApps,
                    appLabelMap = appLabelMap,
                    onStartVpn = {
                        val prep = VpnService.prepare(context)
                        if (prep != null) {
                            vpnPermissionLauncher.launch(prep)
                        } else {
                            BlockBuddyVpnService.start(context)
                        }
                    }
                )
                1 -> SchedulesTab(
                    snapshot = snapshot,
                    appLabelMap = appLabelMap,
                    onEditSchedule = { sched ->
                        editingSchedule = sched
                        showCreateScheduleDialog = true
                    }
                )
                2 -> TimersTab(
                    snapshot = snapshot,
                    installedApps = installedApps,
                    appLabelMap = appLabelMap
                )
                3 -> MuseConfigTab(snapshot = snapshot, auditLog = auditLog, installedApps = installedApps)
            }
        }
    }

    if (showCreateScheduleDialog) {
        ScheduleEditorDialog(
            initialSchedule = editingSchedule,
            installedApps = installedApps,
            appLabelMap = appLabelMap,
            onDismiss = {
                showCreateScheduleDialog = false
                editingSchedule = null
            },
            onSave = { schedule ->
                if (editingSchedule == null) {
                    app.policyStore.addSchedule(schedule)
                } else {
                    val ok = app.policyStore.updateSchedule(schedule)
                    if (!ok) {
                        Toast.makeText(context, "Schedule is active and cannot be edited!", Toast.LENGTH_SHORT).show()
                    }
                }
                showCreateScheduleDialog = false
                editingSchedule = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShieldOverviewTab(
    snapshot: BlockPolicySnapshot,
    installedApps: List<InstalledAppInfo>,
    appLabelMap: Map<String, String>,
    onStartVpn: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = BlockBuddyApp.instance
    var resumeTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Read resumeTick so returning from Settings/dialogs immediately recomposes guard statuses
    val refreshKey = resumeTick
    val accessibilityActive = remember(refreshKey) { BlockBuddyAccessibilityService.isServiceRunning() }
    val vpnActive = remember(refreshKey, snapshot) { BlockBuddyVpnService.isRunning.get() }
    val familyPrivateDnsActive = remember(refreshKey) {
        PrivateDnsGuardian.isFamilyPrivateDnsActive(context) || PrivateDnsGuardian.isInPublicWifiFallback()
    }
    val dnsShieldActive = vpnActive || familyPrivateDnsActive
    val autoHealReady = remember(refreshKey) { PrivateDnsGuardian.hasWriteSecureSettings(context) }
    val deviceAdminActive = remember(refreshKey) { isDeviceAdminEnabled(context) }
    val batteryUnrestricted = remember(refreshKey) { isIgnoringBatteryOptimizations(context) }
    val overlayAllowed = remember(refreshKey) { Settings.canDrawOverlays(context) }
    val strictPrivateDnsHost = remember(refreshKey) {
        runCatching {
            val mode = Settings.Global.getString(context.contentResolver, "private_dns_mode")
            if (mode == "hostname") {
                Settings.Global.getString(context.contentResolver, "private_dns_specifier").orEmpty()
            } else ""
        }.getOrDefault("")
    }
    val guardsReady = listOf(accessibilityActive, dnsShieldActive, deviceAdminActive, batteryUnrestricted, overlayAllowed).count { it }
    val nowMs = remember(snapshot, refreshKey) { System.currentTimeMillis() }
    val activeSchedules = remember(snapshot, refreshKey) {
        val nowZdt = ZonedDateTime.now()
        snapshot.schedules.filter { ScheduleEvaluator.isScheduleActive(it, nowZdt) }
    }
    val activeTimers = remember(snapshot, refreshKey) {
        snapshot.timers.filter { it.endEpochMs > nowMs }
    }
    val anyLockActive = activeSchedules.isNotEmpty() || activeTimers.isNotEmpty()
    val currentlyBlockedApps = remember(activeSchedules, activeTimers, appLabelMap) {
        (activeSchedules.flatMap { it.blockedPackages } + activeTimers.flatMap { it.blockedPackages })
            .distinct()
            .map { friendlyAppName(it, appLabelMap) }
            .sortedBy { it.lowercase(Locale.ROOT) }
    }
    val currentlyBlockedDomains = remember(activeSchedules, activeTimers) {
        (activeSchedules.flatMap { it.blockedDomains } + activeTimers.flatMap { it.blockedDomains })
            .distinct()
            .sorted()
    }
    val activeGrants = remember(snapshot.grants, nowMs) {
        snapshot.grants.filter { it.expiresAtEpochMs > nowMs }
    }

    var testDomainInput by remember { mutableStateOf("") }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var showVpnBypassPicker by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("BlockBuddy", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    Text("100% Local • IPv4+IPv6 DNS • Zero-Polling", fontSize = 12.sp, color = TextSecondary)
                }
                Surface(
                    color = if (guardsReady == 5) EmeraldPrimary.copy(alpha = 0.2f) else AmberWarning.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = if (guardsReady == 5) "FORTRESS 5/5" else "SETUP $guardsReady/5",
                        color = if (guardsReady == 5) EmeraldPrimary else AmberWarning,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Permanent 18+ No-Mercy Banner (No toggle exists!)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF281115)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Block,
                        contentDescription = null,
                        tint = CrimsonAlert,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Safe Browsing Shield: PERMANENTLY ON",
                            color = Color(0xFFFCA5A5),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = "Indefinite • All Browsers + AdGuard Family DNS (Ads + Safe Browsing) • Zero Bypass.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Live Telemetry Metrics Grid (isolated state collection so DNS ticks never recompose the list)
        item(key = "metrics") {
            LiveMetricsRow()
        }

        // Live Enforcement Status
        item(key = "enforcement") {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .background(
                                    if (anyLockActive) EmeraldPrimary else TextSecondary,
                                    CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (anyLockActive) "Schedule / Timer Enforcing Now" else "No Schedule Active Right Now",
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary,
                            fontSize = 15.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (anyLockActive) {
                            "Blocked apps and sites can ONLY be opened if Muse is convinced."
                        } else {
                            "Enable a schedule or start a focus timer to lock distraction apps & sites."
                        },
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    if (anyLockActive) {
                        if (currentlyBlockedApps.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            TargetChipList(
                                label = "Locked Apps (${currentlyBlockedApps.size})",
                                items = currentlyBlockedApps,
                                accent = EmeraldPrimary
                            )
                        }
                        if (currentlyBlockedDomains.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            TargetChipList(
                                label = "Locked Websites (${currentlyBlockedDomains.size})",
                                items = currentlyBlockedDomains,
                                accent = MuseViolet
                            )
                        }
                    }
                }
            }
        }

        // Active Muse Grants
        if (activeGrants.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1633)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Active Muse Unlocks", color = MuseViolet, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        activeGrants.forEach { grant ->
                            val minsLeft = ((grant.expiresAtEpochMs - nowMs) / 60_000L).coerceAtLeast(1)
                            Text(
                                text = "• ${grant.target} — ${minsLeft}m left (${grant.grantedBy})",
                                color = TextPrimary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        // Core Permissions & Low-Battery Services
        item {
            Text(
                text = "Protection Engines",
                color = TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        item {
            EngineSetupRow(
                title = "App & Browser URL Shield",
                subtitle = "Event-driven Accessibility (0% polling)",
                enabled = accessibilityActive,
                actionLabel = "Enable",
                onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            )
        }

        if (vpnActive && strictPrivateDnsHost.isNotBlank()) {
            item(key = "private_dns_warning") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2B2111)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Strict Private DNS Conflict ($strictPrivateDnsHost)",
                            color = AmberWarning,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Turn off BlockBuddy's VPN to use Private DNS with no VPN icon, OR set Android Private DNS to Automatic.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                        Button(
                            onClick = {
                                val stopIntent = Intent(context, BlockBuddyVpnService::class.java).apply {
                                    action = BlockBuddyVpnService.ACTION_STOP
                                }
                                context.startService(stopIntent)
                                resumeTick++
                                Toast.makeText(
                                    context,
                                    "Stopped local VPN • Using $strictPrivateDnsHost (No VPN icon)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AmberWarning, contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Stop Local VPN (Use Private DNS)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item(key = "vpn_row") {
            val dnsTitle = when {
                familyPrivateDnsActive && !vpnActive -> "DNS Shield (AdGuard Family Private DNS)"
                else -> "DNS Shield (AdGuard Family / Local VPN)"
            }
            val dnsSubtitle = when {
                PrivateDnsGuardian.isInPublicWifiFallback() && !vpnActive ->
                    "Public Wi-Fi fallback active • Auto-restores family.adguard-dns.com when you leave"
                familyPrivateDnsActive && !vpnActive ->
                    "Ads + Safe Browsing via family.adguard-dns.com • No VPN icon" +
                        if (autoHealReady) " • Public Wi-Fi auto-heal ON" else ""
                vpnActive -> "Local DNS-only VPN active (AdGuard Family Ads + Safe Browsing)"
                autoHealReady -> "Tap Enable to activate family.adguard-dns.com (No VPN icon + auto-heal)"
                else -> "Set Android Private DNS to family.adguard-dns.com (no VPN icon) or start local VPN"
            }
            EngineSetupRow(
                title = dnsTitle,
                subtitle = dnsSubtitle,
                enabled = dnsShieldActive,
                actionLabel = if (autoHealReady) "Enable" else "Start",
                onAction = {
                    if (autoHealReady) {
                        PrivateDnsGuardian.enforceFamilyPrivateDns(context)
                        resumeTick++
                        Toast.makeText(context, "Enabled family.adguard-dns.com (No VPN icon!)", Toast.LENGTH_SHORT).show()
                    } else {
                        onStartVpn()
                    }
                }
            )
        }

        item {
            EngineSetupRow(
                title = "Uninstall Protection (Device Admin)",
                subtitle = "Prevents one-tap uninstall while locked",
                enabled = deviceAdminActive,
                actionLabel = "Activate",
                onAction = {
                    val comp = ComponentName(context, BlockBuddyDeviceAdminReceiver::class.java)
                    val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                        putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                        putExtra(
                            DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                            "Protects BlockBuddy from being uninstalled while shields are active."
                        )
                    }
                    context.startActivity(intent)
                }
            )
        }

        item(key = "battery") {
            EngineSetupRow(
                title = "Battery Unrestricted",
                subtitle = "Keeps event-driven shield alive without Doze kills",
                enabled = batteryUnrestricted,
                actionLabel = "Allow",
                onAction = { requestIgnoreBatteryOptimizations(context) }
            )
        }

        item(key = "overlay") {
            EngineSetupRow(
                title = "Instant Block Overlay",
                subtitle = "Bypasses Android's 5s background launch delay for instant blocking",
                enabled = overlayAllowed,
                actionLabel = "Allow",
                onAction = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                }
            )
        }

        // Anti-Tamper Settings Lock (Once armed, ONLY Muse can disarm it!)
        item(key = "anti_tamper") {
            val museDisarmActive = activeGrants.any {
                it.target.equals(com.blockbuddy.data.BlockPolicyStore.ANTI_TAMPER_DISARM_TARGET, ignoreCase = true)
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Anti-Tamper Settings Guard", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                text = when {
                                    museDisarmActive -> "Temporarily disarmed by Muse — you may adjust Settings or toggle OFF now."
                                    snapshot.museConfig.antiTamperArmed -> "ARMED (Muse-Only Disarm). Blocks Force Stop, Uninstall, Device Admin removal, Private DNS & clock hacks."
                                    else -> "Blocks Force Stop, Uninstall, Device Admin removal, Private DNS & clock hacks. Once armed, only Muse can disarm it."
                                },
                                color = if (museDisarmActive) AmberWarning else TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = snapshot.museConfig.antiTamperArmed,
                            onCheckedChange = { armed ->
                                val ok = app.policyStore.updateMuseConfig(
                                    transform = { it.copy(antiTamperArmed = armed) },
                                    blockEngine = app.blockEngine
                                )
                                if (!ok) {
                                    Toast.makeText(
                                        context,
                                        "Only Muse can disarm Anti-Tamper! Convince Muse first.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    val disarmIntent = Intent(context, BlockOverlayActivity::class.java).apply {
                                        putExtra(BlockOverlayActivity.EXTRA_TARGET, com.blockbuddy.data.BlockPolicyStore.ANTI_TAMPER_DISARM_TARGET)
                                        putExtra(BlockOverlayActivity.EXTRA_TARGET_TYPE, TargetType.APP.name)
                                        putExtra(BlockOverlayActivity.EXTRA_IS_PERMANENT_ADULT, false)
                                        putExtra(BlockOverlayActivity.EXTRA_REASON_TITLE, "Anti-Tamper Disarm Request")
                                        putExtra(
                                            BlockOverlayActivity.EXTRA_REASON_DETAIL,
                                            "Anti-Tamper protects your Safe Browsing shield and uninstall lock. Only Muse can grant a temporary disarm window if you have a genuine maintenance reason."
                                        )
                                    }
                                    context.startActivity(disarmIntent)
                                }
                            }
                        )
                    }
                }
            }
        }

        // Live Shield Verifier
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Live Shield Tester", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = testDomainInput,
                            onValueChange = { testDomainInput = it },
                            placeholder = { Text("e.g. x.com or reddit.com", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val res = app.blockEngine.evaluateDomainOrUrl(testDomainInput, snapshot)
                                testResultText = when (res) {
                                    is BlockDecision.BlockedPermanentAdult -> "BLOCKED (Safe Browsing — Permanent)"
                                    is BlockDecision.BlockedBySchedule -> "BLOCKED by ${res.scheduleName} (${res.windowLabel})"
                                    is BlockDecision.BlockedByTimer -> "BLOCKED by ${res.timerName}"
                                    is BlockDecision.AllowedByMuseGrant -> "ALLOWED temporarily by ${res.grant.grantedBy}"
                                    is BlockDecision.Allowed -> "ALLOWED right now"
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                        ) {
                            Text("Test", color = Color(0xFF042F2E), fontWeight = FontWeight.Bold)
                        }
                    }
                    testResultText?.let { verdict ->
                        Text(
                            text = verdict,
                            color = if (verdict.startsWith("BLOCKED")) CrimsonAlert else EmeraldPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // VPN Bypass List (Banking / UPI / Games — strictly excludes browsers)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("VPN Bypass (UPI / Banking)", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "Indian UPI, major banks & captive portals auto-bypassed + ${snapshot.museConfig.vpnBypassPackages.size} custom. Browsers never bypassed.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    OutlinedButton(onClick = { showVpnBypassPicker = true }) {
                        Text("Manage", fontSize = 12.sp)
                    }
                }
            }
        }

        // OEM Autostart Helper (Xiaomi HyperOS / MIUI / Oppo / Vivo reboot survival)
        item(key = "oem_autostart") {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Reboot Autostart (HyperOS / OEM)", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "Enable Autostart so Accessibility & Private DNS Auto-Heal survive phone reboots.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    OutlinedButton(onClick = { openOemAutostartSettings(context) }) {
                        Text("Open")
                    }
                }
            }
        }

        // Discreet Mode (Disguise launcher icon/name as "System Guard")
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Discreet Mode (\"System Guard\")", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "Disguises BlockBuddy's home-screen name as \"System Guard\" to stay below the radar.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = snapshot.museConfig.discreetMode,
                        onCheckedChange = { enabled ->
                            app.policyStore.updateMuseConfig({ it.copy(discreetMode = enabled) }, app.blockEngine)
                            applyDiscreetLauncherMode(context, enabled)
                            Toast.makeText(
                                context,
                                if (enabled) "Discreet Mode ON: Launcher renamed to \"System Guard\""
                                else "Discreet Mode OFF: Launcher restored to \"BlockBuddy\"",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }
    }

    if (showVpnBypassPicker) {
        val nonBrowserApps = remember(installedApps) {
            installedApps.filterNot { BrowserUrlExtractor.isBrowserPackage(it.packageName) }
        }
        AppPickerDialog(
            installedApps = nonBrowserApps,
            initialSelection = snapshot.museConfig.vpnBypassPackages,
            onDismiss = { showVpnBypassPicker = false },
            onConfirm = { chosen ->
                val filtered = chosen.filterNot { BrowserUrlExtractor.isBrowserPackage(it) }.toSet()
                app.policyStore.updateMuseConfig({ it.copy(vpnBypassPackages = filtered) }, app.blockEngine)
                BlockBuddyVpnService.restartIfRunning(context)
                Toast.makeText(context, "Updated VPN bypass list (${filtered.size} custom apps)", Toast.LENGTH_SHORT).show()
                showVpnBypassPicker = false
            }
        )
    }
}

private fun applyDiscreetLauncherMode(context: Context, discreet: Boolean) {
    val pm = context.packageManager
    val defaultAlias = ComponentName(context.packageName, "com.blockbuddy.ui.DefaultLauncherAlias")
    val discreetAlias = ComponentName(context.packageName, "com.blockbuddy.ui.DiscreetLauncherAlias")

    pm.setComponentEnabledSetting(
        discreetAlias,
        if (discreet) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP
    )
    pm.setComponentEnabledSetting(
        defaultAlias,
        if (discreet) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        PackageManager.DONT_KILL_APP
    )
}

@Composable
private fun LiveMetricsRow() {
    val stats by BlockBuddyApp.instance.statsTracker.statsFlow.collectAsState()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MetricTile("Apps Blocked", "${stats.appsBlocked}", EmeraldPrimary, Modifier.weight(1f))
        MetricTile("Sites Blocked", "${stats.sitesBlocked}", MuseViolet, Modifier.weight(1f))
        MetricTile("Unsafe Blocked", "${stats.adultBlocked}", CrimsonAlert, Modifier.weight(1f))
        MetricTile("DNS Cache", "${stats.dnsCacheHitPercent}%", AmberWarning, Modifier.weight(1f))
    }
}

@Composable
private fun MetricTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, color = accent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(label, color = TextSecondary, fontSize = 10.sp)
        }
    }
}

@Composable
private fun EngineSetupRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (enabled) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (enabled) EmeraldPrimary else AmberWarning,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(subtitle, color = TextSecondary, fontSize = 12.sp)
            }
            if (!enabled) {
                Button(
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                ) {
                    Text(actionLabel, color = Color(0xFF042F2E), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Text("ACTIVE", color = EmeraldPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SchedulesTab(
    snapshot: BlockPolicySnapshot,
    appLabelMap: Map<String, String>,
    onEditSchedule: (BlockSchedule) -> Unit
) {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val nowZdt = ZonedDateTime.now()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Lock Schedules", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(
                "Active schedules are tamper-locked until their window ends. Only Muse can unlock an item temporarily.",
                fontSize = 12.sp,
                color = TextSecondary
            )
        }

        items(snapshot.schedules, key = { it.id }) { schedule ->
            val isActiveNow = ScheduleEvaluator.isScheduleActive(schedule, nowZdt)
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(schedule.name, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(
                                text = schedule.formatWindow(),
                                color = EmeraldPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                        }
                        if (isActiveNow) {
                            Surface(
                                color = CrimsonAlert.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = CrimsonAlert, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("LOCKED NOW", color = CrimsonAlert, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = schedule.enabled,
                                    onCheckedChange = { checked ->
                                        val ok = app.policyStore.updateSchedule(schedule.copy(enabled = checked))
                                        if (!ok) {
                                            Toast.makeText(context, "Schedule is active and cannot be modified!", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                IconButton(onClick = { onEditSchedule(schedule) }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit", tint = TextSecondary)
                                }
                                IconButton(onClick = {
                                    val ok = app.policyStore.deleteSchedule(schedule.id)
                                    if (!ok) {
                                        Toast.makeText(context, "Cannot delete an active schedule!", Toast.LENGTH_SHORT).show()
                                    }
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = TextSecondary)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    val appNames = remember(schedule.blockedPackages, appLabelMap) {
                        schedule.blockedPackages
                            .map { friendlyAppName(it, appLabelMap) }
                            .sortedBy { it.lowercase(Locale.ROOT) }
                    }
                    TargetChipList(
                        label = "Blocked Apps (${appNames.size})",
                        items = appNames,
                        accent = EmeraldPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    TargetChipList(
                        label = "Blocked Websites (${schedule.blockedDomains.size})",
                        items = schedule.blockedDomains.sorted(),
                        accent = MuseViolet
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimersTab(
    snapshot: BlockPolicySnapshot,
    installedApps: List<InstalledAppInfo>,
    appLabelMap: Map<String, String>
) {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val nowMs = System.currentTimeMillis()
    val activeTimers = snapshot.timers.filter { it.endEpochMs > nowMs }

    var durationMinutes by remember { mutableIntStateOf(60) }
    var sitesText by remember { mutableStateOf("x.com, twitter.com, instagram.com, reddit.com, tiktok.com") }
    var selectedPackages by remember { mutableStateOf(setOf("com.twitter.android", "com.instagram.android", "com.reddit.frontpage")) }
    var showAppPicker by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Focus Timers", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(
                "Once started, a Focus Timer cannot be cancelled early. Only Muse can unlock an app or site if genuinely convinced.",
                fontSize = 12.sp,
                color = TextSecondary
            )
        }

        if (activeTimers.isNotEmpty()) {
            items(activeTimers, key = { it.id }) { timer ->
                val minsLeft = ((timer.endEpochMs - nowMs) / 60_000L).coerceAtLeast(1)
                val timerAppNames = remember(timer.blockedPackages, appLabelMap) {
                    timer.blockedPackages
                        .map { friendlyAppName(it, appLabelMap) }
                        .sortedBy { it.lowercase(Locale.ROOT) }
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF102A23)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(timer.name, color = EmeraldPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Surface(
                                color = EmeraldPrimary.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "${minsLeft}m left",
                                    color = EmeraldPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        TargetChipList(
                            label = "Blocked Apps (${timerAppNames.size})",
                            items = timerAppNames,
                            accent = EmeraldPrimary
                        )
                        TargetChipList(
                            label = "Blocked Websites (${timer.blockedDomains.size})",
                            items = timer.blockedDomains.sorted(),
                            accent = MuseViolet
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Start Quick Lock Timer", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(30, 60, 120, 240, 480).forEach { mins ->
                            val label = if (mins < 60) "${mins}m" else "${mins / 60}h"
                            FilterChip(
                                selected = durationMinutes == mins,
                                onClick = { durationMinutes = mins },
                                label = { Text(label) }
                            )
                        }
                    }

                    OutlinedButton(onClick = { showAppPicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Select Apps to Lock (${selectedPackages.size} selected)")
                    }

                    val selectedAppNames = remember(selectedPackages, appLabelMap) {
                        selectedPackages
                            .map { friendlyAppName(it, appLabelMap) }
                            .sortedBy { it.lowercase(Locale.ROOT) }
                    }
                    if (selectedAppNames.isNotEmpty()) {
                        TargetChipList(
                            label = "Selected Apps",
                            items = selectedAppNames,
                            accent = EmeraldPrimary
                        )
                    }

                    OutlinedTextField(
                        value = sitesText,
                        onValueChange = { sitesText = it },
                        label = { Text("Websites to block (comma-separated)") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = {
                            val domains = sitesText.split(",", "\n", " ")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .toSet()
                            app.policyStore.startFocusTimer(
                                name = "Focus Lock (${durationMinutes}m)",
                                durationMinutes = durationMinutes,
                                blockedPackages = selectedPackages,
                                blockedDomains = domains
                            )
                            Toast.makeText(context, "Focus Timer locked for ${durationMinutes}m!", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Lock Now", color = Color(0xFF042F2E), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            installedApps = installedApps,
            initialSelection = selectedPackages,
            onDismiss = { showAppPicker = false },
            onConfirm = {
                selectedPackages = it
                showAppPicker = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MuseConfigTab(
    snapshot: BlockPolicySnapshot,
    auditLog: List<MuseAuditEntry>,
    installedApps: List<InstalledAppInfo>
) {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val config = snapshot.museConfig
    val scope = rememberCoroutineScope()
    val gatekeeper = remember { MuseGatekeeper() }

    var showMuseAppPicker by remember { mutableStateOf(false) }
    var revealSecret by remember { mutableStateOf(false) }
    var endpointText by remember(config.localLlmEndpoint) { mutableStateOf(config.localLlmEndpoint) }
    var modelText by remember(config.localLlmModel) { mutableStateOf(config.localLlmModel) }
    var llmTestResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val dateFmt = remember { SimpleDateFormat("MMM dd HH:mm", Locale.getDefault()) }

    val linkedMuseLabel = remember(config.museAppPackage, installedApps) {
        if (config.museAppPackage.isBlank()) null
        else installedApps.find { it.packageName == config.museAppPackage }?.label ?: config.museAppPackage
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Muse AI Gatekeeper", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(
                "Link your installed Muse app so only Muse can trigger unlocks during active schedules & timers.",
                fontSize = 12.sp,
                color = TextSecondary
            )
        }

        // Link Installed Muse App (Works with ANY Muse app on the phone!)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1633)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Your Installed Muse App", color = MuseViolet, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        if (linkedMuseLabel != null) {
                            Surface(color = EmeraldPrimary.copy(alpha = 0.2f), shape = RoundedCornerShape(6.dp)) {
                                Text(
                                    "LINKED",
                                    color = EmeraldPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = if (linkedMuseLabel != null) {
                            "$linkedMuseLabel (${config.museAppPackage})"
                        } else {
                            "Not linked yet. Pick your Muse app so BlockBuddy opens it on lock screens and auto-unlocks the moment Muse approves your challenge code."
                        },
                        color = TextPrimary,
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { showMuseAppPicker = true },
                            colors = ButtonDefaults.buttonColors(containerColor = MuseViolet)
                        ) {
                            Text(if (linkedMuseLabel != null) "Change Muse App" else "Pick Muse App", color = Color.White)
                        }
                        if (linkedMuseLabel != null) {
                            OutlinedButton(onClick = {
                                app.policyStore.updateMuseConfig({ it.copy(museAppPackage = "") }, app.blockEngine)
                                Toast.makeText(context, "Unlinked Muse app", Toast.LENGTH_SHORT).show()
                            }) {
                                Text("Unlink")
                            }
                        }
                    }
                }
            }
        }

        // Local Muse HTTP Bridge Toggle
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local Muse HTTP API (127.0.0.1:48271)", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "0% idle CPU. Lets local Muse agents call /v1/status, /v1/unlock, and /v1/lock.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = config.localApiEnabled,
                        onCheckedChange = { enabled ->
                            app.policyStore.updateMuseConfig({ it.copy(localApiEnabled = enabled) }, app.blockEngine)
                            if (enabled) app.localMuseHttpServer.start() else app.localMuseHttpServer.stop()
                        }
                    )
                }
            }
        }

        // External Muse Pairing Secret (Masked by default!)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Muse Shared Secret (HMAC-SHA256)", color = MuseViolet, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        IconButton(onClick = { revealSecret = !revealSecret }) {
                            Icon(
                                imageVector = if (revealSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle Secret",
                                tint = TextSecondary
                            )
                        }
                    }
                    Text(
                        text = if (revealSecret) config.sharedSecretHex else "•".repeat(32) + " (tap eye to reveal)",
                        color = TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ObsidianSurfaceAlt, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Muse Secret", config.sharedSecretHex))
                            Toast.makeText(context, "Muse secret copied", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copy Secret")
                        }
                        OutlinedButton(onClick = {
                            app.policyStore.rotateMuseSecret()
                            Toast.makeText(context, "Rotated Muse secret", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Rotate")
                        }
                    }
                }
            }
        }

        // Guardrails: Max Duration & Daily Budget
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Muse Unlock Guardrails", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Max unlock duration per request", color = TextSecondary, fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5, 10, 15, 30).forEach { mins ->
                            FilterChip(
                                selected = config.maxUnlockMinutes == mins,
                                onClick = {
                                    app.policyStore.updateMuseConfig({ it.copy(maxUnlockMinutes = mins) }, app.blockEngine)
                                },
                                label = { Text("${mins}m") }
                            )
                        }
                    }
                    Text("Daily Muse unlock budget", color = TextSecondary, fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2, 3, 5, 10).forEach { limit ->
                            FilterChip(
                                selected = config.dailyUnlockLimit == limit,
                                onClick = {
                                    app.policyStore.updateMuseConfig({ it.copy(dailyUnlockLimit = limit) }, app.blockEngine)
                                },
                                label = { Text("$limit / day") }
                            )
                        }
                    }
                }
            }
        }

        // Optional On-Device Local LLM Server (127.0.0.1 only)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("On-Device Local LLM (127.0.0.1)", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Optional: Connect built-in Muse chat to Ollama / llama.cpp on localhost.", color = TextSecondary, fontSize = 12.sp)
                        }
                        Switch(
                            checked = config.useLocalLlm,
                            onCheckedChange = { enabled ->
                                app.policyStore.updateMuseConfig({ it.copy(useLocalLlm = enabled) }, app.blockEngine)
                            }
                        )
                    }
                    if (config.useLocalLlm) {
                        OutlinedTextField(
                            value = endpointText,
                            onValueChange = { endpointText = it },
                            label = { Text("Localhost Endpoint (127.0.0.1 only)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = modelText,
                            onValueChange = { modelText = it },
                            label = { Text("Local Model Name") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    app.policyStore.updateMuseConfig(
                                        { it.copy(localLlmEndpoint = endpointText.trim(), localLlmModel = modelText.trim()) },
                                        app.blockEngine
                                    )
                                    Toast.makeText(context, "Local LLM settings saved", Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MuseViolet)
                            ) {
                                Text("Save", color = Color.White)
                            }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    llmTestResult = withContext(Dispatchers.IO) {
                                        gatekeeper.testLocalLlmConnection(endpointText)
                                    }
                                }
                            }) {
                                Text("Test Connection")
                            }
                        }
                        llmTestResult?.let { (ok, msg) ->
                            Text(msg, color = if (ok) EmeraldPrimary else CrimsonAlert, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Audit Log
        item {
            Text("Muse Unlock Audit Log", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        if (auditLog.isEmpty()) {
            item {
                Text("No Muse unlock requests recorded yet.", color = TextSecondary, fontSize = 13.sp)
            }
        } else {
            items(auditLog.take(25)) { entry ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${if (entry.approved) "UNLOCKED" else "REJECTED"} • ${entry.target}",
                                color = if (entry.approved) EmeraldPrimary else CrimsonAlert,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = dateFmt.format(Date(entry.timestampMs)),
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = "${entry.source}${if (entry.durationMinutes > 0) " (${entry.durationMinutes}m)" else ""}: ${entry.reason}",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }

    if (showMuseAppPicker) {
        SingleAppPickerDialog(
            title = "Select Your Muse App",
            installedApps = installedApps,
            onDismiss = { showMuseAppPicker = false },
            onSelect = { chosen ->
                app.policyStore.updateMuseConfig({ it.copy(museAppPackage = chosen.packageName) }, app.blockEngine)
                Toast.makeText(context, "Linked ${chosen.label} as your Muse app!", Toast.LENGTH_SHORT).show()
                showMuseAppPicker = false
            }
        )
    }
}

@Composable
private fun SingleAppPickerDialog(
    title: String,
    installedApps: List<InstalledAppInfo>,
    onDismiss: () -> Unit,
    onSelect: (InstalledAppInfo) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, installedApps) {
        if (query.isBlank()) installedApps
        else installedApps.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.height(360.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search Muse or AI assistant...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(filtered, key = { it.packageName }) { appInfo ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(appInfo) }
                                .padding(vertical = 10.dp, horizontal = 4.dp)
                        ) {
                            Text(appInfo.label, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(appInfo.packageName, color = TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleEditorDialog(
    initialSchedule: BlockSchedule?,
    installedApps: List<InstalledAppInfo>,
    appLabelMap: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (BlockSchedule) -> Unit
) {
    var name by remember { mutableStateOf(initialSchedule?.name ?: "Daytime Focus") }
    var startHour by remember { mutableStateOf(((initialSchedule?.startMinuteOfDay ?: (8 * 60)) / 60).toString()) }
    var startMin by remember { mutableStateOf(String.format("%02d", (initialSchedule?.startMinuteOfDay ?: 0) % 60)) }
    var endHour by remember { mutableStateOf(((initialSchedule?.endMinuteOfDay ?: (23 * 60)) / 60).toString()) }
    var endMin by remember { mutableStateOf(String.format("%02d", (initialSchedule?.endMinuteOfDay ?: 0) % 60)) }
    var selectedDays by remember { mutableStateOf(initialSchedule?.daysOfWeek ?: setOf(1, 2, 3, 4, 5, 6, 7)) }
    var domainsText by remember {
        mutableStateOf(
            initialSchedule?.blockedDomains?.joinToString(", ")
                ?: "x.com, twitter.com, instagram.com, reddit.com, tiktok.com"
        )
    }
    var selectedApps by remember { mutableStateOf(initialSchedule?.blockedPackages ?: emptySet()) }
    var showAppPicker by remember { mutableStateOf(false) }

    val dayLabels = listOf(1 to "M", 2 to "T", 3 to "W", 4 to "T", 5 to "F", 6 to "S", 7 to "S")
    val quickSites = listOf("x.com", "twitter.com", "instagram.com", "reddit.com", "tiktok.com", "youtube.com", "facebook.com", "twitch.tv")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialSchedule == null) "New Lock Schedule" else "Edit Schedule") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Quick Presets
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = false,
                        onClick = { name = "Daytime Focus"; startHour = "8"; startMin = "00"; endHour = "23"; endMin = "00" },
                        label = { Text("08–23", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = false,
                        onClick = { name = "Work Hours"; startHour = "9"; startMin = "00"; endHour = "18"; endMin = "00" },
                        label = { Text("09–18", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = false,
                        onClick = { name = "Night Sleep"; startHour = "22"; startMin = "00"; endHour = "7"; endMin = "00" },
                        label = { Text("22–07", fontSize = 11.sp) }
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Schedule Name") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startHour,
                        onValueChange = { startHour = it.filter(Char::isDigit).take(2) },
                        label = { Text("Start Hr") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = startMin,
                        onValueChange = { startMin = it.filter(Char::isDigit).take(2) },
                        label = { Text("Min") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = endHour,
                        onValueChange = { endHour = it.filter(Char::isDigit).take(2) },
                        label = { Text("End Hr") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = endMin,
                        onValueChange = { endMin = it.filter(Char::isDigit).take(2) },
                        label = { Text("Min") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }

                val previewSh = (startHour.toIntOrNull() ?: 8).coerceIn(0, 23)
                val previewSm = (startMin.toIntOrNull() ?: 0).coerceIn(0, 59)
                val previewEh = (endHour.toIntOrNull() ?: 23).coerceIn(0, 23)
                val previewEm = (endMin.toIntOrNull() ?: 0).coerceIn(0, 59)
                val previewSchedule = BlockSchedule(
                    name = name.ifBlank { "Focus Schedule" },
                    startMinuteOfDay = previewSh * 60 + previewSm,
                    endMinuteOfDay = previewEh * 60 + previewEm,
                    daysOfWeek = selectedDays.ifEmpty { setOf(1, 2, 3, 4, 5, 6, 7) },
                    enabled = initialSchedule?.enabled ?: true
                )
                val willBeActiveImmediately = ScheduleEvaluator.isScheduleActive(previewSchedule, ZonedDateTime.now())

                Surface(
                    color = if (willBeActiveImmediately) CrimsonAlert.copy(alpha = 0.16f) else EmeraldPrimary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (willBeActiveImmediately) {
                            "⚠ ACTIVE RIGHT NOW (${previewSchedule.formatWindow()}) — Saving will lock immediately and cannot be edited until the window ends!"
                        } else {
                            "✓ Window: ${previewSchedule.formatWindow()} (Not active right now)"
                        },
                        color = if (willBeActiveImmediately) Color(0xFFFCA5A5) else EmeraldPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    dayLabels.forEach { (dayNum, label) ->
                        FilterChip(
                            selected = dayNum in selectedDays,
                            onClick = {
                                selectedDays = if (dayNum in selectedDays) selectedDays - dayNum else selectedDays + dayNum
                            },
                            label = { Text(label) }
                        )
                    }
                }

                OutlinedButton(onClick = { showAppPicker = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Pick Blocked Apps (${selectedApps.size})")
                }

                val selectedAppNames = remember(selectedApps, appLabelMap) {
                    selectedApps
                        .map { friendlyAppName(it, appLabelMap) }
                        .sortedBy { it.lowercase(Locale.ROOT) }
                }
                if (selectedAppNames.isNotEmpty()) {
                    TargetChipList(
                        label = "Apps in this schedule",
                        items = selectedAppNames,
                        accent = EmeraldPrimary
                    )
                }

                OutlinedTextField(
                    value = domainsText,
                    onValueChange = { domainsText = it },
                    label = { Text("Blocked Websites (comma-separated)") }
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    quickSites.forEach { site ->
                        val present = domainsText.contains(site, ignoreCase = true)
                        FilterChip(
                            selected = present,
                            onClick = {
                                val current = domainsText.split(",", "\n", " ").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
                                if (present) current.remove(site) else current.add(site)
                                domainsText = current.joinToString(", ")
                            },
                            label = { Text(site, fontSize = 11.sp) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val sh = (startHour.toIntOrNull() ?: 8).coerceIn(0, 23)
                val sm = (startMin.toIntOrNull() ?: 0).coerceIn(0, 59)
                val eh = (endHour.toIntOrNull() ?: 23).coerceIn(0, 23)
                val em = (endMin.toIntOrNull() ?: 0).coerceIn(0, 59)
                val domains = domainsText.split(",", "\n", " ")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                val base = initialSchedule ?: BlockSchedule(name = "Focus Schedule", startMinuteOfDay = 480, endMinuteOfDay = 1380)
                onSave(
                    base.copy(
                        name = name.ifBlank { "Focus Schedule" },
                        startMinuteOfDay = sh * 60 + sm,
                        endMinuteOfDay = eh * 60 + em,
                        daysOfWeek = selectedDays.ifEmpty { setOf(1, 2, 3, 4, 5, 6, 7) },
                        blockedPackages = selectedApps,
                        blockedDomains = domains,
                        enabled = initialSchedule?.enabled ?: true
                    )
                )
            }) {
                Text(if (initialSchedule == null) "Save & Arm" else "Update")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )

    if (showAppPicker) {
        AppPickerDialog(
            installedApps = installedApps,
            initialSelection = selectedApps,
            onDismiss = { showAppPicker = false },
            onConfirm = {
                selectedApps = it
                showAppPicker = false
            }
        )
    }
}

@Composable
private fun AppPickerDialog(
    installedApps: List<InstalledAppInfo>,
    initialSelection: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(initialSelection) }

    val filtered = remember(query, installedApps) {
        if (query.isBlank()) installedApps
        else installedApps.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Apps to Block") },
        text = {
            Column(modifier = Modifier.height(360.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search installed apps...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(filtered, key = { it.packageName }) { appInfo ->
                        val isChecked = appInfo.packageName in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (isChecked) selected - appInfo.packageName else selected + appInfo.packageName
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = {
                                    selected = if (it) selected + appInfo.packageName else selected - appInfo.packageName
                                }
                            )
                            Column {
                                Text(appInfo.label, color = TextPrimary, fontSize = 14.sp)
                                Text(appInfo.packageName, color = TextSecondary, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selected) }) { Text("Done (${selected.size})") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TargetChipList(
    label: String,
    items: List<String>,
    accent: Color,
    emptyText: String = "None"
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        if (items.isEmpty()) {
            Text(emptyText, color = TextSecondary.copy(alpha = 0.7f), fontSize = 12.sp)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items.forEach { item ->
                    Surface(
                        color = accent.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = item,
                            color = TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun friendlyAppName(packageName: String, appLabelMap: Map<String, String>): String {
    appLabelMap[packageName]?.let { return it }
    return when (packageName) {
        "com.twitter.android" -> "X (Twitter)"
        "com.instagram.android" -> "Instagram"
        "com.reddit.frontpage" -> "Reddit"
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> "TikTok"
        "com.google.android.youtube" -> "YouTube"
        "com.facebook.katana" -> "Facebook"
        "com.snapchat.android" -> "Snapchat"
        else -> packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}

private fun loadInstalledApps(context: Context): List<InstalledAppInfo> {
    val pm = context.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = pm.queryIntentActivities(launcherIntent, 0)
    return resolved
        .mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString() ?: pkg
            InstalledAppInfo(pkg, label)
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase(Locale.ROOT) }
}

private fun isDeviceAdminEnabled(context: Context): Boolean {
    val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    return dpm.isAdminActive(ComponentName(context, BlockBuddyDeviceAdminReceiver::class.java))
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openOemAutostartSettings(context: Context) {
    val oemIntents = listOf(
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        Intent().setComponent(ComponentName("com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity")),
        Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
        Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
        Intent().setComponent(ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")),
        Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")),
        Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"))
    )
    for (intent in oemIntents) {
        try {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                return
            }
        } catch (_: Exception) {
        }
    }
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        )
    } catch (_: Exception) {
    }
}

private fun requestIgnoreBatteryOptimizations(context: Context) {
    val packageUri = Uri.parse("package:${context.packageName}")
    // Prefer AOSP Settings directly so OEMs (e.g., Xiaomi HyperOS/MIUI Security Center)
    // do not hijack the intent without actually updating Android's Doze whitelist.
    val aospIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = packageUri
        setPackage("com.android.settings")
    }
    val fallbackIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = packageUri
    }
    try {
        if (aospIntent.resolveActivity(context.packageManager) != null) {
            context.startActivity(aospIntent)
        } else {
            context.startActivity(fallbackIntent)
        }
    } catch (_: Exception) {
        try {
            context.startActivity(fallbackIntent)
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
