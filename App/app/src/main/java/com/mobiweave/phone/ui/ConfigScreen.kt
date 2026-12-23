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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiweave.phone.protocol.GroupConfig

private val GREEN = Color(0xFF4ADE80)
private val AMBER = Color(0xFFFBBF24)
private val RED = Color(0xFFF87171)

/**
 * 组网配置页：建组（生成 64 位组号）→ 认板（读回板上当前配置）→ 分配角色 → 写入 → 读回比对。
 *
 * 写入后必须读回逐字节一致才显示「配置已保存」；不一致就说没保存，不假装成功。
 */
@Composable
fun ConfigScreen(
    state: UiState,
    onNewGroup: () -> Unit,
    onRefresh: () -> Unit,
    onWrite: (Int, Int) -> Unit,
    onRenameTerminal: (String) -> Unit,
    onRenameGroup: (String) -> Unit,
    onResync: () -> Unit,
    onSetProtocolMode: (ProtocolMode) -> Unit,
) {
    val cfg = state.config
    var slot by rememberSaveable { mutableStateOf(GroupConfig.SLOT_A) }
    var role by rememberSaveable { mutableStateOf(GroupConfig.ROLE_MEMBER) }
    var terminalName by rememberSaveable { mutableStateOf("") }
    var groupName by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(state.v2.myTerminalName) {
        if (state.v2.myTerminalName.isNotEmpty()) terminalName = state.v2.myTerminalName
    }
    LaunchedEffect(state.v2.groupName) {
        if (groupName.isEmpty() && state.v2.groupName != null) groupName = state.v2.groupName
    }

    val connected = state.ble is com.mobiweave.phone.ble.BleClient.State.Connected
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card {
            Column(Modifier.padding(12.dp)) {
                Text("协议模式（V1 / V2）", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "自动：连上后读能力特征 A127…0006，0x02 走 V2，否则走 V1。也可以强制指定（测旧固件或识别异常时用）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(ProtocolMode.AUTO, ProtocolMode.V1, ProtocolMode.V2).forEach { m ->
                        FilterChip(
                            selected = state.protocolMode == m,
                            onClick = { onSetProtocolMode(m) },
                            label = { Text(m.label) },
                        )
                    }
                }
                Text(
                    "当前：${state.protocolMode.label}；读到能力版本：" +
                        (state.v2.capability?.let { "0x%02x".format(it) } ?: "未读到"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (state.v2.active) {
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text("V2 会话", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "能力版本：0x02",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "设备号：${state.v2.deviceId?.let { GroupConfig.hex(it) } ?: "读取中"}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "终端号：${state.v2.terminalId.ifEmpty { "生成中" }}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "终端绑定：${if (state.v2.bound) "已绑定" else "未绑定（可能需要板端短按确认）"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.v2.bound) GREEN else AMBER,
                    )
                    state.v2.inboxNote?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = AMBER)
                    }
                    state.v2.lastSubmit?.let {
                        Text("最近提交：$it", style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("本机终端名（类型 4 公告）", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = terminalName,
                            onValueChange = { terminalName = it.take(48) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(onClick = { onRenameTerminal(terminalName) }) { Text("改名") }
                    }
                    Text(
                        "改名后版本号 +1 并发布给全组；连接后会自动重发当前名称。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("组名（类型 5 公告，只有队长能发）", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = groupName,
                            onValueChange = { groupName = it.take(48) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { onRenameGroup(groupName) },
                            enabled = state.v2.role == GroupConfig.ROLE_LEADER,
                        ) { Text("发布") }
                    }
                    if (state.v2.role != GroupConfig.ROLE_LEADER) {
                        Text(
                            "当前板不是队长，只能接收组名。",
                            style = MaterialTheme.typography.bodySmall,
                            color = AMBER,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onResync) { Text("重新同步（配对/绑定/公告/收件箱）") }
                }
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("① 建组", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "生成一个 64 位组号。组号只在本机与节点之间使用，不进无线帧（V1 帧没有这个字段）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onNewGroup) { Text("建组（生成组号）") }
                }
                cfg.groupId?.let { g ->
                    Spacer(Modifier.height(8.dp))
                    Text("当前组号", style = MaterialTheme.typography.bodySmall)
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            GroupConfig.hex(g),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = AMBER,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(GroupConfig.hex(g))) },
                        ) { Text("复制") }
                    }
                }
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("② 认板与读回", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    cfg.boardText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRefresh, enabled = connected) {
                    Text(if (connected) "重新读回板上配置" else "先连一块板子")
                }
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("③ 分配角色", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("这块板担任", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(GroupConfig.SLOT_A, GroupConfig.SLOT_C, GroupConfig.SLOT_B).forEach { s ->
                        val allowed = if (role == GroupConfig.ROLE_LEADER) {
                            s == GroupConfig.SLOT_A
                        } else {
                            s != GroupConfig.SLOT_A
                        }
                        FilterChip(
                            selected = slot == s,
                            onClick = { slot = s },
                            enabled = allowed,
                            label = { Text(GroupConfig.slotLetter(s)) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("组内身份", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(GroupConfig.ROLE_LEADER, GroupConfig.ROLE_MEMBER).forEach { r ->
                        FilterChip(
                            selected = role == r,
                            onClick = {
                                role = r
                                // V2 首版：节点号 1 固定给队长
                                if (r == GroupConfig.ROLE_LEADER) slot = GroupConfig.SLOT_A
                                else if (slot == GroupConfig.SLOT_A) slot = GroupConfig.SLOT_C
                            },
                            label = { Text(GroupConfig.roleName(r)) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "「仅队长发布集合点」就是靠这个身份判断；协议里没有角色字段，所以这条规则要由 App 和节点各自把关。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card {
            Column(Modifier.padding(12.dp)) {
                Text("④ 写入并读回", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "写入 12 字节（组号 8 + 槽位 1 + 身份 1 + 版本 1 + 保留 1），随即读回逐字节比对。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { onWrite(slot, role) },
                    enabled = connected && cfg.groupId != null && !cfg.busy,
                ) {
                    Text(if (cfg.busy) "写入中…" else "写入并读回")
                }

                cfg.message?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        msg,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            cfg.saved -> GREEN
                            msg.startsWith("配置已保存") -> GREEN
                            cfg.busy -> AMBER
                            else -> RED
                        },
                    )
                }
                if (cfg.saved) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "读回与写入逐字节一致，可以换下一块板继续配置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
