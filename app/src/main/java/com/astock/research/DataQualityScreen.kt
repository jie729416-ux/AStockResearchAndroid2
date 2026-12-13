package com.astock.research

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

private data class QualityBar(
    val code: String, val date: String, val open: Double, val high: Double,
    val low: Double, val close: Double, val volume: Double
)
private data class QualityIssue(val code: String, val date: String, val level: String, val detail: String)

@Composable
internal fun DataQualityScreen(prefs: SharedPreferences) {
    var refreshKey by remember { mutableIntStateOf(0) }
    val raw = prefs.getString("historical_bars", "[]") ?: "[]"
    val bars = remember(raw, refreshKey) {
        runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                QualityBar(o.optString("code"), o.optString("date"), o.optDouble("open", Double.NaN),
                    o.optDouble("high", Double.NaN), o.optDouble("low", Double.NaN),
                    o.optDouble("close", Double.NaN), o.optDouble("volume", Double.NaN))
            }
        }.getOrDefault(emptyList())
    }
    val issues = remember(bars) {
        val found = mutableListOf<QualityIssue>()
        val seen = mutableSetOf<String>()
        val validByCode = bars.filter { it.code.matches(Regex("\\d{6}")) && runCatching { LocalDate.parse(it.date) }.isSuccess }
            .groupBy { it.code }
        bars.forEach { b ->
            val key = "${b.code}-${b.date}"
            if (!seen.add(key)) found += QualityIssue(b.code, b.date, "错误", "同一股票同一日期存在重复记录")
            if (!b.code.matches(Regex("\\d{6}"))) found += QualityIssue(b.code, b.date, "错误", "股票代码不是六位数字")
            if (runCatching { LocalDate.parse(b.date) }.isFailure) found += QualityIssue(b.code, b.date, "错误", "日期格式无效，应为 YYYY-MM-DD")
            if (listOf(b.open, b.high, b.low, b.close).any { !it.isFinite() || it <= 0.0 }) {
                found += QualityIssue(b.code, b.date, "错误", "OHLC 价格存在非数值、零值或负值")
            } else if (b.high < maxOf(b.open, b.close, b.low) || b.low > minOf(b.open, b.close, b.high)) {
                found += QualityIssue(b.code, b.date, "错误", "最高价/最低价与开盘价、收盘价区间不一致")
            }
            if (!b.volume.isFinite() || b.volume < 0.0) found += QualityIssue(b.code, b.date, "错误", "成交量为负数或无效值")
        }
        validByCode.forEach { (code, rows) ->
            val ordered = rows.sortedBy { it.date }
            ordered.zipWithNext().forEach { (prev, next) ->
                if (prev.close > 0 && next.close > 0) {
                    val change = (next.close / prev.close - 1.0) * 100.0
                    if (kotlin.math.abs(change) > 35.0) {
                        found += QualityIssue(code, next.date, "复核", "相邻收盘价变化 ${String.format(Locale.CHINA, "%.1f", change)}%，请核对除权、停复牌或数据源")
                    }
                }
                val gap = runCatching { ChronoUnit.DAYS.between(LocalDate.parse(prev.date), LocalDate.parse(next.date)) }.getOrDefault(0)
                if (gap > 7) found += QualityIssue(code, next.date, "复核", "与上一条记录间隔 ${gap} 个自然日，可能缺少交易日数据")
            }
        }
        found.distinctBy { "${it.code}-${it.date}-${it.detail}" }.sortedWith(compareBy<QualityIssue> { if (it.level == "错误") 0 else 1 }.thenBy { it.code }.thenBy { it.date })
    }
    val errors = issues.count { it.level == "错误" }
    val reviews = issues.count { it.level == "复核" }
    val duplicates = issues.count { it.detail.contains("重复") }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("行情数据质量检查", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text("检查本地历史日线数据，帮助发现导入错误；不代表数据源已被独立认证。", color = Color(0xFF9EADBF), fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    QualityMetric("日线记录", bars.size.toString(), Modifier.weight(1f))
                    QualityMetric("错误", errors.toString(), Modifier.weight(1f), errors > 0)
                    QualityMetric("待复核", reviews.toString(), Modifier.weight(1f), reviews > 0)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    QualityMetric("覆盖股票", bars.map { it.code }.distinct().size.toString(), Modifier.weight(1f))
                    QualityMetric("重复记录", duplicates.toString(), Modifier.weight(1f), duplicates > 0)
                }
                OutlinedButton(onClick = { refreshKey++ }, modifier = Modifier.fillMaxWidth()) { Text("重新检查本地数据") }
                if (bars.isEmpty()) Text("暂无历史日线。请先从回测页导入 CSV，或在 Tushare 接入页获取日线。", color = Color(0xFFFFB36B), fontSize = 11.sp)
                else if (issues.isEmpty()) Text("未发现上述规则覆盖范围内的异常。仍建议核对数据来源、复权方式和覆盖完整性。", color = Color(0xFF55C2A5), fontSize = 11.sp)
                Text("检查规则：代码与日期格式、重复记录、OHLC 合理区间、价格/成交量正负值、相邻收盘价大幅变化、记录日期间隔。大幅涨跌和日期间隔只提示复核，不直接判定数据错误。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                Divider(color = Color(0xFF35465A))
                Text("检查结果（${issues.size}）", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        items(issues.take(300), key = { "${it.code}-${it.date}-${it.detail}" }) { issue ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(issue.level, color = if (issue.level == "错误") Color(0xFFFF8A80) else Color(0xFFFFC56E), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Text("${issue.code} · ${issue.date}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    }
                    Text(issue.detail, color = Color(0xFFCFD8E3), fontSize = 11.sp)
                }
            }
        }
        if (issues.size > 300) item { Text("仅显示前 300 条问题；请按股票和日期分批检查。", color = Color(0xFFFFC56E), fontSize = 10.sp) }
    }
}

@Composable
private fun QualityMetric(title: String, value: String, modifier: Modifier = Modifier, warning: Boolean = false) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
        Column(Modifier.padding(9.dp)) {
            Text(title, color = Color(0xFF9EADBF), fontSize = 10.sp)
            Text(value, color = if (warning) Color(0xFFFFC56E) else Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}
