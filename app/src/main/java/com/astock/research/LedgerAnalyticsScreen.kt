package com.astock.research

import android.content.SharedPreferences
import org.json.JSONArray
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

private data class LedgerTrade(
    val id: Long, val date: String, val side: String, val code: String, val name: String,
    val shares: Long, val price: Double, val fees: Double
)
private data class LedgerPosition(
    val code: String, val name: String, val shares: Long, val averageCost: Double,
    val costValue: Double, val referencePrice: Double?, val unrealized: Double?
)

@Composable
internal fun LedgerAnalyticsScreen(prefs: SharedPreferences) {
    val rawTrades = prefs.getString("trade_journal", "[]") ?: "[]"
    val rawQuotes = prefs.getString("manual_quotes", "[]") ?: "[]"
    val trades = remember(rawTrades) {
        runCatching {
            val a = JSONArray(rawTrades)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                LedgerTrade(o.getLong("id"), o.getString("date"), o.getString("side"), o.getString("code"),
                    o.getString("name"), o.getLong("shares"), o.getDouble("price"), o.getDouble("fees"))
            }.sortedWith(compareBy<LedgerTrade> { it.date }.thenBy { it.id })
        }.getOrDefault(emptyList())
    }
    val quotes = remember(rawQuotes) {
        runCatching {
            val a = JSONArray(rawQuotes)
            (0 until a.length()).associate { i ->
                val o = a.getJSONObject(i)
                o.getString("code") to o.getDouble("price")
            }
        }.getOrDefault(emptyMap())
    }

    val positions = mutableListOf<LedgerPosition>()
    val issues = mutableListOf<String>()
    var realized = 0.0
    var buyGross = 0.0
    var sellGross = 0.0
    var feesTotal = 0.0
    trades.groupBy { it.code }.toSortedMap().forEach { (code, rows) ->
        var quantity = 0L
        var averageCost = 0.0
        var name = rows.lastOrNull()?.name ?: code
        rows.forEach { t ->
            name = t.name
            feesTotal += t.fees
            if (t.side == "买入") {
                buyGross += t.shares * t.price
                val nextQty = quantity + t.shares
                if (nextQty > 0) averageCost = (quantity * averageCost + t.shares * t.price + t.fees) / nextQty
                quantity = nextQty
            } else if (t.side == "卖出") {
                sellGross += t.shares * t.price
                if (t.shares > quantity) {
                    issues.add("${t.date} ${t.name}（${t.code}）：卖出 ${t.shares} 股，但此前可用流水持仓只有 ${quantity} 股；该笔未计入收益。")
                } else {
                    realized += t.shares * (t.price - averageCost) - t.fees
                    quantity -= t.shares
                    if (quantity == 0L) averageCost = 0.0
                }
            }
        }
        if (quantity > 0) {
            val ref = quotes[code]
            val costValue = quantity * averageCost
            positions.add(LedgerPosition(code, name, quantity, averageCost, costValue, ref, ref?.let { quantity * (it - averageCost) }))
        }
    }
    val unrealized = positions.mapNotNull { it.unrealized }.sum()
    val pricedValue = positions.filter { it.referencePrice != null }.sumOf { it.shares * (it.referencePrice ?: 0.0) }
    val netCashFlow = sellGross - buyGross - feesTotal

    Column(Modifier.fillMaxSize()) {
        Text("收益与持仓分析", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("由本地交易流水重建 · 加权平均成本法", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            LedgerMetric("已实现盈亏估算", realized, Modifier.weight(1f), true)
            LedgerMetric("未实现盈亏估算", unrealized, Modifier.weight(1f), true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            LedgerMetric("买入成交额", buyGross, Modifier.weight(1f))
            LedgerMetric("卖出成交额", sellGross, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            LedgerMetric("累计费用", feesTotal, Modifier.weight(1f))
            LedgerMetric("交易净现金流", netCashFlow, Modifier.weight(1f), true)
        }
        Text("流水重建持仓（${positions.size} 只）", color = Color.White, fontWeight = FontWeight.Bold)
        if (positions.isEmpty()) {
            Text("没有可重建的剩余持仓。请先在“交易记录”录入买入流水。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(positions, key = { it.code }) { p ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("${p.name}（${p.code}）", color = Color.White, fontWeight = FontWeight.Bold)
                            Text("剩余 ${p.shares} 股 · 加权成本 ¥${fmtLedger(p.averageCost)}", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            Text("剩余成本金额 ¥${fmtLedger(p.costValue)}", color = Color.White, fontSize = 12.sp)
                            if (p.referencePrice != null) {
                                Text("最近导入参考价 ¥${fmtLedger(p.referencePrice)} · 未实现盈亏 ¥${fmtLedger(p.unrealized ?: 0.0)}",
                                    color = if ((p.unrealized ?: 0.0) >= 0) Color(0xFF55C2A5) else Color(0xFFFF8B80), fontSize = 11.sp)
                            } else {
                                Text("尚无匹配的导入行情快照，未计算未实现盈亏。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
        if (issues.isNotEmpty()) {
            Text("流水异常（${issues.size}）", color = Color(0xFFFFB36B), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            issues.take(5).forEach { Text("• $it", color = Color(0xFFFFB36B), fontSize = 10.sp) }
        }
        Text("口径说明：买入费用计入加权成本，卖出费用从已实现盈亏扣除；卖出超出此前买入数量的记录会标记且不计入收益。未考虑分红、送转股、配股、税务差异、融资融券、跨账户转入转出等。未实现盈亏只使用最近导入的手动行情快照。结果仅供记录分析。", color = Color(0xFF9EADBF), fontSize = 10.sp)
    }
}

@Composable
private fun LedgerMetric(title: String, value: Double, modifier: Modifier = Modifier, colorize: Boolean = false) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(9.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text("¥${fmtLedger(value)}", color = if (colorize && value < 0) Color(0xFFFF8B80) else Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

private fun fmtLedger(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
