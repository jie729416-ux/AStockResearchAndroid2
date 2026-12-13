package com.astock.research

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF101827)
private val Panel = Color(0xFF1B293B)
private val Accent = Color(0xFF55C2A5)
private val Muted = Color(0xFF9EADBF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AutoMarketSyncScheduler.ensureScheduled(this)
        FreeMarketDataScheduler.ensureScheduled(this)
        AutoDailyReviewScheduler.ensureScheduled(this)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Navy, surface = Panel)) { ResearchApp() } }
    }
}

internal data class Stock(val code: String, val name: String, val sector: String, val note: String, val market: String = "", val exchange: String = "", val listDate: String = "", val tsCode: String = "")

private data class MarketQuote(
    val code: String,
    val name: String,
    val lastPrice: Double?,
    val changePercent: Double?,
    val asOfEpochMillis: Long?,
    val sourceName: String,
    val isDelayed: Boolean
)

private data class DailyBar(
    val tradeDate: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long,
    val sourceName: String
)

private sealed interface MarketDataResult<out T> {
    data class Available<T>(val value: T) : MarketDataResult<T>
    data class Unavailable(val reason: String) : MarketDataResult<Nothing>
    data class Failed(val reason: String) : MarketDataResult<Nothing>
}

private interface MarketDataProvider {
    val providerId: String
    val displayName: String
    val licenseStatus: String
    suspend fun getQuote(code: String): MarketDataResult<MarketQuote>
    suspend fun getDailyBars(code: String, from: String, to: String): MarketDataResult<List<DailyBar>>
}

private object MarketDataProviders {
    // No provider is enabled until its API contract, redistribution rights and stability are verified.
    val configured: List<MarketDataProvider> = emptyList()
    fun availability(): String = if (configured.isEmpty()) {
        "暂无已验证并启用的数据服务"
    } else {
        "已配置 ${configured.size} 个数据服务"
    }
}
private val stocks = listOf(
    Stock("600519", "贵州茅台", "白酒", "关注品牌力、渠道与消费需求。"),
    Stock("000858", "五粮液", "白酒", "关注产品结构与渠道库存。"),
    Stock("300750", "宁德时代", "动力电池", "关注全球份额、价格与技术迭代。"),
    Stock("002594", "比亚迪", "新能源汽车", "关注销量、毛利率与竞争格局。"),
    Stock("601318", "中国平安", "保险", "关注新业务价值、投资收益与资产质量。"),
    Stock("600036", "招商银行", "银行", "关注净息差、资产质量与分红。"),
    Stock("000333", "美的集团", "家电", "关注海外业务、现金流与回购。"),
    Stock("601899", "紫金矿业", "有色金属", "关注产量、成本与金属价格。"),
    Stock("600900", "长江电力", "公用事业", "关注来水、电价与资本开支。"),
    Stock("688981", "中芯国际", "半导体", "关注产能利用率、制程与资本开支。")
)

