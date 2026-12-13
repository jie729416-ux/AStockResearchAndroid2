package com.astock.research

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.SecretKey
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object TushareTokenVault {
    private const val alias = "astock_tushare_token_v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(alias)) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generator.generateKey()
        }
        return store.getKey(alias, null) as SecretKey
    }

    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    fun decrypt(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        require(bytes.size > 12) { "加密凭据无效" }
        val iv = bytes.copyOfRange(0, 12)
        val payload = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(payload), Charsets.UTF_8)
    }
}

internal data class TushareAnnouncement(
    val annDate: String, val tsCode: String, val code: String, val name: String,
    val title: String, val url: String, val recTime: String
)

internal data class TushareDailyBar(
    val date: String, val open: Double, val high: Double, val low: Double,
    val close: Double, val volume: Long, val pctChange: Double?
)

internal object TushareHttpClient {
    internal fun fetchDaily(token: String, code: String, start: String, end: String): List<TushareDailyBar> {
        val tsCode = when {
            code.startsWith("92") -> "$code.BJ"
            code.firstOrNull() == '6' || code.firstOrNull() == '9' -> "$code.SH"
            code.firstOrNull() == '0' || code.firstOrNull() == '2' || code.firstOrNull() == '3' -> "$code.SZ"
            code.firstOrNull() == '4' || code.firstOrNull() == '8' -> "$code.BJ"
            else -> throw IllegalArgumentException("暂不支持该股票代码的交易所后缀映射")
        }
        val body = JSONObject()
            .put("api_name", "daily")
            .put("token", token)
            .put("params", JSONObject().put("ts_code", tsCode).put("start_date", start).put("end_date", end))
            .put("fields", "ts_code,trade_date,open,high,low,close,vol,pct_chg")
        val connection = (URL("https://api.tushare.pro").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 25000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream ?: throw IllegalStateException("HTTP ${connection.responseCode}")
            val response = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(response)
            val apiCode = root.optInt("code", -1)
            if (apiCode != 0) { val apiMessage = root.optString("msg"); throw IllegalStateException("Tushare 返回错误 $apiCode：$apiMessage") }
            val data = root.optJSONObject("data") ?: return emptyList()
            val fields = data.optJSONArray("fields") ?: return emptyList()
            val items = data.optJSONArray("items") ?: return emptyList()
            val index = (0 until fields.length()).associate { fields.getString(it) to it }
            fun idx(name: String) = index[name] ?: -1
            val dateIdx = idx("trade_date")
            val openIdx = idx("open")
            val highIdx = idx("high")
            val lowIdx = idx("low")
            val closeIdx = idx("close")
            val volIdx = idx("vol")
            val pctIdx = idx("pct_chg")
            if (listOf(dateIdx, openIdx, highIdx, lowIdx, closeIdx, volIdx).any { it < 0 }) {
                throw IllegalStateException("行情响应缺少必要字段")
            }
            return (0 until items.length()).mapNotNull { i ->
                val row = items.getJSONArray(i)
                val dateRaw = row.optString(dateIdx)
                val o = row.optDouble(openIdx, Double.NaN)
                val h = row.optDouble(highIdx, Double.NaN)
                val l = row.optDouble(lowIdx, Double.NaN)
                val c = row.optDouble(closeIdx, Double.NaN)
                val v = row.optDouble(volIdx, 0.0).toLong()
                if (dateRaw.length != 8 || o.isNaN() || h.isNaN() || l.isNaN() || c.isNaN()) null
                else TushareDailyBar(dateRaw.substring(0, 4) + "-" + dateRaw.substring(4, 6) + "-" + dateRaw.substring(6, 8),
                    o, h, l, c, v, if (pctIdx >= 0 && !row.isNull(pctIdx)) row.optDouble(pctIdx) else null)
            }.sortedBy { it.date }
        } finally {
            connection.disconnect()
        }
    }

