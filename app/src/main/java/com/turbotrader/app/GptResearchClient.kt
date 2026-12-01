package com.turbotrader.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/** Explicit one-shot HTTPS gateway. No OpenAI API key, background job or order access. */
object GptResearchClient {
    fun analyze(endpoint:String, sessionToken:String, data:GptResearchSnapshot):String {
        val url=GptResearchPolicy.gatewayUrl(endpoint) ?: return "GPT: HTTPS manzil noto‘g‘ri"
        if(sessionToken.length !in 24..256 || sessionToken.startsWith("sk-") ||
            !sessionToken.all{it.isLetterOrDigit()||it in "-_."})return "GPT: gateway ruxsat tokeni noto‘g‘ri"
        if(!data.valid(System.currentTimeMillis()))return "GPT: yangi ma’lumot yo‘q"
        if(!GptResearchPolicy.reserve(android.os.SystemClock.elapsedRealtime()))return "GPT: kamida 60 soniya tanaffus"
        var connection:HttpsURLConnection?=null
        return try {
            val c=url.openConnection() as HttpsURLConnection
            connection=c
            c.instanceFollowRedirects=false
            c.requestMethod="POST"
            c.connectTimeout=8000
            c.readTimeout=25000
            c.doOutput=true
            c.setRequestProperty("Authorization","Bearer "+sessionToken)
            c.setRequestProperty("Content-Type","application/json")
            c.setRequestProperty("Accept","application/json")
            val body=JSONObject().put("version",1).put("source","public_reference_not_broker")
                .put("symbol",data.symbol).put("observed_at_ms",data.observedAtMs)
                .put("score",data.score).put("atr_pct",data.atrPct).put("rsi",data.rsi)
                .put("adx",data.adx).put("trend",data.trend).toString()
            val bytes=body.toByteArray(StandardCharsets.UTF_8)
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use{it.write(bytes)}
            if(c.responseCode!=HttpURLConnection.HTTP_OK)return "GPT: tahlil olinmadi (HTTP "+c.responseCode+")"
            val out=java.io.ByteArrayOutputStream()
            c.inputStream.use{input->
                val buffer=ByteArray(1024)
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    if(out.size()+n>8192)return "GPT: javob hajmi oshib ketdi"
                    out.write(buffer,0,n)
                }
            }
            val response=JSONObject(out.toString("UTF-8"))
            val status=response.getString("assessment")
            val reason=response.getString("reason")
            if(status !in setOf("INSUFFICIENT","CAUTION","REVIEW") || reason.length !in 1..600)
                return "GPT: javob kontraktga mos emas"
            "GPT tadqiqot: "+status+"\n"+reason+"\nBroker signali yoki savdo buyrug‘i emas."
        } catch(_:Exception) {
            "GPT: aloqa yoki javob xatosi"
        } finally {
            connection?.disconnect()
        }
    }
}
