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
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class ConceptMember(val code: String, val concept: String)
private data class ConceptBar(val date: String, val close: Double, val volume: Double)
private data class ConceptStockDay(val code: String, val date: String, val change: Double, val volumeRatio: Double, val aboveMa20: Boolean)
private data class ConceptStat(val concept: String, val members: Int, val samples: Int, val advancers: Int, val averageReturn: Double, val volumeRatio: Double, val aboveMa20: Int, val dateRange: String, val leaders: List<Pair<String, Double>>)

@Composable
internal fun ConceptBoardScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var importText by remember { mutableStateOf("") }
    var queryCode by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val members = remember(refresh) {
        val array = runCatching { JSONArray(prefs.getString("concept_memberships", "[]") ?: "[]") }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("code")
            val concept = o.optString("concept").trim()
            if (code.matches(Regex("\\d{6}")) && concept.isNotBlank()) ConceptMember(code, concept) else null
        }.distinctBy { "${it.code}|${it.concept}" }
    }
    var bars by remember { mutableStateOf<Map<String, List<ConceptBar>>>(emptyMap()) }
    var barsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(refresh, prefs) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val array = JSONArray(HistoricalBarStore.from(context).readAllJson(prefs))
                (0 until array.length()).mapNotNull { i ->
                    val o = array.optJSONObject(i) ?: return@mapNotNull null
                    val code = o.optString("code")
                    val date = o.optString("date")
                    val close = o.optDouble("close", 0.0)
                    val volume = o.optDouble("volume", 0.0)
                    if (code.matches(Regex("\\d{6}")) && date.isNotBlank() && close > 0) code to ConceptBar(date, close, volume) else null
                }.groupBy { it.first }.mapValues { (_, rows) ->
                    rows.map { it.second }.distinctBy { it.date }.sortedBy { it.date }
                }
            }.getOrDefault(emptyMap())
        }
        bars = loaded
        barsLoaded = true
    }
    val stockDays = remember(members, bars) {
        members.mapNotNull { member ->
            val series = bars[member.code] ?: return@mapNotNull null
            if (series.size < 2) return@mapNotNull null
            val idx = series.lastIndex
            val last = series[idx]
            val previous = series[idx - 1]
            if (previous.close <= 0) return@mapNotNull null
            val start = (idx - 19).coerceAtLeast(0)
            val ma20 = series.subList(start, idx + 1).map { it.close }.average()
            val volumeStart = (idx - 20).coerceAtLeast(0)
            val previousVolumes = series.subList(volumeStart, idx).map { it.volume }.filter { it > 0 }
            val averageVolume = previousVolumes.average().takeIf { previousVolumes.isNotEmpty() && it > 0 } ?: 0.0
            ConceptStockDay(member.code, last.date, (last.close / previous.close - 1.0) * 100.0,
                if (averageVolume > 0) last.volume / averageVolume else 0.0, last.close > ma20)
        }
    }
    val stats = remember(members, stockDays) {
        members.groupBy { it.concept }.map { (concept, group) ->
            val rows = group.mapNotNull { member -> stockDays.firstOrNull { it.code == member.code } }
            val dates = rows.map { it.date }.distinct().sorted()
            val returns = rows.map { it.code to it.change }
            ConceptStat(concept, group.map { it.code }.distinct().size, rows.size,
                rows.count { it.change > 0 }, rows.map { it.change }.average().takeIf { it.isFinite() } ?: 0.0,
                rows.map { it.volumeRatio }.filter { it > 0 }.average().takeIf { it.isFinite() } ?: 0.0,
                rows.count { it.aboveMa20 }, if (dates.isEmpty()) "无行情日期" else if (dates.size == 1) dates.first() else "${dates.first()} ~ ${dates.last()}",
                returns.sortedByDescending { it.second }.take(3))
        }.sortedByDescending { it.averageReturn }
    }
    val matchedConcepts = members.filter { it.code == queryCode.filter(Char::isDigit).take(6) }.map { it.concept }.distinct()
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Text("概念板块分析", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("维护股票与概念的多对多关系，分析本地日线涨跌、量能和 MA20 广度。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("概念标签：${members.map { it.concept }.distinct().size} 个", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("成员关系：${members.size} 条 · 覆盖股票：${members.map { it.code }.distinct().size} 只${if (barsLoaded) "" else " · 正在后台读取行情"}", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("各股票采用各自最近两条日线计算涨跌，日期范围会显示在排名中；跨股票日期不一致会影响可比性。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("查询个股所属概念", color = Color.White, fontWeight = FontWeight.Bold)
            OutlinedTextField(queryCode, { queryCode = it.filter(Char::isDigit).take(6) }, modifier = Modifier.fillMaxWidth(), label = { Text("输入六位股票代码") }, singleLine = true)
            if (queryCode.length == 6) {
                Text(if (matchedConcepts.isEmpty()) "未登记概念归属" else "所属概念：${matchedConcepts.joinToString("、")}", color = Color(0xFF55C2A5), fontSize = 12.sp)
            }
        }
        item {
            Text("导入概念成员", color = Color.White, fontWeight = FontWeight.Bold)
            Text("每行格式：股票代码,概念名称。可重复股票代码以加入多个概念。例：300750,固态电池", color = Color(0xFF9EADBF), fontSize = 10.sp)
            OutlinedTextField(importText, { importText = it }, modifier = Modifier.fillMaxWidth().height(150.dp), label = { Text("粘贴 CSV 内容") }, minLines = 4)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val parsed = importText.lineSequence().mapNotNull { line ->
                        val p = line.trim().split(",")
                        if (p.size >= 2 && p[0].trim().matches(Regex("\\d{6}")) && p[1].trim().isNotBlank() && p[0].trim().lowercase() != "code")
                            ConceptMember(p[0].trim(), p[1].trim()) else null
                    }.toList()
                    if (parsed.isEmpty()) message = "没有有效记录，请检查六位代码和概念名称。"
                    else {
                        val merged = (members + parsed).distinctBy { "${it.code}|${it.concept}" }
                        val out = JSONArray()
                        merged.forEach { out.put(JSONObject().put("code", it.code).put("concept", it.concept)) }
                        prefs.edit().putString("concept_memberships", out.toString()).apply()
                        message = "已保存 ${parsed.size} 条导入记录，当前共 ${merged.size} 条关系。"
                        importText = ""
                        refresh++
                    }
                }) { Text("导入并保存") }
                OutlinedButton(onClick = { refresh++ }) { Text("刷新统计") }
            }
            if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 11.sp)
        }
        item { Text("概念板块强弱排名", color = Color.White, fontWeight = FontWeight.Bold) }
        if (stats.isEmpty()) item {
            Text("尚无概念成员关系。请导入你有来源依据的概念分类 CSV；本页面不会自动编造概念归属。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        }
        items(stats) { stat ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stat.concept, color = Color(0xFF55C2A5), fontWeight = FontWeight.Bold)
                    Text("成员 ${stat.members} 只 · 有行情样本 ${stat.samples} 只 · 上涨 ${stat.advancers} 只 · 站上 MA20 ${stat.aboveMa20} 只", color = Color.White, fontSize = 11.sp)
                    Text("样本平均涨跌：${if (stat.samples > 0) "%+.2f".format(stat.averageReturn) else "暂无"}% · 平均量能：${if (stat.volumeRatio > 0) "%.2f".format(stat.volumeRatio) + "倍" else "暂无"}", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("行情日期范围：${stat.dateRange}", color = Color(0xFF9EADBF), fontSize = 9.sp)
                    if (stat.leaders.isNotEmpty()) Text("样本领涨：" + stat.leaders.joinToString("、") { "${it.first} (${ "%+.2f".format(it.second) }%)" }, color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("数据边界：概念成员完全取自用户导入，不是交易所或 Tushare 官方完整概念库；行情来自本地历史日线，未校准停牌、复权、涨跌停及交易日期错位。量能以日线成交量字段计算，无法替代成交额和全市场资金流。样本不完整时不要将排名当作全市场热点或交易信号。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
