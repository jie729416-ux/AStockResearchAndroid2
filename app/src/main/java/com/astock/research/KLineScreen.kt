package com.astock.research

import android.content.SharedPreferences
import org.json.JSONArray
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import kotlin.math.max
import kotlin.math.min

private data class KBar(val code:String,val date:String,val open:Double,val high:Double,val low:Double,val close:Double,val volume:Double)
private data class KPoint(val date:String,val open:Double,val high:Double,val low:Double,val close:Double,val volume:Double)

private fun average(values:List<Double>, period:Int):List<Double?> =
    values.indices.map { i -> if(i+1<period) null else values.subList(i-period+1,i+1).average() }

private fun ema(values:List<Double>, period:Int):List<Double> {
    if(values.isEmpty()) return emptyList()
    val a=2.0/(period+1.0); val out= mutableListOf<Double>(); var prev=values.first()
    values.forEachIndexed { i,v -> prev=if(i==0) v else v*a+prev*(1-a); out+=prev }
    return out
}

private fun aggregateBars(input:List<KBar>,period:String):List<KPoint> {
    val sorted=input.sortedBy{it.date}
    if(period=="日K") return sorted.map{KPoint(it.date,it.open,it.high,it.low,it.close,it.volume)}
    val groups=sorted.groupBy { b ->
        if(period=="周K") {
            val normalized=b.date.replace("-","")
            val date=runCatching { LocalDate.parse(normalized, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull()
            if(date==null) "INVALID-$normalized" else {
                val week=WeekFields.ISO
                "${date.get(week.weekBasedYear())}-W${date.get(week.weekOfWeekBasedYear()).toString().padStart(2,'0')}"
            }
        } else b.date.take(6)
    }
    return groups.values.map { rows -> KPoint(rows.last().date,rows.first().open,rows.maxOf{it.high},rows.minOf{it.low},rows.last().close,rows.sumOf{it.volume}) }
}

@Composable
internal fun KLineScreen(prefs:SharedPreferences,defaultCode:String) {
     val context = LocalContext.current
    var code by remember(defaultCode) { mutableStateOf(defaultCode) }
    var period by remember { mutableStateOf("日K") }
    var count by remember { mutableStateOf("120") }
    var refresh by remember { mutableIntStateOf(0) }
    var selectedIndex by remember { mutableIntStateOf(-1) }
    var source by remember(code) { mutableStateOf<List<KBar>>(emptyList()) }
    LaunchedEffect(code, refresh) {
        val requestedCode = code.trim()
        source = withContext(Dispatchers.IO) {
            runCatching {
                val a = JSONArray(HistoricalBarStore.from(context).readCodeJson(requestedCode, prefs))
                (0 until a.length()).mapNotNull { i ->
                    val o = a.getJSONObject(i)
                    val b = KBar(o.optString("code"), o.optString("date"), o.optDouble("open", Double.NaN),
                        o.optDouble("high", Double.NaN), o.optDouble("low", Double.NaN), o.optDouble("close", Double.NaN),
                        o.optDouble("volume", 0.0))
                    if (b.code.matches(Regex("\\d{6}")) && b.date.isNotBlank() &&
                        listOf(b.open, b.high, b.low, b.close).all { it.isFinite() && it > 0 } &&
                        b.high >= max(b.open, b.close) && b.low <= min(b.open, b.close)) b else null
                }
            }.getOrDefault(emptyList())
        }
    }
    val bars=remember(source,period,count) {
        val n=count.toIntOrNull()?.coerceIn(20,500)?:120
        aggregateBars(source,period).takeLast(n)
    }
    val closes=bars.map{it.close}
    val ma5=average(closes,5); val ma10=average(closes,10); val ma20=average(closes,20); val ma60=average(closes,60)
    val mid=average(closes,20)
    val std=closes.indices.map { i ->
        if(i<19) null else {
            val s=closes.subList(i-19,i+1); val m=s.average()
            kotlin.math.sqrt(s.map{(it-m)*(it-m)}.average())
        }
    }
    val bollUp=mid.indices.map{i->if(mid[i]==null||std[i]==null)null else mid[i]!!+2*std[i]!!}
    val bollLow=mid.indices.map{i->if(mid[i]==null||std[i]==null)null else mid[i]!!-2*std[i]!!}
    val dif=ema(closes,12).zip(ema(closes,26)){a,b->a-b}
    val dea=ema(dif,9); val macd=dif.indices.map{(dif[it]-dea[it])*2}
    val kdj=remember(bars) {
        var k=50.0; var d=50.0
        bars.indices.map { i ->
            val start=max(0,i-8); val hh=bars.subList(start,i+1).maxOf{it.high}; val ll=bars.subList(start,i+1).minOf{it.low}
            val rsv=if(hh==ll) 50.0 else (bars[i].close-ll)/(hh-ll)*100.0
            k=2.0/3*k+1.0/3*rsv; d=2.0/3*d+1.0/3*k
            Triple(k,d,3*k-2*d)
        }
    }
    fun rsi(periodN:Int):List<Double?> {
        if (closes.size <= periodN) return List(closes.size) { null }
        val out = MutableList<Double?>(closes.size) { null }
        var avgGain = 0.0
        var avgLoss = 0.0
        for (i in 1..periodN) {
            val delta = closes[i] - closes[i - 1]
            if (delta > 0) avgGain += delta else avgLoss -= delta
        }
        avgGain /= periodN
        avgLoss /= periodN
        fun value(): Double = if (avgLoss <= 0.0) 100.0 else 100.0 - 100.0 / (1.0 + avgGain / avgLoss)
        out[periodN] = value()
        for (i in periodN + 1 until closes.size) {
            val delta = closes[i] - closes[i - 1]
            val gain = max(delta, 0.0)
            val loss = max(-delta, 0.0)
            avgGain = (avgGain * (periodN - 1) + gain) / periodN
            avgLoss = (avgLoss * (periodN - 1) + loss) / periodN
            out[i] = value()
        }
        return out
    }
    val rsi6=rsi(6); val rsi12=rsi(12); val rsi24=rsi(24)
    LaunchedEffect(bars) { selectedIndex = bars.lastIndex }
    val activeIndex = selectedIndex.coerceIn(0, (bars.size - 1).coerceAtLeast(0))
    val selectedBar = bars.getOrNull(activeIndex)
    val latest=bars.lastOrNull()
    val previous=bars.getOrNull(bars.lastIndex-1)
    val change=if(latest!=null&&previous!=null&&previous.close!=0.0)(latest.close/previous.close-1)*100 else null

    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(9.dp)) {
        item {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Column {
                        Text("个股行情 · K线分析",color=Color.White,fontWeight=FontWeight.Bold,fontSize=19.sp)
                        Text("主图均线 / BOLL · VOL · MACD · KDJ · RSI",color=Color(0xFF9EADBF),fontSize=10.sp)
                    }
                    TextButton(onClick={refresh++}) { Text("刷新",color=Color(0xFF55C2A5)) }
                }
                OutlinedTextField(code,{code=it.filter{c->c.isDigit()}.take(6)},modifier=Modifier.fillMaxWidth(),
                    label={Text("股票代码（6位）")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("日K","周K","月K").forEach{p->FilterChip(selected=period==p,onClick={period=p},label={Text(p)})}
                    listOf("60","120","250").forEach{n->FilterChip(selected=count==n,onClick={count=n},label={Text(n+"根")})}
                }
                if(latest!=null) {
                    selectedBar?.let { b ->
                        Text("${b.date}  开 ${String.format(Locale.CHINA, "%.2f", b.open)}  高 ${String.format(Locale.CHINA, "%.2f", b.high)}  低 ${String.format(Locale.CHINA, "%.2f", b.low)}  收 ${String.format(Locale.CHINA, "%.2f", b.close)}  量 ${String.format(Locale.CHINA, "%.0f", b.volume)}手",
                            color=Color(0xFFB7C4D5),fontSize=10.sp)
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        Column {
                            Text(String.format(Locale.CHINA,"%.2f",latest.close),color=Color.White,fontSize=24.sp,fontWeight=FontWeight.Bold)
                            Text(latest.date,color=Color(0xFF9EADBF),fontSize=11.sp)
                        }
                        Text(change?.let{String.format(Locale.CHINA,"%+.2f%%",it)}?:"—",
                            color=if((change?:0.0)>=0)Color(0xFFFF6B6B) else Color(0xFF31C48D),fontSize=18.sp,fontWeight=FontWeight.Bold)
                    }
                }
                if(bars.isEmpty()) {
                    Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B)),shape=RoundedCornerShape(12.dp)) {
                        Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text("暂无该股票的历史K线数据",color=Color.White,fontWeight=FontWeight.Bold)
                            Text("请先在「Tushare接入」配置你自己的Token，并同步该股票的日线数据。同步成功后，K线和技术指标会根据真实导入数据计算。",color=Color(0xFF9EADBF),fontSize=12.sp)
                            Text("当前不会显示模拟K线或虚构指标值。",color=Color(0xFFFFB36B),fontSize=11.sp)
                        }
                    }
                } else {
                    Text("主图 · K线 / MA / BOLL",color=Color.White,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Legend("MA5",Color(0xFFFFD166)); Legend("MA10",Color(0xFF4CC9F0)); Legend("MA20",Color(0xFFC084FC)); Legend("MA60",Color(0xFF55C2A5))
                    }
                    CandleChart(bars,ma5,ma10,ma20,ma60,bollUp,bollLow,activeIndex) { selectedIndex = it }
                    Text("VOL 成交量",color=Color.White,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    VolumePlot(bars, activeIndex)
                    Text("MACD（12,26,9）",color=Color.White,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    IndicatorPlot(listOf(dif,dea,macd),listOf(Color(0xFFFFD166),Color(0xFF4CC9F0),Color(0xFF55C2A5)),"DIF / DEA / MACD")
                    Text("KDJ（9,3,3）",color=Color.White,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    IndicatorPlot(listOf(kdj.map{it.first},kdj.map{it.second},kdj.map{it.third}),
                        listOf(Color(0xFFFFD166),Color(0xFF4CC9F0),Color(0xFFC084FC)),"K / D / J")
                    Text("RSI（6,12,24）",color=Color.White,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    IndicatorPlot(listOf(rsi6.map{it?:Double.NaN},rsi12.map{it?:Double.NaN},rsi24.map{it?:Double.NaN}),
                        listOf(Color(0xFFFFD166),Color(0xFF4CC9F0),Color(0xFFC084FC)),"RSI6 / RSI12 / RSI24")
                    Text("指标均由本地历史日线计算；周K、月K由日线聚合。数据缺失时不绘制。未进行前复权/后复权处理，除权日前后指标可能出现跳变。",color=Color(0xFFFFB36B),fontSize=10.sp)
                }
            }
        }
    }
}

