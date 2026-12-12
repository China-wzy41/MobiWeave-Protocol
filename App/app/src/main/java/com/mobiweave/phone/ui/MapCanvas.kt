package com.mobiweave.phone.ui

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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * 离线示意底图。
 *
 * **没有在线瓦片，也没有第三方底图。** 画的是「以校中心为原点 + 距离圈 + 比例尺 + 指北」的
 * 相对位置图：位置和集合点按真实经纬度换算成米再画，坐标本身是准的，只是没有街区背景。
 *
 * 为什么不用那张高德截图：不同公开来源给出的校园坐标彼此相差几百米，硬标定会把点画到错误的位置，
 * 比没有底图更糟。等拿到两个可信锚点（例如「站在 A 点读到的 GPS 坐标 + 图上的 A 点」）再接真底图。
 */
private const val CAMPUS_LAT = 31.3183
private const val CAMPUS_LON = 121.3872

private const val M_PER_DEG_LAT = 111_320.0

@Composable
fun MapCanvas(
    positions: List<PeerPosition>,
    rallyPoints: List<RallyPoint>,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(320.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            // 视距：至少要装下所有点，最少 400 米半径
            val allPoints = positions.map { it.lat to it.lon } + rallyPoints.map { it.lat to it.lon }
            val maxOffset = allPoints.maxOfOrNull { (lat, lon) ->
                val (e, n) = offsetMeters(lat, lon)
                hypot(e, n)
            } ?: 0.0
            val radiusM = maxOf(400.0, maxOffset * 1.25)
            val mPerPx = radiusM / (minOf(size.width, size.height) / 2f)

            drawRings(mPerPx, measurer)
            drawNorth(measurer)
            drawScaleBar(mPerPx, measurer)
            drawCenterMark()

            positions.forEach { pos ->
                val (east, north) = offsetMeters(pos.lat, pos.lon)
                val p = toCanvas(east / mPerPx, north / mPerPx)
                val color = when (pos.state(now)) {
                    PositionState.FRESH -> Color(0xFF4ADE80)
                    PositionState.STALE -> Color(0xFFFBBF24)
                    PositionState.EXPIRED -> Color(0xFF6B7280)
                }
                val tag = when (pos.state(now)) {
                    PositionState.FRESH -> ""
                    PositionState.STALE -> "（未更新）"
                    PositionState.EXPIRED -> "（历史位置）"
                }
                drawCircle(Color(0x334ADE80), radius = 18f, center = p)
                drawCircle(color, radius = 8f, center = p)
                drawLabel(measurer, p + Offset(12f, -12f), "节点 ${pos.sourceId}$tag", color)
            }

            rallyPoints.forEach { r ->
                val (east, north) = offsetMeters(r.lat, r.lon)
                val p = toCanvas(east / mPerPx, north / mPerPx)
                val color = Color(0xFF60A5FA)
                // 集合点用方形标记，和位置点区分开
                val half = 9f
                drawRect(
                    color = color,
                    topLeft = Offset(p.x - half, p.y - half),
                    size = androidx.compose.ui.geometry.Size(half * 2, half * 2),
                )
                drawLabel(measurer, p + Offset(13f, -13f), "集合点 ${r.sourceId}", color)
            }
        }

        Text(
            "示意底图 · 校中心为原点，距离按真实经纬度换算",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
        )
    }
}

/** 相对校中心的东、北偏移，单位米。小范围内用等距近似足够。 */
private fun offsetMeters(lat: Double, lon: Double): Pair<Double, Double> {
    val north = (lat - CAMPUS_LAT) * M_PER_DEG_LAT
    val east = (lon - CAMPUS_LON) * M_PER_DEG_LAT * cos(Math.toRadians(CAMPUS_LAT))
    return east to north
}

private fun DrawScope.toCanvas(eastPx: Double, northPx: Double): Offset =
    Offset(
        x = size.width / 2f + eastPx.toFloat(),
        y = size.height / 2f - northPx.toFloat(),
    )

private fun DrawScope.drawRings(mPerPx: Double, measurer: TextMeasurer) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val color = Color(0x33FFFFFF)
    listOf(100, 200, 500, 1000, 2000).forEach { meters ->
        val r = (meters / mPerPx).toFloat()
        if (r > minOf(size.width, size.height) / 2f) return@forEach
        drawCircle(color = color, radius = r, center = center, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f))
    }
}

private fun DrawScope.drawCenterMark() {
    val c = Offset(size.width / 2f, size.height / 2f)
    val color = Color(0x88FFFFFF)
    drawCircle(color = color, radius = 3f, center = c)
    drawLine(color, c - Offset(6f, 0f), c + Offset(6f, 0f), strokeWidth = 1.5f)
    drawLine(color, c - Offset(0f, 6f), c + Offset(0f, 6f), strokeWidth = 1.5f)
}

private fun DrawScope.drawNorth(measurer: TextMeasurer) {
    val x = size.width - 18f
    val top = 18f
    val color = Color(0xAAFFFFFF)
    val path = Path().apply {
        moveTo(x, top)
        lineTo(x - 6f, top + 14f)
        lineTo(x + 6f, top + 14f)
        close()
    }
    drawPath(path, color)
    drawLabel(measurer, Offset(x - 5f, top + 16f), "N", color)
}

private fun DrawScope.drawScaleBar(mPerPx: Double, measurer: TextMeasurer) {
    // 挑一个 40~140 px 之间、且是整百米的长度
    val candidates = listOf(50, 100, 200, 500, 1000)
    val meters = candidates.firstOrNull { it / mPerPx in 40.0..140.0 } ?: 200
    val len = (meters / mPerPx).toFloat()
    val y = size.height - 22f
    val x0 = 16f
    val color = Color(0xCCFFFFFF)
    drawLine(color, Offset(x0, y), Offset(x0 + len, y), strokeWidth = 3f)
    drawLine(color, Offset(x0, y - 5f), Offset(x0, y + 5f), strokeWidth = 3f)
    drawLine(color, Offset(x0 + len, y - 5f), Offset(x0 + len, y + 5f), strokeWidth = 3f)
    drawLabel(measurer, Offset(x0, y - 22f), "${meters} m", color)
}

private fun DrawScope.drawLabel(
    measurer: TextMeasurer,
    at: Offset,
    text: String,
    color: Color,
) {
    drawText(
        textMeasurer = measurer,
        text = text,
        topLeft = at,
        style = TextStyle(color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
    )
}
