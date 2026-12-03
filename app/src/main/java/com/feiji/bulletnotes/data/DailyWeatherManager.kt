package com.feiji.bulletnotes.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * 轻量级每日晨间天气管理器：
 * - 仅在本地时间 00:00:00 ~ 07:59:59 生效；08:00:00（含）及以后不展示、不定位、不联网；
 * - 每天首次成功获取后按日期持久化缓存，当天后续打开直接读取缓存，不再重复定位或请求 API；
 * - 跨午夜日期变化后自动失效旧缓存并重新获取当天实时天气；
 * - 任何定位或网络异常均静默失败且不写入无效缓存，允许当日 8 点前下次打开时重试；
 * - 天气数据来源：Open-Meteo 免费开放气象 API（https://open-meteo.com/，CC BY 4.0）。
 */
object DailyWeatherManager {

    const val ATTRIBUTION_TEXT = "晨间天气数据由 Open-Meteo.com 提供"
    const val DISPLAY_DURATION_MS = 8_000L

    private const val PREFS_NAME = "feinote_daily_morning_weather"
    private const val KEY_CACHED_DATE = "cached_date"
    private const val KEY_DESCRIPTION = "description"
    private const val KEY_TEMPERATURE_C = "temperature_c"
    private const val KEY_MIN_TEMP_C = "min_temp_c"
    private const val KEY_MAX_TEMP_C = "max_temp_c"
    private const val KEY_LATITUDE = "latitude"
    private const val KEY_LONGITUDE = "longitude"
    private const val KEY_FETCHED_AT_MS = "fetched_at_ms"

    private const val MORNING_CUTOFF_HOUR = 8
    private const val FRESH_LAST_KNOWN_MAX_AGE_MS = 2L * 60L * 60L * 1000L
    private const val FALLBACK_LAST_KNOWN_MAX_AGE_MS = 12L * 60L * 60L * 1000L
    private const val LOCATION_TIMEOUT_MS = 8_000L
    private const val NETWORK_CONNECT_TIMEOUT_MS = 6_000
    private const val NETWORK_READ_TIMEOUT_MS = 6_000

    private val fetchMutex = Mutex()

    data class DailyWeather(
        val date: String,
        val description: String,
        val temperatureC: Int,
        val minTempC: Int,
        val maxTempC: Int,
        val latitude: Double,
        val longitude: Double,
        val fetchedAtMs: Long
    ) {
        val displayText: String
            get() = if (minTempC == maxTempC) {
                "$description ${minTempC}°C"
            } else {
                "$description ${minTempC}~${maxTempC}°C"
            }
    }

    /**
     * 判断当前设备本地时间是否处于 00:00:00 至 07:59:59 的有效时段内。
     */
    fun isWithinMorningWindow(now: LocalTime = LocalTime.now()): Boolean {
        return now.hour < MORNING_CUTOFF_HOUR
    }

    /**
     * 计算距离当日 08:00:00 还剩多少毫秒；若已到或超过 08:00:00 则返回 0。
     */
    fun remainingMillisUntilCutoff(now: LocalTime = LocalTime.now()): Long {
        if (!isWithinMorningWindow(now)) return 0L
        val cutoff = LocalTime.of(MORNING_CUTOFF_HOUR, 0, 0)
        return Duration.between(now, cutoff).toMillis().coerceAtLeast(0L)
    }

    /**
     * 检查应用是否已获得前台定位权限（仅需低功耗粗略定位权限）。
     */
    fun hasForegroundLocationPermission(context: Context): Boolean {
        val appCtx = context.applicationContext
        val coarseGranted = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val fineGranted = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return coarseGranted || fineGranted
    }

    /**
     * 读取今日有效缓存；若日期已变化（跨午夜）则自动清除过期缓存并返回 null。
     */
    fun getValidTodayCache(
        context: Context,
        today: LocalDate = LocalDate.now()
    ): DailyWeather? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedDate = prefs.getString(KEY_CACHED_DATE, null) ?: return null
        val todayStr = today.toString()
        if (cachedDate != todayStr) {
            // 日期变化后旧缓存立即失效并清理，绝不将前一天数据用于今天
            prefs.edit().clear().apply()
            return null
        }

        val description = prefs.getString(KEY_DESCRIPTION, null)?.trim().orEmpty()
        if (description.isEmpty() ||
            !prefs.contains(KEY_TEMPERATURE_C) ||
            !prefs.contains(KEY_MIN_TEMP_C) ||
            !prefs.contains(KEY_MAX_TEMP_C)
        ) {
            prefs.edit().clear().apply()
            return null
        }

        val tempC = prefs.getInt(KEY_TEMPERATURE_C, Int.MIN_VALUE)
        val minTempC = prefs.getInt(KEY_MIN_TEMP_C, Int.MIN_VALUE)
        val maxTempC = prefs.getInt(KEY_MAX_TEMP_C, Int.MIN_VALUE)
        if (tempC !in -90..70 || minTempC !in -90..70 || maxTempC !in -90..70 || minTempC > maxTempC) {
            prefs.edit().clear().apply()
            return null
        }

