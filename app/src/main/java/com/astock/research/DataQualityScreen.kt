package com.astock.research

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private data class QualityBar(
    val code: String, val date: String, val open: Double, val high: Double,
    val low: Double, val close: Double, val volume: Double, val source: String, val adjustment: String
)
private data class QualityIssue(val code: String, val date: String, val level: String, val detail: String)
private data class Snapshot(
    val code: String, val name: String, val price: Double, val change: Double?,
    val asOf: String, val source: String
)
private data class WatchCoverage(
    val code: String, val name: String, val rows: Int, val latestDate: String,
    val source: String, val adjustment: String, val validRows: Int
)

private fun parseTradeDate(value: String): LocalDate? {
    val text = value.trim()
    val patterns = listOf(
        java.time.format.DateTimeFormatter.ISO_LOCAL_DATE,
        java.time.format.DateTimeFormatter.BASIC_ISO_DATE,
        java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.ROOT)
    )
    return patterns.firstNotNullOfOrNull { formatter ->
        runCatching { LocalDate.parse(text, formatter) }.getOrNull()
    }
}

private fun canonicalTradeDate(value: String): String =
    parseTradeDate(value)?.toString() ?: value.trim()

private fun parseSnapshotTime(value: String): Long? {
    if (value.isBlank()) return null
    val patterns = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd", "yyyyMMddHHmmss", "yyyyMMdd")
    for (pattern in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.CHINA).apply { isLenient = false }.parse(value)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return null
}

