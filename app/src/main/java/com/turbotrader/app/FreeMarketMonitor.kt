package com.turbotrader.app

import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

/** Read-only, keyless public reference data. No changes to execution, ranking or risk settings. */
object FreeMarketData {
    data class Level(val price:Double,val quantity:Double)
    data class Depth(val spreadBps:Double,val imbalance:Double)
    data class Release(val title:String,val published:Long)
    fun depth(bids:List<Level>,asks:List<Level>):Depth? {
        if(bids.isEmpty() || asks.isEmpty() || bids.size>100 || asks.size>100) return null
        if((bids+asks).any{!it.price.isFinite()||!it.quantity.isFinite()||it.price<=0||it.quantity<=0})return null
        if(bids.zipWithNext().any{(a,b)->a.price<=b.price} || asks.zipWithNext().any{(a,b)->a.price>=b.price} ||
            bids.first().price>=asks.first().price)return null
        val b=bids.sumOf{it.price*it.quantity};val a=asks.sumOf{it.price*it.quantity}
        val mid=(bids.first().price+asks.first().price)/2
        if(!b.isFinite()||!a.isFinite()||!(a+b).isFinite()||!mid.isFinite()||a+b<=0)return null
        return Depth((asks.first().price-bids.first().price)/mid*10000,(b-a)/(b+a))
    }
    fun fresh(received:Long,now:Long,ttl:Long):Boolean=received>0&&ttl>0&&now-received in 0..ttl
    fun parseFed(bytes:ByteArray):List<Release> {
        if(bytes.isEmpty()||bytes.size>2_000_000)return emptyList()
        val str=bytes.toString(Charsets.UTF_8)
        if(str.contains("<!DOCTYPE",ignoreCase=true)||str.contains("<!ENTITY",ignoreCase=true))return emptyList()
        return try {
            val factory=DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
                setFeature("http://xml.org/sax/features/external-general-entities",false)
                setFeature("http://xml.org/sax/features/external-parameter-entities",false)
                isExpandEntityReferences=false
            }
            val doc=factory.newDocumentBuilder().parse(bytes.inputStream())
            val items=doc.getElementsByTagName("item")
            val fmt=SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z",Locale.US).apply {
                isLenient=false; timeZone=TimeZone.getTimeZone("UTC")
            }
            (0 until minOf(items.length,100)).mapNotNull { i->
                val node=items.item(i) as? org.w3c.dom.Element ?:return@mapNotNull null
                val title=node.getElementsByTagName("title").item(0)?.textContent?.trim().orEmpty()
                val date=node.getElementsByTagName("pubDate").item(0)?.textContent?.trim().orEmpty()
                val ts=try{fmt.parse(date)?.time?:0L}catch(_:Exception){0L}
                if(title.isBlank()||ts<=0)null else Release(title.take(180),ts)
            }.sortedByDescending{it.published}
        }catch(_:Exception){emptyList()}
    }
}
object FreeMarketMonitor {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var job:Job?=null
    private data class Snapshot(val received:Long,val depth:FreeMarketData.Depth)
    private data class NewsSnapshot(val received:Long,val release:FreeMarketData.Release)
    private val crypto=ConcurrentHashMap<PublicSourceRegistry.Book,Snapshot>()
    private val news=ConcurrentHashMap<PublicSourceRegistry.Feed,NewsSnapshot>()
    @Volatile private var lastNewsRead=0L
    @Synchronized fun start(){
        OpenWebResearch.start()
        if(job?.isActive==true)return
        job=scope.launch {
            while(isActive){
                if(MarketIntelEngine.isNetworkOnline){
                    coroutineScope{
                        PublicSourceRegistry.books.forEach{source->launch{
                            val raw=fetch(source.url,500_000)
                            val value=raw?.let{PublicSourceRegistry.decodeBook(it.toString(Charsets.UTF_8),source.format)}
                            if(value!=null)crypto[source]=Snapshot(System.currentTimeMillis(),value)
                        }}
                        if(System.currentTimeMillis()-lastNewsRead>=300_000L){
                            lastNewsRead=System.currentTimeMillis()
                            PublicSourceRegistry.feeds.forEach{source->launch{
                                val raw=fetch(source.url,2_000_000)
                                val latest=raw?.let{FreeMarketData.parseFed(it).firstOrNull{r->r.published<=System.currentTimeMillis()}}
                                if(latest!=null)news[source]=NewsSnapshot(System.currentTimeMillis(),latest)
                            }}
                        }
                    }
                }
                delay(30_000L)
            }
        }
    }
    fun summary(symbol:String?):String{
        val base=MarketIntelEngine.normalizeBase(symbol)
        val now=System.currentTimeMillis()
        val venues=PublicSourceRegistry.books.filter{it.asset==base}
        val available=venues.mapNotNull{s->crypto[s]?.takeIf{PublicSourceRegistry.usable(it.received,now)}?.let{s to it.depth}}
        val depth=if(venues.isEmpty())"Broker depth: mustaqil manba yo‘q" else
            "Spot reference depth: ${available.size}/${venues.size}\n"+available.joinToString("\n"){(s,d)->
                String.format(Locale.US,"%s %s: %.2fbp | imbalance %+.2f",s.source,s.pair,d.spreadBps,d.imbalance)
            }
        val headlines=PublicSourceRegistry.feeds.mapNotNull{s->news[s]?.takeIf{
            FreeMarketData.fresh(it.received,now,600_000L)&&it.release.published<=now
        }?.let{s to it.release}}
        val latest=headlines.sortedByDescending{it.second.published}.take(3)
        return depth+"\nNews RSS: ${headlines.size}/${PublicSourceRegistry.feeds.size} | signal emas\n"+
            latest.joinToString("\n"){(s,r)->"${s.source}: ${r.title} | ${(now-r.published)/3600000L}h"} + "\n" + OpenWebResearch.summary(base)
    }
    private fun fetch(url:String,limit:Int):ByteArray? {
        var conn:HttpURLConnection?=null
        return try {
            val c=(URL(url).openConnection() as HttpURLConnection).also{conn=it}
            c.connectTimeout=4000;c.readTimeout=4000;c.instanceFollowRedirects=false
            if(c.responseCode!=200)return null
            c.inputStream.use{input->
                val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){val n=input.read(buffer);if(n<0)break
                    if(out.size()+n>limit)return null
                    out.write(buffer,0,n)}
                out.toByteArray()
            }
        }catch(_:Exception){null}finally{conn?.disconnect()}
    }
}
