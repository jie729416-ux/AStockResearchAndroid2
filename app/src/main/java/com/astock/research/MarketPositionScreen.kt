package com.astock.research

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray

private data class MBar(val code:String,val date:String,val close:Double,val volume:Double)
private data class MState(val date:String,val stocks:Int,val advancing:Int,val declining:Int,val aboveMa20:Int,val volumeRatio:Double,val score:Int,val label:String,val suggested:Int,val reasons:List<String>)
private fun calculateMarketState(prefs:SharedPreferences, historicalBarsJson:String):MState?=runCatching{
 val a=JSONArray(historicalBarsJson)
 val grouped=(0 until a.length()).mapNotNull{i->val o=a.getJSONObject(i);val b=MBar(o.optString("code"),o.optString("date"),o.optDouble("close"),o.optDouble("volume"));if(b.code.matches(Regex("\\d{6}"))&&b.close>0&&b.volume>=0)b else null}
  .groupBy{it.code}.mapValues{it.value.distinctBy{b->b.date}.sortedBy{b->b.date}}
 val eligible=grouped.values.filter{it.size>=21}
 if(eligible.isEmpty())return@runCatching null
 val date=eligible.map{it.last().date}.groupingBy{it}.eachCount().maxByOrNull{it.value}?.key?:return@runCatching null
 val latest=eligible.filter{it.last().date==date}
 if(latest.isEmpty())return@runCatching null
 var adv=0;var dec=0;var above=0;var volSum=0.0;var volCount=0
 latest.forEach{s->
  val last=s.last();val prev=s.getOrNull(s.lastIndex-1)
  if(prev!=null){if(last.close>prev.close)adv++ else if(last.close<prev.close)dec++}
  if(last.close>s.takeLast(20).map{it.close}.average())above++
  val avg=s.dropLast(1).takeLast(20).map{it.volume}.average()
  if(avg>0){volSum+=last.volume/avg;volCount++}
 }
 val n=latest.size;val advPct=adv.toDouble()/n;val abovePct=above.toDouble()/n
 val vr=if(volCount>0)volSum/volCount else 1.0
 val score=(advPct*45+abovePct*45+((vr.coerceIn(0.5,1.8)-0.5)/1.3)*10).toInt().coerceIn(0,100)
 val reasons=listOf("上涨家数 ${(advPct*100).toInt()}%，下跌家数 ${(dec.toDouble()/n*100).toInt()}%","站上20日均线 ${(abovePct*100).toInt()}%","样本成交量/前20日均量 ${"%.2f".format(vr)} 倍")+(if(n<50)listOf("有效股票样本仅 $n 只，市场代表性不足")else emptyList())
 val label=when{score>=78->"积极";score>=62->"偏强";score>=45->"中性";score>=30->"偏弱";else->"防守"}
 val pos=when{score>=78->80;score>=62->60;score>=45->40;score>=30->20;else->0}
 MState(date,n,adv,dec,above,vr,score,label,pos,reasons)
}.getOrNull()

@Composable
internal fun MarketPositionScreen(prefs:SharedPreferences){
 val context=LocalContext.current
 var refresh by remember{mutableIntStateOf(0)}
 val historyJson=remember(refresh){HistoricalBarStore.from(context).readAllJson(prefs)}
 val state=remember(refresh,historyJson){calculateMarketState(prefs,historyJson)}
 LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)){
  item{
   Text("市场仓位决策",color=Color.White,fontWeight=FontWeight.Bold,fontSize=20.sp)
   Text("综合量能 · 市场广度 · 趋势情绪",color=Color(0xFF9EADBF),fontSize=11.sp)
   Button(onClick={refresh++},modifier=Modifier.fillMaxWidth()){Text("重新分析本地数据")}
  }
  item{
   if(state==null)Text("目前没有足够的有效历史日线数据。请先同步或导入覆盖同一交易日的多只股票日线。",color=Color(0xFFFFB36B),fontSize=13.sp)
   else{
    val c=when{state.score>=62->Color(0xFF55C2A5);state.score>=45->Color(0xFFFFC46B);else->Color(0xFFFF8B80)}
    Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
     Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
      Text("建议仓位区间",color=Color(0xFF9EADBF),fontSize=12.sp)
      Text(if(state.suggested==0)"空仓观察" else "${state.suggested}% 参考上限",color=c,fontSize=30.sp,fontWeight=FontWeight.Bold)
      Text("市场状态：${state.label} · 综合分 ${state.score}/100",color=Color.White,fontWeight=FontWeight.SemiBold)
      Text("样本日期：${state.date} · ${state.stocks} 只股票",color=Color(0xFF9EADBF),fontSize=10.sp)
     }
    }
    Text("量能与情绪观察",color=Color.White,fontWeight=FontWeight.Bold)
    MMetric("上涨股票",state.advancing.toDouble(),"只")
    MMetric("下跌股票",state.declining.toDouble(),"只")
    MMetric("站上MA20",state.aboveMa20.toDouble(),"只")
    MMetric("成交量比值",state.volumeRatio,"倍")
    Text("判断依据",color=Color.White,fontWeight=FontWeight.Bold)
    state.reasons.forEach{Text("• $it",color=Color(0xFFB7C4D5),fontSize=11.sp)}
    if(state.stocks<50)Text("数据样本偏少：仓位建议降级为观察信号。",color=Color(0xFFFFB36B),fontSize=11.sp)
   }
  }
  item{
   Divider(color=Color(0xFF34445A))
   Text("仓位档位解释",color=Color.White,fontWeight=FontWeight.Bold)
   Text("0% 空仓：趋势广度明显偏弱；20% 轻仓：防守观察；40% 中低仓：市场中性；60% 中高仓：量价与广度偏强；80% 积极仓：多项条件较强。系统默认不自动给出100%满仓。",color=Color(0xFFB7C4D5),fontSize=11.sp)
   Text("清仓风险警报需另行结合指数大幅下跌、跌停家数、波动率及持仓个股风险。当前本地数据未接入全市场实时涨跌停、成交额、融资及资金流，因此不能把本页结果当成实时市场判断。数据日期滞后或样本不全时，不应据此调整仓位。",color=Color(0xFFFFB36B),fontSize=11.sp)
   Text("本工具提供研究参考，不会自动交易；仓位建议不是收益保证。",color=Color(0xFF9EADBF),fontSize=10.sp)
  }
 }
}
@Composable private fun MMetric(label:String,value:Double,suffix:String){
 Row(Modifier.fillMaxWidth().padding(vertical=2.dp),horizontalArrangement=Arrangement.SpaceBetween){
  Text(label,color=Color(0xFF9EADBF),fontSize=11.sp)
  Text(String.format(java.util.Locale.CHINA,"%.2f%s",value,suffix),color=Color.White,fontWeight=FontWeight.Bold,fontSize=12.sp)
 }
}
