package com.mobiweave.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val AMBER = Color(0xFFFBBF24)
private val hhmmssFmt = SimpleDateFormat("HH:mm:ss", Locale.CHINA)

/** V2 手机私聊（payload_type=6）。需要对方在类型 4 名称公告里报过节点号才能发。 */
@Composable
fun PrivateChatScreen(
    state: UiState,
    onSendPrivate: (String, String) -> Unit,
) {
    val v2 = state.v2.active
    // rememberSaveable：切走 Tab 再回来、或进程被回收后恢复，输入内容都还在。
    var target by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    val contacts = state.contacts

    // 联系人回来时默认选中第一个
    LaunchedEffect(contacts) {
        if (target.isEmpty() && contacts.isNotEmpty()) {
            target = contacts.first().terminalHex
        }
    }

    val targetBytes = com.mobiweave.phone.data.TerminalIdentity.hexToBytes(target.trim().lowercase())
    val targetOk = targetBytes.size == 16
    val bodyBytes = body.toByteArray(Charsets.UTF_8)
    val bodyOk = bodyBytes.isNotEmpty() && bodyBytes.size <= 92

    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card {
            Column(Modifier.padding(12.dp)) {
                Text("V2 私聊", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (!v2) "私聊只在 V2 固件（能力版本 0x02）下可用。" else
                        "对象按手机设备号（terminal_id）识别。选联系人会自动带入终端号；" +
                            "标「节点未知」的说明还没收到它的类型 4 名称公告。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text("联系人（来自类型 4 名称公告）", style = MaterialTheme.typography.bodySmall)
                if (contacts.isEmpty()) {
                    Text("还没有收到任何终端的名称公告。", style = MaterialTheme.typography.bodySmall, color = AMBER)
                } else {
                    contacts.forEach { c ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = target.equals(c.terminalHex, ignoreCase = true),
                                onClick = { target = c.terminalHex },
                                label = {
                                    Text(
                                        (c.name ?: c.terminalHex.take(8)) +
                                            (c.nodeId?.let { " · 节点 $it" } ?: " · 节点未知"),
                                    )
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = target,
                    onValueChange = { target = it.take(32) },
                    label = { Text("目标终端号（32 位十六进制）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it.take(92) },
                    label = { Text("私聊内容（≤92 字节）") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSendPrivate(target, body) },
                        enabled = v2 && targetOk && bodyOk,
                    ) { Text("发送私聊") }
                }
                if (v2 && !targetOk && target.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("终端号要是 32 位十六进制", style = MaterialTheme.typography.bodySmall, color = AMBER)
                }
                state.v2.lastSubmit?.let {
                    Spacer(Modifier.height(6.dp))
                    Text("最近提交：$it", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("私聊消息", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                if (state.privateMessages.isEmpty()) {
                    Text("还没有私聊消息。", style = MaterialTheme.typography.bodySmall)
                }
                state.privateMessages.takeLast(50).reversed().forEach { m ->
                    val who = if (m.fromMe) {
                        "我 → ${short(m.toTerminal)}"
                    } else {
                        "${short(m.fromTerminal)} → 我"
                    }
                    Text(
                        "[${hhmmssFmt.format(Date(m.receivedAt))}] $who：${m.text}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (m.fromMe) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurface,
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun short(hex: String): String = if (hex.length > 8) hex.take(8) + "…" else hex
