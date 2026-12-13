package com.astock.research

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private data class RiskPosition(val code: String, val name: String, val shares: Long, val avgCost: Double, val referencePrice: Double, val isImported: Boolean)

@Composable
internal fun PortfolioRiskScreen(prefs: SharedPreferences) {
    val rawTrades = prefs.getString("trade_journal", "[]") ?: "[]"
    val rawQuotes = prefs.getString("manual_quotes", "[]") ?: "[]"
    var ledgerIssues by remember(rawTrades, rawQuotes) { mutableStateOf(emptyList<String>()) }
    val positions = remember(rawTrades, rawQuotes) {
        val quoteMap = runCatching {
            val a = JSONArray(rawQuotes)
            (0 until a.length()).associate { i -> val o = a.getJSONObject(i); o.getString("code") to o.getDouble("price") }
        }.getOrDefault(emptyMap())
        runCatching {
            val a = JSONArray(rawTrades)
            val rows = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Triple(o.getString("code"), o.getString("name"), o)
            }.groupBy { it.first }
            val issues = mutableListOf<String>()
            rows.mapNotNull { (code, group) ->
                var qty = 0L
                var avg = 0.0
                var name = code
                group.sortedWith(compareBy<Triple<String, String, JSONObject>> { it.third.optString("date") }.thenBy { it.third.optLong("id") }).forEach { item ->
                    val row = item.third
                    val side = row.getString("side")
                    val n = row.getLong("shares")
                    val price = row.getDouble("price")
                    val fee = row.getDouble("fees")
                    name = row.getString("name")
                    if (side == "买入") {
                        val next = qty + n
                        avg = if (next > 0) (qty * avg + n * price + fee) / next else 0.0
                        qty = next
                    } else if (side == "卖出") {
                        if (n > qty) { issues.add(code + "：卖出超出此前可用持仓，该笔未计入重建。") }
                        else { qty -= n; if (qty == 0L) avg = 0.0 }
                    }
                }
                if (qty > 0) {
                    val imported = quoteMap[code]
                    RiskPosition(code, name, qty, avg, imported ?: avg, imported != null)
                } else null
            }.sortedByDescending { it.shares * it.referencePrice }.also { ledgerIssues = issues }
        }.getOrDefault(emptyList())
    }

    var cash by remember { mutableStateOf(prefs.getString("risk_cash", "0") ?: "0") }
    var maxPosition by remember { mutableStateOf(prefs.getString("risk_max_position", "20") ?: "20") }
    var maxRisk by remember { mutableStateOf(prefs.getString("risk_max_total", "2") ?: "2") }
    var stopPrices by remember {
        mutableStateOf(runCatching {
            val o = JSONObject(prefs.getString("risk_stop_prices", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.getDouble(it).toString() }
        }.getOrDefault(emptyMap()))
    }

    fun persistStops(next: Map<String, String>) {
        stopPrices = next
        val o = JSONObject()
        next.forEach { (k, v) -> v.toDoubleOrNull()?.let { o.put(k, it) } }
        prefs.edit().putString("risk_stop_prices", o.toString()).apply()
    }

    val cashValue = cash.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
    val positionValue = positions.sumOf { it.shares * it.referencePrice }
    val totalValue = cashValue + positionValue
    val totalRisk = positions.sumOf { p ->
        val stop = stopPrices[p.code]?.toDoubleOrNull() ?: 0.0
        if (stop > 0 && stop < p.referencePrice) p.shares * (p.referencePrice - stop) else 0.0
    }
    val riskPct = if (totalValue > 0) totalRisk / totalValue * 100 else 0.0
    val maxPositionPct = maxPosition.toDoubleOrNull() ?: 20.0
    val maxRiskPct = maxRisk.toDoubleOrNull() ?: 2.0

    Column(Modifier.fillMaxSize()) {
        Text("组合风险面板", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("按交易流水重建持仓 · 止损价与现金由用户维护", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(7.dp))
        OutlinedTextField(cash, { cash = it.filter { c -> c.isDigit() || c == '.' }; prefs.edit().putString("risk_cash", cash).apply() },
            modifier = Modifier.fillMaxWidth(), label = { Text("组合现金（元）") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            OutlinedTextField(maxPosition, { maxPosition = it.filter { c -> c.isDigit() || c == '.' }; prefs.edit().putString("risk_max_position", maxPosition).apply() },
                modifier = Modifier.weight(1f), label = { Text("单股占比上限 %") }, singleLine = true)
            OutlinedTextField(maxRisk, { maxRisk = it.filter { c -> c.isDigit() || c == '.' }; prefs.edit().putString("risk_max_total", maxRisk).apply() },
                modifier = Modifier.weight(1f), label = { Text("组合止损风险上限 %") }, singleLine = true)
        }
        if (ledgerIssues.isNotEmpty()) {
            Text("交易流水异常：" + ledgerIssues.size + " 项", color = Color(0xFFFFB36B), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            ledgerIssues.take(4).forEach { Text("• " + it, color = Color(0xFFFFB36B), fontSize = 10.sp) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            RiskMetric("参考总资产", totalValue, Modifier.weight(1f))
            RiskMetric("持仓参考市值", positionValue, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            RiskMetric("止损风险金额", totalRisk, Modifier.weight(1f), true)
            RiskMetric("止损风险占比", riskPct, Modifier.weight(1f), true, true)
        }
        if (positions.isEmpty()) {
            Text("没有可分析的流水持仓。请先录入买入交易。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(positions, key = { it.code }) { p ->
                    val value = p.shares * p.referencePrice
                    val weight = if (totalValue > 0) value / totalValue * 100 else 0.0
                    val stop = stopPrices[p.code]?.toDoubleOrNull() ?: 0.0
                    val risk = if (stop > 0 && stop < p.referencePrice) p.shares * (p.referencePrice - stop) else 0.0
                    val concentrationAlert = weight > maxPositionPct
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text("${p.name}（${p.code}）", color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("${p.shares} 股 · 参考价 ${if (p.isImported) "CSV 导入" else "成本价替代"} ¥${fmtRisk(p.referencePrice)}",
                                        color = Color(0xFF9EADBF), fontSize = 10.sp)
                                }
                                Text("${fmtRisk(weight)}%", color = if (concentrationAlert) Color(0xFFFFB36B) else Color.White, fontWeight = FontWeight.Bold)
                            }
                            Text("参考市值 ¥${fmtRisk(value)} · 加权成本 ¥${fmtRisk(p.avgCost)}", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            OutlinedTextField(
                                value = stopPrices[p.code] ?: "",
                                onValueChange = { v -> persistStops(stopPrices + (p.code to v.filter { c -> c.isDigit() || c == '.' })) },
                                modifier = Modifier.fillMaxWidth(), label = { Text("止损参考价（元，手动设置）") }, singleLine = true
                            )
                            Text(if (risk > 0) "该持仓止损风险估算：¥${fmtRisk(risk)}" else "未设置有效止损价，暂不计入止损风险金额。",
                                color = if (risk > 0) Color(0xFFFFB36B) else Color(0xFF9EADBF), fontSize = 10.sp)
                            if (concentrationAlert) Text("超过你设置的单股占比上限。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                        }
                    }
                }
            }
        }
        if (riskPct > maxRiskPct) Text("组合止损风险超过你设置的上限。", color = Color(0xFFFFB36B), fontSize = 11.sp)
        Text("参考价优先使用最近导入的 CSV 快照；没有快照时暂以加权成本代替，不能视为当前市价。未设置止损价的仓位不计入止损风险。未考虑跳空、流动性、费用、停牌、涨跌停及衍生品敞口。", color = Color(0xFF9EADBF), fontSize = 10.sp)
    }
}

@Composable
private fun RiskMetric(title: String, value: Double, modifier: Modifier = Modifier, warning: Boolean = false, percent: Boolean = false) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(9.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text(if (percent) "${fmtRisk(value)}%" else "¥${fmtRisk(value)}",
                color = if (warning && value > 0) Color(0xFFFFB36B) else Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

private fun fmtRisk(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
