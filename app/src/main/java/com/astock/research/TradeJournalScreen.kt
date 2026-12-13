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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class TradeEntry(
    val id: Long, val date: String, val side: String, val code: String, val name: String,
    val shares: Long, val price: Double, val fees: Double, val note: String
)

@Composable
internal fun TradeJournalScreen(prefs: SharedPreferences) {
    var trades by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("trade_journal", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                TradeEntry(o.getLong("id"), o.getString("date"), o.getString("side"), o.getString("code"),
                    o.getString("name"), o.getLong("shares"), o.getDouble("price"), o.getDouble("fees"), o.optString("note"))
            }.sortedByDescending { it.id }
        }.getOrDefault(emptyList()))
    }
    var showAdd by remember { mutableStateOf(false) }
    var side by remember { mutableStateOf("买入") }
    var date by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var shares by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var fees by remember { mutableStateOf("0") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun save(next: List<TradeEntry>) {
        trades = next.sortedByDescending { it.id }
        val a = JSONArray()
        trades.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("date", t.date).put("side", t.side).put("code", t.code)
                .put("name", t.name).put("shares", t.shares).put("price", t.price).put("fees", t.fees).put("note", t.note))
        }
        prefs.edit().putString("trade_journal", a.toString()).apply()
    }

    val buyAmount = trades.filter { it.side == "买入" }.sumOf { it.shares * it.price }
    val sellAmount = trades.filter { it.side == "卖出" }.sumOf { it.shares * it.price }
    val totalFees = trades.sumOf { it.fees }

    Column(Modifier.fillMaxSize()) {
        Text("交易记录", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("本地交易流水 · 手工录入，不与券商账户同步", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TradeSummary("买入成交额", buyAmount, Modifier.weight(1f))
            TradeSummary("卖出成交额", sellAmount, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TradeSummary("累计费用", totalFees, Modifier.weight(1f))
            TradeSummary("记录笔数", trades.size.toDouble(), Modifier.weight(1f), true)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("流水明细", color = Color.White, fontWeight = FontWeight.Bold)
            TextButton(onClick = { showAdd = true }) { Text("＋ 记录交易") }
        }
        if (trades.isEmpty()) {
            Text("暂无交易记录。你可以手动录入买入和卖出流水。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(trades, key = { it.id }) { t ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${t.side} · ${t.name}（${t.code}）", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                TextButton(onClick = { save(trades.filterNot { it.id == t.id }) }) { Text("删除", color = Color(0xFFFFB36B)) }
                            }
                            Text("${t.date}  |  ${t.shares} 股 × ¥${fmtTrade(t.price)}", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            Text("成交金额 ¥${fmtTrade(t.shares * t.price)}  ·  费用 ¥${fmtTrade(t.fees)}", color = Color(0xFF55C2A5), fontSize = 12.sp)
                            if (t.note.isNotBlank()) Text(t.note, color = Color(0xFF9EADBF), fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        Text("统计仅汇总录入流水的成交额与费用，不计算已实现盈亏；完整收益核算还需处理持仓批次、手续费规则、分红、送转股和公司行动。", color = Color(0xFF9EADBF), fontSize = 10.sp)
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("新增交易流水") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = side == "买入", onClick = { side = "买入" }, label = { Text("买入") })
                        FilterChip(selected = side == "卖出", onClick = { side = "卖出" }, label = { Text("卖出") })
                    }
                    OutlinedTextField(date, { date = it.take(10) }, label = { Text("交易日期 YYYY-MM-DD") }, singleLine = true)
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("股票代码") }, singleLine = true)
                    OutlinedTextField(name, { name = it.take(24) }, label = { Text("股票名称") }, singleLine = true)
                    OutlinedTextField(shares, { shares = it.filter(Char::isDigit) }, label = { Text("成交股数") }, singleLine = true)
                    OutlinedTextField(price, { price = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("成交价格（元）") }, singleLine = true)
                    OutlinedTextField(fees, { fees = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("手续费及税费（元）") }, singleLine = true)
                    OutlinedTextField(note, { note = it.take(200) }, label = { Text("交易理由 / 备注（可选）") }, minLines = 2)
                    if (error.isNotBlank()) Text(error, color = Color(0xFFFFB36B), fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = shares.toLongOrNull()
                    val p = price.toDoubleOrNull()
                    val f = fees.toDoubleOrNull()
                    val validDate = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { isLenient = false }.parse(date) != null }.getOrDefault(false)
                    if (!code.matches(Regex("\\d{6}")) || name.isBlank() || n == null || n <= 0 || p == null || p <= 0 || f == null || f < 0 || !validDate) {
                        error = "请检查日期、六位代码、名称、股数和价格。"
                    } else {
                        save(trades + TradeEntry(System.currentTimeMillis(), date, side, code, name.trim(), n, p, f, note.trim()))
                        side = "买入"; date = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
                        code = ""; name = ""; shares = ""; price = ""; fees = "0"; note = ""; error = ""; showAdd = false
                    }
                }) { Text("保存流水") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false; error = "" }) { Text("取消") } }
        )
    }
}

@Composable
private fun TradeSummary(title: String, value: Double, modifier: Modifier = Modifier, count: Boolean = false) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text(if (count) value.toInt().toString() else "¥${fmtTrade(value)}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

private fun fmtTrade(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
