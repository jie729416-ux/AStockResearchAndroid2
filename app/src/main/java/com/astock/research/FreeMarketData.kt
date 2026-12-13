package com.astock.research

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

internal data class FreeDailyBar(
    val date: String, val open: Double, val high: Double, val low: Double,
    val close: Double, val volume: Long, val pctChange: Double?
)

/** Public Eastmoney history endpoint; it is not a guaranteed official open API. */
internal object FreeEastMoneyClient {
    fun fetchDaily(code: String, begin: String, end: String): List<FreeDailyBar> {
        require(code.matches(Regex("\\d{6}"))) { "股票代码必须为六位数字" }
        val market = when {
            code.startsWith("6") || code.startsWith("9") -> "1"
            code.startsWith("0") || code.startsWith("2") || code.startsWith("3") -> "0"
            else -> throw IllegalArgumentException("免费行情接口暂不支持该交易所代码")
        }
        val params = linkedMapOf(
            "secid" to "$market.$code",
            "fields1" to "f1,f2,f3,f4,f5,f6",
            "fields2" to "f51,f52,f53,f54,f55,f56,f57,f58,f59,f60,f61",
            "klt" to "101", "fqt" to "0", "beg" to begin, "end" to end,
            "lmt" to "10000", "ut" to "fa5fd1943c7b386f172d6893dbbd1d0c",
            "_" to System.currentTimeMillis().toString()
        )
        val query = params.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
        val connection = (URL("https://push2his.eastmoney.com/api/qt/stock/kline/get?$query")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 25000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            setRequestProperty("Referer", "https://quote.eastmoney.com/")
            setRequestProperty("Accept", "application/json,text/plain,*/*")
        }
        try {
            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) connection.inputStream
                else connection.errorStream ?: throw IllegalStateException("行情服务器 HTTP $responseCode")
            val root = JSONObject(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            val data = root.optJSONObject("data")
                ?: throw IllegalStateException("免费行情源未返回数据，可能触发限流或接口调整")
            val klines = data.optJSONArray("klines") ?: return emptyList()
            val output = mutableListOf<FreeDailyBar>()
            for (i in 0 until klines.length()) {
                val fields = klines.optString(i).split(",")
                if (fields.size < 9) continue
                val date = fields[0].trim()
                val open = fields[1].toDoubleOrNull() ?: continue
                val close = fields[2].toDoubleOrNull() ?: continue
                val high = fields[3].toDoubleOrNull() ?: continue
                val low = fields[4].toDoubleOrNull() ?: continue
                val volume = (fields[5].toDoubleOrNull() ?: 0.0).toLong()
                val pct = fields[8].toDoubleOrNull()
                if (!date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) ||
                    open <= 0.0 || close <= 0.0 || high < maxOf(open, close) ||
                    low <= 0.0 || low > minOf(open, close) || volume < 0L) continue
                output += FreeDailyBar(date, open, high, low, close, volume, pct)
            }
            return output.distinctBy { it.date }.sortedBy { it.date }
        } finally {
            connection.disconnect()
        }
    }
}

internal object FreeMarketDataScheduler {
    private const val PERIODIC_NAME = "astock_free_daily_market_sync"
    private const val ONCE_NAME = "astock_free_daily_market_sync_once"

    fun ensureScheduled(context: Context) {
        val prefs = context.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val manager = WorkManager.getInstance(context)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val periodic = PeriodicWorkRequestBuilder<FreeMarketDataWorker>(
            24, TimeUnit.HOURS, 2, TimeUnit.HOURS
        ).setConstraints(constraints).build()
        manager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val last = maxOf(prefs.getLong("free_market_sync_success", 0L), prefs.getLong("free_market_sync_attempt", 0L))
        if (System.currentTimeMillis() - last >= TimeUnit.HOURS.toMillis(20)) {
            val once = OneTimeWorkRequestBuilder<FreeMarketDataWorker>().setConstraints(constraints).build()
            manager.enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.KEEP, once)
        }
        prefs.edit().putString("free_market_sync_schedule", "已启用：每日联网自动更新自选股日线").apply()
    }

    fun requestNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<FreeMarketDataWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.REPLACE, request)
    }
}

