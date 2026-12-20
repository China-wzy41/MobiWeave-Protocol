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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiweave.phone.ble.BleClient

private val GREEN = Color(0xFF4ADE80)
private val AMBER = Color(0xFFFBBF24)
private val RED = Color(0xFFF87171)

/**
 * 发送页：位置（payload_type=2）与短文字（payload_type=1）都走提交帧。
 *
 * 另留一个「纯文本」入口，用于兼容 nRF Connect 那种不带帧头直接打字的老用法；
 * 它需要先写目的节点特征，所以在 BleClient 里单独做了排队。
 */
@Composable
fun SendScreen(
    state: UiState,
    onSendSubmit: (Int, String) -> Unit,
    onSendPlaintext: (Int, String) -> Unit,
    onSendPosition: (Int, Double, Double) -> Unit,
    onSendRally: (Int, Double, Double) -> Unit,
    onSendCurrent: (Int) -> Unit,
    onLocateCurrent: () -> Unit,
    onStartSharing: (Int) -> Unit,
    onStopSharing: () -> Unit,
) {
    var destText by remember { mutableStateOf("3") }
    var body by remember { mutableStateOf("A1 你好") }
    var latText by remember { mutableStateOf("31.2304") }
    var lonText by remember { mutableStateOf("121.4737") }

    // 连上哪块板，默认就发给对面那块：A→3、B→1。
    // 之前固定写 3，连在 B 上时等于「发给 B 自己」，节点会按 NoRoute 拒掉。
    val connectedName = (state.ble as? BleClient.State.Connected)?.name
    val v2 = state.v2.active
    LaunchedEffect(connectedName, v2) {
        if (v2) {
            destText = "65535"
        } else {
            when {
                connectedName?.endsWith("MobiWeave-A") == true -> destText = "3"
                connectedName?.endsWith("MobiWeave-B") == true -> destText = "1"
            }
        }
    }

    val dest = destText.trim().toIntOrNull()
    val destOkUi = if (v2) {
        dest != null && (dest in 1..254 || dest == 0xFFFF)
    } else {
        dest != null && dest > 0 && dest < 0xFFFF
    }
    val lat = latText.trim().toDoubleOrNull()
    val lon = lonText.trim().toDoubleOrNull()

    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card {
            Column(Modifier.padding(12.dp)) {
                Text("两条写入路径（固件侧行为不同）", fontWeight = FontWeight.Bold)

                Spacer(Modifier.height(6.dp))
                Text(
                    "① 提交帧：以 A5 5A 开头的完整 V1 DATA 帧。节点走 parseSubmitFrame()，" +
                        "目的节点、载荷类型都取自帧里。串口会打 frame=1。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "② 纯文本：不带帧头的 UTF-8 文本，固定当类型 1。目的节点要先写目的特征" +
                        "（a1270001-…，两字节小端），串口会打 frame=0。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "判据：节点串口的 BLE_WRITE_RESULT 里 frame=1 走①、frame=0 走②；" +
                        "如果 App 显示已写入但节点没有任何 BLE_WRITE_RESULT，那说明字节没到板子。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9CA3AF),
                )
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("发一条测试消息", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = destText,
                        onValueChange = { destText = it.filter { c -> c.isDigit() }.take(5) },
                        label = { Text("目的节点") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it.take(132) },
                        label = { Text("内容（≤132 字节）") },
                        singleLine = true,
                        modifier = Modifier.weight(2f),
                    )
                }
                if (connectedName != null) {
                    Text(
                        "当前连的是 $connectedName，默认发给 $destText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { dest?.let { onSendSubmit(it, body) } },
                        enabled = destOkUi && body.isNotEmpty(),
                    ) { Text("发提交帧（A5 5A）") }

                    OutlinedButton(
                        onClick = { dest?.let { onSendPlaintext(it, body) } },
                        enabled = destOkUi && body.isNotEmpty(),
                    ) { Text("发纯文本") }
                }

                val bad = !destOkUi
                if (bad) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (v2) "V2：填 1–254 指定节点，65535 = 全组（默认）" else "目的节点要填 1–65534（0 和 65535 是保留值）",
                        style = MaterialTheme.typography.bodySmall,
                        color = RED,
                    )
                }
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text(if (v2) "发送位置（V2，带采样时间）" else "发送位置（V1）", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = latText,
                        onValueChange = { latText = it.take(12) },
                        label = { Text("纬度") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = lonText,
                        onValueChange = { lonText = it.take(12) },
                        label = { Text("经度") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                val coordsOk = lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0
                val destOk = destOkUi

                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onLocateCurrent,
                    enabled = !state.locating && !state.sharing,
                ) { Text(if (state.locating) "正在定位…" else "仅获取本机位置（不发送）") }
                Text(state.locationStatus, style = MaterialTheme.typography.bodySmall)
                state.phoneLocation?.let { fix ->
                    val sampled = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA)
                        .format(java.util.Date(fix.sampledAtMs))
                    val ageSeconds = ((android.os.SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos)
                        .coerceAtLeast(0) / 1_000_000_000L)
                    Text("上次成功定位：%.6f, %.6f".format(fix.latitude, fix.longitude))
                    Text("系统采样 $sampled · 已过 ${ageSeconds}s · ${fix.provider}" +
                        (fix.accuracyMeters?.let { " · 精度约 ${it.toInt()}m" } ?: " · 精度未知"),
                        style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                // 三个按钮挤一行会把「发送集合点」挤出屏幕，点了像没反应；分两行放
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { dest?.let { onSendCurrent(it) } },
                        enabled = destOk && !state.locating && !state.sharing,
                    ) { Text("取当前位置并发送") }

                    Button(
                        onClick = { dest?.let { d -> lat?.let { la -> lon?.let { lo -> onSendPosition(d, la, lo) } } } },
                        enabled = destOk && coordsOk,
                    ) { Text("发送此坐标") }
                }

                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { dest?.let { d -> lat?.let { la -> lon?.let { lo -> onSendRally(d, la, lo) } } } },
                        enabled = destOk && coordsOk,
                    ) { Text("发送集合点") }
                }

                Text(
                    if (v2) {
                        "V2：集合点只有队长（节点 1）能发，发往全组（65535），并带发布时间。"
                    } else {
                        "固件暂未支持 payload_type=3，现在发会被节点拒绝（界面会显示原因）；等固件更新后可用。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.sharing) {
                        Button(onClick = onStopSharing) { Text("停止共享") }
                    } else {
                        OutlinedButton(
                            onClick = { dest?.let { onStartSharing(it) } },
                            enabled = destOkUi && !state.locating && state.ble is BleClient.State.Connected,
                        ) { Text("持续共享位置（前台，每 5 秒）") }
                    }
                }

                if (state.lastLocation != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "上次尝试发送坐标：${state.lastLocation}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "定位最多等待 20 秒；慢定位时发送间隔会延长。共享仅在前台运行，切到后台或断开节点即停止。手填坐标仍可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        state.lastSend?.let { send ->
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text("上一次发送", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${send.label} · ${if (send.ok) "已提交" else "失败"}",
                        color = if (send.ok) GREEN else RED,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        send.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("实际写进 RX 的字节：", style = MaterialTheme.typography.bodySmall)
                    Text(
                        send.hex,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = AMBER,
                    )
                }
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("关于发送", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "位置走正文那条「提交帧」路径：8 字节经纬度，payload_type=2。" +
                        "文本也是提交帧，payload_type=1。\n" +
                        "「纯文本」按钮保留，是为了兼容 nRF Connect 那种直接打字的老用法。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