    internal fun fetchMarketDaily(token: String, tradeDate: String): Map<String, List<TushareDailyBar>> {
        require(tradeDate.matches(Regex("\\d{8}"))) { "交易日期必须为 YYYYMMDD" }
        val data = requestData("daily", token, JSONObject().put("trade_date", tradeDate),
            "ts_code,trade_date,open,high,low,close,vol,pct_chg")
        val fields = data.optJSONArray("fields") ?: return emptyMap()
        val items = data.optJSONArray("items") ?: return emptyMap()
        val index = (0 until fields.length()).associate { fields.getString(it) to it }
        fun col(name: String) = index[name] ?: -1
        val codeIdx = col("ts_code"); val dateIdx = col("trade_date")
        val openIdx = col("open"); val highIdx = col("high"); val lowIdx = col("low")
        val closeIdx = col("close"); val volIdx = col("vol"); val pctIdx = col("pct_chg")
        if (listOf(codeIdx, dateIdx, openIdx, highIdx, lowIdx, closeIdx, volIdx).any { it < 0 }) {
            throw IllegalStateException("全市场日线响应缺少必要字段")
        }
        return (0 until items.length()).mapNotNull { i ->
            val row = items.getJSONArray(i)
            val code = row.optString(codeIdx).substringBefore(".")
            val rawDate = row.optString(dateIdx)
            val o = row.optDouble(openIdx, Double.NaN); val h = row.optDouble(highIdx, Double.NaN)
            val l = row.optDouble(lowIdx, Double.NaN); val close = row.optDouble(closeIdx, Double.NaN)
            val volume = row.optDouble(volIdx, 0.0).toLong()
            if (!code.matches(Regex("\\d{6}")) || rawDate.length != 8 || o.isNaN() || h.isNaN() || l.isNaN() || close.isNaN() || o <= 0 || h < maxOf(o, close) || l > minOf(o, close) || l <= 0) null
            else code to TushareDailyBar(rawDate.substring(0, 4) + "-" + rawDate.substring(4, 6) + "-" + rawDate.substring(6, 8), o, h, l, close, volume, if (pctIdx >= 0 && !row.isNull(pctIdx)) row.optDouble(pctIdx) else null)
        }.groupBy({ it.first }, { it.second }).mapValues { (_, bars) -> bars.distinctBy { it.date }.sortedBy { it.date } }
    }
    internal fun fetchRealtimeMinutes(token: String, code: String, frequency: String): List<JSONObject> {
        val tsCode = when {
            code.startsWith("92") -> "$code.BJ"
            code.startsWith("6") || code.startsWith("9") -> "$code.SH"
            code.startsWith("0") || code.startsWith("2") || code.startsWith("3") -> "$code.SZ"
            code.startsWith("4") || code.startsWith("8") -> "$code.BJ"
            else -> throw IllegalArgumentException("暂不支持该股票代码的交易所后缀映射")
        }
        val fieldsWanted = "ts_code,time,open,close,high,low,vol,amount"
        val data = requestData("rt_min", token,
            JSONObject().put("ts_code", tsCode).put("freq", frequency), fieldsWanted)
        val fields = data.optJSONArray("fields") ?: return emptyList()
        val items = data.optJSONArray("items") ?: return emptyList()
        val index = (0 until fields.length()).associate { fields.getString(it) to it }
        return (0 until items.length()).map { i ->
            val row = items.getJSONArray(i)
            val out = JSONObject().put("code", code).put("frequency", frequency)
            fieldsWanted.split(",").forEach { field ->
                val position = index[field]
                if (position != null) out.put(field, if (row.isNull(position)) JSONObject.NULL else row.get(position))
            }
            out
        }.sortedBy { it.optString("time") }
    }

    internal fun fetchRealtimeDaily(token: String, code: String): List<JSONObject> {
        val tsCode = when {
            code.startsWith("92") -> "$code.BJ"
            code.startsWith("6") || code.startsWith("9") -> "$code.SH"
            code.startsWith("0") || code.startsWith("2") || code.startsWith("3") -> "$code.SZ"
            code.startsWith("4") || code.startsWith("8") -> "$code.BJ"
            else -> throw IllegalArgumentException("暂不支持该股票代码的交易所后缀映射")
        }
        val fieldsWanted = "ts_code,name,pre_close,high,open,low,close,vol,amount,num,trade_time"
        val data = requestData("rt_k", token, JSONObject().put("ts_code", tsCode), fieldsWanted)
        val fields = data.optJSONArray("fields") ?: return emptyList()
        val items = data.optJSONArray("items") ?: return emptyList()
        val index = (0 until fields.length()).associate { fields.getString(it) to it }
        return (0 until items.length()).map { i ->
            val row = items.getJSONArray(i)
            val out = JSONObject().put("code", code)
            fieldsWanted.split(",").forEach { field ->
                val position = index[field]
                if (position != null) out.put(field, if (row.isNull(position)) JSONObject.NULL else row.get(position))
            }
            out
        }
    }

