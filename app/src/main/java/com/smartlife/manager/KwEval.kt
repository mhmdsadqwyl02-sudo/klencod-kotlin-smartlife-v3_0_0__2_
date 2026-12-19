package com.smartlife.manager

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** مفسّر معادلات Kustom: الشجرة (AST) تُنتَج في الواجهة وتُنفَّذ هنا لتتجدد قيمها (وقت/بطارية/طقس) عند كل تحديث. */
object KwEval {
    fun text(c: Context, parts: JSONArray, now: Long): String {
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.has("s")) sb.append(p.getString("s")) else sb.append(str(ev(c, p.getJSONObject("e"), now)))
        }
        return sb.toString()
    }

    fun number(c: Context, n: JSONObject, now: Long): Double = num(ev(c, n, now))

    private fun num(v: Any): Double = if (v is Double) v else (v as? String)?.trim()?.toDoubleOrNull() ?: 0.0
    private fun isNum(v: Any) = v is Double || (v is String && v.trim().isNotEmpty() && v.trim().toDoubleOrNull() != null)
    private fun str(v: Any): String =
        if (v is Double) { if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.') }
        else v.toString()
    private fun b(x: Boolean) = if (x) 1.0 else 0.0

    private fun ev(c: Context, n: JSONObject, now: Long): Any {
        if (n.has("n")) return n.getDouble("n")
        if (n.has("s")) return n.getString("s")
        if (n.has("f")) {
            val args = n.optJSONArray("a") ?: JSONArray()
            val a = (0 until args.length()).map { ev(c, args.getJSONObject(it), now) }
            return fn(c, n.getString("f"), a, now)
        }
        val l = ev(c, n.getJSONObject("l"), now)
        val r = ev(c, n.getJSONObject("r"), now)
        val eq = if (isNum(l) && isNum(r)) num(l) == num(r) else str(l) == str(r)
        return when (n.getString("o")) {
            "+" -> if (isNum(l) && isNum(r)) num(l) + num(r) else str(l) + str(r)
            "-" -> num(l) - num(r)
            "*" -> num(l) * num(r)
            "/" -> if (num(r) != 0.0) num(l) / num(r) else 0.0
            "%" -> if (num(r) != 0.0) num(l) % num(r) else 0.0
            "<" -> b(num(l) < num(r))
            ">" -> b(num(l) > num(r))
            "<=" -> b(num(l) <= num(r))
            ">=" -> b(num(l) >= num(r))
            "=", "==" -> b(eq)
            "!=", "<>" -> b(!eq)
            "&", "&&" -> b(num(l) != 0.0 && num(r) != 0.0)
            "|", "||" -> b(num(l) != 0.0 || num(r) != 0.0)
            else -> 0.0
        }
    }

    private fun fn(c: Context, f: String, a: List<Any>, now: Long): Any {
        fun s(i: Int): String = if (i < a.size) str(a[i]) else ""
        fun d(i: Int): Double = if (i < a.size) num(a[i]) else 0.0
        return when (f) {
            "df" -> try { SimpleDateFormat(s(0), Locale.forLanguageTag("ar-u-nu-latn")).format(Date(now)) } catch (e: Exception) { "" }
            "if" -> if (d(0) != 0.0) (a.getOrNull(1) ?: "") else (a.getOrNull(2) ?: "")
            "tc" -> tc(s(0).lowercase(), s(1), a)
            "mu" -> mu(s(0).lowercase(), d(1), a)
            "bi" -> battery(c, s(0).lowercase())
            "wi" -> weather(c, s(0).lowercase(), s(1).lowercase())
            else -> ""
        }
    }

    private fun tc(op: String, x: String, a: List<Any>): Any {
        val p2 = if (a.size > 2) num(a[2]).toInt() else 0
        return when (op) {
            "up" -> x.uppercase()
            "low" -> x.lowercase()
            "len" -> x.length.toDouble()
            "cut" -> { val st = p2.coerceIn(0, x.length); val en = if (a.size > 3) (st + num(a[3]).toInt()).coerceIn(st, x.length) else x.length; x.substring(st, en) }
            "ell" -> if (x.length > p2) x.take(p2) + "…" else x
            else -> x
        }
    }

    private fun mu(op: String, x: Double, a: List<Any>): Any {
        val y = if (a.size > 2) num(a[2]) else 0.0
        return when (op) {
            "round" -> if (a.size > 2) { val m = Math.pow(10.0, y); Math.round(x * m) / m } else Math.round(x).toDouble()
            "floor" -> Math.floor(x)
            "ceil" -> Math.ceil(x)
            "abs" -> Math.abs(x)
            "sqrt" -> Math.sqrt(x)
            "min" -> Math.min(x, y)
            "max" -> Math.max(x, y)
            "sin" -> Math.sin(Math.toRadians(x))
            "cos" -> Math.cos(Math.toRadians(x))
            "pow" -> Math.pow(x, y)
            else -> x
        }
    }

    private fun battery(c: Context, k: String): Any {
        val i: Intent = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 0.0
        val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100.0 / maxOf(1, i.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        return when (k) {
            "level" -> Math.round(lv).toDouble()
            "charging" -> if (ch) 1.0 else 0.0
            "temp" -> i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
            "status" -> if (ch) "يشحن" else "لا يشحن"
            else -> 0.0
        }
    }

    private fun weather(c: Context, k: String, u: String): Any {
        val w = WeatherStore.cached(c)
        if (w == null) return if (k == "cond" || k == "text" || k == "city" || k == "icon") "—" else 0.0
        fun t(x: Double): Double = if (u == "f") Math.round(x * 9 / 5 + 32).toDouble() else Math.round(x).toDouble()
        val n = if (w.optString("ct").isNotEmpty()) w.optString("ct") to w.optString("ci") else WeatherStore.name(w.optInt("code"))
        return when (k) {
            "temp" -> t(w.optDouble("temp"))
            "feels" -> t(w.optDouble("feels"))
            "hum" -> w.optDouble("hum")
            "wspeed" -> Math.round(w.optDouble("wind")).toDouble()
            "hi" -> t(w.optDouble("hi"))
            "lo" -> t(w.optDouble("lo"))
            "cond", "text" -> n.first
            "icon" -> n.second
            "code" -> w.optDouble("code")
            "city" -> w.optString("city")
            else -> 0.0
        }
    }
}

/** الطقس: Open-Meteo (افتراضي، بلا مفتاح) أو Google Weather API (بمفتاحك). التحديث يدوي افتراضياً (زر التاج)، أو تلقائي كل ساعة إن اخترت. */
object WeatherStore {
    private val fetching = AtomicBoolean(false)
    private fun p(c: Context) = c.getSharedPreferences("slm_weather", Context.MODE_PRIVATE)

    fun cached(c: Context): JSONObject? = try { JSONObject(p(c).getString("w", null) ?: "") } catch (e: Exception) { null }

    private fun due(c: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - p(c).getLong("try", 0L) < 10 * 60_000L) return false
        val w = cached(c) ?: return true
        return now - w.optLong("t") > 3600_000L
    }

    fun name(code: Int): Pair<String, String> = when (code) {
        0 -> "صافٍ" to "☀️"
        1 -> "غالباً صافٍ" to "🌤️"
        2 -> "غائم جزئياً" to "⛅"
        3 -> "غائم" to "☁️"
        45, 48 -> "ضباب" to "🌫️"
        51, 53, 55 -> "رذاذ" to "🌦️"
        61 -> "مطر خفيف" to "🌧️"
        63 -> "مطر" to "🌧️"
        65 -> "مطر غزير" to "🌧️"
        71, 73 -> "ثلج" to "🌨️"
        75 -> "ثلج كثيف" to "❄️"
        80, 81 -> "زخات مطر" to "🌦️"
        82 -> "زخات غزيرة" to "⛈️"
        95 -> "عاصفة رعدية" to "⛈️"
        96, 99 -> "عاصفة برد" to "⛈️"
        else -> "—" to "🌡️"
    }

    private fun googleIcon(t: String): String = when {
        "THUNDER" in t -> "⛈️"
        "SNOW" in t || "BLIZZ" in t || "SLEET" in t || "FLURR" in t -> "❄️"
        "RAIN" in t || "SHOWER" in t || "DRIZZ" in t -> "🌧️"
        "FOG" in t || "HAZE" in t || "MIST" in t -> "🌫️"
        "MOSTLY_CLOUDY" in t -> "🌥️"
        "PARTLY" in t || "MOSTLY_CLEAR" in t -> "⛅"
        "CLOUD" in t -> "☁️"
        "WIND" in t -> "💨"
        "CLEAR" in t || "SUN" in t -> "☀️"
        else -> "🌡️"
    }

    private fun get(u: String): JSONObject {
        val cn = URL(u).openConnection() as HttpURLConnection
        cn.connectTimeout = 8000; cn.readTimeout = 8000
        return JSONObject(cn.inputStream.bufferedReader().use { it.readText() })
    }

    private fun openMeteo(lat: Double, lng: Double): JSONObject {
        val j = get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lng" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min&forecast_days=6&timezone=auto")
        val q = j.getJSONObject("current"); val dly = j.getJSONObject("daily")
        val days = JSONArray()
        val codes = dly.getJSONArray("weather_code"); val hi = dly.getJSONArray("temperature_2m_max"); val lo = dly.getJSONArray("temperature_2m_min")
        for (i in 0 until codes.length()) days.put(JSONObject().put("c", codes.optInt(i)).put("hi", hi.optDouble(i)).put("lo", lo.optDouble(i)))
        return JSONObject().put("temp", q.optDouble("temperature_2m")).put("feels", q.optDouble("apparent_temperature"))
            .put("hum", q.optDouble("relative_humidity_2m")).put("wind", q.optDouble("wind_speed_10m")).put("code", q.optInt("weather_code"))
            .put("hi", hi.optDouble(0)).put("lo", lo.optDouble(0)).put("days", days)
    }

    private fun google(lat: Double, lng: Double, key: String): JSONObject {
        val q = "location.latitude=$lat&location.longitude=$lng&languageCode=ar&key=" + java.net.URLEncoder.encode(key, "UTF-8")
        val a = get("https://weather.googleapis.com/v1/currentConditions:lookup?$q")
        val b = get("https://weather.googleapis.com/v1/forecast/days:lookup?days=6&$q")
        val fd = b.optJSONArray("forecastDays") ?: JSONArray()
        val days = JSONArray()
        for (i in 0 until fd.length()) {
            val d = fd.getJSONObject(i)
            val t = d.optJSONObject("daytimeForecast")?.optJSONObject("weatherCondition")?.optString("type") ?: ""
            days.put(JSONObject().put("hi", d.optJSONObject("maxTemperature")?.optDouble("degrees") ?: 0.0)
                .put("lo", d.optJSONObject("minTemperature")?.optDouble("degrees") ?: 0.0).put("ci", googleIcon(t)))
        }
        val tmp = a.getJSONObject("temperature").optDouble("degrees")
        val wc = a.getJSONObject("weatherCondition")
        return JSONObject().put("temp", tmp).put("feels", a.optJSONObject("feelsLikeTemperature")?.optDouble("degrees") ?: tmp)
            .put("hum", a.optDouble("relativeHumidity")).put("wind", a.optJSONObject("wind")?.optJSONObject("speed")?.optDouble("value") ?: 0.0)
            .put("ct", wc.optJSONObject("description")?.optString("text") ?: "").put("ci", googleIcon(wc.optString("type")))
            .put("hi", days.optJSONObject(0)?.optDouble("hi") ?: tmp).put("lo", days.optJSONObject(0)?.optDouble("lo") ?: tmp).put("days", days)
    }

    /** تلقائي: فقط إن اختار المستخدم «تلقائي» وكان هناك ويدجت طقس. */
    fun refreshIfNeeded(c: Context, snap: JSONObject, done: () -> Unit) {
        if (snap.optJSONObject("wxs")?.optString("mode") != "a" || !snap.optBoolean("wx")) return
        start(c, snap, false, done)
    }

    /** يدوي: زر التاج على الويدجت أو «تحديث الآن» في التطبيق. */
    fun refreshNow(c: Context, snap: JSONObject, done: () -> Unit) { start(c, snap, true, done) }

    private fun start(c: Context, snap: JSONObject, force: Boolean, done: () -> Unit) {
        val pi = snap.optJSONObject("pi") ?: return
        if (!pi.optBoolean("loc") || (!force && !due(c)) || !fetching.compareAndSet(false, true)) return
        p(c).edit().putLong("try", System.currentTimeMillis()).apply()
        val lat = pi.optDouble("lat"); val lng = pi.optDouble("lng"); val city = pi.optString("city")
        val ws = snap.optJSONObject("wxs")
        Thread {
            try {
                val o = if (ws?.optString("src") == "g" && ws.optString("key").isNotEmpty()) google(lat, lng, ws.optString("key")) else openMeteo(lat, lng)
                o.put("t", System.currentTimeMillis()).put("city", city)
                p(c).edit().putString("w", o.toString()).apply()
                done()
            } catch (e: Exception) { } finally { fetching.set(false) }
        }.start()
    }
}
