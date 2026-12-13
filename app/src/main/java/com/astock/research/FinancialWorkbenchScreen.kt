package com.astock.research

import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private data class FinancialRecord(
    val code: String, val name: String, val period: String, val revenue: Double,
    val netProfit: Double, val operatingCashFlow: Double, val totalAssets: Double,
    val equity: Double, val eps: Double?, val source: String
)

@Composable
internal fun FinancialWorkbenchScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    var records by remember {
        mutableStateOf(runCatching {
            val a = JSONArray(prefs.getString("financial_records", "[]") ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                FinancialRecord(o.getString("code"), o.getString("name"), o.getString("period"),
                    o.getDouble("revenue"), o.getDouble("netProfit"), o.getDouble("operatingCashFlow"),
                    o.getDouble("totalAssets"), o.getDouble("equity"),
                    if (o.isNull("eps")) null else o.getDouble("eps"), o.optString("source"))
            }.sortedWith(compareBy<FinancialRecord> { it.code }.thenByDescending { it.period })
        }.getOrDefault(emptyList()))
    }
    val rawTushareIndicators = prefs.getString("tushare_financial_indicators", "[]") ?: "[]"
    val tushareIndicators = remember(rawTushareIndicators) {
        runCatching {
            val a = JSONArray(rawTushareIndicators)
            (0 until a.length()).map { a.getJSONObject(it) }.sortedWith(
                compareBy<JSONObject> { it.optString("code") }.thenByDescending { it.optString("end_date") }
            )
        }.getOrDefault(emptyList())
    }
    var message by remember { mutableStateOf("") }
    var filterCode by remember { mutableStateOf("") }

    fun persist(next: List<FinancialRecord>) {
        records = next
        val a = JSONArray()
        next.forEach { r ->
            a.put(JSONObject().put("code", r.code).put("name", r.name).put("period", r.period)
                .put("revenue", r.revenue).put("netProfit", r.netProfit).put("operatingCashFlow", r.operatingCashFlow)
                .put("totalAssets", r.totalAssets).put("equity", r.equity).put("eps", r.eps ?: JSONObject.NULL).put("source", r.source))
        }
        prefs.edit().putString("financial_records", a.toString()).apply()
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("无法读取文件")
            val parsed = parseFinancialCsv(raw)
            require(parsed.isNotEmpty()) { "没有有效财务记录，请检查 CSV 格式。" }
            persist((records.filterNot { old -> parsed.any { it.code == old.code && it.period == old.period } } + parsed)
                .sortedWith(compareBy<FinancialRecord> { it.code }.thenByDescending { it.period }))
            message = "成功导入 ${parsed.size} 条财务记录。"
        }.onFailure { message = "导入失败：${it.message ?: "格式错误"}" }
    }
    val templateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runCatching {
            val csv = "code,name,period,revenue,netProfit,operatingCashFlow,totalAssets,equity,eps,source\n600000,浦发银行,2025FY,17300000,450000,520000,95000000,8000000,0.25,年报来源\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("无法写入模板")
            message = "财务 CSV 模板已导出。"
        }.onFailure { message = "模板导出失败：${it.message ?: "未知错误"}" }
    }

    val filtered = records.filter { filterCode.isBlank() || it.code.contains(filterCode) || it.name.contains(filterCode) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("财务数据工作台", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text("导入经核实来源的财务 CSV · 计算衍生指标 · 不自动补造数据", color = Color(0xFF9EADBF), fontSize = 11.sp)
                Button(onClick = { importLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("导入财务 CSV") }
                OutlinedButton(onClick = { templateLauncher.launch("A股财务数据模板.csv") }, modifier = Modifier.fillMaxWidth()) { Text("导出财务 CSV 模板") }
                OutlinedButton(onClick = { persist(emptyList()); message = "已清空本地财务记录。" }, modifier = Modifier.fillMaxWidth()) { Text("清空财务数据") }
                if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 11.sp)
                Text("本地记录：${records.size} 条 · 覆盖 ${records.map { it.code }.distinct().size} 只股票", color = Color.White, fontSize = 12.sp)
                OutlinedTextField(filterCode, { filterCode = it.take(24) }, modifier = Modifier.fillMaxWidth(), label = { Text("按代码或名称筛选") }, singleLine = true)
                Text("格式：code,name,period,revenue,netProfit,operatingCashFlow,totalAssets,equity,eps,source。period 使用 2025FY、2025Q3 等格式；金额单位为万元。同比只与上一年同一期间比较。", color = Color(0xFF9EADBF), fontSize = 10.sp)
            }
        }
        if (tushareIndicators.isNotEmpty()) {
            item {
                Text("Tushare Pro 财务指标（官方接口数据）", color = Color.White, fontWeight = FontWeight.Bold)
            }
            items(tushareIndicators, key = { it.optString("code") + "-" + it.optString("end_date") }) { o ->
                val roe = if (o.isNull("roe")) null else o.optDouble("roe")
                val margin = if (o.isNull("netprofit_margin")) null else o.optDouble("netprofit_margin")
                val debt = if (o.isNull("debt_to_assets")) null else o.optDouble("debt_to_assets")
                val netprofitYoy = if (o.isNull("netprofit_yoy")) null else o.optDouble("netprofit_yoy")
                val revenueYoy = if (o.isNull("or_yoy")) null else o.optDouble("or_yoy")
                val ocfToRevenue = if (o.isNull("ocf_to_or")) null else o.optDouble("ocf_to_or")
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
                    Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${o.optString("code")} · 报告期 ${o.optString("end_date")}", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("公告日：${o.optString("ann_date")} · EPS：${if (o.isNull("eps")) "—" else fmtFin(o.optDouble("eps"))} · FCFF：${if (o.isNull("fcff")) "—" else fmtFin(o.optDouble("fcff"))}",
                            color = Color(0xFFCFD8E3), fontSize = 10.sp)
                        Text("ROE：${roe?.let { fmtFin(it) + "%" } ?: "—"} · 净利率：${margin?.let { fmtFin(it) + "%" } ?: "—"} · 资产负债率：${debt?.let { fmtFin(it) + "%" } ?: "—"}",
                            color = Color(0xFF9EADBF), fontSize = 10.sp)
                        Text("净利润同比：${netprofitYoy?.let { fmtFin(it) + "%" } ?: "—"} · 营收同比：${revenueYoy?.let { fmtFin(it) + "%" } ?: "—"} · 经营现金流/营收：${ocfToRevenue?.let { fmtFin(it) + "%" } ?: "—"}",
                            color = Color(0xFF9EADBF), fontSize = 10.sp)
                        Text("来源：Tushare Pro fina_indicator · 数据需结合公告日期与报告期理解", color = Color(0xFF9EADBF), fontSize = 9.sp)
                    }
                }
            }
        }
        items(filtered, key = { "${it.code}-${it.period}" }) { r ->
            val previousPeriod = previousFinancialPeriod(r.period)
            val previous = records.firstOrNull { it.code == r.code && it.period == previousPeriod }
            val revenueGrowth = previous?.let { if (it.revenue != 0.0) (r.revenue / it.revenue - 1) * 100 else null }
            val profitGrowth = previous?.let { if (it.netProfit != 0.0) (r.netProfit / it.netProfit - 1) * 100 else null }
            val margin = if (r.revenue != 0.0) r.netProfit / r.revenue * 100 else null
            val cashQuality = if (r.netProfit > 0) r.operatingCashFlow / r.netProfit else null
            val roe = if (r.equity > 0) r.netProfit / r.equity * 100 else null
            val debtRatio = if (r.totalAssets > 0) (r.totalAssets - r.equity) / r.totalAssets * 100 else null
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B)), shape = RoundedCornerShape(11.dp)) {
                Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${r.name}（${r.code}） · ${r.period}", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("营收 ${fmtFin(r.revenue)} 万元 · 净利润 ${fmtFin(r.netProfit)} 万元", color = Color(0xFFCFD8E3), fontSize = 11.sp)
                    Text("经营现金流 ${fmtFin(r.operatingCashFlow)} 万元 · EPS ${r.eps?.let { fmtFin(it) } ?: "未提供"}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    Text("净利率 ${margin?.let { fmtFin(it) + "%" } ?: "—"} · ROE 估算 ${roe?.let { fmtFin(it) + "%" } ?: "—"} · 资产负债率估算 ${debtRatio?.let { fmtFin(it) + "%" } ?: "—"}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    Text("营收同比 ${revenueGrowth?.let { fmtFin(it) + "%" } ?: "缺少上年同期"} · 净利润同比 ${profitGrowth?.let { fmtFin(it) + "%" } ?: "缺少上年同期"}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    Text("经营现金流 / 净利润 ${cashQuality?.let { fmtFin(it) + "x" } ?: "—"} · 来源：${r.source.ifBlank { "未提供" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        item {
            Text("说明：ROE 和资产负债率为简化期末口径估算，未使用平均净资产或完整负债表细项。同比比较要求期间口径一致；缺少对应上年同期时不显示。所有输入和来源需自行核实。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}

private fun parseFinancialCsv(raw: String): List<FinancialRecord> {
    val result = linkedMapOf<String, FinancialRecord>()
    raw.lineSequence().forEach { line ->
        val cleaned = line.trim().removePrefix("\uFEFF")
        if (cleaned.isBlank() || cleaned.startsWith("code,", ignoreCase = true)) return@forEach
        val p = cleaned.split(",")
        if (p.size >= 9) {
            val code = p[0].trim()
            val name = p[1].trim()
            val period = p[2].trim().uppercase(Locale.ROOT)
            val revenue = p[3].trim().toDoubleOrNull()
            val profit = p[4].trim().toDoubleOrNull()
            val cashFlow = p[5].trim().toDoubleOrNull()
            val assets = p[6].trim().toDoubleOrNull()
            val equity = p[7].trim().toDoubleOrNull()
            val eps = p[8].trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()
            val source = p.getOrNull(9)?.trim().orEmpty()
            if (code.matches(Regex("\\d{6}")) && name.isNotBlank() && period.matches(Regex("\\d{4}(FY|Q[1-4])")) &&
                revenue != null && profit != null && cashFlow != null && assets != null && equity != null &&
                revenue >= 0 && assets >= 0 && equity >= 0) {
                result["$code-$period"] = FinancialRecord(code, name, period, revenue, profit, cashFlow, assets, equity, eps, source)
            }
        }
    }
    return result.values.toList()
}

private fun previousFinancialPeriod(period: String): String {
    val year = period.take(4).toIntOrNull() ?: return ""
    return (year - 1).toString() + period.drop(4)
}

private fun fmtFin(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
