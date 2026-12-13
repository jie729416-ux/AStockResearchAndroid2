package com.astock.research
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class OnlineQuote(val code:String,val name:String,val price:Double,val pct:Double,val time:String)
private object TencentQuoteClient {
 fun fetch(codes:List<String>):List<OnlineQuote> {
  val symbols=codes.mapNotNull { c -> val m=when { c.startsWith("6")||c.startsWith("9")||c.startsWith("5")->"sh"; c.startsWith("0")||c.startsWith("1")||c.startsWith("2")||c.startsWith("3")->"sz"; c.startsWith("4")||c.startsWith("8")->"bj"; else->null }; m?.plus(c) }
  require(symbols.isNotEmpty()) { "没有可请求的证券代码" }
  val url="https://qt.gtimg.cn/q="+URLEncoder.encode(symbols.joinToString(","),"UTF-8")+"&_="+System.currentTimeMillis()
  val c=(URL(url).openConnection() as HttpURLConnection).apply { connectTimeout=8000; readTimeout=10000; setRequestProperty("User-Agent","Mozilla/5.0 Android"); setRequestProperty("Referer","https://gu.qq.com/") }
  try {
   if(c.responseCode !in 200..299) error("腾讯行情 HTTP "+c.responseCode)
   val body=c.inputStream.use { it.readBytes().toString(Charset.forName("GB18030")) }
   val out=mutableListOf<OnlineQuote>()
   val re=Regex("""v_(sh|sz|bj)(\d{6})="([^"]*)";""")
   re.findAll(body).forEach { mt ->
    val f=mt.groupValues[3].split("~")
    if(f.size>=33) { val p=f[3].toDoubleOrNull(); val pct=f[32].toDoubleOrNull(); if(p!=null&&pct!=null) {
     val raw=f.getOrNull(30).orEmpty()
     val time=if(raw.matches(Regex("\\d{14}"))) runCatching { SimpleDateFormat("yyyyMMddHHmmss",Locale.CHINA).parse(raw)?.let { SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(it) } }.getOrNull().orEmpty() else raw
     out.add(OnlineQuote(f[2],f[1],p,pct,time))
    } }
   }
   if(out.isEmpty()) error("行情源未返回有效报价，可能是网络限制或接口调整")
   return out
  } finally { c.disconnect() }
 }
}
@Composable
internal fun LiveMarketScreen(stocks:List<Stock>,watchCodes:Set<String>,onSelectStock:(Stock)->Unit) {
 var search by remember { mutableStateOf("") }
 var quotes by remember { mutableStateOf<List<OnlineQuote>>(emptyList()) }
 var error by remember { mutableStateOf("") }
 var loading by remember { mutableStateOf(false) }
 var refreshed by remember { mutableStateOf("") }
 var manualRefresh by remember { mutableIntStateOf(0) }
 val chosen=remember(stocks,watchCodes) { val w=stocks.filter { it.code in watchCodes }; if(w.isEmpty()) stocks.take(30) else w }
 val visible=chosen.filter { search.isBlank()||it.code.contains(search)||it.name.contains(search,true) }
 LaunchedEffect(search,chosen.map { it.code },manualRefresh) {
  while(isActive) {
   loading=true; error=""
   try { val result=withContext(Dispatchers.IO) { TencentQuoteClient.fetch(visible.take(60).map { it.code }) }; quotes=result; refreshed=SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(Date()) }
   catch(e:Exception) { error=e.message?: "行情连接失败" }
   finally { loading=false }
   delay(15000)
  }
 }
 val byCode=remember(quotes) { quotes.associateBy { it.code } }
 Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
  Text("联网看盘",color=Color.White,fontSize=20.sp)
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
   Text("腾讯公开行情 · 前台每15秒自动刷新",color=Color.LightGray,fontSize=11.sp)
   TextButton(onClick={manualRefresh++}) { Text("立即刷新",color=Color(0xFF55C2A5)) }
  }
  OutlinedTextField(search,{search=it},modifier=Modifier.fillMaxWidth(),label={Text("搜索股票代码或名称")},singleLine=true)
  Text(if(watchCodes.isEmpty()) "默认显示股票库前30只" else "自选股优先，共"+chosen.size+"只",color=Color.LightGray,fontSize=11.sp)
  Text(if(refreshed.isNotBlank()) "最近成功刷新 "+refreshed+" · 报价 "+quotes.size+"只" else if(loading) "正在连接行情源…" else "尚无报价",color=Color.LightGray,fontSize=11.sp)
  if(error.isNotBlank()) Text("行情失败："+error,color=Color(0xFFFFB4AB),fontSize=12.sp)
  LazyColumn(verticalArrangement=Arrangement.spacedBy(5.dp)) {
   items(visible,key={it.code}) { s ->
    val q=byCode[s.code]; val color=if((q?.pct?:0.0)>=0) Color(0xFFFF6B6B) else Color(0xFF55CFA0)
    Card(onClick={onSelectStock(s)},modifier=Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))) {
     Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
      Column { Text(q?.name?:s.name,color=Color.White); Text(s.code+" · "+s.sector,color=Color.LightGray,fontSize=10.sp) }
      Column(horizontalAlignment=androidx.compose.ui.Alignment.End) {
       Text(q?.let { "%.2f".format(it.price) }?:"--",color=color)
       Text(q?.let { "%+.2f%%".format(it.pct) }?:"等待报价",color=color,fontSize=12.sp)
       if(q?.time?.isNotBlank()==true) Text(q.time,color=Color.LightGray,fontSize=9.sp)
      }
     }
    }
   }
  }
  Text("数据来自腾讯公开行情接口，非交易所直连；可能延迟、缺失或受网络限制。休市期间报价不会持续变化。",color=Color.LightGray,fontSize=10.sp)
 }
}
