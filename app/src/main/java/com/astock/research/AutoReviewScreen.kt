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
import org.json.JSONArray
import kotlin.math.max
private data class RBar(val code:String,val date:String,val close:Double,val volume:Double)
private data class SectorDay(val sector:String,val date:String,val count:Int,val adv:Int,val above:Int,val avgReturn:Double,val volumeRatio:Double,val score:Double,val leaders:List<Pair<String,Double>>)
private fun reviewData(prefs:SharedPreferences, historicalBarsJson:String):List<SectorDay>{
 val sectors=mutableMapOf<String,String>()
 listOf("600519" to "白酒","000858" to "白酒","300750" to "动力电池","002594" to "新能源汽车","601318" to "保险","600036" to "银行","000333" to "家电","601899" to "有色金属","600900" to "公用事业","688981" to "半导体").forEach{sectors[it.first]=it.second}
 prefs.getStringSet("custom_stocks",emptySet())?.forEach{row->val p=row.split("\t");if(p.size>=3)sectors[p[0]]=p[2]}
 val master=runCatching{JSONArray(prefs.getString("stock_master_metadata","[]")?:"[]")}.getOrDefault(JSONArray())
 for(i in 0 until master.length()){val o=master.optJSONObject(i)?:continue;val code=o.optString("code");val industry=o.optString("industry").trim();if(code.matches(Regex("\\d{6}"))&&industry.isNotBlank())sectors[code]=industry}
 val a=JSONArray(historicalBarsJson)
 val bars=(0 until a.length()).mapNotNull{i->val o=a.getJSONObject(i);val b=RBar(o.optString("code"),o.optString("date"),o.optDouble("close"),o.optDouble("volume"));if(b.code.matches(Regex("\\d{6}"))&&b.date.isNotBlank()&&b.close>0&&b.volume>=0)b else null}.groupBy{it.code}.mapValues{it.value.distinctBy{b->b.date}.sortedBy{b->b.date}}
 val eligible=bars.mapNotNull{(code,series)->val sector=sectors[code]?:return@mapNotNull null;if(series.size<21)null else Triple(sector,code,series)}
 val dates=eligible.flatMap{it.third.takeLast(3).map{b->b.date}}.distinct().sorted()
 val rows=mutableListOf<SectorDay>()
 dates.forEach{date->eligible.groupBy{it.first}.forEach{(sector,stocks)->
  val daily=stocks.mapNotNull{(_,code,s)->val idx=s.indexOfFirst{it.date==date};if(idx<1)null else{val last=s[idx];val prev=s[idx-1];val ret=(last.close/prev.close-1)*100;val ma=s.subList(max(0,idx-19),idx+1).map{it.close}.average();val volAvg=s.subList(max(0,idx-20),idx).map{it.volume}.average();Triple(code,ret,if(volAvg>0)last.volume/volAvg else 1.0) to (last.close>ma)}}
  if(daily.isNotEmpty()){
   val adv=daily.count{it.first.second>0};val above=daily.count{it.second};val avgRet=daily.map{it.first.second}.average();val vr=daily.map{it.first.third}.average()
   val score=(avgRet.coerceIn(-5.0,5.0)+5)*4+(adv.toDouble()/daily.size)*30+(above.toDouble()/daily.size)*25+(vr.coerceIn(0.5,2.0)-0.5)/1.5*25
   val leaders=daily.sortedByDescending{it.first.second}.take(3).map{it.first.first to it.first.second}
   rows+=SectorDay(sector,date,daily.size,adv,above,avgRet,vr,score,leaders)
  }
 }}
 return rows
}
@Composable internal fun AutoReviewScreen(prefs:SharedPreferences){
  val context=androidx.compose.ui.platform.LocalContext.current
 var refresh by remember{mutableIntStateOf(0)}
 val historicalBarsJson=remember(refresh){HistoricalBarStore.from(context).readAllJson(prefs)}
  val rows=remember(refresh,historicalBarsJson){reviewData(prefs,historicalBarsJson)}
 val autoReport=remember(refresh){prefs.getString("auto_daily_review_latest","")?: ""}
 val autoReportStatus=remember(refresh){prefs.getString("auto_daily_review_status","尚未生成")?: "尚未生成"}
 val autoReportTime=remember(refresh){prefs.getLong("auto_daily_review_generated_at",0L)}
 val latestDate=rows.maxOfOrNull{it.date}
 val latest=rows.filter{it.date==latestDate}.sortedByDescending{it.score}
 val prevDate=rows.filter{it.date<(latestDate?:"")}.maxOfOrNull{it.date}
 val previous=rows.filter{it.date==prevDate}.associateBy{it.sector}
 LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(9.dp)){
  item{Text("自动复盘 · 主线发现",color=Color.White,fontWeight=FontWeight.Bold,fontSize=20.sp);Text("按本地日线和股票行业分类，自动汇总板块广度、收益与量能",color=Color(0xFF9EADBF),fontSize=11.sp);Button(onClick={AutoDailyReviewScheduler.requestNow(context);refresh++},modifier=Modifier.fillMaxWidth()){Text("立即生成后台复盘")}}
  item{
   if(latest.isEmpty())Text("暂无可用复盘数据。请先导入多只股票至少21个交易日的有效日线，并维护股票行业分类。",color=Color(0xFFFFB36B),fontSize=12.sp)
   else{
    Text("复盘日期：$latestDate · 有效板块：${latest.size}",color=Color(0xFF9EADBF),fontSize=11.sp)
    Text("今日主线候选",color=Color.White,fontWeight=FontWeight.Bold)
    latest.take(3).forEachIndexed{idx,s->
     val old=previous[s.sector];val trend=when{old==null->"新进入样本";s.score>old.score+5->"强度上升";s.score<old.score-5->"强度回落";else->"强度持平"}
     Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){Column(Modifier.fillMaxWidth().padding(11.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
      Text("${idx+1}. ${s.sector} · ${"%.1f".format(s.score)}分",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)
      Text("样本 ${s.count}只 · 上涨 ${s.adv}只 · 平均涨跌 ${"%+.2f".format(s.avgReturn)}% · 量能 ${"%.2f".format(s.volumeRatio)}倍",color=Color.White,fontSize=11.sp)
      Text("趋势：$trend · 站上MA20 ${s.above}只",color=Color(0xFF9EADBF),fontSize=10.sp)
      Text("板块强势股："+s.leaders.joinToString("、"){"${it.first} (${"%+.2f".format(it.second)}%)"},color=Color(0xFFB7C4D5),fontSize=10.sp)
     }}
    }
   }
  }
  item{
   Text("后台每日复盘 · $autoReportStatus",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)
   if(autoReport.isBlank()) Text("首次生成将在后台任务执行后显示；需要本机已有有效历史日线。",color=Color(0xFFFFB36B),fontSize=11.sp)
   else {
    Text("生成时间："+java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.CHINA).format(java.util.Date(autoReportTime)),color=Color(0xFF9EADBF),fontSize=10.sp)
    Text(autoReport, color=Color(0xFFB7C4D5), fontSize=11.sp)
   }
  }
  item{Text("板块强度排名",color=Color.White,fontWeight=FontWeight.Bold)
   latest.forEachIndexed{idx,s->val old=previous[s.sector];val state=when{old==null->"新样本";s.score>old.score+5->"增强";s.score<old.score-5->"转弱";else->"平稳"}
    Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.SpaceBetween){
     Column(Modifier.weight(1f)){Text("${idx+1}. ${s.sector}",color=Color.White,fontSize=12.sp);Text("$state · ${s.count}只样本",color=Color(0xFF9EADBF),fontSize=10.sp)}
     Column{Text("${"%.1f".format(s.score)}分",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold,fontSize=12.sp);Text("${"%+.2f".format(s.avgReturn)}%",color=Color.White,fontSize=10.sp)}
    };Divider(color=Color(0xFF34445A))
   }
  }
  item{Text("明日观察与风险",color=Color.White,fontWeight=FontWeight.Bold);Text("优先跟踪排名靠前且强度连续上升的板块；若板块上涨比例下降、平均涨幅转负或量能放大但价格走弱，需警惕分歧和退潮。强势股名单仅代表样本内相对表现，不等同于买入信号。",color=Color(0xFFB7C4D5),fontSize=11.sp);Text("数据边界：当前只使用本地已导入股票日线和内置/自定义行业标签，不含全A股完整行业题材库、涨停连板、炸板率、龙虎榜、主力资金、新闻公告语义识别。样本少、行业分类缺失或交易日期不一致时，主线结论可能失真。",color=Color(0xFFFFB36B),fontSize=10.sp)}
 }
}