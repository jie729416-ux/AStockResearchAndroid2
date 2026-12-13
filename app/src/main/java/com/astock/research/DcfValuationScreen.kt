package com.astock.research

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private data class DcfInputs(
    val fcff: Double, val growth: Double, val wacc: Double,
    val terminalGrowth: Double, val netCash: Double, val shares: Double
)

private fun dcfValue(i: DcfInputs, waccOverride: Double = i.wacc, terminalOverride: Double = i.terminalGrowth): Double? {
    if (i.shares <= 0 || waccOverride <= terminalOverride || waccOverride <= 0) return null
    var pv = 0.0
    var cashFlow = i.fcff
    for (year in 1..5) {
        cashFlow *= 1 + i.growth / 100.0
        pv += cashFlow / Math.pow(1 + waccOverride / 100.0, year.toDouble())
    }
    val terminalValue = cashFlow * (1 + terminalOverride / 100.0) / ((waccOverride - terminalOverride) / 100.0)
    val pvTerminal = terminalValue / Math.pow(1 + waccOverride / 100.0, 5.0)
    return (pv + pvTerminal + i.netCash) / i.shares
}

@Composable
internal fun DcfValuationScreen(prefs: SharedPreferences) {
    var fcff by remember { mutableStateOf(prefs.getString("dcf_fcff", "10000") ?: "10000") }
    var growth by remember { mutableStateOf(prefs.getString("dcf_growth", "8") ?: "8") }
    var wacc by remember { mutableStateOf(prefs.getString("dcf_wacc", "10") ?: "10") }
    var terminal by remember { mutableStateOf(prefs.getString("dcf_terminal", "3") ?: "3") }
    var netCash by remember { mutableStateOf(prefs.getString("dcf_netcash", "0") ?: "0") }
    var shares by remember { mutableStateOf(prefs.getString("dcf_shares", "10000") ?: "10000") }

    fun save(key: String, value: String) { prefs.edit().putString("dcf_$key", value).apply() }
    fun clean(value: String) = value.filter { it.isDigit() || it == '.' || it == '-' }

    val inputs = DcfInputs(
        fcff.toDoubleOrNull() ?: 0.0,
        growth.toDoubleOrNull() ?: 0.0,
        wacc.toDoubleOrNull() ?: 0.0,
        terminal.toDoubleOrNull() ?: 0.0,
        netCash.toDoubleOrNull() ?: 0.0,
        shares.toDoubleOrNull() ?: 0.0
    )
    val valid = fcff.toDoubleOrNull() != null && growth.toDoubleOrNull() != null &&
        wacc.toDoubleOrNull() != null && terminal.toDoubleOrNull() != null &&
        netCash.toDoubleOrNull() != null && shares.toDoubleOrNull() != null &&
        inputs.shares > 0 && inputs.wacc > inputs.terminalGrowth && inputs.wacc > 0
    val value = if (valid) dcfValue(inputs) else null

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("DCF 现金流估值", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text("五年显性预测 + 永续增长终值 · 所有输入均由用户自行提供", color = Color(0xFF9EADBF), fontSize = 11.sp)
                DcfField("基准年度 FCFF（万元）", fcff) { fcff = clean(it); save("fcff", fcff) }
                DcfField("未来五年 FCFF 年增长率（%）", growth) { growth = clean(it); save("growth", growth) }
                DcfField("折现率 WACC（%）", wacc) { wacc = clean(it); save("wacc", wacc) }
                DcfField("永续增长率（%）", terminal) { terminal = clean(it); save("terminal", terminal) }
                DcfField("净现金 /（净负债填负数）（万元）", netCash) { netCash = clean(it); save("netcash", netCash) }
                DcfField("摊薄后股数（万股）", shares) { shares = clean(it); save("shares", shares) }
                if (!valid) {
                    Text("请检查输入：股数必须大于 0，折现率必须大于 0 且高于永续增长率。", color = Color(0xFFFFB36B), fontSize = 11.sp)
                } else {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B293B))) {
                        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("模型估算每股股权价值", color = Color(0xFF9EADBF), fontSize = 11.sp)
                            Text("¥${fmtDcf(value ?: 0.0)}", color = Color(0xFF55C2A5), fontSize = 25.sp, fontWeight = FontWeight.Bold)
                            Text("企业价值 = 显性期现金流现值 + 终值现值；股权价值 = 企业价值 + 净现金。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                        }
                    }
                    Text("敏感性分析（每股估值，元）", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("横向：永续增长率 -0.5 / 基准 / +0.5 个百分点；纵向：WACC -1 / 基准 / +1 个百分点。", color = Color(0xFF9EADBF), fontSize = 10.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("WACC ↓", color = Color(0xFF9EADBF), modifier = Modifier.weight(1f), fontSize = 9.sp)
                        listOf(-0.5, 0.0, 0.5).forEach { delta ->
                            Text(fmtDcf(inputs.terminalGrowth + delta), color = Color(0xFF9EADBF), modifier = Modifier.weight(1f), fontSize = 10.sp)
                        }
                    }
                    listOf(-1.0, 0.0, 1.0).forEach { wd ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(fmtDcf(inputs.wacc + wd), color = Color(0xFF9EADBF), modifier = Modifier.weight(1f), fontSize = 10.sp)
                            listOf(-0.5, 0.0, 0.5).forEach { gd ->
                                val cell = dcfValue(inputs, inputs.wacc + wd, inputs.terminalGrowth + gd)
                                Text(cell?.let { fmtDcf(it) } ?: "—", color = Color.White,
                                    modifier = Modifier.weight(1f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Divider(color = Color(0xFF35465A))
                Text("模型边界", color = Color.White, fontWeight = FontWeight.Bold)
                Text("这是简化的 FCFF DCF 教学/研究计算器，不会自动获取公司财务数据。增长率、WACC、永续增长率、净现金和摊薄股数均需自行核实。模型未自动处理周期波动、分部估值、少数股东权益、租赁负债、股权激励稀释、资本开支周期及情景概率。结果不是目标价或买卖建议。", color = Color(0xFFFFB36B), fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun DcfField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, modifier = Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
}

private fun fmtDcf(v: Double): String = String.format(Locale.CHINA, "%.2f", v)
