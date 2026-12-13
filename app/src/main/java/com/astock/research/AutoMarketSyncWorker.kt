package com.astock.research

import android.content.Context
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Schedules a daily, network-constrained refresh after the user has configured
 * their own Tushare credential. WorkManager may defer execution under Android
 * background and battery policies; this is not a real-time feed.
 */
internal object AutoMarketSyncScheduler {
    private const val PERIODIC_NAME = "astock_auto_market_daily_sync"
    private const val ONCE_NAME = "astock_auto_market_initial_sync"

    private fun constraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun ensureScheduled(context: Context) {
        val prefs = context.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val secure = context.getSharedPreferences("secure_tushare", Context.MODE_PRIVATE)
        if (secure.getString("token_enc", null).isNullOrBlank()) return

        val manager = WorkManager.getInstance(context)
        val periodic = PeriodicWorkRequestBuilder<AutoMarketSyncWorker>(24, TimeUnit.HOURS, 2, TimeUnit.HOURS)
            .setConstraints(constraints())
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, periodic)

        val lastSuccess = prefs.getLong("auto_market_sync_success", 0L)
        if (System.currentTimeMillis() - lastSuccess >= TimeUnit.HOURS.toMillis(18)) {
            val once = OneTimeWorkRequestBuilder<AutoMarketSyncWorker>()
                .setConstraints(constraints())
                .build()
            manager.enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.KEEP, once)
        }
        prefs.edit().putString("auto_market_sync_schedule", "已启用：每日自动更新（联网且系统允许时）").apply()
    }

    fun cancel(context: Context) {
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(ONCE_NAME)
        manager.cancelUniqueWork(PERIODIC_NAME)
        context.getSharedPreferences("astock_local", Context.MODE_PRIVATE).edit()
            .putString("auto_market_sync_schedule", "自动更新已关闭：未配置 Token").apply()
    }
}

