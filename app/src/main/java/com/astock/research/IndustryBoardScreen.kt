package com.astock.research

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray

private data class IndustryMasterRow(val code: String, val name: String, val industry: String)
private data class IndustryBar(val date: String, val close: Double, val volume: Double)
private data class IndustryDay(val code: String, val name: String, val date: String, val change: Double, val volumeRatio: Double, val aboveMa20: Boolean?)
private data class IndustryStat(
    val industry: String, val members: Int, val samples: Int, val advancers: Int,
    val averageReturn: Double, val averageVolumeRatio: Double, val ma20Samples: Int,
    val aboveMa20: Int, val latestDate: String, val sameDateSamples: Int,
    val sameDateAdvancers: Int, val sameDateAverageReturn: Double,
    val dateRange: String, val leaders: List<Pair<String, Double>>
)

@Composable
internal fun IndustryBoardScreen(prefs: SharedPreferences) {
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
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
    val bars = remember(refresh) {
        val array = runCatching { JSONArray(prefs.getString("historical_bars", "[]") ?: "[]") }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val code = item.optString("code")
            val date = item.optString("date")
            val close = item.optDouble("close", 0.0)
            val volume = item.optDouble("volume", 0.0)
            if (code.matches(Regex("\\d{6}")) && date.isNotBlank() && close > 0) code to IndustryBar(date, close, volume) else null
        }.groupBy { it.first }.mapValues { (_, rows) ->
            rows.map { it.second }.distinctBy { it.date }.sortedBy { it.date }
        }
    }
    val stockDays = remember(master, bars) {
        master.mapNotNull { stock ->
            val series = bars[stock.code] ?: return@mapNotNull null
            if (series.size < 2) return@mapNotNull null
            val lastIndex = series.lastIndex
            val last = series[lastIndex]
            val previous = series[lastIndex - 1]
            if (previous.close <= 0) return@mapNotNull null
            val ma20 = if (series.size >= 20) series.takeLast(20).map { it.close }.average() else null
            val previousVolumes = series.dropLast(1).takeLast(20).map { it.volume }.filter { it > 0 }
            val averageVolume = previousVolumes.average().takeIf { previousVolumes.isNotEmpty() && it > 0 } ?: 0.0
            IndustryDay(
                stock.code, stock.name, last.date, (last.close / previous.close - 1.0) * 100.0,
                if (averageVolume > 0) last.volume / averageVolume else 0.0,
                ma20?.let { last.close > it }
            )
        }
    }
    val stats = remember(master, stockDays) {
        master.groupBy { it.industry }.map { (industry, group) ->
            val codes = group.map { it.code }.toSet()
            val rows = stockDays.filter { it.code in codes }
            val dates = rows.map { it.date }.distinct().sorted()
            val latestDate = dates.lastOrNull().orEmpty()
            val sameDateRows = rows.filter { it.date == latestDate }
            val returns = rows.map { it.code to it.change }
            val volumeRatios = rows.map { it.volumeRatio }.filter { it > 0 }
            val ma20Rows = rows.filter { it.aboveMa20 != null }
            IndustryStat(
                industry, group.size, rows.size, rows.count { it.change > 0 },
                rows.map { it.change }.average().takeIf { it.isFinite() } ?: 0.0,
                volumeRatios.average().takeIf { volumeRatios.isNotEmpty() && it.isFinite() } ?: 0.0,
                ma20Rows.size, ma20Rows.count { it.aboveMa20 == true },
                latestDate, sameDateRows.size, sameDateRows.count { it.change > 0 },
                sameDateRows.map { it.change }.average().takeIf { it.isFinite() } ?: 0.0,
                when (dates.size) { 0 -> "无行情日期"; 1 -> dates.first(); else -> "${dates.first()} ~ ${dates.last()}" },
                returns.sortedByDescending { it.second }.take(3)
            )
        }.sortedByDescending { it.averageReturn }
    }
    val visibleStats = stats.filter { it.industry.contains(query.trim(), ignoreCase = true) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Text("行业板块分析", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("将证券主数据行业分类与本地历史日线关联，查看行业样本强弱、量能和均线广度。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("证券主数据：${master.size} 只 · 行业分类：${master.map { it.industry }.distinct().size} 类", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("有日线样本：${stockDays.size} 只 · 行业覆盖：${stats.size} 类", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("数据均为本地样本；每只股票按自身最近两条日线计算涨跌，日期范围用于提示样本错位。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
            }
        }
        item {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("搜索行业名称") }, singleLine = true)
            OutlinedButton(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("刷新本地行业统计") }
        }
        item { Text("行业强弱排名 · ${visibleStats.size} 类", color = Color.White, fontWeight = FontWeight.Bold) }
        if (master.isEmpty()) item {
            Text("尚无证券主数据。请先进入「Tushare接入」，使用自己的 Token 同步 stock_basic；行业分类来源于该接口。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        }
        if (master.isNotEmpty() && stockDays.isEmpty()) item {
            Text("尚无匹配的历史日线。请先导入或同步对应股票的历史日线，再刷新本页。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        }
        items(visibleStats) { stat ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stat.industry, color = Color(0xFF55C2A5), fontWeight = FontWeight.Bold)
                    Text("证券成员 ${stat.members} 只 · 行情样本 ${stat.samples} 只 · 上涨 ${stat.advancers} 只", color = Color.White, fontSize = 11.sp)
                    Text("样本平均涨跌：${if (stat.samples > 0) "%+.2f".format(stat.averageReturn) else "暂无"}% · 平均量能：${if (stat.averageVolumeRatio > 0) "%.2f".format(stat.averageVolumeRatio) + "倍" else "暂无"}", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("同日样本（${stat.latestDate.ifBlank { "暂无" }}）：${stat.sameDateSamples} 只 · 上涨 ${stat.sameDateAdvancers} 只 · 平均涨跌 ${if (stat.sameDateSamples > 0) "%+.2f".format(stat.sameDateAverageReturn) else "暂无"}%", color = Color(0xFF55C2A5), fontSize = 11.sp)
                    Text("MA20有效样本：${stat.ma20Samples} 只 · 站上MA20：${stat.aboveMa20} 只", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("行情日期范围：${stat.dateRange}", color = Color(0xFF9EADBF), fontSize = 9.sp)
                    if (stat.leaders.isNotEmpty()) {
                        Text("样本领涨：${stat.leaders.joinToString("、") { "${it.first} (${"%+.2f".format(it.second)}%)" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    }
                }
            }
        }
        item {
            Text("统计口径：行业成员来自最近一次 Tushare stock_basic 本地快照；行情来自 historical_bars。MA20不足20条日线时不纳入MA20广度；量比为最新日成交量除以前20条可用历史成交量均值。不同股票的最新交易日可能不同。行业字段是数据源分类，不等同概念题材，也不代表全市场实时行业指数、成交额或资金流。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
