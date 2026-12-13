package com.astock.research

import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private data class ImportedQuote(
    val code: String, val name: String, val price: Double, val changePercent: Double?,
    val asOf: String, val source: String
)

@Composable
internal fun QuoteImportScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    var quotes by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                ImportedQuote(o.getString("code"), o.getString("name"), o.getDouble("price"),
                    if (o.isNull("changePercent")) null else o.getDouble("changePercent"),
                    o.optString("asOf"), o.optString("source"))
            }.sortedBy { it.code }
        }.getOrDefault(emptyList()))
    }
    var message by remember { mutableStateOf("") }

    fun persist(next: List<ImportedQuote>) {
        quotes = next
        val a = JSONArray()
        next.forEach { q ->
            a.put(JSONObject().put("code", q.code).put("name", q.name).put("price", q.price)
                .put("changePercent", q.changePercent ?: JSONObject.NULL).put("asOf", q.asOf).put("source", q.source))
        }
        prefs.edit().putString("manual_quotes", a.toString()).apply()
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("无法读取所选文件")
                val parsed = LocalQuoteImport.parse(raw)
                require(parsed.isNotEmpty()) { "没有找到有效行情记录，请检查 CSV 格式。" }
                persist(parsed)
                message = "成功导入 ${parsed.size} 条行情快照。数据仅代表文件中的时点，不会自动刷新。"
            }.onFailure { message = "导入失败：${it.message ?: "文件格式错误"}" }
        }
    }
    val templateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runCatching {
            val template = "code,name,lastPrice,changePercent,asOf,source\n600000,浦发银行,8.52,0.65,2026-12-13 15:00,来源名称\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(template.toByteArray(Charsets.UTF_8)) } ?: error("无法写入模板文件")
            message = "CSV 模板已导出。请替换示例数据后再导入。"
        }.onFailure { message = "模板导出失败：${it.message ?: "未知错误"}" }
    }

    Column(Modifier.fillMaxSize()) {
        Text("行情快照导入", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("支持用户从合法数据来源导出的 CSV 文件；不自动抓取行情。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Button(onClick = { importLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("导入行情 CSV") }
        OutlinedButton(onClick = { templateLauncher.launch("A股行情导入模板.csv") }, modifier = Modifier.fillMaxWidth()) { Text("导出 CSV 模板") }
        OutlinedButton(onClick = { persist(emptyList()); message = "已清空本地导入的行情快照。" }, modifier = Modifier.fillMaxWidth()) { Text("清空行情快照") }
        if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 11.sp)
        QuoteStatusCard("当前状态", if (quotes.isEmpty()) "尚未导入行情快照" else "已导入 ${quotes.size} 条 · 手动文件数据")
        Text("字段格式：code,name,lastPrice,changePercent,asOf,source。首行可为表头；代码为六位数字；涨跌幅可留空。暂不支持字段内含英文逗号的复杂 CSV 引号转义。", color = Color(0xFF9EADBF), fontSize = 10.sp)
        if (quotes.isNotEmpty()) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(quotes, key = { it.code }) { q ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text(q.name, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text(q.code, color = Color(0xFF9EADBF), fontSize = 10.sp)
                                }
                                Column {
                                    Text("¥${String.format(Locale.CHINA, "%.3f", q.price)}", color = Color.White, fontWeight = FontWeight.Bold)
                                    Text(q.changePercent?.let { String.format(Locale.CHINA, "%+.2f%%", it) } ?: "涨跌幅未提供",
                                        color = if ((q.changePercent ?: 0.0) >= 0) Color(0xFF55C2A5) else Color(0xFFFF8B80), fontSize = 11.sp)
                                }
                            }
                            Text("时间：${q.asOf.ifBlank { "未提供" }} · 来源：${q.source.ifBlank { "未提供" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                        }
                    }
                }
            }
        }
        Text("重要：导入数据的准确性、授权、时点和延迟由文件来源决定。此处仅存档与展示，不构成实时行情服务，也不代表交易所或券商认证数据。", color = Color(0xFFFFB36B), fontSize = 10.sp)
    }
}

private object LocalQuoteImport {
    fun parse(raw: String): List<ImportedQuote> {
        val result = linkedMapOf<String, ImportedQuote>()
        raw.lineSequence().forEach { line ->
            val cleaned = line.trim().removePrefix("\uFEFF")
            if (cleaned.isBlank() || cleaned.startsWith("code,", ignoreCase = true)) return@forEach
            val p = cleaned.split(",")
            if (p.size >= 3) {
                val code = p[0].trim()
                val name = p[1].trim()
                val price = p[2].trim().toDoubleOrNull()
                val change = p.getOrNull(3)?.trim()?.takeIf { it.isNotBlank() }?.toDoubleOrNull()
                if (code.matches(Regex("\\d{6}")) && name.isNotBlank() && price != null && price > 0) {
                    result[code] = ImportedQuote(code, name, price, change, p.getOrNull(4)?.trim().orEmpty(), p.getOrNull(5)?.trim().orEmpty())
                }
            }
        }
        return result.values.toList()
    }
}

@Composable
private fun QuoteStatusCard(title: String, value: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 11.sp)
            Text(value, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}
