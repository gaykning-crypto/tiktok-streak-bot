package com.tiktokstreakbot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.LogEntry

@Composable
fun ActivityLogTab(
    config: AppConfig,
    todayDate: String,
    countdown: String,
    logs: List<LogEntry>,
    onClearLogs: () -> Unit
) {
    val enabled = config.friends.values.filter { it.enabled }
    val sent = enabled.count { (it.lastSent ?: "").startsWith(todayDate) }
    val pending = enabled.size - sent

    val summaryText = if (enabled.isEmpty()) {
        "NO FRIENDS SELECTED"
    } else {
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
            OutlinedButton(
                onClick = onClearLogs,
                shape = RoundedCornerShape(4.dp)
            ) {
                Text("CLEAR", color = MonoColors.TextMuted, fontSize = 11.sp)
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
            items(reversed) { entry ->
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
