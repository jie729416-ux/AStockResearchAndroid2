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

private data class RotationMaster(val code:String,val name:String,val industry:String)
private data class RotationBar(val date:String,val close:Double,val volume:Double)
private data class RotationStock(
    val code:String,val name:String,val industry:String,val concepts:List<String>,
    val change:Double,val volumeRatio:Double,val aboveMa20:Boolean?
)
private data class RotationSector(
    val name:String,val samples:Int,val advancers:Int,val averageReturn:Double,
    val averageVolume:Double,val ma20Samples:Int,val aboveMa20:Int,val leaders:List<RotationStock>
)
private fun rotationDateKey(value:String)=value.filter{it.isDigit()}.take(8).ifBlank{value}

@Composable
internal fun RotationTrackerScreen(prefs:SharedPreferences) {
    val context=LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var selectedDate by remember { mutableStateOf("") }
    var dateMenu by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }

    val masters=remember(refresh) {
        val a=runCatching{JSONArray(prefs.getString("stock_master_metadata","[]")?:"[]")}.getOrDefault(JSONArray())
        (0 until a.length()).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            val code=o.optString("code")
            if(!code.matches(Regex("\\d{6}"))) null else RotationMaster(code,o.optString("name").ifBlank{code},o.optString("industry").trim().ifBlank{"未分类"})
        }.distinctBy{it.code}
    }
    val concepts=remember(refresh) {
        val a=runCatching{JSONArray(prefs.getString("concept_memberships","[]")?:"[]")}.getOrDefault(JSONArray())
        (0 until a.length()).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            val code=o.optString("code");val tag=o.optString("concept").trim()
            if(code.matches(Regex("\\d{6}"))&&tag.isNotBlank())code to tag else null
        }.groupBy({it.first},{it.second}).mapValues{it.value.distinct().sorted()}
    }
    val series=remember(refresh) {
        val a=runCatching{JSONArray(HistoricalBarStore.from(context).readAllJson(prefs))}.getOrDefault(JSONArray())
        (0 until a.length()).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            val code=o.optString("code");val date=o.optString("date")
            val close=o.optDouble("close",0.0);val volume=o.optDouble("volume",0.0)
            if(code.matches(Regex("\\d{6}"))&&date.isNotBlank()&&close>0)code to RotationBar(date,close,volume) else null
        }.groupBy({it.first},{it.second}).mapValues{(_,rows)->rows.distinctBy{it.date}.sortedBy{rotationDateKey(it.date)}}
    }
    val dates=remember(series){series.values.flatMap{it.map{b->b.date}}.distinct().sortedByDescending{rotationDateKey(it)}.take(60)}
    val date=selectedDate.takeIf{it in dates}?:dates.firstOrNull().orEmpty()
    val analysisDates=dates.filter{rotationDateKey(it)<=rotationDateKey(date)}.take(5)
    val stocksByDate=remember(masters,series,concepts,analysisDates) {
        analysisDates.associateWith{day->
            masters.mapNotNull{stock->
                val rows=series[stock.code]?:return@mapNotNull null
                val idx=rows.indexOfLast{it.date==day}
                if(idx<1)return@mapNotNull null
                val now=rows[idx];val prev=rows[idx-1]
                if(prev.close<=0)return@mapNotNull null
                val ma=if(idx>=19)rows.subList(idx-19,idx+1).map{it.close}.average() else null
                val oldVol=rows.subList((idx-20).coerceAtLeast(0),idx).map{it.volume}.filter{it>0}
                val avgVol=oldVol.average().takeIf{oldVol.isNotEmpty()&&it>0}?:0.0
                RotationStock(stock.code,stock.name,stock.industry,concepts[stock.code].orEmpty(),
                    (now.close/prev.close-1)*100,
                    if(avgVol>0)now.volume/avgVol else 0.0,
                    ma?.let{now.close>it})
            }
        }
    }
    fun sectorStats(day:String):List<RotationSector>{
        val rows=stocksByDate[day].orEmpty()
        return rows.groupBy{it.industry}.map{(name,group)->
            val vr=group.map{it.volumeRatio}.filter{it>0}
            val ma=group.filter{it.aboveMa20!=null}
            RotationSector(name,group.size,group.count{it.change>0},group.map{it.change}.average(),
                vr.average().takeIf{vr.isNotEmpty()}?:0.0,ma.size,ma.count{it.aboveMa20==true},
                group.sortedByDescending{it.change}.take(3))
        }.sortedByDescending{it.averageReturn}
    }
    val currentStats=remember(stocksByDate,date){sectorStats(date)}
    val prevDate=analysisDates.drop(1).firstOrNull()
    val previousStats=remember(stocksByDate,prevDate){prevDate?.let{sectorStats(it)}.orEmpty()}
    val previousRanks=previousStats.mapIndexed{index,row->row.name to index+1}.toMap()
    val top5History=analysisDates
    val streaks=remember(stocksByDate,top5History){
        val names=top5History.map{day->sectorStats(day).take(5).map{it.name}.toSet()}
        val all=names.flatten().distinct()
        all.associateWith{sector->names.takeWhile{sector in it}.size}
    }
    val latestStocks=stocksByDate[date].orEmpty()
    val conceptStats=remember(latestStocks){
        latestStocks.flatMap{stock->stock.concepts.map{it to stock}}
            .groupBy({it.first},{it.second})
            .map{(tag,rows)->tag to rows.distinctBy{it.code}}
            .sortedByDescending{it.second.map{row->row.change}.average()}
    }

    val leaders=latestStocks.filter{it.change>=3.0 || (it.change>0 && it.volumeRatio>=1.8 && it.aboveMa20==true)}
        .sortedByDescending{it.change}
    val followers=latestStocks.filter{it !in leaders && it.change>0 && (it.volumeRatio>=1.2 || it.aboveMa20==true)}
        .sortedByDescending{it.change}
    val others=latestStocks.filter{it !in leaders && it !in followers}.sortedByDescending{it.change}
    val filtered=(leaders+followers+others).filter{
        search.isBlank()||it.code.contains(search.trim())||it.name.contains(search.trim(),true)||
            it.industry.contains(search.trim(),true)||it.concepts.any{tag->tag.contains(search.trim(),true)}
    }

    val shownLeaders=filtered.filter{it in leaders}
    val shownFollowers=filtered.filter{it in followers}
    val shownOthers=filtered.filter{it in others}

    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(9.dp)){
        item{
            Text("强势股梯队 · 板块轮动",color=Color.White,fontWeight=FontWeight.Bold,fontSize=20.sp)
            Text("按统一交易日追踪行业排名变化，并观察领涨与跟涨样本。",color=Color(0xFF9EADBF),fontSize=11.sp)
        }
        item{
            Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
                Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text("统计日：${date.ifBlank{"暂无可用日期"}}",color=Color.White,fontWeight=FontWeight.Bold)
                    Text("有效个股样本 ${latestStocks.size} 只 · 行业 ${currentStats.size} 个 · 领涨 ${leaders.size} 只 · 跟涨 ${followers.size} 只",color=Color(0xFFB7C4D5),fontSize=11.sp)
                    Text("比较日：${prevDate?: "无前序可比交易日"}；板块连续强势仅按最近最多5个有数据日期的前5名计算。",color=Color(0xFFFFB36B),fontSize=10.sp)
                }
            }
        }
        item{
            OutlinedButton(onClick={dateMenu=true},modifier=Modifier.fillMaxWidth(),enabled=dates.isNotEmpty()){Text(date.ifBlank{"暂无日期"})}
            DropdownMenu(expanded=dateMenu,onDismissRequest={dateMenu=false}){
                dates.forEach{day->DropdownMenuItem(text={Text(day)},onClick={selectedDate=day;dateMenu=false})}
            }
            OutlinedTextField(search,{search=it},modifier=Modifier.fillMaxWidth(),label={Text("搜索股票、行业或概念")},singleLine=true)
            OutlinedButton(onClick={refresh++;selectedDate=""},modifier=Modifier.fillMaxWidth()){Text("刷新本地数据")}
        }
        item{Text("板块轮动 · 当前强度前10",color=Color.White,fontWeight=FontWeight.Bold)}
        if(currentStats.isEmpty())item{Text("暂无同日行业样本。请先同步证券主数据并导入历史日线。",color=Color(0xFFFFB36B),fontSize=11.sp)}
        items(currentStats.take(10)){sector->
            val rank=currentStats.indexOf(sector)+1
            val oldRank=previousRanks[sector.name]
            val streak=streaks[sector.name]?:0
            Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
                Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Text("${rank}. ${sector.name}  ·  ${if(oldRank==null)"新上榜/无前日样本" else when{rank<oldRank->"上升 ${oldRank-rank} 位";rank>oldRank->"下降 ${rank-oldRank} 位";else->"排名持平"}}",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)
                    Text("平均涨跌 ${"%+.2f".format(sector.averageReturn)}% · 上涨 ${sector.advancers}/${sector.samples} · 连续前五 ${streak} 个观察日",color=Color.White,fontSize=11.sp)
                    Text("量比 ${if(sector.averageVolume>0)"%.2f倍".format(sector.averageVolume) else "暂无"} · MA20 ${sector.aboveMa20}/${sector.ma20Samples} 有效样本",color=Color(0xFFB7C4D5),fontSize=10.sp)
                    if(sector.leaders.isNotEmpty())Text("板块领涨：${sector.leaders.joinToString("、"){ "${it.name} ${"%+.2f".format(it.change)}%" }}",color=Color(0xFF9EADBF),fontSize=10.sp)
                }
            }
        }
        item{Text("概念轮动 · 当日强度前10",color=Color.White,fontWeight=FontWeight.Bold)}
        item{
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                conceptStats.take(10).forEachIndexed{index,entry->
                    val rows=entry.second
                    Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
                        Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                            Text((index+1).toString()+". "+entry.first,color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)
                            Text("平均涨跌 "+"%+.2f".format(rows.map{it.change}.average())+"% · 上涨 "+rows.count{it.change>0}+"/"+rows.size,color=Color.White,fontSize=11.sp)
                            Text("领涨："+rows.sortedByDescending{it.change}.take(2).joinToString("、"){it.name+" "+"%+.2f".format(it.change)+"%"},color=Color(0xFF9EADBF),fontSize=10.sp)
                        }
                    }
                }
            }
        }
        item{Text("领涨梯队 · ${shownLeaders.size} 只",color=Color(0xFF55C2A5),fontWeight=FontWeight.Bold)}
        if(shownLeaders.isEmpty())item{Text("当前样本没有符合领涨条件的股票。",color=Color(0xFF9EADBF),fontSize=11.sp)}
        items(shownLeaders.take(30)){stock->RotationStockRow(stock,"领涨")}
        item{Text("跟涨梯队 · ${shownFollowers.size} 只",color=Color(0xFFFFB36B),fontWeight=FontWeight.Bold)}
        if(shownFollowers.isEmpty())item{Text("当前样本没有符合跟涨条件的股票。",color=Color(0xFF9EADBF),fontSize=11.sp)}
        items(shownFollowers.take(30)){stock->RotationStockRow(stock,"跟涨")}
        item{Text("其他样本 · ${shownOthers.size} 只",color=Color.White,fontWeight=FontWeight.Bold)}
        items(shownOthers.take(30)){stock->RotationStockRow(stock,"观察")}
        item{Text("口径说明：行业取本地 stock_master_metadata；概念取用户导入的 concept_memberships；行情取 historical_bars。领涨定义为涨幅至少3%，或上涨且量比至少1.8并站上MA20；跟涨定义为上涨且量比至少1.2或站上MA20。板块排名按样本平均涨跌幅，连续前五按最近最多5个有数据交易日计算。以上均为本地样本观察规则，不是全A股实时强弱、资金流或投资建议。",color=Color(0xFFFFB36B),fontSize=10.sp)}
    }
}

@Composable
private fun RotationStockRow(stock:RotationStock,tier:String){
    Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF1B293B))){
        Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text("${stock.name} (${stock.code})  ${"%+.2f".format(stock.change)}% · ${tier}",color=Color.White,fontWeight=FontWeight.Bold)
            Text("行业：${stock.industry} · 概念：${stock.concepts.joinToString("、").ifBlank{"未登记"}}",color=Color(0xFF55C2A5),fontSize=10.sp)
            Text("量比：${if(stock.volumeRatio>0)"%.2f倍".format(stock.volumeRatio) else "暂无"} · MA20：${when(stock.aboveMa20){true->"站上";false->"未站上";null->"数据不足"}}",color=Color(0xFFB7C4D5),fontSize=10.sp)
        }
    }
}
