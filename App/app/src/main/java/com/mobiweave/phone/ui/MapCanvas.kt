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
import com.mobiweave.phone.protocol.MarkFrame
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * 简易地图：画经纬度网格 + 节点点 + 标签。
 *
 * 刻意**不用在线瓦片**：徒步场景没有网络，用真地图瓦片反而演示时会白屏。
 * 以后要接离线瓦片，只换这一个文件，别的地方不用动。
 */
@Composable
fun MapCanvas(
    positions: List<PeerPosition>,
    marks: List<MarkFrame>,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val empty = positions.isEmpty() && marks.isEmpty()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(320.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            drawGrid()
            if (empty) return@Canvas

            // 先把所有点换算成「度」，再按 cos(lat) 修正经度方向的长度，避免地图被拉扁
            val allLat = positions.map { it.lat } + marks.map { it.lat }
            val allLon = positions.map { it.lon } + marks.map { it.lon }
            val centerLat = allLat.average()
            val lonScale = max(0.15, cos(Math.toRadians(centerLat)))

            var minX = allLon.min() * lonScale
            var maxX = allLon.max() * lonScale
            var minY = allLat.min()
            var maxY = allLat.max()

            // 只有一个点时给它一个默认视野（约 400 m），否则会除以 0
            val minSpan = 0.004
            val spanX = max(maxX - minX, minSpan)
            val spanY = max(maxY - minY, minSpan)
            val cx = (minX + maxX) / 2
            val cy = (minY + maxY) / 2
            minX = cx - spanX / 2; maxX = cx + spanX / 2
            minY = cy - spanY / 2; maxY = cy + spanY / 2

            fun toOffset(lat: Double, lon: Double): Offset {
                val x = ((lon * lonScale - minX) / (maxX - minX)).toFloat()
                val y = ((lat - minY) / (maxY - minY)).toFloat()
                return Offset(size.width * x, size.height * (1f - y))
            }

            // 集合点：紫色三角
            for (mark in marks) {
                val p = toOffset(mark.lat, mark.lon)
                drawCircle(Color(0xFFB98CFF), radius = 7f, center = p)
                drawLabel(p + Offset(10f, -10f), "◆ ${mark.label ?: "集合点"}", Color(0xFFB98CFF))
            }

            // 节点：按新鲜度上色
            for (pos in positions) {
                val p = toOffset(pos.lat, pos.lon)
                val color = when (pos.freshness(now)) {
                    Freshness.FRESH -> Color(0xFF4ADE80)
                    Freshness.STALE -> Color(0xFFFBBF24)
                    Freshness.EXPIRED -> Color(0xFF6B7280)
                }
                drawCircle(Color(0x334ADE80), radius = 18f, center = p)
                drawCircle(color, radius = 8f, center = p)
                val tag = when (pos.freshness(now)) {
                    Freshness.FRESH -> ""
                    Freshness.STALE -> "（${pos.ageMs(now) / 1000}s 未更新）"
                    Freshness.EXPIRED -> "（已过期）"
                }
                drawLabel(p + Offset(12f, -12f), "节点 ${pos.src}$tag", color)
            }
        }

        if (empty) {
            Text(
                "还没有坐标。先连上节点，或点「注入测试坐标」。",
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
        min(at.x, size.width - 170f),
        min(max(at.y, 24f), size.height - 6f),
        paint,
    )
}