@Composable
private fun Legend(label:String,color:Color) {
    Row(horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        Box(Modifier.padding(top=6.dp).size(7.dp).height(2.dp)) { Canvas(Modifier.fillMaxSize()){drawLine(color,androidx.compose.ui.geometry.Offset(0f,size.height/2),androidx.compose.ui.geometry.Offset(size.width,size.height/2),strokeWidth=3f)} }
        Text(label,color=color,fontSize=9.sp)
    }
}

@Composable
private fun CandleChart(bars:List<KPoint>,ma5:List<Double?>,ma10:List<Double?>,ma20:List<Double?>,ma60:List<Double?>,upper:List<Double?>,lower:List<Double?>,selectedIndex:Int,onSelectedIndex:(Int)->Unit) {
    val up=Color(0xFFFF5B62); val down=Color(0xFF27C58B)
    Canvas(Modifier.fillMaxWidth().height(255.dp).pointerInput(bars) {
        detectTapGestures { tap ->
            if (bars.isNotEmpty()) {
                val left = 8f
                val usable = (size.width - 16f).coerceAtLeast(1f)
                val ratio = ((tap.x - left) / usable).coerceIn(0f, 0.999999f)
                onSelectedIndex((ratio * bars.size).toInt().coerceIn(0, bars.lastIndex))
            }
        }
    }) {
        val left=8f; val right=size.width-8f; val top=8f; val bottom=size.height-12f
        val highs=bars.map{it.high}+upper.filterNotNull()+lower.filterNotNull()
        val lows=bars.map{it.low}+upper.filterNotNull()+lower.filterNotNull()
        val hi=highs.maxOrNull()?:1.0; val lo=lows.minOrNull()?:0.0
        val span=(hi-lo).takeIf{it>0}?:1.0
        fun y(v:Double)=bottom-((v-lo)/span).toFloat()*(bottom-top)
        repeat(5){i-> val yy=top+(bottom-top)*i/4f; drawLine(Color(0xFF34445A),androidx.compose.ui.geometry.Offset(left,yy),androidx.compose.ui.geometry.Offset(right,yy),1f) }
        val step=(right-left)/bars.size.coerceAtLeast(1); val candleW=(step*0.56f).coerceAtLeast(2f)
        bars.forEachIndexed{i,b->
            val x=left+step*(i+0.5f); val color=if(b.close>=b.open)up else down
            drawLine(color,androidx.compose.ui.geometry.Offset(x,y(b.high)),androidx.compose.ui.geometry.Offset(x,y(b.low)),1.5f)
            val topY=min(y(b.open),y(b.close)); val botY=max(y(b.open),y(b.close))
            drawRect(color,androidx.compose.ui.geometry.Offset(x-candleW/2,topY),androidx.compose.ui.geometry.Size(candleW,(botY-topY).coerceAtLeast(2f)))
        }
        fun line(values:List<Double?>,color:Color,width:Float=2f) {
            val path=Path(); var started=false
            values.takeLast(bars.size).forEachIndexed{i,v-> if(v!=null&&v.isFinite()){val x=left+step*(i+0.5f);if(!started){path.moveTo(x,y(v));started=true}else path.lineTo(x,y(v))}else started=false }
            drawPath(path,color,style=Stroke(width,cap=StrokeCap.Round))
        }
        line(upper,Color(0xFF8B9AAF),1.2f); line(lower,Color(0xFF8B9AAF),1.2f)
        line(ma5,Color(0xFFFFD166)); line(ma10,Color(0xFF4CC9F0)); line(ma20,Color(0xFFC084FC)); line(ma60,Color(0xFF55C2A5))
        if (selectedIndex in bars.indices) {
            val x = left + step * (selectedIndex + 0.5f)
            drawLine(Color(0xFFB7C4D5), androidx.compose.ui.geometry.Offset(x, top),
                androidx.compose.ui.geometry.Offset(x, bottom), 1f)
        }
    }
}