    internal fun fetchAnnouncements(token: String, code: String, start: String, end: String): List<TushareAnnouncement> {
        val params = JSONObject().put("start_date", start).put("end_date", end)
        if (code.isNotBlank()) {
            val tsCode = when {
                code.startsWith("92") -> "$code.BJ"
                code.startsWith("6") || code.startsWith("9") -> "$code.SH"
                code.startsWith("0") || code.startsWith("2") || code.startsWith("3") -> "$code.SZ"
                code.startsWith("4") || code.startsWith("8") -> "$code.BJ"
                else -> throw IllegalArgumentException("暂不支持该股票代码的交易所后缀映射")
            }
            params.put("ts_code", tsCode)
        }
        val data = requestData("anns_d", token, params, "ann_date,ts_code,name,title,url,rec_time")
        val fields = data.optJSONArray("fields") ?: return emptyList()
        val items = data.optJSONArray("items") ?: return emptyList()
        val index = (0 until fields.length()).associate { fields.getString(it) to it }
        fun col(name: String) = index[name] ?: -1
        val annDate = col("ann_date"); val tsCode = col("ts_code"); val name = col("name")
        val title = col("title"); val url = col("url"); val recTime = col("rec_time")
        if (listOf(annDate, tsCode, name, title, url).any { it < 0 }) throw IllegalStateException("公告响应缺少必要字段")
        return (0 until items.length()).mapNotNull { i ->
            val row = items.getJSONArray(i)
            val fullCode = row.optString(tsCode)
            val localCode = fullCode.substringBefore(".")
            val titleText = row.optString(title)
            val link = row.optString(url)
            if (titleText.isNotBlank() && link.startsWith("https://")) {
                TushareAnnouncement(row.optString(annDate), fullCode, localCode, row.optString(name),
                    titleText, link, if (recTime >= 0) row.optString(recTime) else "")
            } else null
        }.sortedByDescending { it.annDate }
    }

    internal fun fetchStockBasic(token: String): List<Stock> {
        val data = requestData("stock_basic", token, JSONObject().put("exchange", "").put("list_status", "L"),
            "ts_code,symbol,name,industry,market,list_date,exchange")
        val fields = data.optJSONArray("fields") ?: return emptyList()
        val items = data.optJSONArray("items") ?: return emptyList()
        val idx = (0 until fields.length()).associate { fields.getString(it) to it }
        fun col(name: String) = idx[name] ?: -1
        val codeIdx = col("symbol"); val nameIdx = col("name"); val industryIdx = col("industry"); val marketIdx = col("market"); val tsCodeIdx = col("ts_code"); val listDateIdx = col("list_date"); val exchangeIdx = col("exchange")
        if (listOf(codeIdx, nameIdx).any { it < 0 }) throw IllegalStateException("股票基础信息响应缺少必要字段")
        return (0 until items.length()).mapNotNull { i ->
            val row = items.getJSONArray(i)
            val code = row.optString(codeIdx)
            val name = row.optString(nameIdx)
            if (code.matches(Regex("\\d{6}")) && name.isNotBlank()) {
                val industry = if (industryIdx >= 0) row.optString(industryIdx) else ""
                val market = if (marketIdx >= 0) row.optString(marketIdx) else ""
                Stock(code, name, industry.ifBlank { "未分类" }, "Tushare Pro 股票基础信息", if (marketIdx >= 0) row.optString(marketIdx) else "", if (exchangeIdx >= 0) row.optString(exchangeIdx) else "", if (listDateIdx >= 0) row.optString(listDateIdx) else "", if (tsCodeIdx >= 0) row.optString(tsCodeIdx) else "")
            } else null
        }
    }

    internal fun fetchFinancialIndicators(token: String, code: String, start: String, end: String): List<JSONObject> {
        val tsCode = when {
            code.startsWith("92") -> "$code.BJ"
            code.firstOrNull() == '6' || code.firstOrNull() == '9' -> "$code.SH"
            (code.startsWith("0") || code.startsWith("2") || code.startsWith("3")) -> "$code.SZ"
            (code.startsWith("4") || code.startsWith("8")) -> "$code.BJ"
            else -> throw IllegalArgumentException("暂不支持该股票代码的交易所后缀映射")
        }
        val names = "ts_code,ann_date,end_date,eps,fcff,roe,roe_waa,roa,netprofit_margin,grossprofit_margin,ocf_to_or,debt_to_assets,netprofit_yoy,or_yoy,ocf_yoy"
        val data = requestData("fina_indicator", token,
            JSONObject().put("ts_code", tsCode).put("start_date", start).put("end_date", end), names)
        val fields = data.optJSONArray("fields") ?: return emptyList()
        val items = data.optJSONArray("items") ?: return emptyList()
        val index = (0 until fields.length()).associate { fields.getString(it) to it }
        return (0 until items.length()).map { i ->
            val row = items.getJSONArray(i)
            val out = JSONObject().put("code", code)
            names.split(",").forEach { field ->
                val position = index[field]
                if (position != null) out.put(field, if (row.isNull(position)) JSONObject.NULL else row.get(position))
            }
            out
        }.sortedBy { it.optString("end_date") }
    }

