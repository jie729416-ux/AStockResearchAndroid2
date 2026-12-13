package com.astock.research

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class IndustryMasterRow(val code: String, val name: String, val industry: String)
private data class IndustryBar(val date: String, val close: Double, val volume: Double)
private data class IndustryDay(val code: String, val name: String, val date: String, val change: Double, val volumeRatio: Double, val aboveMa20: Boolean?)
private fun tradingDateKey(value: String): String = value.filter { it.isDigit() }.take(8).ifBlank { value }

private data class IndustryStat(
    val industry: String, val members: Int, val samples: Int, val advancers: Int,
    val averageReturn: Double, val averageVolumeRatio: Double, val ma20Samples: Int,
    val aboveMa20: Int, val leaders: List<Pair<String, Double>>
)

@Composable
internal fun IndustryBoardScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var dateMenuExpanded by remember { mutableStateOf(false) }
    var selectedDate by remember { mutableStateOf("") }

    val master = remember(refresh) {
        val array = runCatching { JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]") }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val code = item.optString("code")
            if (!code.matches(Regex("\\d{6}"))) null else {
                val industry = item.optString("industry").trim().ifBlank { "未分类" }
                IndustryMasterRow(code, item.optString("name").ifBlank { code }, industry)
            }
        }.distinctBy { it.code }
    }
    var bars by remember { mutableStateOf<Map<String, List<IndustryBar>>>(emptyMap()) }
    var barsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(refresh, prefs) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val array = JSONArray(HistoricalBarStore.from(context).readAllJson(prefs))
                (0 until array.length()).mapNotNull { i ->
                    val item = array.optJSONObject(i) ?: return@mapNotNull null
                    val code = item.optString("code")
                    val date = item.optString("date")
                    val close = item.optDouble("close", 0.0)
                    val volume = item.optDouble("volume", 0.0)
                    if (code.matches(Regex("\\d{6}")) && date.isNotBlank() && close > 0) code to IndustryBar(date, close, volume) else null
                }.groupBy { it.first }.mapValues { (_, rows) ->
                    rows.map { it.second }.distinctBy { it.date }.sortedBy { tradingDateKey(it.date) }
                }
            }.getOrDefault(emptyMap())
        }
        bars = loaded
        barsLoaded = true
    }
    val availableDates = remember(bars) {
        bars.values.flatMap { series -> series.map { it.date } }.distinct().sortedByDescending { tradingDateKey(it) }
    }
    val effectiveDate = selectedDate.takeIf { it in availableDates } ?: availableDates.firstOrNull().orEmpty()

    val stockDays = remember(master, bars, effectiveDate) {
        if (effectiveDate.isBlank()) emptyList() else master.mapNotNull { stock ->
            val series = bars[stock.code] ?: return@mapNotNull null
            val index = series.indexOfLast { it.date == effectiveDate }
            if (index < 1) return@mapNotNull null
            val current = series[index]
            val previous = series[index - 1]
            if (previous.close <= 0) return@mapNotNull null
            val ma20 = if (index + 1 >= 20) series.subList(index - 19, index + 1).map { it.close }.average() else null
            val previousVolumes = series.subList((index - 20).coerceAtLeast(0), index).map { it.volume }.filter { it > 0 }
            val averageVolume = previousVolumes.average().takeIf { previousVolumes.isNotEmpty() && it > 0 } ?: 0.0
            IndustryDay(
                stock.code, stock.name, current.date, (current.close / previous.close - 1.0) * 100.0,
                if (averageVolume > 0) current.volume / averageVolume else 0.0,
                ma20?.let { current.close > it }
            )
        }
    }
    val stats = remember(master, stockDays) {
        master.groupBy { it.industry }.map { (industry, group) ->
            val codes = group.map { it.code }.toSet()
            val rows = stockDays.filter { it.code in codes }
            val returns = rows.map { it.code to it.change }
            val volumeRatios = rows.map { it.volumeRatio }.filter { it > 0 }
            val ma20Rows = rows.filter { it.aboveMa20 != null }
            IndustryStat(
                industry, group.size, rows.size, rows.count { it.change > 0 },
                rows.map { it.change }.average().takeIf { it.isFinite() } ?: 0.0,
                volumeRatios.average().takeIf { volumeRatios.isNotEmpty() && it.isFinite() } ?: 0.0,
                ma20Rows.size, ma20Rows.count { it.aboveMa20 == true },
                returns.sortedByDescending { it.second }.take(3)
            )
        }.sortedByDescending { it.averageReturn }
    }
    val visibleStats = stats.filter { it.industry.contains(query.trim(), ignoreCase = true) }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Text("行业板块分析", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("按统一交易日对齐行业成员，比较当日涨跌、量能和均线广度。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("证券主数据：${master.size} 只 · 行业分类：${master.map { it.industry }.distinct().size} 类", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(if (barsLoaded) "所选交易日行情样本：${stockDays.size} 只 · 行业覆盖：${stats.count { it.samples > 0 }} 类" else "正在后台读取历史日线…", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("所有纳入统计的股票均有所选日期日线；缺少该日数据的股票不计入样本。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("统一统计交易日", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            OutlinedButton(onClick = { dateMenuExpanded = true }, modifier = Modifier.fillMaxWidth(), enabled = availableDates.isNotEmpty()) {
                Text(if (effectiveDate.isBlank()) "暂无可用交易日" else effectiveDate)
            }
            DropdownMenu(expanded = dateMenuExpanded, onDismissRequest = { dateMenuExpanded = false }) {
                availableDates.take(60).forEach { date ->
                    DropdownMenuItem(
                        text = { Text(date) },
                        onClick = { selectedDate = date; dateMenuExpanded = false }
                    )
                }
            }
            Text("仅列出最近60个有日线记录的日期。", color = Color(0xFF9EADBF), fontSize = 10.sp)
        }
        item {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("搜索行业名称") }, singleLine = true)
            OutlinedButton(onClick = { refresh++; selectedDate = "" }, modifier = Modifier.fillMaxWidth()) { Text("刷新本地行业统计") }
        }
        item { Text("行业强弱排名 · ${visibleStats.size} 类", color = Color.White, fontWeight = FontWeight.Bold) }
        if (master.isEmpty()) item {
            Text("尚无证券主数据。请先进入「Tushare接入」，使用自己的 Token 同步 stock_basic；行业分类来源于该接口。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        }
        if (master.isNotEmpty() && stockDays.isEmpty()) item {
            Text("所选交易日没有匹配到足够的历史日线（需要当日及此前至少一条记录）。请更换日期或同步日线。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        }
        items(visibleStats) { stat ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stat.industry, color = Color(0xFF55C2A5), fontWeight = FontWeight.Bold)
                    Text("证券成员 ${stat.members} 只 · 当日样本 ${stat.samples} 只 · 上涨 ${stat.advancers} 只", color = Color.White, fontSize = 11.sp)
                    Text("样本平均涨跌：${if (stat.samples > 0) "%+.2f".format(stat.averageReturn) else "暂无"}% · 平均量能：${if (stat.averageVolumeRatio > 0) "%.2f".format(stat.averageVolumeRatio) + "倍" else "暂无"}", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("MA20有效样本：${stat.ma20Samples} 只 · 站上MA20：${stat.aboveMa20} 只", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("统计日期：${effectiveDate.ifBlank { "暂无" }}", color = Color(0xFF9EADBF), fontSize = 9.sp)
                    if (stat.leaders.isNotEmpty()) {
                        Text("样本领涨：${stat.leaders.joinToString("、") { "${it.first} (${"%+.2f".format(it.second)}%)" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    }
                }
            }
        }
        item {
            Text("统计口径：行业成员来自最近一次 Tushare stock_basic 本地快照；行情来自 historical_bars。选择交易日后，只统计该日有日线且此前有一条可比较日线的股票，避免不同股票最新日期错位。MA20不足20条有效日线时不纳入MA20广度；量比为当日成交量除以前20条可用历史成交量均值。行业分类不等同概念题材，也不代表全市场实时行业指数、成交额或资金流。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
