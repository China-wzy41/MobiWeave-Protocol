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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Divider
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

/**
 * 接收界面：连接 → 显示坐标 → 显示原始日志。
 *
 * 文案上刻意区分：收到 BLE 数据只叫「节点收到了」，不叫「送达」。
 */
@Composable
fun ReceiveScreen(
    state: UiState,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onInjectDemo: () -> Unit,
    onClearProblems: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { ConnectionCard(state, onScan, onStopScan, onConnect, onDisconnect, onInjectDemo) }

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

        item { MapCanvas(state.positions, state.marks, state.now) }

        item {
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text("节点位置", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    if (state.positions.isEmpty()) {
                        Text(
                            "还没有收到坐标",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.positions.forEach { pos ->
                        val fresh = pos.freshness(state.now)
                        val color = when (fresh) {
                            Freshness.FRESH -> Color(0xFF4ADE80)
                            Freshness.STALE -> Color(0xFFFBBF24)
                            Freshness.EXPIRED -> Color(0xFF9CA3AF)
                        }
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("节点 ${pos.src}", fontWeight = FontWeight.SemiBold, color = color)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when (fresh) {
                                        Freshness.FRESH -> "刚刚"
                                        Freshness.STALE -> "${pos.ageMs(state.now) / 1000} 秒前"
                                        Freshness.EXPIRED -> "已过期 ${pos.ageMs(state.now) / 1000} 秒"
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
                                    append(pos.acc?.let { "精度 ±${it}m" } ?: "精度未知")
                                    append("   来源 ")
                                    append(pos.fix ?: "未标注")
                                    append("   ${pos.samples} 次")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Divider()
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
                            Text("节点 ${it.src}：${it.text}", style = MaterialTheme.typography.bodyMedium)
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
                                "问题行（${state.problems.size}）",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFBBF24),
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
                            LogLine.Level.WARN -> Color(0xFFFBBF24)
                            LogLine.Level.ERROR -> Color(0xFFF87171)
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
) {
    Card {
        Column(Modifier.padding(12.dp)) {
            val (label, color) = when (val s = state.ble) {
                is BleClient.State.Idle -> "未连接" to MaterialTheme.colorScheme.onSurfaceVariant
                is BleClient.State.Scanning -> "正在扫描…" to Color(0xFF60A5FA)
                is BleClient.State.Connecting -> "连接中 ${s.address}" to Color(0xFFFBBF24)
                is BleClient.State.Connected -> "已连接 ${s.address} · MTU ${s.mtu}" to Color(0xFF4ADE80)
                is BleClient.State.Failed -> "失败：${s.reason}" to Color(0xFFF87171)
            }
            Text(label, color = color, fontWeight = FontWeight.Bold)

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.ble is BleClient.State.Connected || state.ble is BleClient.State.Connecting) {
                    OutlinedButton(onClick = onDisconnect) { Text("断开") }
                } else if (state.ble is BleClient.State.Scanning) {
                    OutlinedButton(onClick = onStopScan) { Text("停止扫描") }
                } else {
                    Button(onClick = onScan) { Text("扫描设备") }
                }
                OutlinedButton(onClick = onInjectDemo) { Text("注入测试坐标") }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "收到帧 ${state.receivedFrames} · 坏行 ${state.badLines}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
