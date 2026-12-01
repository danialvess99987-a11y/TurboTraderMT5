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
    @Volatile private var configured=false
    @Volatile private var link:GptLink?=null
    @Volatile private var analysis:GptPanelAnalysis?=null
    @Volatile private var lastStatusCheck:Long?=null
    @Synchronized fun panel(symbol:String?):GptPanelText {
        val base=MarketIntelEngine.normalizeBase(symbol)
        val allowed=effectiveGate() && GptDecisionPolicy.allows(currentSnapshot(base),review,System.currentTimeMillis())
        return GptPanelPolicy.render(configured,link,SystemClock.elapsedRealtime(),effectiveGate(),allowed,analysis,base)
    }
    private fun refreshStatus(c:GptGatewayConfig):String {
        val now=SystemClock.elapsedRealtime()
        lastStatusCheck=now
        val version=synchronized(this){generation}
        var usage:GptUsage?=null
        val text=GptResearchClient.status(c){usage=it}
        synchronized(this){
            if(generation==version)link=GptLink(usage,SystemClock.elapsedRealtime())
        }
        return text
    }
    private suspend fun pollStatus(){
        if(!lock.tryLock())return
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            configured=c!=null
            if(c!=null)refreshStatus(c)
            else link=null
        }finally{lock.unlock()}
    }
    private fun effectiveGate()=gate || TurboEngine.brainMode==BrainMode.GPT_STRATEGY
    fun gateEnabled()=gate
    @Synchronized fun setGate(enabled:Boolean){gate=enabled;review=null;generation++}
    @Synchronized fun invalidate(){review=null;link=null;analysis=null;lastStatusCheck=null;generation++}
    @Volatile var result="GPT: sozlanmagan"
        private set
    private var lastAuto:Long?=null
    private var lastSnapshot=""
    @Synchronized fun bind(context:Context){
        if(ctx!=null)return
        ctx=context.applicationContext
        configured=GptGatewayStore.load(context)!=null
        if(configured)result="GPT: sozlamalar saqlangan"
        scope.launch {
            while(isActive){
                if(automatic && !effectiveGate() && Mt5AccessibilityService.isTurboRunning){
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
                val checked=lastStatusCheck
                if(Mt5AccessibilityService.isTurboRunning && (checked==null || SystemClock.elapsedRealtime()-checked>=60000L))pollStatus()
                delay(15000)
            }
        }
    }
    private fun snapshot():GptResearchSnapshot? {
        val p=MarketIntelEngine.getPickFor(Mt5AccessibilityService.latestSignal?.symbol)
            ?:MarketIntelEngine.getTopPick()?:return null
        return GptResearchSnapshot(p.baseSymbol,p.observedAtMs,p.score,p.atrPct,p.rsi,p.adx,p.superTrendDir,when(p.source){"MT5_HISTORY"->"mt5_history_operator_supplied";"MT5_LIVE_SAMPLED"->"mt5_screen_sampled";else->"public_reference_not_broker"})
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
            configured=c!=null
            result=if(c==null)"GPT: avval sozlamalarni saqlang" else refreshStatus(c)
        }finally{lock.unlock()}
    }}
    fun reset(){automatic=false;configured=false;invalidate();ctx?.let{GptGatewayStore.clear(it)};result="GPT: sozlamalar o‘chirildi"}
    private fun currentSnapshot(base:String):GptResearchSnapshot? {
        val p=MarketIntelEngine.getPickFor(base)?:return null
        return GptResearchSnapshot(p.baseSymbol,p.observedAtMs,p.score,p.atrPct,p.rsi,p.adx,p.superTrendDir,when(p.source){"MT5_HISTORY"->"mt5_history_operator_supplied";"MT5_LIVE_SAMPLED"->"mt5_screen_sampled";else->"public_reference_not_broker"})
            .takeIf{it.valid(System.currentTimeMillis())}
    }
    /** Nonblocking entry veto. Never creates or flips a signal. */
    @Synchronized fun entryAllowed(base:String,tf:String,side:String,request:Boolean=true):Boolean {
        if(!effectiveGate())return true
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
            val analysisGeneration=synchronized(this){generation}
            val message=GptResearchClient.analyze(c.endpoint,c.token,s){assessment,reason->
                synchronized(this){
                    if(generation==analysisGeneration)analysis=GptPanelAnalysis(s.symbol,assessment,reason,SystemClock.elapsedRealtime())
                }
                if(version!=null)synchronized(this){
                    if(effectiveGate() && generation==version && s.valid(System.currentTimeMillis())){
                        review=GptReview(s,assessment,System.currentTimeMillis())
                    }
                }
            }
            result=s.symbol+" | "+message
            // Read-only status refresh after each attempt; never another paid request.
            if(synchronized(this){generation==analysisGeneration})refreshStatus(c)
        }finally{lock.unlock()}
    }
}
