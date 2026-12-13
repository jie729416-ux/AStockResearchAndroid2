package com.astock.research

import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ResearchReportScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    var message by remember { mutableStateOf("") }
    val memoCount = runCatching { JSONArray(prefs.getString("research_memos", "[]") ?: "[]").length() }.getOrDefault(0)
    val tradeCount = runCatching { JSONArray(prefs.getString("trade_journal", "[]") ?: "[]").length() }.getOrDefault(0)
    val quoteCount = runCatching { JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]").length() }.getOrDefault(0)
    val historyCount = runCatching { JSONArray(HistoricalBarStore.from(context).readAllJson(prefs)).length() }.getOrDefault(0)
    val financialCount = runCatching { JSONArray(prefs.getString("financial_records", "[]") ?: "[]").length() }.getOrDefault(0)
    val tushareFinancialCount = runCatching { JSONArray(prefs.getString("tushare_financial_indicators", "[]") ?: "[]").length() }.getOrDefault(0)
    val announcementCount = runCatching { JSONArray(prefs.getString("tushare_announcements", "[]") ?: "[]").length() }.getOrDefault(0)
    val minuteCount = runCatching { JSONArray(prefs.getString("tushare_rt_minutes", "[]") ?: "[]").length() }.getOrDefault(0)

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) runCatching {
            val report = buildLocalReportText(prefs, HistoricalBarStore.from(context).readAllJson(prefs))
            val pdf = PdfDocument()
            val pageWidth = 595
            val pageHeight = 842
            val margin = 42f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                textSize = 11f
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.DKGRAY
                textSize = 9f
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
            var pageNumber = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            var canvas = page.canvas
            var y = 52f
            canvas.drawText("A股智能投研终端 · 本地研究报告", margin, 30f, headerPaint)

            fun nextPage() {
                pdf.finishPage(page)
                pageNumber++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
                canvas = page.canvas
                y = 52f
                canvas.drawText("A股智能投研终端 · 本地研究报告（续）", margin, 30f, headerPaint)
            }

            report.split("\n").forEach { paragraph ->
                if (paragraph.isBlank()) {
                    y += 9f
                } else {
                    var offset = 0
                    while (offset < paragraph.length) {
                        if (y > pageHeight - 48f) nextPage()
                        val remaining = paragraph.substring(offset)
                        val count = paint.breakText(remaining, 0, remaining.length, true, pageWidth - margin * 2, null)
                            .coerceAtLeast(1)
                        canvas.drawText(remaining.substring(0, count), margin, y, paint)
                        offset += count
                        y += 17f
                    }
                }
            }
            pdf.finishPage(page)
            context.contentResolver.openOutputStream(uri)?.use { pdf.writeTo(it) } ?: error("无法写入 PDF 文件")
            pdf.close()
            message = "PDF 研究报告导出成功。"
        }.onFailure { message = "导出失败：${it.message ?: "未知错误"}" }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("研究报告导出", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("把本机已保存的研究资料整理为 PDF 文件，方便归档和分享。", color = Color(0xFF9EADBF), fontSize = 11.sp)
        ReportCount("研究档案", memoCount)
        ReportCount("交易流水", tradeCount)
        ReportCount("行情快照", quoteCount)
        ReportCount("历史日线", historyCount)
        ReportCount("财务 CSV 记录", financialCount)
        ReportCount("Tushare 财务指标", tushareFinancialCount)
        ReportCount("公告元数据", announcementCount)
        ReportCount("实时分钟线", minuteCount)
        Button(onClick = { exportLauncher.launch("A股智能投研报告_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(Date())}.pdf") },
            modifier = Modifier.fillMaxWidth()) { Text("导出本地研究报告 PDF") }
        if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 12.sp)
        Text("报告可能包含你保存的投资逻辑、交易流水、估值假设和行情文件信息。导出后请妥善保管，分享前检查是否包含个人敏感信息。", color = Color(0xFFFFB36B), fontSize = 11.sp)
    }
}

