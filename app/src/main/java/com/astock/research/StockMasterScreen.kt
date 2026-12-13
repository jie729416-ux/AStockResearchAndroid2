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

private data class MasterRow(val code: String, val name: String, val industry: String, val market: String, val exchange: String, val listDate: String, val tsCode: String)

@Composable
internal fun StockMasterScreen(prefs: SharedPreferences) {
    var refresh by remember { mutableIntStateOf(0) }
    val rows = remember(refresh) {
        val array = runCatching { JSONArray(prefs.getString("stock_master_metadata", "[]") ?: "[]") }.getOrDefault(JSONArray())
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val code = item.optString("code")
            if (!code.matches(Regex("\\d{6}"))) null else MasterRow(code, item.optString("name"), item.optString("industry", "未分类"), item.optString("market"), item.optString("exchange"), item.optString("list_date"), item.optString("ts_code"))
        }.distinctBy { it.code }.sortedBy { it.code }
    }
    val industries = rows.groupingBy { it.industry.ifBlank { "未分类" } }.eachCount().toList().sortedByDescending { it.second }
    val exchanges = rows.groupingBy { it.exchange.ifBlank { "未知" } }.eachCount()
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Text("证券主数据中心", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("基于 Tushare stock_basic 本机快照；后台任务每周自动检查更新（需 Token、接口权限及网络）。", color = Color(0xFF9EADBF), fontSize = 11.sp)
            Button(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("刷新本地统计") }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("已登记证券：${rows.size} 只", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("交易所分布：" + exchanges.entries.joinToString(" · ") { "${it.key} ${it.value}" }, color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("行业分类：${industries.size} 类", color = Color(0xFF55C2A5), fontSize = 12.sp)
                }
            }
        }
        item { Text("行业覆盖", color = Color.White, fontWeight = FontWeight.Bold) }
        items(industries) { (industry, count) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(industry, color = Color.White, fontSize = 12.sp)
                Text("$count 只", color = Color(0xFF9EADBF), fontSize = 12.sp)
            }
            HorizontalDivider(color = Color(0xFF34445A))
        }
        item { Text("证券明细", color = Color.White, fontWeight = FontWeight.Bold) }
        items(rows) { row ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${row.name}（${row.code}）", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("${row.industry} · ${row.market.ifBlank { "市场未知" }} · ${row.exchange.ifBlank { "交易所未知" }}", color = Color(0xFFB7C4D5), fontSize = 11.sp)
                    Text("上市日期：${row.listDate.ifBlank { "未提供" }} · Tushare代码：${row.tsCode.ifBlank { "未提供" }}", color = Color(0xFF9EADBF), fontSize = 10.sp)
                }
            }
        }
        if (rows.isEmpty()) item {
            Text("尚无证券主数据。请配置自己的 Tushare Token，并确认 stock_basic 接口权限；后台任务会自动尝试获取股票库。", color = Color(0xFFFFB36B), fontSize = 12.sp)
        }
        item {
            Text("数据边界：本页展示最近一次同步的上市证券快照；行业字段沿用数据源分类，不等同于完整概念题材映射，也不代表实时上市状态。同步权限、数据许可和更新日期需以 Tushare 官方账户及协议为准。", color = Color(0xFFFFB36B), fontSize = 10.sp)
        }
    }
}
