package com.astock.research

import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private data class HistoricalBar(
    val code: String, val date: String, val open: Double, val high: Double,
    val low: Double, val close: Double, val volume: Long,
    val source: String = "", val adjustment: String = ""
)
private data class HistoricalImportResult(val bars: List<HistoricalBar>, val skipped: Int, val duplicates: Int)
private data class BacktestResult(
    val finalEquity: Double, val returnPct: Double, val annualizedPct: Double,
    val maxDrawdownPct: Double, val completedTrades: Int, val openShares: Long,
    val feeTotal: Double, val stampDutyTotal: Double, val transferFeeTotal: Double, val slippageTotal: Double, val bars: Int, val winRatePct: Double, val profitFactor: Double?, val netProfit: Double, val netLoss: Double
)

private fun calculateSmaBacktest(
    bars: List<HistoricalBar>, shortPeriod: Int, longPeriod: Int,
    initialCash: Double, commissionBps: Double, slippageBps: Double,
    minimumCommission: Double = 5.0, stampDutyBps: Double = 5.0, transferFeeBps: Double = 0.1,
    evaluationStartIndex: Int = 0
): BacktestResult? {
    if (bars.size < longPeriod + 2 || shortPeriod < 2 || shortPeriod >= longPeriod ||
        initialCash <= 0 || commissionBps < 0 || slippageBps < 0 || minimumCommission < 0 || stampDutyBps < 0 || transferFeeBps < 0 ||
        !listOf(initialCash, commissionBps, slippageBps, minimumCommission, stampDutyBps, transferFeeBps).all { it.isFinite() } ||
        evaluationStartIndex < 0 || evaluationStartIndex >= bars.size) return null
    val closes = bars.map { it.close }
    fun sma(end: Int, period: Int): Double = (end - period + 1..end).map { closes[it] }.average()
    val commission = commissionBps / 10000.0
    val slippage = slippageBps / 10000.0
    var cash = initialCash
    var shares = 0L
    var completed = 0
    var fees = 0.0
    var stampDuties = 0.0
    var transferFees = 0.0
    var slippageCosts = 0.0
    var entryCost = 0.0
    var netProfit = 0.0
    var netLoss = 0.0
    var wins = 0
    var peak = initialCash
    var maxDrawdown = 0.0

    for (day in maxOf(1, evaluationStartIndex) until bars.size) {
        val signal = day - 1
        if (signal >= longPeriod && signal - 1 >= longPeriod - 1) {
            val currentShort = sma(signal, shortPeriod)
            val currentLong = sma(signal, longPeriod)
            val previousShort = sma(signal - 1, shortPeriod)
            val previousLong = sma(signal - 1, longPeriod)
            val executionOpen = bars[day].open
            if (shares == 0L && previousShort <= previousLong && currentShort > currentLong) {
                val executionPrice = executionOpen * (1 + slippage)
                var lots = kotlin.math.floor(cash / (executionPrice * 100 * (1 + commission + transferFeeBps / 10000.0))).toLong().coerceAtLeast(0)
                while (lots > 0) {
                    val n = lots * 100 * executionPrice
                    val estimate = if (commissionBps > 0) maxOf(n * commission, minimumCommission) else 0.0
                    if (n + estimate + n * transferFeeBps / 10000.0 <= cash) break
                    lots--
                }
                val buyShares = lots * 100
                if (buyShares > 0) {
                    val notional = buyShares * executionPrice
                    slippageCosts += buyShares * (executionPrice - executionOpen)
                    val fee = if (commissionBps > 0) maxOf(notional * commission, minimumCommission) else 0.0
                    val transfer = notional * transferFeeBps / 10000.0
                    cash -= notional + fee + transfer
                    shares = buyShares
                    fees += fee
                    transferFees += transfer
                    entryCost = notional + fee + transfer
                }
            } else if (shares > 0 && previousShort >= previousLong && currentShort < currentLong) {
                val executionPrice = executionOpen * (1 - slippage)
                val notional = shares * executionPrice
                slippageCosts += shares * (executionOpen - executionPrice)
                val fee = if (commissionBps > 0) maxOf(notional * commission, minimumCommission) else 0.0
                val stampDuty = notional * stampDutyBps / 10000.0
                val transfer = notional * transferFeeBps / 10000.0
                cash += notional - fee - stampDuty - transfer
                fees += fee
                stampDuties += stampDuty
                transferFees += transfer
                val tradePnl = (notional - fee - stampDuty - transfer) - entryCost
                if (tradePnl > 0) { netProfit += tradePnl; wins++ } else if (tradePnl < 0) { netLoss += -tradePnl }
                shares = 0
                entryCost = 0.0
                completed++
            }
        }
        val equity = cash + shares * bars[day].close
        if (equity > peak) peak = equity
        if (peak > 0) maxDrawdown = maxOf(maxDrawdown, (peak - equity) / peak * 100)
    }
    val finalEquity = cash + shares * bars.last().close
    val returnPct = (finalEquity / initialCash - 1) * 100
    val evaluationDays = bars.size - evaluationStartIndex
    val annualized = if (evaluationDays > 1 && finalEquity > 0) (Math.pow(finalEquity / initialCash, 252.0 / (evaluationDays - 1)) - 1) * 100 else -100.0
    return BacktestResult(finalEquity, returnPct, annualized, maxDrawdown, completed, shares, fees, stampDuties, transferFees, slippageCosts, evaluationDays, if (completed > 0) wins * 100.0 / completed else 0.0, if (netLoss > 0) netProfit / netLoss else null, netProfit, netLoss)
}

 
private data class WalkForwardFold(
    val label: String, val startDate: String, val endDate: String, val result: BacktestResult
)
private data class WalkForwardResult(
    val folds: List<WalkForwardFold>, val compoundedReturnPct: Double,
    val totalCompletedTrades: Int, val winRatePct: Double, val profitFactor: Double?
)

