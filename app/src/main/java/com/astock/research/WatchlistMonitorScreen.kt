package com.astock.research

import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

private data class WatchMonitorBar(val date:String,val close:Double,val volume:Double)
private data class WatchMonitorStock(
    val code:String,val name:String,val industry:String,val date:String,
    val change:Double,val fiveDay:Double?,val volumeRatio:Double,
    val aboveMa20:Boolean?,val alerts:List<String>
)

@Composable
internal fun WatchlistMonitorScreen(prefs:SharedPreferences) {
    val context= LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var historyRevision by remember { mutableIntStateOf(0) }
    var exportMessage by remember { mutableStateOf("") }
    val historyLauncher= rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null) runCatching {
            val history=JSONArray(prefs.getString("watch_alert_history","[]")?: "[]")
            val csv=buildString {
                append("记录时间,行情日期,股票代码,股票名称,行业,日涨跌幅(%),5日涨跌幅(%),量比,MA20状态,触发规则\n")
                for(i in 0 until history.length()) {
                    val o=history.optJSONObject(i)?:continue
                    val values=listOf(o.optString("recordedAt"),o.optString("tradeDate"),o.optString("code"),
                        o.optString("name"),o.optString("industry"),o.optString("change"),
                        o.optString("fiveDay"),o.optString("volumeRatio"),o.optString("ma20"),o.optString("alerts"))
                    append(values.joinToString(","){v->"\""+v.replace("\"","") .replace("\n"," ")+"\""}).append("\n")
                }
            }
            context.contentResolver.openOutputStream(uri)?.use{it.write(csv.toByteArray(Charsets.UTF_8))}
                ?:error("无法写入所选文件")
            exportMessage="异动历史 CSV 已导出。"
        }.onFailure{exportMessage="导出失败：${it.message?: "未知错误"}"}
    }
    val watch=remember(refresh){prefs.getStringSet("watch",emptySet())?.toSet().orEmpty()}
    val master=remember(refresh){
        val a=runCatching{JSONArray(prefs.getString("stock_master_metadata","[]")?: "[]")}.getOrDefault(JSONArray())
        (0 until a.length()).mapNotNull{i->a.optJSONObject(i)?.let{o->o.optString("code") to (o.optString("name").ifBlank{o.optString("code")} to o.optString("industry"))}}.toMap()
    }
    val custom=remember(refresh){
        prefs.getStringSet("custom_stocks",emptySet())?.mapNotNull{row->
            val p=row.split("\\t");if(p.size>=3)p[0] to (p[1] to p[2]) else null
        }?.toMap().orEmpty()
    }
    val rows=remember(refresh,watch,master,custom){
        val a=runCatching{JSONArray(HistoricalBarStore.from(context).readAllJson(prefs))}.getOrDefault(JSONArray())
        val grouped=(0 until a.length()).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            val code=o.optString("code");val date=o.optString("date")
            val close=o.optDouble("close",0.0);val volume=o.optDouble("volume",0.0)
            if(code in watch && code.matches(Regex("\\d{6}")) && date.isNotBlank() && close>0) code to WatchMonitorBar(date,close,volume) else null
        }.groupBy({it.first},{it.second}).mapValues{(_,bars)->bars.distinctBy{it.date}.sortedBy{it.date}}
        watch.mapNotNull{code->
            val bars=grouped[code]?:return@mapNotNull null
            if(bars.size<2)return@mapNotNull null
            val last=bars.last();val prev=bars[bars.lastIndex-1]
            val change=(last.close/prev.close-1)*100
            val five=if(bars.size>=6)(last.close/bars[bars.lastIndex-5].close-1)*100 else null
            val priorVolumes=bars.dropLast(1).takeLast(20).map{it.volume}.filter{it>0}
            val avgVolume=priorVolumes.average().takeIf{priorVolumes.isNotEmpty()&&it>0}?:0.0
            val volumeRatio=if(avgVolume>0)last.volume/avgVolume else 0.0
            val ma=if(bars.size>=20)bars.takeLast(20).map{it.close}.average() else null
            val above=ma?.let{last.close>it}
            val priorMa=if(bars.size>=21)bars.dropLast(1).takeLast(20).map{it.close}.average() else null
            val alerts=buildList{
                if(change>=3.0)add("日涨幅达到 +3%")
                if(change<=-3.0)add("日跌幅达到 -3%")
                if(volumeRatio>=1.8)add("成交量达到前20日均量的1.8倍")
                if(above==true && priorMa!=null && prev.close<=priorMa)add("收盘上穿MA20")
                if(above==false && priorMa!=null && prev.close>=priorMa)add("收盘下穿MA20")
            }
            val identity=master[code]?:custom[code]
            WatchMonitorStock(code,identity?.first?:code,identity?.second?: "未分类",last.date,change,five,volumeRatio,above,alerts)
        }.sortedWith(compareByDescending<WatchMonitorStock>{it.alerts.size}.thenByDescending{it.change})
    }
    LaunchedEffect(refresh) {
        if(refresh>0 && rows.isNotEmpty()) runCatching {
            val history=JSONArray(prefs.getString("watch_alert_history","[]")?: "[]")
            val stamp=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.CHINA).format(java.util.Date())
            val latestByKey=linkedMapOf<String,JSONObject>()
            for(i in 0 until history.length()) {
                val item=history.optJSONObject(i)?:continue
                val key=item.optString("tradeDate")+"_"+item.optString("code")
                latestByKey[key]=item
            }
            rows.forEach{stock->
                val key=stock.date+"_"+stock.code
                latestByKey[key]=JSONObject()
                    .put("recordedAt",stamp).put("tradeDate",stock.date).put("code",stock.code)
                    .put("name",stock.name).put("industry",stock.industry)
                    .put("change",String.format(java.util.Locale.US,"%.2f",stock.change))
                    .put("fiveDay",stock.fiveDay?.let{String.format(java.util.Locale.US,"%.2f",it)}?: "")
                    .put("volumeRatio",if(stock.volumeRatio>0)String.format(java.util.Locale.US,"%.2f",stock.volumeRatio) else "")
                    .put("ma20",when(stock.aboveMa20){true->"站上";false->"未站上";null->"样本不足"})
                    .put("alerts",stock.alerts.joinToString("；").ifBlank{"暂无触发规则"})
            }
            val saved=JSONArray()
            latestByKey.values.toList().takeLast(1000).forEach{saved.put(it)}
            check(prefs.edit().putString("watch_alert_history",saved.toString()).commit())
            historyRevision++
        }.onFailure{exportMessage="异动历史保存失败：${it.message?: "未知错误"}"}
    }
    val filtered=rows.filter{query.isBlank()||it.code.contains(query.trim())||it.name.contains(query.trim(),true)||it.industry.contains(query.trim(),true)}
    val alertCount=rows.sumOf{it.alerts.size}
    val locale=java.util.Locale.CHINA
    val history=remember(historyRevision,showHistory){runCatching{JSONArray(prefs.getString("watch_alert_history","[]")?: "[]")}.getOrDefault(JSONArray())}
    val historyRows=(0 until history.length()).mapNotNull{i->history.optJSONObject(i)}.reversed()
        .filter{o->query.isBlank()||o.optString("code").contains(query.trim())||o.optString("name").contains(query.trim(),true)||o.optString("industry").contains(query.trim(),true)}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(9.dp)){
        item{
            Text("自选股监控 · 每日复盘",color=Color.White,fontWeight=FontWeight.Bold,fontSize=20.sp)
            Text("手动刷新本地日线，识别价格、量能和均线异动。",color=Color(0xFF9EADBF),fontSize=11.sp)
        }
        item{
            Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
                Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Text("自选 ${watch.size} 只 · 有效日线 ${rows.size} 只 · 异动提示 ${alertCount} 条",color=Color.White,fontWeight=FontWeight.Bold)
                    Text("数据日期：${rows.maxOfOrNull{it.date}?: "暂无"}",color=Color(0xFFB7C4D5),fontSize=11.sp)
                    Text("提示为规则筛查，不是实时监控或自动推送；缺少日线的自选股不会被视为无异动。",color=Color(0xFFFFB36B),fontSize=10.sp)
                }
            }
        }
        item{
            OutlinedTextField(query,{query=it},modifier=Modifier.fillMaxWidth(),label={Text("搜索代码、名称或行业")},singleLine=true)
            Button(onClick={refresh++},modifier=Modifier.fillMaxWidth()){Text("刷新本地数据并记录")}
            OutlinedButton(onClick={showHistory=!showHistory},modifier=Modifier.fillMaxWidth()){Text(if(showHistory)"返回当前监控" else "查看异动历史（${history.length()}条）")}
            if(showHistory) Button(onClick={ {historyLauncher.launch("A股自选异动历史.csv")} },modifier=Modifier.fillMaxWidth()){Text("导出异动历史 CSV")}
            if(exportMessage.isNotBlank()) Text(exportMessage,color=Color(0xFF55C2A5),fontSize=11.sp)
        }
        if(showHistory){
            item{Text("异动历史记录 · 最多保留1000条，按股票和交易日去重",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)}
            if(historyRows.isEmpty())item{Text("暂无历史记录。点击“刷新本地数据并记录”后保存本次快照。",color=Color(0xFFFFB36B),fontSize=12.sp)}
            items(historyRows){item->
                Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
                    Column(Modifier.fillMaxWidth().padding(11.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text("${item.optString("name")} (${item.optString("code")})",color=Color.White,fontWeight=FontWeight.Bold)
                        Text("交易日 ${item.optString("tradeDate")} · 记录于 ${item.optString("recordedAt")}",color=Color(0xFF9EADBF),fontSize=10.sp)
                        Text("日涨跌 ${item.optString("change")}% · 5日涨跌 ${item.optString("fiveDay").ifBlank{"—"}}% · 量比 ${item.optString("volumeRatio").ifBlank{"—"}} · MA20 ${item.optString("ma20")}",color=Color(0xFFB7C4D5),fontSize=11.sp)
                        Text("规则：${item.optString("alerts")}",color=Color(0xFFFFB36B),fontSize=10.sp)
                    }
                }
            }
        } else {
            if(watch.isEmpty())item{Text("自选列表为空。请先在股票研究页添加自选股。",color=Color(0xFFFFB36B),fontSize=12.sp)}
            else if(rows.isEmpty())item{Text("当前自选股没有可比较的历史日线。请先导入至少两条不同交易日的日线。",color=Color(0xFFFFB36B),fontSize=12.sp)}
            item{Text("异动优先 · ${filtered.count{it.alerts.isNotEmpty()}} 只",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)}
            items(filtered){stock->
                Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
                    Column(Modifier.fillMaxWidth().padding(11.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text("${stock.name} (${stock.code})  ${String.format(locale,"%+.2f",stock.change)}%",color=Color.White,fontWeight=FontWeight.Bold)
                        Text("日期 ${stock.date} · 行业 ${stock.industry}",color=Color(0xFF9EADBF),fontSize=10.sp)
                        Text("5日涨跌 ${stock.fiveDay?.let{String.format(locale,"%+.2f%%",it)}?:"样本不足"} · 量比 ${if(stock.volumeRatio>0)String.format(locale,"%.2f倍",stock.volumeRatio) else "暂无"} · MA20 ${when(stock.aboveMa20){true->"站上";false->"未站上";null->"样本不足"}}",color=Color(0xFFB7C4D5),fontSize=11.sp)
                        if(stock.alerts.isEmpty())Text("暂无触发规则",color=Color(0xFF9EADBF),fontSize=10.sp)
                        else stock.alerts.forEach{Text("• $it",color=Color(0xFFFFB36B),fontSize=10.sp)}
                    }
                }
            }
            item{
                Divider(color=Color(0xFF34445A))
                Text("规则说明",color=Color.White,fontWeight=FontWeight.Bold)
                Text("日涨跌幅绝对值达到3%、当日成交量达到此前最多20条有效日线均量的1.8倍、收盘价上穿或下穿MA20时提示。5日涨跌需要至少6条日线；MA20不足20条时不判断。阈值为默认观察规则，不代表买卖信号。",color=Color(0xFFB7C4D5),fontSize=11.sp)
                Text("本页仅读取本地 watch、stock_master_metadata、custom_stocks 和 historical_bars；不会后台联网、自动刷新、推送或下单。历史记录仅在手动刷新时写入本机。",color=Color(0xFFFFB36B),fontSize=10.sp)
            }
        }
    }
}
