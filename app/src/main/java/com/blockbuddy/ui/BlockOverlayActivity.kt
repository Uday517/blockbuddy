package com.blockbuddy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.engine.MuseGatekeeper
import com.blockbuddy.engine.MuseMessage
import com.blockbuddy.engine.MuseReply
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.service.MuseAppVerdictParser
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen lock shield displayed immediately when a blocked app or website is accessed.
 *
 * - For 18+/Adult blocks: NO bypass, NO Muse chat, NO mercy.
 * - For Schedule/Timer blocks: Launches the user's linked Muse app with a single-use challenge
 *   token (auto-unlocks the instant Muse approves!) or offers the built-in local Muse chat.
 */
class BlockOverlayActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        renderFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderFromIntent(intent)
    }

    private fun renderFromIntent(intent: Intent) {
        val target = intent.getStringExtra(EXTRA_TARGET).orEmpty()
        val targetType = runCatching {
            TargetType.valueOf(intent.getStringExtra(EXTRA_TARGET_TYPE) ?: TargetType.APP.name)
        }.getOrDefault(TargetType.APP)
        val isPermanentAdult = intent.getBooleanExtra(EXTRA_IS_PERMANENT_ADULT, false)
        val reasonTitle = intent.getStringExtra(EXTRA_REASON_TITLE) ?: "Blocked"
        val reasonDetail = intent.getStringExtra(EXTRA_REASON_DETAIL) ?: "Protected by BlockBuddy."
        val linkedMusePkg = BlockBuddyApp.instance.policyStore.currentSnapshot().museConfig.museAppPackage
        val isAntiTamperDisarm = target.equals(
            com.blockbuddy.data.BlockPolicyStore.ANTI_TAMPER_DISARM_TARGET,
            ignoreCase = true
        )
        val displayTarget = when {
            isAntiTamperDisarm -> "Anti-Tamper Settings Guard"
            targetType == TargetType.APP && target.isNotBlank() -> {
                runCatching {
                    val appInfo = packageManager.getApplicationInfo(target, 0)
                    packageManager.getApplicationLabel(appInfo).toString()
                }.getOrDefault(target)
            }
            else -> target
        }

        setContent {
            BlockBuddyTheme {
                BlockShieldScreen(
                    target = target,
                    displayTarget = displayTarget,
                    targetType = targetType,
                    isPermanentAdult = isPermanentAdult,
                    reasonTitle = reasonTitle,
                    reasonDetail = reasonDetail,
                    linkedMusePackage = linkedMusePkg,
                    onGoHome = {
                        val home = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(home)
                        finish()
                    },
                    onOpenMuseApp = {
                        val app = BlockBuddyApp.instance
                        val cfg = app.policyStore.currentSnapshot().museConfig
                        val challenge = app.policyStore.createMuseChallenge(target, targetType)
                        val prompt = MuseAppVerdictParser.buildPromptForMuseApp(
                            target = target,
                            lockContext = reasonTitle,
                            challengeCode = challenge.code,
                            maxMinutes = cfg.maxUnlockMinutes
                        )
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("BlockBuddy Muse Prompt", prompt))

                        val launch = packageManager.getLaunchIntentForPackage(cfg.museAppPackage)
                        if (launch != null) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            Toast.makeText(
                                this@BlockOverlayActivity,
                                "Prompt copied (${challenge.code})! Paste in Muse — unlocks automatically once Muse approves.",
                                Toast.LENGTH_LONG
                            ).show()
                            startActivity(launch)
                            finish()
                        } else {
                            Toast.makeText(
                                this@BlockOverlayActivity,
                                "Linked Muse app not found. Re-link it in BlockBuddy -> Muse AI tab.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    onUnlockGranted = { durationMinutes, summaryReason ->
                        val app = BlockBuddyApp.instance
                        val res = app.policyStore.grantMuseUnlock(
                            target = target,
                            targetType = targetType,
                            durationMinutes = durationMinutes,
                            grantedBy = "Muse (Local Gatekeeper)",
                            reason = summaryReason
                        )
                        if (res is UnlockGrantResult.Granted) {
                            UnlockExpiryReceiver.scheduleExpiry(
                                this@BlockOverlayActivity,
                                res.grant.id,
                                res.grant.expiresAtEpochMs,
                                res.grant.target
                            )
                            if (targetType == TargetType.APP && !isAntiTamperDisarm) {
                                packageManager.getLaunchIntentForPackage(target)?.let { launch ->
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    startActivity(launch)
                                }
                            }
                            finish()
                            null
                        } else if (res is UnlockGrantResult.Rejected) {
                            res.message
                        } else null
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_TARGET = "extra_target"
        const val EXTRA_TARGET_TYPE = "extra_target_type"
        const val EXTRA_IS_PERMANENT_ADULT = "extra_is_permanent_adult"
        const val EXTRA_REASON_TITLE = "extra_reason_title"
        const val EXTRA_REASON_DETAIL = "extra_reason_detail"
    }
}

@Composable
private fun BlockShieldScreen(
    target: String,
    displayTarget: String,
    targetType: TargetType,
    isPermanentAdult: Boolean,
    reasonTitle: String,
    reasonDetail: String,
    linkedMusePackage: String,
    onGoHome: () -> Unit,
    onOpenMuseApp: () -> Unit,
    onUnlockGranted: (Int, String) -> String?
) {
    val gatekeeper = remember { MuseGatekeeper() }
    val scope = rememberCoroutineScope()
    val app = BlockBuddyApp.instance
    val auditLog by app.policyStore.auditLogFlow.collectAsState()
    val snapshot by app.policyStore.snapshotFlow.collectAsState()
    val dailyLimit = snapshot.museConfig.dailyUnlockLimit
    val remainingBudget = remember(auditLog, dailyLimit) { app.policyStore.remainingDailyUnlocks() }

    var showMuseChat by remember { mutableStateOf(false) }
    var inputText by remember { mutableStateOf("") }
    var isThinking by remember { mutableStateOf(false) }
    var rejectionBanner by remember { mutableStateOf<String?>(null) }
    var cooldownSecondsLeft by remember { mutableIntStateOf(0) }

    LaunchedEffect(cooldownSecondsLeft) {
        if (cooldownSecondsLeft > 0) {
            delay(1000L)
            cooldownSecondsLeft -= 1
        }
    }

    val messages = remember(target, reasonTitle) {
        mutableStateListOf(
            MuseMessage(
                isUser = false,
                text = gatekeeper.openingPrompt(target, reasonTitle)
            )
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .imePadding(),
        color = ObsidianBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            Icon(
                imageVector = if (isPermanentAdult) Icons.Default.Block else Icons.Default.Lock,
                contentDescription = null,
                tint = if (isPermanentAdult) CrimsonAlert else EmeraldPrimary,
                modifier = Modifier.size(64.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = reasonTitle,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = if (isPermanentAdult) CrimsonAlert else TextPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = displayTarget,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = EmeraldPrimary,
                textAlign = TextAlign.Center
            )
            if (displayTarget != target && target.isNotBlank()) {
                Text(
                    text = target,
                    fontSize = 12.sp,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = reasonDetail,
                fontSize = 14.sp,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(20.dp))

            if (isPermanentAdult) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1115)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "PERMANENT SAFE BROWSING BLOCK ACTIVE\nThis content is blocked indefinitely across all browsers and DNS. It cannot be scheduled, paused, or unlocked by Muse.",
                        color = Color(0xFFFCA5A5),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Button(
                    onClick = onGoHome,
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Close & Return to Focus", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            } else {
                if (!showMuseChat) {
                    Spacer(modifier = Modifier.weight(1f))

                    if (linkedMusePackage.isNotBlank()) {
                        Button(
                            onClick = onOpenMuseApp,
                            colors = ButtonDefaults.buttonColors(containerColor = MuseViolet),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Open Muse App to Unlock ($remainingBudget/$dailyLimit left)", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedButton(
                            onClick = { showMuseChat = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Or Use Built-in Local Muse", color = MuseViolet)
                        }
                    } else {
                        Button(
                            onClick = { showMuseChat = true },
                            colors = ButtonDefaults.buttonColors(containerColor = MuseViolet),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Convince Muse to Unlock ($remainingBudget/$dailyLimit left today)", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = if (linkedMusePackage.isNotBlank()) {
                            "Copies a single-use challenge prompt & opens your Muse app. Unlocks automatically the moment Muse approves."
                        } else {
                            "Tip: Link your installed Muse app in BlockBuddy -> Muse AI tab to unlock directly from your Muse app."
                        },
                        fontSize = 12.sp,
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedButton(
                        onClick = onGoHome,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Stay Focused (Go Home)", color = TextPrimary)
                    }
                } else {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MuseViolet, modifier = Modifier.size(18.dp))
                                    Text("Muse Gatekeeper", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                }
                                Text(
                                    text = "$remainingBudget/$dailyLimit unlocks left",
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                            }

                            rejectionBanner?.let { msg ->
                                Text(
                                    text = msg,
                                    color = CrimsonAlert,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                            }

                            if (cooldownSecondsLeft > 0) {
                                Text(
                                    text = "Cooldown active: wait ${cooldownSecondsLeft}s before appealing again.",
                                    color = AmberWarning,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                            }

                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(messages) { msg ->
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = if (msg.isUser) Alignment.CenterEnd else Alignment.CenterStart
                                    ) {
                                        Surface(
                                            color = if (msg.isUser) MuseViolet.copy(alpha = 0.28f) else ObsidianSurfaceAlt,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth(0.88f)
                                        ) {
                                            Text(
                                                text = msg.text,
                                                color = TextPrimary,
                                                fontSize = 13.sp,
                                                modifier = Modifier.padding(10.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            if (isThinking) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(vertical = 6.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MuseViolet)
                                    Text("Muse is evaluating...", color = TextSecondary, fontSize = 12.sp)
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                            ) {
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
                                    enabled = cooldownSecondsLeft == 0 && !isThinking,
                                    placeholder = {
                                        Text(
                                            if (cooldownSecondsLeft > 0) "Cooldown (${cooldownSecondsLeft}s)..."
                                            else "Explain why it can't wait...",
                                            fontSize = 13.sp
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    singleLine = false,
                                    maxLines = 3
                                )
                                IconButton(
                                    enabled = cooldownSecondsLeft == 0 && !isThinking && inputText.isNotBlank(),
                                    onClick = {
                                        val prompt = inputText.trim()
                                        inputText = ""
                                        messages.add(MuseMessage(isUser = true, text = prompt))
                                        isThinking = true
                                        val snapshot = app.policyStore.currentSnapshot()
                                        scope.launch {
                                            val reply = withContext(Dispatchers.IO) {
                                                gatekeeper.evaluate(
                                                    target = target,
                                                    targetType = targetType,
                                                    scheduleOrTimerReason = reasonTitle,
                                                    history = messages.toList(),
                                                    config = snapshot.museConfig
                                                )
                                            }
                                            isThinking = false
                                            when (reply) {
                                                is MuseReply.KeepTalking -> {
                                                    messages.add(MuseMessage(isUser = false, text = reply.replyText))
                                                }
                                                is MuseReply.Denied -> {
                                                    messages.add(MuseMessage(isUser = false, text = reply.replyText))
                                                    cooldownSecondsLeft = reply.cooldownSeconds
                                                }
                                                is MuseReply.Approved -> {
                                                    messages.add(MuseMessage(isUser = false, text = reply.replyText))
                                                    val err = onUnlockGranted(reply.durationMinutes, reply.summaryReason)
                                                    if (err != null) {
                                                        rejectionBanner = err
                                                    }
                                                }
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = MuseViolet)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(onClick = onGoHome, modifier = Modifier.fillMaxWidth()) {
                        Text("Give Up & Return to Focus", color = TextPrimary)
                    }
                }
            }
        }
    }
}
