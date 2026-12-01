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
        val panel=GptPanelPolicy.render(configured,link,SystemClock.elapsedRealtime(),effectiveGate(),allowed,analysis,base)
        return if(statusDetail.isNotBlank())panel.copy(detail=statusDetail.take(180)) else if(analysis==null && effectiveGate() && currentSnapshot(base)==null)panel.copy(detail="GPT: tasdiqlangan tahlil ma’lumoti kutilmoqda") else panel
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
    @Synchronized fun invalidate(){review=null;link=null;analysis=null;lastStatusCheck=null;lastRequested=null;lastSnapshot="";lastAuto=null;statusDetail="";generation++}
    @Volatile var result="GPT: sozlanmagan"
        private set
    private var lastAuto:Long?=null
    private var lastSnapshot=""
    private var lastRequested:GptResearchSnapshot?=null
    @Volatile private var statusDetail=""
    private fun budgetAvailable():Boolean = link?.usage?.let{it.dailyCalls<it.dailyLimit}?:true
    @Synchronized fun bind(context:Context){
        if(ctx!=null)return
        ctx=context.applicationContext
        configured=GptGatewayStore.load(context)!=null
        if(configured)result="GPT: sozlamalar saqlangan"
        scope.launch {
            while(isActive){
                if((automatic || effectiveGate()) && Mt5AccessibilityService.isTurboRunning && budgetAvailable()){
                    val now=SystemClock.elapsedRealtime()
                    val last=lastAuto
                    if(last==null || now-last>=300000L){
                        val s=snapshot()
                        val id=if(s==null) "" else s.symbol+":"+s.source+":"+s.observedAtMs/300000L
                        if(s!=null && id!=lastSnapshot && !lock.isLocked){
                            val version=synchronized(this){generation}
                            lastAuto=now;lastSnapshot=id
                            runAnalysis(s,if(effectiveGate() && s.source!="mt5_screen_visual")version else null)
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
        val symbol=Mt5AccessibilityService.latestSignal?.symbol
        val base=MarketIntelEngine.normalizeBase(symbol)
        if(TurboEngine.brainMode==BrainMode.GPT_STRATEGY){
            return currentSnapshot(base)?:ScreenChartResearch.advisory(symbol)
        }
        return currentSnapshot(base)
    }
    fun manual(){scope.launch{
        val s=snapshot()
        if(s==null){result="GPT: yangi tahlil ma’lumoti yo‘q";statusDetail=result;return@launch}
        val version=synchronized(this){generation}
        runAnalysis(s,if(effectiveGate() && s.source!="mt5_screen_visual")version else null)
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
        if(request && budgetAvailable() && lastRequested!=s && (last==null || now-last>=60000L) && !lock.isLocked){
            lastRequested=s
            lastRequestElapsed=now
            val version=generation
            scope.launch { runAnalysis(s,version) }
        }
        return false
    }
    @Synchronized fun waitReason(base:String):String{
        if(!effectiveGate())return "GPT FILTR OFF"
        if(!budgetAvailable())return "GPT FILTER: API limiti tugagan"
        if(currentSnapshot(base)==null)return "GPT FILTER: tasdiqlangan ma’lumot yo‘q"
        if(lock.isLocked)return "GPT FILTER: tahlil jarayonda"
        val r=review
        if(r!=null && r.snapshot==currentSnapshot(base) && r.assessment!=GptAssessment.REVIEW)return "GPT FILTER: "+r.assessment.name+" — yangi bozor ma’lumoti kutilmoqda"
        return "GPT FILTER: yangi REVIEW kutilmoqda"
    }
    private suspend fun runAnalysis(s:GptResearchSnapshot,version:Long?=null){
        if(!lock.tryLock())return
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            if(c==null){result="GPT: avval sozlamalarni saqlang";return}
            result="GPT: "+s.symbol+" tahlil..."
            statusDetail=result
            var received=false
            val analysisGeneration=synchronized(this){generation}
            val message=GptResearchClient.analyze(c.endpoint,c.token,s){assessment,reason->
                received=true
                synchronized(this){
                    if(generation==analysisGeneration){
                        analysis=GptPanelAnalysis(s.symbol,assessment,reason,SystemClock.elapsedRealtime(),s.source)
                        statusDetail=""
                    }
                }
                if(version!=null)synchronized(this){
                    if(effectiveGate() && generation==version && s.valid(System.currentTimeMillis())){
                        review=GptReview(s,assessment,System.currentTimeMillis())
                    }
                }
            }
            result=s.symbol+" | "+message
            if(!received && synchronized(this){generation==analysisGeneration}){
                statusDetail=if(s.source=="mt5_screen_visual" && message.contains("HTTP 400"))"GPT: grafik tahlili uchun gateway kontrakti yangilanishi kerak" else message
                synchronized(this){if(lastRequested==s)lastRequested=null}
            }
            // Read-only status refresh after each attempt; never another paid request.
            if(synchronized(this){generation==analysisGeneration})refreshStatus(c)
        }finally{lock.unlock()}
    }
}
