package com.turbotrader.app

import javax.net.ssl.HttpsURLConnection

object BrokerHistoryClient {
    private const val MAX_BYTES=512*1024
    fun pull(cfg:GptGatewayConfig,symbol:String):BrokerHistoryFormat.History?{
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:return null
        val url=GptResearchPolicy.gatewayUrl(cfg.endpoint)?:return null
        if(!GptResearchPolicy.validToken(cfg.token))return null
        var connection:HttpsURLConnection?=null
        return try{
            val c=java.net.URL(url.protocol,url.host,url.port,"/v1/history/"+key).openConnection() as HttpsURLConnection
            connection=c
            c.instanceFollowRedirects=false
            c.connectTimeout=4000;c.readTimeout=12000
            c.setRequestProperty("Authorization","Bearer "+cfg.token)
            if(c.responseCode!=200)return null
            val bytes=c.inputStream.use{stream->
                val out=java.io.ByteArrayOutputStream()
                val buf=ByteArray(8192)
                while(true){val n=stream.read(buf);if(n<0)break;if(out.size()+n>MAX_BYTES)return null;out.write(buf,0,n)}
                out.toByteArray()
            }
            val now=System.currentTimeMillis()
            BrokerHistoryFormat.parse(String(bytes,Charsets.UTF_8),now)
                .takeIf{it.symbol==key && it.bars.size>=20 && now-it.bars.last().timeMs in 300000L..600000L}
        }catch(_:Exception){null}
        finally{connection?.disconnect()}
    }
}
