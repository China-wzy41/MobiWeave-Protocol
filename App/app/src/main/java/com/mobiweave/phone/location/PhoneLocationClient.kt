package com.mobiweave.phone.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/** 使用系统定位，不依赖 Google Play 服务；调用方为前台 ViewModel 主线程。 */
class PhoneLocationClient(private val context: Context) {
    @SuppressLint("MissingPermission")
    suspend fun current(): Pair<LocationOutcome?, String?> {
        val precise = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!precise && !coarse) return null to "没有定位权限：请在系统设置中允许本应用使用位置"
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null to "手机没有可用的定位服务"
        if (!LocationManagerCompat.isLocationEnabled(manager)) return null to "系统定位已关闭，请打开手机的位置开关"
        val names = buildList {
            if (precise) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (names.isEmpty()) return null to "没有可用的定位来源，请检查手机定位设置"
        val executor = ContextCompat.getMainExecutor(context)
        val providers = names.map { name ->
            LocationProvider { callback ->
                val signal = CancellationSignal()
                LocationManagerCompat.getCurrentLocation(manager, name, signal, executor) { location ->
                    callback(location?.let {
                        PhoneLocation(
                            it.latitude, it.longitude, it.time, it.elapsedRealtimeNanos,
                            if (it.hasAccuracy()) it.accuracy else null, it.provider ?: name,
                        )
                    })
                }
                val cancel: () -> Unit = { signal.cancel() }
                cancel
            }
        }
        return FreshLocationRequest(SystemClock::elapsedRealtimeNanos).await(providers) to
            if (precise) null else "仅授权大致位置，坐标精度可能较低"
    }
}