        val lat = prefs.getString(KEY_LATITUDE, null)?.toDoubleOrNull() ?: Double.NaN
        val lon = prefs.getString(KEY_LONGITUDE, null)?.toDoubleOrNull() ?: Double.NaN
        if (!isValidCoordinate(lat, lon)) {
            prefs.edit().clear().apply()
            return null
        }

        val fetchedAt = prefs.getLong(KEY_FETCHED_AT_MS, 0L)
        return DailyWeather(
            date = cachedDate,
            description = description,
            temperatureC = tempC,
            minTempC = minTempC,
            maxTempC = maxTempC,
            latitude = lat,
            longitude = lon,
            fetchedAtMs = fetchedAt
        )
    }

    /**
     * 异步获取并缓存今日天气：
     * 1. 若已到 08:00:00 或之后，立即返回 null（不定位、不联网）；
     * 2. 若今日已有有效缓存，直接返回缓存（不定位、不联网）；
     * 3. 否则通过互斥锁去重，低功耗获取当前位置并请求 Open-Meteo 实时天气；
     * 4. 成功则持久化缓存并返回；任何失败均不写缓存并返回 null。
     */
    suspend fun getOrFetchTodayWeather(context: Context): DailyWeather? {
        val appCtx = context.applicationContext
        if (!isWithinMorningWindow()) return null

        getValidTodayCache(appCtx)?.let { return it }

        return fetchMutex.withLock {
            if (!isWithinMorningWindow()) return@withLock null

            // 加锁后二次确认缓存，避免短时间多次触发重复定位/联网
            val today = LocalDate.now()
            getValidTodayCache(appCtx, today)?.let { return@withLock it }

            if (!hasForegroundLocationPermission(appCtx)) return@withLock null
            if (!isNetworkAvailable(appCtx)) return@withLock null

            val location = obtainLowPowerLocation(appCtx) ?: return@withLock null
            if (!isWithinMorningWindow()) return@withLock null

            val fetched = withContext(Dispatchers.IO) {
                fetchFromOpenMeteo(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    today = today
                )
            } ?: return@withLock null

            // 请求返回后再次校验时间与日期（防止跨 08:00 或跨午夜边界写入错位数据）
            val nowDate = LocalDate.now()
            if (!isWithinMorningWindow() || nowDate != today) {
                return@withLock null
            }

            withContext(Dispatchers.IO) {
                saveTodayCache(appCtx, fetched)
            }
            fetched
        }
    }

    private fun saveTodayCache(context: Context, weather: DailyWeather) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CACHED_DATE, weather.date)
            .putString(KEY_DESCRIPTION, weather.description)
            .putInt(KEY_TEMPERATURE_C, weather.temperatureC)
            .putInt(KEY_MIN_TEMP_C, weather.minTempC)
            .putInt(KEY_MAX_TEMP_C, weather.maxTempC)
            .putString(KEY_LATITUDE, String.format(Locale.US, "%.4f", weather.latitude))
            .putString(KEY_LONGITUDE, String.format(Locale.US, "%.4f", weather.longitude))
            .putLong(KEY_FETCHED_AT_MS, weather.fetchedAtMs)
            .commit()
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    @SuppressLint("MissingPermission")
    private suspend fun obtainLowPowerLocation(context: Context): Location? {
        if (!hasForegroundLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null

        // 1. 优先复用较新的低功耗最近位置，减少电台唤醒与等待时间
        val freshLastKnown = findBestLastKnownLocation(lm, FRESH_LAST_KNOWN_MAX_AGE_MS)
        if (freshLastKnown != null) return freshLastKnown

        // 2. 尝试按低功耗优先级进行一次前台单次定位（网络定位 -> 融合定位）
        val providers = buildLowPowerProviderPriority(lm)
        for (provider in providers) {
            val liveLocation = withTimeoutOrNull(LOCATION_TIMEOUT_MS) {
                requestSingleLocation(context, lm, provider)
            }
            if (liveLocation != null && isValidCoordinate(liveLocation.latitude, liveLocation.longitude)) {
                return liveLocation
            }
        }

        // 3. 若单次实时定位超时，兜底检查 12 小时内有效的低功耗缓存坐标（天气仅需城市级粗略位置）
        return findBestLastKnownLocation(lm, FALLBACK_LAST_KNOWN_MAX_AGE_MS)
    }

    private fun buildLowPowerProviderPriority(lm: LocationManager): List<String> {
        val list = ArrayList<String>(2)
        if (runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
            list.add(LocationManager.NETWORK_PROVIDER)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)) {
                list.add(LocationManager.FUSED_PROVIDER)
            }
        }
        return list
    }

    @SuppressLint("MissingPermission")
    private fun findBestLastKnownLocation(lm: LocationManager, maxAgeMs: Long): Location? {
        val nowMs = System.currentTimeMillis()
        val candidates = ArrayList<String>(3)
        candidates.add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            candidates.add(LocationManager.FUSED_PROVIDER)
        }
        candidates.add(LocationManager.PASSIVE_PROVIDER)

        var best: Location? = null
        for (provider in candidates) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (!isValidCoordinate(loc.latitude, loc.longitude)) continue
            val ageMs = nowMs - loc.time
            if (ageMs < 0L || ageMs > maxAgeMs) continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleLocation(
        context: Context,
        lm: LocationManager,
        provider: String
    ): Location? = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            cont.invokeOnCancellation {
                runCatching { signal.cancel() }
            }
            try {
                lm.getCurrentLocation(
                    provider,
                    signal,
                    ContextCompat.getMainExecutor(context)
                ) { location ->
                    if (cont.isActive) {
                        cont.resume(location)
                    }
                }
            } catch (_: Throwable) {
                if (cont.isActive) {
                    cont.resume(null)
                }
            }
        } else {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    runCatching { lm.removeUpdates(this) }
                    if (cont.isActive) {
                        cont.resume(location)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) = Unit

                override fun onProviderEnabled(p: String) = Unit

                override fun onProviderDisabled(p: String) {
                    runCatching { lm.removeUpdates(this) }
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
            cont.invokeOnCancellation {
                runCatching { lm.removeUpdates(listener) }
            }
            try {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            } catch (_: Throwable) {
                runCatching { lm.removeUpdates(listener) }
                if (cont.isActive) {
                    cont.resume(null)
                }
            }
        }
    }

    private fun fetchFromOpenMeteo(
        latitude: Double,
        longitude: Double,
        today: LocalDate
    ): DailyWeather? {
        val latStr = String.format(Locale.US, "%.4f", latitude)
        val lonStr = String.format(Locale.US, "%.4f", longitude)
        val endpoint = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$latStr&longitude=$lonStr" +
            "&current=temperature_2m,weather_code" +
            "&daily=temperature_2m_min,temperature_2m_max" +
            "&forecast_days=1" +
            "&timezone=auto"

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = NETWORK_CONNECT_TIMEOUT_MS
                readTimeout = NETWORK_READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "FeiNote-Android/1.0")
            }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                return null
            }

            val body = BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            if (body.isBlank()) return null

            val root = JSONObject(body)
            val current = root.optJSONObject("current") ?: return null
            if (!current.has("temperature_2m") || !current.has("weather_code")) {
                return null
            }

            val rawTemp = current.optDouble("temperature_2m", Double.NaN)
            if (rawTemp.isNaN() || rawTemp.isInfinite()) return null
            val roundedTemp = rawTemp.roundToInt()
            if (roundedTemp !in -90..70) return null

            val daily = root.optJSONObject("daily") ?: return null
            val minArr = daily.optJSONArray("temperature_2m_min") ?: return null
            val maxArr = daily.optJSONArray("temperature_2m_max") ?: return null
            if (minArr.length() == 0 || maxArr.length() == 0) return null

            val rawMin = minArr.optDouble(0, Double.NaN)
            val rawMax = maxArr.optDouble(0, Double.NaN)
            if (rawMin.isNaN() || rawMin.isInfinite() || rawMax.isNaN() || rawMax.isInfinite()) {
                return null
            }
            val parsedMin = rawMin.roundToInt()
            val parsedMax = rawMax.roundToInt()
            if (parsedMin !in -90..70 || parsedMax !in -90..70) return null
            val lowTemp = minOf(parsedMin, parsedMax)
            val highTemp = maxOf(parsedMin, parsedMax)

            val weatherCode = current.optInt("weather_code", -1)
            val description = mapWmoWeatherCodeToChinese(weatherCode) ?: return null

            DailyWeather(
                date = today.toString(),
                description = description,
                temperatureC = roundedTemp,
                minTempC = lowTemp,
                maxTempC = highTemp,
                latitude = latitude,
                longitude = longitude,
                fetchedAtMs = System.currentTimeMillis()
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun isValidCoordinate(lat: Double, lon: Double): Boolean {
        if (lat.isNaN() || lon.isNaN() || lat.isInfinite() || lon.isInfinite()) return false
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        if (lat == 0.0 && lon == 0.0) return false
        return true
    }

    /**
     * 将 Open-Meteo 返回的 WMO 天气代码映射为简短中文天气描述。
     */
    private fun mapWmoWeatherCodeToChinese(code: Int): String? = when (code) {
        0 -> "晴"
        1 -> "大部晴朗"
        2 -> "晴间多云"
        3 -> "阴"
        45, 48 -> "雾"
        51 -> "毛毛雨"
        53, 55 -> "细雨"
        56, 57 -> "冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "冻雨"
        71 -> "小雪"
        73 -> "中雪"
        75 -> "大雪"
        77 -> "雪粒"
        80 -> "小阵雨"
        81 -> "阵雨"
        82 -> "强阵雨"
        85, 86 -> "阵雪"
        95 -> "雷阵雨"
        96, 99 -> "雷阵雨伴冰雹"
        else -> null
    }
}
