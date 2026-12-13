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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private data class SBar(val code:String,val date:String,val open:Double,val high:Double,val low:Double,val close:Double,val volume:Double)
private data class STrade(val entry:String,val exit:String,val pnl:Double)
private data class SStats(val trades:Int,val wins:Int,val winRate:Double,val total:Double,val annual:Double,val drawdown:Double,val pf:Double,val avgWin:Double,val avgLoss:Double,val history:List<STrade>)
private data class SSignal(val buy:Boolean,val sell:Boolean,val score:Int,val reason:String)
private val sNames=listOf("均线多头排列","MACD金叉","KDJ低位金叉","放量突破","回踩MA20","多指标共振")

private fun sSma(v:List<Double>,i:Int,n:Int)=if(i+1<n) Double.NaN else v.subList(i-n+1,i+1).average()
private fun sEma(v:List<Double>,n:Int):List<Double>{
 if(v.isEmpty()) return emptyList()
 val a=2.0/(n+1); val out=MutableList(v.size){v[0]}
 for(i in 1 until v.size) out[i]=v[i]*a+out[i-1]*(1-a)
 return out
}
private fun sSignal(b:List<SBar>,i:Int,type:String):SSignal{
 if(i<26||i>=b.size) return SSignal(false,false,0,"历史数据不足")
 val c=b.map{it.close}; val v=b.map{it.volume}
 val m5=sSma(c,i,5); val m10=sSma(c,i,10); val m20=sSma(c,i,20); val p20=sSma(c,i-1,20)
 val e12=sEma(c,12); val e26=sEma(c,26); val dif=e12.indices.map{e12[it]-e26[it]}; val dea=sEma(dif,9)
 val macdBuy=dif[i]>dea[i]&&dif[i-1]<=dea[i-1]; val macdSell=dif[i]<dea[i]&&dif[i-1]>=dea[i-1]
 var k=50.0; var d=50.0; var pk=50.0; var pd=50.0
 for(j in 1..i){
  val hi=(max(0,j-8)..j).maxOf{b[it].high}; val lo=(max(0,j-8)..j).minOf{b[it].low}
  val r=if(hi<=lo)50.0 else (c[j]-lo)/(hi-lo)*100.0
  pk=k;pd=d;k=2*k/3+r/3;d=2*d/3+k/3
 }
 val kBuy=k>d&&pk<=pd&&k<35; val kSell=k<d&&pk>=pd&&k>70
 val prior=(i-20 until i).maxOf{b[it].high}; val avgVol=(i-19..i).map{v[it]}.average()
 val breakout=c[i]>prior&&v[i]>avgVol*1.5
 val trend=m5>m10&&m10>m20&&m20>p20&&c[i]>m20
 val pull=m20>p20&&b[i].low<=m20*1.015&&c[i]>m20&&c[i]>b[i].open
 val score=listOf(trend,macdBuy,kBuy,breakout,pull).count{it}*20
 return when(type){
  "均线多头排列"->SSignal(trend,c[i]<m10,if(trend)80 else 0,"MA5/10/20多头排列")
  "MACD金叉"->SSignal(macdBuy,macdSell,if(macdBuy)85 else 0,"DIF上穿DEA")
  "KDJ低位金叉"->SSignal(kBuy,kSell,if(kBuy)80 else 0,"KDJ低位交叉")
  "放量突破"->SSignal(breakout,c[i]<m20,if(breakout)90 else 0,"放量突破20日高点")
  "回踩MA20"->SSignal(pull,c[i]<m20,if(pull)80 else 0,"上升趋势回踩MA20收强")
  else->SSignal(score>=60,c[i]<m20,score,"多项技术条件共振 "+score+"分")
 }
}
private fun sBacktest(b:List<SBar>,type:String,initial:Double,commissionBps:Double,stampBps:Double,slippageBps:Double,maxHoldingDays:Int=20,startIndex:Int=26):SStats?{
 if(b.size<80||initial<=0)return null
 var cash=initial;var shares=0L;var entry=0.0;var entryDate="";var held=0
 val trades=mutableListOf<STrade>();var peak=initial;var dd=0.0
 val fee=commissionBps/10000;val tax=stampBps/10000;val slip=slippageBps/10000
 for(day in max(26,startIndex.coerceAtLeast(26)) until b.size){
  val sig=sSignal(b,day-1,type);val px=b[day].open
  if(shares==0L&&sig.buy){
   val buy=px*(1+slip);val lots=floor(cash/(buy*(1+fee)*100)).toLong().coerceAtLeast(0)
   if(lots>0){shares=lots*100;entry=buy;entryDate=b[day].date;held=0;cash-=shares*buy*(1+fee)}
  }else if(shares>0){
   held++
   if(sig.sell||held>=maxHoldingDays.coerceIn(1,120)||day==b.lastIndex){
    val sell=px*(1-slip);cash+=shares*sell*(1-fee-tax)
    trades+=STrade(entryDate,b[day].date,(sell*(1-fee-tax)/(entry*(1+fee))-1)*100);shares=0
   }
  }
  val equity=cash+shares*b[day].close;peak=max(peak,equity);if(peak>0)dd=max(dd,(peak-equity)/peak*100)
 }
 if(shares>0){val x=b.last();val sell=x.close*(1-slip);cash+=shares*sell*(1-fee-tax);trades+=STrade(entryDate,x.date,(sell*(1-fee-tax)/(entry*(1+fee))-1)*100)}
 if(trades.isEmpty())return SStats(0,0,0.0,(cash/initial-1)*100,0.0,dd,0.0,0.0,0.0,emptyList())
 val win=trades.filter{it.pnl>0};val loss=trades.filter{it.pnl<=0};val gw=win.sumOf{it.pnl};val gl=-loss.sumOf{it.pnl}
 val years=(b.size-1)/252.0;val total=(cash/initial-1)*100
 val ann=if(years>0&&cash>0)(Math.pow(cash/initial,1/years)-1)*100 else 0.0
 return SStats(trades.size,win.size,win.size*100.0/trades.size,total,ann,dd,if(gl>0)gw/gl else if(gw>0)99.0 else 0.0,win.map{it.pnl}.average().takeIf{it.isFinite()}?:0.0,loss.map{it.pnl}.average().takeIf{it.isFinite()}?:0.0,trades.takeLast(12).reversed())
}

