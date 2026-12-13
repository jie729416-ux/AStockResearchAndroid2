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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ResearchMemo(
    val code: String, val name: String, val thesis: String, val catalysts: String,
    val risks: String, val metrics: String, val invalidation: String,
    val horizon: String, val status: String, val updatedAt: String
)

@Composable
internal fun ResearchMemoScreen(prefs: SharedPreferences) {
    var memos by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("research_memos", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                ResearchMemo(o.getString("code"), o.getString("name"), o.optString("thesis"),
                    o.optString("catalysts"), o.optString("risks"), o.optString("metrics"),
                    o.optString("invalidation"), o.optString("horizon"), o.optString("status"), o.optString("updatedAt"))
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList()))
    }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var thesis by remember { mutableStateOf("") }
    var catalysts by remember { mutableStateOf("") }
    var risks by remember { mutableStateOf("") }
    var metrics by remember { mutableStateOf("") }
    var invalidation by remember { mutableStateOf("") }
    var horizon by remember { mutableStateOf("中期") }
    var status by remember { mutableStateOf("跟踪中") }
    var message by remember { mutableStateOf("") }

    fun clearForm() {
        code = ""; name = ""; thesis = ""; catalysts = ""; risks = ""; metrics = ""; invalidation = ""
        horizon = "中期"; status = "跟踪中"; message = ""
    }
    fun saveAll(next: List<ResearchMemo>) {
        memos = next.sortedByDescending { it.updatedAt }
        val a = JSONArray()
        memos.forEach { m ->
            a.put(JSONObject().put("code", m.code).put("name", m.name).put("thesis", m.thesis)
                .put("catalysts", m.catalysts).put("risks", m.risks).put("metrics", m.metrics)
                .put("invalidation", m.invalidation).put("horizon", m.horizon).put("status", m.status).put("updatedAt", m.updatedAt))
        }
        prefs.edit().putString("research_memos", a.toString()).apply()
    }
    fun load(m: ResearchMemo) {
        code = m.code; name = m.name; thesis = m.thesis; catalysts = m.catalysts
        risks = m.risks; metrics = m.metrics; invalidation = m.invalidation
        horizon = m.horizon; status = m.status; message = "正在编辑 ${m.name}"
    }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("结构化研究档案", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text("按股票保存投资逻辑、催化剂、风险、跟踪指标与逻辑失效条件。", color = Color(0xFF9EADBF), fontSize = 11.sp)
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, modifier = Modifier.fillMaxWidth(), label = { Text("六位股票代码") }, singleLine = true)
                OutlinedTextField(name, { name = it.take(24) }, modifier = Modifier.fillMaxWidth(), label = { Text("股票名称") }, singleLine = true)
                OutlinedTextField(thesis, { thesis = it.take(1200) }, modifier = Modifier.fillMaxWidth(), label = { Text("核心投资逻辑") }, minLines = 3)
                OutlinedTextField(catalysts, { catalysts = it.take(800) }, modifier = Modifier.fillMaxWidth(), label = { Text("潜在催化剂 / 事件") }, minLines = 2)
                OutlinedTextField(risks, { risks = it.take(800) }, modifier = Modifier.fillMaxWidth(), label = { Text("主要风险与反方观点") }, minLines = 2)
                OutlinedTextField(metrics, { metrics = it.take(800) }, modifier = Modifier.fillMaxWidth(), label = { Text("关键跟踪指标 / 数据来源") }, minLines = 2)
                OutlinedTextField(invalidation, { invalidation = it.take(800) }, modifier = Modifier.fillMaxWidth(), label = { Text("逻辑失效条件 / 退出观察触发点") }, minLines = 2)
                Text("投资期限", color = Color.White, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("短期", "中期", "长期").forEach { v -> FilterChip(selected = horizon == v, onClick = { horizon = v }, label = { Text(v) }) }
                }
                Text("档案状态", color = Color.White, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("跟踪中", "研究完成", "已结束").forEach { v -> FilterChip(selected = status == v, onClick = { status = v }, label = { Text(v) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (!code.matches(Regex("\\\\d{6}")) || name.isBlank() || thesis.isBlank()) {
                            message = "请填写六位代码、股票名称和核心投资逻辑。"
                        } else {
                            val memo = ResearchMemo(code, name.trim(), thesis.trim(), catalysts.trim(), risks.trim(),
                                metrics.trim(), invalidation.trim(), horizon, status,
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date()))
                            saveAll(memos.filterNot { it.code == code } + memo)
                            message = "研究档案已保存。"
                        }
                    }, modifier = Modifier.weight(1f)) { Text("保存档案") }
                    OutlinedButton(onClick = { clearForm() }, modifier = Modifier.weight(1f)) { Text("新建 / 清空") }
                }
                if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 11.sp)
                Divider(color = Color(0xFF35465A))
                Text("已保存档案（${memos.size}）", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        items(memos, key = { it.code }) { m ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp),
                modifier = Modifier.fillMaxWidth().clickable { load(m) }) {
                Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("${m.name}（${m.code}）", color = Color.White, fontWeight = FontWeight.Bold)
                            Text("${m.horizon} · ${m.status} · 更新 ${m.updatedAt}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                        }
                        TextButton(onClick = { saveAll(memos.filterNot { it.code == m.code }); if (code == m.code) clearForm() }) { Text("删除", color = Color(0xFFFFB36B)) }
                    }
                    Text(m.thesis, color = Color(0xFFCFD8E3), fontSize = 11.sp, maxLines = 3)
                    Text("点击档案可载入编辑。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
    }
}
