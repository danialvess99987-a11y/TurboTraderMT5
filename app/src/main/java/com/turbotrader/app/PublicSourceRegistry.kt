package com.turbotrader.app

import org.json.JSONObject
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Registry can grow without changing the execution engine. Each snapshot retains venue and pair. */
object PublicSourceRegistry {
    enum class Format { BINANCE, KRAKEN, COINBASE }
    data class Book(val source:String,val asset:String,val pair:String,val url:String,val format:Format)
    data class Feed(val source:String,val url:String)
    val books=listOf(
        Book("Binance","BTCUSD","BTCUSDT","https://data-api.binance.vision/api/v3/depth?symbol=BTCUSDT&limit=20",Format.BINANCE),
        Book("Binance","ETHBTC","ETHBTC","https://data-api.binance.vision/api/v3/depth?symbol=ETHBTC&limit=20",Format.BINANCE),
        Book("Kraken","BTCUSD","XBTUSD","https://api.kraken.com/0/public/Depth?pair=XBTUSD&count=20",Format.KRAKEN),
        Book("Kraken","ETHBTC","ETHXBT","https://api.kraken.com/0/public/Depth?pair=ETHXBT&count=20",Format.KRAKEN),
        Book("Coinbase","BTCUSD","BTC-USD","https://api.exchange.coinbase.com/products/BTC-USD/book?level=2",Format.COINBASE)
    )
    val feeds=listOf(
        Feed("Fed","https://www.federalreserve.gov/feeds/press_all.xml"),
        Feed("ECB","https://www.ecb.europa.eu/rss/press.html"),
        Feed("BLS CPI","https://www.bls.gov/feed/cpi.rss"),
        Feed("BLS Employment","https://www.bls.gov/feed/empsit.rss")
    )
    fun decodeBook(raw:String,format:Format):FreeMarketData.Depth? { return try{
        val root=JSONObject(raw)
        val book=if(format==Format.KRAKEN){
            if(root.getJSONArray("error").length()!=0)return null
            val result=root.getJSONObject("result")
            val keys=result.keys().asSequence().toList()
            if(keys.size!=1)return null
            result.getJSONObject(keys.single())
        }else root
        fun side(k:String):List<FreeMarketData.Level>{
            val a=book.getJSONArray(k)
            return (0 until minOf(a.length(),20)).map{i->
                val r=a.getJSONArray(i)
                FreeMarketData.Level(r.getString(0).toDouble(),r.getString(1).toDouble())
            }
        }
        FreeMarketData.depth(side("bids"),side("asks"))
    }catch(_:Exception){null} }
    /** Preserve individual venue measurements; no fabricated consolidated broker book. */
    fun usable(received:Long,now:Long)=FreeMarketData.fresh(received,now,90_000L)
}
