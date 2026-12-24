package com.tiktokstreakbot.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import com.tiktokstreakbot.data.AccountSlot
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.LogEntry
import com.tiktokstreakbot.data.MessageMode
import kotlinx.coroutines.delay

@Composable
fun MasterTerminalScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val globalConfig by vm.config.collectAsState()
    val logs by vm.logs.collectAsState()
    val isRunning by vm.isRunning.collectAsState()
    val statusBanner by vm.multiStatusBanner.collectAsState()
    val snapshots by vm.accountSnapshots.collectAsState()
    val selectedAccountId by vm.selectedAccountId.collectAsState()
    val countdown by vm.countdown.collectAsState()
    val todayDate by vm.todayDate.collectAsState()
    val pulse by vm.statusPulse.collectAsState()
    val perms by vm.permissions.collectAsState()
    val saveFeedback by vm.saveFeedback.collectAsState()
    val updateState by vm.updateState.collectAsState()

    var masterTab by rememberSaveable { mutableIntStateOf(0) } // 0=FLEET, 1=MASTER LOG, 2=SCHEDULE
    var accountTab by rememberSaveable { mutableIntStateOf(0) } // 0=FRIENDS, 1=MESSAGES, 2=LOG
    var notifRequestedOnce by rememberSaveable { mutableStateOf(false) }

    var showAddDialog by remember { mutableStateOf(false) }
    var newAccountLabel by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<AccountSlot?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<AccountSlot?>(null) }

    val loginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        vm.refreshAuthNow()
        val acctId = result.data?.getStringExtra(LoginWebViewActivity.EXTRA_ACCOUNT_ID)
        if (result.resultCode == Activity.RESULT_OK && !acctId.isNullOrBlank()) {
            vm.refreshAccountInbox(acctId)
        }
    }

    fun launchAccountLogin(slot: AccountSlot, clearCookies: Boolean) {
        val intent = Intent(context, LoginWebViewActivity::class.java).apply {
            putExtra(LoginWebViewActivity.EXTRA_ACCOUNT_ID, slot.id)
            putExtra(LoginWebViewActivity.EXTRA_PROFILE_NAME, slot.profileName)
            putExtra(LoginWebViewActivity.EXTRA_ACCOUNT_LABEL, slot.displayLabel)
            if (clearCookies) {
                putExtra(LoginWebViewActivity.EXTRA_CLEAR_COOKIES, true)
            }
        }
        loginLauncher.launch(intent)
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        notifRequestedOnce = true
        vm.refreshPermissions()
    }

    val connectedCount = snapshots.count { it.authState == AuthState.CONNECTED }
    val enabledAcctCount = snapshots.count { it.slot.enabled }

    Column(modifier = Modifier.fillMaxSize()) {
        // Master Terminal Top Bar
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
                    text = "TIKTOK STREAK MASTER",
                    color = MonoColors.TextWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dotColor = when {
                        isRunning && pulse -> MonoColors.StatusGreenPulse
                        isRunning -> MonoColors.StatusGreen
                        connectedCount > 0 && pulse -> MonoColors.StatusGreenPulse
                        connectedCount > 0 -> MonoColors.StatusGreen
                        else -> MonoColors.StatusRed
                    }
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(dotColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val subLabel = statusBanner
                        ?: "$connectedCount/${snapshots.size} CONNECTED · $enabledAcctCount ACTIVE"
                    Text(
                        text = subLabel,
                        color = if (statusBanner != null) MonoColors.StatusGreenPulse else MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { vm.runAllAccounts() },
                    enabled = !isRunning && enabledAcctCount > 0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MonoColors.ButtonWhite,
                        contentColor = MonoColors.BgDark
                    ),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (isRunning) "BUSY" else "RUN ALL",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = {
                        newAccountLabel = "Account ${snapshots.size + 1}"
                        showAddDialog = true
                    },
                    enabled = !isRunning,
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "+ ADD",
                        color = MonoColors.TextWhite,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // Update banner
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
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "MULTI UPDATE AVAILABLE: v${bannerInfo.version}",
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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

        // Permission strip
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
                    MasterPermRow("Unrestricted Battery") {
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
                    MasterPermRow("Exact Alarms") {
                        runCatching { context.startActivity(PermissionHelper.exactAlarmSettingsIntent(context)) }
                    }
                }
                if (!perms.notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    MasterPermRow("Notifications") {
                        val activity = context.findMasterActivity()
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

        // Horizontal Account Switcher Rail
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.BgDark)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(key = "__master__") {
                val isMaster = selectedAccountId == null
                Box(
                    modifier = Modifier
                        .background(
                            if (isMaster) MonoColors.ActiveBg else MonoColors.PanelBg,
                            RoundedCornerShape(4.dp)
                        )
                        .border(
                            1.dp,
                            if (isMaster) MonoColors.ButtonWhite else MonoColors.Border,
                            RoundedCornerShape(4.dp)
                        )
                        .clickable { vm.selectAccountView(null) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "MASTER (${snapshots.size})",
                        color = if (isMaster) MonoColors.TextWhite else MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            items(snapshots, key = { it.slot.id }) { snap ->
                val selected = selectedAccountId == snap.slot.id
                val dotCol = when (snap.authState) {
                    AuthState.CONNECTED -> MonoColors.StatusGreen
                    AuthState.SESSION_EXPIRED -> MonoColors.StatusRed
                    AuthState.DISCONNECTED -> MonoColors.TextMuted
                }
                val countBadge = when {
                    snap.authState == AuthState.SESSION_EXPIRED -> "EXP"
                    snap.selectedFriendsCount > 0 -> "${snap.sentTodayCount}/${snap.selectedFriendsCount}"
                    else -> "--"
                }
                Row(
                    modifier = Modifier
                        .background(
                            if (selected) MonoColors.ActiveBg else MonoColors.PanelBg,
                            RoundedCornerShape(4.dp)
                        )
                        .border(
                            1.dp,
                            if (selected) MonoColors.ButtonWhite else MonoColors.Border,
                            RoundedCornerShape(4.dp)
                        )
                        .clickable { vm.selectAccountView(snap.slot.id) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.size(7.dp).background(dotCol, CircleShape))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${snap.slot.displayLabel} [$countBadge]",
                        color = if (selected) MonoColors.TextWhite else MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
            }
        }

        val focusedSnapshot = selectedAccountId?.let { id -> snapshots.firstOrNull { it.slot.id == id } }

        if (focusedSnapshot == null) {
            // MASTER VIEW (FLEET | MASTER LOG | SCHEDULE)
            val tabs = listOf("FLEET", "MASTER LOG", "SCHEDULE")
            TerminalTabStrip(tabs = tabs, activeIdx = masterTab) { idx ->
                masterTab = idx
                vm.clearSaveFeedback()
            }
            Box(modifier = Modifier.weight(1f)) {
                when (masterTab) {
                    0 -> MasterFleetTab(
                        snapshots = snapshots,
                        globalConfig = globalConfig,
                        countdown = countdown,
                        isRunning = isRunning,
                        onOpenAccount = { acctId ->
                            accountTab = 0
                            vm.selectAccountView(acctId)
                        },
                        onRunAccount = { acctId -> vm.runSingleAccount(acctId) },
                        onToggleAccountEnabled = { acctId, en -> vm.setAccountEnabled(acctId, en) },
                        onLoginAccount = { slot, clear -> launchAccountLogin(slot, clear) },
                        onLogoutAccount = { acctId -> vm.logoutAccount(acctId) },
                        onRenameAccount = { slot ->
                            renameTarget = slot
                            renameInput = slot.displayLabel
                        },
                        onDeleteAccount = { slot -> deleteTarget = slot },
                        onAddFirstAccount = {
                            newAccountLabel = "Account 1"
                            showAddDialog = true
                        }
                    )
                    1 -> MasterLogViewer(
                        logs = logs,
                        filterTag = null,
                        onClearLogs = { vm.clearLogs() }
                    )
                    2 -> GlobalScheduleTab(
                        config = globalConfig,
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
                        onSave = { en, daily, roll, boot, refreshHrs ->
                            vm.saveGlobalScheduleOnly(en, daily, roll, boot, refreshHrs)
                        }
                    )
                }
            }
        } else {
            // FOCUSED ACCOUNT VIEW (FRIENDS | MESSAGES | LOG)
            FocusedAccountHeaderBar(
                snap = focusedSnapshot,
                isRunning = isRunning,
                onRunAccount = { vm.runSingleAccount(focusedSnapshot.slot.id) },
                onLogin = { clear -> launchAccountLogin(focusedSnapshot.slot, clear) },
                onLogout = { vm.logoutAccount(focusedSnapshot.slot.id) }
            )
            val acctTabs = listOf("FRIENDS", "MESSAGES", "LOG")
            TerminalTabStrip(tabs = acctTabs, activeIdx = accountTab) { idx ->
                accountTab = idx
                vm.clearSaveFeedback()
                if (idx == 0) {
                    vm.maybeAutoRefreshAccountInbox(focusedSnapshot.slot.id)
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                val acctId = focusedSnapshot.slot.id
                val mergedAcctConfig = focusedSnapshot.config.copy(
                    schedule = focusedSnapshot.config.schedule.copy(
                        inboxAutoRefreshHours = globalConfig.schedule.inboxAutoRefreshHours
                    )
                )
                when (accountTab) {
                    0 -> FriendsTab(
                        config = mergedAcctConfig,
                        todayDate = todayDate,
                        isRunning = isRunning,
                        onRefreshInbox = { vm.refreshAccountInbox(acctId) },
                        onSelectAll = { vm.setAllAccountFriendsEnabled(acctId, true) },
                        onClearAll = { vm.setAllAccountFriendsEnabled(acctId, false) },
                        onSendGroupTest = { vm.sendAccountGroupTest(acctId) },
                        onToggleFriend = { uid, en -> vm.toggleAccountFriend(acctId, uid, en) },
                        onSendTest = { uid, name -> vm.sendAccountTest(acctId, uid, name) }
                    )
                    1 -> AccountMessagesTab(
                        accountLabel = focusedSnapshot.slot.displayWithHandle,
                        config = focusedSnapshot.config,
                        saveFeedback = saveFeedback,
                        onSave = { mode, defTxt, poolTxt ->
                            vm.saveAccountMessages(acctId, mode, defTxt, poolTxt)
                        }
                    )
                    2 -> MasterLogViewer(
                        logs = logs,
                        filterTag = focusedSnapshot.slot.displayLabel,
                        onClearLogs = { vm.clearLogs() }
                    )
                }
            }
        }
    }

    // Add Account Dialog
    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = MonoColors.PanelBg,
            title = {
                Text("ADD ISOLATED ACCOUNT", color = MonoColors.TextWhite, fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Creates a separate Chromium profile so this account stays logged in without touching your other accounts.",
                        color = MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    OutlinedTextField(
                        value = newAccountLabel,
                        onValueChange = { newAccountLabel = it },
                        label = { Text("ACCOUNT LABEL (e.g. Main, Alt)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val created = vm.addAccount(newAccountLabel)
                        showAddDialog = false
                        launchAccountLogin(created, clearCookies = false)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MonoColors.ButtonWhite, contentColor = MonoColors.BgDark)
                ) {
                    Text("CREATE & LOGIN", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("CANCEL", color = MonoColors.TextMuted, fontSize = 11.sp)
                }
            }
        )
    }

    // Rename Account Dialog
    renameTarget?.let { slot ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = MonoColors.PanelBg,
            title = {
                Text("RENAME ACCOUNT", color = MonoColors.TextWhite, fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("ACCOUNT LABEL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.renameAccount(slot.id, renameInput)
                        renameTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MonoColors.ButtonWhite, contentColor = MonoColors.BgDark)
                ) {
                    Text("SAVE", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("CANCEL", color = MonoColors.TextMuted, fontSize = 11.sp)
                }
            }
        )
    }

    // Delete Account Confirmation Dialog
    deleteTarget?.let { slot ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = MonoColors.PanelBg,
            title = {
                Text("REMOVE [${slot.displayLabel}]?", color = MonoColors.TextWhite, fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "This removes [${slot.displayWithHandle}], its saved friend selections, and wipes its isolated TikTok login cookies. Other accounts are untouched.",
                    color = MonoColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteAccount(slot.id)
                        deleteTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MonoColors.StatusRed, contentColor = MonoColors.TextWhite)
                ) {
                    Text("DELETE", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("CANCEL", color = MonoColors.TextMuted, fontSize = 11.sp)
                }
            }
        )
    }
}

@Composable
private fun TerminalTabStrip(
    tabs: List<String>,
    activeIdx: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MonoColors.BgDark)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        tabs.forEachIndexed { idx, title ->
            val selected = activeIdx == idx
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
                    .clickable { onSelect(idx) }
                    .padding(vertical = 9.dp),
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
}

@Composable
private fun FocusedAccountHeaderBar(
    snap: AccountUiSnapshot,
    isRunning: Boolean,
    onRunAccount: () -> Unit,
    onLogin: (Boolean) -> Unit,
    onLogout: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
            .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = snap.slot.displayWithHandle,
                color = MonoColors.TextWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val authText = when (snap.authState) {
                AuthState.CONNECTED -> "ISOLATED PROFILE · CONNECTED"
                AuthState.SESSION_EXPIRED -> "SESSION EXPIRED · TAP RE-LOGIN"
                AuthState.DISCONNECTED -> "NOT LOGGED IN · TAP LOGIN"
            }
            val authCol = when (snap.authState) {
                AuthState.CONNECTED -> MonoColors.StatusGreen
                AuthState.SESSION_EXPIRED -> MonoColors.StatusRed
                AuthState.DISCONNECTED -> MonoColors.TextMuted
            }
            Text(
                text = authText,
                color = authCol,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = onRunAccount,
                enabled = !isRunning && snap.selectedFriendsCount > 0,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MonoColors.ButtonWhite,
                    contentColor = MonoColors.BgDark
                ),
                shape = RoundedCornerShape(4.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("RUN", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            val authLabel = when (snap.authState) {
                AuthState.CONNECTED -> "LOGOUT"
                AuthState.DISCONNECTED -> "LOGIN"
                AuthState.SESSION_EXPIRED -> "RE-LOGIN"
            }
            OutlinedButton(
                onClick = {
                    when (snap.authState) {
                        AuthState.CONNECTED -> onLogout()
                        AuthState.DISCONNECTED -> onLogin(false)
                        AuthState.SESSION_EXPIRED -> onLogin(true)
                    }
                },
                enabled = !isRunning,
                shape = RoundedCornerShape(4.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(authLabel, color = MonoColors.TextWhite, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun MasterFleetTab(
    snapshots: List<AccountUiSnapshot>,
    globalConfig: AppConfig,
    countdown: String,
    isRunning: Boolean,
    onOpenAccount: (String) -> Unit,
    onRunAccount: (String) -> Unit,
    onToggleAccountEnabled: (String, Boolean) -> Unit,
    onLoginAccount: (AccountSlot, Boolean) -> Unit,
    onLogoutAccount: (String) -> Unit,
    onRenameAccount: (AccountSlot) -> Unit,
    onDeleteAccount: (AccountSlot) -> Unit,
    onAddFirstAccount: () -> Unit
) {
    val activeSnaps = snapshots.filter { it.slot.enabled }
    val totalSelected = activeSnaps.sumOf { it.selectedFriendsCount }
    val totalSent = activeSnaps.sumOf { it.sentTodayCount }
    val totalUncertain = activeSnaps.sumOf { it.unconfirmedTodayCount }
    val totalPending = (totalSelected - totalSent - totalUncertain).coerceAtLeast(0)

    val summaryTitle = when {
        snapshots.isEmpty() -> "NO ACCOUNTS CONFIGURED"
        totalSelected == 0 -> "NO TARGET FRIENDS SELECTED ACROSS FLEET"
        totalUncertain > 0 && totalPending > 0 ->
            "TODAY: $totalSent / $totalSelected SENT ($totalUncertain UNCONFIRMED · $totalPending PENDING)"
        totalUncertain > 0 ->
            "TODAY: $totalSent / $totalSelected SENT ($totalUncertain UNCONFIRMED)"
        else ->
            "TODAY: $totalSent / $totalSelected SENT ($totalPending PENDING)"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(12.dp)
        ) {
            Text(
                text = summaryTitle,
                color = MonoColors.TextWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Reset ${globalConfig.schedule.rolloverTime}  |  Daily ${globalConfig.schedule.time}  |  Stagger 15-32s",
                color = MonoColors.TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = countdown,
                color = MonoColors.ButtonWhite,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (snapshots.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                    .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "No TikTok accounts in Master Terminal yet.",
                    color = MonoColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onAddFirstAccount,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MonoColors.ButtonWhite,
                        contentColor = MonoColors.BgDark
                    ),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text("+ ADD FIRST ACCOUNT", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(snapshots, key = { it.slot.id }) { snap ->
                    val dotColor = when (snap.authState) {
                        AuthState.CONNECTED -> MonoColors.StatusGreen
                        AuthState.SESSION_EXPIRED -> MonoColors.StatusRed
                        AuthState.DISCONNECTED -> MonoColors.TextMuted
                    }
                    val authBadge = when (snap.authState) {
                        AuthState.CONNECTED -> "CONNECTED"
                        AuthState.SESSION_EXPIRED -> "EXPIRED"
                        AuthState.DISCONNECTED -> "NO LOGIN"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                            .border(
                                1.dp,
                                if (snap.authState == AuthState.SESSION_EXPIRED) MonoColors.StatusRed else MonoColors.Border,
                                RoundedCornerShape(4.dp)
                            )
                            .padding(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.size(9.dp).background(dotColor, CircleShape))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = snap.slot.displayWithHandle,
                                        color = MonoColors.TextWhite,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val statsText = buildString {
                                        append(authBadge)
                                        append(" · Targets ${snap.selectedFriendsCount}/${snap.totalFriendsCount}")
                                        if (snap.selectedFriendsCount > 0) {
                                            append(" · Sent ${snap.sentTodayCount}/${snap.selectedFriendsCount}")
                                            if (snap.unconfirmedTodayCount > 0) {
                                                append(" (?${snap.unconfirmedTodayCount})")
                                            }
                                        }
                                    }
                                    Text(
                                        text = statsText,
                                        color = if (snap.authState == AuthState.SESSION_EXPIRED) MonoColors.StatusRedPulse else MonoColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Switch(
                                checked = snap.slot.enabled,
                                onCheckedChange = { onToggleAccountEnabled(snap.slot.id, it) }
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = { onOpenAccount(snap.slot.id) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MonoColors.ButtonWhite,
                                    contentColor = MonoColors.BgDark
                                ),
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1.2f)
                            ) {
                                Text(
                                    text = "FRIENDS (${snap.selectedFriendsCount})",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                            OutlinedButton(
                                onClick = { onRunAccount(snap.slot.id) },
                                enabled = !isRunning && snap.selectedFriendsCount > 0,
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.weight(0.8f)
                            ) {
                                Text("RUN", color = MonoColors.TextWhite, fontSize = 10.sp, maxLines = 1)
                            }
                            val authBtn = when (snap.authState) {
                                AuthState.CONNECTED -> "LOGOUT"
                                AuthState.DISCONNECTED -> "LOGIN"
                                AuthState.SESSION_EXPIRED -> "RE-LOGIN"
                            }
                            OutlinedButton(
                                onClick = {
                                    when (snap.authState) {
                                        AuthState.CONNECTED -> onLogoutAccount(snap.slot.id)
                                        AuthState.DISCONNECTED -> onLoginAccount(snap.slot, false)
                                        AuthState.SESSION_EXPIRED -> onLoginAccount(snap.slot, true)
                                    }
                                },
                                enabled = !isRunning,
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(authBtn, color = MonoColors.TextWhite, fontSize = 10.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { onRenameAccount(snap.slot) },
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                            ) {
                                Text("EDIT", color = MonoColors.TextMuted, fontSize = 10.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { onDeleteAccount(snap.slot) },
                                enabled = !isRunning,
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                            ) {
                                Text("DEL", color = MonoColors.StatusRedPulse, fontSize = 10.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterLogViewer(
    logs: List<LogEntry>,
    filterTag: String?,
    onClearLogs: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copiedFeedback by remember { mutableStateOf(false) }
    var showAllInAccountView by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(2000L)
            copiedFeedback = false
        }
    }

    val displayedLogs = if (filterTag.isNullOrBlank() || showAllInAccountView) {
        logs
    } else {
        val prefix = "[$filterTag]"
        logs.filter { it.message.startsWith(prefix) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (filterTag != null && !showAllInAccountView) {
                    "[$filterTag] LOG (${displayedLogs.size})"
                } else {
                    "MASTER LOG (${displayedLogs.size})"
                },
                color = MonoColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (filterTag != null) {
                    OutlinedButton(
                        onClick = { showAllInAccountView = !showAllInAccountView },
                        shape = RoundedCornerShape(4.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (showAllInAccountView) "ONLY ACCT" else "ALL LOGS",
                            color = MonoColors.TextWhite,
                            fontSize = 10.sp
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        val recentText = ActivityLogStore.formatRecentForClipboard(displayedLogs)
                        if (recentText.isNotEmpty()) {
                            clipboard.setText(AnnotatedString(recentText))
                            copiedFeedback = true
                        }
                    },
                    enabled = displayedLogs.isNotEmpty(),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (copiedFeedback) "COPIED!" else "COPY",
                        color = if (copiedFeedback) MonoColors.StatusGreen else MonoColors.TextWhite,
                        fontSize = 11.sp
                    )
                }
                if (filterTag == null) {
                    OutlinedButton(
                        onClick = onClearLogs,
                        shape = RoundedCornerShape(4.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("CLEAR", color = MonoColors.TextMuted, fontSize = 11.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(8.dp),
            reverseLayout = true
        ) {
            val reversed = displayedLogs.asReversed()
            items(reversed, key = { it.id }) { entry ->
                SelectionContainer {
                    Text(
                        text = "[${entry.timestamp}] ${entry.message}",
                        color = MonoColors.TextWhite,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 3.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountMessagesTab(
    accountLabel: String,
    config: AppConfig,
    saveFeedback: String?,
    onSave: (MessageMode, String, String) -> Unit
) {
    var mode by remember(accountLabel, config.messages.mode) { mutableStateOf(config.messages.mode) }
    var defaultText by remember(accountLabel, config.messages.defaultText) { mutableStateOf(config.messages.defaultText) }
    var poolText by remember(accountLabel, config.messages.customPool) {
        mutableStateOf(config.messages.customPool.joinToString("\n"))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "MESSAGE CONFIG FOR $accountLabel",
            color = MonoColors.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MessageMode.entries.forEach { option ->
                val selected = mode == option
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            if (selected) MonoColors.ButtonWhite else MonoColors.PanelBg,
                            RoundedCornerShape(4.dp)
                        )
                        .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                        .clickable { mode = option }
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = option.name,
                        color = if (selected) MonoColors.BgDark else MonoColors.TextWhite,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        OutlinedTextField(
            value = defaultText,
            onValueChange = { defaultText = it },
            label = { Text("DEFAULT MESSAGE") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = poolText,
            onValueChange = { poolText = it },
            label = { Text("CUSTOM MESSAGE POOL (ONE PER LINE)") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth()
        )

        if (!saveFeedback.isNullOrBlank()) {
            Text(
                text = saveFeedback,
                color = if (saveFeedback.startsWith("Saved")) MonoColors.StatusGreen else MonoColors.StatusRed,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Button(
            onClick = { onSave(mode, defaultText, poolText) },
            colors = ButtonDefaults.buttonColors(
                containerColor = MonoColors.ButtonWhite,
                contentColor = MonoColors.BgDark
            ),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("SAVE ACCOUNT MESSAGES", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun GlobalScheduleTab(
    config: AppConfig,
    saveFeedback: String?,
    appVersion: String,
    updateStatusLabel: String?,
    isCheckingUpdates: Boolean,
    onCheckUpdates: () -> Unit,
    onSave: (Boolean, String, String, Boolean, Int) -> Unit
) {
    var enabled by remember(config.schedule.enabled) { mutableStateOf(config.schedule.enabled) }
    var dailyTime by remember(config.schedule.time) { mutableStateOf(config.schedule.time) }
    var rolloverTime by remember(config.schedule.rolloverTime) { mutableStateOf(config.schedule.rolloverTime) }
    var autoBoot by remember(config.schedule.autoSendOnBoot) { mutableStateOf(config.schedule.autoSendOnBoot) }
    var autoRefreshHours by remember(config.schedule.inboxAutoRefreshHours) {
        mutableStateOf(ConfigStore.normalizeAutoRefreshHours(config.schedule.inboxAutoRefreshHours))
    }

    val context = LocalContext.current
    val isXiaomi = remember { PermissionHelper.isXiaomiDevice() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ENABLE MASTER SCHEDULE",
                color = MonoColors.TextWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        Text(
            text = "Wakes once and dispatches enabled accounts one-by-one with a 15-32s anti-bot cooldown between accounts.",
            color = MonoColors.TextMuted,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )

        OutlinedTextField(
            value = dailyTime,
            onValueChange = { dailyTime = it },
            label = { Text("DAILY BACKUP TIME (24H HH:MM)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = rolloverTime,
            onValueChange = { rolloverTime = it },
            label = { Text("ROLLOVER RESET TIME (24H HH:MM)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("AUTO-SEND CATCH-UP ON REBOOT", color = MonoColors.TextWhite, fontSize = 12.sp)
            Switch(checked = autoBoot, onCheckedChange = { autoBoot = it })
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "AUTO-REFRESH INBOX ON OPEN",
                color = MonoColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ConfigStore.AUTO_REFRESH_HOUR_OPTIONS.forEach { hours ->
                    val selected = autoRefreshHours == hours
                    val label = if (hours == 0) "OFF" else "${hours}H"
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .background(
                                if (selected) MonoColors.ButtonWhite else MonoColors.PanelBg,
                                RoundedCornerShape(4.dp)
                            )
                            .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                            .clickable { autoRefreshHours = hours }
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = label,
                            color = if (selected) MonoColors.BgDark else MonoColors.TextWhite,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        if (!saveFeedback.isNullOrBlank()) {
            Text(
                text = saveFeedback,
                color = if (saveFeedback.startsWith("Saved")) MonoColors.StatusGreen else MonoColors.StatusRed,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Button(
            onClick = { onSave(enabled, dailyTime, rolloverTime, autoBoot, autoRefreshHours) },
            colors = ButtonDefaults.buttonColors(
                containerColor = MonoColors.ButtonWhite,
                contentColor = MonoColors.BgDark
            ),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("SAVE MASTER SCHEDULE", fontWeight = FontWeight.Bold)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = if (isXiaomi) "XIAOMI / HYPEROS AUTOSTART" else "UNATTENDED BACKGROUND GUARD",
                    color = MonoColors.TextWhite,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (isXiaomi) {
                        "Enable Background Autostart & disable 'Pause app activity if unused' for months-long runs."
                    } else {
                        "Disable 'Pause app activity if unused' in App Info for months-long runs."
                    },
                    color = MonoColors.TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            OutlinedButton(
                onClick = {
                    if (isXiaomi) {
                        PermissionHelper.openXiaomiAutostartOrAppSettings(context)
                    } else {
                        runCatching { context.startActivity(PermissionHelper.appDetailsSettingsIntent(context)) }
                    }
                },
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = if (isXiaomi) "AUTOSTART" else "APP INFO",
                    color = MonoColors.TextWhite,
                    fontSize = 11.sp
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MULTI EDITION v$appVersion",
                    color = MonoColors.TextWhite,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                if (!updateStatusLabel.isNullOrBlank()) {
                    Text(
                        text = updateStatusLabel,
                        color = MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            OutlinedButton(
                onClick = onCheckUpdates,
                enabled = !isCheckingUpdates,
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = if (isCheckingUpdates) "CHECKING..." else "CHECK UPDATES",
                    color = MonoColors.TextWhite,
                    fontSize = 11.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun MasterPermRow(label: String, onGrant: () -> Unit) {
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

private tailrec fun Context.findMasterActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findMasterActivity()
    else -> null
}
