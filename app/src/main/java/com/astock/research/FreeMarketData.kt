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
    private fun fetchListPage(query: String): JSONObject {
        var lastError: Exception? = null
        for (host in listOf("82.push2.eastmoney.com", "push2.eastmoney.com")) {
            val connection = (URL("https://$host/api/qt/clist/get?$query")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 12000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                setRequestProperty("Referer", "https://quote.eastmoney.com/")
                setRequestProperty("Accept", "application/json,text/plain,*/*")
            }
            try {
                val status = connection.responseCode
                if (status !in 200..299) throw IllegalStateException("HTTP $status")
                val root = JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                val rc = root.optInt("rc", -1)
                if (rc != 0) throw IllegalStateException("接口返回 rc=$rc")
                if (root.optJSONObject("data") == null) throw IllegalStateException("响应缺少 data")
                return root
            } catch (e: Exception) {
                lastError = IllegalStateException("$host：" + (e.message ?: e.javaClass.simpleName), e)
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("证券列表主备地址均失败：" + (lastError?.message ?: "未知网络错误"), lastError)
    }

    fun fetchAllAShares(): List<Pair<String, String>> {
        val fs = "m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23,m:0+t:81+s:2048"
        val output = linkedMapOf<String, String>()
        var page = 1
        var expected = Int.MAX_VALUE
        while (output.size < expected && page <= 200) {
            val params = linkedMapOf(
                "pn" to page.toString(), "pz" to "100", "po" to "1", "np" to "1",
                "fltt" to "2", "invt" to "2", "fid" to "f12", "fs" to fs,
                "ut" to "bd1d9ddb04089700cf9c27f6f7426281",
                "fields" to "f12,f13,f14", "_" to System.currentTimeMillis().toString()
            )
            val query = params.entries.joinToString("&") {
                URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
            }
            val root = fetchListPage(query)
            val data = root.optJSONObject("data") ?: throw IllegalStateException("证券列表未返回 data")
            expected = data.optInt("total", 0)
            val diff = data.optJSONArray("diff") ?: JSONArray()
            for (i in 0 until diff.length()) {
                val row = diff.optJSONObject(i) ?: continue
                val code = row.optString("f12")
                val name = row.optString("f14")
                if (code.matches(Regex("\\d{6}")) && name.isNotBlank()) output[code] = name
            }
            if (diff.length() == 0 || output.size >= expected) break
            page++
            if (page <= 200) Thread.sleep(600)
        }
        if (output.isEmpty()) throw IllegalStateException("免费证券列表为空，可能被限流或接口变更")
        if (expected != Int.MAX_VALUE && output.size < expected) {
            throw IllegalStateException("证券列表分页不完整：已获取 ${output.size}/$expected，只保存完整清单后才开始下载")
        }
        return output.entries.map { it.key to it.value }.sortedBy { it.first }
    }

    fun fetchDaily(code: String, begin: String, end: String): List<FreeDailyBar> {
        require(code.matches(Regex("\\d{6}"))) { "股票代码必须为六位数字" }
        val market = when {
            code.startsWith("920") -> "0"
            code.startsWith("6") || code.startsWith("9") -> "1"
            code.startsWith("0") || code.startsWith("2") || code.startsWith("3") || code.startsWith("4") || code.startsWith("8") -> "0"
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
            connectTimeout = 8000
            readTimeout = 12000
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
    internal const val CONTINUE_NAME = "astock_free_full_market_continue"

    fun ensureScheduled(context: Context) {
        val prefs = context.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val manager = WorkManager.getInstance(context)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val periodic = PeriodicWorkRequestBuilder<FreeMarketDataWorker>(24, TimeUnit.HOURS, 2, TimeUnit.HOURS)
            .setConstraints(constraints).build()
        manager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val last = maxOf(prefs.getLong("free_market_sync_success", 0L), prefs.getLong("free_market_sync_attempt", 0L))
        if (System.currentTimeMillis() - last >= TimeUnit.HOURS.toMillis(20)) {
            val once = OneTimeWorkRequestBuilder<FreeMarketDataWorker>().setConstraints(constraints).build()
            manager.enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.KEEP, once)
        }
        prefs.edit().putString("free_market_sync_schedule", "已启用：每日联网自动更新").apply()
    }

    fun requestNow(context: Context) {
        context.getSharedPreferences("astock_local", Context.MODE_PRIVATE).edit()
            .putBoolean("free_market_full_enabled", false).apply()
        WorkManager.getInstance(context).cancelUniqueWork(CONTINUE_NAME)
        val request = OneTimeWorkRequestBuilder<FreeMarketDataWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun startFullMarket(context: Context) {
        val prefs = context.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("free_market_full_enabled", true)
            .putString("free_market_sync_status", "正在准备全市场证券列表")
            .putString("free_market_full_last_error", "").apply()
        val request = OneTimeWorkRequestBuilder<FreeMarketDataWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(ONCE_NAME)
        manager.cancelUniqueWork(CONTINUE_NAME)
        prefs.edit().putString("free_market_sync_status", "已重新提交全市场任务，等待联网执行").apply()
        manager.enqueueUniqueWork(CONTINUE_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun retryFullMarket(context: Context) {
        val prefs = context.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("free_market_full_enabled", true)
            .putString("free_market_sync_status", "正在重新连接行情源并获取证券列表")
            .putString("free_market_full_last_error", "").apply()
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(ONCE_NAME)
        manager.cancelUniqueWork(CONTINUE_NAME)
        val request = OneTimeWorkRequestBuilder<FreeMarketDataWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        manager.enqueueUniqueWork(CONTINUE_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun pauseFullMarket(context: Context) {
        context.getSharedPreferences("astock_local", Context.MODE_PRIVATE).edit()
            .putBoolean("free_market_full_enabled", false)
            .putString("free_market_sync_status", "全市场下载已暂停；进度已保留").apply()
        WorkManager.getInstance(context).cancelUniqueWork(CONTINUE_NAME)
        WorkManager.getInstance(context).cancelUniqueWork(ONCE_NAME)
    }

    fun enqueueContinuation(context: Context) {
        val request = OneTimeWorkRequestBuilder<FreeMarketDataWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniqueWork(CONTINUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

internal class FreeMarketDataWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    companion object { private val WORK_LOCK = Any(); private const val BATCH_SIZE = 10 }

    override fun doWork(): Result = synchronized(WORK_LOCK) {
        val prefs = applicationContext.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val fullMode = prefs.getBoolean("free_market_full_enabled", false)
        if (fullMode) runFullMarket(prefs) else runWatchlist(prefs)
    }

    private fun runFullMarket(prefs: android.content.SharedPreferences): Result {
        if (!prefs.getBoolean("free_market_full_enabled", false)) return Result.success()
        val now = System.currentTimeMillis()
        val completedAt = prefs.getLong("free_market_full_cycle_complete", 0L)
        if (inputData.getBoolean("periodic", false).not() &&
            prefs.getInt("free_market_full_index", 0) == 0 &&
            completedAt > 0L && now - completedAt < TimeUnit.HOURS.toMillis(20) &&
            prefs.getString("free_market_sync_status", "").orEmpty().contains("全市场本轮完成")) {
            return Result.success()
        }
        if (completedAt > 0L && now - completedAt >= TimeUnit.HOURS.toMillis(20) &&
            prefs.getInt("free_market_full_index", 0) == 0) {
            prefs.edit().putInt("free_market_full_success_count", 0).putInt("free_market_full_rows", 0)
                .putString("free_market_full_latest_date", "").putString("free_market_full_failed_codes", "[]")
                .putInt("free_market_full_retry_round", 0).putBoolean("free_market_full_retry_mode", false).commit()
        }
        try {
            var codesJson = prefs.getString("free_market_full_codes", null)
            val universeUpdatedAt = prefs.getLong("free_market_universe_updated_at", 0L)
            if (!codesJson.isNullOrBlank() && prefs.getInt("free_market_full_index", 0) == 0 &&
                universeUpdatedAt > 0L && now - universeUpdatedAt >= TimeUnit.DAYS.toMillis(7)) {
                val refreshed = FreeEastMoneyClient.fetchAllAShares()
                val refreshedArray = JSONArray().also { arr -> refreshed.forEach { (code, name) ->
                    arr.put(JSONObject().put("code", code).put("name", name))
                } }
                codesJson = refreshedArray.toString()
                prefs.edit().putString("free_market_universe_json", codesJson)
                    .putLong("free_market_universe_updated_at", now).putInt("free_market_universe_count", refreshedArray.length())
                    .putString("free_market_full_codes", codesJson).putInt("free_market_full_total", refreshedArray.length())
                    .putInt("free_market_full_done", 0).putString("free_market_full_failed_codes", "[]")
                    .putInt("free_market_full_success_count", 0).putInt("free_market_full_rows", 0)
                    .putString("free_market_full_latest_date", "").putString("free_market_full_last_error", "").commit()
            }
            if (codesJson.isNullOrBlank()) {
                val cached = prefs.getString("free_market_universe_json", null)
                val cachedAt = prefs.getLong("free_market_universe_updated_at", 0L)
                val universe = if (!cached.isNullOrBlank() && now - cachedAt < TimeUnit.DAYS.toMillis(7)) {
                    JSONArray(cached)
                } else {
                    val listed = FreeEastMoneyClient.fetchAllAShares()
                    JSONArray().also { arr -> listed.forEach { (code, name) ->
                        arr.put(JSONObject().put("code", code).put("name", name))
                    } }.also { arr ->
                        prefs.edit().putString("free_market_universe_json", arr.toString())
                            .putLong("free_market_universe_updated_at", now)
                            .putInt("free_market_universe_count", arr.length()).commit()
                    }
                }
                codesJson = universe.toString()
                prefs.edit().putString("free_market_full_codes", codesJson).putInt("free_market_full_index", 0)
                    .putInt("free_market_full_total", JSONArray(codesJson).length())
                    .putInt("free_market_full_done", 0).putString("free_market_full_failed_codes", "[]")
                    .putInt("free_market_full_retry_round", 0).putBoolean("free_market_full_retry_mode", false)
                    .putInt("free_market_full_success_count", 0).putInt("free_market_full_rows", 0)
                    .putString("free_market_full_latest_date", "").commit()
            }
            val codes = JSONArray(codesJson ?: "[]")
            val index = prefs.getInt("free_market_full_index", 0).coerceIn(0, codes.length())
            if (index >= codes.length()) return finishFullMarket(prefs, codes)
            val end = minOf(index + BATCH_SIZE, codes.length())
            val failed = JSONArray(prefs.getString("free_market_full_failed_codes", "[]") ?: "[]")
            val failedSet = (0 until failed.length()).mapNotNull { failed.optString(it).takeIf(String::isNotBlank) }.toMutableSet()
            var success = prefs.getInt("free_market_full_success_count", 0)
            var rowsWritten = prefs.getInt("free_market_full_rows", 0)
            var lastError = prefs.getString("free_market_full_last_error", "").orEmpty()
            val store = HistoricalBarStore.from(applicationContext)
            for (i in index until end) {
                if (!prefs.getBoolean("free_market_full_enabled", false)) return Result.success()
                val code = codes.optJSONObject(i)?.optString("code").orEmpty()
                try {
                    require(code.matches(Regex("\\d{6}"))) { "无效股票代码" }
                    val existing = JSONArray(store.readCodeJson(code, prefs))
                    var latest = ""
                    for (j in 0 until existing.length()) {
                        val date = existing.optJSONObject(j)?.optString("date").orEmpty()
                        if (date > latest) latest = date
                    }
                    val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
                    val isoFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
                    val begin = if (latest.isBlank()) {
                        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
                        cal.add(Calendar.YEAR, -1)
                        dateFormat.format(cal.time)
                    } else {
                        val parsed = isoFormat.parse(latest)
                        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
                        if (parsed != null) cal.time = parsed
                        cal.add(Calendar.DAY_OF_YEAR, -7)
                        dateFormat.format(cal.time)
                    }
                    val bars = FreeEastMoneyClient.fetchDaily(code, begin, dateFormat.format(Date()))
                    if (bars.isEmpty()) throw IllegalStateException("接口未返回日线")
                    val fetchedAt = System.currentTimeMillis()
                    val incoming = JSONArray()
                    bars.forEach { bar ->
                        incoming.put(JSONObject().put("code", code).put("date", bar.date)
                            .put("open", bar.open).put("high", bar.high).put("low", bar.low)
                            .put("close", bar.close).put("volume", bar.volume)
                            .put("pctChange", bar.pctChange ?: JSONObject.NULL)
                            .put("source", "东方财富公开历史K线").put("sourceApi", "Eastmoney kline")
                            .put("adjustment", "未复权").put("fetchedAt", fetchedAt))
                    }
                    store.upsertJson(incoming.toString(), prefs)
                    success++
                    rowsWritten += bars.size
                    prefs.edit().putString("free_market_full_latest_date", maxOf(prefs.getString("free_market_full_latest_date", "") ?: "", bars.last().date)).apply()
                    failedSet.remove(code)
                } catch (e: Exception) {
                    failedSet.add(code)
                    lastError = (e.message ?: "未知错误").take(140)
                }
                prefs.edit().putInt("free_market_full_index", i + 1)
                    .putInt("free_market_full_done", i + 1).putInt("free_market_full_success_count", success)
                    .putInt("free_market_full_rows", rowsWritten).putInt("free_market_sync_failed_count", failedSet.size)
                    .putInt("free_market_sync_success_count", success)
                    .putString("free_market_full_failed_codes", JSONArray(failedSet.toList()).toString())
                    .putString("free_market_full_last_error", lastError)
                    .putString("free_market_sync_status", "全市场下载中：${i + 1}/${codes.length()}，成功 $success，待重试 ${failedSet.size}")
                    .putLong("free_market_sync_attempt", System.currentTimeMillis()).apply()
                if (i < end - 1) Thread.sleep(350)
            }
            if (end < codes.length()) {
                FreeMarketDataScheduler.enqueueContinuation(applicationContext)
                return Result.success()
            }
            return finishFullMarket(prefs, codes)
        } catch (e: Exception) {
            prefs.edit().putString("free_market_sync_status", "全市场下载暂停：${(e.message ?: "数据源异常").take(140)}")
                .putString("free_market_full_last_error", (e.message ?: "未知错误").take(140)).apply()
            return Result.retry()
        }
    }

    private fun finishFullMarket(prefs: android.content.SharedPreferences, currentCodes: JSONArray): Result {
        val failed = JSONArray(prefs.getString("free_market_full_failed_codes", "[]") ?: "[]")
        val retryRound = prefs.getInt("free_market_full_retry_round", 0)
        val retryMode = prefs.getBoolean("free_market_full_retry_mode", false)
        if (failed.length() > 0 && retryRound < 2) {
            prefs.edit().putString("free_market_full_codes", failed.toString()).putInt("free_market_full_index", 0)
                .putInt("free_market_full_total", failed.length()).putInt("free_market_full_done", 0)
                .putString("free_market_full_failed_codes", "[]").putInt("free_market_full_retry_round", retryRound + 1)
                .putBoolean("free_market_full_retry_mode", true)
                .putString("free_market_sync_status", "全市场首轮完成，开始第 ${retryRound + 1} 轮失败重试：${failed.length()} 只").commit()
            FreeMarketDataScheduler.enqueueContinuation(applicationContext)
            return Result.success()
        }
        val universe = prefs.getString("free_market_universe_json", currentCodes.toString()) ?: currentCodes.toString()
        val coverage = HistoricalBarStore.from(applicationContext).coverageSummary(prefs)
        val total = prefs.getInt("free_market_universe_count", currentCodes.length())
        val success = prefs.getInt("free_market_full_success_count", 0)
        val rows = prefs.getInt("free_market_full_rows", 0)
        val failedCount = failed.length()
        val latestDate = prefs.getString("free_market_full_latest_date", "") ?: ""
        prefs.edit().putString("free_market_full_codes", universe).putInt("free_market_full_index", 0)
            .putInt("free_market_full_done", total).putBoolean("free_market_full_retry_mode", false)
            .putInt("free_market_full_retry_round", 0).putLong("free_market_full_cycle_complete", System.currentTimeMillis())
            .putString("free_market_sync_status", "全市场本轮完成：证券列表 $total 只；本轮成功 $success 只；失败待下轮补齐 $failedCount 只")
            .putInt("free_market_sync_success_count", success).putInt("free_market_sync_failed_count", failedCount)
            .putInt("free_market_sync_rows", rows).putString("free_market_coverage", coverage).putString("free_market_sync_latest_date", latestDate).putLong("free_market_sync_success", System.currentTimeMillis()).commit()
        return Result.success()
    }

    private fun runWatchlist(prefs: android.content.SharedPreferences): Result {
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
        val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
        val isoFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
        var success = 0
        var rows = 0
        var failed = 0
        var lastError = ""
        codes.forEachIndexed { index, code ->
            try {
                val store = HistoricalBarStore.from(applicationContext)
                val existing = JSONArray(store.readCodeJson(code, prefs))
                val latest = (0 until existing.length()).mapNotNull { existing.optJSONObject(it)?.optString("date") }.maxOrNull().orEmpty()
                val begin = if (latest.isBlank()) {
                    Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA).apply { add(Calendar.YEAR, -5) }.let(dateFormat::format)
                } else {
                    Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA).apply {
                        isoFormat.parse(latest)?.let { time = it }; add(Calendar.DAY_OF_YEAR, -7)
                    }.let(dateFormat::format)
                }
                val bars = FreeEastMoneyClient.fetchDaily(code, begin, dateFormat.format(Date()))
                if (bars.isEmpty()) throw IllegalStateException("接口未返回日线")
                val incoming = JSONArray()
                bars.forEach { b -> incoming.put(JSONObject().put("code", code).put("date", b.date).put("open", b.open)
                    .put("high", b.high).put("low", b.low).put("close", b.close).put("volume", b.volume)
                    .put("pctChange", b.pctChange ?: JSONObject.NULL).put("source", "东方财富公开历史K线")
                    .put("sourceApi", "Eastmoney kline").put("adjustment", "未复权").put("fetchedAt", System.currentTimeMillis())) }
                store.upsertJson(incoming.toString(), prefs)
                success++; rows += bars.size
            } catch (e: Exception) { failed++; lastError = (e.message ?: "未知错误").take(140) }
            prefs.edit().putInt("free_market_sync_done", index + 1).putInt("free_market_sync_total", codes.size)
                .putString("free_market_sync_status", "自选股下载中：${index + 1}/${codes.size}，成功 $success，失败 $failed").apply()
            if (index < codes.lastIndex) Thread.sleep(350)
        }
        prefs.edit().putString("free_market_sync_status", if (failed == 0) "自选股下载成功：$success 只、$rows 条日线" else "自选股部分完成：成功 $success 只、失败 $failed 只；$lastError")
            .putLong("free_market_sync_attempt", System.currentTimeMillis())
            .putLong(if (success > 0) "free_market_sync_success" else "free_market_sync_attempt", System.currentTimeMillis())
            .putInt("free_market_sync_success_count", success).putInt("free_market_sync_failed_count", failed)
            .putInt("free_market_sync_rows", rows).commit()
        return if (success == 0 && failed > 0) Result.retry() else Result.success()
    }
}

@Composable
internal fun FreeMarketDataScreen(context: Context, prefs: android.content.SharedPreferences) {
    var refresh by remember { mutableIntStateOf(0) }
    val status = remember(refresh) { prefs.getString("free_market_sync_status", "尚未同步") ?: "尚未同步" }
    val lastDate = remember(refresh) { prefs.getString("free_market_sync_latest_date", "").orEmpty().ifBlank { prefs.getString("free_market_full_latest_date", "").orEmpty() } }
    val lastSuccess = remember(refresh) { prefs.getLong("free_market_sync_success", 0L) }
    val total = remember(refresh) { prefs.getInt("free_market_full_total", prefs.getInt("free_market_sync_total", 0)) }
    val done = remember(refresh) { prefs.getInt("free_market_full_done", prefs.getInt("free_market_sync_done", 0)) }
    val fullEnabled = remember(refresh) { prefs.getBoolean("free_market_full_enabled", false) }
    val universeCount = remember(refresh) { prefs.getInt("free_market_universe_count", 0) }
    val success = remember(refresh) { prefs.getInt("free_market_sync_success_count", 0) }
    val failed = remember(refresh) { prefs.getInt("free_market_sync_failed_count", 0) }
    val rows = remember(refresh) { prefs.getInt("free_market_full_rows", prefs.getInt("free_market_sync_rows", 0)) }
    val coverage = remember(refresh) { runCatching { HistoricalBarStore.from(context).coverageSummary(prefs, universeCount) }.getOrDefault("本地数据统计暂不可用") }
    val lastTime = if (lastSuccess > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(lastSuccess)) else "暂无"
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("免费行情自动下载", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Text("公开行情接口，无需 Tushare Token 或会员。数据下载后写入本机 SQLite。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        Button(onClick = { FreeMarketDataScheduler.startFullMarket(context); refresh++ }, modifier = Modifier.fillMaxWidth()) {
            Text(if (fullEnabled) "继续全市场下载" else "启动全市场日线下载")
        }
        OutlinedButton(onClick = { FreeMarketDataScheduler.pauseFullMarket(context); refresh++ }, modifier = Modifier.fillMaxWidth()) {
            Text("暂停全市场下载（保留进度）")
        }
        OutlinedButton(onClick = { FreeMarketDataScheduler.requestNow(context); refresh++ }, modifier = Modifier.fillMaxWidth()) {
            Text("仅同步自选股")
        }
        OutlinedButton(onClick = { FreeMarketDataScheduler.retryFullMarket(context); refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("重新连接并重试证券列表") }
        OutlinedButton(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("仅刷新本地状态与覆盖率") }
        Text("同步状态：$status", color = Color(0xFF55C2A5), fontWeight = FontWeight.Medium, fontSize = 13.sp)
        val lastError = remember(refresh) { prefs.getString("free_market_full_last_error", "").orEmpty() }
        if (lastError.isNotBlank()) Text("最近错误：$lastError", color = Color(0xFFFFB36B), fontSize = 12.sp)
        Text("证券列表：$universeCount 只 · 当前批次进度：$done / $total", color = Color.White, fontSize = 12.sp)
        Text("本轮成功：$success 只 · 失败待重试：$failed 只 · 写入/更新：$rows 条日线", color = Color.White, fontSize = 12.sp)
        Text("本地覆盖率：$coverage", color = Color(0xFF9EADBF), fontSize = 12.sp)
        Text("最新行情日期：${lastDate.ifBlank { "暂无" }} · 最近成功：$lastTime", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Text("全市场范围：沪深主板、创业板、科创板及北交所可识别证券。分批每次10只，自动续接；首次每只下载近1年未复权日线，已有数据时从最新日期前7天重叠补齐。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Text("说明：东方财富公开接口不是稳定承诺的官方开放 API，可能限流、调整或暂时不可用；失败证券会进入最多2轮自动重试。后台任务受 Android 调度与网络状态影响。", color = Color(0xFFFFB36B), fontSize = 11.sp)
    }
}
