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

private data class PriceAlertRule(
    val code: String, val name: String, val operator: String, val threshold: Double, val enabled: Boolean
)

@Composable
internal fun PriceAlertScreen(prefs: SharedPreferences) {
    var rules by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("price_alert_rules", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                PriceAlertRule(o.getString("code"), o.getString("name"), o.getString("operator"), o.getDouble("threshold"), o.optBoolean("enabled", true))
            }.sortedBy { it.code }
        }.getOrDefault(emptyList()))
    }
    val rawQuotes = prefs.getString("manual_quotes", "[]") ?: "[]"
    val quoteMap = remember(rawQuotes) {
        runCatching {
            val a = JSONArray(rawQuotes)
            (0 until a.length()).associate { i ->
                val o = a.getJSONObject(i)
                o.getString("code") to o.getDouble("price")
            }
        }.getOrDefault(emptyMap())
    }
    var showAdd by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var operator by remember { mutableStateOf(">") }
    var threshold by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }

    fun persist(next: List<PriceAlertRule>) {
        rules = next
        val a = JSONArray()
        next.forEach { r ->
            a.put(JSONObject().put("code", r.code).put("name", r.name).put("operator", r.operator)
                .put("threshold", r.threshold).put("enabled", r.enabled))
        }
        prefs.edit().putString("price_alert_rules", a.toString()).apply()
    }

    val triggered = rules.count { r ->
        val p = quoteMap[r.code]
        r.enabled && p != null && if (r.operator == ">") p >= r.threshold else p <= r.threshold
    }

    Column(Modifier.fillMaxSize()) {
        Text("价格阈值预警", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("使用导入的行情快照检查规则 · 非实时监控", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlertMetric("规则数量", rules.size.toString(), Modifier.weight(1f))
            AlertMetric("当前触发", triggered.toString(), Modifier.weight(1f), triggered > 0)
        }
        Button(onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth()) { Text("＋ 新建价格预警") }
        Text("导入新 CSV 行情快照后，重新进入本页即可按最新已导入价格检查阈值。", color = Color(0xFF9EADBF), fontSize = 10.sp)
        if (rules.isEmpty()) {
            Text("暂无规则。添加代码、条件和价格阈值即可开始检查。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(rules, key = { it.code }) { r ->
                    val p = quoteMap[r.code]
                    val hit = r.enabled && p != null && if (r.operator == ">") p >= r.threshold else p <= r.threshold
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text("${r.name}（${r.code}）", color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("条件：价格 ${if (r.operator == ">") "≥" else "≤"} ¥${String.format(Locale.CHINA, "%.3f", r.threshold)}", color = Color(0xFF9EADBF), fontSize = 11.sp)
                                }
                                TextButton(onClick = { persist(rules.filterNot { it.code == r.code }) }) { Text("删除", color = Color(0xFFFFB36B)) }
                            }
                            when {
                                !r.enabled -> Text("规则已停用", color = Color(0xFF9EADBF), fontSize = 11.sp)
                                p == null -> Text("暂无该股票的导入行情快照", color = Color(0xFFFFB36B), fontSize = 11.sp)
                                hit -> Text("已触发 · 最近导入价格 ¥${String.format(Locale.CHINA, "%.3f", p)}", color = Color(0xFF55C2A5), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                else -> Text("未触发 · 最近导入价格 ¥${String.format(Locale.CHINA, "%.3f", p)}", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
        Text("规则不会在后台运行，也不会自动联网、监控或发送通知。触发判断只针对本地保存的最近一次行情快照。", color = Color(0xFFFFB36B), fontSize = 10.sp)
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("新建价格预警") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("六位股票代码") }, singleLine = true)
                    OutlinedTextField(name, { name = it.take(24) }, label = { Text("股票名称") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        FilterChip(selected = operator == ">", onClick = { operator = ">" }, label = { Text("价格 ≥ 阈值") })
                        FilterChip(selected = operator == "<", onClick = { operator = "<" }, label = { Text("价格 ≤ 阈值") })
                    }
                    OutlinedTextField(threshold, { threshold = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("阈值价格（元）") }, singleLine = true)
                    if (message.isNotBlank()) Text(message, color = Color(0xFFFFB36B), fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = threshold.toDoubleOrNull()
                    if (!code.matches(Regex("\\d{6}")) || name.isBlank() || v == null || v <= 0) {
                        message = "请填写有效的六位代码、名称和大于 0 的价格。"
                    } else {
                        persist(rules.filterNot { it.code == code } + PriceAlertRule(code, name.trim(), operator, v, true))
                        code = ""; name = ""; threshold = ""; operator = ">"; message = ""; showAdd = false
                    }
                }) { Text("保存规则") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false; message = "" }) { Text("取消") } }
        )
    }
}

@Composable
private fun AlertMetric(title: String, value: String, modifier: Modifier = Modifier, warning: Boolean = false) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text(value, color = if (warning) Color(0xFF55C2A5) else Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
    }
}
