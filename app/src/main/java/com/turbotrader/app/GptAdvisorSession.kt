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
    @Volatile private var gate=false
    @Volatile private var review:GptReview?=null
    private var generation=0L
    private var lastRequestElapsed:Long?=null
    fun gateEnabled()=gate
    @Synchronized fun setGate(enabled:Boolean){gate=enabled;review=null;generation++}
    @Synchronized fun invalidate(){review=null;generation++}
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
                if(automatic && !gate && Mt5AccessibilityService.isTurboRunning){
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
    fun reset(){automatic=false;invalidate();ctx?.let{GptGatewayStore.clear(it)};result="GPT: sozlamalar o‘chirildi"}
    private fun currentSnapshot(base:String):GptResearchSnapshot? {
        val p=MarketIntelEngine.getPickFor(base)?:return null
        return GptResearchSnapshot(p.baseSymbol,p.observedAtMs,p.score,p.atrPct,p.rsi,p.adx,p.superTrendDir)
            .takeIf{it.valid(System.currentTimeMillis())}
    }
    /** Nonblocking entry veto. Never creates or flips a signal. */
    @Synchronized fun entryAllowed(base:String,tf:String,side:String,request:Boolean=true):Boolean {
        if(!gate)return true
        if(tf!="M5" || side !in setOf("BUY","SELL"))return false
        val s=currentSnapshot(base)?:return false
        if(GptDecisionPolicy.allows(s,review,System.currentTimeMillis()))return true
        val now=SystemClock.elapsedRealtime()
        val last=lastRequestElapsed
        if(request && (last==null || now-last>=60000L) && !lock.isLocked){
            lastRequestElapsed=now
            val version=generation
            scope.launch { runAnalysis(s,version) }
        }
        return false
    }
    private suspend fun runAnalysis(s:GptResearchSnapshot,version:Long?=null){
        if(!lock.tryLock())return
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            if(c==null){result="GPT: avval sozlamalarni saqlang";return}
            result="GPT: "+s.symbol+" tahlil..."
            val message=GptResearchClient.analyze(c.endpoint,c.token,s){assessment->
                if(version!=null)synchronized(this){
                    if(gate && generation==version && s.valid(System.currentTimeMillis())){
                        review=GptReview(s,assessment,System.currentTimeMillis())
                    }
                }
            }
            result=s.symbol+" | "+message
        }finally{lock.unlock()}
    }
}
