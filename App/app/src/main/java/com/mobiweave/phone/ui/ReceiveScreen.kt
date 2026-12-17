package com.mobiweave.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiweave.phone.ble.BleClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GREEN = Color(0xFF4ADE80)
private val AMBER = Color(0xFFFBBF24)
private val GREY = Color(0xFF9CA3AF)
private val RED = Color(0xFFF87171)

private val hhmmss = SimpleDateFormat("HH:mm:ss", Locale.CHINA)

/**
 * 接收界面。文案三条硬规则：
 * 1. 采样时间是**推算**的（协议没有绝对时钟，只有 age_ms）；
 * 2. 超过 lifetime_ms 的是**历史位置**，不能当当前有效；
 * 3. 收到 ACK 只叫「节点收到了」，不叫送达。
 */
@Composable
fun ReceiveScreen(
    state: UiState,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onInjectDemo: () -> Unit,
    onExport: () -> Unit,
    onExportJsonl: () -> Unit,
    onClearProblems: () -> Unit,
    onShowAllDevices: (Boolean) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ConnectionCard(state, onScan, onStopScan, onConnect, onDisconnect, onInjectDemo, onExport, onExportJsonl, onShowAllDevices)
        }

        if (state.peersFound.isNotEmpty() &&
            (state.ble is BleClient.State.Scanning || state.ble is BleClient.State.Idle)
        ) {
            item {
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text("发现的设备（点一下连接）", fontWeight = FontWeight.Bold)
                        state.peersFound.forEach { peer ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(peer.name ?: "(无名)", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${peer.address}   ${peer.rssi} dBm",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                OutlinedButton(onClick = { onConnect(peer.address) }) { Text("连接") }
                            }
                        }
                    }
                }
            }
        }

        item { MapCanvas(state.positions, state.rallyPoints, state.now) }

        item {
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text("位置", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    if (state.positions.isEmpty()) {
                        Text(
                            "还没有收到位置（payload_type = 2，8 字节）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.positions.forEach { pos ->
                        val st = pos.state(state.now)
                        val color = when (st) {
                            PositionState.FRESH -> GREEN
                            PositionState.STALE -> AMBER
                            PositionState.EXPIRED -> GREY
                        }
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("节点 ${pos.sourceId}", fontWeight = FontWeight.SemiBold, color = color)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when (st) {
                                        PositionState.FRESH -> "有效"
                                        PositionState.STALE -> "未更新 ${(state.now - pos.receivedAt) / 1000}s"
                                        PositionState.EXPIRED -> "历史位置"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = color,
                                )
                            }
                            Text(
                                "%.6f, %.6f".format(pos.lat, pos.lon),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                buildString {
                                    val sample = pos.sampleAt
                                    append("采样 ")
                                    append(
                                        when {
                                            pos.sampledAtMs != null -> hhmmss.format(Date(pos.sampledAtMs))
                                            sample != null -> hhmmss.format(Date(sample)) + "（推算）"
                                            else -> "未知"
                                        },
                                    )
                                    append("   ")
                                    append(
                                        if (pos.lifetimeMs > 0) {
                                            "有效期 ${pos.lifetimeMs / 1000}s，已过 ${pos.ageSinceSampleMs(state.now) / 1000}s"
                                        } else {
                                            "未声明有效期"
                                        },
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "跳数 ${pos.hopCount}/${pos.hopLimit}   经由节点 ${pos.viaSender}   ${pos.samples} 次更新",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }

        if (state.texts.isNotEmpty()) {
            item {
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text("短文字", fontWeight = FontWeight.Bold)
                        state.texts.takeLast(10).reversed().forEach {
                            Text(
                                "[${hhmmss.format(Date(it.receivedAt))}] 节点 ${it.sourceId}：${it.text}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }

        if (state.acks.isNotEmpty()) {
            item {
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text("本跳确认", fontWeight = FontWeight.Bold)
                        Text(
                            "只代表节点收到了这一帧，不是对方收到",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state.acks.takeLast(8).reversed().forEach {
                            Text(
                                "${hhmmss.format(Date(it.receivedAt))}  ${it.messageId}  ${it.status.text}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }

        if (state.problems.isNotEmpty()) {
            item {
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "问题（${state.problems.size}）",
                                fontWeight = FontWeight.Bold,
                                color = AMBER,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = onClearProblems) { Text("清空") }
                        }
                        state.problems.takeLast(8).forEach {
                            Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }

        item {
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text("原始日志（最近 40 条）", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    state.log.takeLast(40).forEach { line ->
                        val color = when (line.level) {
                            LogLine.Level.INFO -> MaterialTheme.colorScheme.onSurface
                            LogLine.Level.WARN -> AMBER
                            LogLine.Level.ERROR -> RED
                        }
                        Text(
                            line.text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = color,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    state: UiState,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onInjectDemo: () -> Unit,
    onExport: () -> Unit,
    onExportJsonl: () -> Unit,
    onShowAllDevices: (Boolean) -> Unit,
) {
    Card {
        Column(Modifier.padding(12.dp)) {
            val (label, color) = when (val s = state.ble) {
                is BleClient.State.Idle -> "未连接" to MaterialTheme.colorScheme.onSurfaceVariant
                is BleClient.State.Scanning -> "正在扫描…" to Color(0xFF60A5FA)
                is BleClient.State.Connecting -> "连接中 ${s.address}" to AMBER
                is BleClient.State.Connected ->
                    (if (s.name != null) "已连接 ${s.name} · MTU ${s.mtu}" else "已连接 ${s.address} · MTU ${s.mtu}") to GREEN
                is BleClient.State.Failed -> "失败：${s.reason}" to RED
            }
            Text(label, color = color, fontWeight = FontWeight.Bold)

            Spacer(Modifier.height(8.dp))
            // 一行放四个按钮会在窄屏上把最后一个挤出屏幕，所以分两行
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.ble is BleClient.State.Connected || state.ble is BleClient.State.Connecting) {
                    OutlinedButton(onClick = onDisconnect) { Text("断开") }
                } else if (state.ble is BleClient.State.Scanning) {
                    OutlinedButton(onClick = onStopScan) { Text("停止扫描") }
                } else {
                    Button(onClick = onScan) { Text("扫描设备") }
                }
                OutlinedButton(onClick = onInjectDemo) { Text("注入测试帧") }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onExport) { Text("导出 CSV") }
                OutlinedButton(onClick = onExportJsonl) { Text("导出 JSONL") }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "显示附近所有 BLE 设备",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(
                    checked = state.showAllDevices,
                    onCheckedChange = onShowAllDevices,
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "有效帧 ${state.framesOk} · 坏帧 ${state.framesBad} · 丢字节 ${state.droppedBytes}" +
                    if (state.pendingBytes > 0) " · 半帧待续 ${state.pendingBytes}B" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
/** 集合点（payload_type=3）。协议目前只支持「发布一个坐标」，没有更新/撤销。 */
@Composable
private fun RallyCard(state: UiState) {
    Card {
        Column(Modifier.padding(12.dp)) {
            Text("集合点", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            state.rallyPoints.forEach { r ->
                val age = (state.now - r.receivedAt + r.ageMs).coerceAtLeast(0)
                val expired = age >= r.lifetimeMs
                Text(
                    "节点 ${r.sourceId}：%.6f, %.6f（经节点 ${r.viaSender}）%s".format(
                        r.lat, r.lon, if (expired) " · 历史集合点" else "",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (expired) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}