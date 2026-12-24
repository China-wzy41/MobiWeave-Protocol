package com.mobiweave.phone.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mobiweave.phone.ble.BleClient
import com.mobiweave.phone.protocol.GroupConfig

@Composable
private fun Section(title: String, summary: String, open: Boolean, toggle: () -> Unit, body: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "收起" else "展开", onClick = toggle)
                .padding(16.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (summary.isNotEmpty()) Hint(summary)
            }
            Text(if (open) "收起  −" else "展开  ＋", color = MaterialTheme.colorScheme.primary)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) { body() }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Rename(label: String, current: String, action: String, submit: (String) -> Unit) {
    var name by rememberSaveable(current) { mutableStateOf(current) }
    val bytes = name.trim().toByteArray().size
    OutlinedTextField(name, { name = it }, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), isError = bytes > 48,
        supportingText = { Text("$bytes / 48 字节") })
    OutlinedButton({ submit(name.trim()) }, enabled = bytes in 1..48 && name.trim() != current) { Text(action) }
}

@Composable
fun ConfigScreen(
    state: UiState,
    onRefresh: () -> Unit,
    onWrite: (GroupConfig) -> Unit,
    onRenameTerminal: (String) -> Unit,
    onRenameGroup: (String) -> Unit,
    onResync: () -> Unit,
    onSetProtocolMode: (ProtocolMode) -> Unit,
) {
    val link = state.ble as? BleClient.State.Connected
    // Tab 离开期间也可能换板。用板地址和读回值隔离可恢复的输入。
    key(link?.address, state.config.boardConfig, state.config.readable) {
        ConfigPanel(state, link, onRefresh, onWrite, onRenameTerminal, onRenameGroup, onResync, onSetProtocolMode)
    }
}

