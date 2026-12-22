package com.mobiweave.phone.location

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** 保留系统采样时间；elapsedRealtimeNanos 仅在本次手机启动内比较。 */
data class PhoneLocation(
    val latitude: Double,
    val longitude: Double,
    val sampledAtMs: Long,
    val elapsedRealtimeNanos: Long,
    val accuracyMeters: Float?,
    val provider: String,
) {
    fun usable(nowNanos: Long): Boolean =
        latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            sampledAtMs > 0 && elapsedRealtimeNanos > 0 &&
            nowNanos >= elapsedRealtimeNanos &&
            nowNanos - elapsedRealtimeNanos <= 30_000_000_000L
}

sealed interface LocationOutcome {
    data class Fix(val location: PhoneLocation) : LocationOutcome
    data object Unavailable : LocationOutcome
    data object TimedOut : LocationOutcome
}

/** 回调与 request 均在同一线程；返回取消本次请求的函数。 */
fun interface LocationProvider {
    fun request(callback: (PhoneLocation?) -> Unit): () -> Unit
}

/** 同时尝试可用来源，接受首个新鲜结果；成功、超时、取消都释放全部请求。 */
class FreshLocationRequest(
    private val nowNanos: () -> Long,
    private val timeoutMs: Long = 20_000L,
) {
    suspend fun await(providers: List<LocationProvider>): LocationOutcome {
        if (providers.isEmpty()) return LocationOutcome.Unavailable
        val cancels = ArrayList<() -> Unit>()
        try {
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    var pending = providers.size
                    for (provider in providers) {
                        if (!continuation.isActive) break
                        var answered = false
                        val callback: (PhoneLocation?) -> Unit = callback@{ fix ->
                            if (answered || !continuation.isActive) return@callback
                            answered = true
                            pending--
                            if (fix != null && fix.usable(nowNanos())) {
                                continuation.resume(LocationOutcome.Fix(fix))
                            } else if (pending == 0) {
                                continuation.resume(LocationOutcome.Unavailable)
                            }
                        }
                        try {
                            cancels.add(provider.request(callback))
                        } catch (e: SecurityException) {
                            callback(null)
                        } catch (e: IllegalArgumentException) {
                            callback(null)
                        }
                    }
                }
            } ?: LocationOutcome.TimedOut
        } finally {
            cancels.forEach { cancel -> runCatching { cancel() } }
        }
    }
}
