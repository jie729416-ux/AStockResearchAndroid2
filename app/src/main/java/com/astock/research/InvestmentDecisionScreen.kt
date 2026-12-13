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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private data class DecisionBar(val date: String, val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double)
private data class DecisionRow(
    val code: String, val name: String, val industry: String, val date: String, val close: Double,
    val change5d: Double?, val volumeRatio: Double, val ma20: Double, val ma60: Double,
    val rsi: Double, val atr: Double, val score: Int, val label: String, val reasons: List<String>
)

@Composable
internal fun InvestmentDecisionScreen(prefs: SharedPreferences) {
     val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var horizon by remember { mutableIntStateOf(20) }
    val rows = remember(refresh) {
        val identities = linkedMapOf<String, Pair<String, String>>()
        val master = runCatching { JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]") }.getOrDefault(JSONArray())
        for (i in 0 until master.length()) {
            val o = master.optJSONObject(i) ?: continue
            val code = o.optString("code")
            if (code.matches(Regex("\\d{6}"))) identities[code] = (o.optString("name").ifBlank { code }) to o.optString("industry").ifBlank { "未分类" }
        }
        prefs.getStringSet("custom_stocks", emptySet())?.forEach { raw ->
            val p = raw.split("\\t")
            if (p.size >= 3 && p[0].matches(Regex("\\d{6}"))) identities[p[0]] = p[1] to p[2]
        }
        val a = runCatching { JSONArray(HistoricalBarStore.from(context).readAllJson(prefs)) }.getOrDefault(JSONArray())
        val grouped = (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("code"); val date = o.optString("date")
            val open = o.optDouble("open", 0.0); val high = o.optDouble("high", 0.0)
            val low = o.optDouble("low", 0.0); val close = o.optDouble("close", 0.0)
            val volume = o.optDouble("volume", 0.0)
            if (!code.matches(Regex("\\d{6}")) || date.isBlank() || open <= 0 || close <= 0 ||
                high < max(open, close) || low > min(open, close) || low <= 0 || volume < 0) null
            else code to DecisionBar(date, open, high, low, close, volume)
        }.groupBy({ it.first }, { it.second }).mapValues { (_, bars) -> bars.distinctBy { it.date }.sortedBy { it.date } }
        grouped.mapNotNull { (code, bars) ->
            if (bars.size < 60) return@mapNotNull null
            val lastIndex = bars.lastIndex; val last = bars[lastIndex]; val closes = bars.map { it.close }
            val ma20 = closes.takeLast(20).average(); val ma60 = closes.takeLast(60).average()
            val change5 = (last.close / closes[lastIndex - 5] - 1.0) * 100.0
            val priorVolumes = bars.dropLast(1).takeLast(20).map { it.volume }.filter { it > 0 }
            val volumeRatio = if (priorVolumes.isNotEmpty() && priorVolumes.average() > 0) last.volume / priorVolumes.average() else 0.0
            val changes = (lastIndex - 13..lastIndex).map { bars[it].close - bars[it - 1].close }
            val gains = changes.filter { it > 0 }.sum() / changes.size
            val losses = -changes.filter { it < 0 }.sum() / changes.size
            val rsi = if (losses <= 0 && gains <= 0) 50.0 else if (losses <= 0) 100.0 else 100.0 - 100.0 / (1.0 + gains / losses)
            val trueRanges = (lastIndex - 13..lastIndex).map { i ->
                val previous = bars[i - 1].close
                max(bars[i].high - bars[i].low, max(abs(bars[i].high - previous), abs(bars[i].low - previous)))
            }
            val atr = trueRanges.average()
            var score = 0
            val reasons = mutableListOf<String>()
            if (last.close > ma20) { score += 20; reasons += "收盘价站上MA20" } else reasons += "收盘价低于MA20"
            if (ma20 > ma60) { score += 20; reasons += "MA20高于MA60，中期趋势偏强" } else reasons += "MA20未高于MA60"
            if (change5 > 0) { score += 10; reasons += "近5日涨幅为正" } else reasons += "近5日表现偏弱"
            if (volumeRatio in 1.0..2.5) { score += 15; reasons += "量能温和放大" }
            else if (volumeRatio > 2.5) { score += 8; reasons += "量能明显放大，需防冲高回落" }
            else reasons += "量能未明显改善"
            if (rsi in 45.0..70.0) { score += 20; reasons += "RSI处于相对均衡区间" }
            else if (rsi in 35.0..45.0) { score += 10; reasons += "RSI偏弱，等待确认" }
            else if (rsi > 80.0) reasons += "RSI偏热，追高风险较高"
            else reasons += "RSI动能偏弱或超卖，需等待反转确认"
            if (change5 in 0.0..8.0) score += 10
            if (last.close > ma20 && ma20 > ma60 && volumeRatio in 1.0..2.5 && rsi in 45.0..70.0) score += 5
            val label = when { score >= 75 -> "重点观察"; score >= 55 -> "趋势观察"; score >= 40 -> "等待确认"; else -> "风险偏高" }
            val identity = identities[code]
            DecisionRow(code, identity?.first ?: code, identity?.second ?: "未分类", last.date, last.close,
                change5, volumeRatio, ma20, ma60, rsi, atr, score, label, reasons)
        }.sortedWith(compareByDescending<DecisionRow> { it.score }.thenByDescending { it.change5d ?: -999.0 })
    }
    val filtered = rows.filter { query.isBlank() || it.code.contains(query.trim()) || it.name.contains(query.trim(), true) || it.industry.contains(query.trim(), true) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("智能投资决策 · 观察清单", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("基于本地历史日线生成趋势、动能、量能和风险价位参考；不是自动买卖指令。", color = Color(0xFF9EADBF), fontSize = 11.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf(5 to "短线", 20 to "中线", 60 to "长线").forEach { (days, label) ->
                    FilterChip(selected = horizon == days, onClick = { horizon = days }, label = { Text(label) })
                }
            }
            Text("观察期限 " + horizon + " 个交易日 · 有效样本 " + rows.size + " 只 · 数据日期 " + (rows.maxOfOrNull { it.date } ?: "暂无"),
                color = Color(0xFF55C2A5), fontSize = 11.sp)
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("搜索代码、名称或行业") }, singleLine = true)
            Button(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("重新分析本地数据") }
        }
        if (filtered.isEmpty()) item { Text("暂无满足条件的有效样本。请同步证券主数据，并导入至少60条有效日线。", color = Color(0xFFFFB36B), fontSize = 12.sp) }
        items(filtered.take(100), key = { it.code }) { row ->
            val stop = (row.close - 2.0 * row.atr).coerceAtLeast(0.01)
            val target = row.close + 4.0 * row.atr
            val color = when (row.label) { "重点观察" -> Color(0xFF55C2A5); "趋势观察" -> Color(0xFFB7C4D5); else -> Color(0xFFFFB36B) }
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(row.name + "（" + row.code + "）", color = Color.White, fontWeight = FontWeight.Bold)
                            Text(row.industry + " · " + row.date, color = Color(0xFF9EADBF), fontSize = 10.sp)
                        }
                        Text(row.label + " " + row.score + "分", color = color, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Text("收盘参考 ¥" + String.format(java.util.Locale.CHINA, "%.2f", row.close) +
                        " · 5日 " + String.format(java.util.Locale.CHINA, "%+.2f%%", row.change5d) +
                        " · 量比 " + String.format(java.util.Locale.CHINA, "%.2f", row.volumeRatio),
                        color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("MA20 ¥" + String.format(java.util.Locale.CHINA, "%.2f", row.ma20) +
                        " · MA60 ¥" + String.format(java.util.Locale.CHINA, "%.2f", row.ma60) +
                        " · RSI " + String.format(java.util.Locale.CHINA, "%.1f", row.rsi),
                        color = Color(0xFF9EADBF), fontSize = 10.sp)
                    Text("观察价位：参考止损 ¥" + String.format(java.util.Locale.CHINA, "%.2f", stop) +
                        " · 参考目标 ¥" + String.format(java.util.Locale.CHINA, "%.2f", target) +
                        "（ATR×2 / ATR×4，非个股保证价）", color = Color(0xFFFFC46B), fontSize = 10.sp)
                    row.reasons.forEach { Text("• " + it, color = Color(0xFFB7C4D5), fontSize = 10.sp) }
                    Text("观察期限 " + horizon + " 日仅用于观察计划；若趋势破坏、数据滞后或风险承受能力不匹配，应重新评估。",
                        color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("评分口径：趋势（MA20/MA60）、近5日动量、成交量比值和RSI规则加权；分数仅用于本机样本排序，不是收益概率或全市场排名。参考止损/目标以ATR估算，未考虑跳空、涨跌停、流动性、复权、手续费及用户持仓成本。缺少60条有效日线的股票不参与评分。",
                color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