private fun calculateWalkForward(
    bars: List<HistoricalBar>, shortPeriod: Int, longPeriod: Int,
    initialCash: Double, commissionBps: Double, slippageBps: Double,
    minimumCommission: Double, stampDutyBps: Double, transferFeeBps: Double
): WalkForwardResult? {
    // First half is an expanding warm-up/history window; the remaining dates are split
    // into three strictly chronological, non-overlapping out-of-sample test folds.
    val warmup = maxOf(longPeriod + 2, bars.size / 2)
    val remaining = bars.size - warmup
    if (remaining < 60) return null
    val first = remaining / 3
    val second = remaining / 3
    val sizes = listOf(first, second, remaining - first - second)
    var start = warmup
    val folds = mutableListOf<WalkForwardFold>()
    sizes.forEachIndexed { index, size ->
        val end = start + size
        if (size < 20 || end > bars.size) return null
        val prefix = bars.take(end)
        val result = calculateSmaBacktest(prefix, shortPeriod, longPeriod, initialCash,
            commissionBps, slippageBps, minimumCommission, stampDutyBps, transferFeeBps, evaluationStartIndex = start) ?: return null
        folds += WalkForwardFold("第${index + 1}段", bars[start].date, bars[end - 1].date, result)
        start = end
    }
    val totalTrades = folds.sumOf { it.result.completedTrades }
    val totalWins = folds.sumOf { (it.result.winRatePct * it.result.completedTrades / 100.0).roundToInt() }
    val netProfit = folds.sumOf { it.result.netProfit }
    val netLoss = folds.sumOf { it.result.netLoss }
    val compounded = folds.fold(1.0) { acc, fold -> acc * (1.0 + fold.result.returnPct / 100.0) }
    return WalkForwardResult(folds, (compounded - 1.0) * 100.0, totalTrades,
        if (totalTrades > 0) totalWins * 100.0 / totalTrades else 0.0,
        if (netLoss > 0) netProfit / netLoss else null)
}

