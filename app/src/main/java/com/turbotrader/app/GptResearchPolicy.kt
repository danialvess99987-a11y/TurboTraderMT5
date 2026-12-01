package com.turbotrader.app

/** Advisory research only. No order actions, account identifiers or API keys. */
data class GptResearchSnapshot(
    val symbol:String, val observedAtMs:Long, val score:Int,
    val atrPct:Double, val rsi:Double, val adx:Double, val trend:Int,
    val source:String="public_reference_not_broker"
) {
    fun valid(now:Long):Boolean =
        source in setOf("public_reference_not_broker","mt5_history_operator_supplied","mt5_screen_sampled","mt5_screen_visual") &&
        symbol in setOf("BTCUSD","ETHBTC","XAUUSD","USOIL","XAGUSD","EURUSD","USDJPY","GBPUSD") &&
        observedAtMs>0 && now>=observedAtMs && now-observedAtMs<=360_000L &&
        score in 0..100 && atrPct.isFinite() && atrPct>=0.0 &&
        rsi.isFinite() && rsi in 0.0..100.0 && adx.isFinite() && adx in 0.0..100.0 &&
        trend in -1..1
}
object GptResearchPolicy {
    // In-session anti-repeat guard. Backend must independently enforce spending limits.
    private var previous:Long?=null
    @Synchronized fun reserve(now:Long):Boolean {
        val p=previous
        if(now<0 || (p!=null && (now<p || now-p<GptFastTiming.REQUEST_MS)))return false
        previous=now
        return true
    }
    fun validToken(s:String):Boolean = s.length in 32..128 && !s.startsWith("sk-") &&
        s.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "-_." }
    fun gatewayUrl(raw:String):java.net.URL? = try {
        val u=java.net.URI(raw.trim())
        if(u.scheme!="https" || u.host.isNullOrBlank() || u.userInfo!=null ||
           u.query!=null || u.fragment!=null || u.rawPath!="/v1/analysis" ||
           (u.port!=-1 && u.port!=443)) null else u.toURL()
    } catch(_:Exception){null}
}