@Composable
private fun ReportCount(title: String, count: Int) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 12.sp)
            Text("${count} 条", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

private fun buildLocalReportText(prefs: SharedPreferences, historicalBarsJson: String): String {
    val out = StringBuilder()
    out.append("A股智能投研终端 - 本地研究报告\n")
    out.append("生成时间：").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())).append("\n\n")
    out.append("一、结构化研究档案\n")
    runCatching {
        val a = JSONArray(prefs.getString("research_memos", "[]") ?: "[]")
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.append("\n").append(o.optString("name")).append("（").append(o.optString("code")).append("）")
                .append(" · ").append(o.optString("horizon")).append(" · ").append(o.optString("status")).append("\n")
            listOf("核心逻辑" to "thesis", "催化剂" to "catalysts", "主要风险" to "risks",
                "跟踪指标" to "metrics", "逻辑失效条件" to "invalidation").forEach { (label, key) ->
                out.append(label).append("：").append(o.optString(key)).append("\n")
            }
            out.append("更新时间：").append(o.optString("updatedAt")).append("\n")
        }
    }.onFailure { out.append("研究档案读取失败：").append(it.message).append("\n") }

    out.append("\n二、交易流水\n")
    runCatching {
        val a = JSONArray(prefs.getString("trade_journal", "[]") ?: "[]")
        val rows = (0 until a.length()).map { a.getJSONObject(it) }.sortedBy { it.optString("date") }
        rows.forEach { o ->
            out.append(o.optString("date")).append(" ").append(o.optString("side")).append(" ")
                .append(o.optString("name")).append("（").append(o.optString("code")).append("） ")
                .append(o.optLong("shares")).append(" 股 @ ").append(o.optDouble("price")).append(" 元；费用 ")
                .append(o.optDouble("fees")).append(" 元；备注：").append(o.optString("note")).append("\n")
        }
    }.onFailure { out.append("交易流水读取失败：").append(it.message).append("\n") }

    out.append("\n三、导入行情快照\n")
    runCatching {
        val a = JSONArray(prefs.getString("manual_quotes", "[]") ?: "[]")
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.append(o.optString("name")).append("（").append(o.optString("code")).append("）：")
                .append(o.optDouble("price")).append(" 元；涨跌幅：").append(o.optString("changePercent"))
                .append("；时间：").append(o.optString("asOf")).append("；来源：").append(o.optString("source")).append("\n")
        }
    }.onFailure { out.append("行情快照读取失败：").append(it.message).append("\n") }

    out.append("\n四、DCF 估值输入假设\n")
    out.append("FCFF（万元）：").append(prefs.getString("dcf_fcff", "未设置")).append("\n")
    out.append("FCFF 增长率（%）：").append(prefs.getString("dcf_growth", "未设置")).append("\n")
    out.append("WACC（%）：").append(prefs.getString("dcf_wacc", "未设置")).append("\n")
    out.append("永续增长率（%）：").append(prefs.getString("dcf_terminal", "未设置")).append("\n")
    out.append("净现金（万元）：").append(prefs.getString("dcf_netcash", "未设置")).append("\n")
    out.append("摊薄股数（万股）：").append(prefs.getString("dcf_shares", "未设置")).append("\n")

    out.append("\n五、历史日线数据概况\n")
    runCatching {
        val a = JSONArray(historicalBarsJson)
        val groups = (0 until a.length()).map { a.getJSONObject(it) }.groupBy { it.optString("code") }
        groups.forEach { (code, rows) ->
            val dates = rows.map { it.optString("date") }.sorted()
            out.append(code).append("：").append(rows.size).append(" 条；")
                .append(dates.firstOrNull() ?: "").append(" 至 ").append(dates.lastOrNull() ?: "").append("\n")
        }
    }.onFailure { out.append("历史日线读取失败：").append(it.message).append("\n") }

    out.append("\n六、导入财务数据\n")
    runCatching {
        val a = JSONArray(prefs.getString("financial_records", "[]") ?: "[]")
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.append(o.optString("name")).append("（").append(o.optString("code")).append("） ")
                .append(o.optString("period")).append("：营收 ").append(o.optDouble("revenue"))
                .append(" 万元；净利润 ").append(o.optDouble("netProfit")).append(" 万元；经营现金流 ")
                .append(o.optDouble("operatingCashFlow")).append(" 万元；来源：").append(o.optString("source")).append("\n")
        }
    }.onFailure { out.append("财务数据读取失败：").append(it.message).append("\n") }

    out.append("\n七、催化剂事件日历\n")
    runCatching {
        val a = JSONArray(prefs.getString("catalyst_events", "[]") ?: "[]")
        val rows = (0 until a.length()).map { a.getJSONObject(it) }.sortedBy { it.optString("date") }
        rows.forEach { o ->
            out.append(o.optString("date")).append(" ").append(o.optString("name")).append("（")
                .append(o.optString("code")).append("） · ").append(o.optString("category"))
                .append(" · ").append(o.optString("status")).append("；").append(o.optString("note")).append("\n")
        }
    }.onFailure { out.append("事件日历读取失败：").append(it.message).append("\n") }

    out.append("\n八、Tushare Pro 财务指标\n")
    runCatching {
        val a = JSONArray(prefs.getString("tushare_financial_indicators", "[]") ?: "[]")
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.append(o.optString("code")).append(" 报告期 ").append(o.optString("end_date"))
                .append(" 公告日 ").append(o.optString("ann_date"))
                .append(" EPS ").append(o.optString("eps"))
                .append(" ROE ").append(o.optString("roe"))
                .append(" 净利润同比 ").append(o.optString("netprofit_yoy"))
                .append(" 营收同比 ").append(o.optString("or_yoy"))
                .append(" 资产负债率 ").append(o.optString("debt_to_assets")).append("\n")
        }
    }.onFailure { out.append("Tushare 财务指标读取失败：").append(it.message).append("\n") }

    out.append("\n九、上市公司公告元数据\n")
    runCatching {
        val a = JSONArray(prefs.getString("tushare_announcements", "[]") ?: "[]")
        val rows = (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optString("annDate") }
        rows.forEach { o ->
            out.append(o.optString("annDate")).append(" ").append(o.optString("name")).append("（")
                .append(o.optString("code")).append("） ").append(o.optString("title"))
                .append("；原文：").append(o.optString("url")).append("\n")
        }
    }.onFailure { out.append("公告元数据读取失败：").append(it.message).append("\n") }

    out.append("\n十、Tushare Pro 实时分钟数据\n")
    runCatching {
        val a = JSONArray(prefs.getString("tushare_rt_minutes", "[]") ?: "[]")
        val rows = (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optString("time") }.take(100)
        rows.forEach { o ->
            out.append(o.optString("time")).append(" ").append(o.optString("code"))
                .append(" ").append(o.optString("frequency")).append(" 收盘 ")
                .append(o.optString("close")).append(" 成交量 ").append(o.optString("vol")).append("\n")
        }
    }.onFailure { out.append("实时分钟数据读取失败：").append(it.message).append("\n") }

    out.append("\n数据边界与免责声明\n")
    out.append("本报告由用户本地输入和导入的数据生成。可选接入 Tushare Pro 非复权日线（需用户 Token）和盘中实时日线 rt_k（需单独开通 A 股日线 RT 权限），分钟级 rt_min 需单独开通 A 股分钟 RT 权限；完整财务报表仍需另行导入；公告元数据可通过单独开通权限的 Tushare anns_d 接口按需获取。Tushare 数据须遵守其个人非商业许可，不得公开分发。估值、回测和风险结果依赖输入假设，可能存在数据缺失、延迟或方法局限，不构成投资建议。请在分享前自行核对数据来源、授权和隐私内容。\n")
    return out.toString()
}
