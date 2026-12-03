package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** User-visible search audit, with optional explicit chart-opening mode.
 * Only verified navigation, search, scroll and exact result-row actions.
 * The service owns the shared diagnostic lease through physical OCR drain. */
internal class FusionOandaSourceAuditRunner(
    service: AccessibilityService,
    symbols: List<String>,
    private val stateProvider: () -> FusionState?,
    private val authorized: () -> Boolean,
    private val report: (String) -> Unit,
    private val finished: () -> Unit,
    private val chartProbe: ((FusionScanTarget,FusionState,(FusionAuditChartObservation?)->Unit)->Unit)? = null,
    private val reportDetails: (String)->Unit = {},
    private val quarantined: () -> Unit = {},
    private val recoverAds: Boolean = false,
    private val completed: (List<FusionAuditChartObservation>) -> Unit = {}
) {
    private val handler=Handler(Looper.getMainLooper())
    private val audit=FusionOandaSourceAudit(symbols)
    private val nav=FusionNavigationBrain()
    private val navigator=FusionSemanticNavigationExecutor(service,nav)
    private val input=FusionTvSearchInput(service)
    private val probe=FusionTvOandaRowProbe(service)
    private val scroll=FusionSearchScrollEvidence()
    private val intervals=FusionTvTimeframeSelector(service)
    private val frames=FusionTimeframeAudit(symbols)
    private enum class Phase { NAVIGATE, ENTER, PROBE, WAIT_CHART, SELECT_INTERVAL, WAIT_INTERVAL, READ_CHART }
    private var phase=Phase.NAVIGATE
    private var since=0L
    private var startedAt=0L
    private var actionAt=0L
    private var scrollCount=0
    private var stopped=false
    private var chartPending=false
    private var readSequence=0L
    private var released=false
    private var lastReason=""
    private var adDismissedAt: Long? = null
    private var wakeQueued = false
    private val metrics = FusionEngineMetrics()
    private var unverifiedReads = 0
    private val wake = Runnable {
        wakeQueued = false
        handler.removeCallbacks(tick)
        tick.run()
    }
    private val readDeadline = Runnable {
        if (chartPending) {
            metrics.timeout(FusionEngineMetrics.Stage.DIAGNOSTIC_TOTAL)
            cancel("OCR javobi kechikdi; Android resursi ajratildi")
        }
    }
    private val tick: Runnable = object: Runnable {
        override fun run() {
            if (stopped) return
            try { step() } catch (_: RuntimeException) { cancel("Accessibility xatosi") }
            if (!stopped && phase != Phase.READ_CHART) handler.postDelayed(this,400L)
        }
    }

    fun onTradingViewUpdated() {
        if (stopped || wakeQueued || phase == Phase.READ_CHART) return
        wakeQueued = true
        handler.postDelayed(wake,80L)
    }

    private fun summary() = audit.summary() +
        if (chartProbe != null) "\n" + frames.summary() else ""

    private fun publish(reason: String) {
        val elapsed=(SystemClock.elapsedRealtime()-startedAt).coerceAtLeast(0L)
        reportDetails("Fusion X8 device audit\nmode="+
            (if (chartProbe==null) "SEARCH_ONLY" else "MTF")+
            "\nphase="+phase.name+"\nelapsed_ms="+elapsed+
            "\nstatus="+reason+"\n"+audit.summary()+"\nocr_unverified="+unverifiedReads+"\n"+metrics.summary()+
            if (chartProbe!=null) "\n"+frames.detailedReport() else "")
    }

    fun start() {
        since=SystemClock.elapsedRealtime()
        startedAt=since
        report(summary())
        publish("STARTED")
        handler.post(tick)
    }

    fun cancel(reason: String) {
        if (stopped) return
        stopped=true
        handler.removeCallbacks(tick)
        handler.removeCallbacks(wake)
        handler.removeCallbacks(readDeadline)
        nav.cancel()
        try {
            report(summary()+"\n"+reason)
            publish(reason)
        } finally {
            if (chartPending) quarantined()
            drain()
        }
    }

    private fun drain() {
        if (stopped && !chartPending && !released) {
            released=true
            finished()
        }
    }

    private fun next(symbol: String, result: FusionOandaSourceAudit.Result, now: Long) {
        if (!audit.record(symbol,result)) { cancel("audit target changed"); return }
        if (chartProbe != null) frames.markRemaining(symbol,"grafik/qidiruv dalili yetarli emas")
        report(summary())
        publish("ASSET_RECORDED")
        if (audit.complete) {
            val observations = frames.observations()
            cancel("OANDA audit yakunlandi")
            completed(observations)
            return
        }
        phase=if (chartProbe != null) Phase.NAVIGATE else Phase.ENTER
        since=now; actionAt=0L; scrollCount=0
        scroll.reset(); lastReason=""
    }

    private fun advanceFrame(target: FusionScanTarget, ok: Boolean, reason: String, now: Long,
                             observation: FusionAuditChartObservation? = null) {
        if (!(if (observation == null) frames.record(target,ok,reason)
            else frames.recordObservation(target,observation,now))) { cancel("timeframe target changed"); return }
        report(summary())
        publish("TIMEFRAME_RECORDED")
        if (frames.next(target.baseSymbol) == null) {
            next(target.baseSymbol,if (frames.allMatched(target.baseSymbol))
                FusionOandaSourceAudit.Result.CHART_TEXT_FOUND
                else FusionOandaSourceAudit.Result.CHART_TEXT_UNVERIFIED,now)
        } else {
            phase=Phase.SELECT_INTERVAL; since=now; actionAt=0L
        }
    }

    private fun step() {
        if (!authorized()) { cancel("audit bekor qilindi"); return }
        val symbol=audit.current ?: run { cancel("audit yakunlandi"); return }
        val state=stateProvider()
        val now=SystemClock.elapsedRealtime()
        if (state != null && state.confirmed &&
            (state.reading.app != FusionApp.TRADING_VIEW || state.reading.screen == FusionScreen.ORDER_TICKET)) {
            cancel("TradingView oynasi o‘zgardi")
            return
        }
        val dismissedAt = adDismissedAt
        if (dismissedAt != null) {
            if (now - dismissedAt >= 5_000L) {
                cancel("Reklama yopilgani tasdiqlanmadi")
                return
            }
            if (state?.confirmed != true || state.streakStartedAtMs <= dismissedAt ||
                state.reading.screen !in setOf(FusionScreen.CHART, FusionScreen.WATCHLIST, FusionScreen.SYMBOL_SEARCH)) return
            adDismissedAt = null
            phase = Phase.NAVIGATE
            since = now
            actionAt = 0L
            scrollCount = 0
            scroll.reset()
        } else if (state?.confirmed == true && state.reading.screen == FusionScreen.AD_DIALOG) {
            if (!recoverAds || !navigator.dismissTradingViewAd(state, now)) {
                cancel("Reklamani yopish tugmasi tasdiqlanmadi")
                return
            }
            adDismissedAt = now
            nav.cancel()
            report(summary()+"\nReklama yopilgani tekshirilmoqda")
            return
        }
        val freshSearch=state != null && state.confirmed &&
            state.reading.app==FusionApp.TRADING_VIEW &&
            state.reading.screen==FusionScreen.SYMBOL_SEARCH &&
            now-state.observedAtMs in 0L..1500L
        val freshChart=state != null && state.confirmed &&
            state.reading.app==FusionApp.TRADING_VIEW &&
            state.reading.screen==FusionScreen.CHART && state.reading.symbol==symbol &&
            now-state.observedAtMs in 0L..1500L
        if (now < since) { cancel("clock regressed"); return }
        if (now-since > 12_000L) {
            if (phase == Phase.PROBE && freshSearch) next(symbol,
                FusionOandaSourceAudit.Result.UNVERIFIED,now)
            else if (phase == Phase.WAIT_CHART && state != null &&
                state.confirmed && state.reading.app == FusionApp.TRADING_VIEW &&
                state.reading.screen in setOf(FusionScreen.CHART,FusionScreen.SYMBOL_SEARCH) &&
                now-state.observedAtMs in 0L..1500L)
                next(symbol,FusionOandaSourceAudit.Result.CHART_TEXT_UNVERIFIED,now)
            else if (phase in setOf(Phase.SELECT_INTERVAL,Phase.WAIT_INTERVAL) && freshChart) {
                val target=frames.next(symbol) ?: run { cancel("timeframe missing"); return }
                advanceFrame(target,false,"interval timeout: "+lastReason,now)
            } else cancel("audit timeout: "+phase.name+" "+lastReason)
            return
        }
        if (state == null) return
        when (phase) {
            Phase.NAVIGATE -> {
                if (nav.activeGoal == null) nav.request(FusionNavigationGoal.TV_SYMBOL_SEARCH)
                val d=nav.next(state,now)
                when (d.status) {
                    FusionNavigationStatus.ARRIVED -> { phase=Phase.ENTER; since=now }
                    FusionNavigationStatus.BLOCKED -> cancel(d.reason)
                    else -> d.command?.let {
                        if (navigator.dispatch(it,state) != FusionSemanticNavigationExecutor.Outcome.SENT)
                            cancel("qidiruv navigatsiyasi tasdiqlanmadi")
                    }
                }
            }
            Phase.ENTER -> if (freshSearch) {
                when (input.enter(symbol,state)) {
                    FusionTvSearchInput.Result.SENT, FusionTvSearchInput.Result.ALREADY_SET -> {
                        phase=Phase.PROBE; since=SystemClock.elapsedRealtime(); actionAt=since
                    }
                    FusionTvSearchInput.Result.AMBIGUOUS, FusionTvSearchInput.Result.REJECTED ->
                        cancel("qidiruv maydoni tasdiqlanmadi")
                    else -> Unit
                }
            }
            Phase.PROBE -> if (freshSearch && state.observedAtMs > actionAt && now-actionAt >= 700L) {
                val r=if (chartProbe == null)
                    probe.inspectWithScroll(symbol,state,scrollCount<3,scroll)
                else probe.openVerifiedRow(symbol,state,scrollCount<3,scroll)
                lastReason=r.reason
                if (r.reason=="oanda-scroll-dispatched" || r.reason=="oanda-scroll-rejected") {
                    scrollCount=if (r.reason=="oanda-scroll-rejected") 3 else scrollCount+1
                    actionAt=SystemClock.elapsedRealtime()
                }
                when (r.status) {
                    FusionTvSourceStatus.MATCH -> if (chartProbe == null)
                        next(symbol,FusionOandaSourceAudit.Result.ROW_FOUND,now)
                    else {
                        phase=Phase.WAIT_CHART; since=SystemClock.elapsedRealtime(); actionAt=since
                        report(summary()+"\n"+symbol+": grafik ochilishi kutilmoqda")
                    }
                    FusionTvSourceStatus.AMBIGUOUS_ROWS -> next(symbol,FusionOandaSourceAudit.Result.AMBIGUOUS,now)
                    FusionTvSourceStatus.NOT_ACTIONABLE -> next(symbol,FusionOandaSourceAudit.Result.NOT_ACTIONABLE,now)
                    FusionTvSourceStatus.OANDA_MISSING -> next(symbol,FusionOandaSourceAudit.Result.UNVERIFIED,now)
                    else -> if (r.reason=="oanda-row-click-rejected")
                        next(symbol,FusionOandaSourceAudit.Result.CHART_TEXT_UNVERIFIED,now)
                }
            }
            Phase.WAIT_CHART -> if (freshChart && state.observedAtMs > actionAt) {
                phase=Phase.SELECT_INTERVAL; since=now
            }
            Phase.SELECT_INTERVAL -> if (freshChart) {
                val target=frames.next(symbol) ?: run { cancel("timeframe missing"); return }
                when (intervals.select(target,state)) {
                    FusionTvTimeframeSelector.Result.SENT,
                    FusionTvTimeframeSelector.Result.ALREADY_SELECTED -> {
                        phase=Phase.WAIT_INTERVAL; since=SystemClock.elapsedRealtime()
                        actionAt=since
                        report(summary()+"\n"+symbol+" "+target.timeframe+": OCR kutilmoqda")
                    }
                    FusionTvTimeframeSelector.Result.REJECTED ->
                        advanceFrame(target,false,"interval rad etildi",now)
                    FusionTvTimeframeSelector.Result.AMBIGUOUS -> lastReason="interval ambiguous"
                    FusionTvTimeframeSelector.Result.NOT_READY -> lastReason="interval not ready"
                }
            }
            Phase.WAIT_INTERVAL -> if (freshChart && state.observedAtMs > actionAt &&
                now-actionAt >= 500L) {
                val target=frames.next(symbol) ?: run { cancel("timeframe missing"); return }
                val read=chartProbe ?: run { cancel("chart probe missing"); return }
                phase=Phase.READ_CHART; since=now; chartPending=true
                publish("READ_CHART "+target.baseSymbol+" "+target.timeframe)
                val readId=++readSequence
                val readStartedAt = now
                handler.postDelayed(readDeadline,CHART_READ_TIMEOUT_MS)
                read(target,state) { observation ->
                    if (chartPending && readSequence == readId) {
                        chartPending=false
                        handler.removeCallbacks(readDeadline)
                        try {
                            if (!stopped) {
                                val received=SystemClock.elapsedRealtime()
                                metrics.record(FusionEngineMetrics.Stage.DIAGNOSTIC_TOTAL,readStartedAt,received)
                                if (!authorized()) cancel("audit bekor qilindi")
                                else if (!FusionDiagnosticCompletion(readStartedAt,CHART_READ_TIMEOUT_MS).isAccepting(received)) {
                                    metrics.timeout(FusionEngineMetrics.Stage.DIAGNOSTIC_TOTAL)
                                    cancel("grafik OCR timeout")
                                } else {
                                    if (observation == null) unverifiedReads++
                                    advanceFrame(target,observation != null,
                                        if(observation != null) "OCR mos" else "OCR noaniq",
                                        received,observation)
                                    if (!stopped) onTradingViewUpdated()
                                }
                            }
                        } catch (_: RuntimeException) {
                            cancel("OCR natijasini qayd etishda xato")
                        } finally {
                            drain()
                        }
                    }
                }
            }
            Phase.READ_CHART -> Unit
        }
    }
    companion object { internal const val CHART_READ_TIMEOUT_MS = 4_500L }
}