internal class FreeMarketDataWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val watch = prefs.getStringSet("watch", emptySet())?.toSet() ?: emptySet()
        val custom = prefs.getStringSet("custom_stocks", emptySet())?.mapNotNull { row ->
            row.split("\\t").firstOrNull()?.takeIf { it.matches(Regex("\\d{6}")) }
        } ?: emptyList()
        val codes = (watch + custom).filter { it.matches(Regex("\\d{6}")) }.distinct().sorted().take(80)
        if (codes.isEmpty()) {
            prefs.edit().putString("free_market_sync_status", "请先将股票加入自选，或在股票库添加自定义股票")
                .putLong("free_market_sync_attempt", System.currentTimeMillis()).apply()
            return Result.success()
        }

        val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }
        val isoFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }
        val today = dateFormat.format(Date())
        val fetchedAt = System.currentTimeMillis()
        var successCount = 0
        var rowsCount = 0
        var failedCount = 0
        var latestDate = ""
        var lastError = ""
        prefs.edit().putString("free_market_sync_status", "开始下载 " + codes.size + " 只自选/自定义股票日线")
            .putInt("free_market_sync_total", codes.size).putInt("free_market_sync_done", 0).apply()

        codes.forEachIndexed { index, code ->
            try {
                val existing = JSONArray(HistoricalBarStore.from(applicationContext).readCodeJson(code, prefs))
                var latestExisting = ""
                for (i in 0 until existing.length()) {
                    val d = existing.optJSONObject(i)?.optString("date").orEmpty()
                    if (d > latestExisting) latestExisting = d
                }
                val begin = if (latestExisting.isBlank()) {
                    val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
                    cal.add(Calendar.YEAR, -5)
                    dateFormat.format(cal.time)
                } else {
                    val parsed = isoFormat.parse(latestExisting)
                    val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
                    if (parsed != null) cal.time = parsed
                    cal.add(Calendar.DAY_OF_YEAR, -7)
                    dateFormat.format(cal.time)
                }
                val bars = FreeEastMoneyClient.fetchDaily(code, begin, today)
                if (bars.isNotEmpty()) {
                    val incoming = JSONArray()
                    bars.forEach { bar ->
                        incoming.put(JSONObject()
                            .put("code", code).put("date", bar.date)
                            .put("open", bar.open).put("high", bar.high).put("low", bar.low)
                            .put("close", bar.close).put("volume", bar.volume)
                            .put("pctChange", bar.pctChange ?: JSONObject.NULL)
                            .put("source", "东方财富公开历史K线").put("sourceApi", "Eastmoney kline")
                            .put("adjustment", "未复权").put("fetchedAt", fetchedAt))
                    }
                    HistoricalBarStore.from(applicationContext).upsertJson(incoming.toString(), prefs)
                    successCount++
                    rowsCount += bars.size
                    latestDate = maxOf(latestDate, bars.last().date)
                }
            } catch (e: Exception) {
                failedCount++
                lastError = (e.message ?: "未知错误").take(140)
            }
            prefs.edit()
                .putInt("free_market_sync_done", index + 1)
                .putString("free_market_sync_status", "免费行情下载中：" + (index + 1) + "/" + codes.size +
                    "，成功 " + successCount + "，失败 " + failedCount)
                .apply()
            if (index < codes.lastIndex) {
                try { Thread.sleep(350) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return Result.retry()
                }
            }
        }

        val status = when {
            successCount == 0 && failedCount > 0 -> "免费行情下载失败：" + lastError
            successCount == 0 -> "本次没有返回日线，可能是休市日或数据源暂不可用"
            failedCount > 0 -> "部分完成：成功 " + successCount + " 只、失败 " + failedCount + " 只；最后错误：" + lastError
            else -> "下载成功：" + successCount + " 只股票、" + rowsCount + " 条日线"
        }
        val editor = prefs.edit()
            .putString("free_market_sync_status", status)
            .putLong("free_market_sync_attempt", fetchedAt)
            .putInt("free_market_sync_success_count", successCount)
            .putInt("free_market_sync_failed_count", failedCount)
            .putInt("free_market_sync_rows", rowsCount)
            .putString("free_market_sync_latest_date", latestDate)
        if (successCount > 0) editor.putLong("free_market_sync_success", fetchedAt)
        editor.commit()
        return if (successCount == 0 && failedCount > 0) Result.retry() else Result.success()
    }
}

@Composable
internal fun FreeMarketDataScreen(context: Context, prefs: android.content.SharedPreferences) {
    var refresh by remember { mutableIntStateOf(0) }
    val status = remember(refresh) { prefs.getString("free_market_sync_status", "尚未同步") ?: "尚未同步" }
    val lastDate = remember(refresh) { prefs.getString("free_market_sync_latest_date", "") ?: "" }
    val lastSuccess = remember(refresh) { prefs.getLong("free_market_sync_success", 0L) }
    val total = remember(refresh) { prefs.getInt("free_market_sync_total", 0) }
    val done = remember(refresh) { prefs.getInt("free_market_sync_done", 0) }
    val rows = remember(refresh) { prefs.getInt("free_market_sync_rows", 0) }
    val lastTime = if (lastSuccess > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(lastSuccess)) else "暂无"
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("免费行情自动下载", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Text("不需要 Tushare Token 或付费会员。数据直接从公开行情接口下载，并写入本机 SQLite。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        Button(onClick = { FreeMarketDataScheduler.requestNow(context); refresh++ }, modifier = Modifier.fillMaxWidth()) {
            Text("立即下载自选股近5年日线")
        }
        OutlinedButton(onClick = { FreeMarketDataScheduler.ensureScheduled(context); refresh++ }, modifier = Modifier.fillMaxWidth()) {
            Text("启用每日自动更新")
        }
        OutlinedButton(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("刷新同步状态") }
        Text("同步状态：" + status, color = Color(0xFF55C2A5), fontWeight = FontWeight.Medium, fontSize = 13.sp)
        Text("进度：" + done + " / " + total + " · 本次写入/更新 " + rows + " 条", color = Color.White, fontSize = 12.sp)
        Text("最新行情日期：" + (lastDate.ifBlank { "暂无" }) + " · 最近成功：" + lastTime, color = Color(0xFF9EADBF), fontSize = 11.sp)
        Text("下载范围：当前自选股 + 自定义股票，最多每次80只。首次下载近5年日线；已有数据时从最新日期前7天补齐并更新。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Text("数据口径：东方财富公开历史K线接口，未复权日线；成交量单位为手。该接口并非稳定承诺的官方开放API，可能限流、调整或暂时不可用。此功能不下载全市场所有股票，也不提供秒级实时行情。", color = Color(0xFFFFB36B), fontSize = 11.sp)
        Text("提示：先到“自选”页面把需要跟踪的股票加入自选，再执行下载。手机需联网；Android 可能延迟后台任务。", color = Color(0xFF9EADBF), fontSize = 11.sp)
    }
}
