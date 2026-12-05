package app.olauncher.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.olauncher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** One hour of the forecast. Times are epoch millis. */
class WeatherHour(
    val time: Long,
    val code: Int,
    val isDay: Boolean,
    val temp: Float,
    val feels: Float,
    val precip: Float,
    val precipChance: Int,
    val wind: Float,
    val windDir: Int,
    val pressure: Float,
    val cloud: Int,
    val humidity: Int,
    val dewPoint: Float,
    val uv: Float,
)

/** One day of the forecast (its local midnight in [time]). */
class WeatherDay(
    val time: Long,
    val code: Int,
    val max: Float,
    val min: Float,
    val precip: Float,
    val precipChance: Int,
    val wind: Float,
    val windDir: Int,
    val sunrise: Long,
    val sunset: Long,
    val uv: Float,
)

/** A place chosen in the Weather app (searched by name), besides the phone's own position. */
data class WeatherCity(
    val name: String,
    val area: String,
    val lat: Double,
    val lon: Double,
    /** Metres above the sea (from the search; NaN when unknown): the forecast is corrected for it. */
    val elevation: Double = Double.NaN,
) {
    val key get() = String.format(Locale.US, "%.2f,%.2f", lat, lon)
    val label get() = listOfNotNull(name, area.takeIf { it.isNotBlank() }, elevation.takeIf { !it.isNaN() }?.let { "${it.roundToInt()} m" })
        .joinToString("  ·  ")
    fun toJson(): JSONObject = JSONObject().put("n", name).put("a", area).put("lat", lat).put("lon", lon)
        .apply { if (!elevation.isNaN()) put("el", elevation) }

    companion object {
        fun fromJson(o: JSONObject) =
            WeatherCity(o.optString("n"), o.optString("a"), o.optDouble("lat"), o.optDouble("lon"), o.optDouble("el", Double.NaN))
    }
}

class Forecast(
    val fetched: Long,
    val place: String,
    val hours: List<WeatherHour>,
    val days: List<WeatherDay>,
    /** The high-resolution models the first days come from (see WeatherRepository.withLocalModels), by name. */
    val sources: List<String> = emptyList(),
) {
    /** The hours from the current one on. */
    fun upcoming(now: Long = System.currentTimeMillis()): List<WeatherHour> = hours.filter { it.time + 3_600_000L > now }
}

/**
 * The forecast from Open-Meteo (free, no account) for the phone's position: hourly for 7 days
 * and daily. Kept in a file and refreshed when older than an hour; the last position is kept too,
 * so it works when the phone doesn't have a fresh fix.
 */
object WeatherRepository {
    private const val FILE = "weather.json"
    private const val MAX_AGE = 60 * 60_000L
    private const val PREFS = "app.minimalauncher.weather"

    /** After a download that failed, the next one by itself waits this long. */
    private const val RETRY = 5 * 60_000L

    /**
     * High-resolution models laid over the first days, coarser first so the finer ones win where they reach (see
     * withLocalModels): Open-Meteo's name and the one shown. ItaliaMeteo-ARPAE ICON-2I (2.2 km, Italy, ~3 days),
     * MeteoSwiss ICON-CH2 (2 km, the Alps, ~5 days) and ICON-CH1 (1 km, the Alps, ~1.5 days).
     */
    private val LOCAL_MODELS = listOf(
        "italia_meteo_arpae_icon_2i" to "ItaliaMeteo",
        "meteoswiss_icon_ch2" to "MeteoSwiss",
        "meteoswiss_icon_ch1" to "MeteoSwiss 1 km",
    )

    @Volatile
    private var memory: Forecast? = null

    /** Why the last download failed (null when it went well): shown in the Weather app. */
    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var lastAttempt = 0L

    /** A lookup of the place's name still going on: some phones never answer, and it must not be waited for. */
    @Volatile
    private var placeTask: java.util.concurrent.FutureTask<String?>? = null

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** What's saved, without network (may be old or null). */
    fun cached(context: Context): Forecast? {
        memory?.let { return it }
        return try {
            val file = File(context.filesDir, FILE)
            if (!file.exists()) null else parse(JSONObject(file.readText())).also { memory = it }
        } catch (e: Exception) {
            null
        }
    }

    fun isStale(context: Context): Boolean = (cached(context)?.fetched ?: 0L) < System.currentTimeMillis() - MAX_AGE