@Composable
private fun VolumePlot(bars:List<KPoint>,selectedIndex:Int) {
    Canvas(Modifier.fillMaxWidth().height(82.dp)) {
        if (bars.isEmpty()) return@Canvas
        val maxVolume = bars.maxOfOrNull { it.volume }?.takeIf { it > 0.0 } ?: 1.0
        val left = 6f
        val right = size.width - 6f
        val top = 5f
        val bottom = size.height - 5f
        val step = (right - left) / bars.size.coerceAtLeast(1)
        val barWidth = (step * 0.62f).coerceAtLeast(1f)
        bars.forEachIndexed { i, bar ->
            val x = left + step * (i + 0.5f)
            val height = ((bar.volume / maxVolume).toFloat() * (bottom - top)).coerceAtLeast(1f)
            val color = if (bar.close >= bar.open) Color(0xFFFF5B62) else Color(0xFF27C58B)
            drawRect(color, androidx.compose.ui.geometry.Offset(x - barWidth / 2, bottom - height),
                androidx.compose.ui.geometry.Size(barWidth, height))
        }
        if (selectedIndex in bars.indices) {
            val x = left + step * (selectedIndex + 0.5f)
            drawLine(Color(0xFFB7C4D5), androidx.compose.ui.geometry.Offset(x, top),
                androidx.compose.ui.geometry.Offset(x, bottom), 1f)
        }
    }
    Text("成交量（手，Tushare vol 单位）",color=Color(0xFF9EADBF),fontSize=9.sp)
}

