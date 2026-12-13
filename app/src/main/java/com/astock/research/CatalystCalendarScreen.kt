package com.astock.research

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.clickable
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
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

private data class CatalystEvent(
    val id: Long, val code: String, val name: String, val date: String,
    val category: String, val note: String, val status: String
)

@Composable
internal fun CatalystCalendarScreen(prefs: SharedPreferences) {
    var events by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("catalyst_events", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                CatalystEvent(o.getLong("id"), o.getString("code"), o.getString("name"), o.getString("date"),
                    o.optString("category"), o.optString("note"), o.optString("status", "计划中"))
            }.sortedBy { it.date }
        }.getOrDefault(emptyList()))
    }
    var showForm by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(LocalDate.now().plusDays(7).toString()) }
    var category by remember { mutableStateOf("业绩 / 财报") }
    var note by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("计划中") }
    var message by remember { mutableStateOf("") }

    fun persist(next: List<CatalystEvent>) {
        events = next.sortedWith(compareBy<CatalystEvent> { it.date }.thenBy { it.id })
        val a = JSONArray()
        events.forEach { e ->
            a.put(JSONObject().put("id", e.id).put("code", e.code).put("name", e.name).put("date", e.date)
                .put("category", e.category).put("note", e.note).put("status", e.status))
        }
        prefs.edit().putString("catalyst_events", a.toString()).apply()
    }
    fun clearForm() {
        editingId = null; code = ""; name = ""; date = LocalDate.now().plusDays(7).toString()
        category = "业绩 / 财报"; note = ""; status = "计划中"; message = ""
    }
    fun load(e: CatalystEvent) {
        editingId = e.id; code = e.code; name = e.name; date = e.date
        category = e.category; note = e.note; status = e.status; message = "正在编辑事件"
    }

    val upcoming = events.count { it.status == "计划中" && runCatching { !LocalDate.parse(it.date).isBefore(LocalDate.now()) }.getOrDefault(false) }
    Column(Modifier.fillMaxSize()) {
        Text("催化剂事件日历", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("跟踪业绩、股东大会、产品发布、政策和行业事件 · 本地记录", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(7.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CatalystMetric("事件总数", events.size.toString(), Modifier.weight(1f))
            CatalystMetric("待跟踪", upcoming.toString(), Modifier.weight(1f))
        }
        Button(onClick = { clearForm(); showForm = true }, modifier = Modifier.fillMaxWidth()) { Text("＋ 添加催化剂事件") }
        if (events.isEmpty()) {
            Text("暂无事件。添加日期和跟踪事项后，可在此按时间排序查看。", color = Color(0xFF9EADBF), fontSize = 12.sp)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(events, key = { it.id }) { e ->
                    val days = runCatching { ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(e.date)) }.getOrDefault(0)
                    val countdown = when {
                        e.status == "已取消" -> "已取消"
                        e.status == "已发生" -> "已发生"
                        days > 0 -> "还有 ${days} 天"
                        days == 0L -> "今天"
                        else -> "已过期 ${-days} 天"
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp),
                        modifier = Modifier.fillMaxWidth().clickable { load(e); showForm = true }) {
                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.name, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("${e.code} · ${e.category}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                                }
                                Text(countdown, color = if (days in 0L..7L && e.status == "计划中") Color(0xFFFFB36B) else Color(0xFF55C2A5), fontSize = 11.sp)
                            }
                            Text("${e.date} · ${e.status}", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            if (e.note.isNotBlank()) Text(e.note, color = Color(0xFFCFD8E3), fontSize = 11.sp, maxLines = 3)
                            Text("点击编辑事件", color = Color(0xFF9EADBF), fontSize = 9.sp)
                        }
                    }
                }
            }
        }
        Text("本页仅提供日期清单和手动状态跟踪，不会读取交易所日历、自动校验公告日期或发送系统提醒。", color = Color(0xFFFFB36B), fontSize = 10.sp)
    }

    if (showForm) {
        AlertDialog(
            onDismissRequest = { showForm = false; clearForm() },
            title = { Text(if (editingId == null) "添加催化剂事件" else "编辑催化剂事件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("六位股票代码") }, singleLine = true)
                    OutlinedTextField(name, { name = it.take(30) }, label = { Text("事件名称 / 股票名称") }, singleLine = true)
                    OutlinedTextField(date, { date = it.take(10) }, label = { Text("日期 YYYY-MM-DD") }, singleLine = true)
                    OutlinedTextField(category, { category = it.take(30) }, label = { Text("事件类型") }, singleLine = true)
                    OutlinedTextField(note, { note = it.take(300) }, label = { Text("事件说明 / 需要验证的事项") }, minLines = 2)
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("计划中", "已发生", "已取消").forEach { v ->
                            FilterChip(selected = status == v, onClick = { status = v }, label = { Text(v) })
                        }
                    }
                    if (message.isNotBlank()) Text(message, color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val validDate = runCatching { LocalDate.parse(date); true }.getOrDefault(false)
                    if (!code.matches(Regex("\\d{6}")) || name.isBlank() || category.isBlank() || !validDate) {
                        message = "请检查六位代码、名称、事件类型和日期格式。"
                    } else {
                        val id = editingId ?: System.currentTimeMillis()
                        persist(events.filterNot { it.id == id } + CatalystEvent(id, code, name.trim(), date, category.trim(), note.trim(), status))
                        showForm = false; clearForm()
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                Row {
                    if (editingId != null) TextButton(onClick = {
                        persist(events.filterNot { it.id == editingId }); showForm = false; clearForm()
                    }) { Text("删除", color = Color(0xFFFFB36B)) }
                    TextButton(onClick = { showForm = false; clearForm() }) { Text("取消") }
                }
            }
        )
    }
}

@Composable
private fun CatalystMetric(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text(value, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}
