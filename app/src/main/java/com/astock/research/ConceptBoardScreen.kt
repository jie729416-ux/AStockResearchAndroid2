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
import org.json.JSONObject

private data class ConceptMember(val code: String, val concept: String)
private data class ConceptStat(val concept: String, val members: Int, val samples: Int, val advancers: Int, val averageReturn: Double, val leaders: List<Pair<String, Double>>)

@Composable
internal fun ConceptBoardScreen(prefs: SharedPreferences) {
    var refresh by remember { mutableIntStateOf(0) }
    var importText by remember { mutableStateOf("") }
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
    val bars = remember(refresh) {
        val array = JSONArray(prefs.getString("historical_bars", "[]") ?: "[]")
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("code")
            val date = o.optString("date")
            val close = o.optDouble("close", 0.0)
            if (code.matches(Regex("\\d{6}")) && date.isNotBlank() && close > 0) Triple(code, date, close) else null
        }.groupBy { it.first }.mapValues { (_, rows) -> rows.distinctBy { it.second }.sortedBy { it.second } }
    }
    val stats = remember(members, bars) {
        members.groupBy { it.concept }.map { (concept, group) ->
            val returns = group.mapNotNull { member ->
                val series = bars[member.code] ?: return@mapNotNull null
                if (series.size < 2) return@mapNotNull null
                val last = series.last()
                val previous = series[series.lastIndex - 1]
                if (last.second != previous.second || previous.third <= 0) null
                else member.code to ((last.third / previous.third - 1.0) * 100.0)
            }
            ConceptStat(concept, group.map { it.code }.distinct().size, returns.size,
                returns.count { it.second > 0 }, returns.map { it.second }.average().takeIf { it.isFinite() } ?: 0.0,
                returns.sortedByDescending { it.second }.take(3))
        }.sortedByDescending { it.averageReturn }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Text("概念板块分析", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("维护股票与概念的多对多关系，并按本地日线汇总样本涨跌表现。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("概念标签：${members.map { it.concept }.distinct().size} 个", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("成员关系：${members.size} 条 · 覆盖股票：${members.map { it.code }.distinct().size} 只", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("板块排名基于每只股票最近两条本地日线；不同股票日期不一致时结果仅供参考。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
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
                    Text("成员 ${stat.members} 只 · 有行情样本 ${stat.samples} 只 · 上涨 ${stat.advancers} 只", color = Color.White, fontSize = 11.sp)
                    Text("样本平均涨跌：${if (stat.samples > 0) "%+.2f".format(stat.averageReturn) else "暂无"}%", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    if (stat.leaders.isNotEmpty()) Text("样本领涨：${stat.leaders.joinToString("、") { "${it.first} (${"%+.2f".format(it.second)}%)" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("数据边界：概念成员完全取自用户导入，不是交易所或 Tushare 官方完整概念库；行情来自本地历史日线，未校准停牌、复权、涨跌停及交易日期错位。样本不完整时不要将排名当作全市场热点或交易信号。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
