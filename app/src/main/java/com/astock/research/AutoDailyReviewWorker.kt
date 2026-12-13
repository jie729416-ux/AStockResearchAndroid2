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
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

internal object AutoDailyReviewScheduler {
    private const val PERIODIC_NAME = "astock_auto_daily_review"
    private const val ONCE_NAME = "astock_auto_daily_review_initial"

    fun requestNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            ONCE_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutoDailyReviewWorker>().build()
        )
    }

    fun ensureScheduled(context: Context) {
        val prefs = context.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        val manager = WorkManager.getInstance(context)
        val periodic = PeriodicWorkRequestBuilder<AutoDailyReviewWorker>(24, TimeUnit.HOURS, 2, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val last = prefs.getLong("auto_daily_review_generated_at", 0L)
        if (System.currentTimeMillis() - last >= TimeUnit.HOURS.toMillis(20)) {
            manager.enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<AutoDailyReviewWorker>().build())
        }
    }
}

internal class AutoDailyReviewWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("astock_local", Context.MODE_PRIVATE)
        return try {
            prefs.edit().putString("auto_daily_review_status", "正在生成本地每日复盘").apply()
            val source = HistoricalBarStore.from(applicationContext).readAllJson(prefs)
            val array = JSONArray(source)
            data class Bar(val code: String, val date: String, val close: Double, val volume: Double)
            val grouped = linkedMapOf<String, MutableList<Bar>>()
            for (i in 0 until array.length()) {
                val row = array.optJSONObject(i) ?: continue
                val code = row.optString("code")
                val date = row.optString("date")
                val close = row.optDouble("close", 0.0)
                val volume = row.optDouble("volume", 0.0)
                if (code.matches(Regex("\\d{6}")) && date.isNotBlank() && close > 0.0) {
                    grouped.getOrPut(code) { mutableListOf() }.add(Bar(code, date, close, volume))
                }
            }
            val series = grouped.mapValues { (_, rows) -> rows.distinctBy { it.date }.sortedBy { it.date } }
            val master = runCatching { JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]") }.getOrDefault(JSONArray())
            val industries = mutableMapOf<String, String>()
            for (i in 0 until master.length()) {
                val row = master.optJSONObject(i) ?: continue
                val code = row.optString("code")
                val industry = row.optString("industry").ifBlank { "未分类" }
                if (code.matches(Regex("\\d{6}"))) industries[code] = industry
            }
            prefs.getStringSet("custom_stocks", emptySet())?.forEach { raw ->
                val parts = raw.split("\\t")
                if (parts.size >= 3 && parts[0].matches(Regex("\\d{6}"))) industries.putIfAbsent(parts[0], parts[2])
            }
            // Use the most widely represented latest trading date, rather than one outlier's newest row.
            val latestDate = series.values.filter { it.size >= 2 }.mapNotNull { it.lastOrNull()?.date }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
            val latest = series.mapNotNull { (code, rows) ->
                val index = rows.indexOfLast { it.date == latestDate }
                if (index <= 0) null else {
                    val current = rows[index]
                    val previous = rows[index - 1]
                    val change = (current.close / previous.close - 1.0) * 100.0
                    Triple(code, change, industries[code] ?: "未分类")
                }
            }
            val advances = latest.count { it.second > 0 }
            val declines = latest.count { it.second < 0 }
            val unchanged = latest.size - advances - declines
            val average = latest.map { it.second }.average().takeIf { it.isFinite() } ?: 0.0
            val out = StringBuilder()
            out.append("A股本地每日复盘\n")
            out.append("行情日期：").append(latestDate.ifBlank { "暂无" }).append("\n")
            out.append("生成时间：").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())).append("\n\n")
            if (latest.isEmpty()) {
                out.append("当前本地数据没有足够的同日可比较日线。请先同步或导入至少两条不同交易日的有效日线。\n")
            } else {
                out.append("一、市场样本概览\n")
                out.append("可比较股票：").append(latest.size).append(" 只；上涨 ").append(advances)
                    .append(" 只；下跌 ").append(declines).append(" 只；平盘 ").append(unchanged)
                    .append(" 只；样本平均涨跌幅 ").append(String.format(Locale.US, "%+.2f%%", average)).append("\n\n")
                out.append("二、行业样本表现（仅统计本地有同日数据的股票）\n")
                latest.groupBy { it.third }.map { (industry, rows) ->
                    industry to (rows.size to rows.map { it.second }.average())
                }.sortedByDescending { it.second.second }.take(8).forEachIndexed { index, item ->
                    out.append(index + 1).append(". ").append(item.first).append("：")
                        .append(item.second.first).append(" 只，平均 ")
                        .append(String.format(Locale.US, "%+.2f%%", item.second.second)).append("\n")
                }
                out.append("\n三、自选股表现\n")
                val watch = prefs.getStringSet("watch", emptySet()).orEmpty()
                val watchRows = latest.filter { it.first in watch }.sortedByDescending { it.second }
                if (watchRows.isEmpty()) out.append("本地自选股暂无可比较行情。\n")
                else watchRows.take(20).forEach { row ->
                    out.append(row.first).append("：").append(String.format(Locale.US, "%+.2f%%", row.second)).append("\n")
                }
                out.append("\n四、风险观察\n")
                out.append("若上涨家数减少、样本平均涨跌转负或行业表现明显分化，应复核仓位与个股风险；本报告不包含实时行情、资金流、新闻公告语义或完整全市场覆盖。\n")
            }
            out.append("\n数据边界：报告仅使用本机 SQLite 历史日线、证券行业标签和自选列表。比较日期取本地股票最新记录中覆盖数最多的交易日；仅纳入该日有数据且有前一交易日记录的股票，不代表完整 A 股市场。规则统计不构成买卖建议。\n")
            val generatedAt = System.currentTimeMillis()
            val report = out.toString()
            val history = runCatching { JSONArray(prefs.getString("auto_daily_review_history", "[]") ?: "[]") }.getOrDefault(JSONArray())
            val nextHistory = JSONArray()
            for (i in (history.length() - 29).coerceAtLeast(0) until history.length()) {
                history.optJSONObject(i)?.let(nextHistory::put)
            }
            nextHistory.put(JSONObject().put("tradeDate", latestDate).put("generatedAt", generatedAt).put("report", report))
            check(prefs.edit()
                .putString("auto_daily_review_latest", report)
                .putLong("auto_daily_review_generated_at", generatedAt)
                .putString("auto_daily_review_history", nextHistory.toString())
                .putString("auto_daily_review_status", if (latest.isEmpty()) "已生成，但本地样本不足" else "每日复盘生成成功")
                .commit()) { "每日复盘保存失败" }
            Result.success()
        } catch (e: Exception) {
            prefs.edit().putString("auto_daily_review_status", "每日复盘失败：${(e.message ?: "未知错误").take(160)}").apply()
            Result.retry()
        }
    }
}