    /** Old, and not just tried: time for a download that nobody asked for (the widget, while it stays on screen). */
    fun shouldRetry(context: Context): Boolean = isStale(context) && System.currentTimeMillis() - lastAttempt > RETRY

    /** A fresh forecast (downloaded when the saved one is older than an hour, or [force]); null if it can't be had. */
    suspend fun refresh(context: Context, force: Boolean = false): Forecast? {
        val ctx = context.applicationContext
        if (!force && !isStale(ctx)) return cached(ctx)
        lastAttempt = System.currentTimeMillis()
        val position = position(ctx) ?: run {
            lastError = "no position"
            return cached(ctx)
        }
        return withContext(Dispatchers.IO) {
            try {
                val url = forecastUrl(position.first, position.second)
                val json = withLocalModels(ctx, url, JSONObject(httpGet(ctx, url)))
                json.put("fetched", System.currentTimeMillis())
                json.put("place", placeName(ctx, position) ?: "")
                File(ctx.filesDir, FILE).writeText(json.toString())
                parse(json).also {
                    memory = it
                    lastError = null
                }
            } catch (e: Exception) {
                e.printStackTrace()
                lastError = e.message?.takeIf { it.startsWith("HTTP ") } ?: e.javaClass.simpleName
                cached(ctx)
            }
        }
    }