@Composable
internal fun StrategyScreen(prefs:SharedPreferences){
  val context=LocalContext.current
 var strategy by remember{mutableStateOf(sNames.first())};var code by remember{mutableStateOf("")}
 var capital by remember{mutableStateOf("100000")};var commission by remember{mutableStateOf("3")};var stamp by remember{mutableStateOf("5")};var slip by remember{mutableStateOf("5")};var horizonDays by remember{mutableIntStateOf(20)};var run by remember{mutableStateOf(false)}
 val bars=remember{runCatching{
  val a=JSONArray(HistoricalBarStore.from(context).readAllJson(prefs))
  (0 until a.length()).mapNotNull{n->val o=a.getJSONObject(n);val x=SBar(o.optString("code"),o.optString("date"),o.optDouble("open"),o.optDouble("high"),o.optDouble("low"),o.optDouble("close"),o.optDouble("volume"));if(x.code.matches(Regex("\\d{6}"))&&x.open>0&&x.close>0&&x.high>=max(x.open,x.close)&&x.low<=min(x.open,x.close))x else null}.groupBy{it.code}.mapValues{it.value.distinctBy{x->x.date}.sortedBy{x->x.date}}
 }.getOrDefault(emptyMap())}
 val candidates=bars.mapNotNull{(c,series)->if(series.size<30)null else{val s=sSignal(series,series.lastIndex,strategy);if(s.buy)Triple(c,series.last(),s)else null}}.sortedByDescending{it.third.score}
 val selected=bars[code];val splitIndex=selected?.size?.let{(it*0.7).toInt().coerceIn(26,(it-1).coerceAtLeast(26))}?:26;val stats=if(run&&selected!=null)sBacktest(selected,strategy,capital.toDoubleOrNull()?:0.0,commission.toDoubleOrNull()?:0.0,stamp.toDoubleOrNull()?:0.0,slip.toDoubleOrNull()?:0.0,horizonDays)else null;val oosStats=if(run&&selected!=null&&selected.size>=80)sBacktest(selected,strategy,capital.toDoubleOrNull()?:0.0,commission.toDoubleOrNull()?:0.0,stamp.toDoubleOrNull()?:0.0,slip.toDoubleOrNull()?:0.0,horizonDays,splitIndex)else null
 LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(8.dp)){
  item{
   Text("策略选股 · 公式研究与回测",color=Color.White,fontWeight=FontWeight.Bold,fontSize=19.sp)
   Text("基于本地历史日线；收盘确认信号，下一交易日开盘执行。",color=Color(0xFF9EADBF),fontSize=11.sp)
   sNames.chunked(3).forEach{row->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){row.forEach{name->FilterChip(strategy==name,{strategy=name;run=false},label={Text(name,fontSize=9.sp)})}}}
   Text("当前策略："+strategy+" · 入选 "+candidates.size+" 只",color=Color(0xFF55C2A5),fontWeight=FontWeight.SemiBold)
  }
  items(candidates.take(50)){item->
   Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){Column(Modifier.fillMaxWidth().padding(9.dp)){
    Text(item.first+" · "+item.second.date,color=Color.White,fontWeight=FontWeight.Bold)
    Text(item.third.reason+" · 评分 "+item.third.score,color=Color(0xFF9EADBF),fontSize=11.sp)
    TextButton(onClick={code=item.first;run=false}){Text("选择此股回测")}
   }}
  }
  item{
   Divider(color=Color(0xFF34445A));Text("策略周期 · 短中长线",color=Color.White,fontWeight=FontWeight.Bold);Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){listOf(5 to "短线5日",20 to "中线20日",60 to "长线60日").forEach{(days,label)->FilterChip(selected=horizonDays==days,onClick={horizonDays=days;run=false},label={Text(label,fontSize=10.sp)})}};Text("持有上限 $horizonDays 个交易日；出现策略退出信号时提前退出。",color=Color(0xFF9EADBF),fontSize=10.sp);Text("单股历史回测",color=Color.White,fontWeight=FontWeight.Bold)
   OutlinedTextField(code,{code=it.filter(Char::isDigit).take(6);run=false},modifier=Modifier.fillMaxWidth(),label={Text("六位股票代码")},singleLine=true)
   Text("有效日线："+(selected?.size?:0)+" 条（至少80条）",color=Color(0xFF9EADBF),fontSize=10.sp)
   OutlinedTextField(capital,{capital=it.filter{c->c.isDigit()||c=='.'}},modifier=Modifier.fillMaxWidth(),label={Text("初始资金（元）")},singleLine=true)
   Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
    OutlinedTextField(commission,{commission=it.filter{c->c.isDigit()||c=='.'}},modifier=Modifier.weight(1f),label={Text("佣金bps")},singleLine=true)
    OutlinedTextField(stamp,{stamp=it.filter{c->c.isDigit()||c=='.'}},modifier=Modifier.weight(1f),label={Text("印花税bps")},singleLine=true)
    OutlinedTextField(slip,{slip=it.filter{c->c.isDigit()||c=='.'}},modifier=Modifier.weight(1f),label={Text("滑点bps")},singleLine=true)
   }
   Button(onClick={run=true},modifier=Modifier.fillMaxWidth()){Text("运行 "+strategy+" 回测")}
   if(run){
    if(stats==null)Text("数据不足或无法回测，请导入至少80条有效日线。",color=Color(0xFFFFB36B),fontSize=11.sp)
    else{
     Text("全样本回测统计",color=Color.White,fontWeight=FontWeight.Bold)
     sMetric("胜率",stats.winRate,"%");sMetric("交易次数",stats.trades.toDouble(),"笔");sMetric("累计收益",stats.total,"%");sMetric("年化收益",stats.annual,"%");sMetric("最大回撤",stats.drawdown,"%");sMetric("盈亏比",stats.pf,"");sMetric("平均盈利",stats.avgWin,"%");sMetric("平均亏损",stats.avgLoss,"%")
     Text("最近交易",color=Color.White,fontWeight=FontWeight.Bold)
     stats.history.forEach{x->Text(x.entry+" → "+x.exit+"  "+String.format(java.util.Locale.CHINA,"%.2f%%",x.pnl),color=if(x.pnl>=0)Color(0xFF55C2A5)else Color(0xFFFF8B80),fontSize=10.sp)};Divider(color=Color(0xFF34445A));Text("样本外验证（前70%形成区间，后30%独立测试）",color=Color.White,fontWeight=FontWeight.Bold);if(oosStats==null)Text("样本外数据不足，至少需要80条有效日线。",color=Color(0xFFFFB36B),fontSize=10.sp)else{Text("测试区间：${selected?.getOrNull(splitIndex)?.date?: "—"} 至 ${selected?.lastOrNull()?.date?: "—"}",color=Color(0xFF9EADBF),fontSize=10.sp);sMetric("样本外收益",oosStats.total,"%");sMetric("样本外年化",oosStats.annual,"%");sMetric("样本外最大回撤",oosStats.drawdown,"%");sMetric("样本外交易次数",oosStats.trades.toDouble(),"笔");sMetric("样本外胜率",oosStats.winRate,"%");if(oosStats.trades<10)Text("样本外交易少于10笔，统计不稳定，不宜据此判断策略有效。",color=Color(0xFFFFB36B),fontSize=10.sp)}
     if(stats.trades<30)Text("样本不足：少于30笔交易，胜率统计可靠性较低。",color=Color(0xFFFFB36B),fontSize=11.sp)
    }
   }
   Text("研究限制：样本外测试沿用前段历史作为指标预热，后段不参与策略选择；仍属于单股历史验证，不能替代滚动走步和跨股票验证。按下一交易日开盘成交、100股整数手，估算佣金、印花税和滑点。未完整模拟涨跌停无法成交、停牌、退市股、历史成分股、复权分红、费率历史变化及市场冲击。胜率不保证90%，历史表现不代表未来。",color=Color(0xFFFFB36B),fontSize=10.sp)
  }
 }
}
@Composable private fun sMetric(label:String,value:Double,suffix:String){
 Row(Modifier.fillMaxWidth().padding(vertical=2.dp),horizontalArrangement=Arrangement.SpaceBetween){
  Text(label,color=Color(0xFF9EADBF),fontSize=11.sp);Text(String.format(java.util.Locale.CHINA,"%.2f%s",value,suffix),color=Color.White,fontWeight=FontWeight.Bold,fontSize=12.sp)
 }
}
