package com.tiktokstreakbot.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.app.ActivityCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AuthState

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContent {
            TikTokStreakTheme {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MonoColors.BgDark)
                        .safeDrawingPadding(),
                    color = MonoColors.BgDark
                ) {
                    if (viewModel.isMultiAccountEdition) {
                        MasterTerminalScreen(viewModel)
                    } else {
                        MainScreen(viewModel)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setUiActive(true)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissionsAndRescheduleIfChanged()
        viewModel.refreshAuthNow()
    }

    override fun onStop() {
        viewModel.setUiActive(false)
        super.onStop()
    }
}

@Composable
private fun MainScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val config by vm.config.collectAsState()
    val logs by vm.logs.collectAsState()
    val authState by vm.authState.collectAsState()
    val isRunning by vm.isRunning.collectAsState()
    val countdown by vm.countdown.collectAsState()
    val todayDate by vm.todayDate.collectAsState()
    val pulse by vm.statusPulse.collectAsState()
    val perms by vm.permissions.collectAsState()
    val saveFeedback by vm.saveFeedback.collectAsState()
    val updateState by vm.updateState.collectAsState()

    var activeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = ACTIVITY LOG default
    var notifRequestedOnce by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(authState) {
        if (authState == AuthState.CONNECTED) {
            vm.maybeAutoRefreshInbox()
        }
    }

    val loginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        vm.refreshAuthNow()
        if (result.resultCode == Activity.RESULT_OK) {
            vm.refreshInbox()
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        notifRequestedOnce = true
        vm.refreshPermissions()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "TIKTOK STREAK BOT",
                    color = MonoColors.TextWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dotColor = when {
                        authState == AuthState.CONNECTED && pulse -> MonoColors.StatusGreenPulse
                        authState == AuthState.CONNECTED -> MonoColors.StatusGreen
                        pulse -> MonoColors.StatusRedPulse
                        else -> MonoColors.StatusRed
                    }
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(dotColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val statusLabel = when (authState) {
                        AuthState.CONNECTED -> "CONNECTED"
                        AuthState.DISCONNECTED -> "DISCONNECTED"
                        AuthState.SESSION_EXPIRED -> "EXPIRED"
                    }
                    Text(
                        text = statusLabel,
                        color = MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { vm.runNow() },
                    enabled = !isRunning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MonoColors.ButtonWhite,
                        contentColor = MonoColors.BgDark
                    ),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (isRunning) "BUSY" else "RUN NOW",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                val authBtnLabel = when (authState) {
                    AuthState.CONNECTED -> "LOGOUT"
                    AuthState.DISCONNECTED -> "LOGIN"
                    AuthState.SESSION_EXPIRED -> "RE-LOGIN"
                }
                OutlinedButton(
                    onClick = {
                        if (authState == AuthState.CONNECTED) {
                            vm.logout()
                        } else {
                            val loginIntent = Intent(context, LoginWebViewActivity::class.java).apply {
                                if (authState == AuthState.SESSION_EXPIRED) {
                                    putExtra(LoginWebViewActivity.EXTRA_CLEAR_COOKIES, true)
                                }
                            }
                            loginLauncher.launch(loginIntent)
                        }
                    },
                    enabled = !(authState == AuthState.CONNECTED && isRunning),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = authBtnLabel,
                        color = MonoColors.TextWhite,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
        }

        // Auto-hiding update banner (shown when a newer GitHub Release exists)
        val bannerInfo = when (val st = updateState) {
            is UpdateUiState.Available -> st.info
            is UpdateUiState.Downloading -> st.info
            is UpdateUiState.Error -> st.info
            else -> null
        }
        if (bannerInfo != null) {
            val downloadingPct = (updateState as? UpdateUiState.Downloading)?.percent
            val errorMsg = (updateState as? UpdateUiState.Error)?.message
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.UpdateBannerBg)
                    .border(1.dp, MonoColors.StatusGreen)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = "UPDATE AVAILABLE: v${bannerInfo.version}",
                        color = MonoColors.TextWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!errorMsg.isNullOrBlank()) {
                        Text(
                            text = errorMsg,
                            color = MonoColors.StatusRedPulse,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { vm.downloadAndInstallUpdate(context) },
                        enabled = downloadingPct == null,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MonoColors.ButtonWhite,
                            contentColor = MonoColors.BgDark
                        ),
                        shape = RoundedCornerShape(4.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (downloadingPct != null) "DL $downloadingPct%" else "UPDATE",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    if (downloadingPct == null) {
                        OutlinedButton(
                            onClick = { vm.dismissUpdateBanner() },
                            shape = RoundedCornerShape(4.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("X", color = MonoColors.TextMuted, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Auto-hiding permission setup strip
        if (!perms.allGranted) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.WarningBg)
                    .border(1.dp, MonoColors.WarningBorder)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "BACKGROUND SETUP REQUIRED FOR LOCKED-SCREEN RUNS",
                    color = MonoColors.TextWhite,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                if (!perms.batteryUnrestricted) {
                    PermissionRow("Unrestricted Battery") {
                        runCatching {
                            context.startActivity(PermissionHelper.batteryExemptionIntent(context))
                        }.onFailure {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }
                    }
                }
                if (!perms.exactAlarmsAllowed) {
                    PermissionRow("Exact Alarms") {
                        runCatching {
                            context.startActivity(PermissionHelper.exactAlarmSettingsIntent(context))
                        }
                    }
                }
                if (!perms.notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PermissionRow("Notifications") {
                        val activity = context.findActivity()
                        val permanentlyDenied = notifRequestedOnce &&
                            activity != null &&
                            !ActivityCompat.shouldShowRequestPermissionRationale(
                                activity,
                                Manifest.permission.POST_NOTIFICATIONS
                            )
                        if (permanentlyDenied) {
                            runCatching {
                                context.startActivity(PermissionHelper.notificationSettingsIntent(context))
                            }.onFailure {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                        }
                                    )
                                }
                            }
                        } else {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }
        }

        // Sharp monochrome 3-tab strip (ACTIVITY LOG default)
        val tabTitles = listOf("ACTIVITY LOG", "FRIENDS", "SCHEDULE")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.BgDark)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabTitles.forEachIndexed { idx, title ->
                val selected = activeTab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            if (selected) MonoColors.ActiveBg else MonoColors.PanelBg,
                            RoundedCornerShape(4.dp)
                        )
                        .border(
                            1.dp,
                            if (selected) MonoColors.ButtonWhite else MonoColors.Border,
                            RoundedCornerShape(4.dp)
                        )
                        .clickable {
                            activeTab = idx
                            vm.clearSaveFeedback()
                            if (idx == 1) {
                                vm.maybeAutoRefreshInbox()
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = title,
                        color = if (selected) MonoColors.TextWhite else MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
            }
        }

        // Active tab body
        Box(modifier = Modifier.weight(1f)) {
            when (activeTab) {
                0 -> ActivityLogTab(
                    config = config,
                    todayDate = todayDate,
                    countdown = countdown,
                    logs = logs,
                    onClearLogs = { vm.clearLogs() }
                )
                1 -> FriendsTab(
                    config = config,
                    todayDate = todayDate,
                    isRunning = isRunning,
                    onRefreshInbox = { vm.refreshInbox() },
                    onSelectAll = { vm.setAllFriendsEnabled(true) },
                    onClearAll = { vm.setAllFriendsEnabled(false) },
                    onSendGroupTest = { vm.sendGroupTest() },
                    onToggleFriend = { uid, en -> vm.toggleFriend(uid, en) },
                    onSendTest = { uid, name -> vm.sendTest(uid, name) }
                )
                2 -> ScheduleTab(
                    config = config,
                    saveFeedback = saveFeedback,
                    appVersion = vm.appVersion,
                    updateStatusLabel = when (val st = updateState) {
                        is UpdateUiState.Checking -> "Checking GitHub Releases..."
                        is UpdateUiState.UpToDate -> "Up to date"
                        is UpdateUiState.Available -> "Update v${st.info.version} ready"
                        is UpdateUiState.Downloading -> "Downloading ${st.percent}%..."
                        is UpdateUiState.Error -> st.message
                        UpdateUiState.Idle -> null
                    },
                    isCheckingUpdates = updateState is UpdateUiState.Checking || updateState is UpdateUiState.Downloading,
                    onCheckUpdates = { vm.checkForUpdates(manual = true) },
                    onSave = { en, daily, roll, boot, refreshHrs, mode, defTxt, poolTxt ->
                        vm.saveScheduleAndMessages(en, daily, roll, boot, refreshHrs, mode, defTxt, poolTxt)
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(label: String, onGrant: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = MonoColors.ButtonWhite,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )
        OutlinedButton(onClick = onGrant, shape = RoundedCornerShape(4.dp)) {
            Text("ALLOW", color = MonoColors.TextWhite, fontSize = 11.sp)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
