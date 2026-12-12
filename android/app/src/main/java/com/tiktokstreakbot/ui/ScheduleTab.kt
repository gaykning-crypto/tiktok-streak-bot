package com.tiktokstreakbot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.MessageMode

@Composable
fun ScheduleTab(
    config: AppConfig,
    saveFeedback: String?,
    appVersion: String,
    updateStatusLabel: String?,
    isCheckingUpdates: Boolean,
    onCheckUpdates: () -> Unit,
    onSave: (Boolean, String, String, Boolean, Int, MessageMode, String, String) -> Unit
) {
    var enabled by remember(config.schedule.enabled) { mutableStateOf(config.schedule.enabled) }
    var dailyTime by remember(config.schedule.time) { mutableStateOf(config.schedule.time) }
    var rolloverTime by remember(config.schedule.rolloverTime) { mutableStateOf(config.schedule.rolloverTime) }
    var autoBoot by remember(config.schedule.autoSendOnBoot) { mutableStateOf(config.schedule.autoSendOnBoot) }
    var autoRefreshHours by remember(config.schedule.inboxAutoRefreshHours) {
        mutableStateOf(ConfigStore.normalizeAutoRefreshHours(config.schedule.inboxAutoRefreshHours))
    }
    var mode by remember(config.messages.mode) { mutableStateOf(config.messages.mode) }
    var defaultText by remember(config.messages.defaultText) { mutableStateOf(config.messages.defaultText) }
    var poolText by remember(config.messages.customPool) {
        mutableStateOf(config.messages.customPool.joinToString("\n"))
    }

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
                text = "ENABLE AUTOMATIC SCHEDULE",
                color = MonoColors.TextWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        OutlinedTextField(
            value = dailyTime,
            onValueChange = { dailyTime = it },
            label = { Text("DAILY RUN TIME (24H HH:MM)") },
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
                text = "AUTO-REFRESH FRIENDS ON OPEN",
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
            Text(
                text = "Quietly refreshes inbox when opened after cooldown (0 background battery).",
                color = MonoColors.TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Text(
            text = "MESSAGE MODE",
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
            onClick = { onSave(enabled, dailyTime, rolloverTime, autoBoot, autoRefreshHours, mode, defaultText, poolText) },
            colors = ButtonDefaults.buttonColors(
                containerColor = MonoColors.ButtonWhite,
                contentColor = MonoColors.BgDark
            ),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("SAVE SETTINGS", fontWeight = FontWeight.Bold)
        }

        val context = LocalContext.current
        val isXiaomi = remember { PermissionHelper.isXiaomiDevice() }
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
                    text = "VERSION v$appVersion",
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
