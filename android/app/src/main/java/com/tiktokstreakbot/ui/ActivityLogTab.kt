package com.tiktokstreakbot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.LogEntry
import kotlinx.coroutines.delay

@Composable
fun ActivityLogTab(
    config: AppConfig,
    todayDate: String,
    countdown: String,
    logs: List<LogEntry>,
    onClearLogs: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copiedFeedback by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(2000L)
            copiedFeedback = false
        }
    }

    val enabled = config.friends.values.filter { it.enabled }
    val sent = enabled.count { (it.lastSent ?: "").startsWith(todayDate) }
    val unconfirmed = enabled.count {
        !(it.lastSent ?: "").startsWith(todayDate) && it.lastUncertainDate == todayDate
    }
    val pending = (enabled.size - sent - unconfirmed).coerceAtLeast(0)

    val summaryText = when {
        enabled.isEmpty() -> "NO FRIENDS SELECTED"
        unconfirmed > 0 && pending > 0 ->
            "TODAY: $sent / ${enabled.size} SENT ($unconfirmed UNCONFIRMED · $pending PENDING)"
        unconfirmed > 0 ->
            "TODAY: $sent / ${enabled.size} SENT ($unconfirmed UNCONFIRMED)"
        else ->
            "TODAY: $sent / ${enabled.size} SENT ($pending PENDING)"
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
                text = summaryText,
                color = MonoColors.TextWhite,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Reset ${config.schedule.rolloverTime}  |  Daily ${config.schedule.time}",
                color = MonoColors.TextMuted,
                fontSize = 12.sp,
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "LIVE LOG (${logs.size})",
                color = MonoColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = {
                        val recentText = ActivityLogStore.formatRecentForClipboard(logs)
                        if (recentText.isNotEmpty()) {
                            clipboard.setText(AnnotatedString(recentText))
                            copiedFeedback = true
                        }
                    },
                    enabled = logs.isNotEmpty(),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (copiedFeedback) "COPIED!" else "COPY",
                        color = if (copiedFeedback) MonoColors.StatusGreen else MonoColors.TextWhite,
                        fontSize = 11.sp
                    )
                }
                OutlinedButton(
                    onClick = onClearLogs,
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("CLEAR", color = MonoColors.TextMuted, fontSize = 11.sp)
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
            val reversed = logs.asReversed()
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