@Composable
internal fun DataQualityScreen(prefs: SharedPreferences) {
     val context = LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val raw = remember(refreshKey) { HistoricalBarStore.from(context).readAllJson(prefs) }
    val manifestRaw = prefs.getString("daily_data_manifest", "{}") ?: "{}"
    val snapshotRaw = prefs.getString("manual_quotes", "[]") ?: "[]"
    val bars = remember(raw, refreshKey) {
        runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                QualityBar(o.optString("code"), o.optString("date"), o.optDouble("open", Double.NaN),
                    o.optDouble("high", Double.NaN), o.optDouble("low", Double.NaN),
                    o.optDouble("close", Double.NaN), o.optDouble("volume", Double.NaN), o.optString("source"), o.optString("adjustment"))
            }
        }.getOrDefault(emptyList())
    }
    val manifest = remember(manifestRaw, refreshKey) {
        runCatching { JSONObject(manifestRaw) }.getOrDefault(JSONObject())
    }
    val watchCodes = remember(refreshKey) { prefs.getStringSet("watch", emptySet())?.toSet().orEmpty() }
    val masterNames = remember(refreshKey) {
        runCatching {
            val a = JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]")
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { it.optString("code") to it.optString("name") } }.toMap()
        }.getOrDefault(emptyMap())
    }
    val customNames = remember(refreshKey) {
        prefs.getStringSet("custom_stocks", emptySet())?.mapNotNull { row ->
            val parts = row.split("\\t"); if (parts.size >= 2) parts[0] to parts[1] else null
        }?.toMap().orEmpty()
    }
    val coverage = remember(bars, watchCodes, masterNames, customNames) {
        val grouped = bars.groupBy { it.code }
        watchCodes.sorted().map { code ->
            val rows = grouped[code].orEmpty().sortedBy { parseTradeDate(it.date) }
            val valid = rows.filter { b ->
                b.code.matches(Regex("\\d{6}")) && parseTradeDate(b.date) != null &&
                    listOf(b.open,b.high,b.low,b.close,b.volume).all { it.isFinite() } &&
                    b.open>0 && b.high>=maxOf(b.open,b.close,b.low) && b.low<=minOf(b.open,b.close,b.high) && b.close>0 && b.volume>=0
            }.distinctBy { canonicalTradeDate(it.date) }
            val latest = valid.lastOrNull()
            WatchCoverage(code, masterNames[code] ?: customNames[code] ?: code, rows.size, latest?.let { canonicalTradeDate(it.date) } ?: "暂无",
                latest?.source?.ifBlank { "来源不明" } ?: "无有效日线", latest?.adjustment?.ifBlank { "复权口径未知" } ?: "—", valid.size)
        }
    }
    var coverageQuery by remember { mutableStateOf("") }
    val snapshots = remember(snapshotRaw, refreshKey) {
        runCatching {
            val a = JSONArray(snapshotRaw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                Snapshot(o.optString("code"), o.optString("name"), o.optDouble("price", Double.NaN),
                    if (o.isNull("changePercent")) null else o.optDouble("changePercent", Double.NaN),
                    o.optString("asOf"), o.optString("source"))
            }
        }.getOrDefault(emptyList())
    }
    val issues = remember(bars, snapshots) {
        val found = mutableListOf<QualityIssue>()
        val seen = mutableSetOf<String>()
        val validByCode = bars.filter { it.code.matches(Regex("\\d{6}")) && parseTradeDate(it.date) != null }
            .groupBy { it.code }
            .mapValues { (_, rows) -> rows.distinctBy { canonicalTradeDate(it.date) } }
        bars.forEach { b ->
            val key = "${b.code}-${canonicalTradeDate(b.date)}"
            if (!seen.add(key)) found += QualityIssue(b.code, b.date, "错误", "同一股票同一日期存在重复记录")
            if (!b.code.matches(Regex("\\d{6}"))) found += QualityIssue(b.code, b.date, "错误", "股票代码不是六位数字")
            if (parseTradeDate(b.date) == null) found += QualityIssue(b.code, b.date, "错误", "日期格式无法识别，支持 YYYY-MM-DD、YYYYMMDD 或 YYYY/MM/DD")
            if (listOf(b.open, b.high, b.low, b.close).any { !it.isFinite() || it <= 0.0 }) {
                found += QualityIssue(b.code, b.date, "错误", "OHLC 价格存在非数值、零值或负值")
            } else if (b.high < maxOf(b.open, b.close, b.low) || b.low > minOf(b.open, b.close, b.high)) {
                found += QualityIssue(b.code, b.date, "错误", "最高价/最低价与开盘价、收盘价区间不一致")
            }
            if (!b.volume.isFinite() || b.volume < 0.0) found += QualityIssue(b.code, b.date, "错误", "成交量为负数或无效值")
            if (b.source.isBlank()) found += QualityIssue(b.code, b.date, "复核", "缺少数据来源，无法追溯该条日线")
            if (b.adjustment.isBlank()) found += QualityIssue(b.code, b.date, "复核", "缺少复权口径，跨来源分析或回测前需确认")
        }
        validByCode.forEach { (code, rows) ->
            val ordered = rows.sortedBy { parseTradeDate(it.date) }
            ordered.zipWithNext().forEach { (prev, next) ->
                if (prev.close > 0 && next.close > 0) {
                    val change = (next.close / prev.close - 1.0) * 100.0
                    if (kotlin.math.abs(change) > 35.0) {
                        found += QualityIssue(code, next.date, "复核", "相邻收盘价变化 ${String.format(Locale.CHINA, "%.1f", change)}%，请核对除权、停复牌或数据源")
                    }
                }
                val gap = runCatching {
                    val previousDate = parseTradeDate(prev.date) ?: return@runCatching 0L
                    val nextDate = parseTradeDate(next.date) ?: return@runCatching 0L
                    ChronoUnit.DAYS.between(previousDate, nextDate)
                }.getOrDefault(0L)
                if (gap > 7) found += QualityIssue(code, next.date, "复核", "与上一条记录间隔 ${gap} 个自然日，可能缺少交易日数据")
            }
        }

        val now = System.currentTimeMillis()
        val snapshotSeen = mutableSetOf<String>()
        snapshots.forEach { q ->
            val dateLabel = q.asOf.ifBlank { "时间未知" }
            if (!q.code.matches(Regex("\\d{6}"))) found += QualityIssue(q.code, dateLabel, "错误", "行情快照股票代码不是六位数字")
            if (!q.price.isFinite() || q.price <= 0.0) found += QualityIssue(q.code, dateLabel, "错误", "行情快照价格无效或非正数")
            val key = q.code
            if (!snapshotSeen.add(key)) found += QualityIssue(q.code, dateLabel, "复核", "同一股票存在多条行情快照，当前列表应核对更新时间")
            if (q.change != null && (!q.change.isFinite() || kotlin.math.abs(q.change) > 20.0)) {
                found += QualityIssue(q.code, dateLabel, "复核", "导入涨跌幅为 ${String.format(Locale.CHINA, "%.2f", q.change)}%，请核对日期、复权和数据来源")
            }
            if (q.source.isBlank()) found += QualityIssue(q.code, dateLabel, "复核", "未填写行情数据来源，无法追溯授权与准确性")
            val timestamp = parseSnapshotTime(q.asOf)
            if (timestamp == null) {
                found += QualityIssue(q.code, dateLabel, "复核", "缺少可识别的行情时间，无法判断数据是否过期")
            } else {
                val age = now - timestamp
                if (age < -24L * 60 * 60 * 1000) found += QualityIssue(q.code, dateLabel, "复核", "行情时间晚于当前时间超过 24 小时，请核对时区或时间字段")
                else if (age > 24L * 60 * 60 * 1000) {
                    val hours = age / (60L * 60 * 1000)
                    found += QualityIssue(q.code, dateLabel, "过期", "行情快照已超过 24 小时（约 ${hours} 小时），不可视为当前行情")
                }
            }
        }
        found.distinctBy { "${it.code}-${it.date}-${it.detail}" }
            .sortedWith(compareBy<QualityIssue> { when (it.level) { "错误" -> 0; "过期" -> 1; else -> 2 } }.thenBy { it.code }.thenBy { it.date })
    }
    val errors = issues.count { it.level == "错误" }
    val reviews = issues.count { it.level == "复核" }
    val stale = issues.count { it.level == "过期" }
    val duplicates = issues.count { it.detail.contains("重复") || it.detail.contains("多条行情快照") }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("行情数据质量检查", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text("同时检查本地历史日线与手动导入行情快照；只做规则校验，不代表数据源已被独立认证。", color = Color(0xFF9EADBF), fontSize = 11.sp)
                val coveredCodes = bars.map { it.code }.distinct().size
                val latestBarDate = bars.mapNotNull { parseTradeDate(it.date) }.maxOrNull()?.toString() ?: "暂无"
                val unknownSourceRows = bars.count { it.source.isBlank() }
                val unadjustedRows = bars.count { it.adjustment == "未复权" }
                val coveredWatch = coverage.count { it.validRows > 0 }
                val ma20Ready = coverage.count { it.validRows >= 20 }
                val noWatchData = coverage.count { it.validRows == 0 }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    QualityMetric("自选覆盖", "$coveredWatch/${watchCodes.size}", Modifier.weight(1f), noWatchData > 0 && watchCodes.isNotEmpty())
                    QualityMetric("MA20样本", ma20Ready.toString(), Modifier.weight(1f), ma20Ready < watchCodes.size)
                    QualityMetric("缺失日线", noWatchData.toString(), Modifier.weight(1f), noWatchData > 0)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    QualityMetric("历史日线", bars.size.toString(), Modifier.weight(1f))
                    QualityMetric("覆盖股票", coveredCodes.toString(), Modifier.weight(1f))
                    QualityMetric("错误", errors.toString(), Modifier.weight(1f), errors > 0)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("历史行情来源与覆盖", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text("最新交易日：$latestBarDate · 来源不明记录：$unknownSourceRows", color = Color(0xFFCFD8E3), fontSize = 11.sp)
                        Text("已登记 Tushare 股票：${manifest.keys().asSequence().count()} 只 · 未复权记录：$unadjustedRows", color = Color(0xFF9EADBF), fontSize = 10.sp)
                        Text("说明：Tushare daily 接口返回未复权日线；CSV 导入记录若没有来源元数据，会显示为来源不明。不同来源或复权口径的数据不宜直接拼接回测。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    QualityMetric("行情快照", snapshots.size.toString(), Modifier.weight(1f))
                    QualityMetric("过期快照", stale.toString(), Modifier.weight(1f), stale > 0)
                    QualityMetric("待复核", reviews.toString(), Modifier.weight(1f), reviews > 0)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("自选股数据覆盖明细", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("按本地自选列表逐只统计有效日线。MA20至少需要20条有效记录；覆盖数不代表连续交易日或数据实时。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                        OutlinedTextField(coverageQuery, { coverageQuery = it }, modifier = Modifier.fillMaxWidth(), label = { Text("搜索自选代码或名称") }, singleLine = true)
                        val visibleCoverage = coverage.filter { coverageQuery.isBlank() || it.code.contains(coverageQuery.trim()) || it.name.contains(coverageQuery.trim(), true) }
                        if (coverage.isEmpty()) Text("尚未添加自选股。", color = Color(0xFFFFB36B), fontSize = 11.sp)
                        visibleCoverage.forEach { item ->
                            Divider(color = Color(0xFF35465A))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text("${item.name} · ${item.code}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                                    Text("最新 ${item.latestDate} · ${item.source}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                                    Text("有效 ${item.validRows} / 原始 ${item.rows} 条 · ${item.adjustment}", color = Color(0xFFB7C4D5), fontSize = 10.sp)
                                }
                                Text(when { item.validRows == 0 -> "缺失"; item.validRows < 20 -> "样本不足"; else -> "MA20可算" },
                                    color = when { item.validRows == 0 -> Color(0xFFFF8A80); item.validRows < 20 -> Color(0xFFFFC56E); else -> Color(0xFF55C2A5) }, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                            }
                        }
                        if (visibleCoverage.isEmpty() && coverage.isNotEmpty()) Text("没有匹配的自选股。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    }
                }
                OutlinedButton(onClick = { refreshKey++ }, modifier = Modifier.fillMaxWidth()) { Text("重新检查本地数据") }
                if (bars.isEmpty() && snapshots.isEmpty()) Text("暂无可检查数据。请先导入历史日线或行情快照。", color = Color(0xFFFFB36B), fontSize = 11.sp)
                else if (issues.isEmpty()) Text("未发现上述规则覆盖范围内的异常。仍建议核对数据来源、复权方式和覆盖完整性。", color = Color(0xFF55C2A5), fontSize = 11.sp)
                Text("快照新鲜度：超过 24 小时标记为过期；无法识别时间或来源缺失标记待复核。涨跌幅绝对值超过 20% 仅提示核对，不直接判定数据错误。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                Text("历史日线规则：代码与日期格式、重复记录、OHLC 合理区间、成交量有效性、相邻收盘价大幅变化及记录日期间隔。大幅涨跌和日期间隔只提示复核。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                Divider(color = Color(0xFF35465A))
                Text("检查结果（${issues.size}）", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        items(issues.take(300), key = { "${it.code}-${it.date}-${it.detail}" }) { issue ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(issue.level, color = when (issue.level) {
                            "错误" -> Color(0xFFFF8A80)
                            "过期" -> Color(0xFFFF9E64)
                            else -> Color(0xFFFFC56E)
                        }, fontWeight = FontWeight.Bold, fontSize = 11.sp)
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