@Composable
internal fun BacktestScreen(prefs: SharedPreferences) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var history by remember { mutableStateOf<List<HistoricalBar>>(emptyList()) }
    var historyLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(context, prefs) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val a = JSONArray(HistoricalBarStore.from(context).readAllJson(prefs))
                (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    HistoricalBar(o.optString("code"), o.optString("date"), o.optDouble("open", Double.NaN),
                        o.optDouble("high", Double.NaN), o.optDouble("low", Double.NaN), o.optDouble("close", Double.NaN),
                        o.optLong("volume", 0L), o.optString("source"), o.optString("adjustment"))
                }.sortedWith(compareBy<HistoricalBar> { it.code }.thenBy { it.date })
            }.getOrDefault(emptyList())
        }
        history = loaded
        historyLoaded = true
    }
    var message by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var shortPeriod by remember { mutableStateOf("5") }
    var longPeriod by remember { mutableStateOf("20") }
    var initialCash by remember { mutableStateOf("100000") }
    var commissionBps by remember { mutableStateOf("3") }
    var slippageBps by remember { mutableStateOf("5") }
    var minimumCommission by remember { mutableStateOf("5") }
    var stampDutyBps by remember { mutableStateOf("5") }
    var transferFeeBps by remember { mutableStateOf("0.1") }
    var result by remember { mutableStateOf<BacktestResult?>(null) }
    var walkForwardResult by remember { mutableStateOf<WalkForwardResult?>(null) }

    fun persist(next: List<HistoricalBar>) {
        history = next
        val a = JSONArray()
        next.forEach { b ->
            a.put(JSONObject().put("code", b.code).put("date", b.date).put("open", b.open)
                .put("high", b.high).put("low", b.low).put("close", b.close).put("volume", b.volume)
                .put("source", b.source).put("adjustment", b.adjustment))
        }
        HistoricalBarStore.from(context).replaceAllJson(a.toString(), prefs)
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("无法读取文件")
            val parsed = parseHistoricalCsv(raw)
            require(parsed.bars.isNotEmpty()) { "没有有效日线数据；原有数据未被覆盖。" }
            persist((history.filterNot { old -> parsed.bars.any { it.code == old.code && it.date == old.date } } + parsed.bars)
                .sortedWith(compareBy<HistoricalBar> { it.code }.thenBy { it.date }))
            message = "导入完成：有效 ${parsed.bars.size} 条，跳过 ${parsed.skipped} 条，重复日期 ${parsed.duplicates} 条。"
            result = null
        }.onFailure { message = "导入失败：${it.message ?: "格式错误"}" }
    }
    val templateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runCatching {
            val csv = "code,date,open,high,low,close,volume,source,adjustment\n600000,2026-12-11,8.40,8.60,8.35,8.52,12345678,示例来源,未复权\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("无法写入模板")
            message = "日线 CSV 模板已导出。"
        }.onFailure { message = "模板导出失败：${it.message ?: "未知错误"}" }
    }

    val selectedBarsRaw = history.filter { it.code == code }
    // Older local stores may already contain duplicate dates from imports before 3.28.1.
    // Keep the last stored bar per date so duplicate rows cannot overweight SMA signals.
    val selectedBars = selectedBarsRaw.groupBy { it.date }.values.map { it.last() }.sortedBy { it.date }
    val adjustmentLabels = selectedBars.map { it.adjustment.trim() }.filter { it.isNotBlank() }.distinct()
    val hasUnknownAdjustment = selectedBars.any { it.adjustment.isBlank() }
    val hasMixedAdjustment = adjustmentLabels.size > 1
    val sourceLabels = selectedBars.map { it.source.trim() }.filter { it.isNotBlank() }.distinct()
    var confirmUnknownAdjustment by remember(code) { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("历史行情与策略回测", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text("导入日线 CSV · 双均线交叉策略 · 下一交易日开盘执行 · 校验复权口径", color = Color(0xFF9EADBF), fontSize = 11.sp)
                Button(onClick = { importLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/octet-stream")) }, enabled = historyLoaded, modifier = Modifier.fillMaxWidth()) { Text("导入历史日线 CSV") }
                OutlinedButton(onClick = { templateLauncher.launch("A股历史日线模板.csv") }, modifier = Modifier.fillMaxWidth()) { Text("导出日线 CSV 模板") }
                OutlinedButton(onClick = { persist(emptyList()); result = null; walkForwardResult = null; message = "已清空本地历史日线数据。" }, enabled = historyLoaded, modifier = Modifier.fillMaxWidth()) { Text("清空历史日线") }
                if (message.isNotBlank()) Text(message, color = Color(0xFF55C2A5), fontSize = 11.sp)
                Text(if (historyLoaded) "本地数据：${history.size} 条 · 覆盖 ${history.map { it.code }.distinct().size} 只股票" else "正在后台读取本地历史日线…", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6); result = null; walkForwardResult = null }, modifier = Modifier.fillMaxWidth(), label = { Text("回测股票代码") }, singleLine = true)
                Text("该股票有效日线：${selectedBars.size} 条 · 已剔除重复日期 ${selectedBarsRaw.size - selectedBars.size} 条", color = Color(0xFF9EADBF), fontSize = 10.sp)
                Text("数据来源：${if (sourceLabels.isEmpty()) "来源未知" else sourceLabels.joinToString("、")} · 复权口径：${if (adjustmentLabels.isEmpty()) "未知" else adjustmentLabels.joinToString("、")}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                if (hasMixedAdjustment) Text("禁止回测：该股票同时包含不同复权口径（${adjustmentLabels.joinToString("、")}），请清理并统一数据后再运行。", color = Color(0xFFFF8B80), fontSize = 11.sp)
                else if (hasUnknownAdjustment) {
                    Text("数据中存在未登记复权口径。请先核对 CSV 来源与复权方式；勾选确认后才能继续。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = confirmUnknownAdjustment, onCheckedChange = { confirmUnknownAdjustment = it; result = null })
                        Text("我已核对全部数据使用相同复权口径", color = Color(0xFFB7C4D5), fontSize = 10.sp)
                    }
                }
                if (sourceLabels.size > 1) Text("提示：数据来自多个来源，请确认价格定义、交易日历和复权口径一致。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    BacktestField("短均线周期", shortPeriod, { shortPeriod = it.filter(Char::isDigit); result = null; walkForwardResult = null }, Modifier.weight(1f))
                    BacktestField("长均线周期", longPeriod, { longPeriod = it.filter(Char::isDigit); result = null; walkForwardResult = null }, Modifier.weight(1f))
                }
                BacktestField("初始资金（元）", initialCash, { initialCash = it.filter { c -> c.isDigit() || c == '.' }; result = null; walkForwardResult = null })
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    BacktestField("佣金（基点）", commissionBps, { commissionBps = it.filter { c -> c.isDigit() || c == '.' }; result = null; walkForwardResult = null }, Modifier.weight(1f))
                    BacktestField("滑点（基点）", slippageBps, { slippageBps = it.filter { c -> c.isDigit() || c == '.' }; result = null; walkForwardResult = null }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    BacktestField("最低佣金/单（元）", minimumCommission, { minimumCommission = it.filter { c -> c.isDigit() || c == '.' }; result = null; walkForwardResult = null }, Modifier.weight(1f))
                    BacktestField("卖出印花税（基点）", stampDutyBps, { stampDutyBps = it.filter { c -> c.isDigit() || c == '.' }; result = null; walkForwardResult = null }, Modifier.weight(1f))
                }
                BacktestField("双向过户费（基点）", transferFeeBps, { transferFeeBps = it.filter { c -> c.isDigit() || c == '.' }; result = null; walkForwardResult = null })
                Button(onClick = {
                    walkForwardResult = null
                    val s = shortPeriod.toIntOrNull() ?: 0
                    val l = longPeriod.toIntOrNull() ?: 0
                    val cash = initialCash.toDoubleOrNull() ?: 0.0
                    val fee = commissionBps.toDoubleOrNull() ?: 0.0
                    val slip = slippageBps.toDoubleOrNull() ?: 0.0
                    val minFee = minimumCommission.toDoubleOrNull() ?: -1.0
                    val stamp = stampDutyBps.toDoubleOrNull() ?: -1.0
                    val transfer = transferFeeBps.toDoubleOrNull() ?: -1.0
                    val validInputs = s in 2..120 && l in 3..250 && s < l && cash.isFinite() && cash in 1000.0..1000000000.0 && fee.isFinite() && fee in 0.0..1000.0 && slip.isFinite() && slip in 0.0..500.0 && minFee.isFinite() && minFee in 0.0..1000.0 && stamp.isFinite() && stamp in 0.0..100.0 && transfer.isFinite() && transfer in 0.0..10.0
                    val dataGatePassed = !hasMixedAdjustment && (!hasUnknownAdjustment || confirmUnknownAdjustment)
                    if (!historyLoaded) {
                        message = "历史行情仍在加载，请稍后再运行。"
                    } else {
                        scope.launch {
                            val computed = if (validInputs && dataGatePassed) withContext(Dispatchers.Default) {
                                calculateSmaBacktest(selectedBars, s, l, cash, fee, slip, minFee, stamp, transfer)
                            } else null
                            result = computed
                            message = when {
                                hasMixedAdjustment -> "回测已阻止：请先统一该股票历史日线的复权口径。"
                                hasUnknownAdjustment && !confirmUnknownAdjustment -> "回测已阻止：请核对并确认未知复权口径的数据。"
                                computed == null -> "回测无法运行：周期需为短线2–120、长线3–250且短线小于长线；资金1000–10亿元；佣金0–1000基点、最低佣金0–1000元、印花税0–100基点、过户费0–10基点、滑点0–500基点，并确保样本足够。"
                                else -> ""
                            }
                        }
                    }
                }, enabled = historyLoaded, modifier = Modifier.fillMaxWidth()) { Text("运行双均线回测") }
                OutlinedButton(onClick = {
                    result = null
                    val s = shortPeriod.toIntOrNull() ?: 0
                    val l = longPeriod.toIntOrNull() ?: 0
                    val cash = initialCash.toDoubleOrNull() ?: 0.0
                    val fee = commissionBps.toDoubleOrNull() ?: 0.0
                    val slip = slippageBps.toDoubleOrNull() ?: 0.0
                    val minFee = minimumCommission.toDoubleOrNull() ?: -1.0
                    val stamp = stampDutyBps.toDoubleOrNull() ?: -1.0
                    val transfer = transferFeeBps.toDoubleOrNull() ?: -1.0
                    val validInputs = s in 2..120 && l in 3..250 && s < l && cash.isFinite() && cash in 1000.0..1000000000.0 && fee.isFinite() && fee in 0.0..1000.0 && slip.isFinite() && slip in 0.0..500.0 && minFee.isFinite() && minFee in 0.0..1000.0 && stamp.isFinite() && stamp in 0.0..100.0 && transfer.isFinite() && transfer in 0.0..10.0
                    val dataGatePassed = !hasMixedAdjustment && (!hasUnknownAdjustment || confirmUnknownAdjustment)
                    if (!historyLoaded) {
                        message = "历史行情仍在加载，请稍后再运行。"
                    } else {
                        scope.launch {
                            val computed = if (validInputs && dataGatePassed) withContext(Dispatchers.Default) {
                                calculateWalkForward(selectedBars, s, l, cash, fee, slip, minFee, stamp, transfer)
                            } else null
                            walkForwardResult = computed
                            message = when {
                                hasMixedAdjustment -> "滚动验证已阻止：请先统一该股票历史日线的复权口径。"
                                hasUnknownAdjustment && !confirmUnknownAdjustment -> "滚动验证已阻止：请先确认数据复权口径。"
                                computed == null -> "滚动样本外验证至少需要 60 个测试交易日，并提供足够的前置均线历史；请检查样本长度、交易成本参数和数据口径。"
                                else -> ""
                            }
                        }
                    }
                }, enabled = historyLoaded, modifier = Modifier.fillMaxWidth()) { Text("运行三段滚动样本外验证") }
                result?.let { r ->
                    Text("回测结果", color = Color.White, fontWeight = FontWeight.Bold)
                    BacktestMetric("期末资产", r.finalEquity, false)
                    BacktestMetric("区间收益率", r.returnPct, true, true)
                    BacktestMetric("年化收益率估算", r.annualizedPct, true, true)
                    BacktestMetric("最大回撤", r.maxDrawdownPct, true)
                    BacktestMetric("已完成交易次数", r.completedTrades.toDouble(), false, false, true)
                    BacktestMetric("累计佣金（含每笔最低收费）", r.feeTotal, false)
                    BacktestMetric("卖出印花税", r.stampDutyTotal, false)
                    BacktestMetric("双向过户费", r.transferFeeTotal, false)
                    BacktestMetric("估算滑点成本", r.slippageTotal, false)
                    BacktestMetric("交易费用合计（不含滑点）", r.feeTotal + r.stampDutyTotal + r.transferFeeTotal, false)
                    BacktestMetric("费用+滑点成本", r.feeTotal + r.stampDutyTotal + r.transferFeeTotal + r.slippageTotal, false)
                    BacktestMetric("已完成交易胜率", r.winRatePct, true)
                    Text("净利润因子：" + (if (r.completedTrades == 0) "无完整交易（不可计算）" else r.profitFactor?.let { fmtBt(it) } ?: "无亏损交易（不可计算）") + " · 净盈利 ¥" + fmtBt(r.netProfit) + " · 净亏损 ¥" + fmtBt(r.netLoss), color = Color(0xFF9EADBF), fontSize = 10.sp)
                    BacktestMetric("期末持股", r.openShares.toDouble(), false, false, true)
                    if (r.completedTrades == 0) Text("当前样本没有完成买卖闭环，胜率和盈利因子不可用。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                    else if (r.completedTrades < 30) Text("样本不足：仅 ${r.completedTrades} 笔已完成交易，胜率和盈利因子容易受个别交易影响；建议至少 30 笔，并进一步做样本外验证。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                    if (r.openShares > 0) Text("期末仍持仓；区间收益含未实现盈亏，但胜率/盈利因子仅统计已完成交易。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                    Text("样本日数：${r.bars}；最大回撤按每日收盘权益相对历史峰值计算；年化按 252 个交易日近似，未校正缺失交易日。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
                walkForwardResult?.let { wf ->
                    Text("滚动样本外验证（固定参数）", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("前三段按时间顺序连续测试，前置历史只用于计算均线；每段测试独立从初始资金开始，不跨段持仓。三段复合收益：${fmtBt(wf.compoundedReturnPct)}% · 完成交易：${wf.totalCompletedTrades} · 汇总胜率：${fmtBt(wf.winRatePct)}% · 汇总净利润因子：${wf.profitFactor?.let { fmtBt(it) } ?: "不可计算"}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    wf.folds.forEach { fold ->
                        Text("${fold.label}：${fold.startDate} 至 ${fold.endDate}", color = Color(0xFFB7C4D5), fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                        Text("区间收益 ${fmtBt(fold.result.returnPct)}% · 最大回撤 ${fmtBt(fold.result.maxDrawdownPct)}% · 完成交易 ${fold.result.completedTrades} · 胜率 ${fmtBt(fold.result.winRatePct)}%", color = Color(0xFF9EADBF), fontSize = 10.sp)
                        Text("佣金 ¥${fmtBt(fold.result.feeTotal)} · 印花税 ¥${fmtBt(fold.result.stampDutyTotal)} · 过户费 ¥${fmtBt(fold.result.transferFeeTotal)} · 滑点 ¥${fmtBt(fold.result.slippageTotal)}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    }
                    if (wf.totalCompletedTrades < 30) Text("样本警告：三段合计仅 ${wf.totalCompletedTrades} 笔完整交易，统计不稳定，不能据此认定策略有效。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                    Text("注意：本验证不进行参数寻优；每段重置资金、不跨段持仓，结果是固定双均线规则的连续时间切片检验，不等于真实组合连续交易，也未解决幸存者偏差、公司行动和全部交易摩擦。", color = Color(0xFFFFB36B), fontSize = 10.sp)
                }
                Text("策略规则：短均线上穿长均线后，于下一交易日开盘买入；下穿后于下一交易日开盘卖出。按 100 股整数手，佣金按费率与每笔最低收费孰高计算（佣金费率为0时佣金为0）；印花税仅卖出收取，过户费买卖双向收取，滑点单独估算。最低佣金5元、印花税5基点、过户费0.1基点为可编辑示例值，非官方费率承诺，请按实际券商协议及交易规则核对。回测前会检查数据复权口径；混合复权口径禁止运行，未知口径需人工确认。仍未模拟分红、停牌、涨跌停成交限制、市场冲击和资金闲置收益。历史回测不代表未来表现。", color = Color(0xFFFFB36B), fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun BacktestField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(value, onChange, modifier = modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
}

@Composable
private fun BacktestMetric(title: String, value: Double, percent: Boolean, colorize: Boolean = false, integer: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color = Color(0xFF9EADBF), fontSize = 11.sp)
        Text(if (integer) value.toLong().toString() else if (percent) "${fmtBt(value)}%" else "¥${fmtBt(value)}",
            color = if (colorize && value < 0) Color(0xFFFF8B80) else Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
    }
}

private fun parseHistoricalCsv(raw: String): HistoricalImportResult {
    val rows = parseBacktestCsv(raw.removePrefix("\uFEFF"))
    require(rows.isNotEmpty()) { "文件为空" }
    val header = rows.first().map { it.trim().lowercase(Locale.ROOT).replace("_", "").replace(" ", "") }
    fun col(vararg names: String): Int = header.indexOfFirst { it in names }
    val codeCol = col("code", "tscode", "symbol", "股票代码", "证券代码")
    val dateCol = col("date", "tradedate", "日期", "交易日期")
    val sourceCol = col("source", "datasource", "数据来源")
    val adjustmentCol = col("adjustment", "adj", "复权口径", "复权方式")
    val hasHeader = codeCol >= 0 && dateCol >= 0
    val indexes = if (hasHeader) intArrayOf(codeCol, dateCol, col("open", "开盘价"), col("high", "最高价"),
        col("low", "最低价"), col("close", "收盘价"), col("volume", "vol", "成交量"))
    else intArrayOf(0, 1, 2, 3, 4, 5, 6)
    val data = if (hasHeader) rows.drop(1) else rows
    val unique = linkedMapOf<String, HistoricalBar>()
    var skipped = 0
    var duplicates = 0
    data.forEach { row ->
        if (row.all { it.isBlank() }) return@forEach
        fun value(index: Int): String = row.getOrNull(index)?.trim().orEmpty()
        val code = value(indexes[0]).removeSuffix(".SH").removeSuffix(".SZ").removeSuffix(".BJ")
        val date = normalizeBacktestDate(value(indexes[1]))
        val open = value(indexes[2]).toDoubleOrNull()
        val high = value(indexes[3]).toDoubleOrNull()
        val low = value(indexes[4]).toDoubleOrNull()
        val close = value(indexes[5]).toDoubleOrNull()
        val volume = value(indexes[6]).replace(",", "").toLongOrNull()
        val valid = code.matches(Regex("\\d{6}")) && date != null &&
            open != null && high != null && low != null && close != null && volume != null &&
            listOf(open, high, low, close).all { it.isFinite() && it > 0.0 } &&
            volume >= 0 && high >= maxOf(open, low, close) && low <= minOf(open, high, close)
        if (!valid) skipped++ else {
            val source = if (sourceCol >= 0) row.getOrNull(sourceCol)?.trim().orEmpty() else ""
            val adjustment = if (adjustmentCol >= 0) row.getOrNull(adjustmentCol)?.trim().orEmpty() else ""
            val bar = HistoricalBar(code, date!!, open!!, high!!, low!!, close!!, volume!!, source, adjustment)
            val key = "${code}-${bar.date}"
            if (unique.containsKey(key)) duplicates++
            unique[key] = bar
        }
    }
    return HistoricalImportResult(unique.values.toList(), skipped, duplicates)
}

private fun normalizeBacktestDate(raw: String): String? {
    val value = raw.trim().take(10)
    val date = runCatching {
        when {
            value.matches(Regex("\\d{8}")) -> LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE)
            value.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) -> LocalDate.parse(value)
            value.matches(Regex("\\d{4}/\\d{2}/\\d{2}")) -> LocalDate.parse(value, DateTimeFormatter.ofPattern("yyyy/MM/dd"))
            else -> null
        }
    }.getOrNull()
    return date?.toString()
}

private fun parseBacktestCsv(text: String): List<List<String>> {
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
}

private fun fmtBt(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