@Composable
private fun ResearchApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("astock_local", 0) }
    var page by remember { mutableStateOf("总览") }
    var backupMessage by remember { mutableStateOf("") }
    var pendingRestore by remember { mutableStateOf<String?>(null) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    val exportTemplate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runCatching {
            val csv = "代码,名称,行业\n600000,浦发银行,银行\n000001,平安银行,银行\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
                ?: error("无法写入模板文件")
            backupMessage = "股票导入模板已导出。请按每行一只股票填写。"
        }.onFailure { backupMessage = "模板导出失败：${it.message ?: "未知错误"}" }
    }
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                val data = JSONObject()
                prefs.all.forEach { (key, value) ->
                    data.put(key, when (value) {
                        is Set<*> -> JSONArray(value.filterIsInstance<String>())
                        else -> value
                    })
                }
                data.put("historical_bars", HistoricalBarStore.from(context).readAllJson(prefs))
                val digest = MessageDigest.getInstance("SHA-256").digest(data.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                val root = JSONObject().put("app", "AStockResearchAndroid").put("formatVersion", 2).put("sha256", digest).put("data", data)
                context.contentResolver.openOutputStream(uri)?.use { it.write(root.toString(2).toByteArray(Charsets.UTF_8)) }
                    ?: error("无法写入所选文件")
                backupMessage = "备份导出成功。请妥善保存 JSON 文件。"
            }.onFailure { backupMessage = "导出失败：${it.message ?: "未知错误"}" }
        }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("无法读取所选文件")
                val root = JSONObject(raw)
                require(root.optString("app") == "AStockResearchAndroid") { "文件不是本应用的备份" }
                val format = root.optInt("formatVersion")
                require(format == 1 || format == 2) { "不支持的备份格式" }
                val data = root.getJSONObject("data")
                if (format == 2) {
                    val actual = MessageDigest.getInstance("SHA-256").digest(data.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                    require(actual.equals(root.optString("sha256"), ignoreCase = true)) { "备份校验失败，文件可能已损坏或被修改" }
                }
                val keys = data.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    require(key.matches(Regex("[A-Za-z0-9_]+"))) { "备份包含无效字段" }
                    val value = data.get(key)
                    require(value is String || value is Boolean || value is Int || value is Long ||
                        value is Double || value is JSONArray || value === JSONObject.NULL) { "备份字段类型不受支持：$key" }
                    if (value is JSONArray) {
                        require((0 until value.length()).all { value.opt(it) is String }) { "备份列表格式无效：$key" }
                    }
                }
                pendingRestore = raw
                showRestoreConfirm = true
                backupMessage = "备份文件检查通过，请确认后覆盖当前资料。"
            }.onFailure { backupMessage = "备份检查失败：${it.message ?: "文件格式无效"}" }
        }
    }
    var query by remember { mutableStateOf("") }
    var selectedSector by remember { mutableStateOf("全部") }
    var minScore by remember { mutableFloatStateOf(0f) }
    var current by remember { mutableStateOf(stocks.first()) }
    var customStocks by remember {
        mutableStateOf(run {
            val manual = prefs.getStringSet("custom_stocks", emptySet())?.mapNotNull { row ->
                val parts = row.split("\\t")
                if (parts.size >= 3) Stock(parts[0], parts[1], parts[2], "用户添加的自定义股票") else null
            } ?: emptyList()
            val masterJson = runCatching { JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]") }.getOrDefault(JSONArray())
            val master = (0 until masterJson.length()).mapNotNull { index ->
                val item = masterJson.optJSONObject(index) ?: return@mapNotNull null
                val code = item.optString("code")
                val name = item.optString("name")
                if (!code.matches(Regex("\\d{6}")) || name.isBlank() || stocks.any { it.code == code }) null
                else Stock(code, name, item.optString("industry", "未分类"), "Tushare Pro 自动维护证券主数据",
                    item.optString("market"), item.optString("exchange"), item.optString("list_date"), item.optString("ts_code"))
            }
            (manual + master).distinctBy { it.code }
        })
    }
    val allStocks = stocks + customStocks
    var showAddStock by remember { mutableStateOf(false) }
    var showImportStocks by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importMessage by remember { mutableStateOf("") }
    var newCode by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newSector by remember { mutableStateOf("") }
    var watch by remember { mutableStateOf(prefs.getStringSet("watch", emptySet())?.toSet() ?: emptySet()) }
    var notes by remember { mutableStateOf(prefs.getString("notes", "") ?: "") }
    var alerts by remember { mutableStateOf(prefs.getString("alerts", "") ?: "") }
    var capital by remember { mutableStateOf("100000") }
    var riskPct by remember { mutableStateOf("1") }
    var entryPrice by remember { mutableStateOf("") }
    var stopPrice by remember { mutableStateOf("") }
    val pages = listOf("总览", "股票库", "选股", "策略选股", "智能决策", "仓位决策", "自动复盘", "研究", "研究档案", "事件日历", "财务数据", "估值", "回测", "报告导出", "公告中心", "Tushare接入", "免费行情", "证券主数据", "行业板块", "概念板块", "联动分析", "轮动追踪", "自选监控", "数据质检", "自选", "组合", "交易记录", "收益分析", "组合风控", "预警", "风控", "笔记", "备份", "数据源", "行情", "K线")
    Scaffold(containerColor = Navy, bottomBar = {
        NavigationBar(containerColor = Panel) {
            pages.take(4).forEach { p ->
                NavigationBarItem(selected = page == p, onClick = { page = p },
                    icon = { Text(when (p) { "总览" -> "⌂"; "股票库" -> "▦"; "选股" -> "⌕"; else -> "◎" }) },
                    label = { Text(p, fontSize = 10.sp) })
            }
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("A股智能投研终端", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("研究工作台 · 3.43.0", color = Muted, fontSize = 12.sp)
                }
                Text("● 联网看盘 · 前台自动刷新", color = Accent, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                pages.drop(4).forEach { p -> FilterChip(selected = page == p, onClick = { page = p }, label = { Text(p) }) }
            }
            Spacer(Modifier.height(10.dp))
            when (page) {
                "总览" -> Overview(watch.size, notes.isNotBlank(), alerts.isNotBlank()) { page = it }
                "股票库", "选股" -> {
                    val sectors = listOf("全部") + allStocks.map { it.sector }.distinct().sorted()
                    val candidates = allStocks.filter { stock ->
                        (query.isBlank() || stock.code.contains(query) || stock.name.contains(query)) &&
                        (page != "选股" || selectedSector == "全部" || stock.sector == selectedSector)
                    }
                    val results = candidates.filter { stock ->
                        val keys = listOf("fundamental", "growth", "valuation", "trend", "sentiment")
                        val weights = listOf(0.25f, 0.20f, 0.20f, 0.20f, 0.15f)
                        val score = keys.indices.sumOf { i ->
                            (prefs.getFloat("score_${stock.code}_${keys[i]}", 50f) * weights[i]).toDouble()
                        }.toFloat()
                        page != "选股" || score >= minScore
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (page == "选股") "条件选股 · ${results.size} 只符合" else "股票库 · ${allStocks.size} 只", color = Muted, fontSize = 12.sp)
                        Row { TextButton(onClick = { showImportStocks = true }) { Text("批量导入", color = Accent) }; TextButton(onClick = { showAddStock = true }) { Text("＋ 添加", color = Accent) } }
                    }
                    OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("输入股票代码或名称") }, singleLine = true)
                    if (page == "选股") {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            sectors.forEach { sector ->
                                FilterChip(selected = selectedSector == sector, onClick = { selectedSector = sector }, label = { Text(sector) })
                            }
                        }
                        Text("手动综合评分不低于：${minScore.toInt()} 分", color = Color.White, fontSize = 12.sp)
                        Slider(value = minScore, onValueChange = { minScore = it }, valueRange = 0f..100f)
                        Text("未填写的研究评分按 50 分计算；筛选仅使用本机手动评分。", color = Muted, fontSize = 11.sp)
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(results) { stock ->
                            StockCard(stock, watch.contains(stock.code), { current = stock; page = "研究" }, {
                                watch = if (watch.contains(stock.code)) watch - stock.code else watch + stock.code
                                prefs.edit().putStringSet("watch", watch).apply()
                            })
                        }
                    }
                }
                "策略选股" -> StrategyScreen(prefs)
                "智能决策" -> InvestmentDecisionScreen(prefs)
                "仓位决策" -> MarketPositionScreen(prefs)
                "自动复盘" -> AutoReviewScreen(prefs)
                "研究档案" -> ResearchMemoScreen(prefs)
                "事件日历" -> CatalystCalendarScreen(prefs)
                "财务数据" -> FinancialWorkbenchScreen(prefs)
                "估值" -> DcfValuationScreen(prefs)
                "回测" -> BacktestScreen(prefs)
                "报告导出" -> ResearchReportScreen(prefs)
                "公告中心" -> AnnouncementsScreen(prefs)
                "免费行情" -> FreeMarketDataScreen(context, prefs)
                "证券主数据" -> StockMasterScreen(prefs)
                "行业板块" -> IndustryBoardScreen(prefs)
                "概念板块" -> ConceptBoardScreen(prefs)
                "联动分析" -> SectorConceptLinkScreen(prefs)
                "轮动追踪" -> RotationTrackerScreen(prefs)
                "自选监控" -> WatchlistMonitorScreen(prefs)
                "Tushare接入" -> TushareDataScreen(prefs) { imported ->
                    val importedCodes = imported.map { it.code }.toSet()
                    val staticCodes = stocks.map { it.code }.toSet()
                    val merged = (customStocks.filterNot { it.code in importedCodes } + imported.filterNot { it.code in staticCodes })
                        .distinctBy { it.code }
                    customStocks = merged
                    prefs.edit().putStringSet("custom_stocks", merged.map { "${it.code}\\t${it.name}\\t${it.sector}" }.toSet()).apply()
                    val master = JSONArray()
                    imported.forEach { stock ->
                        master.put(JSONObject().put("code", stock.code).put("name", stock.name)
                            .put("industry", stock.sector).put("market", stock.market)
                            .put("exchange", stock.exchange).put("list_date", stock.listDate)
                            .put("ts_code", stock.tsCode).put("source", "Tushare Pro stock_basic")
                            .put("synced_at", System.currentTimeMillis()))
                    }
                    prefs.edit().putString("stock_master_metadata", master.toString()).apply()
                }
                "数据质检" -> DataQualityScreen(prefs)
                "研究" -> ResearchDetail(current, watch.contains(current.code), prefs, {
                    watch = watch + current.code
                    prefs.edit().putStringSet("watch", watch).apply()
                })
                "组合" -> PortfolioScreen(prefs)
                "交易记录" -> TradeJournalScreen(prefs)
                "收益分析" -> LedgerAnalyticsScreen(prefs)
                "组合风控" -> PortfolioRiskScreen(prefs)
                "自选" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(allStocks.filter { watch.contains(it.code) }) { stock ->
                        StockCard(stock, true, { current = stock; page = "研究" }, {
                            watch = watch - stock.code
                            prefs.edit().putStringSet("watch", watch).apply()
                        })
                    }
                }
                "预警" -> PriceAlertScreen(prefs)
                "风控" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("单笔风险与仓位估算", color = Color.White, fontWeight = FontWeight.Bold)
                    OutlinedTextField(capital, { capital = it.filter { ch -> ch.isDigit() || ch == '.' } }, modifier = Modifier.fillMaxWidth(), label = { Text("账户资金（元）") }, singleLine = true)
                    OutlinedTextField(riskPct, { riskPct = it.filter { ch -> ch.isDigit() || ch == '.' } }, modifier = Modifier.fillMaxWidth(), label = { Text("单笔风险预算（资金百分比）") }, singleLine = true)
                    OutlinedTextField(entryPrice, { entryPrice = it.filter { ch -> ch.isDigit() || ch == '.' } }, modifier = Modifier.fillMaxWidth(), label = { Text("计划买入价（元）") }, singleLine = true)
                    OutlinedTextField(stopPrice, { stopPrice = it.filter { ch -> ch.isDigit() || ch == '.' } }, modifier = Modifier.fillMaxWidth(), label = { Text("计划止损价（元）") }, singleLine = true)
                    val funds = capital.toDoubleOrNull() ?: 0.0
                    val budget = funds * (riskPct.toDoubleOrNull() ?: 0.0) / 100.0
                    val entry = entryPrice.toDoubleOrNull() ?: 0.0
                    val stop = stopPrice.toDoubleOrNull() ?: 0.0
                    val perShare = entry - stop
                    val shares = if (funds > 0 && budget > 0 && entry > stop && stop >= 0) (budget / perShare / 100.0).toInt() * 100 else 0
                    val positionValue = shares * entry
                    val estimatedLoss = shares * perShare
                    InfoCard("单笔风险预算", "¥" + "%.2f".format(budget))
                    InfoCard("估算买入股数（按100股整数手）", "$shares 股")
                    InfoCard("估算占用资金", "¥" + "%.2f".format(positionValue))
                    InfoCard("触及止损时估算亏损", "¥" + "%.2f".format(estimatedLoss))
                    if (entry > 0 && stop >= entry) Text("止损价应低于计划买入价，当前无法计算。", color = Color(0xFFFFB36B), fontSize = 12.sp)
                    else if (entry > 0 && stop >= 0 && shares == 0) Text("按当前风险预算不足以买入一手，或请检查输入。", color = Muted, fontSize = 12.sp)
                    Text("仅为数学估算，不构成投资建议；未计入跳空、滑点、费用、涨跌停及流动性影响。A股交易单位按100股估算，特殊证券规则可能不同。", color = Muted, fontSize = 12.sp)
                }
                "笔记" -> Column(Modifier.fillMaxSize()) {
                    Text("研究笔记", color = Color.White, fontWeight = FontWeight.Bold)
                    OutlinedTextField(notes, { notes = it; prefs.edit().putString("notes", it).apply() },
                        modifier = Modifier.fillMaxWidth().weight(1f), label = { Text("记录逻辑、风险、催化剂和跟踪指标") })
                }
                "行情" -> LiveMarketScreen(allStocks, watch) { current = it; page = "研究" }
                "K线" -> KLineScreen(prefs, current.code)
                "数据源" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("数据源管理", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("已接入腾讯公开报价接口用于联网看盘；报价可能延迟或受限，历史日线仍由免费历史行情模块维护。", color = Muted, fontSize = 12.sp)
                    DataSourceRow("上海证券交易所", "上市公司公告、规则、市场信息", "官方公告与规则入口；行情报价通过联网数据源获取。", "https://www.sse.com.cn/") {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.sse.com.cn/")))
                    }
                    DataSourceRow("深圳证券交易所", "上市公司公告、规则、市场信息", "官方公开信息入口；行情数据尚未接入。", "https://www.szse.cn/") {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.szse.cn/")))
                    }
                    DataSourceRow("北京证券交易所", "上市公司公告、规则、市场信息", "官方公开信息入口；行情数据尚未接入。", "https://www.bse.cn/") {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.bse.cn/")))
                    }
                    DataSourceRow("巨潮资讯", "上市公司公告与定期报告", "公告检索入口；本应用尚未自动同步公告。", "https://www.cninfo.com.cn/") {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.cninfo.com.cn/")))
                    }
                    Text("接入原则", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("后续接入前需核实数据授权、接口条款、更新频率、历史数据范围和异常处理。未完成验证前，不显示模拟价格、财务指标或资金流。", color = Muted, fontSize = 12.sp)
                    Text("股票库目前包含内置示例及你自行导入的股票，不等于完整 A 股证券主数据。", color = Color(0xFFFFB36B), fontSize = 12.sp)
                }
                "备份" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("本地数据备份与恢复", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("备份包含自选股、自定义股票、五维研究评分、研究笔记和本地预警规则等应用本地设置。", color = Muted, fontSize = 12.sp)
                    Button(onClick = { exportBackup.launch("A股智能投研终端_本地备份.json") }, modifier = Modifier.fillMaxWidth()) { Text("导出备份文件（含完整性校验）") }
                    OutlinedButton(onClick = { exportTemplate.launch("A股股票批量导入模板.csv") }, modifier = Modifier.fillMaxWidth()) { Text("导出股票导入 CSV 模板") }
                    OutlinedButton(onClick = { importBackup.launch(arrayOf("application/json", "text/json", "text/plain")) }, modifier = Modifier.fillMaxWidth()) { Text("从备份文件恢复") }
                    if (backupMessage.isNotBlank()) Text(backupMessage, color = Accent, fontSize = 12.sp)
                    Text("注意：恢复会覆盖当前应用保存的本地数据。建议先导出当前数据；请只选择可信的备份文件。", color = Color(0xFFFFB36B), fontSize = 12.sp)
                    Text("风控页面中临时输入的账户资金、价格等计算参数不属于已保存资料，不会随备份恢复。", color = Muted, fontSize = 11.sp)
                }
            }
            if (showRestoreConfirm) {
                AlertDialog(
                    onDismissRequest = { showRestoreConfirm = false; pendingRestore = null },
                    title = { Text("确认恢复备份？") },
                    text = { Text("文件完整性检查已通过。继续操作将覆盖当前应用保存的本地资料，建议确认你已另行保存当前数据。") },
                    confirmButton = {
                        TextButton(onClick = {
                            runCatching {
                                val root = JSONObject(pendingRestore ?: error("备份内容不存在"))
                                val data = root.getJSONObject("data")
                                val editor = prefs.edit().clear()
                                val keys = data.keys()
                                while (keys.hasNext()) {
                                    val key = keys.next()
                                    when (val value = data.get(key)) {
                                        is JSONArray -> editor.putStringSet(key, (0 until value.length()).map { value.getString(it) }.toSet())
                                        is Boolean -> editor.putBoolean(key, value)
                                        is Int -> editor.putInt(key, value)
                                        is Long -> editor.putLong(key, value)
                                        is Double -> editor.putFloat(key, value.toFloat())
                                        JSONObject.NULL -> editor.putString(key, "")
                                        else -> editor.putString(key, value.toString())
                                    }
                                }
                                check(editor.commit()) { "保存备份数据失败" }
                                HistoricalBarStore.from(context).replaceAllJson(data.optString("historical_bars", "[]"), prefs)
                                backupMessage = "恢复成功。建议重新打开页面核对自选股、笔记和评分。"
                            }.onFailure { backupMessage = "恢复失败：${it.message ?: "未知错误"}" }
                            showRestoreConfirm = false
                            pendingRestore = null
                        }) { Text("确认覆盖并恢复") }
                    },
                    dismissButton = { TextButton(onClick = { showRestoreConfirm = false; pendingRestore = null }) { Text("取消") } }
                )
            }
            if (showImportStocks) {
                AlertDialog(
                    onDismissRequest = { showImportStocks = false },
                    title = { Text("批量导入股票") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("每行一只，格式：代码,名称,行业。例：600000,浦发银行,银行", color = Muted, fontSize = 12.sp)
                            OutlinedTextField(importText, { importText = it }, modifier = Modifier.fillMaxWidth().height(180.dp), label = { Text("粘贴多行股票资料") })
                            if (importMessage.isNotBlank()) Text(importMessage, color = Accent, fontSize = 12.sp)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val existing = (stocks + customStocks).map { it.code }.toMutableSet()
                            val parsed = importText.lines().mapNotNull { line ->
                                val parts = line.trim().split(",")
                                if (parts.size >= 2 && parts[0].trim().matches(Regex("\\d{6}")) &&
                                    parts[1].trim().isNotBlank() && existing.add(parts[0].trim())) {
                                    Stock(parts[0].trim(), parts[1].trim(), parts.getOrNull(2)?.trim().orEmpty().ifBlank { "未分类" }, "批量导入的自定义股票")
                                } else null
                            }
                            if (parsed.isNotEmpty()) {
                                customStocks = customStocks + parsed
                                prefs.edit().putStringSet("custom_stocks", customStocks.map { "${it.code}\\t${it.name}\\t${it.sector}" }.toSet()).apply()
                                importMessage = "成功导入 ${parsed.size} 只；重复或格式不正确的行已跳过。"
                                importText = ""
                            } else importMessage = "没有可导入的记录，请检查格式及六位代码。"
                        }) { Text("导入") }
                    },
                    dismissButton = { TextButton(onClick = { showImportStocks = false; importMessage = "" }) { Text("关闭") } }
                )
            }
            if (showAddStock) {
                AlertDialog(
                    onDismissRequest = { showAddStock = false },
                    title = { Text("添加自定义股票") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(newCode, { newCode = it.filter(Char::isDigit).take(6) }, label = { Text("六位股票代码") }, singleLine = true)
                            OutlinedTextField(newName, { newName = it.take(20) }, label = { Text("股票名称") }, singleLine = true)
                            OutlinedTextField(newSector, { newSector = it.take(20) }, label = { Text("所属行业（可选）") }, singleLine = true)
                            Text("仅添加到本机研究列表，不代表已验证证券代码或实时行情。", color = Muted, fontSize = 11.sp)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (newCode.length == 6 && newName.isNotBlank() && allStocks.none { it.code == newCode }) {
                                val item = Stock(newCode, newName.trim(), newSector.trim().ifBlank { "未分类" }, "用户添加的自定义股票")
                                customStocks = customStocks + item
                                prefs.edit().putStringSet("custom_stocks", customStocks.map { "${it.code}\\t${it.name}\\t${it.sector}" }.toSet()).apply()
                                current = item
                                newCode = ""; newName = ""; newSector = ""
                                showAddStock = false
                            }
                        }) { Text("保存") }
                    },
                    dismissButton = { TextButton(onClick = { showAddStock = false }) { Text("取消") } }
                )
            }
        }
    }
}

