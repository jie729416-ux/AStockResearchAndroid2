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
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

internal object AnnouncementSyncScheduler {
    private const val PERIODIC_NAME = "astock_announcement_periodic_sync"
    private const val MANUAL_NAME = "astock_announcement_manual_sync"

    private fun constraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun setAutomatic(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences("astock_prefs", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("announcements_auto_sync", enabled).apply()
        val manager = WorkManager.getInstance(context)
        if (!enabled) {
            manager.cancelUniqueWork(PERIODIC_NAME)
            prefs.edit().putString("announcements_sync_schedule", "自动同步已关闭").apply()
            return
        }
        val request = PeriodicWorkRequestBuilder<AnnouncementSyncWorker>(2, TimeUnit.HOURS)
            .setConstraints(constraints())
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        prefs.edit().putString("announcements_sync_schedule", "已启用：每 2 小时（系统允许时）").apply()
    }

    fun runOnce(context: Context) {
        val request = OneTimeWorkRequestBuilder<AnnouncementSyncWorker>()
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(MANUAL_NAME, ExistingWorkPolicy.KEEP, request)
    }
}

internal class AnnouncementSyncWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("astock_prefs", Context.MODE_PRIVATE)
        val secure = applicationContext.getSharedPreferences("secure_tushare", Context.MODE_PRIVATE)
        prefs.edit().putString("announcements_sync_status", "正在后台同步")
            .putLong("announcements_sync_attempt", System.currentTimeMillis()).apply()
        val encrypted = secure.getString("token_enc", null)
        if (encrypted.isNullOrBlank()) {
            prefs.edit().putString("announcements_sync_status", "未配置 Tushare Token").apply()
            return Result.failure()
        }
        return try {
            val token = TushareTokenVault.decrypt(encrypted)
            val end = SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())
            val calendar = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -2) }
            val start = SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(calendar.time)
            val rows = TushareHttpClient.fetchAnnouncements(token, "", start, end)
            val current = JSONArray(prefs.getString("tushare_announcements", "[]") ?: "[]")
            val merged = LinkedHashMap<String, TushareAnnouncement>()
            for (i in 0 until current.length()) {
                val o = current.optJSONObject(i) ?: continue
                val item = TushareAnnouncement(o.optString("annDate"), o.optString("tsCode"), o.optString("code"),
                    o.optString("name"), o.optString("title"), o.optString("url"), o.optString("recTime"))
                merged[item.annDate + "-" + item.tsCode + "-" + item.title] = item
            }
            rows.forEach { merged[it.annDate + "-" + it.tsCode + "-" + it.title] = it }
            val output = JSONArray()
            merged.values.sortedByDescending { it.annDate }.forEach { e ->
                output.put(JSONObject().put("annDate", e.annDate).put("tsCode", e.tsCode).put("code", e.code)
                    .put("name", e.name).put("title", e.title).put("url", e.url).put("recTime", e.recTime))
            }
            prefs.edit()
                .putString("tushare_announcements", output.toString())
                .putLong("announcements_sync_success", System.currentTimeMillis())
                .putInt("announcements_sync_count", rows.size)
                .putString("announcements_sync_status", "同步成功")
                .putString("announcements_sync_error", "")
                .apply()
            Result.success()
        } catch (e: Exception) {
            val message = e.message ?: "未知错误"
            prefs.edit().putString("announcements_sync_status", "同步失败")
                .putString("announcements_sync_error", message.take(240)).apply()
            if (message.startsWith("Tushare 返回错误") || message.contains("加密凭据无效")) Result.failure()
            else Result.retry()
        }
    }
}
