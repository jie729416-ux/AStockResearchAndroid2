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

private data class Holding(val code: String, val name: String, val shares: Long, val cost: Double, val referencePrice: Double)

@Composable
internal fun PortfolioScreen(prefs: SharedPreferences) {
    var cashText by remember { mutableStateOf(prefs.getString("portfolio_cash", "0") ?: "0") }
    var holdings by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("portfolio_holdings", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Holding(o.getString("code"), o.getString("name"), o.getLong("shares"), o.getDouble("cost"), o.getDouble("referencePrice"))
            }
        }.getOrDefault(emptyList()))
    }
    var showAdd by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var shares by remember { mutableStateOf("") }
    var cost by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }

    fun persist(next: List<Holding>) {
        holdings = next
        val a = JSONArray()
        next.forEach { h -> a.put(JSONObject().put("code", h.code).put("name", h.name).put("shares", h.shares).put("cost", h.cost).put("referencePrice", h.referencePrice)) }
        prefs.edit().putString("portfolio_holdings", a.toString()).apply()
    }

    val cash = cashText.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
    val marketValue = holdings.sumOf { it.shares * it.referencePrice }
    val costValue = holdings.sumOf { it.shares * it.cost }
    val totalAssets = cash + marketValue
    val profit = marketValue - costValue
    val profitPct = if (costValue > 0) profit / costValue * 100.0 else 0.0

    Column(Modifier.fillMaxSize()) {
        Text("投资组合", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("本地持仓台账 · 价格由你手动维护，不是实时行情", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = cashText, onValueChange = { v -> cashText = v.filter { it.isDigit() || it == '.' }; prefs.edit().putString("portfolio_cash", cashText).apply() }, modifier = Modifier.fillMaxWidth(), label = { Text("可用现金（元）") }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryTile("组合参考总资产", totalAssets, Modifier.weight(1f))
            SummaryTile("持仓参考市值", marketValue, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryTile("持仓浮动盈亏", profit, Modifier.weight(1f), true)
            SummaryTile("持仓盈亏比例", profitPct, Modifier.weight(1f), false, true)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("持仓明细（\${holdings.size}）", color = Color.White, fontWeight = FontWeight.Bold)
            TextButton(onClick = { showAdd = true }) { Text("＋ 添加持仓") }
        }
        if (holdings.isEmpty()) {
            Text("还没有持仓记录。添加股票后，可查看成本、参考市值和盈亏。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                items(holdings, key = { it.code }) { h ->
                    val value = h.shares * h.referencePrice
                    val pnl = h.shares * (h.referencePrice - h.cost)
                    val weight = if (totalAssets > 0) value / totalAssets * 100 else 0.0
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text(h.name, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("\${h.code} · \${h.shares} 股", color = Color(0xFF9EADBF), fontSize = 11.sp)
                                }
                                TextButton(onClick = { persist(holdings.filterNot { it.code == h.code }) }) { Text("删除", color = Color(0xFFFFB36B)) }
                            }
                            Text("成本 ¥\${fmt(h.cost)}  |  参考价 ¥\${fmt(h.referencePrice)}", color = Color(0xFF9EADBF), fontSize = 12.sp)
                            Text("参考市值 ¥\${fmt(value)}  |  盈亏 ¥\${fmt(pnl)}", color = if (pnl >= 0) Color(0xFF55C2A5) else Color(0xFFFF8B80), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("组合占比 \${fmt(weight)}%", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            TextButton(onClick = { code = h.code; name = h.name; shares = h.shares.toString(); cost = h.cost.toString(); price = h.referencePrice.toString(); showAdd = true }) { Text("修改持仓", color = Color(0xFF55C2A5)) }
                        }
                    }
                }
            }
        }
        Text("计算口径：持仓盈亏 = 持股数 ×（手动参考价 − 成本价）。未计手续费、税费、分红、融资负债和公司行动；参考总资产不等同于券商账户资产。", color = Color(0xFF9EADBF), fontSize = 10.sp)
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(if (holdings.any { it.code == code }) "修改持仓" else "添加持仓") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("六位股票代码") }, singleLine = true)
                    OutlinedTextField(name, { name = it.take(24) }, label = { Text("股票名称") }, singleLine = true)
                    OutlinedTextField(shares, { shares = it.filter(Char::isDigit) }, label = { Text("持有股数") }, singleLine = true)
                    OutlinedTextField(cost, { cost = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("持仓成本价（元）") }, singleLine = true)
                    OutlinedTextField(price, { price = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("手动参考价（元）") }, singleLine = true)
                    if (message.isNotBlank()) Text(message, color = Color(0xFFFFB36B), fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = shares.toLongOrNull()
                    val c = cost.toDoubleOrNull()
                    val p = price.toDoubleOrNull()
                    if (!code.matches(Regex("\\d{6}")) || name.isBlank() || n == null || n <= 0 || c == null || c <= 0 || p == null || p < 0) {
                        message = "请检查代码、名称、股数和价格。"
                    } else {
                        val h = Holding(code, name.trim(), n, c, p)
                        persist((holdings.filterNot { it.code == code } + h).sortedBy { it.code })
                        code = ""; name = ""; shares = ""; cost = ""; price = ""; message = ""; showAdd = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false; message = "" }) { Text("取消") } }
        )
    }
}

@Composable
private fun SummaryTile(title: String, value: Double, modifier: Modifier = Modifier, colorize: Boolean = false, percent: Boolean = false) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text(if (percent) "\${fmt(value)}%" else "¥\${fmt(value)}", color = if (colorize && value < 0) Color(0xFFFF8B80) else Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}

private fun fmt(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