@Composable
private fun DataSourceRow(name: String, coverage: String, status: String, url: String, onOpen: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, color = Color.White, fontWeight = FontWeight.Bold)
            Text(coverage, color = Accent, fontSize = 12.sp)
            Text(status, color = Muted, fontSize = 11.sp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(url, color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onOpen) { Text("打开官网", color = Accent) }
            }
        }
    }
}

@Composable
private fun Overview(watchCount: Int, hasNotes: Boolean, hasAlerts: Boolean, navigate: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoCard("自选股票", "$watchCount 只", Modifier.weight(1f))
            InfoCard("研究笔记", if (hasNotes) "已记录" else "待建立", Modifier.weight(1f))
        }
        InfoCard("行情状态", "联网报价入口已启用")
        InfoCard("数据原则", "不展示虚构价格、估值或资金流")
        Text("快速入口", color = Color.White, fontWeight = FontWeight.Bold)
        listOf("股票库", "选股", "研究", "自选", "风控", "笔记", "数据源").forEach { p ->
            Text("›  $p", color = Accent, modifier = Modifier.fillMaxWidth().clickable { navigate(p) }.padding(10.dp))
        }
        Text("预警规则：${if (hasAlerts) "已保存本地规则" else "尚未设置"}", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun StockCard(stock: Stock, inWatch: Boolean, onOpen: () -> Unit, onWatch: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { onOpen() }) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stock.name, color = Color.White, fontWeight = FontWeight.Bold)
                Text("${stock.code} · ${stock.sector}", color = Muted, fontSize = 12.sp)
            }
            TextButton(onClick = onWatch) { Text(if (inWatch) "移出自选" else "加入自选", color = Accent) }
        }
    }
}

