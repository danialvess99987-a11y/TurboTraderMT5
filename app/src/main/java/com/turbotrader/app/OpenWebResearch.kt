package com.turbotrader.app

import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Open-ended publisher discovery through GDELT's public search index. No publisher whitelist.
 * Search results are untrusted reference metadata, not executable instructions or verified prices.
 */
object WebResearchRules {
    val topics = linkedMapOf(
        "BTCUSD" to listOf("bitcoin", "bitcoin ETF", "bitcoin liquidity"),
        "ETHBTC" to listOf("ethereum bitcoin", "ethereum ETF", "ethereum network"),
        "XAUUSD" to listOf("gold price", "gold central bank", "gold dollar"),
        "USOIL" to listOf("crude oil", "OPEC production", "oil inventories"),
        "XAGUSD" to listOf("silver price", "silver industrial demand", "silver supply"),
        "EURUSD" to listOf("euro dollar", "European Central Bank", "euro inflation"),
        "USDJPY" to listOf("dollar yen", "Bank of Japan", "Japan interest rates"),
        "GBPUSD" to listOf("pound sterling", "Bank of England", "UK inflation")
    )
    private val stamp=DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'",Locale.US)
        .withResolverStyle(ResolverStyle.STRICT)
    fun searchTerm(asset:String,round:Int):String? {
        val a=topics[asset]?:return null
        return a[Math.floorMod(round,a.size)]
    }
    fun seen(value:String):Long?=try{
        LocalDateTime.parse(value,stamp).toInstant(ZoneOffset.UTC).toEpochMilli()
    }catch(_:Exception){null}
    fun publisher(url:String):String?=try{
        val u=URI(url)
        val host=u.host?.lowercase(Locale.US)
        if(u.scheme !in listOf("https","http")||u.userInfo!=null||host==null||
            !host.contains(".")||host.endsWith(".local")||host.endsWith(".localhost")||
            host.matches(Regex("[0-9.]+"))||url.length>2048)null
        else host.removePrefix("www.")
    }catch(_:Exception){null}
    fun recent(seen:Long,now:Long):Boolean=seen>0 && now-seen in 0L..86_400_000L
    fun retryDelay(status:Int,header:String?,failures:Int,now:Long):Long {
        val fallback=(60_000L*(1L shl failures.coerceIn(0,6))).coerceAtMost(3_600_000L)
        if(status!=429&&status!=503)return fallback
        val requested=header?.trim()?.toLongOrNull()?.coerceIn(0,86_400)?.times(1000)
            ?:try{(java.time.ZonedDateTime.parse(header,DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()-now).coerceIn(0L,86_400_000L)}catch(_:Exception){0L}
        return maxOf(fallback,requested)
    }
}
object OpenWebResearch {
    data class Article(val title:String,val url:String,val publisher:String,val seen:Long)
    private data class Snapshot(val received:Long,val results:List<Article>)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val snapshots=ConcurrentHashMap<String,Snapshot>()
    private var job:Job?=null
    @Volatile private var state="kutilyapti"
    private var failures=0
    private var nextRequest=0L
    @Synchronized fun start(){
        if(job?.isActive==true)return
        job=scope.launch {
            var round=0
            while(isActive){
                for(asset in WebResearchRules.topics.keys){
                    ensureActive()
                    while(System.currentTimeMillis()<nextRequest){
                        delay((nextRequest-System.currentTimeMillis()).coerceIn(100L,60_000L))
                    }
                    if(!MarketIntelEngine.isNetworkOnline){delay(30_000);continue}
                    val term=WebResearchRules.searchTerm(asset,round)?:continue
                    val result=fetch(term)
                    val now=System.currentTimeMillis()
                    if(result!=null){
                        failures=0
                        val prior=snapshots[asset]?.results.orEmpty().filter{WebResearchRules.recent(it.seen,now)}
                        val merged=(result+prior).distinctBy{it.url}.sortedByDescending{it.seen}.take(100)
                        snapshots[asset]=Snapshot(now,merged)
                        state="onlayn"
                        nextRequest=now+20_000L
                    }else{
                        failures=(failures+1).coerceAtMost(6)
                        nextRequest=maxOf(nextRequest,now+WebResearchRules.retryDelay(0,null,failures,now))
                        state="manba vaqtincha mavjud emas"
                    }
                }
                round=(round+1)%3
                delay(180_000)
            }
        }
    }
    fun summary(asset:String):String{
        val now=System.currentTimeMillis()
        val all=snapshots.values.flatMap{it.results}.filter{WebResearchRules.recent(it.seen,now)}
        val own=snapshots[asset]?.results.orEmpty().filter{WebResearchRules.recent(it.seen,now)}
        val count=all.map{it.publisher}.distinct().size
        val lines=own.distinctBy{it.publisher}.take(3).joinToString("\n"){a->"${a.publisher}: ${a.title}"}
        return "Global web / GDELT Project: $state | $count manba | $asset: ${own.size} xabar (indeks vaqti, signal emas)\n"+lines
    }
    private fun fetch(term:String):List<Article>? {
        var conn:HttpURLConnection?=null
        return try{
            val q=URLEncoder.encode(term,"UTF-8")
            val url="https://api.gdeltproject.org/api/v2/doc/doc?query=$q&mode=artlist&format=json&maxrecords=50&timespan=24h&sort=DateDesc"
            val c=(URL(url).openConnection() as HttpURLConnection).also{conn=it}
            c.connectTimeout=5000;c.readTimeout=12000;c.instanceFollowRedirects=false
            c.setRequestProperty("Accept","application/json")
            c.setRequestProperty("User-Agent","TurboTraderX/8.0 public-news-research")
            val status=c.responseCode
            if(status!=200){
                val now=System.currentTimeMillis()
                nextRequest=now+WebResearchRules.retryDelay(status,c.getHeaderField("Retry-After"),failures,now)
                return null
            }
            val bytes=c.inputStream.use{input->
                val out=ByteArrayOutputStream();val buf=ByteArray(8192)
                while(true){
                    val n=input.read(buf);if(n<0)break
                    if(out.size()+n>1_000_000)return null
                    out.write(buf,0,n)
                }
                out.toByteArray()
            }
            val root=JSONObject(bytes.toString(Charsets.UTF_8))
            val arr=root.optJSONArray("articles")?:return null
            val now=System.currentTimeMillis()
            (0 until minOf(arr.length(),50)).mapNotNull{i->
                val a=arr.optJSONObject(i)?:return@mapNotNull null
                val u=a.optString("url")
                val source=WebResearchRules.publisher(u)?:return@mapNotNull null
                val ts=WebResearchRules.seen(a.optString("seendate"))?:return@mapNotNull null
                val title=a.optString("title").replace(Regex("[\\p{Cntrl}]")," ").trim().take(200)
                if(title.isBlank()||!WebResearchRules.recent(ts,now))null else Article(title,u,source,ts)
            }.distinctBy{it.url}
        }catch(_:Exception){null}finally{conn?.disconnect()}
    }
}