internal class AutoMarketSyncWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val secure = applicationContext.getSharedPreferences("secure_tushare", Context.MODE_PRIVATE)
        val encrypted = secure.getString("token_enc", null)
        if (encrypted.isNullOrBlank()) {
            prefs.edit().putString("auto_market_sync_status", "未配置 Tushare Token").apply()
            return Result.failure()
        }

        prefs.edit()
            .putString("auto_market_sync_status", "正在后台更新全市场日线")
            .putLong("auto_market_sync_attempt", System.currentTimeMillis())
            .apply()

        return try {
            val token = TushareTokenVault.decrypt(encrypted)

            // Refresh the listed-stock master weekly; never replace a valid snapshot with an empty response.
            val lastMasterSync = prefs.getLong("auto_stock_master_sync_success", 0L)
            if (System.currentTimeMillis() - lastMasterSync >= TimeUnit.DAYS.toMillis(7)) {
                prefs.edit().putString("auto_stock_master_sync_status", "正在自动更新证券主数据").apply()
                val stockResult = runCatching { TushareHttpClient.fetchStockBasic(token) }
                val stocks = stockResult.getOrDefault(emptyList())
                if (stocks.isNotEmpty()) {
                    val master = JSONArray()
                    stocks.forEach { stock ->
                        master.put(JSONObject()
                            .put("code", stock.code).put("name", stock.name)
                            .put("industry", stock.sector).put("market", stock.market)
                            .put("exchange", stock.exchange).put("list_date", stock.listDate)
                            .put("ts_code", stock.tsCode).put("source", "Tushare Pro stock_basic")
                            .put("synced_at", System.currentTimeMillis()))
                    }
                    check(prefs.edit()
                        .putString("stock_master_metadata", master.toString())
                        .putLong("auto_stock_master_sync_success", System.currentTimeMillis())
                        .putString("auto_stock_master_sync_status", "证券主数据自动更新成功")
                        .putInt("auto_stock_master_sync_count", stocks.size)
                        .commit()) { "证券主数据保存失败" }
                } else {
                    val reason = stockResult.exceptionOrNull()?.message ?: "接口未返回有效记录"
                    prefs.edit().putString("auto_stock_master_sync_status", "证券主数据更新未成功，保留上次数据：${reason.take(120)}").apply()
                }
                Thread.sleep(350)
            }

            val formatter = SimpleDateFormat("yyyyMMdd", Locale.CHINA).apply {
                timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            }
            val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
            // Do not request today's unfinished daily bar before the normal close.
            if (calendar.get(Calendar.HOUR_OF_DAY) < 16) calendar.add(Calendar.DAY_OF_YEAR, -1)

            val mergedRows = linkedMapOf<String, TushareDailyBar>()
            var requestCount = 0
            var latestTradeDate = ""
            var daysChecked = 0
            while (daysChecked < 14) {
                val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
                if (dayOfWeek != Calendar.SATURDAY && dayOfWeek != Calendar.SUNDAY) {
                    val tradeDate = formatter.format(calendar.time)
                    val rows = TushareHttpClient.fetchMarketDaily(token, tradeDate)
                    requestCount++
                    rows.forEach { (code, bars) ->
                        bars.forEach { bar -> mergedRows["$code-${bar.date}"] = bar }
                    }
                    if (rows.isNotEmpty()) {
                        latestTradeDate = maxOf(latestTradeDate, tradeDate)
                    }
                    Thread.sleep(350)
                }
                calendar.add(Calendar.DAY_OF_YEAR, -1)
                daysChecked++
            }

            if (mergedRows.isEmpty()) {
                prefs.edit().putString("auto_market_sync_status", "本次未获取到日线；可能是休市日或 daily 权限/积分不足")
                    .putLong("auto_market_sync_success", System.currentTimeMillis())
                    .putString("auto_market_sync_latest_date", "")
                    .apply()
                return Result.success()
            }

            val fetchedAt = System.currentTimeMillis()
            val incoming = JSONArray()
            mergedRows.forEach { (key, bar) ->
                val code = key.substringBefore("-")
                incoming.put(JSONObject()
                    .put("code", code).put("date", bar.date)
                    .put("open", bar.open).put("high", bar.high).put("low", bar.low)
                    .put("close", bar.close).put("volume", bar.volume)
                    .put("source", "Tushare Pro").put("sourceApi", "daily")
                    .put("adjustment", "未复权").put("fetchedAt", fetchedAt))
            }
            HistoricalBarStore.from(applicationContext).upsertJson(incoming.toString(), prefs)

            val manifest = runCatching {
                JSONObject(prefs.getString("daily_data_manifest", "{}") ?: "{}")
            }.getOrDefault(JSONObject())
            val quotesRaw = runCatching {
                JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]")
            }.getOrDefault(JSONArray())
            val quoteMap = linkedMapOf<String, JSONObject>()
            for (i in 0 until quotesRaw.length()) {
                val item = quotesRaw.optJSONObject(i) ?: continue
                quoteMap[item.optString("code")] = item
            }
            val byCode = mergedRows.entries.groupBy({ it.key.substringBefore("-") }, { it.value })
            byCode.forEach { (code, bars) ->
                val sorted = bars.sortedBy { it.date }
                manifest.put(code, JSONObject()
                    .put("source", "Tushare Pro").put("sourceApi", "daily")
                    .put("adjustment", "未复权").put("fetchedAt", fetchedAt)
                    .put("rowsReceived", sorted.size)
                    .put("fromDate", sorted.firstOrNull()?.date ?: "")
                    .put("toDate", sorted.lastOrNull()?.date ?: ""))
                val latest = sorted.lastOrNull() ?: return@forEach
                val old = quoteMap[code]
                quoteMap[code] = JSONObject()
                    .put("code", code)
                    .put("name", old?.optString("name")?.takeIf { it.isNotBlank() } ?: code)
                    .put("price", latest.close)
                    .put("changePercent", latest.pctChange ?: JSONObject.NULL)
                    .put("asOf", latest.date + " 收盘")
                    .put("source", "Tushare Pro 全市场日线（自动盘后更新）")
            }
            val quotes = JSONArray()
            quoteMap.values.forEach { quotes.put(it) }
            check(prefs.edit()
                .putString("daily_data_manifest", manifest.toString())
                .putString("manual_quotes", quotes.toString())
                .putLong("auto_market_sync_success", fetchedAt)
                .putString("auto_market_sync_latest_date", latestTradeDate)
                .putString("auto_market_sync_status", "自动更新成功")
                .putString("auto_market_sync_error", "")
                .putInt("auto_market_sync_rows", mergedRows.size)
                .putInt("auto_market_sync_requests", requestCount)
                .commit()) { "本地行情数据保存失败" }
            Result.success()
        } catch (e: Exception) {
            val message = e.message ?: "未知错误"
            prefs.edit()
                .putString("auto_market_sync_status", "自动更新失败")
                .putString("auto_market_sync_error", message.take(240))
                .apply()
            if (message.startsWith("Tushare 返回错误") || message.contains("加密凭据无效")) {
                Result.failure()
            } else {
                Result.retry()
            }
        }
    }
}
