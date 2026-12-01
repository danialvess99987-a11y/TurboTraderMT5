package com.turbotrader.app
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex

/** Research only. Auto is session-only, off by default, never sends orders. */
object GptAdvisorSession {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lock=Mutex()
    private val statusLock=Mutex()
    private var queued=false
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
        if(!statusLock.tryLock())return
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            configured=c!=null
            if(c!=null)refreshStatus(c)
            else link=null
        }finally{statusLock.unlock()}
    }
    private fun effectiveGate()=gate || TurboEngine.brainMode==BrainMode.GPT_STRATEGY
    fun gateEnabled()=gate
    @Synchronized fun setGate(enabled:Boolean){gate=enabled;review=null;generation++}
    @Synchronized fun invalidate(){review=null;link=null;analysis=null;lastStatusCheck=null;lastRequested=null;lastAuto=null;statusDetail="";generation++}
    @Volatile var result="GPT: sozlanmagan"
        private set
    private var lastAuto:Long?=null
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
                    if(last==null || now-last>=GptFastTiming.AUTO_MS){
                        val s=snapshot()
                        if(s!=null && enqueue(s,automaticRequest=true)){
                            lastAuto=now
                        }
                    }
                }
                val checked=lastStatusCheck
                if(Mt5AccessibilityService.isTurboRunning && (checked==null || SystemClock.elapsedRealtime()-checked>=GptFastTiming.STATUS_MS)){
                    scope.launch { pollStatus() }
                }
                delay(GptFastTiming.LOOP_MS)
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
        enqueue(s,manualRequest=true)
    }}
    fun test(){scope.launch{
        if(!statusLock.tryLock())return@launch
        try{
            val c=ctx?.let{GptGatewayStore.load(it)}
            configured=c!=null
            result=if(c==null)"GPT: avval sozlamalarni saqlang" else refreshStatus(c)
        }finally{statusLock.unlock()}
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
        if(request)enqueue(s)
        return false
    }
    /** One in-flight request; no duplicate paid calls for unchanged CAUTION/INSUFFICIENT. */
    @Synchronized private fun enqueue(s:GptResearchSnapshot,automaticRequest:Boolean=false,manualRequest:Boolean=false):Boolean{
        if(queued || lock.isLocked || !configured || !budgetAvailable())return false
        val now=SystemClock.elapsedRealtime()
        val last=lastRequestElapsed
        if(last!=null && now-last<GptFastTiming.REQUEST_MS)return false
        val same=lastRequested==s
        val r=review
        val refresh=r!=null && r.snapshot==s && r.assessment==GptAssessment.REVIEW &&
            System.currentTimeMillis()-r.receivedAtMs>=GptFastTiming.RENEW_MS
        val visualSame=lastRequested?.let{it.source=="mt5_screen_visual" && s.source==it.source && s.symbol==it.symbol &&
            s.observedAtMs/300000L==it.observedAtMs/300000L}==true
        if(!manualRequest && ((same && !refresh)||visualSame))return false
        val version=generation
        val approve=effectiveGate() && s.source!="mt5_screen_visual"
        queued=true;lastRequested=s;lastRequestElapsed=now
        scope.launch {
            try{
                if(synchronized(this@GptAdvisorSession){generation==version} &&
                    (manualRequest || Mt5AccessibilityService.isTurboRunning)){
                    runAnalysis(s,if(approve)version else null)
                }
            }finally{synchronized(this@GptAdvisorSession){queued=false}}
        }
        return true
    }
    @Synchronized fun waitReason(base:String):String{
        if(!effectiveGate())return "GPT FILTR OFF"
        if(!budgetAvailable())return "GPT FILTER: API limiti tugagan"
        if(currentSnapshot(base)==null)return "GPT FILTER: tasdiqlangan ma’lumot yo‘q"
        if(queued || lock.isLocked)return "GPT FILTER: tahlil jarayonda"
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
            val began=SystemClock.elapsedRealtime()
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
            val duration=SystemClock.elapsedRealtime()-began
            result=s.symbol+" | "+message+" | "+duration+"ms"
            if(!received && synchronized(this){generation==analysisGeneration}){
                statusDetail=if(s.source=="mt5_screen_visual" && message.contains("HTTP 400"))"GPT: grafik tahlili uchun gateway kontrakti yangilanishi kerak" else message
                synchronized(this){if(lastRequested==s)lastRequested=null}
            }
            // Status requests never hold the analysis mutex or delay entry checks.
            if(synchronized(this){generation==analysisGeneration})scope.launch { pollStatus() }
        }finally{lock.unlock()}
    }
}
