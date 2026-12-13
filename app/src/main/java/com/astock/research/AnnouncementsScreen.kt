package com.astock.research

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun AnnouncementsScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val securePrefs = remember { context.getSharedPreferences("secure_tushare", Context.MODE_PRIVATE) }
    var code by remember { mutableStateOf("") }
    var startDate by remember { mutableStateOf(SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())) }
    var endDate by remember { mutableStateOf(SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())) }
    var isLoading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }
    var announcements by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("tushare_announcements", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                TushareAnnouncement(o.optString("annDate"), o.optString("tsCode"), o.optString("code"),
                    o.optString("name"), o.optString("title"), o.optString("url"), o.optString("recTime"))
            }.sortedByDescending { it.annDate }
        }.getOrDefault(emptyList()))
    }

    fun persist(rows: List<TushareAnnouncement>) {
        announcements = rows.sortedByDescending { it.annDate }
        val a = JSONArray()
        announcements.forEach { e ->
            a.put(JSONObject().put("annDate", e.annDate).put("tsCode", e.tsCode).put("code", e.code)
                .put("name", e.name).put("title", e.title).put("url", e.url).put("recTime", e.recTime))
        }
        prefs.edit().putString("tushare_announcements", a.toString()).apply()
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runCatching {
            fun csv(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""
            val header = "公告日期,股票代码,股票名称,公告标题,原文链接,记录时间"
            val body = announcements.map { e ->
                listOf(e.annDate, e.code, e.name, e.title, e.url, e.recTime).joinToString(",") { csv(it) }
            }
            val content = (listOf(header) + body).joinToString("\n")
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                ?: error("无法写入导出文件")
            message = "已导出 " + announcements.size + " 条公告记录。"
        }.onFailure { message = "公告导出失败：" + (it.message ?: "未知错误") }
    }
    val filteredAnnouncements = announcements.filter { e ->
        keyword.isBlank() || e.title.contains(keyword, true) || e.name.contains(keyword, true) ||
            e.code.contains(keyword) || e.tsCode.contains(keyword, true)
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("上市公司公告中心", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("Tushare Pro anns_d · 需单独开通“公告数据”权限", color = Color(0xFF9EADBF), fontSize = 11.sp)
        OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("股票代码（留空查询全市场）") }, singleLine = true)
        OutlinedTextField(keyword, { keyword = it.take(80) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("本地公告筛选：标题、公司或代码") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            OutlinedTextField(startDate, { startDate = it.filter(Char::isDigit).take(8) }, modifier = Modifier.weight(1f),
                label = { Text("开始日期 YYYYMMDD") }, singleLine = true)
            OutlinedTextField(endDate, { endDate = it.filter(Char::isDigit).take(8) }, modifier = Modifier.weight(1f),
                label = { Text("结束日期 YYYYMMDD") }, singleLine = true)
        }
        Button(onClick = {
            val encrypted = securePrefs.getString("token_enc", null)
            if (encrypted.isNullOrBlank()) {
                message = "请先在“Tushare接入”页面保存自己的 Token。"
            } else if (!startDate.matches(Regex("\\d{8}")) || !endDate.matches(Regex("\\d{8}")) ||
                startDate > endDate || (code.isNotBlank() && !code.matches(Regex("\\d{6}")))) {
                message = "请检查日期或股票代码。"
            } else {
                val requestedCode = code
                val requestedStart = startDate
                val requestedEnd = endDate
                isLoading = true
                message = "正在请求公告数据…"
                Thread {
                    val result = runCatching {
                        TushareHttpClient.fetchAnnouncements(TushareTokenVault.decrypt(encrypted), requestedCode, requestedStart, requestedEnd)
                    }
                    Handler(Looper.getMainLooper()).post {
                        result.onSuccess { rows ->
                            if (rows.isEmpty()) message = "请求成功，但当前筛选条件没有返回公告。"
                            else {
                                val existing = announcements.associateBy { it.annDate + "-" + it.tsCode + "-" + it.title }.toMutableMap()
                                rows.forEach { existing[it.annDate + "-" + it.tsCode + "-" + it.title] = it }
                                persist(existing.values.toList())
                                message = "已获取并保存 ${rows.size} 条公告元数据。"
                            }
                        }.onFailure { message = "公告获取失败：${it.message ?: "权限、网络或日期错误"}" }
                        isLoading = false
                    }
                }.start()
            }
        }, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) { Text(if (isLoading) "请求中…" else "获取公告（需单独权限）") }
        if (message.isNotBlank()) Text(message, color = if (message.contains("失败")) Color(0xFFFFB36B) else Color(0xFF55C2A5), fontSize = 11.sp)
        Text("本地保存公告：" + announcements.size + " 条 · 当前筛选 " + filteredAnnouncements.size + " 条。官方接口单次最多返回 2000 条，更新频率约每两小时；没有开通权限时不会返回数据。", color = Color(0xFF9EADBF), fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { exportLauncher.launch("A股公告记录.csv") }, enabled = announcements.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("导出本地公告 CSV") }
            OutlinedButton(onClick = { showClearConfirm = true }, enabled = announcements.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("清空本地公告") }
        }
        if (announcements.isEmpty()) {
            Text("暂无公告。输入日期范围后获取，或留空股票代码查询全市场。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        } else {
            if (filteredAnnouncements.isEmpty()) {
                Text("没有符合本地筛选条件的公告。", color = Color(0xFF9EADBF), fontSize = 12.sp)
            } else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filteredAnnouncements, key = { it.annDate + "-" + it.tsCode + "-" + it.title }) { e ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().clickable {
                            if (e.url.startsWith("https://")) runCatching { uriHandler.openUri(e.url) }
                        }) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(e.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            Text("${e.name}（${e.code}） · ${e.annDate} · ${e.recTime}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                            Text("点击打开原文 PDF", color = Color(0xFF55C2A5), fontSize = 10.sp)
                        }
                    }
                }
            }
        }
        Text("公告标题和 PDF 链接来自 Tushare 授权接口。数据仅供个人研究；请勿公开分发或转售。公告原文以交易所及上市公司披露为准。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = { showClearConfirm = false },
                title = { Text("清空本地公告？") },
                text = { Text("此操作会删除本机保存的全部公告元数据，不会影响 Tushare 账户中的数据。") },
                confirmButton = {
                    TextButton(onClick = { persist(emptyList()); message = "本地公告记录已清空。"; showClearConfirm = false }) { Text("确认清空") }
                },
                dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("取消") } }
            )
        }
    }
}
