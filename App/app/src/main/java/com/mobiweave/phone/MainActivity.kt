package com.mobiweave.phone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mobiweave.phone.ble.BleClient
import com.mobiweave.phone.ui.ConfigScreen
import com.mobiweave.phone.ui.ReceiveScreen
import com.mobiweave.phone.ui.PrivateChatScreen
import com.mobiweave.phone.ui.SendScreen
import com.mobiweave.phone.ui.ReceiveViewModel

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF06240F),
    secondary = Color(0xFF60A5FA),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE5E7EB),
    surface = Color(0xFF111B2E),
    onSurface = Color(0xFFE5E7EB),
    surfaceVariant = Color(0xFF16233A),
    onSurfaceVariant = Color(0xFF9CA3AF),
    error = Color(0xFFF87171),
)

class MainActivity : ComponentActivity() {

    private val vm: ReceiveViewModel by viewModels()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNeededPermissions()
        setContent {
            MaterialTheme(colorScheme = DarkColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppRoot(vm)
                }
            }
        }
    }

    override fun onStop() {
        vm.pauseLocation()
        super.onStop()
    }

    private fun requestNeededPermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            // 手机自己的坐标要用；Android 11 及以下扫描也要它
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (Manifest.permission.ACCESS_FINE_LOCATION in needed &&
            Manifest.permission.ACCESS_COARSE_LOCATION !in needed) {
            permissionLauncher.launch((needed + Manifest.permission.ACCESS_COARSE_LOCATION).toTypedArray())
        } else if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(vm: ReceiveViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val state by vm.state.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("MobiWeave 手机端", fontWeight = FontWeight.Bold)
                        val conn = state.ble
                        Text(
                            when (conn) {
                                is BleClient.State.Connected ->
                                    "已连接 ${conn.name ?: conn.address} · MTU ${conn.mtu}" +
                                        if (state.v2.active) {
                                            " · V2" + (state.v2.groupName?.let { " · $it" } ?: "")
                                        } else ""
                                is BleClient.State.Connecting -> "连接中 ${conn.address}"
                                else -> "接收节点坐标 · 数据来自 BLE"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (conn is BleClient.State.Connected) Color(0xFF4ADE80)
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { padding ->
        val ctx = androidx.compose.ui.platform.LocalContext.current
        Column(Modifier.padding(padding).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("接收") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("发送") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("配置") })
                Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text("私聊") })
            }
            when (tab) {
                0 -> ReceiveScreen(
                    state = state,
                    onScan = vm::startScan,
                    onStopScan = vm::stopScan,
                    onConnect = vm::connect,
                    onDisconnect = vm::disconnect,
                    onInjectDemo = vm::injectDemo,
                    onExport = {
                        val file = vm.exportCsv()
                        if (file != null) {
                            com.mobiweave.phone.ui.ExportSharer.share(
                                ctx, file, "text/csv", "分享 CSV",
                            )
                        } else {
                            android.widget.Toast.makeText(ctx, "导出失败，看日志", android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                    onExportJsonl = {
                        val file = vm.exportJsonl("app-debug")
                        if (file != null) {
                            com.mobiweave.phone.ui.ExportSharer.share(
                                ctx, file, "application/jsonl", "分享 JSONL 日志",
                            )
                        } else {
                            android.widget.Toast.makeText(ctx, "没有可导出的记录", android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                    onClearProblems = vm::clearProblems,
                    onShowAllDevices = vm::setShowAllDevices,
                )
                3 -> PrivateChatScreen(
                    state = state,
                    onSendPrivate = vm::sendPrivateMessage,
                )
                2 -> ConfigScreen(
                    state = state,
                    onNewGroup = vm::newGroup,
                    onRefresh = vm::refreshBoardConfig,
                    onWrite = vm::writeBoardConfig,
                    onRenameTerminal = vm::updateTerminalName,
                    onRenameGroup = vm::updateGroupName,
                    onResync = vm::resyncV2,
                    onSetProtocolMode = vm::setProtocolMode,
                )
                else -> SendScreen(
                    state = state,
                    onSendSubmit = vm::sendSubmitFrame,
                    onSendPlaintext = vm::sendPlaintext,
                    onSendPosition = vm::sendPosition,
                    onSendRally = vm::sendRally,
                    onSendCurrent = vm::sendCurrentPosition,
                    onLocateCurrent = vm::locateCurrentPosition,
                    onStartSharing = vm::startSharing,
                    onStopSharing = vm::stopSharing,
                )
            }
        }
    }
}