@Composable
private fun ResearchDetail(stock: Stock, inWatch: Boolean, prefs: android.content.SharedPreferences, onWatch: () -> Unit) {
    val scoreKeys = listOf("fundamental", "growth", "valuation", "trend", "sentiment")
    var scores by remember(stock.code) {
        mutableStateOf(scoreKeys.map { key -> prefs.getFloat("score_${stock.code}_$key", 50f) })
    }
    val weights = listOf(0.25f, 0.20f, 0.20f, 0.20f, 0.15f)
    val labels = listOf("基本面质量 25%", "成长性 20%", "估值吸引力 20%", "技术趋势 20%", "资金与市场情绪 15%")
    val total = scores.indices.sumOf { (scores[it] * weights[it]).toDouble() }
    Column(Modifier.fillMaxSize()) {
        Text("${stock.name}（${stock.code}）", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(stock.sector, color = Accent)
        Text(stock.note, color = Muted, fontSize = 12.sp)
        TextButton(onClick = onWatch) { Text(if (inWatch) "已加入自选" else "加入自选", color = Accent) }
        Text("手动研究评分：${"%.1f".format(total)} / 100", color = Color.White, fontWeight = FontWeight.Bold)
        LazyColumn {
            items(labels.indices.toList()) { i ->
                Text("${labels[i]}：${scores[i].toInt()}", color = Color.White, fontSize = 12.sp)
                Slider(value = scores[i], onValueChange = { v -> scores = scores.toMutableList().also { it[i] = v }; prefs.edit().putFloat("score_${stock.code}_${scoreKeys[i]}", v).apply() }, valueRange = 0f..100f)
            }
        }
        Text("分数由你手动输入，不是自动 AI 评级。", color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun InfoCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(5.dp))
            Text(value, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
    }
}
