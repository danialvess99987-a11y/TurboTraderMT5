package com.turbotrader.app
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex

/** Research only. Auto is session-only, off by default, never sends orders. */
object GptAdvisorSession {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lock=Mutex()
    @Volatile private var ctx:Context?=null
    @Volatile var automatic=false
    @Volatile var result="GPT: sozlanmagan"
        private set
    private var lastAuto:Long?=null
    private var lastSnapshot=""
    @Synchronized fun bind(context:Context){
        if(ctx!=null)return
        ctx=context.applicationContext
        if(GptGatewayStore.load(context)!=null)result="GPT: sozlamalar saqlangan"
        scope.launch {
            while(isActive){
                if(automatic && Mt5AccessibilityService.isTurboRunning){
                    val now=SystemClock.elapsedRealtime()
                    val last=lastAuto
                    if(last==null || now-last>=300000L){
                        val s=snapshot()
                        val id=if(s==null) "" else s.symbol+":"+s.observedAtMs
                        if(s!=null && id!=lastSnapshot){
                            lastAuto=now;lastSnapshot=id
                            runAnalysis(s)
                        }
                    }
                }
                delay(15000)
            }
        }
    }
    private fun snapshot():GptResearchSnapshot? {
        val p=MarketIntelEngine.getPickFor(Mt5AccessibilityService.latestSignal?.symbol)
            ?:MarketIntelEngine.getTopPick()?:return null
        return GptResearchSnapshot(p.baseSymbol,p.observedAtMs,p.score,p.atrPct,p.rsi,p.adx,p.superTrendDir)
            .takeIf{it.valid(System.currentTimeMillis())}
    }
    fun manual(){scope.launch{
        val s=snapshot()
        if(s==null){result="GPT: yangi reference ma’lumot yo‘q; ulanishni alohida tekshiring";return@launch}
        runAnalysis(s)
    }}
    fun test(){scope.launch{
        if(!lock.tryLock())return@launch
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            result=if(c==null)"GPT: avval sozlamalarni saqlang" else GptResearchClient.status(c)
        }finally{lock.unlock()}
    }}
    fun reset(){automatic=false;ctx?.let{GptGatewayStore.clear(it)};result="GPT: sozlamalar o‘chirildi"}
    private suspend fun runAnalysis(s:GptResearchSnapshot){
        if(!lock.tryLock())return
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            if(c==null){result="GPT: avval sozlamalarni saqlang";return}
            result="GPT: "+s.symbol+" tahlil..."
            result=s.symbol+" | "+GptResearchClient.analyze(c.endpoint,c.token,s)
        }finally{lock.unlock()}
    }
}