    private fun requestData(apiName: String, token: String, params: JSONObject, fields: String): JSONObject {
        val body = JSONObject().put("api_name", apiName).put("token", token).put("params", params).put("fields", fields)
        val connection = (URL("https://api.tushare.pro").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }
            val stream = if (connection.responseCode in 200..299) connection.inputStream
                else connection.errorStream ?: throw IllegalStateException("HTTP ${connection.responseCode}")
            val root = JSONObject(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            val apiCode = root.optInt("code", -1)
            if (apiCode != 0) throw IllegalStateException("Tushare 返回错误 $apiCode：${root.optString("msg")}")
            return root.optJSONObject("data") ?: JSONObject()
        } finally {
            connection.disconnect()
        }
    }
}

@Composable
internal fun TushareDataScreen(prefs: SharedPreferences, onStockMasterUpdated: (List<Stock>) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val securePrefs = remember { context.getSharedPreferences("secure_tushare", Context.MODE_PRIVATE) }
    var tokenInput by remember { mutableStateOf("") }
    var tokenConfigured by remember { mutableStateOf(securePrefs.contains("token_enc")) }
    var code by remember { mutableStateOf("600000") }
    var batchCodes by remember { mutableStateOf(prefs.getStringSet("watch", emptySet())?.joinToString(",") ?: "") }
    var startDate by remember { mutableStateOf("20260101") }
    var endDate by remember { mutableStateOf(SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())) }
    var isLoading by remember { mutableStateOf(false) }
    var minuteFrequency by remember { mutableStateOf("1MIN") }
    var minuteSummary by remember { mutableStateOf("尚未导入分钟行情") }
    var message by remember { mutableStateOf("") }

    fun persistFinancialIndicators(stockCode: String, rows: List<JSONObject>) {
        val old = runCatching { JSONArray(prefs.getString("tushare_financial_indicators", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val map = linkedMapOf<String, JSONObject>()
        for (i in 0 until old.length()) { val o = old.getJSONObject(i); map[o.optString("code") + "-" + o.optString("end_date")] = o }
        rows.forEach { map[stockCode + "-" + it.optString("end_date")] = it }
        val merged = JSONArray()
        map.values.sortedWith(compareBy<JSONObject> { it.optString("code") }.thenBy { it.optString("end_date") }).forEach { merged.put(it) }
        prefs.edit().putString("tushare_financial_indicators", merged.toString()).apply()
    }

    fun persistRealtimeMinutes(rows: List<JSONObject>) {
        val old = runCatching { JSONArray(prefs.getString("tushare_rt_minutes", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val map = linkedMapOf<String, JSONObject>()
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            map[o.optString("code") + "-" + o.optString("time") + "-" + o.optString("frequency")] = o
        }
        rows.forEach { row ->
            map[row.optString("code") + "-" + row.optString("time") + "-" + row.optString("frequency")] = row
        }
        val kept = map.values.sortedWith(compareBy<JSONObject> { it.optString("code") }.thenBy { it.optString("time") }).takeLast(5000)
        val a = JSONArray()
        kept.forEach { a.put(it) }
        prefs.edit().putString("tushare_rt_minutes", a.toString()).apply()
        rows.maxByOrNull { it.optString("time") }?.let { latest ->
            val stockCode = latest.optString("code")
            val oldQuotes = runCatching { JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]") }.getOrDefault(JSONArray())
            val quotes = linkedMapOf<String, JSONObject>()
            for (i in 0 until oldQuotes.length()) { val o = oldQuotes.getJSONObject(i); quotes[o.optString("code")] = o }
            val oldQuote = quotes[stockCode]
            val frequency = latest.optString("frequency")
            quotes[stockCode] = JSONObject().put("code", stockCode)
                .put("name", oldQuote?.optString("name")?.ifBlank { stockCode } ?: stockCode)
                .put("price", latest.optDouble("close"))
                .put("changePercent", oldQuote?.opt("changePercent") ?: JSONObject.NULL)
                .put("asOf", latest.optString("time"))
                .put("source", "Tushare Pro rt_min $frequency")
            val q = JSONArray()
            quotes.values.forEach { q.put(it) }
            prefs.edit().putString("manual_quotes", q.toString()).apply()
        }
        minuteSummary = "已缓存 ${kept.size} 条分钟线；本次新增/更新 ${rows.size} 条。"
    }

    fun persistRealtimeQuotes(rows: List<JSONObject>) {
        val oldQuotes = runCatching { JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val quotes = linkedMapOf<String, JSONObject>()
        for (i in 0 until oldQuotes.length()) {
            val o = oldQuotes.getJSONObject(i)
            quotes[o.optString("code")] = o
        }
        rows.forEach { row ->
            val stockCode = row.optString("code")
            val close = row.optDouble("close", Double.NaN)
            val preClose = row.optDouble("pre_close", Double.NaN)
            if (stockCode.isNotBlank() && !close.isNaN() && close > 0) {
                val old = quotes[stockCode]
                val change = if (!preClose.isNaN() && preClose > 0) (close / preClose - 1) * 100 else Double.NaN
                val out = JSONObject().put("code", stockCode)
                    .put("name", row.optString("name").ifBlank { old?.optString("name") ?: stockCode })
                    .put("price", close)
                    .put("changePercent", if (change.isNaN()) JSONObject.NULL else change)
                    .put("asOf", row.optString("trade_time").ifBlank { "盘中" })
                    .put("source", "Tushare Pro rt_k 实时日线")
                    .put("preClose", if (preClose.isNaN()) JSONObject.NULL else preClose)
                    .put("high", row.opt("high") ?: JSONObject.NULL)
                    .put("open", row.opt("open") ?: JSONObject.NULL)
                    .put("low", row.opt("low") ?: JSONObject.NULL)
                    .put("volume", row.opt("vol") ?: JSONObject.NULL)
                    .put("amount", row.opt("amount") ?: JSONObject.NULL)
                    .put("tradeCount", row.opt("num") ?: JSONObject.NULL)
                quotes[stockCode] = out
            }
        }
        val a = JSONArray()
        quotes.values.forEach { a.put(it) }
        prefs.edit().putString("manual_quotes", a.toString()).apply()
    }

    fun persistBars(stockCode: String, bars: List<TushareDailyBar>) {
        val oldBars = runCatching { JSONArray(prefs.getString("historical_bars", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val map = linkedMapOf<String, JSONObject>()
        for (i in 0 until oldBars.length()) {
            val o = oldBars.getJSONObject(i)
            map[o.optString("code") + "-" + o.optString("date")] = o
        }
        val fetchedAt = System.currentTimeMillis()
        bars.forEach { b ->
            map["$stockCode-${b.date}"] = JSONObject().put("code", stockCode).put("date", b.date)
                .put("open", b.open).put("high", b.high).put("low", b.low).put("close", b.close).put("volume", b.volume)
                .put("source", "Tushare Pro").put("sourceApi", "daily")
                .put("adjustment", "未复权").put("fetchedAt", fetchedAt)
        }
        val merged = JSONArray()
        map.values.sortedWith(compareBy<JSONObject> { it.optString("code") }.thenBy { it.optString("date") }).forEach { merged.put(it) }
        val oldManifest = runCatching { JSONObject(prefs.getString("daily_data_manifest", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val manifest = JSONObject().put("source", "Tushare Pro").put("sourceApi", "daily")
            .put("adjustment", "未复权").put("fetchedAt", fetchedAt)
            .put("rowsReceived", bars.size)
            .put("fromDate", bars.minOfOrNull { it.date } ?: "")
            .put("toDate", bars.maxOfOrNull { it.date } ?: "")
        oldManifest.put(stockCode, manifest)
        prefs.edit().putString("historical_bars", merged.toString())
            .putString("daily_data_manifest", oldManifest.toString()).apply()

        if (bars.isNotEmpty()) {
            val latest = bars.maxBy { it.date }
            val oldQuotes = runCatching { JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]") }.getOrDefault(JSONArray())
            val quotes = linkedMapOf<String, JSONObject>()
            for (i in 0 until oldQuotes.length()) {
                val o = oldQuotes.getJSONObject(i)
                quotes[o.optString("code")] = o
            }
            val old = quotes[stockCode]
            quotes[stockCode] = JSONObject().put("code", stockCode)
                .put("name", old?.optString("name")?.takeIf { !it.isNullOrBlank() } ?: stockCode)
                .put("price", latest.close).put("changePercent", latest.pctChange ?: JSONObject.NULL)
                .put("asOf", latest.date + " 收盘").put("source", "Tushare Pro 日线（盘后）")
            val quoteArray = JSONArray()
            quotes.values.forEach { quoteArray.put(it) }
            prefs.edit().putString("manual_quotes", quoteArray.toString()).apply()
        }
    }

    fun persistMarketBars(rows: Map<String, List<TushareDailyBar>>) {
        val oldBars = runCatching { JSONArray(prefs.getString("historical_bars", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val barMap = linkedMapOf<String, JSONObject>()
        for (i in 0 until oldBars.length()) { val o = oldBars.optJSONObject(i) ?: continue; barMap[o.optString("code") + "-" + o.optString("date")] = o }
        val fetchedAt = System.currentTimeMillis()
        rows.forEach { (stockCode, bars) -> bars.forEach { b ->
            barMap[stockCode + "-" + b.date] = JSONObject().put("code", stockCode).put("date", b.date)
                .put("open", b.open).put("high", b.high).put("low", b.low).put("close", b.close).put("volume", b.volume)
                .put("source", "Tushare Pro").put("sourceApi", "daily").put("adjustment", "未复权").put("fetchedAt", fetchedAt)
        } }
        val merged = JSONArray()
        barMap.values.sortedWith(compareBy<JSONObject> { it.optString("code") }.thenBy { it.optString("date") }).forEach { merged.put(it) }
        val manifest = runCatching { JSONObject(prefs.getString("daily_data_manifest", "{}") ?: "{}") }.getOrDefault(JSONObject())
        rows.forEach { (stockCode, bars) -> manifest.put(stockCode, JSONObject().put("source", "Tushare Pro").put("sourceApi", "daily")
            .put("adjustment", "未复权").put("fetchedAt", fetchedAt).put("rowsReceived", bars.size)
            .put("fromDate", bars.minOfOrNull { it.date } ?: "").put("toDate", bars.maxOfOrNull { it.date } ?: "")) }
        val quoteArray = runCatching { JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val quoteMap = linkedMapOf<String, JSONObject>()
        for (i in 0 until quoteArray.length()) { val o = quoteArray.optJSONObject(i) ?: continue; quoteMap[o.optString("code")] = o }
        rows.forEach { (stockCode, bars) ->
            val latest = bars.maxByOrNull { it.date } ?: return@forEach
            val old = quoteMap[stockCode]
            quoteMap[stockCode] = JSONObject().put("code", stockCode).put("name", old?.optString("name")?.takeIf { !it.isNullOrBlank() } ?: stockCode)
                .put("price", latest.close).put("changePercent", latest.pctChange ?: JSONObject.NULL)
                .put("asOf", latest.date + " 收盘").put("source", "Tushare Pro 全市场日线（盘后）")
        }
        val quotes = JSONArray(); quoteMap.values.forEach { quotes.put(it) }
        check(prefs.edit().putString("historical_bars", merged.toString()).putString("daily_data_manifest", manifest.toString())
            .putString("manual_quotes", quotes.toString()).commit()) { "本地存储失败，可能是历史数据量过大" }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Tushare Pro 日线接入", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("官方 HTTPS API · 用户自己的 Token · 直接从手机请求，不经过本应用服务器", color = Color(0xFF9EADBF), fontSize = 11.sp)
        OutlinedTextField(tokenInput, { tokenInput = it.trim() }, modifier = Modifier.fillMaxWidth(),
            label = { Text(if (tokenConfigured) "输入新 Token（已保存加密凭据）" else "Tushare Pro Token") },
            singleLine = true, visualTransformation = PasswordVisualTransformation())
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Button(onClick = {
                if (tokenInput.isBlank()) message = "请先输入 Token。"
                else runCatching {
                    securePrefs.edit().putString("token_enc", TushareTokenVault.encrypt(tokenInput)).apply()
                    tokenConfigured = true; tokenInput = ""; message = "Token 已使用 Android Keystore 加密保存在本机。"
                }.onFailure { message = "保存失败：${it.message}" }
            }, modifier = Modifier.weight(1f)) { Text("安全保存 Token") }
            OutlinedButton(onClick = {
                securePrefs.edit().remove("token_enc").apply()
                tokenInput = ""; tokenConfigured = false; message = "已清除本机保存的 Token。"
            }) { Text("清除") }
        }
        OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, modifier = Modifier.fillMaxWidth(), label = { Text("六位股票代码") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            OutlinedTextField(startDate, { startDate = it.filter(Char::isDigit).take(8) }, modifier = Modifier.weight(1f), label = { Text("开始日期 YYYYMMDD") }, singleLine = true)
            OutlinedTextField(endDate, { endDate = it.filter(Char::isDigit).take(8) }, modifier = Modifier.weight(1f), label = { Text("结束日期 YYYYMMDD") }, singleLine = true)
        }
        OutlinedTextField(batchCodes, { batchCodes = it.take(1000) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("批量日线股票代码（逗号分隔，默认自选股）") },
            supportingText = { Text("例如：600000,000001,300750。每批最多 10 只；每只股票单独请求，按接口频率限制依次执行。") })
        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            if (encrypted.isNullOrBlank()) message = "请先保存自己的 Tushare Token。"
            else {
                isLoading = true; message = "正在同步全量A股股票基础信息（需要相应积分权限）…"
                Thread {
                    val result = runCatching { TushareHttpClient.fetchStockBasic(TushareTokenVault.decrypt(encrypted)) }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { list ->
                            onStockMasterUpdated(list)
                            message = "股票基础信息同步成功：${list.size} 只上市股票。已合并到本地股票库。"
                        }.onFailure { message = "股票库同步失败：${it.message ?: "权限或网络错误"}" }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text("同步全量A股股票库（需 2000 积分）") }

        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            if (encrypted.isNullOrBlank()) message = "请先保存自己的 Tushare Token。"
            else if (!code.matches(Regex("\\d{6}")) || !startDate.matches(Regex("\\d{8}")) ||
                !endDate.matches(Regex("\\d{8}")) || startDate > endDate) {
                message = "请检查股票代码和日期范围。"
            } else {
                val requestedCode = code; val requestedStart = startDate; val requestedEnd = endDate
                isLoading = true; message = "正在获取单只股票财务指标（需要至少 2000 积分）…"
                Thread {
                    val result = runCatching {
                        TushareHttpClient.fetchFinancialIndicators(TushareTokenVault.decrypt(encrypted), requestedCode, requestedStart, requestedEnd)
                    }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { rows ->
                            if (rows.isEmpty()) message = "接口请求成功，但该股票/报告期没有返回财务指标。"
                            else {
                                persistFinancialIndicators(requestedCode, rows)
                                message = "已导入 ${rows.size} 条财务指标，可在“财务数据”页面查看。"
                            }
                        }.onFailure { message = "财务指标获取失败：${it.message ?: "权限或网络错误"}" }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text("获取财务指标（需至少 2000 积分）") }

        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            if (encrypted.isNullOrBlank()) {
                message = "请先保存自己的 Tushare Token。"
            } else if (!code.matches(Regex("\\d{6}")) || !startDate.matches(Regex("\\d{8}")) ||
                !endDate.matches(Regex("\\d{8}")) || startDate > endDate) {
                message = "请检查股票代码和日期范围。"
            } else {
                val requestedCode = code
                val requestedStart = startDate
                val requestedEnd = endDate
                isLoading = true; message = "正在请求 Tushare Pro 日线数据…"
                Thread {
                    val result = runCatching {
                        val token = TushareTokenVault.decrypt(encrypted)
                        TushareHttpClient.fetchDaily(token, requestedCode, requestedStart, requestedEnd)
                    }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { bars ->
                            if (bars.isEmpty()) message = "接口请求成功，但该代码/日期范围没有返回日线记录。"
                            else {
                                persistBars(requestedCode, bars)
                                message = "已导入 ${bars.size} 条日线数据，并更新最近收盘参考价。数据来源：Tushare Pro；非实时行情。"
                            }
                        }.onFailure { message = "请求失败：${it.message ?: "网络或权限错误"}" }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text(if (isLoading) "请求中…" else "获取日线并导入本地") }
        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            if (encrypted.isNullOrBlank()) message = "请先保存自己的 Tushare Token。"
            else if (!code.matches(Regex("\\d{6}"))) message = "请输入六位股票代码。"
            else {
                val requestedCode = code
                isLoading = true; message = "正在请求盘中实时日线…"
                Thread {
                    val result = runCatching {
                        TushareHttpClient.fetchRealtimeDaily(TushareTokenVault.decrypt(encrypted), requestedCode)
                    }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { rows ->
                            if (rows.isEmpty()) message = "接口请求成功，但当前没有返回盘中实时数据（可能非交易时段）。"
                            else {
                                persistRealtimeQuotes(rows)
                                message = "已更新 ${rows.size} 条盘中实时日线报价。价格时间以接口 trade_time 为准。"
                            }
                        }.onFailure { message = "实时日线请求失败：${it.message ?: "未开通权限或网络错误"}" }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text("获取盘中实时日线（需单独开通权限）") }

        Text("分钟频率（需单独开通 A股分钟RT）", color = Color(0xFF9EADBF), fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("1MIN", "5MIN", "15MIN", "30MIN", "60MIN").forEach { f ->
                FilterChip(selected = minuteFrequency == f, onClick = { minuteFrequency = f }, label = { Text(f) })
            }
        }
        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            if (encrypted.isNullOrBlank()) message = "请先保存自己的 Tushare Token。"
            else if (!code.matches(Regex("\\d{6}"))) message = "请输入六位股票代码。"
            else {
                val requestedCode = code
                val requestedFrequency = minuteFrequency
                isLoading = true; message = "正在请求实时分钟数据…"
                Thread {
                    val result = runCatching {
                        TushareHttpClient.fetchRealtimeMinutes(TushareTokenVault.decrypt(encrypted), requestedCode, requestedFrequency)
                    }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { rows ->
                            if (rows.isEmpty()) message = "接口请求成功，但当前没有返回已闭合分钟线（可能非交易时段）。"
                            else {
                                persistRealtimeMinutes(rows)
                                message = "分钟行情已更新：${rows.size} 条。"
                            }
                        }.onFailure { message = "分钟行情请求失败：${it.message ?: "未开通权限或网络错误"}" }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text("获取实时分钟行情（需单独开通权限）") }
        Text(minuteSummary, color = Color(0xFF9EADBF), fontSize = 10.sp)

        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            val codes = batchCodes.split(Regex("[,，;；\\s]+")).map { it.trim() }
                .filter { it.matches(Regex("\\d{6}")) }.distinct()
            if (encrypted.isNullOrBlank()) {
                message = "请先保存自己的 Tushare Token。"
            } else if (codes.isEmpty() || !startDate.matches(Regex("\\d{8}")) ||
                !endDate.matches(Regex("\\d{8}")) || startDate > endDate) {
                message = "请填写至少一个有效六位股票代码，并检查日期范围。"
            } else if (codes.size > 10) {
                message = "为控制请求频率和本地存储，每批最多同步 10 只股票。请分批执行。"
            } else {
                val requestedStart = startDate
                val requestedEnd = endDate
                isLoading = true
                message = "准备批量同步 " + codes.size + " 只股票…"
                Thread {
                    val tokenResult = runCatching { TushareTokenVault.decrypt(encrypted) }
                    val successes = mutableListOf<Pair<String, List<TushareDailyBar>>>()
                    val failures = mutableListOf<String>()
                    if (tokenResult.isFailure) {
                        failures += "Token 解密失败"
                    } else {
                        val token = tokenResult.getOrThrow()
                        codes.forEachIndexed { index, stockCode ->
                            val result = runCatching {
                                TushareHttpClient.fetchDaily(token, stockCode, requestedStart, requestedEnd)
                            }
                            result.onSuccess { rows ->
                                if (rows.isEmpty()) failures += stockCode + ": 无数据"
                                else successes += stockCode to rows
                            }.onFailure { failures += stockCode + ": " + (it.message ?: "请求失败") }
                            Handler(Looper.getMainLooper()).post {
                                message = "批量同步进度：" + (index + 1) + "/" + codes.size +
                                    " · 成功 " + successes.size + " · 异常 " + failures.size
                            }
                            if (index < codes.lastIndex) {
                                try { Thread.sleep(1300) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                            }
                        }
                    }
                    Handler(Looper.getMainLooper()).post {
                        successes.forEach { pair -> persistBars(pair.first, pair.second) }
                        val failureText = failures.take(3).joinToString("；")
                        message = "批量同步完成：成功 " + successes.size + "/" + codes.size +
                            " 只，导入 " + successes.sumOf { it.second.size } + " 条日线。" +
                            if (failures.isNotEmpty()) "异常：" + failureText else ""
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text("批量同步日线（按自选股列表）") }

        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            val requestedDate = endDate
            if (encrypted.isNullOrBlank()) message = "请先保存自己的 Tushare Token。" 
            else if (!requestedDate.matches(Regex("\\d{8}"))) message = "请在结束日期栏输入交易日 YYYYMMDD。"
            else {
                isLoading = true; message = "正在按交易日获取全市场A股日线…"
                Thread {
                    val result = runCatching {
                        val rows = TushareHttpClient.fetchMarketDaily(TushareTokenVault.decrypt(encrypted), requestedDate)
                        if (rows.isNotEmpty()) persistMarketBars(rows)
                        rows
                    }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { rows -> message = if (rows.isEmpty()) "该日期没有返回全市场日线；请确认是交易日及 daily 接口权限。" else "全市场日线同步成功：" + rows.size + " 只股票、" + rows.values.sumOf { it.size } + " 条记录，日期 " + requestedDate + "。" }
                            .onFailure { message = "全市场日线同步失败：" + (it.message ?: "权限、积分、网络或存储空间不足") }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text("按交易日同步全市场A股日线") }

        if (tokenConfigured) Text("Token 状态：已加密保存于本机 Android Keystore。", color = Color(0xFF55C2A5), fontSize = 10.sp)
        if (message.isNotBlank()) Text(message, color = if (message.startsWith("请求失败") || message.startsWith("保存失败")) Color(0xFFFFB36B) else Color(0xFF55C2A5), fontSize = 11.sp)
        Text("当前接入范围：支持单股/自选批量历史 daily，以及按交易日获取全市场A股日线快照；均为未复权数据，通常在交易日收盘后入库。全市场快照用于行业广度、市场状态与选股观察，不等于实时行情；多次同步会增加本地存储占用。", color = Color(0xFF9EADBF), fontSize = 10.sp)
        Text("权限与合规：非复权日线 120 积分起；全量股票基础信息与单只股票财务指标至少 2000 积分；全市场季度财务指标接口需 5000 积分，公告另需单独权限。服务协议为个人、非商业、不可转让许可；不得分享 Token 或转售/公开分发数据。请在 Tushare 官方账户核对当前权限和协议。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        Text("注意：盘中实时日线 rt_k 需单独开通“A股日线RT”权限（官方权限表列示 200 元/月）；分钟级 rt_min 另需“A股分钟RT”权限（官方列示 1000 元/月），本应用不会自动订购。仅在你主动点击时请求，不会后台自动刷新。", color = Color(0xFF9EADBF), fontSize = 10.sp)
    }
}