@Composable
private fun IndicatorPlot(series:List<List<Double>>,colors:List<Color>,label:String) {
    Canvas(Modifier.fillMaxWidth().height(90.dp)) {
        val valid=series.flatten().filter{it.isFinite()}
        if(valid.isEmpty()) return@Canvas
        var lo=valid.minOrNull()?:0.0; var hi=valid.maxOrNull()?:1.0
        if(hi-lo<0.000001){hi+=1.0;lo-=1.0}
        val left=6f;val right=size.width-6f;val top=5f;val bottom=size.height-5f
        repeat(3){i->val yy=top+(bottom-top)*i/2f;drawLine(Color(0xFF34445A),androidx.compose.ui.geometry.Offset(left,yy),androidx.compose.ui.geometry.Offset(right,yy),1f)}
        series.forEachIndexed{s,values->
            val path=Path();var started=false
            values.forEachIndexed{i,v->
                if(v.isFinite()) {
                    val x=left+(right-left)*i/(values.size-1).coerceAtLeast(1)
                    val y=bottom-((v-lo)/(hi-lo)).toFloat()*(bottom-top)
                    if(!started){path.moveTo(x,y);started=true}else path.lineTo(x,y)
                } else started=false
            }
            drawPath(path,colors.getOrElse(s){Color.White},style=Stroke(1.7f,cap=StrokeCap.Round))
        }
    }
    Text(label,color=Color(0xFF9EADBF),fontSize=9.sp)
}
