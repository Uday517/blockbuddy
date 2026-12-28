package com.blockbuddy.ui

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.engine.ScheduleEvaluator
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.BlockSchedule
import com.blockbuddy.model.MuseAuditEntry
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.security.BlockBuddyDeviceAdminReceiver
import com.blockbuddy.security.MuseCrypto
import com.blockbuddy.service.BlockBuddyAccessibilityService
import com.blockbuddy.service.BlockBuddyVpnService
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

    /**
     * Handles signed deep links from external AI assistants:
     * blockbuddy://muse/unlock?target=x.com&type=DOMAIN&duration=10&ts=1735420000&nonce=abc123&sig=<hmac>&reason=...
     */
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
                UnlockExpiryReceiver.scheduleExpiry(this, res.grant.id, res.grant.expiresAtEpochMs)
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
    var showCreateScheduleDialog by remember { mutableStateOf(false) }

    val installedApps = remember { loadInstalledApps(context) }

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
                    onClick = { showCreateScheduleDialog = true },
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
                    onStartVpn = {
                        val prep = VpnService.prepare(context)
                        if (prep != null) {
                            vpnPermissionLauncher.launch(prep)
                        } else {
                            BlockBuddyVpnService.start(context)
                        }
                    }
                )
                1 -> SchedulesTab(snapshot = snapshot)
                2 -> TimersTab(snapshot = snapshot, installedApps = installedApps)
                3 -> MuseConfigTab(snapshot = snapshot, auditLog = auditLog)
            }
        }
    }

    if (showCreateScheduleDialog) {
        CreateScheduleDialog(
            installedApps = installedApps,
            onDismiss = { showCreateScheduleDialog = false },
            onSave = { schedule ->
                app.policyStore.addSchedule(schedule)
                showCreateScheduleDialog = false
            }
        )
    }
}

@Composable
private fun ShieldOverviewTab(
    snapshot: BlockPolicySnapshot,
    onStartVpn: () -> Unit
) {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val accessibilityActive = BlockBuddyAccessibilityService.isServiceRunning()
    val vpnActive = BlockBuddyVpnService.isRunning.get()
    val deviceAdminActive = isDeviceAdminEnabled(context)
    val batteryUnrestricted = isIgnoringBatteryOptimizations(context)
    val nowMs = System.currentTimeMillis()
    val anyLockActive = app.blockEngine.isAnyScheduleOrTimerActive(snapshot, nowMs)
    val activeGrants = snapshot.grants.filter { it.expiresAtEpochMs > nowMs }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "BlockBuddy",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            Text(
                text = "100% Local • Zero-Polling • DNS-Only Shield",
                fontSize = 13.sp,
                color = TextSecondary
            )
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
                            text = "18+ / Porn Shield: PERMANENTLY ON",
                            color = Color(0xFFFCA5A5),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = "Indefinite • All Browsers + DNS (1.1.1.3) • Cannot be disabled or unlocked by Muse.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Live Enforcement Status
        item {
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
                onAction = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            )
        }

        item {
            EngineSetupRow(
                title = "Local DNS-Only VPN Shield",
                subtitle = "Blocks websites in ALL browsers (0% traffic proxy)",
                enabled = vpnActive,
                actionLabel = "Start",
                onAction = onStartVpn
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

        item {
            EngineSetupRow(
                title = "Battery Unrestricted",
                subtitle = "Keeps event-driven shield alive without Doze kills",
                enabled = batteryUnrestricted,
                actionLabel = "Allow",
                onAction = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    context.startActivity(intent)
                }
            )
        }

        // Anti-Tamper Settings Lock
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
                        Text("Anti-Tamper Settings Guard", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "Blocks Force Stop, Accessibility disable & Private DNS tampering in Android Settings.",
                            color = TextSecondary,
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
                                    "Cannot disarm Anti-Tamper while a schedule or timer is active!",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }
            }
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

@Composable
private fun SchedulesTab(snapshot: BlockPolicySnapshot) {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val nowZdt = ZonedDateTime.now()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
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

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Apps (${schedule.blockedPackages.size}): " +
                            schedule.blockedPackages.take(4).joinToString(", ").ifBlank { "None" } +
                            if (schedule.blockedPackages.size > 4) " +${schedule.blockedPackages.size - 4} more" else "",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Websites (${schedule.blockedDomains.size}): " +
                            schedule.blockedDomains.take(6).joinToString(", ").ifBlank { "None" },
                        color = TextSecondary,
                        fontSize = 12.sp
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
    installedApps: List<InstalledAppInfo>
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
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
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
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF102A23)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(timer.name, color = EmeraldPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("${minsLeft} minutes remaining • ${timer.blockedPackages.size} apps • ${timer.blockedDomains.size} sites", color = TextPrimary, fontSize = 13.sp)
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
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

@Composable
private fun MuseConfigTab(
    snapshot: BlockPolicySnapshot,
    auditLog: List<MuseAuditEntry>
) {
    val context = LocalContext.current
    val app = BlockBuddyApp.instance
    val config = snapshot.museConfig

    var endpointText by remember(config.localLlmEndpoint) { mutableStateOf(config.localLlmEndpoint) }
    var modelText by remember(config.localLlmModel) { mutableStateOf(config.localLlmModel) }
    val dateFmt = remember { SimpleDateFormat("MMM dd HH:mm", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Muse AI Gatekeeper", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(
                "100% local unlock authority. External AI assistants (like Muse) authenticate via HMAC-SHA256.",
                fontSize = 12.sp,
                color = TextSecondary
            )
        }

        // External Muse Pairing Secret
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("External Muse Shared Secret (HMAC-SHA256)", color = MuseViolet, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        text = config.sharedSecretHex,
                        color = TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ObsidianSurfaceAlt, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    Text(
                        text = "IPC Action: com.blockbuddy.action.MUSE_UNLOCK\nDeep Link: blockbuddy://muse/unlock?target=...&duration=...&ts=...&nonce=...&sig=...",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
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
                            Text("Save Local LLM Config", color = Color.White)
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateScheduleDialog(
    installedApps: List<InstalledAppInfo>,
    onDismiss: () -> Unit,
    onSave: (BlockSchedule) -> Unit
) {
    var name by remember { mutableStateOf("Work Focus") }
    var startHour by remember { mutableStateOf("8") }
    var startMin by remember { mutableStateOf("00") }
    var endHour by remember { mutableStateOf("23") }
    var endMin by remember { mutableStateOf("00") }
    var selectedDays by remember { mutableStateOf(setOf(1, 2, 3, 4, 5, 6, 7)) }
    var domainsText by remember { mutableStateOf("x.com, twitter.com, instagram.com, reddit.com") }
    var selectedApps by remember { mutableStateOf(emptySet<String>()) }
    var showAppPicker by remember { mutableStateOf(false) }

    val dayLabels = listOf(1 to "M", 2 to "T", 3 to "W", 4 to "T", 5 to "F", 6 to "S", 7 to "S")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Lock Schedule") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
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

                OutlinedTextField(
                    value = domainsText,
                    onValueChange = { domainsText = it },
                    label = { Text("Blocked Websites (comma-separated)") }
                )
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
                onSave(
                    BlockSchedule(
                        name = name.ifBlank { "Focus Schedule" },
                        startMinuteOfDay = sh * 60 + sm,
                        endMinuteOfDay = eh * 60 + em,
                        daysOfWeek = selectedDays.ifEmpty { setOf(1, 2, 3, 4, 5, 6, 7) },
                        blockedPackages = selectedApps,
                        blockedDomains = domains,
                        enabled = true
                    )
                )
            }) {
                Text("Save & Arm")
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
