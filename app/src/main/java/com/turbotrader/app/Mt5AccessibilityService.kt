package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        private val runEpoch=FusionActionEpoch()
        var isTurboRunning: Boolean
            get() = runEpoch.isRunning()
            set(value) {
                val batch=ordersPerSignal
                runEpoch.setRunning(value,batch)
            }
        val sessionOrders: Int get() = runEpoch.batch(ordersPerSignal)
        @Volatile var lastTradeTime = 0L
        var cooldownMs = 15_000L
        @Volatile var ordersPerSignal = 3

        @Volatile var autoCloseEnabled = true
        @Volatile var autoReturnToChart = true
        @Volatile var waitUntilPositionsClosed = true
        @Volatile var autoSwitchAssetEnabled = true
        @Volatile var activeOrderCount = 3
        @Volatile var knownAccountBalance = 0.0

        // Android gesture evidence is not a broker receipt.
        @Volatile var orderGestureSentCount = 0
            private set
        @Volatile var orderGestureCompletedCount = 0
            private set
        @Volatile var orderGestureStatus = "Broker ijrosi hali tasdiqlanmaydi" 
            private set
        @Volatile var tradesExecutedCount = 0
        @Volatile var tpClosedCount = 0
        @Volatile var slClosedCount = 0
        @Volatile var sessionNetPnlUsd = 0.0

        @Volatile var latestSignal: ExnessSignal? = null
        @Volatile var screenContextLabel = "MT5 kutilmoqda"
        @Volatile var screenInsightLine = ""
        @Volatile var liveFloatingPnl = ""
        @Volatile var liveFloatingPnlValue: Double? = null
        @Volatile var lastStatusMsg = "APEX v19.0 QUANT — ▶ START bosing"
        @Volatile var lastScanAliveMs = 0L
        @Volatile var fusionUiStatus = "Fusion X8: ekran tekshiruvi kutilmoqda"
        @Volatile var fusionAuditReport = ""
            private set
        @Volatile var fusionAuditStatus = ""
            private set
        @Volatile var fusionProbeStatus = ""
            private set
        @Volatile var fusionDrainStatus = ""
            private set

        @Volatile var verifiedPositionCount: Int? = null
            private set
    }

    private enum class Mt5Screen {
        OTHER_APP, CHART, SYMBOL_MENU, TRADE, QUOTES, HISTORY, MESSAGES, INDICATORS, ORDER_SCREEN, SIDE_MENU, BULK_MENU, MT5_OTHER
    }
    private enum class CloseDispatch { NOT_SENT, ACCEPTED, UNCERTAIN }
    private enum class CloseStage { IDLE, TO_TRADE, TAP_BULK_DOTS, WAIT_BULK_MENU, VERIFY_CLOSED, VERIFY_MANUALLY, TO_CHART }
    private enum class SwitchStage { IDLE, OPEN_DROPDOWN, FIND_AND_TAP_TARGET, VERIFY_SWITCHED }
    private enum class PillColor { GRAY, BLUE, RED, UNKNOWN }
    private data class PosRow(val sym: String, val pnl: Double, val rect: Rect)
    private data class OcrBox(val text: String, val upper: String, val rect: Rect)
    private data class NodeInfo(val text: String, val upper: String, val rect: Rect)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scannerJob: Job? = null
    private val captureLease = FusionCaptureLease()
    private val engineMetrics = FusionEngineMetrics()
    private var orderBurstInProgress = false
    private val orderGestureInFlight=AtomicBoolean(false)
    private var lastMetricsLogMs = 0L
    @Volatile private var consecutiveCaptureFailures = 0
    @Volatile private var currentScreen = Mt5Screen.OTHER_APP
    @Volatile private var needXRayNextScan = false
    @Volatile private var positionsLockedInMemory = false
    @Volatile private var positionLockUntilMs = 0L
    @Volatile private var xrayHoldUntilMs = 0L
    private var noPositionScansCount = 0

    private var openSignalStreak = 0
    private var lastOpenSignalAction = ""

    private var switchStage = SwitchStage.IDLE
    private var targetSwitchBase = ""
    private var targetSwitchLabel = ""
    private var switchStartedAt = 0L
    private var switchRetries = 0
    private var switchScrollCount = 0
    private var lastSwitchTime = 0L
    private var lastSwitchAttemptTime = 0L
    private var lastBotSwitchCompletedAt = 0L
    private var manualHoldUntilMs = 0L
    private var lastObservedChartSym = ""
    private var lastObservedChartTf = "M5"
    private var lastObservedChartPrice = 0.0
    private var lastSymRect: Rect? = null
    private val unavailableBases = ConcurrentHashMap<String, Long>()

    @Volatile private var recognizer: TextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val uiHandler = Handler(Looper.getMainLooper())

    private var closeStage = CloseStage.IDLE
    private var closeEpoch = -1L
    private var closeStartedAt = 0L
    private var closeRetries = 0
    private var closeReason = ""
    private var closePnl = 0.0
    private var lastPositionsMenuAttemptAtMs: Long? = null
    private var lastTradeProbeAtMs: Long? = null
    private var returnFromProbe = false
    private var unresolvedClose = false

    private val decRegex = Regex("""\d{1,7}[.,]\d{1,8}""")
    private val intRegex = Regex("""(?<!\d)\d{4,8}(?!\d)""")
    private val lotRegex = Regex("""(?:^|\s)(\d{1,2}(?:[.,]\d{1,2})?)(?:\s|$)""")
    private val signedPnlRegex = Regex("""([+-]?\d{1,6}\.\d{2})""")
    private val chartPnlRegex = Regex("""(?:BUY|SELL)\s+\d+(?:[.,]\d+)?\s*,\s*([+-−–]?\s*\d+[.,]\d{2})\s*USD""", RegexOption.IGNORE_CASE)
    private val positionScrollActions = setOf(
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id
    )
    private val posRowRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\s*,\s*(BUY|SELL)\b""", RegexOption.IGNORE_CASE)
    private val pureSymRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b""")
    private val symTfRegex = Regex("""\b([A-Za-z0-9]{5,11})\b(?:\s*[,.\-•v▼]?\s*(M1|M5|M15|M30|H1|H4|D1)\b)?""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        unresolvedClose = closeJournal().getBoolean("unresolved_bulk_close", false)
        // Service reconnection must not overwrite owner runtime settings.
        MarketIntelEngine.bindNetworkMonitor(applicationContext)
        MarketIntelEngine.start()
        lastStatusMsg = "APEX v19.0 QUANT — ▶ START bosing"
        startScannerLoop()
    }

    fun onNetworkRestored() {
        if (captureLease.expire(android.os.SystemClock.elapsedRealtime(),1_500L)) {
            engineMetrics.timeout(FusionEngineMetrics.Stage.LEGACY_TOTAL)
        }
        openSignalStreak = 0
        if (isTurboRunning) {
            lastStatusMsg = "✅ Internet qayta ulandi — tahlil davom etmoqda!"
        }
    }

    private fun startScannerLoop() {
        scannerJob?.cancel()
        scannerJob = serviceScope.launch(Dispatchers.Main) {
            while (isActive) {
                val now = android.os.SystemClock.elapsedRealtime()
                expireStartMt5Evidence(now)
                if (isTurboRunning) captureLease.endDiagnosticMode()
                if (captureLease.expire(now,3_500L)) {
                    engineMetrics.timeout(FusionEngineMetrics.Stage.LEGACY_TOTAL)
                    if (closeStage == CloseStage.IDLE && switchStage == SwitchStage.IDLE) {
                        FloatingOverlayService.setXRayMode(false)
                    }
                    if (++consecutiveCaptureFailures >= 4) {
                        recreateRecognizer()
                        consecutiveCaptureFailures = 0
                    }
                }

                try {
                    captureScreen()
                } catch (_: Exception) {
                    // A failed loop iteration does not release another capture.
                }

                val metricsNow = android.os.SystemClock.elapsedRealtime()
                if (metricsNow - lastMetricsLogMs >= 10_000L) {
                    lastMetricsLogMs = metricsNow
                    android.util.Log.i("FusionX8Timing", engineMetrics.summary())
                }
                val busy = isTurboRunning && (closeStage != CloseStage.IDLE || switchStage != SwitchStage.IDLE)
                delay(if (busy) 650L else 900L)
            }
        }
    }

    private fun recreateRecognizer() {
        try { recognizer.close() } catch (_: Exception) {}
        recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    // Fusion X8: read-only UI intelligence. Existing trade execution is untouched.
    private val fusionObserver by lazy {
        FusionAccessibilityObserver(this) { state ->
            fusionUiStatus = state.reading.app.name + " / " + state.reading.screen.name +
                (if (state.confirmed) " [ANIQLANDI]" else " [TEKSHIRILMOQDA]")
        }
    }
    // Explicit read-only diagnostic entry point. No automatic activation,
    // no legacy order execution or owner settings are changed.
    private val fusionCapture by lazy { FusionWindowCapture(this) }
    private var fusionDiagnostic: FusionVerifiedScanPipeline? = null
    private var fusionDiagnosticSymbols: Set<String> = emptySet()
    private var fusionDiagnosticBusy = false
    private var fusionDiagnosticGeneration = 0L
    private var fusionDiagnosticRecognizer: TextRecognizer? = null
    private var inspectionRunner: FusionInspectionDiagnosticRunner? = null
    private var fusionProbeCancel: (() -> Unit)? = null
    private var sourceAudit: FusionOandaSourceAuditRunner? = null
    internal fun isFusionSourceAuditRunning() = sourceAudit != null
    private var startLaunch: Job? = null
    private var startOwnsSourceAudit = false
    private var startMt5Evidence: FusionStartMt5Evidence? = null
    private val startMt5Navigation = FusionNavigationBrain()
    private val startMt5Navigator by lazy { FusionSemanticNavigationExecutor(this, startMt5Navigation) }
    private enum class StartSymbolStep { CHART, DROPDOWN, VERIFY_CHART }
    private var startSymbolStep = StartSymbolStep.CHART
    internal fun isStartPreflightRunning() = startLaunch != null || startOwnsSourceAudit || startMt5Evidence != null

    internal fun cancelStartPreflight() {
        startLaunch?.let {
            it.cancel()
            startLaunch = null
            fusionAuditStatus = "START to‘xtatildi"
        }
        if (startOwnsSourceAudit) sourceAudit?.cancel("START tahlili to‘xtatildi")
        if (startMt5Evidence != null) {
            startMt5Evidence = null
            startMt5Navigation.cancel()
            fusionAuditStatus += "\nSTART kotirovka tekshiruvi to‘xtatildi"
        }
    }

    internal fun startOandaPreflight(): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        if (unresolvedClose || orderGestureInFlight.get() || orderBurstInProgress) {
            fusionAuditStatus = "Avval MT5’da oxirgi buyruq natijasini tekshiring"
            return false
        }
        if (isStartPreflightRunning() || sourceAudit != null) return false
        if (isTurboRunning || fusionDiagnosticBusy || fusionCycle != null ||
            inspectionRunner != null || fusionProbeCancel != null) {
            fusionAuditStatus = "START: ekran tekshiruvi band"
            return false
        }
        fusionAuditReport = ""
        fusionAuditStatus = "START: TradingView ochilishi kutilmoqda"
        val startedAt = android.os.SystemClock.elapsedRealtime()
        if (!isTradingViewForeground()) {
            try {
                val intent = packageManager.getLaunchIntentForPackage(FusionStartRouting.TRADING_VIEW)
                if (intent == null) {
                    fusionAuditStatus = "START: TradingView ilovasi topilmadi"
                    return false
                }
                startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: RuntimeException) {
                fusionAuditStatus = "START: TradingView ochilmadi"
                return false
            }
        }
        startLaunch = serviceScope.launch(Dispatchers.Main) {
            try {
                val ready = withTimeoutOrNull(12_000L) {
                    var readyToScan = false
                    while (!readyToScan) {
                        fusionObserver.refreshForeground()
                        val state = fusionObserver.latest
                        readyToScan = isTradingViewForeground() && state?.confirmed == true &&
                            state.reading.screen in setOf(FusionScreen.CHART, FusionScreen.WATCHLIST,
                                FusionScreen.SYMBOL_SEARCH, FusionScreen.AD_DIALOG)
                        if (!readyToScan) delay(250L)
                    }
                    true
                } == true
                if (!ready) {
                    fusionAuditStatus = "START: TradingView grafik yoki kuzatuv ro‘yxati tasdiqlanmadi"
                    return@launch
                }
                // No new legacy screenshots start while the startup job owns the entry point.
                // The pre-existing request keeps its lease until the callback or watchdog.
                if (withTimeoutOrNull(4_000L) {
                        while (!captureLease.beginDiagnosticMode()) delay(100L)
                        true
                    } != true) {
                    fusionAuditStatus = "START: ekran resursi band"
                    return@launch
                }
                captureLease.endDiagnosticMode()
                startLaunch = null
                beginFusionSourceAudit(openCharts = true, startRequestedAt = startedAt)
            } finally {
                if (startLaunch === coroutineContext[Job]) startLaunch = null
            }
        }
        return true
    }

    private fun isTradingViewForeground() =
        rootInActiveWindow?.packageName?.toString() == FusionStartRouting.TRADING_VIEW

    /** Explicit X8 search-result audit, separate from indicator/trade pipeline. */
    internal fun toggleFusionSourceAudit(openCharts: Boolean = false): Boolean =
        beginFusionSourceAudit(openCharts)

    private fun beginFusionSourceAudit(
        openCharts: Boolean,
        startRequestedAt: Long? = null,
        refreshSymbol: String? = null,
        previousObservations: List<FusionAuditChartObservation> = emptyList()
    ): Boolean {
        val fromStart = startRequestedAt != null
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        sourceAudit?.let { it.cancel("foydalanuvchi to'xtatdi"); return true }
        if (startLaunch != null || startMt5Evidence != null) {
            fusionAuditStatus += "\nSTART jarayoni band"
            return false
        }
        if (isTurboRunning || fusionDiagnosticBusy || fusionCycle != null ||
            inspectionRunner != null || fusionProbeCancel != null) {
            fusionAuditStatus = fusionDrainStatus.ifEmpty { "X8: savdo to'xtatilgan va xizmat bo'sh bo'lishi kerak" }
            return false
        }
        val startMapping = if (fromStart) {
            FusionBrokerMapping.startMapping(FusionBrokerAliasSettings.load(this)) ?: run {
                fusionAuditStatus = "START: MT5 broker tickerlarini sozlamada tekshiring"
                return false
            }
        } else emptyMap()
        if (fromStart && !isTradingViewForeground()) {
            fusionAuditStatus = "START: TradingView oynasi faol emas"
            return false
        }
        fusionObserver.refreshForeground()
        val state = fusionObserver.latest
        if (state == null || !state.confirmed || state.reading.app != FusionApp.TRADING_VIEW ||
            (state.reading.screen !in setOf(FusionScreen.CHART, FusionScreen.WATCHLIST, FusionScreen.SYMBOL_SEARCH) &&
                !(fromStart && state.reading.screen == FusionScreen.AD_DIALOG))) {
            fusionAuditStatus = "X8: TradingView grafik yoki watchlistni oching, qayta bosing"
            return false
        }
        if (!captureLease.beginDiagnosticMode()) {
            fusionAuditStatus = "X8: ekran resursi band, qayta bosing"
            return false
        }
        val token = captureLease.begin(android.os.SystemClock.elapsedRealtime(),
            FusionCaptureLease.Owner.DIAGNOSTIC)
        if (token == null) { captureLease.endDiagnosticMode(); return false }
        fusionDiagnosticBusy = true
        val chartReader = if (openCharts) try {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } catch (_: RuntimeException) {
            captureLease.finish(token); captureLease.endDiagnosticMode()
            fusionDiagnosticBusy = false
            fusionAuditStatus = "X8: OCR recognizer yaratilmadi"
            return false
        } else null
        val chartProbe = chartReader?.let { reader ->
            val refresh: (() -> FusionState?)? = if (fromStart) {
                { fusionObserver.refreshForeground(); fusionObserver.latest }
            } else null
            FusionOandaChartTextReader(this, fusionCapture, reader, refresh) {
                captureLease.isCurrent(token) && !isTurboRunning && (!fromStart || isTradingViewForeground())
            }
        }
        val startedAt = startRequestedAt ?: android.os.SystemClock.elapsedRealtime()
        var isolatedRead = false
        val runner = FusionOandaSourceAuditRunner(this,
            refreshSymbol?.let(::listOf) ?: FusionScreenClassifier.DEFAULT_SYMBOLS.toList(),
            stateProvider = { fusionObserver.refreshForeground(); fusionObserver.latest },
            authorized = { captureLease.isCurrent(token) && !isTurboRunning && (!fromStart || isTradingViewForeground()) },
            report = { fusionAuditStatus = if (fromStart) "OANDA START — kuzatuv\n$it" else it },
            finished = {
                try { chartReader?.close() } catch (_: RuntimeException) {}
                if (isolatedRead) {
                    fusionDiagnosticBusy = false
                    fusionAuditStatus += "\nOCR resursi bo‘shadi"
                    fusionDrainStatus = ""
                } else if (captureLease.finish(token)) {
                    captureLease.endDiagnosticMode()
                    fusionDiagnosticBusy = false
                }
                sourceAudit = null
                startOwnsSourceAudit = false
            },
            recoverAds = fromStart,
            chartProbe = chartProbe?.let { reader ->
                { target, prior, done -> reader.read(target,prior,done) }
            },
            reportDetails = { fusionAuditReport = it },
            quarantined = {
                // Reject the late frame and allow legacy MT5 monitoring again.
                // Keep all diagnostics blocked until the separate OCR resource drains.
                isolatedRead = true
                captureLease.finish(token)
                captureLease.endDiagnosticMode()
                sourceAudit = null
                startOwnsSourceAudit = false
                fusionAuditStatus += "\nOCR resursi javobi kutilmoqda"
                fusionDrainStatus = "OANDA OCR hali Android javobini kutmoqda"
            },
            completed = { observations ->
                if (fromStart && isTradingViewForeground()) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val candidates = if (refreshSymbol == null) observations else
                        FusionOandaSignals.replaceAssetFrames(previousObservations, refreshSymbol, observations)
                    val signal = FusionOandaSignals.rank(candidates, startMapping, now).firstOrNull()
                    if (refreshSymbol == null) {
                        val preferred = FusionOandaSignals.rankForRefresh(candidates, startMapping, now).firstOrNull()
                        if (preferred != null && preferred.baseSymbol != signal?.baseSymbol &&
                            beginFusionSourceAudit(true, startedAt, preferred.baseSymbol, candidates)) {
                            fusionAuditStatus += "\n${preferred.baseSymbol}: tanlangan grafik qayta o‘qilmoqda"
                            return@FusionOandaSourceAuditRunner
                        }
                    }
                    if (signal == null) {
                        fusionAuditStatus += "\nM1/M5/M15 bo‘yicha mos va dolzarb OANDA signali topilmadi"
                        fusionAuditReport += "\ntrade_signal=UNVERIFIED"
                        return@FusionOandaSourceAuditRunner
                    }
                    startMt5Evidence = FusionStartMt5Evidence(startedAt, now, candidates,
                        brokerMapping = startMapping, signal = signal)
                    startSymbolStep = StartSymbolStep.CHART
                    startMt5Navigation.request(FusionNavigationGoal.MT5_CHART)
                    fusionAuditStatus += "\nOANDA ${signal.baseSymbol} ${signal.side} | MT5 ${signal.brokerSymbol} tekshirilmoqda"
                    fusionAuditReport += "\noanda_setup=${signal.side} symbol=${signal.baseSymbol} score=${signal.trendScore}"
                    openMt5ForQuoteCheck()
                }
            })
        sourceAudit = runner
        startOwnsSourceAudit = fromStart
        runner.start()
        return true
    }

    private fun expireStartMt5Evidence(nowMs: Long) {
        if (startMt5Evidence?.expired(nowMs) != true) return
        startMt5Evidence = null
        startMt5Navigation.cancel()
        engineMetrics.timeout(FusionEngineMetrics.Stage.START_TO_MT5_QUOTE)
        fusionAuditStatus += "\nMT5 kotirovkasi belgilangan vaqtda tasdiqlanmadi"
        fusionAuditReport += "\nmt5_quote=UNVERIFIED"
    }

    private fun openMt5ForQuoteCheck() {
        try {
            val intent = packageManager.getLaunchIntentForPackage("net.metaquotes.metatrader5")
                ?: throw IllegalStateException()
            startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            fusionAuditStatus += "\nKotirovkani tekshirish uchun MT5 grafikni oching"
        }
    }

    private fun advanceStartMt5Navigation() {
        if (startMt5Navigation.activeGoal == null) return
        if (rootInActiveWindow?.packageName?.toString() != "net.metaquotes.metatrader5") return
        fusionObserver.refreshForeground()
        val state = fusionObserver.latest ?: return
        val decision = startMt5Navigation.next(state, android.os.SystemClock.elapsedRealtime())
        if (decision.status == FusionNavigationStatus.BLOCKED ||
            decision.command?.let { startMt5Navigator.dispatch(it, state) !=
                FusionSemanticNavigationExecutor.Outcome.SENT } == true) {
            startMt5Navigation.cancel()
            fusionAuditStatus += "\nMT5 grafik yorlig‘i tasdiqlanmadi"
        }
    }

    /** Explicit user-triggered observation only; never sends a gesture or order.
     * Reports strict OCR text candidates, not calibrated chart/candle evidence. */
    internal fun probeFusionChartText(): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        if (isTurboRunning || fusionDiagnosticBusy || fusionCycle != null ||
            inspectionRunner != null || fusionProbeCancel != null) {
            fusionProbeStatus = "OCR sinovi: savdo to'xtatilgan va xizmat bo'sh bo'lishi kerak"
            return false
        }
        fusionObserver.refreshForeground()
        val prior = fusionObserver.latest
        val symbol = prior?.reading?.symbol
        if (prior == null || !prior.confirmed || prior.reading.app != FusionApp.TRADING_VIEW ||
            prior.reading.screen != FusionScreen.CHART || symbol == null) {
            fusionProbeStatus = "OCR sinovi: TradingView OANDA grafigini oching, qayta bosing"
            return false
        }
        if (!captureLease.beginDiagnosticMode()) {
            fusionProbeStatus = "OCR sinovi: ekran resursi band, qayta bosing"
            return false
        }
        val token = captureLease.begin(android.os.SystemClock.elapsedRealtime(),
            FusionCaptureLease.Owner.DIAGNOSTIC)
        if (token == null) { captureLease.endDiagnosticMode(); return false }
        fusionDiagnosticBusy = true
        fusionProbeStatus = "OCR sinovi: oyna o'qilmoqda..."
        val reader = try { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
            catch (_: RuntimeException) {
                captureLease.finish(token); captureLease.endDiagnosticMode()
                fusionDiagnosticBusy = false
                fusionProbeStatus = "OCR sinovi: recognizer yaratilmadi"
                return false
            }
        val completion = FusionDiagnosticCompletion(token.startedAtMs,5000L)
        fun allowed() = captureLease.isCurrent(token) && !isTurboRunning &&
            completion.isAccepting(android.os.SystemClock.elapsedRealtime())
        val watchdog = Runnable {
            if (captureLease.isCurrent(token) && completion.timeout()) {
                fusionProbeStatus = "OCR sinovi: timeout"
                fusionDrainStatus = "OCR resursi bo'shashi kutilmoqda"
            }
        }
        fusionProbeCancel = {
            if (completion.timeout()) fusionProbeStatus = "OCR sinovi: bekor qilindi"
        }
        uiHandler.postDelayed(watchdog,5000L)
        fun finish(message: String) {
            val accepted = allowed()
            val notify = completion.drained()
            uiHandler.removeCallbacks(watchdog)
            try { reader.close() } catch (_: RuntimeException) {}
            fusionProbeCancel = null
            if (captureLease.finish(token)) {
                captureLease.endDiagnosticMode()
                fusionDiagnosticBusy = false
                fusionDrainStatus = ""
                if (notify) fusionProbeStatus = if (accepted) message else "OCR sinovi: eskirgan yoki bekor qilingan"
            }
        }
        fusionCapture.capture("com.tradingview.tradingviewapp") { result ->
            if (result !is FusionWindowCapture.Result.Image) {
                finish("OCR sinovi: " + (result as FusionWindowCapture.Result.Failure).cause.name)
                return@capture
            }
            val bitmap = result.bitmap
            if (!allowed()) { bitmap.recycle(); finish("OCR sinovi: bekor qilindi"); return@capture }
            try {
                reader.process(InputImage.fromBitmap(bitmap,0)).addOnCompleteListener(mainExecutor) { task ->
                    var report = "OCR sinovi: tasdiqlanmadi"
                    try {
                        val now = android.os.SystemClock.elapsedRealtime()
                        val root = rootInActiveWindow
                        if (allowed() && task.isSuccessful &&
                            root != null && root.packageName?.toString() == result.packageName &&
                            root.windowId == result.windowId &&
                            fusionCapture.frameRegistry.matchesCapture(FusionCapturedFrame(result.frameId,
                                result.packageName,result.windowId,result.capturedAtMs),now) &&
                            now-result.capturedAtMs in 0L..1500L) {
                            val lines = task.result.textBlocks.flatMap { it.lines }.map { it.text }
                            val candidate = FusionChartTextProbe.read(symbol,lines)
                            report = if (candidate == null) "OCR sinovi: OANDA sarlavhasi/timeframe tasdiqlanmadi"
                            else if (FusionSameFrameUiEvidence.confirm(prior,
                                    FusionEvidence(result.packageName,lines),
                                    FusionScanTarget(symbol,candidate.header.timeframe),result.frameId,
                                    result.capturedAtMs,now,setOf(symbol)) == null)
                                "OCR sinovi: grafik kadri tasdiqlanmadi"
                            else candidate.summary()
                        }
                    } catch (_: RuntimeException) {
                        report = "OCR sinovi: o'qish xatosi"
                    } finally {
                        bitmap.recycle()
                        finish(report)
                    }
                }
            } catch (_: RuntimeException) { bitmap.recycle(); finish("OCR sinovi: ML Kit xatosi") }
        }
        return true
    }

    /** Explicit read-only service entry. Requires a calibrated visual measurement
     * provider; does not start live trading or guess inspection mode. */
    internal fun startFusionInspectionDiagnostic(
        target: FusionScanTarget, header: FusionScreenRect, ohlc: FusionScreenRect,
        measure: (Bitmap) -> FusionInspectionVisualMeasurement?,
        ownOverlayClear: () -> Boolean?,
        callback: (FusionInspectedOhlc?, String) -> Unit
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || isTurboRunning ||
            fusionDiagnosticBusy || fusionCycle != null || inspectionRunner != null ||
            !header.valid || !ohlc.valid) return false
        if (!captureLease.beginDiagnosticMode()) return false
        val token = captureLease.begin(android.os.SystemClock.elapsedRealtime(),
            FusionCaptureLease.Owner.DIAGNOSTIC)
        if (token == null) { captureLease.endDiagnosticMode(); return false }
        fusionDiagnosticBusy = true
        fusionCapture.frameRegistry.invalidateAll()
        val reader = try { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
            catch (_: RuntimeException) {
                captureLease.finish(token); captureLease.endDiagnosticMode()
                fusionDiagnosticBusy = false
                return false
            }
        val runner = FusionInspectionDiagnosticRunner(this,fusionCapture,reader,target,
            header,ohlc,measure,ownOverlayClear,
            previousUi = { fusionObserver.refreshForeground(); fusionObserver.latest },
            authorized = { captureLease.isCurrent(token) && !isTurboRunning },
            status = { fusionDrainStatus = it },
            onResult = callback,
            onDrained = {
                try { reader.close() } catch (_: RuntimeException) {}
                if (captureLease.finish(token)) {
                    captureLease.endDiagnosticMode()
                    fusionDiagnosticBusy = false
                    fusionDrainStatus = ""
                }
                inspectionRunner = null
            })
        inspectionRunner = runner
        runner.start()
        return true
    }

    internal fun stopFusionInspectionDiagnostic() {
        if (Looper.myLooper() == Looper.getMainLooper())
            inspectionRunner?.cancel("inspection-cancelled")
    }

    internal fun beginFusionDiagnostic(symbols: List<String>,
                                       brokerMapping: Map<String,String>): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() ||
            isTurboRunning || fusionDiagnosticBusy || symbols.none { it.isNotBlank() }) return false
        if (!captureLease.beginDiagnosticMode()) return false
        fusionDiagnosticGeneration++
        fusionDiagnosticNavigation.cancel()
        fusionCapture.frameRegistry.invalidateAll()
        fusionDiagnosticSymbols = symbols.map { it.trim().uppercase(Locale.US) }.filter { it.isNotBlank() }.toSet()
        fusionDiagnostic = FusionVerifiedScanPipeline(symbols,fusionCapture.frameRegistry,brokerMapping)
        return true
    }

    internal fun endFusionDiagnostic() {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        fusionDiagnosticGeneration++
        fusionDiagnosticNavigation.cancel()
        fusionDiagnostic?.pause()
        fusionDiagnostic = null
        fusionCapture.frameRegistry.invalidateAll()
        captureLease.endDiagnosticMode()
    }

    internal fun fusionDiagnosticProgress(): FusionScanProgress? = fusionDiagnostic?.progress()

    private val fusionDiagnosticNavigation = FusionNavigationBrain()
    private val fusionDiagnosticNavigator by lazy {
        FusionSemanticNavigationExecutor(this,fusionDiagnosticNavigation)
    }

    /** One verified navigation step per invocation; a dispatched action must
     * complete its state transition before the next action is allowed. */
    internal fun navigateFusionDiagnosticSearch(): FusionNavigationResult {
        fun fail(reason: String) = FusionNavigationResult(FusionNavigationStatus.BLOCKED,reason)
        if (Looper.myLooper() != Looper.getMainLooper() ||
            isTurboRunning || fusionDiagnosticBusy || fusionDiagnostic?.current() == null)
            return fail("diagnostic-not-ready")
        val state = fusionObserver.latest ?: return fail("no-screen-evidence")
        if (fusionDiagnosticNavigation.activeGoal == null)
            fusionDiagnosticNavigation.request(FusionNavigationGoal.TV_SYMBOL_SEARCH)
        val decision = fusionDiagnosticNavigation.next(state,android.os.SystemClock.elapsedRealtime())
        val command = decision.command ?: return decision
        val outcome = fusionDiagnosticNavigator.dispatch(command,state)
        return if (outcome == FusionSemanticNavigationExecutor.Outcome.SENT)
            FusionNavigationResult(FusionNavigationStatus.WAITING_FOR_TRANSITION,"search-navigation-dispatched")
        else fail(outcome.name)
    }

    internal fun enterFusionDiagnosticSymbol(): FusionTvSearchInput.Result {
        if (Looper.myLooper() != Looper.getMainLooper() ||
            isTurboRunning || fusionDiagnosticBusy ||
            fusionDiagnosticNavigation.activeGoal != null) return FusionTvSearchInput.Result.NOT_READY
        val target = fusionDiagnostic?.current() ?: return FusionTvSearchInput.Result.NOT_READY
        val state = fusionObserver.latest ?: return FusionTvSearchInput.Result.NOT_READY
        return FusionTvSearchInput(this).enter(target.baseSymbol,state)
    }

    /** Navigate only the current diagnostic target in TradingView.
     * The later chart capture must independently confirm source and timeframe. */
    internal fun openFusionDiagnosticOandaRow(allowScroll: Boolean = false,
                                              scrollEvidence: FusionSearchScrollEvidence? = null): FusionTvSourceSelection {
        fun failure(reason: String) = FusionTvSourceSelection(
            FusionTvSourceStatus.PROBE_FAILED,null,reason)
        if (Looper.myLooper() != Looper.getMainLooper() ||
            isTurboRunning || fusionDiagnosticBusy) return failure("diagnostic-navigation-not-ready")
        val target = fusionDiagnostic?.current() ?: return failure("no-current-scan-target")
        val state = fusionObserver.latest ?: return failure("no-confirmed-search-state")
        return FusionTvOandaRowProbe(this).openVerifiedRow(target.baseSymbol,state,allowScroll,scrollEvidence)
    }

    /** Select the current scan target's interval. The next OCR capture,
     * not the click result, proves the actual interval. */
    internal fun selectFusionDiagnosticTimeframe(): FusionTvTimeframeSelector.Result {
        if (Looper.myLooper() != Looper.getMainLooper() ||
            isTurboRunning || fusionDiagnosticBusy ||
            fusionDiagnosticNavigation.activeGoal != null)
            return FusionTvTimeframeSelector.Result.NOT_READY
        val target = fusionDiagnostic?.current() ?: return FusionTvTimeframeSelector.Result.NOT_READY
        val state = fusionObserver.latest ?: return FusionTvTimeframeSelector.Result.NOT_READY
        return FusionTvTimeframeSelector(this).select(target,state)
    }

    /** Explicitly calibrated bitmap-local ROIs; no guessed phone coordinates. */
    internal fun readFusionDiagnostic(header: FusionScreenRect, legend: FusionScreenRect,
                                     periods: FusionIndicatorPeriods, callback: (Boolean) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper() || isTurboRunning ||
            fusionDiagnosticBusy) { callback(false); return }
        val pipeline = fusionDiagnostic ?: run { callback(false); return }
        val prior = fusionObserver.latest ?: run { callback(false); return }
        val generation = fusionDiagnosticGeneration
        val symbols = fusionDiagnosticSymbols
        val lease = captureLease.begin(android.os.SystemClock.elapsedRealtime(),
            FusionCaptureLease.Owner.DIAGNOSTIC) ?: run { callback(false); return }
        fusionDiagnosticBusy = true
        val deadlineMs = 5_000L
        val completion = FusionDiagnosticCompletion(lease.startedAtMs, deadlineMs)
        fun canAccept(): Boolean = completion.isAccepting(android.os.SystemClock.elapsedRealtime()) &&
            captureLease.isCurrent(lease) && generation == fusionDiagnosticGeneration &&
            !isTurboRunning
        // The deadline reports failure, but never recycles an image still used
        // by ML Kit or pretends that a physical operation has completed.
        val watchdog = Runnable {
            if (captureLease.isCurrent(lease) && completion.timeout()) {
                engineMetrics.timeout(FusionEngineMetrics.Stage.DIAGNOSTIC_TOTAL)
                captureLease.endDiagnosticMode()
                fusionDrainStatus = "OCR timeout — resurs bo'shashi kutilmoqda"
                callback(false)
            }
        }
        uiHandler.postDelayed(watchdog, deadlineMs)
        fun finish(ok: Boolean) {
            val accepted = ok && canAccept()
            val notify = completion.drained()
            uiHandler.removeCallbacks(watchdog)
            if (!captureLease.finish(lease)) return
            engineMetrics.record(FusionEngineMetrics.Stage.DIAGNOSTIC_DRAIN,
                lease.startedAtMs, android.os.SystemClock.elapsedRealtime())
            if (accepted) engineMetrics.record(FusionEngineMetrics.Stage.DIAGNOSTIC_TOTAL,
                lease.startedAtMs, android.os.SystemClock.elapsedRealtime())
            fusionDiagnosticBusy = false
            fusionDrainStatus = ""
            if (notify) callback(accepted)
        }
        fusionCapture.capture("com.tradingview.tradingviewapp") { result ->
            if (result !is FusionWindowCapture.Result.Image) { finish(false); return@capture }
            try {
                if (!canAccept()) {
                    finish(false)
                } else {
                    val reader = fusionDiagnosticRecognizer ?: TextRecognition.getClient(
                        TextRecognizerOptions.DEFAULT_OPTIONS).also { fusionDiagnosticRecognizer = it }
                    FusionChartOcrCoordinator(reader,mainExecutor,pipeline).read(
                        result,header,legend,prior,periods,symbols,
                        callback = ::finish, canAccept = ::canAccept)
                }
            } catch (_: RuntimeException) { finish(false) }
            finally { result.bitmap.recycle() }
        }
    }

    private var fusionCycle: FusionDiagnosticCycle? = null
    private var fusionCycleTick: Runnable? = null

    /** Explicit diagnostic pass. Does not start trading or change settings. */
    internal fun startFusionDiagnosticCycle(symbols: List<String>, mapping: Map<String,String>,
                                           header: FusionScreenRect, legend: FusionScreenRect,
                                           periods: FusionIndicatorPeriods): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || fusionCycle != null ||
            !header.valid || !legend.valid || !beginFusionDiagnostic(symbols,mapping)) return false
        val cycle = FusionDiagnosticCycle()
        fusionCycle = cycle
        val generation = fusionDiagnosticGeneration
        val tick = object : Runnable {
            override fun run() {
                if (fusionCycle !== cycle || generation != fusionDiagnosticGeneration) return
                if (isTurboRunning) {
                    stopFusionDiagnosticCycle()
                    return
                }
                fusionObserver.refreshForeground()
                val now = android.os.SystemClock.elapsedRealtime()
                cycle.sync(fusionDiagnostic?.current(),now)
                val state = fusionObserver.latest
                when (cycle.phase) {
                    FusionDiagnosticCycle.Phase.SEARCH -> {
                        val r = navigateFusionDiagnosticSearch()
                        if (r.status == FusionNavigationStatus.ARRIVED) cycle.searchArrived(now)
                        else if (r.status == FusionNavigationStatus.BLOCKED) cycle.fail(r.reason)
                    }
                    FusionDiagnosticCycle.Phase.ENTER -> when (enterFusionDiagnosticSymbol()) {
                        FusionTvSearchInput.Result.SENT, FusionTvSearchInput.Result.ALREADY_SET ->
                            cycle.querySet(android.os.SystemClock.elapsedRealtime())
                        FusionTvSearchInput.Result.REJECTED, FusionTvSearchInput.Result.AMBIGUOUS ->
                            cycle.fail("search-input-not-unique-or-rejected")
                        else -> Unit
                    }
                    FusionDiagnosticCycle.Phase.OPEN_ROW -> {
                        if (cycle.freshAfterAction(state,now)) {
                            val r = openFusionDiagnosticOandaRow(cycle.mayScroll(),cycle.scrollEvidence)
                            val probeAt = android.os.SystemClock.elapsedRealtime()
                            cycle.observeSource(r.status, probeAt)
                            if (r.reason == "oanda-scroll-dispatched" || r.reason == "oanda-scroll-rejected")
                                cycle.scrollAttempted(r.reason == "oanda-scroll-dispatched",probeAt)
                            when (r.status) {
                                FusionTvSourceStatus.MATCH -> cycle.rowSent(android.os.SystemClock.elapsedRealtime())
                                FusionTvSourceStatus.AMBIGUOUS_ROWS, FusionTvSourceStatus.NOT_ACTIONABLE -> cycle.fail(r.reason)
                                FusionTvSourceStatus.OANDA_MISSING -> Unit
                                else -> if (r.reason == "oanda-row-click-rejected") cycle.fail(r.reason)
                            }
                        }
                    }
                    FusionDiagnosticCycle.Phase.WAIT_CHART -> cycle.chartObserved(state,now)
                    FusionDiagnosticCycle.Phase.INTERVAL -> when (selectFusionDiagnosticTimeframe()) {
                        FusionTvTimeframeSelector.Result.SENT -> cycle.intervalSent(android.os.SystemClock.elapsedRealtime())
                        FusionTvTimeframeSelector.Result.ALREADY_SELECTED -> cycle.intervalAlreadySelected(now)
                        FusionTvTimeframeSelector.Result.REJECTED -> cycle.fail("interval-action-rejected")
                        else -> Unit
                    }
                    FusionDiagnosticCycle.Phase.WAIT_INTERVAL -> cycle.intervalObserved(state,now)
                    FusionDiagnosticCycle.Phase.CAPTURE -> {
                        cycle.captureStarted(now)
                        readFusionDiagnostic(header,legend,periods) { ok ->
                            if (fusionCycle === cycle && generation == fusionDiagnosticGeneration)
                                cycle.captureFinished(ok)
                        }
                    }
                    else -> Unit
                }
                var unavailableNotice = ""
                if (cycle.phase == FusionDiagnosticCycle.Phase.SOURCE_UNVERIFIED) {
                    val pipeline = fusionDiagnostic
                    val target = pipeline?.current()
                    // A visible-search timeout is not proof that OANDA lacks
                    // the instrument. Do not advance on a stale/changed UI.
                    val freshSearch = state != null && state.confirmed &&
                        state.reading.app == FusionApp.TRADING_VIEW &&
                        state.reading.screen == FusionScreen.SYMBOL_SEARCH &&
                        cycle.freshAfterAction(state,android.os.SystemClock.elapsedRealtime())
                    if (pipeline != null && target != null && freshSearch &&
                        pipeline.unavailableAsset(target,cycle.reason) > 0) {
                        unavailableNotice = target.baseSymbol + ": " + cycle.reason
                        fusionDiagnosticNavigation.cancel()
                        if (!cycle.continueAfterUnavailable(pipeline.current(),
                                android.os.SystemClock.elapsedRealtime())) {
                            cycle.fail("unavailable-advance-inconsistent")
                        }
                    } else cycle.fail("source-unverified-without-fresh-search")
                }
                val p = fusionDiagnosticProgress()
                fusionUiStatus = "Fusion X8: ${cycle.phase.name} ${p?.collected ?: 0}/${p?.total ?: 0} " +
                    "unavailable=${p?.unavailable ?: 0} ${cycle.reason} ${unavailableNotice}"
                if (cycle.phase == FusionDiagnosticCycle.Phase.COMPLETE ||
                    cycle.phase == FusionDiagnosticCycle.Phase.FAILED) {
                    fusionCycleTick = null
                    fusionCycle = null
                    endFusionDiagnostic()
                    return
                }
                uiHandler.postDelayed(this,400L)
            }
        }
        fusionCycleTick = tick
        uiHandler.post(tick)
        return true
    }

    internal fun stopFusionDiagnosticCycle() {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        fusionCycleTick?.let { uiHandler.removeCallbacks(it) }
        fusionCycleTick = null
        fusionCycle = null
        endFusionDiagnostic()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        fusionObserver.onEvent(event)
        if (event?.packageName?.toString() == FusionStartRouting.TRADING_VIEW) {
            sourceAudit?.onTradingViewUpdated()
        }
    }
    override fun onInterrupt() {
        cancelStartPreflight()
        runEpoch.invalidate()
    }

    override fun onDestroy() {
        runEpoch.invalidate()
        cancelStartPreflight()
        sourceAudit?.cancel("xizmat to'xtatildi")
        stopFusionInspectionDiagnostic()
        fusionProbeCancel?.invoke()
        captureLease.invalidate()
        fusionDrainStatus = ""
        stopFusionDiagnosticCycle()
        fusionDiagnosticRecognizer?.close()
        fusionDiagnosticRecognizer = null
        fusionObserver.dispose()
        super.onDestroy()
        scannerJob?.cancel()
        serviceScope.cancel()
        try { recognizer.close() } catch (_: Exception) {}
        instance = null
    }

    private suspend fun captureScreen() {
        if (startLaunch != null) return
        if (startMt5Evidence != null) advanceStartMt5Navigation()
        val frameEpoch = runEpoch.snapshot()
        val quoteHandoff = startMt5Evidence
        val frameWindow = rootInActiveWindow?.takeIf {
            it.packageName?.toString() == "net.metaquotes.metatrader5"
        }?.windowId
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val lease = captureLease.begin(android.os.SystemClock.elapsedRealtime()) ?: return

        if (!isTurboRunning) {
            verifiedPositionCount = null
            if (closeStage != CloseStage.IDLE) resetClose()
            if (switchStage != SwitchStage.IDLE) resetSwitch()
        }

        val readStartQuote = quoteHandoff != null && frameWindow != null
        val useXRay = readStartQuote || isTurboRunning && !unresolvedClose &&
            (needXRayNextScan || closeStage != CloseStage.IDLE || switchStage != SwitchStage.IDLE) ||
            isTurboRunning && closeStage == CloseStage.VERIFY_CLOSED
        if (useXRay) {
            FloatingOverlayService.setXRayMode(true)
            delay(70L)
        }

        val (overlayHiddenAtRequest,overlayRevisionAtRequest) = FloatingOverlayService.overlayCaptureState()
        val overlayAtRequest = Rect(FloatingOverlayService.overlayBounds)
        val requestedAt = android.os.SystemClock.elapsedRealtime()
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(res: ScreenshotResult) {
                    val overlayAtCapture = Rect(overlayAtRequest).apply {
                        union(FloatingOverlayService.overlayBounds)
                    }
                    val (overlayHiddenAtCapture,overlayRevisionAtCapture) = FloatingOverlayService.overlayCaptureState()
                    val capturedWithoutOverlay = overlayHiddenAtRequest && overlayHiddenAtCapture &&
                        overlayRevisionAtRequest == overlayRevisionAtCapture
                    val hb = res.hardwareBuffer
                    if (!captureLease.isCurrent(lease)) {
                        try { hb.close() } catch (_: Exception) {}
                        return
                    }
                    engineMetrics.record(FusionEngineMetrics.Stage.LEGACY_SCREENSHOT_CALLBACK,
                        lease.startedAtMs, android.os.SystemClock.elapsedRealtime())
                    var softBmp: Bitmap? = null
                    try {
                        Bitmap.wrapHardwareBuffer(hb, res.colorSpace)?.let { hw ->
                            try { softBmp = hw.copy(Bitmap.Config.ARGB_8888, false) }
                            finally { hw.recycle() }
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { hb.close() } catch (_: Exception) {}
                        captureLease.publishIfCurrent(lease) {
                            if (useXRay && (closeStage == CloseStage.VERIFY_CLOSED ||
                                    (closeStage == CloseStage.IDLE && switchStage == SwitchStage.IDLE &&
                                        System.currentTimeMillis() >= xrayHoldUntilMs))) {
                                FloatingOverlayService.setXRayMode(false)
                            }
                        }
                    }

                    val raw = softBmp ?: run { captureLease.finish(lease); return }
                    if (!captureLease.isCurrent(lease)) { raw.recycle(); return }
                    // A cancelled scope may never enter the launched body.
                    val handoff = FusionResourceHandoff {
                        try { raw.recycle() } finally { captureLease.finish(lease) }
                    }
                    val processingJob = serviceScope.launch {
                        if (!handoff.claim()) return@launch
                        var bmp: Bitmap? = null
                        try {
                            if (!captureLease.isCurrent(lease)) { raw.recycle(); captureLease.finish(lease); return@launch }
                            val ow = raw.width
                            val oh = raw.height
                            val scale = if (ow > 720) 720f / ow else 1f
                            bmp = if (scale < 1f) {
                                Bitmap.createScaledBitmap(raw, (ow * scale).toInt(), (oh * scale).toInt(), true).also { raw.recycle() }
                            } else raw

                            val finalBmp = bmp!!
                            val ocrStartedAt = android.os.SystemClock.elapsedRealtime()
                            recognizer.process(InputImage.fromBitmap(finalBmp, 0))
                                .addOnSuccessListener { visionText ->
                                    try {
                                        captureLease.publishIfCurrent(lease) {
                                            consecutiveCaptureFailures = 0
                                            lastScanAliveMs = System.currentTimeMillis()
                                            val analysisStartedAt = android.os.SystemClock.elapsedRealtime()
                                            engineMetrics.record(FusionEngineMetrics.Stage.LEGACY_OCR_CALLBACK,
                                                ocrStartedAt, analysisStartedAt)
                                            val active = rootInActiveWindow
                                            if (!FusionCloseEvidence.freshFrame(lease.startedAtMs,analysisStartedAt) || frameEpoch != runEpoch.snapshot() ||
                                                (frameEpoch != null && (frameWindow == null ||
                                                    active?.windowId != frameWindow ||
                                                    active?.packageName?.toString() != "net.metaquotes.metatrader5"))) {
                                                lastStatusMsg = "MT5 kadri eskirdi yoki oyna/seans o‘zgardi. Yangi kadr kutilmoqda"
                                                return@publishIfCurrent
                                            }
                                            val mt5QuoteFrame = readStartQuote && capturedWithoutOverlay &&
                                                quoteHandoff === startMt5Evidence && frameWindow != null &&
                                                active?.windowId == frameWindow &&
                                                active?.packageName?.toString() == "net.metaquotes.metatrader5"
                                            analyzeVision(visionText, finalBmp, ow, oh, scale,
                                                capturedWithoutOverlay, overlayAtCapture,
                                                requestedAt.takeIf { mt5QuoteFrame },
                                                frameWindow.takeIf { mt5QuoteFrame })
                                            val analysisEndedAt = android.os.SystemClock.elapsedRealtime()
                                            engineMetrics.record(FusionEngineMetrics.Stage.LEGACY_ANALYSIS,
                                                analysisStartedAt, analysisEndedAt)
                                            engineMetrics.record(FusionEngineMetrics.Stage.LEGACY_TOTAL,
                                                lease.startedAtMs, analysisEndedAt)
                                        }
                                    } catch (_: Exception) {}
                                }
                                .addOnCompleteListener {
                                    try { finalBmp.recycle() } catch (_: Exception) {}
                                    captureLease.finish(lease)
                                }
                        } catch (_: Exception) {
                            try { bmp?.recycle() } catch (_: Exception) {}
                            try { if (!raw.isRecycled) raw.recycle() } catch (_: Exception) {}
                            captureLease.finish(lease)
                        }
                    }
                    processingJob.invokeOnCompletion { handoff.disposeIfUnclaimed() }
                }

                override fun onFailure(code: Int) {
                    captureLease.finishWith(lease) {
                        if (useXRay && (closeStage == CloseStage.VERIFY_CLOSED || System.currentTimeMillis() >= xrayHoldUntilMs)) {
                            FloatingOverlayService.setXRayMode(false)
                        }
                        if (code == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                            lastStatusMsg = "Maxsus imkoniyatlardan ilovani qayta yoqing!"
                        }
                    }
                }
            })
        } catch (_: Exception) {
            captureLease.finishWith(lease) {
                if (useXRay) FloatingOverlayService.setXRayMode(false)
            }
        }
    }

    private fun closeJournal() = getSharedPreferences("fusion_execution_journal",MODE_PRIVATE)

    private fun recordUnresolvedClose(value: Boolean): Boolean {
        if (!closeJournal().edit().putBoolean("unresolved_bulk_close",value).commit()) {
            lastStatusMsg = "MT5 yopilish holatini saqlab bo‘lmadi"
            return false
        }
        unresolvedClose = value
        return true
    }

    private fun resetClose() {
        closeStage = CloseStage.IDLE
        closeStartedAt = 0L
        closeRetries = 0
        if (switchStage == SwitchStage.IDLE) {
            xrayHoldUntilMs = 0L
            FloatingOverlayService.setXRayMode(false)
        }
    }

    private fun resetSwitch() {
        switchStage = SwitchStage.IDLE
        targetSwitchBase = ""
        targetSwitchLabel = ""
        switchStartedAt = 0L
        switchRetries = 0
        switchScrollCount = 0
        if (closeStage == CloseStage.IDLE) {
            xrayHoldUntilMs = 0L
            FloatingOverlayService.setXRayMode(false)
        }
    }

    private fun isMetaTraderPkg(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.US)
        return p.contains("metatrader5") || p.contains("metaquotes")
    }

    private fun detectRectTextColor(bmp: Bitmap, origRect: Rect, scale: Float): PillColor {
        if (bmp.isRecycled || origRect.isEmpty) return PillColor.UNKNOWN
        val x1 = (origRect.left * scale).toInt().coerceIn(0, bmp.width - 1)
        val y1 = (origRect.top * scale).toInt().coerceIn(0, bmp.height - 1)
        val x2 = (origRect.right * scale).toInt().coerceIn(x1, bmp.width - 1)
        val y2 = (origRect.bottom * scale).toInt().coerceIn(y1, bmp.height - 1)

        var blueCnt = 0
        var redCnt = 0
        for (y in y1..y2) {
            for (x in x1..x2) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px)
                val b = Color.blue(px)
                if (b - r >= 28 && b >= 95) blueCnt++
                else if (r - b >= 28 && r >= 95) redCnt++
            }
        }
        return when {
            redCnt >= 6 && redCnt > blueCnt * 1.4 -> PillColor.RED
            blueCnt >= 6 && blueCnt > redCnt * 1.4 -> PillColor.BLUE
            else -> PillColor.GRAY
        }
    }

    // PopupWindow / Dropdown ochilganda ham MT5 oynasini hech qachon yo'qotmaslik!
    private fun findActiveAppRoot(): AccessibilityNodeInfo? {
        val active = try { rootInActiveWindow } catch (_: Exception) { null }
        val activePkg = active?.packageName?.toString() ?: ""
        if (active != null && isMetaTraderPkg(activePkg)) return active

        try {
            val allWins = windows ?: emptyList()
            val mt5Win = allWins.firstOrNull { w ->
                val p = w.root?.packageName?.toString() ?: ""
                isMetaTraderPkg(p)
            }
            if (mt5Win?.root != null) return mt5Win.root

            val topApp = allWins.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                .maxByOrNull { it.layer }
            if (topApp?.root != null) return topApp.root
        } catch (_: Exception) {}
        return active
    }

    private fun collectVisibleNodes(w: Int, h: Int): Pair<String, List<NodeInfo>> {
        val root = rootInActiveWindow ?: return Pair("", emptyList())
        val pkg = root.packageName?.toString() ?: ""
        val list = mutableListOf<NodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 280) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty || r.right <= 5 || r.left >= w - 5 || r.bottom <= 5 || r.top >= h - 5) continue

            val t = node.text?.toString()?.trim() ?: ""
            if (t.isNotEmpty()) {
                list.add(NodeInfo(t, t.uppercase(Locale.US), r))
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return Pair(pkg, list)
    }

    private fun hasChartTradeBar(boxes: List<OcrBox>, w: Int, h: Int): Boolean {
        val topBand = boxes.filter { it.rect.top in (h * 0.085).toInt()..(h * 0.156).toInt() && it.rect.bottom <= (h * 0.169).toInt() }
        val leftBoxes = topBand.filter { it.rect.centerX() <= w * 0.34 && !it.upper.contains("USD") }
        val rightBoxes = topBand.filter { it.rect.centerX() >= w * 0.66 && !it.upper.contains("USD") }
        if (leftBoxes.isEmpty() || rightBoxes.isEmpty()) return false

        val hasWords = leftBoxes.any { it.upper.contains("SELL") } && rightBoxes.any { it.upper.contains("BUY") }
        if (hasWords) return true

        val lPrice = parsePrice(leftBoxes.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("SELL", "") })
        val rPrice = parsePrice(rightBoxes.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("BUY", "") })
        val yDiff = abs(leftBoxes.first().rect.centerY() - rightBoxes.first().rect.centerY())

        return lPrice > 0.0 && rPrice >= lPrice && (rPrice - lPrice) / lPrice < 0.03 && yDiff < (h * 0.040).toInt()
    }

    private fun collectDropdownSymbols(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int, exactLabels: Boolean = false): List<OcrBox> {
        val list = mutableListOf<OcrBox>()
        val exactSymbol = Regex("""[A-Za-z0-9._!#-]{5,32}""")
        val xMax = (w * 0.27).toInt()
        val yMinTop = (h * 0.193).toInt()
        val yMinCenter = (h * 0.198).toInt()
        val yMax = (h * 0.95).toInt()

        for (n in nodes) {
            if (n.rect.top >= yMinTop && n.rect.centerX() in 1..xMax && n.rect.centerY() in yMinCenter..yMax) {
                val m = if (exactLabels) exactSymbol.matchEntire(n.text.trim()) else pureSymRegex.find(n.text)
                if (m != null && m.value !in listOf("CHARTS", "QUOTES", "TRADE", "HISTORY")) {
                    list.add(OcrBox(m.value, m.value.uppercase(Locale.US), n.rect))
                }
            }
        }
        for (b in boxes) {
            if (b.rect.top >= yMinTop && b.rect.centerX() in 1..xMax && b.rect.centerY() in yMinCenter..yMax) {
                val m = if (exactLabels) exactSymbol.matchEntire(b.text.trim()) else pureSymRegex.find(b.text)
                if (m != null && m.value !in listOf("CHARTS", "QUOTES", "TRADE", "HISTORY")) {
                    list.add(OcrBox(m.value, m.value.uppercase(Locale.US), b.rect))
                }
            }
        }
        return if (exactLabels) list else list.distinctBy { it.rect.centerY() / 32 }
    }

    private fun extractChartHeaderSymbol(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int): Triple<String?, String?, Rect?> {
        val yMin = (h * 0.155).toInt()
        val yMax = (h * 0.235).toInt()
        val xMax = (w * 0.52).toInt()

        val candidates = mutableListOf<OcrBox>()
        for (n in nodes) {
            if (n.rect.top in yMin..yMax && n.rect.centerX() < xMax) candidates.add(OcrBox(n.text, n.upper, n.rect))
        }
        for (b in boxes) {
            if (b.rect.top in yMin..yMax && b.rect.centerX() < xMax) candidates.add(b)
        }

        var detectedTf: String? = null
        for (c in candidates) {
            if (c.upper.contains("SELL") || c.upper.contains("BUY")) continue
            symTfRegex.find(c.text)?.let { m ->
                val rawSym = m.groupValues[1]
                val tf = m.groupValues[2].takeIf { t -> t.isNotBlank() }
                if (tf != null) detectedTf = tf

                val fixed = rawSym.uppercase(Locale.US).replace('0', 'O').replace('1', 'I')
                val allowedBase = MarketIntelEngine.normalizeBase(fixed)
                if (allowedBase.isNotEmpty()) {
                    return Triple("${allowedBase}m", tf ?: detectedTf, c.rect)
                }
                if (rawSym.length >= 6 && rawSym.take(5).all { it.isLetter() } &&
                    rawSym.uppercase(Locale.US) !in listOf("CRUDE", "DOLLAR", "BITCOIN", "SILVER", "POUND", "JAPANESE")
                ) {
                    return Triple(rawSym, tf ?: detectedTf, c.rect)
                }
            }
        }

        val descText = candidates.joinToString(" ") { it.upper }
        val fallbackSym = when {
            descText.contains("CRUDE OIL") || descText.contains("WTI") -> "USOILm"
            descText.contains("GOLD") -> "XAUUSDm"
            descText.contains("SILVER") -> "XAGUSDm"
            descText.contains("BITCOIN") -> "BTCUSDm"
            descText.contains("ETHEREUM") && descText.contains("BITCOIN") -> "ETHBTCm"
            descText.contains("EURO") && descText.contains("DOLLAR") -> "EURUSDm"
            descText.contains("POUND") || descText.contains("BRITAIN") -> "GBPUSDm"
            descText.contains("YEN") -> "USDJPYm"
            else -> null
        }
        if (fallbackSym != null) {
            val topRect = candidates.minByOrNull { it.rect.top }?.rect
            return Triple(fallbackSym, detectedTf, topRect)
        }

        return Triple(null, detectedTf, null)
    }

    private fun detectMt5Screen(
        pkg: String,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        fullOcr: String,
        w: Int,
        h: Int,
        hasTopBtns: Boolean,
        dropSymsCount: Int
    ): Mt5Screen {
        if (!isMetaTraderPkg(pkg)) return Mt5Screen.OTHER_APP

        val nodeText = nodes.joinToString(" ") { it.upper }
        val visibleText = "$nodeText $fullOcr"
        val topHeaderText = nodes.filter { it.rect.top < (h * 0.13).toInt() }.joinToString(" ") { it.upper }

        // Exact independent Trade header and Positions row override weak
        // legacy history/dropdown heuristics on the user-observed UI.
        val tradeHeader = nodes.any { it.rect.top < h*0.14 &&
            FusionCloseEvidence.isTradeTitle(it.text) } ||
            boxes.any { it.rect.top < h*0.14 && FusionCloseEvidence.isTradeTitle(it.text) }
        val positionsHeader = nodes.any { it.rect.top in (h*0.18).toInt()..(h*0.65).toInt() &&
            FusionCloseEvidence.isPositionsTitle(it.text) } ||
            boxes.any { it.rect.top in (h*0.18).toInt()..(h*0.65).toInt() &&
                FusionCloseEvidence.isPositionsTitle(it.text) }

        val hasBulkMenu = nodes.any {
            listOf("ГРУППОВЫЕ", "ЗАКРЫТЬ ВСЕ", "BULK OPERATIONS", "CLOSE ALL").any { k -> it.upper.contains(k) }
        } || boxes.any {
            it.rect.top >= (h * 0.65).toInt() &&
                listOf("ГРУППОВЫЕ", "ЗАКРЫТЬ ВСЕ", "BULK OPERATIONS", "CLOSE ALL").any { k -> it.upper.contains(k) }
        }
        if (hasBulkMenu) return Mt5Screen.BULK_MENU
        if (tradeHeader && positionsHeader) return Mt5Screen.TRADE

        if (listOf("НОВЫЙ ОРДЕР", "NEW ORDER", "ИЗМЕНИТЬ ПОЗИЦ", "MODIFY POS", "ИСПОЛНЕНИЕ ПО РЫНКУ", "MARKET EXECUTION", "SELL BY MARKET", "BUY BY MARKET")
                .any { visibleText.contains(it) }) {
            return Mt5Screen.ORDER_SCREEN
        }

        if (listOf("ИНДИКАТОРЫ", "INDICATORS", "ГЛАВНЫЙ ГРАФИК", "MAIN CHART").any { visibleText.contains(it) }) {
            return Mt5Screen.INDICATORS
        }

        if (listOf("УПРАВЛЕНИЕ СЧЕТАМИ", "MANAGE ACCOUNTS", "НАСТРОЙКИ", "SETTINGS", "ЖУРНАЛ", "JOURNAL", "О ПРОГРАММЕ", "ABOUT")
                .any { topHeaderText.contains(it) || nodeText.contains("УПРАВЛЕНИЕ СЧЕТАМИ") || nodeText.contains("MANAGE ACCOUNTS") }) {
            return Mt5Screen.SIDE_MENU
        }

        if (dropSymsCount >= 3) return Mt5Screen.SYMBOL_MENU
        if (hasTopBtns) return Mt5Screen.CHART

        val isHistory = topHeaderText.contains("ИСТОРИЯ") || topHeaderText.contains("HISTORY") ||
            (listOf("ПРИБЫЛЬ", "PROFIT", "ДЕПОЗИТ", "DEPOSIT", "СДЕЛКИ", "DEALS").any { nodeText.contains(it) } &&
                !nodeText.contains("СВОБОДНАЯ МАРЖА") && !nodeText.contains("FREE MARGIN"))
        if (isHistory) return Mt5Screen.HISTORY

        if (listOf("СООБЩЕНИЯ", "MESSAGES", "ПОЧТА", "MAILBOX", "НОВОСТИ", "NEWS", "MQL5").any { topHeaderText.contains(it) }) {
            return Mt5Screen.MESSAGES
        }

        val isTrade = topHeaderText.contains("ТОРГОВЛЯ") || topHeaderText.contains("TRADE") ||
            listOf("СРЕДСТВА", "EQUITY", "СВОБОДНАЯ МАРЖА", "FREE MARGIN", "УРОВЕНЬ МАРЖИ", "MARGIN LEVEL").any { nodeText.contains(it) } ||
            posRowRegex.containsMatchIn(visibleText)
        if (isTrade) return Mt5Screen.TRADE

        if (topHeaderText.contains("КОТИРОВКИ") || topHeaderText.contains("QUOTES") || (fullOcr.contains("L:") && fullOcr.contains("H:"))) {
            return Mt5Screen.QUOTES
        }

        return Mt5Screen.MT5_OTHER
    }

    private fun analyzeVision(
        vision: Text, bmp: Bitmap, w: Int, h: Int, scale: Float, wasXRay: Boolean,
        overlay: Rect, mt5QuoteCapturedAt: Long?, mt5QuoteWindow: Int?
    ) {
        val (pkg, nodes) = collectVisibleNodes(w, h)

        val boxes = mutableListOf<OcrBox>()
        val inv = if (scale > 0f) 1f / scale else 1f

        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val rr = Rect((r.left * inv).toInt(), (r.top * inv).toInt(), (r.right * inv).toInt(), (r.bottom * inv).toInt())
                if (!wasXRay && !overlay.isEmpty && Rect.intersects(overlay,rr)) continue
                val t = line.text.trim()
                if (t.isNotEmpty()) boxes.add(OcrBox(t, t.uppercase(Locale.US), rr))
            }
        }

        val full = boxes.joinToString(" ") { it.upper }
        val hasTopBtns = hasChartTradeBar(boxes, w, h)
        val dropSyms = collectDropdownSymbols(nodes, boxes, w, h)

        // MUHIM TUZATISH: PopupWindow / Dropdown ochilganda "Boshqa ilova" deb adashmaslik!
        val looksLikeMt5ByVision = hasTopBtns || dropSyms.size >= 3 ||
            boxes.any { it.rect.top >= (h * 0.65).toInt() && listOf("ЗАКРЫТЬ ВСЕ", "CLOSE ALL", "ГРУППОВЫЕ").any { k -> it.upper.contains(k) } }

        val effectivePkg = if (!isMetaTraderPkg(pkg) && looksLikeMt5ByVision) {
            "net.metaquotes.metatrader5"
        } else pkg

        val screen = detectMt5Screen(effectivePkg, nodes, boxes, full, w, h, hasTopBtns, dropSyms.size)
        currentScreen = screen
        if (mt5QuoteCapturedAt != null && mt5QuoteWindow != null && isMetaTraderPkg(pkg)) {
            advanceStartSymbolSelection(screen, nodes, boxes, w, h, mt5QuoteWindow)
        }

        if (screen == Mt5Screen.OTHER_APP) {
            needXRayNextScan = false
            resetClose()
            resetSwitch()
            openSignalStreak = 0
            screenContextLabel = "Boshqa ilova"
            screenInsightLine = "Tizim kutish holatida (MT5 tashqarisida)"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        if (!isTurboRunning) {
            if (closeStage != CloseStage.IDLE) resetClose()
            if (switchStage != SwitchStage.IDLE) resetSwitch()
            openSignalStreak = 0
        }

        if (isTurboRunning && unresolvedClose &&
            (closeStage == CloseStage.IDLE || !runEpoch.allows(closeEpoch))) {
            closeEpoch = runEpoch.snapshot() ?: return
            closeStage = CloseStage.VERIFY_MANUALLY
        }
        if (closeStage != CloseStage.IDLE && !runEpoch.allows(closeEpoch)) {
            resetClose()
            return
        }
        if (closeStage != CloseStage.IDLE && closeStage != CloseStage.VERIFY_CLOSED &&
            closeStage != CloseStage.VERIFY_MANUALLY &&
            android.os.SystemClock.elapsedRealtime() - closeStartedAt > 10_000L) {
            lastStatusMsg = "SL/TP: yopish tasdiqlanmadi! MT5 pozitsiyalarini tekshiring"
            resetClose()
            return
        }
        if (isTurboRunning && closeStage != CloseStage.IDLE) {
            resetSwitch()
            needXRayNextScan = closeStage != CloseStage.VERIFY_MANUALLY
            runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
            return
        }

        if (switchStage != SwitchStage.IDLE && System.currentTimeMillis() - switchStartedAt > 10_000L) {
            if (targetSwitchBase.isNotEmpty()) unavailableBases[targetSwitchBase] = System.currentTimeMillis() + 300_000L
            lastSwitchAttemptTime = System.currentTimeMillis()
            resetSwitch()
        }
        // Account loss monitoring takes priority over an asset switch.
        // A signed badge only starts the Trade verification path.
        if (isTurboRunning && autoCloseEnabled &&
            rootInActiveWindow?.packageName?.toString()=="net.metaquotes.metatrader5" &&
            (screen==Mt5Screen.CHART || screen==Mt5Screen.TRADE)) {
            val riskPnl = if (screen == Mt5Screen.TRADE)
                readFrameTradePnl(bmp,scale,boxes,h)
            else readChartBadge(bmp,scale,boxes,w,h)
            val count = if (screen == Mt5Screen.TRADE)
                verifiedTradeCount(bmp,scale,boxes,w,h,riskPnl) else null
            verifiedPositionCount = count
            // Chart PnL can request Trade inspection at the earliest possible threshold.
            // It cannot authorize a close or establish the current position count.
            val reason = FusionCloseEvidence.closeReason(riskPnl,count ?: if (screen == Mt5Screen.CHART) 1 else 0)
            val now = android.os.SystemClock.elapsedRealtime()
            val mayProbe = screen != Mt5Screen.CHART ||
                lastTradeProbeAtMs?.let { now - it >= 3_000L } != false
            if (riskPnl != null && reason != null && mayProbe) {
                if (screen == Mt5Screen.TRADE &&
                    lastPositionsMenuAttemptAtMs?.let { now - it < 15_000L } == true) {
                    resetSwitch()
                    lastStatusMsg = "MT5 menyu holati noaniq. Qayta tekshiruv kutilmoqda."
                    return
                }
                returnFromProbe = screen == Mt5Screen.CHART
                if (returnFromProbe) lastTradeProbeAtMs = now
                resetSwitch()
                startClose(reason,riskPnl,if (screen==Mt5Screen.TRADE)
                    CloseStage.TAP_BULK_DOTS else CloseStage.TO_TRADE)
                needXRayNextScan=true
                runStrictBulkClose(bmp,scale,nodes,boxes,full,w,h,screen)
                return
            }
        }
        if (isTurboRunning && switchStage != SwitchStage.IDLE) {
            needXRayNextScan = true
            runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen)
            return
        }

        if (listOf("ТОЛЬКО ЗАКРЫВАТЬ", "CLOSE ONLY", "MARKET CLOSED", "РЫНОК ЗАКРЫТ").any { full.contains(it) }) {
            needXRayNextScan = false
            openSignalStreak = 0
            screenContextLabel = "Bozor yopiq"
            screenInsightLine = "Bu aktivda bozor yopiq"
            lastStatusMsg = "Faol 8 aktivdan biriga o‘tilmoqda..."
            val (symClosed, _, _) = extractChartHeaderSymbol(nodes, boxes, w, h)
            val closedBase = MarketIntelEngine.normalizeBase(symClosed ?: lastObservedChartSym)
            if (closedBase.isNotEmpty()) unavailableBases[closedBase] = System.currentTimeMillis() + 300_000L
            if (isTurboRunning && autoSwitchAssetEnabled && screen == Mt5Screen.CHART && !positionsLockedInMemory) {
                if (tryStartAutoSwitch(closedBase, 0, forceLeaveCurrent = true)) {
                    needXRayNextScan = true
                    runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen)
                }
            }
            return
        }

        when (screen) {
            Mt5Screen.SYMBOL_MENU -> {
                needXRayNextScan = false
                openSignalStreak = 0
                manualHoldUntilMs = max(manualHoldUntilMs, System.currentTimeMillis() + 90_000L)
                val allowedCnt = dropSyms.count { MarketIntelEngine.isAllowedAsset(it.text) }
                screenContextLabel = "AKTIV RO‘YXATI"
                screenInsightLine = "Ko‘rinmoqda: ${dropSyms.size} ta ($allowedCnt tasi 8-ro‘yxatda)"
                lastStatusMsg = "Qo‘lda aktiv tanlanmoqda (robot aralashmaydi)"
                return
            }
            Mt5Screen.HISTORY -> { needXRayNextScan = false; openSignalStreak = 0; analyzeHistoryScreen(bmp, scale, nodes, boxes, w, h); return }
            Mt5Screen.INDICATORS -> { needXRayNextScan = false; openSignalStreak = 0; analyzeIndicatorsScreen(nodes, boxes, h); return }
            Mt5Screen.MESSAGES -> {
                needXRayNextScan = false; openSignalStreak = 0
                val title = extractHeaderTitle(nodes, boxes, h, "Xabarlar")
                screenContextLabel = "XABARLAR"
                screenInsightLine = "Bo‘lim: $title | 8-aktiv radar faol"
                lastStatusMsg = "Xabarlar kuzatilmoqda (savdo uchun Чарты ga o‘ting)"
                return
            }
            Mt5Screen.ORDER_SCREEN -> {
                needXRayNextScan = false; openSignalStreak = 0
                val sym = pureSymRegex.find(nodes.joinToString(" ") { it.text } + " " + full)?.groupValues?.get(1) ?: "Aktiv"
                screenContextLabel = "ORDER ($sym)"
                screenInsightLine = "Qo‘lda order / SL-TP oynasi aniqlandi"
                lastStatusMsg = "Robot aralashmaydi — yakunlab Чарты ga qayting"
                return
            }
            Mt5Screen.SIDE_MENU -> {
                needXRayNextScan = false; openSignalStreak = 0
                val title = extractHeaderTitle(nodes, boxes, h, "Sozlamalar")
                screenContextLabel = "SOZLAMALAR"
                screenInsightLine = "Bo‘lim: $title | Balans: ${fmt2(knownAccountBalance)}$"
                lastStatusMsg = "Sozlamalar kuzatilmoqda (robot aralashmaydi)"
                return
            }
            Mt5Screen.BULK_MENU -> {
                needXRayNextScan = false; openSignalStreak = 0
                screenContextLabel = "GURUHLI MENYU"
                screenInsightLine = "Qo‘lda ochilgan guruhli yopish menyusi"
                lastStatusMsg = "Robot ruxsatsiz bosmaydi"
                return
            }
            Mt5Screen.MT5_OTHER -> {
                needXRayNextScan = false; openSignalStreak = 0
                val title = extractHeaderTitle(nodes, boxes, h, "MT5 bo‘limi")
                screenContextLabel = "MT5: ${title.take(18)}"
                screenInsightLine = "Bo‘lim: $title | Intizom: FAOL"
                lastStatusMsg = "Bo‘lim tahlil qilinmoqda (Чарты ga o‘ting)"
                return
            }
            else -> {}
        }

        // 1. TORGOVLYA OYNASI
        if (screen == Mt5Screen.TRADE) {
            needXRayNextScan = isTurboRunning
            openSignalStreak = 0
            screenContextLabel = "TORGOVLYA"

            updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)

            val positions = scanPositions(bmp, scale, nodes, boxes, w, h)
            val hasOpenPos = positions.isNotEmpty() || hasOpenPositionRows(nodes,boxes)
            positionsLockedInMemory = hasOpenPos
            if (hasOpenPos && positions.isNotEmpty()) {
                activeOrderCount = positions.size
            } else if (!hasOpenPos) {
                positionLockUntilMs = 0L
                activeOrderCount = sessionOrders
            }

            val verifiedPnl = readVerifiedTradePnl(bmp, scale, nodes, boxes, positions, h)
            liveFloatingPnlValue = verifiedPnl
            liveFloatingPnl = verifiedPnl?.let { fmtUsd(it) } ?: ""

            val nPos = positions.size.coerceAtLeast(1)
            val riskCount = verifiedPositionCount

            val equity = readRightValueByLabel(nodes, listOf("СРЕДСТВА", "EQUITY"), w, h)
            screenInsightLine = if (hasOpenPos) {
                "Ko‘rinadigan pozitsiyalar: $nPos" + (equity?.let { " | ${fmt2(it)}$" } ?: "")
            } else {
                "Ochiq bitim yo‘q | Balans: ${fmt2(knownAccountBalance)}$"
            }

            if (!isTurboRunning) {
                lastStatusMsg = if (hasOpenPos) "${nPos} ta bitim (${liveFloatingPnl}) — ▶ START bosing"
                else "Balans: ${fmt2(knownAccountBalance)}$ | Savdo uchun Чарты ga o‘ting"
                return
            }

            lastStatusMsg = if (!hasOpenPos) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else if (riskCount == null) "MT5 pozitsiyalar soni tasdiqlanmadi. TP/SL uchun Trade ro‘yxatini tekshiring."
            else "$riskCount ta pozitsiya ($liveFloatingPnl) | TP +${fmt2(FusionCloseEvidence.profitTarget(riskCount))}$ / SL −${fmt2(FusionCloseEvidence.lossTarget(riskCount))}$"
            return
        }

        // 2. KOTIROVKI RADAR
        if (screen == Mt5Screen.QUOTES) {
            needXRayNextScan = false
            openSignalStreak = 0
            screenContextLabel = "KOTIROVKI RADAR"
            val scanned = TurboEngine.updateQuotesScan(scanQuotes(boxes, w, h))
            val topLocal = scanned.firstOrNull()
            screenInsightLine = if (topLocal != null) {
                "8-aktiv radar: ${topLocal.symbol} (${topLocal.score}%) | ${scanned.size} ta"
            } else {
                "8 ta ruxsat etilgan aktiv skanerlanmoqda..."
            }
            lastStatusMsg = if (MarketIntelEngine.topWebSymbol.isNotEmpty()) {
                "Tavsiya: ${MarketIntelEngine.topWebSymbol} — Чарты ga o‘ting!"
            } else "Чарты (Grafik) oynasiga o‘ting"
            return
        }

        // 3. GRAFIK (CHART) OYNASI
        val (totalChartPnl, hasOpenPosOnChart, inferredCount) = extractChartPnlStrict(bmp, scale, nodes, boxes, w, h)
        liveFloatingPnlValue = totalChartPnl
        liveFloatingPnl = totalChartPnl?.let { fmtUsd(it) } ?: ""

        if (hasOpenPosOnChart) {
            positionsLockedInMemory = true
            noPositionScansCount = 0
            if (inferredCount > 0) activeOrderCount = inferredCount
        } else {
            if (System.currentTimeMillis() >= positionLockUntilMs && ++noPositionScansCount >= 5) {
                positionsLockedInMemory = false
                activeOrderCount = sessionOrders
            }
        }

        val effCount = activeOrderCount.coerceAtLeast(1)

        var sellRect: Rect? = null
        var buyRect: Rect? = null
        val sellParts = mutableListOf<OcrBox>()
        val buyParts = mutableListOf<OcrBox>()

        for (b in boxes) {
            val cx = b.rect.centerX()
            if (b.rect.top in (h * 0.085).toInt()..(h * 0.156).toInt() && b.rect.bottom <= (h * 0.169).toInt()) {
                when {
                    cx <= w * 0.34 -> { if (b.upper.contains("SELL")) sellRect = b.rect; sellParts.add(b) }
                    cx >= w * 0.66 -> { if (b.upper.contains("BUY")) buyRect = b.rect; buyParts.add(b) }
                }
            }
        }

        if (mt5QuoteCapturedAt != null && pkg == "net.metaquotes.metatrader5") {
            reportStartQuote(boxes, sellParts, buyParts, w, h, mt5QuoteCapturedAt)
        }

        val sJoin = sellParts.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("SELL", "") }
        val bJoin = buyParts.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("BUY", "") }
        var bid = parsePrice(sJoin)
        var ask = parsePrice(bJoin)

        if (sellRect == null || buyRect == null) {
            needXRayNextScan = isTurboRunning
            openSignalStreak = 0
            screenContextLabel = "Grafik (Tugmalar kutilmoqda)"
            lastStatusMsg = if (isTurboRunning) "Tugmalar tekshirilmoqda..." else "APEX v19.0 QUANT — ▶ START bosing"
            return
        }

        if (bid <= 0.0) bid = ask
        if (ask <= 0.0) ask = bid
        if (bid <= 0.0 || ask < bid || (ask - bid) / bid > 0.05) return

        val (readSym, readTf, symRect) = extractChartHeaderSymbol(nodes, boxes, w, h)
        if (symRect != null) lastSymRect = symRect
        if (!readTf.isNullOrBlank()) lastObservedChartTf = readTf

        val nowMs = System.currentTimeMillis()
        val samePriceBand = lastObservedChartPrice > 0.0 && abs(bid - lastObservedChartPrice) / lastObservedChartPrice < 0.05
        val sym: String? = when {
            !readSym.isNullOrBlank() -> readSym
            lastObservedChartSym.isNotEmpty() && samePriceBand -> lastObservedChartSym
            else -> null
        }

        if (sym.isNullOrBlank()) {
            needXRayNextScan = false
            openSignalStreak = 0
            screenContextLabel = "Grafik (Aktiv o‘qilmoqda)"
            lastStatusMsg = "Aktiv nomi aniqlanmoqda..."
            return
        }

        val symUpper = sym.uppercase(Locale.US)
        if (lastObservedChartSym.isNotEmpty() && symUpper != lastObservedChartSym.uppercase(Locale.US) && nowMs - lastBotSwitchCompletedAt > 5_000L) {
            manualHoldUntilMs = if (MarketIntelEngine.isAllowedAsset(sym)) nowMs + 90_000L else nowMs + 10_000L
            openSignalStreak = 0
        }
        lastObservedChartSym = sym
        lastObservedChartPrice = bid

        val barTop = min(sellRect.top, buyRect.top) - 18
        val barBot = max(sellRect.bottom, buyRect.bottom) + 18
        val lot = extractLotValue(nodes, boxes, w, barTop, barBot)

        needXRayNextScan = false
        val tf = readTf ?: lastObservedChartTf
        screenContextLabel = "$sym ($tf) [X$sessionOrders]"

        val sig = TurboEngine.onExnessTick(sym, tf, lot, bid, ask, sessionOrders)
        latestSignal = sig

        if (!isTurboRunning) {
            openSignalStreak = 0
            lastStatusMsg = "APEX v19.0 (${sig.confidence}%) — ▶ START bosing"
            return
        }

        val lockedNow = hasOpenPosOnChart || positionsLockedInMemory || nowMs < positionLockUntilMs
        if (waitUntilPositionsClosed && lockedNow) {
            openSignalStreak = 0
            val pnlTxt = totalChartPnl?.let { " (${fmtUsd(it)})" } ?: ""
            lastStatusMsg = "${effCount} ta bitim$pnlTxt | TP/SL MT5 Trade orqali tekshiriladi"
            return
        }

        if (!MarketIntelEngine.isNetworkOnline) {
            openSignalStreak = 0
            lastStatusMsg = "🌐 Internet uzildi — qayta ulanish kutilmoqda..."
            return
        }

        val exactSymbol = if (wasXRay && pkg == "net.metaquotes.metatrader5")
            exactMt5ChartSymbol(boxes,w,h) else null
        val exactQuote = FusionStartMt5Evidence.quote(sellParts.map { it.upper }, buyParts.map { it.upper })
        if (exactSymbol == null || exactQuote == null || exactQuote.bid != bid || exactQuote.ask != ask ||
            fusionDiagnostic?.matchesLeader(exactSymbol,sig.action,android.os.SystemClock.elapsedRealtime()) != true) {
            openSignalStreak = 0
            lastStatusMsg = "Savdo ochilmadi: OANDA M1/M5/M15 va MT5 reytingi tasdiqlanmagan"
            return
        }
        val curBase = MarketIntelEngine.normalizeBase(sym)
        if (autoSwitchAssetEnabled && tryStartAutoSwitch(curBase, sig.confidence, forceLeaveCurrent = false)) {
            needXRayNextScan = true
            runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen)
            return
        }

        if (sig.action in listOf("WARMING", "SPREAD_HIGH", "LOT_BLOCKED", "NOT_ALLOWED")) {
            openSignalStreak = 0
            lastStatusMsg = sig.reasoning
            return
        }

        if (sig.action == "BUY" || sig.action == "SELL") {
            openSignalStreak = if (lastOpenSignalAction == sig.action) openSignalStreak + 1 else 1
            lastOpenSignalAction = sig.action
            if (openSignalStreak < 2) {
                lastStatusMsg = "Tasdiqlanmoqda: ${sig.action} X$sessionOrders (${sig.confidence}%)..."
                return
            }

            val left = (cooldownMs - (nowMs - lastTradeTime)) / 1000
            if (left > 0) {
                lastStatusMsg = "Kutish (${left}s) | ${sig.reasoning}"
            } else if (TurboEngine.brainMode == BrainMode.SIGNAL_ONLY) {
                lastTradeTime = nowMs
                openSignalStreak = 0
                beep(true)
                lastStatusMsg = "SIGNAL -> ${sig.reasoning}"
            } else {
                if (lot <= 0.0) {
                    needXRayNextScan = true
                    lastStatusMsg = "Himoya: MT5 lot hajmi o‘qilmoqda..."
                    return
                }
                val cnt = FusionCloseEvidence.batchSize(sessionOrders) ?: return
                if (lot * cnt > TurboEngine.maxAllowedLot + 0.0001) {
                    lastStatusMsg = "XAVF: ${cnt}x${fmt2(lot)} = ${fmt2(lot * cnt)} > limit (${fmt2(TurboEngine.maxAllowedLot)})! 0.01 qo‘ying!"
                    return
                }

                if (orderBurstInProgress || orderGestureInFlight.get()) {
                    lastStatusMsg = "Oldingi Android buyrug'i natijasi kutilmoqda; broker ijrosi noma'lum"
                    return
                }
                lastTradeTime = nowMs
                openSignalStreak = 0
                positionsLockedInMemory = true
                positionLockUntilMs = nowMs + 15_000L
                noPositionScansCount = 0

                val rect = if (sig.action == "BUY") buyRect else sellRect
                val cx = rect.centerX().toFloat()
                val cy = rect.centerY().toFloat()
                val priceStr = TurboEngine.formatPrice(if (sig.action == "BUY") ask else bid)

                executeOrdersBurst(exactSymbol, cnt, cx, cy, sig.action, priceStr)
            }
        } else {
            openSignalStreak = 0
            lastOpenSignalAction = ""
            lastStatusMsg = sig.reasoning
        }
    }

    private fun reportStartQuote(
        boxes: List<OcrBox>, sell: List<OcrBox>, buy: List<OcrBox>,
        width: Int, height: Int, capturedAtMs: Long
    ) {
        val now = android.os.SystemClock.elapsedRealtime()
        expireStartMt5Evidence(now)
        val handoff = startMt5Evidence ?: return
        val symbol = exactMt5ChartSymbol(boxes, width, height) {
            handoff.recognizes(it) || MarketIntelEngine.isAllowedAsset(it)
        } ?: return
        val quote = FusionStartMt5Evidence.quote(sell.map { it.upper }, buy.map { it.upper }) ?: return
        val match = handoff.match(symbol, quote, capturedAtMs, now) ?: return
        startMt5Evidence = null
        startMt5Navigation.cancel()
        engineMetrics.record(FusionEngineMetrics.Stage.START_TO_MT5_QUOTE, now - match.elapsedMs, now)
        val timeframes = match.freshTimeframes.sorted().joinToString(",")
        fusionAuditStatus += "\nMT5 $symbol Bid/Ask o‘qildi | START → kotirovka ${match.elapsedMs} ms"
        handoff.signal?.spreadToAtr(quote)?.let { ratio ->
            fusionAuditReport += "\nmt5_spread_to_oanda_atr_m5=$ratio"
        }
        fusionAuditReport += "\nmt5_quote=CHART_OCR symbol=$symbol oanda_symbol=OANDA:${match.oandaSymbol} start_to_quote_ms=${match.elapsedMs}" +
            "\noanda_fresh_chart_timeframes=$timeframes\nbroker_execution=NOT_SENT"
    }

    private fun advanceStartSymbolSelection(
        screen: Mt5Screen, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int, windowId: Int
    ) {
        val evidence = startMt5Evidence ?: return
        val target = evidence.signal?.brokerSymbol ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (evidence.expired(now) || isTurboRunning || startMt5Navigation.activeGoal != null) return
        when (startSymbolStep) {
            StartSymbolStep.CHART -> {
                if (screen != Mt5Screen.CHART) return
                val current = exactMt5ChartSymbol(boxes, w, h) {
                    evidence.recognizes(it) || MarketIntelEngine.isAllowedAsset(it)
                } ?: return
                if (current == target) return
                val header = boxes.singleOrNull { box ->
                    isMt5ChartHeader(box, w, h) &&
                        FusionExactMt5Switch.observedSymbol(listOf(box.text)) { it == current } == current
                } ?: return
                if (dispatchStartNavigationTap(header.rect, windowId)) {
                    startSymbolStep = StartSymbolStep.DROPDOWN
                }
            }
            StartSymbolStep.DROPDOWN -> {
                if (screen != Mt5Screen.SYMBOL_MENU) return
                val rows = collectDropdownSymbols(nodes, boxes, w, h, exactLabels = true)
                val row = FusionMt5RowGeometry.select(target, rows, { it.text }, {
                    FusionScreenRect(it.rect.left, it.rect.top, it.rect.right, it.rect.bottom)
                }) ?: return
                if (dispatchStartNavigationTap(row.rect, windowId)) {
                    startSymbolStep = StartSymbolStep.VERIFY_CHART
                }
            }
            StartSymbolStep.VERIFY_CHART -> Unit
        }
    }

    private fun dispatchStartNavigationTap(rect: Rect, windowId: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != "net.metaquotes.metatrader5" || root.windowId != windowId ||
            rect.isEmpty || !overlayAllowsTouch(rect.centerX(), rect.centerY())) return false
        val path = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L)).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun exactMt5ChartSymbol(
        boxes: List<OcrBox>, width: Int, height: Int,
        recognized: (String) -> Boolean = MarketIntelEngine::isAllowedAsset
    ): String? {
        val header = boxes.filter { isMt5ChartHeader(it, width, height) }.map { it.text }
        return FusionExactMt5Switch.observedSymbol(header, recognized)
    }

    private fun isMt5ChartHeader(box: OcrBox, width: Int, height: Int): Boolean =
        box.rect.top in (height * 0.155).toInt()..(height * 0.235).toInt() &&
            box.rect.centerX() < width * 0.52

    private fun tryStartAutoSwitch(curBase: String, localConfidence: Int, forceLeaveCurrent: Boolean): Boolean {
        val now = System.currentTimeMillis()
        unavailableBases.entries.removeIf { it.value <= now }

        if (now - lastSwitchAttemptTime < 18_000L) return false
        if (!forceLeaveCurrent && now < manualHoldUntilMs) return false

        val topPick = MarketIntelEngine.getTopPick(unavailableBases.keys) ?: return false
        val notAllowedCurrent = curBase.isEmpty()

        if (!notAllowedCurrent && !forceLeaveCurrent) {
            if (topPick.baseSymbol == curBase) return false
            if (now - lastSwitchTime < 35_000L) return false
            if (localConfidence >= 74) return false
            if (topPick.score < 74 || topPick.direction.startsWith("FLET")) return false
            val curWebScore = MarketIntelEngine.latestPicks[curBase]?.score ?: 0
            if (topPick.score < curWebScore + 6) return false
        } else if (topPick.baseSymbol == curBase) {
            return false
        }

        switchStage = SwitchStage.OPEN_DROPDOWN
        targetSwitchBase = topPick.baseSymbol
        targetSwitchLabel = topPick.mt5Symbol
        switchStartedAt = now
        lastSwitchAttemptTime = now
        switchRetries = 0
        switchScrollCount = 0
        xrayHoldUntilMs = now + 9_500L
        FloatingOverlayService.setXRayMode(true)
        lastStatusMsg = "🌐 Kuchli signal: ${topPick.mt5Symbol} (${topPick.score}% ${topPick.direction}) — o‘tilmoqda..."
        return true
    }

    private fun runAssetSwitchFlow(
        nodes: List<NodeInfo>, boxes: List<OcrBox>, dropSyms: List<OcrBox>, w: Int, h: Int, screen: Mt5Screen
    ) {
        if (!isTurboRunning || positionsLockedInMemory) {
            resetSwitch()
            return
        }
        if (screen != Mt5Screen.CHART && screen != Mt5Screen.SYMBOL_MENU) {
            resetSwitch()
            return
        }

        when (switchStage) {
            SwitchStage.OPEN_DROPDOWN -> {
                if (screen == Mt5Screen.SYMBOL_MENU) {
                    switchStage = SwitchStage.FIND_AND_TAP_TARGET
                    runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen)
                    return
                }
                val r = lastSymRect
                val tx = if (r != null && r.left < (w * 0.25).toInt()) r.centerX().toFloat().coerceIn(w * 0.05f, w * 0.14f) else (w * 0.10f)
                val ty = if (r != null && r.top in (h * 0.162).toInt()..(h * 0.205).toInt()) r.centerY().toFloat() else (h * 0.183f)
                lastStatusMsg = "🌐 Aktiv ro‘yxati ochilmoqda ($targetSwitchLabel)..."
                tap(tx, ty)
                switchStage = SwitchStage.FIND_AND_TAP_TARGET
                switchStartedAt = System.currentTimeMillis()
            }

            SwitchStage.FIND_AND_TAP_TARGET -> {
                if (screen != Mt5Screen.SYMBOL_MENU) {
                    if (++switchRetries <= 1) switchStage = SwitchStage.OPEN_DROPDOWN
                    else { lastSwitchAttemptTime = System.currentTimeMillis(); resetSwitch() }
                    return
                }

                // Retain raw, uncollapsed observations for exact target selection.
                // The legacy dropdown list is only a screen-classifier hint.
                val rawRows = collectDropdownSymbols(nodes, boxes, w, h, exactLabels = true)
                val targetBox = FusionMt5RowGeometry.select(targetSwitchLabel, rawRows,
                    { it.text }, { FusionScreenRect(it.rect.left, it.rect.top, it.rect.right, it.rect.bottom) })
                if (targetBox != null) {
                    lastStatusMsg = "🌐 Tanlanmoqda: $targetSwitchLabel..."
                    tap(targetBox.rect.centerX().toFloat(), targetBox.rect.centerY().toFloat())
                    switchStage = SwitchStage.VERIFY_SWITCHED
                    switchStartedAt = System.currentTimeMillis()
                    return
                }

                if (switchScrollCount < 2) {
                    lastStatusMsg = "🌐 Ro‘yxatda $targetSwitchLabel qidirilmoqda (pastga)..."
                    swipeVertical(w * 0.12f, h * 0.74f, h * 0.28f)
                    switchScrollCount++
                    switchStartedAt = System.currentTimeMillis()
                } else if (switchScrollCount < 4) {
                    lastStatusMsg = "🌐 Ro‘yxatda $targetSwitchLabel qidirilmoqda (tepaga)..."
                    swipeVertical(w * 0.12f, h * 0.28f, h * 0.74f)
                    switchScrollCount++
                    switchStartedAt = System.currentTimeMillis()
                } else {
                    unavailableBases[targetSwitchBase] = System.currentTimeMillis() + 600_000L
                    lastSwitchAttemptTime = System.currentTimeMillis()
                    lastStatusMsg = "$targetSwitchLabel MT5 ro‘yxatida topilmadi"
                    resetSwitch()
                }
            }

            SwitchStage.VERIFY_SWITCHED -> {
                if (screen == Mt5Screen.CHART) {
                    // Do not use the legacy header parser here: it synthesizes
                    // broker suffixes and guesses from instrument descriptions.
                    val yMin = (h * 0.155).toInt()
                    val yMax = (h * 0.235).toInt()
                    val xMax = (w * 0.52).toInt()
                    val labels = nodes.filter { it.rect.top in yMin..yMax && it.rect.centerX() < xMax }.map { it.text } +
                        boxes.filter { it.rect.top in yMin..yMax && it.rect.centerX() < xMax }.map { it.text }
                    val now = System.currentTimeMillis()
                    lastSwitchAttemptTime = now
                    lastObservedChartSym = ""
                    lastObservedChartPrice = 0.0
                    openSignalStreak = 0
                    lastOpenSignalAction = ""
                    if (FusionExactMt5Switch.confirmed(targetSwitchLabel, labels) { MarketIntelEngine.isAllowedAsset(it) }) {
                        lastSwitchTime = now
                        lastBotSwitchCompletedAt = now
                        lastObservedChartSym = targetSwitchLabel
                        beep(true)
                        lastStatusMsg = "✅ O‘tildi: $targetSwitchLabel — Quant tahlil faol!"
                    } else {
                        lastStatusMsg = "$targetSwitchLabel: grafikdagi aniq aktiv tasdiqlanmadi"
                    }
                    resetSwitch()
                } else if (++switchRetries >= 3) {
                    lastSwitchAttemptTime = System.currentTimeMillis()
                    resetSwitch()
                }
            }

            SwitchStage.IDLE -> {}
        }
    }

    private fun executeOrdersBurst(symbol: String, cnt: Int, cx: Float, cy: Float, side: String, priceStr: String) {
        val epoch=runEpoch.snapshot() ?: return
        val root=rootInActiveWindow ?: return
        if (root.packageName?.toString()!="net.metaquotes.metatrader5") return
        val expectedWindow=root.windowId
        val ob = FloatingOverlayService.overlayBounds
        val needPass = !ob.isEmpty && ob.contains(cx.toInt(), cy.toInt())
        serviceScope.launch(Dispatchers.Main.immediate) {
            if (orderBurstInProgress || !canDispatchOrder(epoch,expectedWindow)) return@launch
            orderBurstInProgress = true
            val overlayOwner = Any()
            var overlayHeld = false
            val overlayLifetime = FusionBurstOverlayLifetime {
                if (overlayHeld) FloatingOverlayService.releaseOverlayForBurst(overlayOwner)
            }
            var completed = 0
            try {
                if (needPass) {
                    overlayHeld = FloatingOverlayService.holdOverlayForBurst(overlayOwner)
                    if (!overlayHeld) return@launch
                    delay(60L)
                }
                for (i in 1..cnt) {
                    if (symbol != lastObservedChartSym || fusionDiagnostic?.matchesLeader(symbol,side,
                            android.os.SystemClock.elapsedRealtime()) != true || cnt != sessionOrders || !canDispatchOrder(epoch,expectedWindow)) break
                    // Wait for the physical gesture result before another
                    // gesture. Completion does NOT certify broker execution.
                    val result=withTimeoutOrNull(1500L) {
                        dispatchObservedOrderTap(cx,cy,epoch,expectedWindow,overlayLifetime)
                    }
                    if (!runEpoch.allows(epoch)) break
                    if (result!=true) {
                        orderGestureStatus=if (result==null)
                            "Android javobi kelmadi; broker ijrosi noma'lum"
                        else "Android harakati rad/bekor; broker ijrosi noma'lum"
                        lastStatusMsg=orderGestureStatus
                        if (result == null) {
                            android.widget.Toast.makeText(this@Mt5AccessibilityService,
                                "Buyruq natijasi noma’lum. Yangi bitimlar bloklandi. MT5 Trade ni tekshiring.",
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                        break
                    }
                    completed++
                    orderGestureStatus="Android harakati $completed/$cnt; broker ijrosi noma'lum"
                    lastStatusMsg="$side @ $priceStr | "+orderGestureStatus
                    if (i<cnt) delay(280L)
                }
            } finally {
                overlayLifetime.endBurst()
                orderBurstInProgress = false
            }
        }
    }

    private fun canDispatchOrder(epoch: Long,windowId: Int): Boolean {
        if (unresolvedClose || !runEpoch.allows(epoch) || currentScreen!=Mt5Screen.CHART ||
            closeStage!=CloseStage.IDLE || switchStage!=SwitchStage.IDLE) return false
        val root=try { rootInActiveWindow } catch (_: RuntimeException) { null }
        return root!=null && root.packageName?.toString()=="net.metaquotes.metatrader5" &&
            root.windowId==windowId
    }

    private fun analyzeHistoryScreen(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int) {
        val profit = readRightValueByLabel(nodes, listOf("ПРИБЫЛЬ", "PROFIT"), w, h)
        val bal = readRightValueByLabel(nodes, listOf("БАЛАНС", "BALANCE"), w, h)
        if (bal != null && bal > 1.0) knownAccountBalance = bal

        val closedRows = scanPositions(bmp, scale, nodes, boxes, w, h)
        val wins = closedRows.count { it.pnl > 0.001 }
        val losses = closedRows.count { it.pnl < -0.001 }

        screenContextLabel = "TARIX (TAHLIL)"
        val profStr = profit?.let { fmtUsd(it) } ?: "--"
        val balStr = bal?.let { "${fmt2(it)}$" } ?: "${fmt2(knownAccountBalance)}$"
        screenInsightLine = "Tarix foyda: $profStr | Balans: $balStr"
        lastStatusMsg = if (closedRows.isNotEmpty()) {
            "Ko‘ringan bitimlar: $wins yutuq / $losses zarar (Чарты ga o‘ting)"
        } else {
            "Tarix bo‘limi tahlil qilinmoqda (Чарты ga o‘ting)"
        }
    }

    private fun analyzeIndicatorsScreen(nodes: List<NodeInfo>, boxes: List<OcrBox>, h: Int) {
        val header = extractHeaderTitle(nodes, boxes, h, "Indikatorlar")
        val indNames = nodes.filter {
            it.rect.top in (h * 0.17).toInt()..(h * 0.80).toInt() &&
                !it.upper.contains("ГЛАВНЫЙ ГРАФИК") && !it.upper.contains("MAIN CHART") &&
                it.text.length >= 3
        }.map { it.text }.distinct().take(3)

        screenContextLabel = "INDIKATORLAR"
        screenInsightLine = if (indNames.isNotEmpty()) "Faol: ${indNames.joinToString(", ")}" else "$header | Qo‘shimcha indikator yo‘q"
        lastStatusMsg = "Indikatorlar oynasi tahlil qilindi (robot aralashmaydi)"
    }

    private fun extractHeaderTitle(nodes: List<NodeInfo>, boxes: List<OcrBox>, h: Int, fallback: String): String {
        val n = nodes.firstOrNull {
            it.rect.top in (h * 0.04).toInt()..(h * 0.13).toInt() && it.text.length >= 3 && !it.text.contains(":")
        }
        if (n != null) return n.text
        val b = boxes.firstOrNull {
            it.rect.top in (h * 0.04).toInt()..(h * 0.13).toInt() && it.text.length >= 3 && !it.text.contains(":")
        }
        return b?.text ?: fallback
    }

    private fun readRightValueByLabel(nodes: List<NodeInfo>, labels: List<String>, w: Int, h: Int): Double? {
        val lbl = nodes.firstOrNull { n -> labels.any { k -> n.upper.contains(k) } } ?: return null
        val right = nodes.filter {
            it.rect.centerX() > w * 0.50 && abs(it.rect.centerY() - lbl.rect.centerY()) <= (h * 0.032).toInt()
        }.minByOrNull { abs(it.rect.centerY() - lbl.rect.centerY()) }
        return right?.let { parsePnl(it.upper) }
    }

    private fun readFrameTradePnl(bmp: Bitmap, scale: Float, boxes: List<OcrBox>, height: Int): Double? =
        FusionCloseEvidence.consistentTotal(boxes.filter { it.rect.top < height * 0.14 }
            .mapNotNull { FusionCloseEvidence.usdTotal(it.text,detectRectTextColor(bmp,it.rect,scale).name) })

    private fun readVerifiedTradePnl(
        bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, positions: List<PosRow>, h: Int
    ): Double? {
        // A visible subset of positions is not an account-wide total.
        val frame = boxes.filter { it.rect.top < (h * 0.14).toInt() && it.upper.contains("USD") }
            .mapNotNull { FusionCloseEvidence.usdTotal(it.text,detectRectTextColor(bmp,it.rect,scale).name) }.distinct()
        val accessible = nodes.filter { it.rect.top < (h * 0.14).toInt() && it.upper.contains("USD") }
            .mapNotNull { FusionCloseEvidence.usdTotal(it.text,detectRectTextColor(bmp,it.rect,scale).name) }
        return FusionCloseEvidence.consistentTotal(frame + accessible)
    }

    private fun extractLotValue(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, barTop: Int, barBot: Int): Double {
        val xMin = (w * 0.37).toInt()
        val xMax = (w * 0.63).toInt()
        for (n in nodes) {
            if (n.rect.centerX() in xMin..xMax && n.rect.centerY() in barTop..barBot) {
                val clean = n.upper.replace(",", ".").trim()
                lotRegex.find(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { if (it in 0.01..99.0) return it }
            }
        }
        for (b in boxes) {
            if (b.rect.centerX() in xMin..xMax && b.rect.centerY() in barTop..barBot) {
                val clean = b.upper.replace(",", ".").trim()
                lotRegex.find(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { if (it in 0.01..99.0) return it }
            }
        }
        return 0.0
    }

    private fun updateKnownBalanceFromTradeScreen(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int) {
        readRightValueByLabel(nodes, listOf("БАЛАНС", "BALANCE"), w, h)?.let {
            if (it > 0.0) { knownAccountBalance = it; return }
        }
        for (b in boxes) {
            if (b.rect.top in (h * 0.12).toInt()..(h * 0.165).toInt() && b.rect.centerX() > w * 0.50) {
                val v = parsePnl(b.upper)
                if (v != null && v > 0.0) { knownAccountBalance = v; return }
            }
        }
    }

    private fun startClose(reason: String, pnl: Double, stage: CloseStage) {
        if (!isTurboRunning) return
        runEpoch.invalidate()
        closeEpoch = runEpoch.snapshot() ?: return
        closeStage = stage
        closeStartedAt = android.os.SystemClock.elapsedRealtime()
        closeRetries = 0
        val attemptEpoch = closeEpoch
        uiHandler.postDelayed({
            if (runEpoch.allows(attemptEpoch) && closeStage != CloseStage.IDLE &&
                closeStage != CloseStage.TO_CHART && closeStage != CloseStage.VERIFY_CLOSED &&
                closeStage != CloseStage.VERIFY_MANUALLY) {
                FloatingOverlayService.setXRayMode(false)
                lastStatusMsg = "MT5 yopilishi tasdiqlanmadi. Pozitsiyalarni qo‘lda tekshiring!"
                android.widget.Toast.makeText(this@Mt5AccessibilityService,lastStatusMsg,
                    android.widget.Toast.LENGTH_LONG).show()
                beep(false)
            }
        }, 8_000L)
        closeReason = reason
        closePnl = pnl
        xrayHoldUntilMs = System.currentTimeMillis() + 5500L
        FloatingOverlayService.setXRayMode(true)
    }

    private fun runStrictBulkClose(
        bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, full: String, w: Int, h: Int, screen: Mt5Screen
    ) {
        if (!isTurboRunning || (!autoCloseEnabled && !unresolvedClose)) { resetClose(); return }
        val foreground = rootInActiveWindow?.packageName?.toString()
        if (foreground != "net.metaquotes.metatrader5") {
            lastStatusMsg = "SL/TP: MT5 faol oynasi tasdiqlanmadi"
            return
        }
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        if (closeStage == CloseStage.VERIFY_CLOSED &&
            FusionCloseEvidence.verificationTimedOut(closeStartedAt,android.os.SystemClock.elapsedRealtime())) {
            closeStage = CloseStage.VERIFY_MANUALLY
            FloatingOverlayService.setXRayMode(false)
        }
        if (closeStage == CloseStage.VERIFY_MANUALLY) {
            lastStatusMsg = "Yopilish tasdiqlanmadi. MT5 Trade ni tekshiring. Yangi bitimlar to‘xtatilgan."
            if (screen != Mt5Screen.TRADE) return
        }
        if (closeStage == CloseStage.VERIFY_CLOSED) {
            lastStatusMsg = "SL/TP: MT5 yopish natijasi kutilmoqda"
            if (screen == Mt5Screen.CHART && closeRetries < 2 &&
                android.os.SystemClock.elapsedRealtime()-closeStartedAt >= 1000L*(closeRetries+1)) {
                closeRetries++
                clickBottomTabNode(isTrade=true,w=w,h=h)
            }
            if (screen != Mt5Screen.TRADE) return
        }

        if (screen == Mt5Screen.BULK_MENU) {
            if (closeStage != CloseStage.WAIT_BULK_MENU) {
                lastStatusMsg = "SL/TP: menyu holati tasdiqlanmagan; qo'lda tekshiring"
                return
            }
            if (!recordUnresolvedClose(true)) return
            val dispatch = clickCloseAllNode(boxes,w,h)
            if (dispatch == CloseDispatch.ACCEPTED) {
                lastStatusMsg = "$label -> 'Закрыть все позиции' bosildi"
                closeRetries = 0
                closeStage = CloseStage.VERIFY_CLOSED
                FloatingOverlayService.setXRayMode(false)
                closeStartedAt = android.os.SystemClock.elapsedRealtime()
            } else {
                if (dispatch == CloseDispatch.NOT_SENT && recordUnresolvedClose(false)) {
                    lastStatusMsg = "MT5 yopish tugmasi tasdiqlanmadi. Menyuni qo‘lda tekshiring."
                    resetClose()
                }
                else {
                    closeStage = CloseStage.VERIFY_MANUALLY
                    FloatingOverlayService.setXRayMode(false)
                }
            }
            return
        }

        if (screen != Mt5Screen.CHART && screen != Mt5Screen.TRADE) { resetClose(); return }

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (screen == Mt5Screen.TRADE) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                } else if (screen == Mt5Screen.CHART) {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    if (!clickBottomTabNode(isTrade = true, w = w, h = h)) lastStatusMsg = "MT5 tabini qo‘lda tekshiring"
                    closeRetries++
                } else resetClose()
            }

            CloseStage.TAP_BULK_DOTS -> {
                if (screen != Mt5Screen.TRADE) { resetClose(); return }
                updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)

                val positions = scanPositions(bmp, scale, nodes, boxes, w, h)
                if (positions.isEmpty() && !hasOpenPositionRows(nodes,boxes)) {
                    lastStatusMsg = "SL/TP: pozitsiya qatorlari o'qilmadi; qo'lda tekshiring"
                    return
                }

                val realCount = if (positions.isNotEmpty()) positions.size else activeOrderCount.coerceAtLeast(1)
                activeOrderCount = realCount

                val realPnl = readFrameTradePnl(bmp,scale,boxes,h)
                if (realPnl == null) {
                    lastStatusMsg = "SL/TP: umumiy USD PnL o'qilmadi! Qo'lda tekshiring"
                    return
                }
                val verifiedCount = verifiedTradeCount(bmp,scale,boxes,w,h,realPnl)
                verifiedPositionCount = verifiedCount
                if (verifiedCount == null) {
                    lastStatusMsg = "TP/SL: MT5 pozitsiyalarining to‘liq soni tasdiqlanmadi"
                    return
                }
                val verifiedReason = FusionCloseEvidence.closeReason(realPnl,verifiedCount)
                if (verifiedReason == null) {
                    lastStatusMsg = "MT5 Trade jami natijasi yopish chegarasiga yetmagan"
                    if (returnFromProbe && autoReturnToChart) clickBottomTabNode(isTrade=false,w=w,h=h)
                    resetClose()
                    return
                }
                closePnl = realPnl
                closeReason = verifiedReason

                val now = android.os.SystemClock.elapsedRealtime()
                if (lastPositionsMenuAttemptAtMs?.let { now - it < 15_000L } == true) {
                    lastStatusMsg = "MT5 menyu holati noaniq. Qayta tekshiruv kutilmoqda."
                    resetClose()
                    return
                }
                lastPositionsMenuAttemptAtMs = now
                val tappedDots = clickPositionsDotsNode(w)

                if (tappedDots) {
                    closeRetries = 0
                    lastStatusMsg = "$label -> Позиции (...) bosildi, menyu kutilmoqda..."
                    closeStage = CloseStage.WAIT_BULK_MENU
                    closeStartedAt = android.os.SystemClock.elapsedRealtime()
                } else resetClose()
            }

            CloseStage.WAIT_BULK_MENU -> {
                lastStatusMsg = "MT5 guruh menyusi tasdiqlanishi kutilmoqda"
            }

            CloseStage.VERIFY_CLOSED, CloseStage.VERIFY_MANUALLY -> {
                if (screen == Mt5Screen.TRADE) {
                    updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
                    val remaining = scanPositions(bmp, scale, nodes, boxes, w, h)
                    val explicitEmpty = boxes.map { it.upper }.any {
                        it.trim() in setOf("NO OPEN POSITIONS","NO POSITIONS","НЕТ ОТКРЫТЫХ ПОЗИЦИЙ","НЕТ ПОЗИЦИЙ")
                    }
                    if (FusionCloseEvidence.confirmedFlat(screen == Mt5Screen.TRADE, explicitEmpty,
                        remaining.isNotEmpty() || hasOpenPositionRows(nodes,boxes) ||
                            boxes.any { it.rect.top < h*0.14 && FusionCloseEvidence.nonzeroUsd(it.text) },
                        readFrameTradePnl(bmp,scale,boxes,h))) {
                        if (!recordUnresolvedClose(false)) return
                        verifiedPositionCount = null
                        positionsLockedInMemory = false; positionLockUntilMs = 0L; activeOrderCount = sessionOrders
                        lastSwitchTime = 0L; manualHoldUntilMs = 0L
                        if (closeStage == CloseStage.VERIFY_CLOSED) {
                            if (closeReason == "TP") tpClosedCount++ else slClosedCount++
                            beep(closeReason == "TP")
                        }
                        lastStatusMsg = "MT5 ochiq pozitsiya ko‘rsatmayapti"
                        if (closeStage == CloseStage.VERIFY_MANUALLY) resetClose()
                        else {
                            closeStage = CloseStage.TO_CHART
                            closeStartedAt = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                } else resetClose()
            }

            CloseStage.TO_CHART -> {
                if (screen == Mt5Screen.TRADE && autoReturnToChart && isTurboRunning) {
                    updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
                    lastStatusMsg = "Barchasi yopildi! Grafikga qaytilmoqda..."
                    if (!clickBottomTabNode(isTrade = false, w = w, h = h)) lastStatusMsg = "MT5 tabini qo‘lda tekshiring"
                }
                resetClose()
            }

            CloseStage.IDLE -> {}
        }
    }

    private fun uniqueMt5Control(
        match: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != "net.metaquotes.metatrader5") return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var result: AccessibilityNodeInfo? = null
        var visited = 0
        while (queue.isNotEmpty()) {
            if (++visited > 280) return null
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            if (match(node)) {
                if (result != null) return null
                result = node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return result
    }

    private fun clickBottomTabNode(isTrade: Boolean, w: Int, h: Int): Boolean {
        val matches: (AccessibilityNodeInfo) -> Boolean = { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            val center = if (isTrade) 0.50 else 0.30
            bounds.top >= h * 0.83 && kotlin.math.abs(bounds.centerX() - w * center) <= w * 0.10 &&
                listOf(node.text,node.contentDescription).any {
                    FusionCloseEvidence.isBottomTab(it?.toString().orEmpty(),isTrade)
                }
        }
        val tab = uniqueMt5Control(matches) ?: return false
        return performMt5Control(tab,matches) == CloseDispatch.ACCEPTED
    }

    private fun clickPositionsDotsNode(screenW: Int): Boolean {
        val matches: (AccessibilityNodeInfo) -> Boolean = { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            val parent = node.parent
            !bounds.isEmpty && bounds.centerX() > screenW * 0.80 &&
                listOf(node.text,node.contentDescription).any {
                    FusionCloseEvidence.isPositionsMenu(it?.toString().orEmpty())
                } && parent != null && (0 until parent.childCount).any {
                    FusionCloseEvidence.isPositionsTitle(parent.getChild(it)?.text?.toString().orEmpty())
                }
        }
        val menu = uniqueMt5Control(matches) ?: return false
        return performMt5Control(menu,matches) == CloseDispatch.ACCEPTED
    }

    private fun clickCloseAllNode(boxes: List<OcrBox>, w: Int, h: Int): CloseDispatch {
        // OCR corroborates the native control; its coordinates are never used to tap.
        val evidence = FusionCloseEvidence.closeAllBounds(boxes.map {
            FusionLocatedText(it.text,FusionScreenRect(it.rect.left,it.rect.top,it.rect.right,it.rect.bottom))
        },w,h) ?: return CloseDispatch.NOT_SENT
        val matches: (AccessibilityNodeInfo) -> Boolean = { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            Rect.intersects(bounds,Rect(evidence.left,evidence.top,evidence.right,evidence.bottom)) &&
                listOf(node.text,node.contentDescription).any {
                    FusionCloseEvidence.exactCloseAll(it?.toString().orEmpty())
                }
        }
        val label = uniqueMt5Control(matches) ?: return CloseDispatch.NOT_SENT
        return performMt5Control(label,matches)
    }

    private fun performMt5Control(
        label: AccessibilityNodeInfo,
        matches: (AccessibilityNodeInfo) -> Boolean
    ): CloseDispatch {
        if (!runEpoch.allows(closeEpoch) || !autoCloseEnabled ||
            !label.refresh() || !label.isVisibleToUser || !label.isEnabled || !matches(label)) {
            return CloseDispatch.NOT_SENT
        }
        val target = if (label.isClickable) label else label.parent
            ?.takeIf { it.childCount == 1 && it.getChild(0) == label } ?: return CloseDispatch.NOT_SENT
        val root = rootInActiveWindow ?: return CloseDispatch.NOT_SENT
        if (root.packageName?.toString() != "net.metaquotes.metatrader5" ||
            label.windowId != root.windowId || target.windowId != root.windowId ||
            !target.refresh() || !target.isVisibleToUser || !target.isEnabled || !target.isClickable ||
            (target != label && (target.childCount != 1 || target.getChild(0) != label))) {
            return CloseDispatch.NOT_SENT
        }
        return if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) CloseDispatch.ACCEPTED
        else CloseDispatch.UNCERTAIN
    }

    private fun verifiedTradeCount(
        bmp: Bitmap, scale: Float, boxes: List<OcrBox>, width: Int, height: Int, total: Double?
    ): Int? {
        if (total == null) return null
        val heading = boxes.singleOrNull { FusionCloseEvidence.isPositionsTitle(it.text) } ?: return null
        val footer = height * 0.84
        val rows = boxes.filter { posRowRegex.containsMatchIn(it.text) && !FusionCloseEvidence.isPendingOrder(it.text) }
        if (rows.any { it.rect.top < heading.rect.bottom || it.rect.bottom >= footer ||
                it.rect.centerX() >= width * 0.65 }) return null

        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != "net.metaquotes.metatrader5") return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty()) {
            if (++visited > 280) return null
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (node.isScrollable && bounds.top < footer && bounds.bottom > heading.rect.bottom &&
                node.actionList.any { it.id in positionScrollActions }) return null
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }

        val usedValues = mutableSetOf<Rect>()
        val pnls = rows.map { row ->
            val value = boxes.singleOrNull {
                it.rect.centerX() >= width * 0.65 &&
                    it.rect.centerY() in row.rect.top..row.rect.bottom &&
                    FusionCloseEvidence.rowPnl(it.text,detectRectTextColor(bmp,it.rect,scale).name) != null
            } ?: return null
            if (!usedValues.add(value.rect)) return null
            FusionCloseEvidence.rowPnl(value.text,detectRectTextColor(bmp,value.rect,scale).name) ?: return null
        }
        return FusionCloseEvidence.positionCount(total,pnls,complete=true)
    }

    private fun hasOpenPositionRows(nodes: List<NodeInfo>,boxes: List<OcrBox>): Boolean =
        nodes.any { posRowRegex.containsMatchIn(it.text) && !FusionCloseEvidence.isPendingOrder(it.text) } ||
            boxes.any { posRowRegex.containsMatchIn(it.text) && !FusionCloseEvidence.isPendingOrder(it.text) }

    private fun scanPositions(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int): List<PosRow> {
        val tol = (h * 0.035).toInt()
        val combined = mutableListOf<OcrBox>()
        nodes.forEach { combined.add(OcrBox(it.text, it.upper, it.rect)) }
        boxes.forEach { combined.add(it) }

        return combined.filter { it.rect.top in (h * 0.24).toInt()..(h * 0.84).toInt() && it.rect.centerX() < w * 0.65 }
            .filterNot { FusionCloseEvidence.isPendingOrder(it.text) }
            .mapNotNull { b -> posRowRegex.find(b.text)?.let { Pair(it.groupValues[1], b.rect) } }
            .distinctBy { it.second.centerY() / 28 }
            .mapNotNull { (sym, rect) ->
                val right = combined.filter { it.rect.centerX() >= w * 0.65 && abs(it.rect.centerY() - rect.centerY()) <= tol }
                    .minByOrNull { abs(it.rect.centerY() - rect.centerY()) }
                right?.let { rb ->
                    parsePnl(rb.upper)?.let { v ->
                        val signed = applyColorSign(v, detectRectTextColor(bmp, rb.rect, scale))
                        PosRow(sym, signed, rect)
                    }
                }
            }
    }

    private fun readChartBadge(bmp: Bitmap, scale: Float, boxes: List<OcrBox>, w: Int, h: Int): Double? {
        val values = boxes.filter {
            it.rect.centerX() in (w*0.40).toInt()..(w*0.60).toInt() &&
                it.rect.top >= h*0.84 && it.rect.bottom <= h*0.96
        }.mapNotNull { FusionCloseEvidence.rowPnl(it.text,detectRectTextColor(bmp,it.rect,scale).name) }
        return FusionCloseEvidence.consistentTotal(values)
    }

    private fun extractChartPnlStrict(
        bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int
    ): Triple<Double?, Boolean, Int> {
        val linePnls = boxes
            .filter { it.rect.top in (h * 0.17).toInt()..(h * 0.83).toInt() }
            .mapNotNull { b -> chartPnlRegex.find(b.text)?.let { m -> parsePnl(m.groupValues[1])?.let { Pair(b.rect.centerY(), it) } } }
            .distinctBy { it.first / 30 }
            .map { it.second }

        val hasLineOrder = linePnls.isNotEmpty()

        // Never allow a neighboring tab label to mask a signed PnL badge.
        // The chart badge is a trigger to inspect Trade, not close authorization.
        fun inBadge(r: Rect) = r.centerX() in (w*0.40).toInt()..(w*0.60).toInt() &&
            r.top >= (h*0.84).toInt() && r.bottom <= (h*0.96).toInt()
        val matchingBoxes = boxes.filter { inBadge(it.rect) &&
            FusionCloseEvidence.signedBadge(it.text) != null }
        val matchingNodes = nodes.filter { inBadge(it.rect) &&
            FusionCloseEvidence.signedBadge(it.text) != null }
        val badgeValues = (matchingBoxes.map { FusionCloseEvidence.signedBadge(it.text) } +
            matchingNodes.map { FusionCloseEvidence.signedBadge(it.text) }).distinct()
        if (badgeValues.size > 1) return Triple(null,true,activeOrderCount)
        val tabBox = matchingBoxes.firstOrNull()
        val tabNode = if (tabBox == null) matchingNodes.firstOrNull() else null

        val tabRect = tabBox?.rect ?: tabNode?.rect
        val rawStr = (tabBox?.upper ?: tabNode?.upper)?.trim()
        val tabVal = rawStr?.let { FusionCloseEvidence.signedBadge(it) }

        if (tabRect != null && rawStr != null && tabVal != null) {
            val color = detectRectTextColor(bmp, tabRect, scale)
            val isNegativeText = rawStr.startsWith("-") || rawStr.startsWith("−") || rawStr.startsWith("–")
            val hasExplicitSign = isNegativeText || rawStr.startsWith("+")

            val looksLikeKnownBalance = !hasExplicitSign && !hasLineOrder &&
                knownAccountBalance > 10.0 && abs(tabVal) > 10.0 &&
                abs(abs(tabVal) - knownAccountBalance) / knownAccountBalance < 0.05

            if ((color == PillColor.GRAY && !isNegativeText) || looksLikeKnownBalance) {
                if (!hasLineOrder) {
                    knownAccountBalance = abs(tabVal)
                    return Triple(null, false, 0)
                }
                return Triple(linePnls.sum(), true, activeOrderCount)
            }

            return Triple(tabVal, true, activeOrderCount)
        }

        if (hasLineOrder) return Triple(linePnls.sum(), true, activeOrderCount)
        return Triple(null, false, 0)
    }

    private fun applyColorSign(v: Double, color: PillColor): Double = when {
        v < 0 -> v
        color == PillColor.RED -> -abs(v)
        else -> v
    }

    private fun scanQuotes(boxes: List<OcrBox>, w: Int, h: Int): List<QuoteRawItem> {
        val tol = (h * 0.045).toInt()
        val syms = boxes.filter { it.rect.top in (h * 0.12).toInt()..(h * 0.88).toInt() && it.rect.centerX() < w * 0.44 }
            .mapNotNull { b ->
                val m = pureSymRegex.find(b.text)
                if (m != null && MarketIntelEngine.isAllowedAsset(m.groupValues[1])) Pair(m.groupValues[1], b.rect) else null
            }

        return syms.mapNotNull { (sym, rect) ->
            var low = 0.0; var high = 0.0
            val prices = mutableListOf<Pair<Int, Double>>()
            for (rb in boxes.filter { it.rect.centerX() >= w * 0.44 && abs(it.rect.centerY() - rect.centerY()) <= tol }) {
                if (rb.upper.contains("L:") || rb.upper.contains("H:")) {
                    val p = rb.upper.split("H:")
                    low = parsePrice(p[0].replace("L:", ""))
                    if (p.size > 1) high = parsePrice(p[1])
                } else {
                    val v = parsePrice(rb.upper)
                    if (v > 0.0) prices.add(Pair(rb.rect.left, v))
                }
            }
            val sorted = prices.sortedBy { it.first }
            val bid = sorted.getOrNull(0)?.second ?: 0.0
            val ask = sorted.getOrNull(1)?.second ?: bid
            if (bid > 0.0 && ask >= bid) QuoteRawItem(sym, bid, ask, low, high) else null
        }
    }

    private fun parsePnl(raw: String): Double? {
        val clean = raw.replace("−", "-").replace("–", "-").replace("—", "-").replace(",", ".")
            .replace(Regex("""([+-])\s+"""), "$1").replace(" ", "").trim()
        return signedPnlRegex.find(clean)?.value?.toDoubleOrNull()
    }

    private fun parsePrice(raw: String): Double {
        val clean = raw.replace("\n", "").replace(" ", "").replace(",", ".").replace("O", "0").replace("I", "1").replace("L", "1").trim()
        return decRegex.find(clean)?.value?.toDoubleOrNull() ?: intRegex.find(clean)?.value?.toDoubleOrNull() ?: 0.0
    }

    private fun fmt2(v: Double) = String.format(Locale.US, "%.2f", v)
    private fun fmtUsd(v: Double) = String.format(Locale.US, "%s%.2f$", if (v > 0.0001) "+" else "", v)

    private fun overlayAllowsTouch(x: Int,y: Int): Boolean =
        !FloatingOverlayService.overlayBounds.contains(x,y) ||
            FloatingOverlayService.overlayCaptureState().first

    private suspend fun dispatchObservedOrderTap(
        x: Float,y: Float,epoch: Long,windowId: Int,overlayLifetime: FusionBurstOverlayLifetime
    ): Boolean =
        suspendCancellableCoroutine { continuation ->
            if (Build.VERSION.SDK_INT<Build.VERSION_CODES.N || !canDispatchOrder(epoch,windowId) ||
                !overlayAllowsTouch(x.toInt(),y.toInt()) || !orderGestureInFlight.compareAndSet(false,true)) {
                continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            overlayLifetime.beginGesture()
            val terminal=AtomicBoolean(false)
            fun finish(completed: Boolean) {
                if (!terminal.compareAndSet(false,true)) return
                if (completed) orderGestureCompletedCount++
                orderGestureInFlight.set(false)
                overlayLifetime.endGesture()
                // A timed-out or cancelled waiter does not release the native
                // request; only this callback (or explicit dispatch rejection) does.
                if (continuation.isActive) continuation.resume(completed)
            }
            val accepted=try {
                val gesture=GestureDescription.Builder().addStroke(
                    GestureDescription.StrokeDescription(Path().apply { moveTo(x,y) },0L,60L)).build()
                dispatchGesture(gesture,object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) { finish(true) }
                    override fun onCancelled(gestureDescription: GestureDescription) { finish(false) }
                },uiHandler)
            } catch (_: RuntimeException) { false }
            if (accepted) orderGestureSentCount++ else finish(false)
        }

    private fun tap(x: Float, y: Float): Boolean {
        if (!isTurboRunning) return false
        return gesture(Path().apply { moveTo(x, y) }, 60L, x.toInt(), y.toInt())
    }

    private fun swipeVertical(x: Float, yFrom: Float, yTo: Float): Boolean {
        if (!isTurboRunning) return false
        return gesture(Path().apply { moveTo(x, yFrom); lineTo(x, yTo) }, 340L, x.toInt(), yFrom.toInt())
    }

    private fun gesture(path: Path, dur: Long, tx: Int, ty: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val epoch=runEpoch.snapshot() ?: return false
        val root=rootInActiveWindow ?: return false
        if (root.packageName?.toString()!="net.metaquotes.metatrader5") return false
        val expectedWindow=root.windowId
        val ob = FloatingOverlayService.overlayBounds
        val busyFlow = closeStage != CloseStage.IDLE || switchStage != SwitchStage.IDLE
        val passThrough = busyFlow || (!ob.isEmpty && ob.contains(tx, ty))
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build()
        if (closeStage != CloseStage.IDLE || unresolvedClose) return false
        if (passThrough) {
            val releaseAt = System.currentTimeMillis() + dur + 180L
            if (releaseAt > xrayHoldUntilMs) xrayHoldUntilMs = releaseAt
            FloatingOverlayService.setXRayMode(true)
            uiHandler.postDelayed({
                val active=try { rootInActiveWindow } catch (_: RuntimeException) { null }
                if (runEpoch.allows(epoch) && active!=null &&
                    active.packageName?.toString()=="net.metaquotes.metatrader5" &&
                    active.windowId==expectedWindow && overlayAllowsTouch(tx,ty)) dispatchGesture(g,null,null)
            }, 45L)
            if (!busyFlow) {
                uiHandler.postDelayed({
                    if (closeStage == CloseStage.IDLE && switchStage == SwitchStage.IDLE && System.currentTimeMillis() >= xrayHoldUntilMs - 10L) {
                        FloatingOverlayService.setXRayMode(false)
                    }
                }, dur + 190L)
            }
            return true
        }
        return overlayAllowsTouch(tx,ty) && dispatchGesture(g, null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}
