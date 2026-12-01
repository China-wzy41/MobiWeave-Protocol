package com.mobiweave.phone.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 解析结果。坏行不抛异常，走 [Fail]——串口/BLE 一定会收到垃圾，界面不能因此崩。 */
sealed interface DecodeResult {
    data class Ok(val frame: Frame) : DecodeResult
    data class Fail(val reason: String, val raw: String) : DecodeResult
}

/**
 * 帧的编解码。协议版本 1，格式见 docs/ble-frame-v0.md。
 *
 * 这里是**两个人共用的合并点**：改这个文件要同时通知做发送的那位。
 */
object FrameCodec {

    const val VERSION = 1
    const val MAX_LINE_BYTES = 200
    const val MAX_TEXT_BYTES = 120
    const val MAX_LABEL_BYTES = 32

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    // ---------- 编码 ----------

    fun encode(frame: Frame): String {
        val obj = buildJsonObject {
            put("v", frame.v)
            put("t", frame.t)
            put("src", frame.src)
            put("seq", frame.seq)
            put("ts", frame.ts)
            when (frame) {
                is PosFrame -> {
                    put("lat", frame.lat)
                    put("lon", frame.lon)
                    frame.acc?.let { put("acc", it) }
                    frame.fix?.let { put("fix", it) }
                    frame.alt?.let { put("alt", it) }
                    frame.spd?.let { put("spd", it) }
                }
                is TxtFrame -> put("text", frame.text)
                is MarkFrame -> {
                    put("lat", frame.lat)
                    put("lon", frame.lon)
                    frame.label?.let { put("label", it) }
                }
                is AckFrame -> put("for", frame.forSeq)
                is HelloFrame -> frame.name?.let { put("name", it) }
                is ErrFrame -> {
                    frame.forSeq?.let { put("for", it) }
                    put("code", frame.code)
                }
                is UnknownFrame -> Unit
            }
        }
        return obj.toString()
    }

    /** 编码并补上换行；调用方负责检查是否超过 MTU 能带的长度。 */
    fun encodeLine(frame: Frame): String = encode(frame) + "\n"

    // ---------- 解码 ----------

    fun decode(line: String): DecodeResult {
        val trimmed = line.trim('\r', '\n', ' ', '\t')
        if (trimmed.isEmpty()) return DecodeResult.Fail("empty", line)
        if (trimmed.toByteArray(Charsets.UTF_8).size > MAX_LINE_BYTES) {
            return DecodeResult.Fail("too_long", trimmed)
        }
        val obj = try {
            json.parseToJsonElement(trimmed).jsonObject
        } catch (e: Exception) {
            return DecodeResult.Fail("bad_json", trimmed)
        }

        val v = obj.int("v") ?: return DecodeResult.Fail("no_version", trimmed)
        if (v != VERSION) return DecodeResult.Fail("bad_version", trimmed)

        val t = obj.str("t") ?: return DecodeResult.Fail("no_type", trimmed)
        val src = obj.int("src") ?: return DecodeResult.Fail("no_src", trimmed)
        val seq = obj.int("seq") ?: 0
        val ts = obj.long("ts") ?: 0L

        return when (t) {
            PosFrame.TYPE -> {
                val lat = obj.dbl("lat")
                val lon = obj.dbl("lon")
                if (lat == null || lon == null || !validLatLon(lat, lon)) {
                    return DecodeResult.Fail("bad_coord", trimmed)
                }
                DecodeResult.Ok(
                    PosFrame(
                        v = v, src = src, seq = seq, ts = ts,
                        lat = lat, lon = lon,
                        acc = obj.dbl("acc")?.takeIf { it >= 0 },
                        fix = obj.str("fix"),
                        alt = obj.dbl("alt"),
                        spd = obj.dbl("spd"),
                    )
                )
            }
            TxtFrame.TYPE -> {
                val text = obj.str("text") ?: return DecodeResult.Fail("no_text", trimmed)
                if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
                    return DecodeResult.Fail("text_too_long", trimmed)
                }
                DecodeResult.Ok(TxtFrame(v, src, seq, ts, text))
            }
            MarkFrame.TYPE -> {
                val lat = obj.dbl("lat")
                val lon = obj.dbl("lon")
                if (lat == null || lon == null || !validLatLon(lat, lon)) {
                    return DecodeResult.Fail("bad_coord", trimmed)
                }
                val label = obj.str("label")
                if (label != null && label.toByteArray(Charsets.UTF_8).size > MAX_LABEL_BYTES) {
                    return DecodeResult.Fail("label_too_long", trimmed)
                }
                DecodeResult.Ok(MarkFrame(v, src, seq, ts, lat, lon, label))
            }
            AckFrame.TYPE -> {
                val forSeq = obj.int("for") ?: return DecodeResult.Fail("no_for", trimmed)
                DecodeResult.Ok(AckFrame(v, src, seq, ts, forSeq))
            }
            HelloFrame.TYPE -> DecodeResult.Ok(HelloFrame(v, src, seq, ts, obj.str("name")))
            ErrFrame.TYPE -> {
                val code = obj.str("code") ?: "unknown"
                DecodeResult.Ok(ErrFrame(v, src, seq, ts, obj.int("for"), code))
            }
            // 不认识的类型保留原文，交给界面显示成「未知」，不猜测含义
            else -> DecodeResult.Ok(UnknownFrame(v, src, seq, ts, t, trimmed))
        }
    }

    /** 把一段字节流按 `\n` 切成行。BLE 一次通知可能只有半行，也可能塞了好几行。 */
    fun decodeAll(text: String): List<DecodeResult> =
        text.split('\n').filter { it.isNotBlank() }.map { decode(it) }

    fun validLatLon(lat: Double, lon: Double): Boolean =
        !lat.isNaN() && !lon.isNaN() &&
            lat in -90.0..90.0 && lon in -180.0..180.0

    // ---------- 小工具 ----------
    // 注意：JsonNull 也是 JsonPrimitive，所以一律走「安全转型 + isString/numberOrNull」，
    // 不能直接 element.jsonPrimitive（遇到 null 会抛异常，BLE 垃圾数据里全是这种情况）。

    private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.str(key: String): String? =
        prim(key)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = prim(key)?.intOrNull

    private fun JsonObject.long(key: String): Long? = prim(key)?.longOrNull

    private fun JsonObject.dbl(key: String): Double? = prim(key)?.doubleOrNull
}
