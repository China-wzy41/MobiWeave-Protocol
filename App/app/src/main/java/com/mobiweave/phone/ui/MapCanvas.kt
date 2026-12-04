package com.mobiweave.phone.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * 简易地图：经纬度网格 + 节点点 + 标签。
 *
 * 刻意**不用在线瓦片**：徒步场景没有网络，真地图瓦片反而是演示时白屏的来源。
 * 以后要接离线瓦片，只换这一个文件。
 */
@Composable
fun MapCanvas(
    positions: List<PeerPosition>,
    now: Long,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(300.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            drawGrid()
            if (positions.isEmpty()) return@Canvas

            val allLat = positions.map { it.lat }
            val allLon = positions.map { it.lon }
            val centerLat = allLat.average()
            val lonScale = max(0.15, cos(Math.toRadians(centerLat)))

            val minSpan = 0.004 // 约 400 m，只有一个点时给个默认视野
            val xs = allLon.map { it * lonScale }
            val cx = (xs.min() + xs.max()) / 2
            val cy = (allLat.min() + allLat.max()) / 2
            val spanX = max(xs.max() - xs.min(), minSpan)
            val spanY = max(allLat.max() - allLat.min(), minSpan)

            fun toOffset(lat: Double, lon: Double): Offset {
                val x = ((lon * lonScale - (cx - spanX / 2)) / spanX).toFloat()
                val y = ((lat - (cy - spanY / 2)) / spanY).toFloat()
                return Offset(size.width * x, size.height * (1f - y))
            }

            for (pos in positions) {
                val p = toOffset(pos.lat, pos.lon)
                val color = when (pos.state(now)) {
                    PositionState.FRESH -> Color(0xFF4ADE80)
                    PositionState.STALE -> Color(0xFFFBBF24)
                    PositionState.EXPIRED -> Color(0xFF6B7280)
                }
                drawCircle(Color(0x334ADE80), radius = 18f, center = p)
                drawCircle(color, radius = 8f, center = p)
                val tag = when (pos.state(now)) {
                    PositionState.FRESH -> ""
                    PositionState.STALE -> "（未更新）"
                    PositionState.EXPIRED -> "（历史位置）"
                }
                drawLabel(p + Offset(12f, -12f), "节点 ${pos.sourceId}$tag", color)
            }
        }

        if (positions.isEmpty()) {
            Text(
                "还没有位置。连上节点，或点「注入测试帧」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
            )
        }

        Text(
            "示意图 · 不是实测底图",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
        )
    }
}

private fun DrawScope.drawGrid() {
    val color = Color(0x14FFFFFF)
    val steps = 6
    for (i in 0..steps) {
        val x = size.width * i / steps
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        val y = size.height * i / steps
        drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
    }
}

private fun DrawScope.drawLabel(at: Offset, text: String, color: Color) {
    val paint = Paint().apply {
        this.color = android.graphics.Color.argb(
            255,
            (color.red * 255).toInt(),
            (color.green * 255).toInt(),
            (color.blue * 255).toInt(),
        )
        textSize = 26f
        isAntiAlias = true
    }
    drawContext.canvas.nativeCanvas.drawText(
        text,
        min(at.x, size.width - 200f),
        min(max(at.y, 24f), size.height - 6f),
        paint,
    )
}
