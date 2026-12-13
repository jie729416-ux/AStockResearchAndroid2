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
                require(parsed.quotes.isNotEmpty()) { "没有找到有效行情记录；原有数据未被覆盖。" }
                persist(parsed.quotes)
                message = "导入完成：有效 ${parsed.quotes.size} 条，跳过 ${parsed.skipped} 条，重复代码 ${parsed.duplicates} 条（保留最后一条）。"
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
        Text("支持标准 CSV 引号与字段内逗号；可识别列名表头及旧版固定列顺序。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Button(onClick = { importLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("导入行情 CSV") }
        OutlinedButton(onClick = { templateLauncher.launch("A股行情导入模板.csv") }, modifier = Modifier.fillMaxWidth()) { Text("导出 CSV 模板") }
        OutlinedButton(onClick = { persist(emptyList()); message = "已清空本地导入的行情快照。" }, modifier = Modifier.fillMaxWidth()) { Text("清空行情快照") }
        if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 11.sp)
        QuoteStatusCard("当前状态", if (quotes.isEmpty()) "尚未导入行情快照" else "已导入 ${quotes.size} 条 · 手动文件数据")
        Text("支持列名别名：code/ts_code/股票代码，name/股票名称，lastPrice/price/close/最新价/收盘价，changePercent/pct_chg/涨跌幅，asOf/trade_date/日期，source/数据来源。无表头时沿用 code,name,lastPrice,changePercent,asOf,source 顺序。", color = Color(0xFF9EADBF), fontSize = 10.sp)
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

private data class QuoteParseSummary(val quotes: List<ImportedQuote>, val skipped: Int, val duplicates: Int)

private object LocalQuoteImport {
    fun parse(raw: String): QuoteParseSummary {
        val rows = parseCsv(raw.removePrefix("\uFEFF"))
        require(rows.isNotEmpty()) { "文件为空" }
        val header = rows.first().map { it.trim().lowercase(Locale.ROOT).replace("_", "").replace(" ", "") }
        fun column(vararg names: String): Int = header.indexOfFirst { it in names }
        val codeCol = column("code", "tscode", "symbol", "股票代码", "证券代码")
        val priceCol = column("lastprice", "price", "close", "最新价", "收盘价", "现价")
        val hasHeader = codeCol >= 0 && priceCol >= 0
        val nameCol = if (hasHeader) column("name", "stockname", "股票名称", "证券名称", "名称") else 1
        val changeCol = if (hasHeader) column("changepercent", "pctchg", "涨跌幅") else 3
        val dateCol = if (hasHeader) column("asof", "tradedate", "datetime", "date", "交易日期", "日期") else 4
        val sourceCol = if (hasHeader) column("source", "datasource", "数据来源", "来源") else 5
        val data = if (hasHeader) rows.drop(1) else rows
        val result = linkedMapOf<String, ImportedQuote>()
        var skipped = 0
        var duplicates = 0
        data.forEach { row ->
            if (row.all { it.isBlank() }) return@forEach
            val code = row.getOrNull(if (hasHeader) codeCol else 0)?.trim()?.removeSuffix(".SH")?.removeSuffix(".SZ")?.removeSuffix(".BJ").orEmpty()
            val name = row.getOrNull(nameCol)?.trim().orEmpty()
            val price = row.getOrNull(if (hasHeader) priceCol else 2)?.trim()?.toDoubleOrNull()
            val changeText = row.getOrNull(changeCol)?.trim().orEmpty()
            val change = changeText.takeIf { it.isNotBlank() }?.removeSuffix("%")?.toDoubleOrNull()
            val date = row.getOrNull(dateCol)?.trim().orEmpty()
            val source = row.getOrNull(sourceCol)?.trim().orEmpty()
            val valid = code.matches(Regex("\\d{6}")) && name.isNotBlank() &&
                price != null && price.isFinite() && price > 0.0 &&
                (changeText.isBlank() || (change != null && change.isFinite() && kotlin.math.abs(change) <= 100.0))
            if (!valid) skipped++ else {
                if (result.containsKey(code)) duplicates++
                result[code] = ImportedQuote(code, name, price!!, change, date, source)
            }
        }
        return QuoteParseSummary(result.values.toList(), skipped, duplicates)
    }

    private fun parseCsv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '"' && quoted && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> { row += field.toString(); field.setLength(0) }
                (ch == '\n' || ch == '\r') && !quoted -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row += field.toString()
                    field.setLength(0)
                    if (row.any { it.isNotBlank() }) rows += row.toList()
                    row.clear()
                }
                else -> field.append(ch)
            }
            i++
        }
        require(!quoted) { "CSV 存在未闭合的双引号" }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row += field.toString()
            if (row.any { it.isNotBlank() }) rows += row.toList()
        }
        return rows
    }}

@Composable
private fun QuoteStatusCard(title: String, value: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 11.sp)
            Text(value, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}