@Composable
private fun ConfigPanel(
    state: UiState,
    link: BleClient.State.Connected?,
    onRefresh: () -> Unit,
    onWrite: (GroupConfig) -> Unit,
    onRenameTerminal: (String) -> Unit,
    onRenameGroup: (String) -> Unit,
    onResync: () -> Unit,
    onSetProtocolMode: (ProtocolMode) -> Unit,
) {
    val cfg = state.config
    val v2 = state.v2
    val board = cfg.boardConfig
    val clipboard = LocalClipboardManager.current
    val editable = link != null && cfg.readable && !cfg.busy
    var role by rememberSaveable() { mutableStateOf(board?.role ?: GroupConfig.ROLE_MEMBER) }
    var slot by rememberSaveable() { mutableStateOf(board?.slot ?: GroupConfig.SLOT_C) }
    var leaderId by rememberSaveable() { mutableStateOf(board?.groupHex().orEmpty()) }
    var memberId by rememberSaveable() { mutableStateOf(board?.groupHex().orEmpty()) }
    val leader = NodeSetup.canCreate(role)
    val id = if (leader) leaderId else memberId
    val draft = NodeSetup.parseId(id)?.let { GroupConfig(it, slot, role) }?.takeIf(NodeSetup::valid)
    var section by rememberSaveable() { mutableStateOf(if (board == null) 1 else 0) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    fun toggle(index: Int) { if (!cfg.busy) section = if (section == index) 0 else index }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(link?.let { it.name ?: it.address } ?: "尚未连接节点", style = MaterialTheme.typography.titleLarge)
        if (link == null) {
            Hint("请先在接收页连接蓝牙节点。连接后会自动读取组号和身份。")
        } else {
            Hint(if (board == null) cfg.boardText else
                "板上配置 · ${GroupConfig.roleName(board.role)} · ${GroupConfig.slotName(board.slot)}")
            board?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(it.groupHex(), Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                    TextButton({ clipboard.setText(AnnotatedString(it.groupHex())) }) { Text("复制组号") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onRefresh, enabled = !cfg.busy) { Text("重新读取") }
                if (v2.active) OutlinedButton(onResync, enabled = !cfg.busy) { Text("重新同步") }
            }
            if (v2.active && !v2.bound) Hint("尚未绑定。核对配对数字后，30 秒内短按 BOOT，再重新同步。")
            if (cfg.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            cfg.message?.let {
                Text(it, color = if (cfg.saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            if (cfg.readable) {
                Section("1   节点身份", "${GroupConfig.roleName(role)} · ${GroupConfig.slotName(slot)}",
                    section == 1, { toggle(1) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(GroupConfig.ROLE_MEMBER, GroupConfig.ROLE_LEADER).forEach { r ->
                            FilterChip(role == r, {
                                if (role != r) {
                                    role = r
                                    slot = board?.slot?.takeIf { it in NodeSetup.slots(r) } ?: NodeSetup.slots(r).first()
                                }
                            }, { Text(GroupConfig.roleName(r)) }, enabled = editable)
                        }
                    }
                    if (leader) Hint("队长固定使用 A（节点 1），可发布组名和集合点。")
                    else {
                        Hint("选择队长分配的节点，避免与队友重复。")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NodeSetup.slots(role).forEach { s ->
                                FilterChip(slot == s, { slot = s }, { Text(if (s == GroupConfig.SLOT_C) "C · 中继" else "B · 队员") }, enabled = editable)
                            }
                        }
                    }
                    Button({ section = 2 }, enabled = editable) { Text(if (leader) "下一步 · 设置组号" else "下一步 · 加入已有组") }
                }
                Section(if (leader) "2   队伍组号" else "2   加入已有组",
                    draft?.groupHex() ?: "待填写组号", section == 2, { toggle(2) }) {
                    if (NodeSetup.showCreate(role, board)) {
                        Hint("新队伍只生成一次组号。已有队伍请沿用原组号。")
                        OutlinedButton({ leaderId = GroupConfig.hex(GroupConfig.newGroupId()) }, enabled = editable) {
                            Text("建组 · 生成新组号")
                        }
                    } else if (leader) Hint("当前板是队员，请先用原组号写入并确认身份变更。")
                    else Hint("粘贴队长提供的 16 位组号，保留开头的 0。")
                    OutlinedTextField(id, {
                        val value = it.trim().uppercase()
                        if (leader) leaderId = value else memberId = value
                    }, label = { Text("组号") }, singleLine = true, enabled = editable,
                        modifier = Modifier.fillMaxWidth(), isError = id.isNotEmpty() && draft == null)
                    if (leader && draft != null && draft != board) {
                        TextButton({ clipboard.setText(AnnotatedString(draft.groupHex())) }) { Text("复制待写入组号") }
                    }
                    if (id.isNotEmpty() && draft == null) Hint("请输入 16 位十六进制字符，不能全为 0。")
                    Button({ section = 3 }, enabled = editable && draft != null) { Text("下一步 · 核对配置") }
                }
                Section("3   核对并写入", when {
                    draft == null -> "请先填写有效组号"
                    draft == board -> "与板上配置一致"
                    else -> "有待写入的更改"
                }, section == 3, { toggle(3) }) {
                    if (draft == null) OutlinedButton({ section = 2 }) { Text("填写组号") }
                    else {
                        Text("${GroupConfig.roleName(role)} · ${GroupConfig.slotName(slot)}")
                        Text(draft.groupHex(), fontFamily = FontFamily.Monospace)
                        if (draft != board) {
                            if (board != null) Text("写入将替换当前节点的配置", color = MaterialTheme.colorScheme.error)
                            Hint("长按 BOOT 约 3 秒进入配置模式。写入后会自动读回核对。")
                            Button({ onWrite(draft) }, enabled = editable) { Text("写入并读回") }
                        }
                    }
                }
                if (v2.active && v2.bound && board != null && board.groupId == v2.groupId && board.role == v2.role && board.slot == v2.nodeId) {
                    Section("名称管理", v2.myTerminalName, section == 4, { toggle(4) }) {
                        Rename("本机终端名", v2.myTerminalName, "更新终端名", onRenameTerminal)
                        if (NodeSetup.canPublish(role, board, draft, v2)) {
                            Rename("组名", v2.groupName.orEmpty(), "发布组名", onRenameGroup)
                        }
                    }
                }
            }
        }
        Section("协议与诊断", state.protocolMode.label, advanced, { advanced = !advanced }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProtocolMode.values().forEach { mode ->
                    FilterChip(state.protocolMode == mode, { onSetProtocolMode(mode) },
                        { Text(mode.label) }, enabled = !cfg.busy)
                }
            }
            Hint("推荐自动识别。仅在旧固件或识别异常时手动选择版本。")
            if (link != null) {
                Hint("能力版本 · " + (v2.capability?.let { "0x%02X".format(it) } ?: "未读到"))
                if (v2.active) {
                    Hint(if (v2.bound) "V2 · 已绑定" else "V2 · 未绑定")
                    v2.deviceId?.let { Hint("设备号 · ${GroupConfig.hex(it)}") }
                    Hint("终端号 · ${v2.terminalId}")
                    v2.inboxNote?.let { Hint(it) }
                    v2.lastSubmit?.let { Hint("最近提交 · $it") }
                }
            }
        }
    }
}
