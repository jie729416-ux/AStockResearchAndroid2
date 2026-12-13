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

private data class LinkMaster(val code: String, val name: String, val industry: String)
private data class LinkBar(val date: String, val close: Double, val volume: Double)
private data class LinkStockDay(
    val code: String, val name: String, val industry: String, val concepts: List<String>,
    val change: Double, val volumeRatio: Double, val aboveMa20: Boolean?
)
private data class LinkGroupStat(
    val label: String, val members: Int, val samples: Int, val advancers: Int,
    val averageReturn: Double, val averageVolume: Double, val ma20Samples: Int,
    val aboveMa20: Int, val leaders: List<LinkStockDay>
)
private fun linkDateKey(value: String): String = value.filter { it.isDigit() }.take(8).ifBlank { value }

@Composable
internal fun SectorConceptLinkScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var selectedDate by remember { mutableStateOf("") }
    var dateMenu by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    val master = remember(refresh) {
        val array = runCatching { JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]") }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("code")
            if (!code.matches(Regex("\\d{6}"))) null else
                LinkMaster(code, o.optString("name").ifBlank { code }, o.optString("industry").trim().ifBlank { "未分类" })
        }.distinctBy { it.code }
    }
    val conceptMap = remember(refresh) {
        val array = runCatching { JSONArray(prefs.getString("concept_memberships", "[]") ?: "[]") }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("code")
            val concept = o.optString("concept").trim()
            if (code.matches(Regex("\\d{6}")) && concept.isNotBlank()) code to concept else null
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.distinct().sorted() }
    }
    val bars = remember(refresh) {
        val array = runCatching { JSONArray(HistoricalBarStore.from(context).readAllJson(prefs)) }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("code")
            val date = o.optString("date")
            val close = o.optDouble("close", 0.0)
            val volume = o.optDouble("volume", 0.0)
            if (code.matches(Regex("\\d{6}")) && date.isNotBlank() && close > 0) code to LinkBar(date, close, volume) else null
        }.groupBy { it.first }.mapValues { (_, rows) ->
            rows.map { it.second }.distinctBy { it.date }.sortedBy { linkDateKey(it.date) }
        }
    }
    val dates = remember(bars) {
        bars.values.flatMap { it.map { bar -> bar.date } }.distinct().sortedByDescending { linkDateKey(it) }
    }
    val date = selectedDate.takeIf { it in dates } ?: dates.firstOrNull().orEmpty()
    val stockDays = remember(master, bars, conceptMap, date) {
        if (date.isBlank()) emptyList() else master.mapNotNull { stock ->
            val series = bars[stock.code] ?: return@mapNotNull null
            val idx = series.indexOfLast { it.date == date }
            if (idx < 1) return@mapNotNull null
            val now = series[idx]
            val previous = series[idx - 1]
            if (previous.close <= 0) return@mapNotNull null
            val ma20 = if (idx >= 19) series.subList(idx - 19, idx + 1).map { it.close }.average() else null
            val oldVolumes = series.subList((idx - 20).coerceAtLeast(0), idx).map { it.volume }.filter { it > 0 }
            val averageVolume = oldVolumes.average().takeIf { oldVolumes.isNotEmpty() && it > 0 } ?: 0.0
            LinkStockDay(
                stock.code, stock.name, stock.industry, conceptMap[stock.code].orEmpty(),
                (now.close / previous.close - 1.0) * 100.0,
                if (averageVolume > 0) now.volume / averageVolume else 0.0,
                ma20?.let { now.close > it }
            )
        }
    }
    fun summarize(label: String, members: Int, rows: List<LinkStockDay>): LinkGroupStat {
        val validVolume = rows.map { it.volumeRatio }.filter { it > 0 }
        val maRows = rows.filter { it.aboveMa20 != null }
        return LinkGroupStat(
            label, members, rows.size, rows.count { it.change > 0 },
            rows.map { it.change }.average().takeIf { it.isFinite() } ?: 0.0,
            validVolume.average().takeIf { validVolume.isNotEmpty() && it.isFinite() } ?: 0.0,
            maRows.size, maRows.count { it.aboveMa20 == true },
            rows.sortedByDescending { it.change }.take(3)
        )
    }
    val industryStats = remember(master, stockDays) {
        master.groupBy { it.industry }.map { (industry, members) ->
            val codes = members.map { it.code }.toSet()
            summarize(industry, members.size, stockDays.filter { it.code in codes })
        }.sortedByDescending { it.averageReturn }
    }
    val conceptStats = remember(conceptMap, stockDays) {
        val names = conceptMap.values.flatten().distinct()
        names.map { concept ->
            val codes = conceptMap.filterValues { concept in it }.keys
            summarize(concept, codes.size, stockDays.filter { it.code in codes })
        }.sortedByDescending { it.averageReturn }
    }
    val filteredStocks = stockDays.filter {
        query.isBlank() || it.code.contains(query.trim()) || it.name.contains(query.trim(), true) ||
            it.industry.contains(query.trim(), true) || it.concepts.any { tag -> tag.contains(query.trim(), true) }
    }.sortedByDescending { it.change }
    val crossClassified = stockDays.filter { it.industry != "未分类" && it.concepts.isNotEmpty() }
        .sortedByDescending { it.change }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Text("行业 × 概念联动分析", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("同一交易日把证券行业、用户维护的概念标签和个股日线表现关联起来。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("统计日期：${date.ifBlank { "暂无可用日期" }}", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("证券主数据 ${master.size} 只 · 已登记概念股票 ${conceptMap.size} 只 · 同日有效行情 ${stockDays.size} 只", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("当日上涨 ${stockDays.count { it.change > 0 }} 只 · 站上MA20 ${stockDays.count { it.aboveMa20 == true }} / ${stockDays.count { it.aboveMa20 != null }} 只有效样本", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("仅统计所选日期有日线且此前有可比较日线的股票；MA20不足20条记录不纳入广度。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("统一统计交易日", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            OutlinedButton(onClick = { dateMenu = true }, modifier = Modifier.fillMaxWidth(), enabled = dates.isNotEmpty()) {
                Text(date.ifBlank { "暂无可用交易日" })
            }
            DropdownMenu(expanded = dateMenu, onDismissRequest = { dateMenu = false }) {
                dates.take(60).forEach { day ->
                    DropdownMenuItem(text = { Text(day) }, onClick = { selectedDate = day; dateMenu = false })
                }
            }
            Text("可选择最近60个有历史日线记录的日期。", color = Color(0xFF9EADBF), fontSize = 10.sp)
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("搜索代码、名称、行业或概念") }, singleLine = true)
            OutlinedButton(onClick = { refresh++; selectedDate = "" }, modifier = Modifier.fillMaxWidth()) { Text("刷新本地联动数据") }
        }
        item { Text("行业强弱 · 前10名", color = Color.White, fontWeight = FontWeight.Bold) }
        if (master.isEmpty()) item {
            Text("暂无证券主数据。先在「Tushare接入」同步 stock_basic，行业分类来自本地证券主数据。", color = Color(0xFFFFB36B), fontSize = 11.sp)
        }
        items(industryStats.take(10)) { stat ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stat.label, color = Color(0xFF55C2A5), fontWeight = FontWeight.Bold)
                    Text("成员 ${stat.members} · 同日样本 ${stat.samples} · 上涨 ${stat.advancers}", color = Color.White, fontSize = 11.sp)
                    Text("平均涨跌 ${if (stat.samples > 0) "%+.2f".format(stat.averageReturn) else "暂无"}% · 量比 ${if (stat.averageVolume > 0) "%.2f倍".format(stat.averageVolume) else "暂无"} · MA20 ${stat.aboveMa20}/${stat.ma20Samples}", color = Color(0xFFB7C4D5), fontSize = 10.sp)
                    if (stat.leaders.isNotEmpty()) Text("领涨：${stat.leaders.joinToString("、") { "${it.name} ${"%+.2f".format(it.change)}%" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        item { Text("概念强弱 · 前10名", color = Color.White, fontWeight = FontWeight.Bold) }
        if (conceptMap.isEmpty()) item {
            Text("尚无概念映射。请在「概念板块」导入经核实的股票代码-概念CSV；未登记概念不会自动推断。", color = Color(0xFFFFB36B), fontSize = 11.sp)
        }
        items(conceptStats.take(10)) { stat ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stat.label, color = Color(0xFF55C2A5), fontWeight = FontWeight.Bold)
                    Text("成员 ${stat.members} · 同日样本 ${stat.samples} · 上涨 ${stat.advancers}", color = Color.White, fontSize = 11.sp)
                    Text("平均涨跌 ${if (stat.samples > 0) "%+.2f".format(stat.averageReturn) else "暂无"}% · 量比 ${if (stat.averageVolume > 0) "%.2f倍".format(stat.averageVolume) else "暂无"} · MA20 ${stat.aboveMa20}/${stat.ma20Samples}", color = Color(0xFFB7C4D5), fontSize = 10.sp)
                    if (stat.leaders.isNotEmpty()) Text("领涨：${stat.leaders.joinToString("、") { "${it.name} ${"%+.2f".format(it.change)}%" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        item { Text("行业-概念交叉强势股 · ${crossClassified.size} 只", color = Color.White, fontWeight = FontWeight.Bold) }
        if (crossClassified.isEmpty()) item {
            Text("当前没有同时具备行业分类、概念映射和所选日期有效日线的股票。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        }
        items(crossClassified.take(30)) { stock ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${stock.name} (${stock.code})  ${"%+.2f".format(stock.change)}%", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("行业：${stock.industry}", color = Color(0xFF55C2A5), fontSize = 11.sp)
                    Text("概念：${stock.concepts.joinToString("、")}", color = Color(0xFFB7C4D5), fontSize = 10.sp)
                    Text("量比：${if (stock.volumeRatio > 0) "%.2f倍".format(stock.volumeRatio) else "暂无"} · MA20：${when (stock.aboveMa20) { true -> "站上"; false -> "未站上"; null -> "数据不足" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        item { Text("个股检索结果 · ${filteredStocks.size} 只", color = Color.White, fontWeight = FontWeight.Bold) }
        items(filteredStocks.take(50)) { stock ->
            Text("${stock.name} (${stock.code}) · ${stock.industry} · ${"%+.2f".format(stock.change)}% · ${stock.concepts.joinToString("、").ifBlank { "未登记概念" }}", color = Color(0xFFB7C4D5), fontSize = 11.sp)
        }
        item {
            Text("口径与限制：行业分类来自最近一次本地 stock_basic 快照；概念关系来自用户导入的 concept_memberships，不自动补全或推断。行情来自 historical_bars，按统一交易日统计且只纳入该日及此前至少一条可比较日线的股票。量比为当日成交量除以前20条可用历史成交量均值；MA20不足20条时不计入广度。样本不等于全A股完整行业/概念指数，不包含成交额、主力资金、涨停梯队或新闻语义。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