    /** A GET to Open-Meteo, on the IO thread; the body, or an IOException saying why not ("HTTP 429: ..."). */
    private fun httpGet(ctx: Context, url: String): String {
        // Open-Meteo refuses (403) the name a phone's requests carry by themselves: the app's own
        // name first, a browser's if that is refused too
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        } catch (e: Exception) {
            null
        } ?: "1"
        val agents = listOf("MinimaLauncher/$version (Android)", "Mozilla/5.0 (Linux; Android 14) MinimaLauncher/$version")
        var body: String? = null
        var failure = ""
        for (agent in agents) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", agent)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val status = conn.responseCode
                if (status == 200) {
                    body = conn.inputStream.bufferedReader().use { it.readText() }
                    break
                }
                // What the service says about it, when it does ({"error":true,"reason":"..."})
                val reason = try {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }?.let { JSONObject(it).optString("reason") }
                } catch (e: Exception) {
                    null
                }
                failure = "HTTP $status" + (reason?.takeIf { it.isNotBlank() }?.let { ": ${it.take(80)}" } ?: "")
                if (status != 403) break
            } finally {
                conn.disconnect()
            }
        }
        return body ?: throw java.io.IOException(failure)
    }

    // ---------------------------------------------------------------- other places

    /** Forecasts of the places looked at in the Weather app, kept for the hour like the phone's own. */
    private val cityForecasts = mutableMapOf<String, Forecast>()

    /** Why the last forecast of a place failed (null when it went well). */
    @Volatile
    var cityError: String? = null
        private set

    /** The forecast of [city] (another place than the phone's): from the last hour, else downloaded; null if it can't be had. */
    suspend fun forCity(context: Context, city: WeatherCity, force: Boolean = false): Forecast? {
        val ctx = context.applicationContext
        // The height is part of it: the same place found again with its height is a new forecast
        val cacheKey = "${city.key}@${city.elevation}"
        val kept = synchronized(cityForecasts) { cityForecasts[cacheKey] }
        if (!force && kept != null && kept.fetched > System.currentTimeMillis() - MAX_AGE) return kept
        return withContext(Dispatchers.IO) {
            try {
                val url = forecastUrl(city.lat, city.lon, city.elevation)
                val json = withLocalModels(ctx, url, JSONObject(httpGet(ctx, url)))
                json.put("fetched", System.currentTimeMillis())
                json.put("place", city.name)
                parse(json).also {
                    synchronized(cityForecasts) { cityForecasts[cacheKey] = it }
                    cityError = null
                }
            } catch (e: Exception) {
                e.printStackTrace()
                cityError = e.message?.takeIf { it.startsWith("HTTP ") } ?: e.javaClass.simpleName
                kept
            }
        }
    }

    /** Places named like [query] (Open-Meteo's geocoding, in the phone's language); throws when the search fails. */
    suspend fun searchCities(context: Context, query: String): List<WeatherCity> = withContext(Dispatchers.IO) {
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=" + java.net.URLEncoder.encode(query.trim(), "UTF-8") +
                "&count=15&format=json&language=" + Locale.getDefault().language
        val results = JSONObject(httpGet(context.applicationContext, url)).optJSONArray("results") ?: return@withContext emptyList()
        (0 until results.length()).mapNotNull { i ->
            val o = results.optJSONObject(i) ?: return@mapNotNull null
            if (!o.has("latitude") || !o.has("longitude")) return@mapNotNull null
            val area = listOf(o.optString("admin2"), o.optString("admin1"), o.optString("country"))
                .filter { it.isNotBlank() && it != o.optString("name") }.distinct().joinToString(", ")
            WeatherCity(o.optString("name"), area, o.getDouble("latitude"), o.getDouble("longitude"), o.optDouble("elevation", Double.NaN))
        }
    }

    /** The places starred in the Weather app, in the order they were added. */
    fun favoriteCities(context: Context): List<WeatherCity> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("favorites", null) ?: return emptyList()
        return try {
            val a = org.json.JSONArray(raw)
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(WeatherCity::fromJson) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun setFavoriteCities(context: Context, cities: List<WeatherCity>) {
        val a = org.json.JSONArray().also { arr -> cities.distinctBy { it.key }.forEach { arr.put(it.toJson()) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString("favorites", a.toString()) }
    }

    fun isFavorite(context: Context, city: WeatherCity) = favoriteCities(context).any { it.key == city.key }

    /**
     * The days the high-resolution models ([LOCAL_MODELS]) reach take their values over the global blend's: in valleys
     * and on mountains they are much closer to the real weather. Hours and values a model lacks (beyond its days,
     * outside its area, a variable it doesn't give) stay as they were; a model whose request fails is skipped.
     */
    private fun withLocalModels(ctx: Context, url: String, base: JSONObject): JSONObject {
        val used = org.json.JSONArray()
        for ((model, name) in LOCAL_MODELS) {
            val local = try {
                JSONObject(httpGet(ctx, "$url&models=$model"))
            } catch (e: Exception) {
                continue
            }
            if (overlay(base, local)) used.put(name)
        }
        if (used.length() > 0) base.put("localModels", used)
        return base
    }

    /** Lays [local]'s values over [base]'s, hour by hour and (only for the days it covers whole) day by day; true if any. */
    private fun overlay(base: JSONObject, local: JSONObject): Boolean {
        var used = false
        // A day takes the local model's highest / lowest only when the model covers all its hours
        val fullDays = HashSet<Long>()
        run {
            val lh = local.optJSONObject("hourly") ?: return@run
            val times = lh.optJSONArray("time") ?: return@run
            val temps = lh.optJSONArray("temperature_2m") ?: return@run
            val days = local.optJSONObject("daily")?.optJSONArray("time") ?: return@run
            for (d in 0 until days.length()) {
                val start = days.optLong(d)
                val hours = (0 until minOf(times.length(), temps.length())).count { times.optLong(it) in start until start + 86_400L && !temps.isNull(it) }
                if (hours >= 24) fullDays += start
            }
        }
        for (section in listOf("hourly", "daily")) {
            val b = base.optJSONObject(section) ?: continue
            val l = local.optJSONObject(section) ?: continue
            val bTimes = b.optJSONArray("time") ?: continue
            val lTimes = l.optJSONArray("time") ?: continue
            val index = HashMap<Long, Int>()
            for (i in 0 until bTimes.length()) index[bTimes.optLong(i)] = i
            for (key in l.keys()) {
                if (key == "time") continue
                val from = l.optJSONArray(key) ?: continue
                val to = b.optJSONArray(key) ?: continue
                for (j in 0 until minOf(from.length(), lTimes.length())) {
                    if (from.isNull(j)) continue
                    if (section == "daily" && lTimes.optLong(j) !in fullDays) continue
                    val i = index[lTimes.optLong(j)] ?: continue
                    to.put(i, from.get(j))
                    used = true
                }
            }
        }
        return used
    }

    /** [elevation] in metres when known (a place searched by name), so the temperatures are those of the place's height. */
    private fun forecastUrl(lat: Double, lon: Double, elevation: Double = Double.NaN) =
        "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                (if (elevation.isNaN()) "" else "&elevation=${elevation.roundToInt()}") +
                "&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability,weather_code,is_day," +
                "wind_speed_10m,wind_direction_10m,pressure_msl,cloud_cover,relative_humidity_2m,dew_point_2m,uv_index" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max," +
                "wind_speed_10m_max,wind_direction_10m_dominant,sunrise,sunset,uv_index_max" +
                "&wind_speed_unit=ms&timezone=auto&forecast_days=7&timeformat=unixtime"

    // ---------------------------------------------------------------- position

    /** The phone's position: a recent fix, a new coarse one, or the last one used. */
    @SuppressLint("MissingPermission")
    private suspend fun position(ctx: Context): Pair<Double, Double>? {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString("pos", null)?.split(",")?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        if (!hasPermission(ctx)) return saved
        val manager = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        var best: Location? = providers.mapNotNull {
            try {
                manager.getLastKnownLocation(it)
            } catch (e: Exception) {
                null
            }
        }.maxByOrNull { it.time }
        if (best == null || System.currentTimeMillis() - best.time > 3 * 3_600_000L) {
            best = withTimeoutOrNull(10_000L) { oneFix(manager) } ?: best
        }
        val found = best?.let { it.latitude to it.longitude } ?: return saved
        // Rounded: enough for the weather, and the request doesn't carry the exact position
        val rounded = (Math.round(found.first * 100) / 100.0) to (Math.round(found.second * 100) / 100.0)
        prefs.edit { putString("pos", "${rounded.first},${rounded.second}") }
        return rounded
    }

    @SuppressLint("MissingPermission")
    private suspend fun oneFix(manager: LocationManager): Location? = suspendCancellableCoroutine { c ->
        val provider = if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER
        else if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else null
        if (provider == null) {
            c.resume(null)
            return@suspendCancellableCoroutine
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                manager.removeUpdates(this)
                if (c.isActive) c.resume(location)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        try {
            manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            c.resume(null)
            return@suspendCancellableCoroutine
        }
        c.invokeOnCancellation { manager.removeUpdates(listener) }
    }

    /**
     * The name of the place, waited for a few seconds at most: the lookup can stay without an answer
     * for ever, and the forecast must not wait with it. Without an answer, the name found last time
     * for the same position.
     */
    @Suppress("DEPRECATION")
    private fun placeName(ctx: Context, position: Pair<Double, Double>): String? {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "${position.first},${position.second}"
        val saved = prefs.getString("place", null)?.takeIf { prefs.getString("placePos", null) == key }
        // One still without an answer: not another thread left waiting
        if (placeTask?.isDone == false) return saved
        val task = java.util.concurrent.FutureTask<String?> {
            android.location.Geocoder(ctx, Locale.getDefault()).getFromLocation(position.first, position.second, 1)
                ?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
        }
        placeTask = task
        Thread(task, "weather-place").apply { isDaemon = true }.start()
        val found = try {
            task.get(8, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        }
        if (found.isNullOrBlank()) return saved
        prefs.edit { putString("place", found).putString("placePos", key) }
        return found
    }

    // ---------------------------------------------------------------- parsing

    private fun parse(o: JSONObject): Forecast {
        val h = o.getJSONObject("hourly")
        val times = h.getJSONArray("time")
        fun f(name: String, i: Int) = h.optJSONArray(name)?.optDouble(i, 0.0)?.takeIf { !it.isNaN() }?.toFloat() ?: 0f
        fun n(name: String, i: Int) = h.optJSONArray(name)?.optInt(i, 0) ?: 0
        val hours = (0 until times.length()).map { i ->
            WeatherHour(
                time = times.getLong(i) * 1000L,
                code = n("weather_code", i),
                isDay = n("is_day", i) == 1,
                temp = f("temperature_2m", i),
                feels = f("apparent_temperature", i),
                precip = f("precipitation", i),
                precipChance = n("precipitation_probability", i),
                wind = f("wind_speed_10m", i),
                windDir = n("wind_direction_10m", i),
                pressure = f("pressure_msl", i),
                cloud = n("cloud_cover", i),
                humidity = n("relative_humidity_2m", i),
                dewPoint = f("dew_point_2m", i),
                uv = f("uv_index", i),
            )
        }
        val d = o.getJSONObject("daily")
        val dTimes = d.getJSONArray("time")
        fun df(name: String, i: Int) = d.optJSONArray(name)?.optDouble(i, 0.0)?.takeIf { !it.isNaN() }?.toFloat() ?: 0f
        fun dn(name: String, i: Int) = d.optJSONArray(name)?.optLong(i, 0L) ?: 0L
        val days = (0 until dTimes.length()).map { i ->
            val start = dTimes.getLong(i) * 1000L
            WeatherDay(
                time = start,
                code = daytimeCode(hours, start) ?: dn("weather_code", i).toInt(),
                max = df("temperature_2m_max", i),
                min = df("temperature_2m_min", i),
                precip = df("precipitation_sum", i),
                precipChance = dn("precipitation_probability_max", i).toInt(),
                wind = df("wind_speed_10m_max", i),
                windDir = dn("wind_direction_10m_dominant", i).toInt(),
                sunrise = dn("sunrise", i) * 1000L,
                sunset = dn("sunset", i) * 1000L,
                uv = df("uv_index_max", i),
            )
        }
        val sources = o.optJSONArray("localModels")?.let { a -> (0 until a.length()).map { a.optString(it) } }
            ?: if (o.optBoolean("localModel")) listOf("ItaliaMeteo") else emptyList()
        return Forecast(o.optLong("fetched"), o.optString("place"), hours, days, sources.distinct())
    }

    /**
     * The day's look from its hours 8-18, like the weather apps: rain or snow when it falls for two hours or more,
     * else the sky most of those hours had. (Open-Meteo's own daily code is the worst hour, so one cloudy hour made
     * a sunny day "cloudy".) Null when the forecast doesn't have those hours.
     */
    private fun daytimeCode(hours: List<WeatherHour>, dayStart: Long): Int? {
        val day = hours.filter { it.time >= dayStart + 8 * 3_600_000L && it.time <= dayStart + 18 * 3_600_000L }
        if (day.size < 6) return null
        val wet = day.filter { it.code >= 51 }
        if (wet.size >= 2) return wet.groupingBy { it.code }.eachCount().maxByOrNull { it.value }!!.key
        val dry = day.filter { it.code < 51 }.ifEmpty { day }
        // Ties: the clearer sky
        return dry.groupingBy { it.code }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).first().key
    }
}

/** Line icons and colors for the WMO weather codes Open-Meteo uses. */
object WeatherIcons {
    const val SUN = 0xFFF2B33D.toInt()
    const val MOON = 0xFF9F8CF0.toInt()
    const val CLOUD = 0xFFBFCBD6.toInt()
    const val RAIN = 0xFF4FA3F7.toInt()

    /** The icon for [code] by day or night. */
    fun icon(code: Int, isDay: Boolean): Int = when (code) {
        0 -> if (isDay) R.drawable.ic_w_sun else R.drawable.ic_w_moon
        1, 2 -> if (isDay) R.drawable.ic_w_sun_cloud else R.drawable.ic_w_moon_cloud
        3 -> R.drawable.ic_w_cloud
        45, 48 -> R.drawable.ic_w_fog
        51, 53, 55, 56, 57 -> R.drawable.ic_w_drizzle
        61, 63, 65, 66, 67, 80, 81, 82 -> R.drawable.ic_w_rain
        71, 73, 75, 77, 85, 86 -> R.drawable.ic_w_snow
        95, 96, 99 -> R.drawable.ic_w_storm
        else -> R.drawable.ic_w_cloud
    }

    /** Main tint of the icon. */
    fun tint(code: Int, isDay: Boolean): Int = when (code) {
        0, 1, 2 -> if (isDay) SUN else MOON
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99 -> RAIN
        else -> CLOUD
    }

    /** A short description of [code]. */
    fun label(context: Context, code: Int): String = context.getString(
        when (code) {
            0 -> R.string.ml_w_clear
            1, 2 -> R.string.ml_w_partly
            3 -> R.string.ml_w_cloudy
            45, 48 -> R.string.ml_w_fog
            51, 53, 55, 56, 57 -> R.string.ml_w_drizzle
            61, 63, 65, 66, 67, 80, 81, 82 -> R.string.ml_w_rain
            71, 73, 75, 77, 85, 86 -> R.string.ml_w_snow
            95, 96, 99 -> R.string.ml_w_storm
            else -> R.string.ml_w_cloudy
        }
    )

    fun hourLabel(time: Long): String = SimpleDateFormat("H", Locale.getDefault()).format(time)
}
