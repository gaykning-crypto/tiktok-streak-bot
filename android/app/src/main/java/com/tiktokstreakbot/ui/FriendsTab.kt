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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.FriendTarget

@Composable
fun FriendsTab(
    config: AppConfig,
    todayDate: String,
    isRunning: Boolean,
    onRefreshInbox: () -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onSendGroupTest: () -> Unit,
    onToggleFriend: (String, Boolean) -> Unit,
    onSendTest: (String, String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val allFriends = config.friends.values.sortedWith(
        compareByDescending<FriendTarget> { it.enabled }
            .thenBy { it.name.lowercase() }
    )
    val cleanQuery = searchQuery.trim().lowercase()
    val handleQuery = cleanQuery.removePrefix("@")
    val friendList = if (cleanQuery.isEmpty()) {
        allFriends
    } else {
        allFriends.filter {
            it.name.lowercase().contains(cleanQuery) ||
                (it.lastMessagePreview ?: "").lowercase().contains(cleanQuery) ||
                (handleQuery.isNotEmpty() && (it.handle ?: "").lowercase().contains(handleQuery))
        }
    }
    val selectedCount = allFriends.count { it.enabled }
    val refreshHours = ConfigStore.normalizeAutoRefreshHours(config.schedule.inboxAutoRefreshHours)
    val autoLabel = if (refreshHours == 0) "Auto off" else "Auto ${refreshHours}h"
    val syncLabel = "${ConfigStore.formatLastSyncLabel(config.schedule.lastInboxSync)} · $autoLabel"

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
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "TARGETS ($selectedCount / ${allFriends.size})",
                    color = MonoColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
                Text(
                    text = syncLabel,
                    color = MonoColors.TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onRefreshInbox,
                enabled = !isRunning,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MonoColors.ButtonWhite,
                    contentColor = MonoColors.BgDark
                ),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = if (isRunning) "SYNCING..." else "REFRESH INBOX",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        if (allFriends.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onSendGroupTest,
                    enabled = !isRunning && selectedCount > 0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MonoColors.ButtonWhite,
                        contentColor = MonoColors.BgDark
                    ),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isRunning) "SENDING..." else "TEST SELECTED ($selectedCount)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = onSelectAll,
                    enabled = !isRunning,
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text("ALL", color = MonoColors.TextWhite, fontSize = 11.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onClearAll,
                    enabled = !isRunning && selectedCount > 0,
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text("NONE", color = MonoColors.TextMuted, fontSize = 11.sp, maxLines = 1)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = "Search friends...",
                        color = MonoColors.TextMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        TextButton(onClick = { searchQuery = "" }) {
                            Text("X", color = MonoColors.TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (allFriends.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                    .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                    .padding(16.dp)
            ) {
                Text(
                    text = "No friends synced yet. Tap LOGIN to sign in (auto-syncs inbox) or tap REFRESH INBOX.",
                    color = MonoColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else if (friendList.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                    .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                    .padding(16.dp)
            ) {
                Text(
                    text = "No friends match \"$searchQuery\".",
                    color = MonoColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(friendList, key = { it.id }) { friend ->
                    val hasTodayStatus = friend.lastStatusDate == todayDate && !friend.lastStatus.isNullOrBlank()
                    val sentToday = (friend.lastSent ?: "").startsWith(todayDate)
                    val uncertainToday = !sentToday && friend.lastUncertainDate == todayDate
                    val (subtitleText, subtitleColor) = when {
                        sentToday -> {
                            if (hasTodayStatus && friend.lastStatusOk == true) {
                                friend.lastStatus!! to MonoColors.StatusGreen
                            } else {
                                val hhmm = friend.lastSent?.substringAfter("T", "")?.take(5).orEmpty()
                                val suffix = if (hhmm.isNotEmpty()) " · $hhmm" else ""
                                "✓ Sent today$suffix" to MonoColors.StatusGreen
                            }
                        }
                        uncertainToday -> {
                            val label = if (hasTodayStatus && friend.lastStatus!!.startsWith("?")) {
                                friend.lastStatus
                            } else {
                                "? Unconfirmed today (retry skipped)"
                            }
                            label to MonoColors.StatusAmber
                        }
                        hasTodayStatus -> friend.lastStatus!! to when (friend.lastStatusOk) {
                            true -> MonoColors.StatusGreen
                            false -> MonoColors.StatusRed
                            null -> MonoColors.StatusAmber
                        }
                        !friend.lastMessagePreview.isNullOrBlank() -> {
                            "Latest: ${friend.lastMessagePreview}" to MonoColors.TextMuted
                        }
                        else -> "Ready · not sent today" to MonoColors.TextMuted
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                            .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = friend.enabled,
                            onCheckedChange = { onToggleFriend(friend.id, it) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = MonoColors.ButtonWhite,
                                uncheckedColor = MonoColors.TextMuted,
                                checkmarkColor = MonoColors.BgDark
                            )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = friend.name,
                                color = MonoColors.TextWhite,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitleText,
                                color = subtitleColor,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        OutlinedButton(
                            onClick = { onSendTest(friend.id, friend.name) },
                            enabled = !isRunning,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text("TEST", color = MonoColors.TextWhite, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
