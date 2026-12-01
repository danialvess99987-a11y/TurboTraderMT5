package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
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
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        @Volatile var isTurboRunning = false
        @Volatile var lastTradeTime = 0L
        var cooldownMs = 15_000L
        @Volatile var ordersPerSignal = 3
            private set
        fun restoreOrderCount(context:android.content.Context) {
            if(instance==null && !isTurboRunning) {
                ordersPerSignal=OrderBatchPolicy.normalized(context.getSharedPreferences("turbo_order_batch",0).getInt("count",3))
                activeOrderCount=ordersPerSignal
            }
        }
        fun selectOrderCount(context:android.content.Context,count:Int):Boolean {
            if(count==ordersPerSignal)return true
            if(!OrderBatchPolicy.valid(count))return false
            ordersPerSignal=count
            if(instance?.countChangeBlocked()!=true)activeOrderCount=count
            context.getSharedPreferences("turbo_order_batch",0).edit().putInt("count",count).apply()
            return true
        }

        @Volatile var autoCloseEnabled = true
        @Volatile var takeProfitUsd = 0.50   // 1 bitim = +$0.50 (3 ta = +$1.50)
        @Volatile var stopLossUsd = 2.00     // 1 bitim = -$2.00 (3 ta = -$6.00)
        @Volatile var autoReturnToChart = true
        @Volatile var waitUntilPositionsClosed = true
        @Volatile var autoSwitchAssetEnabled = true
        @Volatile var activeOrderCount = ordersPerSignal
        @Volatile var knownAccountBalance = 0.0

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
        @Volatile var captureMode = "MT5 vision"
        @Volatile var executionSummary = "Ijro: so‘rov yo‘q"
        @Volatile var chartFitStatus = "AUTO-FIT: tayyor"
        @Volatile var visionMetrics = "OCR: namuna yo‘q"
        @Volatile var closeLatency = "Yopish: namuna yo‘q"

        // Existing positions use the observed active count; next batch is independent.
        fun totalTargetTp(count: Int = activeOrderCount): Double = VisionGuard.basketLimit(takeProfitUsd, count)
        fun totalTargetSl(count: Int = activeOrderCount): Double = VisionGuard.basketLimit(stopLossUsd, count)
    }

    private enum class Mt5Screen {
        OTHER_APP, CHART, SYMBOL_MENU, TRADE, QUOTES, HISTORY, MESSAGES, INDICATORS, ORDER_SCREEN, SIDE_MENU, BULK_MENU, MT5_OTHER
    }
    private enum class CloseStage { IDLE, TO_TRADE, TAP_BULK_DOTS, WAIT_BULK_MENU, VERIFY_CLOSED, TO_CHART }
    private enum class SwitchStage { IDLE, OPEN_DROPDOWN, FIND_AND_TAP_TARGET, VERIFY_SWITCHED }
    private enum class PillColor { GRAY, BLUE, RED, UNKNOWN }
    private data class PosRow(val sym: String, val pnl: Double, val rect: Rect)
    private data class OcrBox(val text: String, val upper: String, val rect: Rect)
    private data class NodeInfo(val text: String, val upper: String, val rect: Rect)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scannerJob: Job? = null
    private val isCapturing = AtomicBoolean(false)
    @Volatile private var captureStartedAt = 0L
    @Volatile private var consecutiveCaptureFailures = 0
    @Volatile private var currentScreen = Mt5Screen.OTHER_APP
    @Volatile private var needXRayNextScan = false
    @Volatile private var positionsLockedInMemory = false
    @Volatile private var positionLockUntilMs = 0L
    @Volatile private var xrayHoldUntilMs = 0L
    private var noPositionScansCount = 0

    private var closeConfirmStreak = 0
    private var closeThresholdVerified = false
    private var pendingExecution: ExecutionEngine.Request? = null
    @Volatile private var burstInProgress=false
    private var pendingDesiredCount=0
    private var lastAcceptedFrameAt=0L
    private var lastAcceptedWindow:WindowCaptureGeometry.Target?=null
    private var executionTradeNavAt = 0L
    private fun countChangeBlocked()=burstInProgress || positionsLockedInMemory || pendingExecution!=null || closeStage!=CloseStage.IDLE || System.currentTimeMillis()<positionLockUntilMs
    private var lastCloseDir = ""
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
    private val screenTarget = ScreenHybridRouter()
    private val chartAutoFit=ChartAutoFit()
    @Volatile private var viewportBusy=false
    private var radarLastMode:BrainMode?=null
    private var radarWasRunning=false

    @Volatile private var recognizer: TextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val uiHandler = Handler(Looper.getMainLooper())

    private var closeStage = CloseStage.IDLE
    private var closeStartedAt = 0L
    private var closeRetries = 0
    private var emptyTradeFrames = 0
    private var lastReturnTapAt = 0L
    private var returnAfterCloseRequested = false
    private var closeTriggeredAt = 0L
    private var lastCaptureAttemptAt = 0L
    private var retryCaptureAfter = 0L
    private var lastFastNodeCheck = 0L
    private var preferComposedUntil = 0L
    private val frameLatency = FrameLatency()
    private var closeReason = ""
    private var closePnl = 0.0
    private var lastTabSwitchTime = 0L

    private val decRegex = Regex("""\d{1,7}[.,]\d{1,8}""")
    private val intRegex = Regex("""(?<!\d)\d{4,8}(?!\d)""")
    private val lotRegex = Regex("""(?:^|\s)(\d{1,2}(?:[.,]\d{1,2})?)(?:\s|$)""")
    private val signedPnlRegex = Regex("""([+-]?\d{1,6}\.\d{2})""")
    private val chartPnlRegex = Regex("""(?:BUY|SELL)\s+\d+(?:[.,]\d+)?\s*,\s*([+-−–]?\s*\d+[.,]\d{2})\s*USD""", RegexOption.IGNORE_CASE)
    private val posRowRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\s*,\s*(BUY|SELL)\b""", RegexOption.IGNORE_CASE)
    private val pureSymRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b""")
    private val symTfRegex = Regex("""\b([A-Za-z0-9]{5,11})\b(?:\s*[,.\-•v▼]?\s*(M1|M5|M15|M30|H1|H4|D1)\b)?""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ordersPerSignal = OrderBatchPolicy.normalized(getSharedPreferences("turbo_order_batch",0).getInt("count",3))
        activeOrderCount = ordersPerSignal
        LocalLearningJournal.bind(applicationContext)
        BrokerHistoryStore.bind(applicationContext)
        LiveMt5History.bind(applicationContext)
        BrokerObservationLog.bind(applicationContext)
        MarketIntelEngine.bindNetworkMonitor(applicationContext)
        MarketIntelEngine.start()
        lastStatusMsg = "APEX v19.0 QUANT — ▶ START bosing"
        startScannerLoop()
    }

    fun onNetworkRestored() {
        uiHandler.post {
            openSignalStreak = 0
            closeConfirmStreak = 0
            if (isTurboRunning) lastStatusMsg = "✅ Internet qayta ulandi — tahlil davom etmoqda!"
        }
    }

    private fun startScannerLoop() {
        scannerJob?.cancel()
        scannerJob = serviceScope.launch(Dispatchers.Main) {
            while (isActive) {
                val now = System.currentTimeMillis()
                if (isCapturing.get() && now - captureStartedAt > 3_500L) {
                    isCapturing.set(false)
                    FloatingOverlayService.cancelCleanCapture(captureStartedAt)
                    if (closeStage == CloseStage.IDLE && switchStage == SwitchStage.IDLE) {
                        FloatingOverlayService.setXRayMode(false)
                    }
                    if (++consecutiveCaptureFailures >= 4) {
                        recreateRecognizer()
                        consecutiveCaptureFailures = 0
                    }
                }

                if (!isTurboRunning) returnAfterCloseRequested = false
                if(radarLastMode!=TurboEngine.brainMode || radarWasRunning!=isTurboRunning){
                    screenTarget.clear();chartAutoFit.clear();chartFitStatus="AUTO-FIT: tayyor";radarLastMode=TurboEngine.brainMode;radarWasRunning=isTurboRunning
                    if(isTurboRunning && TurboEngine.brainMode==BrainMode.SCREEN_QUANT)MarketIntelEngine.forceRefreshNow()
                }
                if(burstInProgress||viewportBusy){delay(40L);continue}
                val fast = isTurboRunning && (closeStage != CloseStage.IDLE || returnAfterCloseRequested)
                if (fast) tryFastCloseMenu()
                if (now >= retryCaptureAfter &&
                    now - lastCaptureAttemptAt >= CloseRecovery.captureInterval(fast)) {
                    try { captureScreen() } catch (_: Exception) { isCapturing.set(false) }
                }

                val busy = isTurboRunning && switchStage != SwitchStage.IDLE
                // Keep the exit/transaction lane unchanged; idle vision need not flood OCR.
                delay(if (fast) 40L else if (busy) 400L else if(!isTurboRunning && !BrokerHistoryStore.collecting) 1000L else 550L)
            }
        }
    }

    private fun recreateRecognizer() {
        try { recognizer.close() } catch (_: Exception) {}
        recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() == "net.metaquotes.metatrader5" &&
            isTurboRunning && closeStage == CloseStage.WAIT_BULK_MENU) tryFastCloseMenu()
    }

    private fun tryFastCloseMenu() {
        val now = System.currentTimeMillis()
        if (!isTurboRunning || !autoCloseEnabled || closeStage != CloseStage.WAIT_BULK_MENU ||
            !closeThresholdVerified || now-closeStartedAt !in 0L..10_000L ||
            now-lastFastNodeCheck < 40L) return
        lastFastNodeCheck = now
        // Exact visible MT5 action only. No coordinate-only fast path.
        if (!isMetaTraderPkg(findActiveAppRoot()?.packageName?.toString().orEmpty())) return
        if (clickCloseAllNode(allowGesture = false)) markCloseRequested()
    }

    private fun markCloseRequested() {
        if (closeStage != CloseStage.WAIT_BULK_MENU) return
        val now = System.currentTimeMillis()
        returnAfterCloseRequested = true
        closeLatency = "Yopish so‘rovi: ${(now-closeTriggeredAt).coerceAtLeast(0)}ms (broker ijrosi emas)"
        lastStatusMsg = "Yopish so‘rovi yuborildi — tekshirilmoqda"
        closeStage = CloseStage.VERIFY_CLOSED
        closeStartedAt = now
        closeRetries = 0
        emptyTradeFrames = 0
    }
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        scannerJob?.cancel()
        FloatingOverlayService.cancelCleanCapture(captureStartedAt)
        serviceScope.cancel()
        try { recognizer.close() } catch (_: Exception) {}
        instance = null
    }


    @Suppress("DEPRECATION")
    private fun captureTarget(): WindowCaptureGeometry.Target? {
        val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        val appWindows = (windows ?: emptyList()).filter {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                (Build.VERSION.SDK_INT < 33 || it.displayId == Display.DEFAULT_DISPLAY)
        }.sortedByDescending { it.layer }
        val top = appWindows.firstOrNull { it.root != null } ?: return null
        if (!isMetaTraderPkg(top.root?.packageName?.toString().orEmpty())) return null
        val bounds = Rect()
        top.getBoundsInScreen(bounds)
        if (bounds.isEmpty || metrics.widthPixels <= 0 || metrics.heightPixels <= 0) return null
        val multiple = appWindows.count { isMetaTraderPkg(it.root?.packageName?.toString().orEmpty()) } > 1
        return WindowCaptureGeometry.Target(top.id,bounds.left,bounds.top,bounds.width(),bounds.height(),metrics.widthPixels,metrics.heightPixels,multiple)
    }

    private fun captureScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !isCapturing.compareAndSet(false, true)) return
        captureStartedAt = System.currentTimeMillis()
        lastCaptureAttemptAt = captureStartedAt
        val token = captureStartedAt
        uiHandler.post {
            if (token != captureStartedAt || !isCapturing.get()) return@post
            val target = try { captureTarget() } catch (_:Exception) { null }
            if (target == null) {
                LiveMt5History.interrupt()
                latestSignal = null
                liveFloatingPnlValue = null
                liveFloatingPnl = ""
                currentScreen = Mt5Screen.OTHER_APP
                returnAfterCloseRequested = false
                resetClose()
                resetSwitch()
                screenContextLabel = "MT5 kutilmoqda"
                lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
                isCapturing.set(false)
                return@post
            }
            // On Android 14+ the MT5 window itself is captured, not the composed display.
            // Dialogs with separate surfaces use the clean-display path to retain their context.
            // A bottom sheet can be composited separately even when accessibility reports
            // only one application window. Use the existing overlay-free display capture
            // during this transaction's menu and verification stages.
            val fastOcr = isTurboRunning && (closeStage != CloseStage.IDLE ||
                currentScreen == Mt5Screen.TRADE || returnAfterCloseRequested)
            val stageAtCapture = closeStage
            val needsComposedMenu = closeStage == CloseStage.WAIT_BULK_MENU ||
                closeStage == CloseStage.VERIFY_CLOSED || closeStage == CloseStage.TO_CHART ||
                switchStage == SwitchStage.FIND_AND_TAP_TARGET ||
                System.currentTimeMillis() < preferComposedUntil
            val isolated = WindowCaptureGeometry.useWindowCapture(Build.VERSION.SDK_INT,target.multiple,
                target.width,target.height,target.displayWidth,target.displayHeight,needsComposedMenu)
            if (isolated) {
                captureMode = "MT5 WINDOW"
                try {
                    takeScreenshotOfWindow(target.id, mainExecutor, screenshotCallback(target,token,true,null,fastOcr,stageAtCapture))
                } catch (_:Exception) {
                    preferComposedUntil = System.currentTimeMillis() + 5_000L
                    captureFailed(token,"MT5 oynasi tasviri olinmadi")
                }
            } else {
                captureMode = "CLEAN DISPLAY"
                FloatingOverlayService.withCleanCapture(token) { release ->
                    if (token != captureStartedAt || !isCapturing.get()) { release(); return@withCleanCapture }
                    try {
                        takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,screenshotCallback(target,token,false,release,fastOcr,stageAtCapture))
                    } catch (_:Exception) { release(); captureFailed(token,"Toza ekran tasviri olinmadi") }
                }
            }
        }
    }

    private fun captureFailed(token:Long, message:String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post { captureFailed(token,message) }
            return
        }
        if (token != captureStartedAt || !isCapturing.get()) return
        latestSignal = null
        liveFloatingPnl = ""
        liveFloatingPnlValue = null
        screenContextLabel = "MT5: tasvir kutilmoqda"
        lastStatusMsg = message
        isCapturing.set(false)
    }

    private fun screenshotCallback(target:WindowCaptureGeometry.Target,token:Long,isolated:Boolean,release:(()->Unit)?,fastOcr:Boolean,stageAtCapture:CloseStage):TakeScreenshotCallback =
        object:TakeScreenshotCallback {
            override fun onSuccess(res:ScreenshotResult) {
                val hb=res.hardwareBuffer
                var raw:Bitmap?=null
                try {
                    Bitmap.wrapHardwareBuffer(hb,res.colorSpace)?.let { hw ->
                        raw=hw.copy(Bitmap.Config.ARGB_8888,false)
                        hw.recycle()
                    }
                } catch (_:Exception) {} finally {
                    try { hb.close() } catch (_:Exception) {}
                    release?.invoke()
                }
                val bitmap=raw ?: run { captureFailed(token,"MT5 tasviri bo‘sh"); return }
                val current=try { captureTarget() } catch (_:Exception) { null }
                if (!WindowCaptureGeometry.accepts(target,current,token,captureStartedAt,isCapturing.get())) {
                    bitmap.recycle()
                    captureFailed(token,"MT5 oynasi o‘zgardi; yangi kadr kutilmoqda")
                    return
                }
                serviceScope.launch {
                    var frame:Bitmap?=null
                    try {
                        val placement=WindowCaptureGeometry.placement(isolated,bitmap.width,bitmap.height,
                            target.displayWidth,target.displayHeight,target.left,target.top,
                            target.width,target.height)
                        if(placement==null) {
                            bitmap.recycle()
                            captureFailed(token,"MT5 kadr o‘lchami mos emas")
                            return@launch
                        }
                        frame=if(placement.fullDisplay) bitmap else {
                            Bitmap.createBitmap(target.displayWidth,target.displayHeight,Bitmap.Config.ARGB_8888).also {
                                it.eraseColor(Color.BLACK)
                                Canvas(it).drawBitmap(bitmap,placement.x.toFloat(),placement.y.toFloat(),null)
                                bitmap.recycle()
                            }
                        }
                        // Both routes now contain actual MT5 pixels, never a masked overlay region.
                        recognizeQaRegions(frame!!,token,true,target,fastOcr,stageAtCapture)
                    } catch (_:Exception) {
                        frame?.takeIf { !it.isRecycled }?.recycle()
                        if(!bitmap.isRecycled) bitmap.recycle()
                        captureFailed(token,"MT5 kadr tahlili xatosi")
                    }
                }
            }
            override fun onFailure(code:Int) {
                release?.invoke()
                if (token == captureStartedAt && isCapturing.get())
                    retryCaptureAfter = System.currentTimeMillis() + 300L
                if (isolated && token == captureStartedAt && isCapturing.get() &&
                    code != ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                    preferComposedUntil = System.currentTimeMillis() + 5_000L
                }
                captureFailed(token,if(code==ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS)
                    "Accessibility ruxsatini tekshiring" else "MT5 tasvir xatosi ($code)")
            }
        }

    // Independent OCR crops prevent merging of the three quote cards.
    private fun enhanceHeaderContrast(source: Bitmap): Bitmap {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        for (i in pixels.indices) {
            val c = pixels[i]
            val hi = max(Color.red(c), max(Color.green(c), Color.blue(c)))
            val lo = min(Color.red(c), min(Color.green(c), Color.blue(c)))
            // Bright neutral text or saturated blue text; suppress low-contrast chart grid.
            val bright = if (hi >= 155 && (hi - lo < 35 || Color.blue(c) > Color.red(c) + 35)) 255 else 0
            pixels[i] = Color.rgb(bright, bright, bright)
        }
        return Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888)
    }

    private fun recognizeQaRegions(frame: Bitmap, frameStartedAt: Long, wasXRay: Boolean, target: WindowCaptureGeometry.Target, fastOcr:Boolean, stageAtCapture:CloseStage) {
        val crops = mutableListOf<Bitmap>()
        try {
            if (!fastOcr) for ((index, r) in VisionGuard.chartRegions.withIndex()) {
                val x = (r.left * frame.width).toInt()
                val y = (r.top * frame.height).toInt()
                val right = (r.right * frame.width).toInt()
                val bottom = (r.bottom * frame.height).toInt()
                val crop = Bitmap.createBitmap(frame, x, y, right - x, bottom - y)
                // Preserve native quote digits, boost the blue symbol / white timeframe on black.
                val prepared = if (index == 3 || index == 4) enhanceHeaderContrast(crop) else crop
                val factor = if (index == 3 || index == 4) 3 else 2
                val enlarged = Bitmap.createScaledBitmap(prepared, prepared.width * factor, prepared.height * factor, true)
                if (enlarged !== prepared && !prepared.isRecycled) prepared.recycle()
                if (prepared !== crop && !crop.isRecycled) crop.recycle()
                crops.add(enlarged)
            }
            val tasks = crops.map { recognizer.process(InputImage.fromBitmap(it, 0)) } + recognizer.process(InputImage.fromBitmap(frame, 0))
            Tasks.whenAllComplete(tasks).addOnCompleteListener {
                try {
                    if (frameStartedAt != captureStartedAt || !isCapturing.get() ||
                        stageAtCapture != closeStage) return@addOnCompleteListener
                    val current = try { captureTarget() } catch (_: Exception) { null }
                    if (!WindowCaptureGeometry.accepts(target,current,frameStartedAt,captureStartedAt,isCapturing.get())) {
                        captureFailed(frameStartedAt,"MT5 oynasi o‘zgardi; yangi kadr kutilmoqda")
                        return@addOnCompleteListener
                    }
                    latestSignal = null
                    liveFloatingPnl = ""
                    liveFloatingPnlValue = null
                    screenInsightLine = ""
                    if (!VisionGuard.frameFresh(frameStartedAt, System.currentTimeMillis())) {
                        screenContextLabel = "MT5: Kadr eskirgan"
                        lastStatusMsg = "VISION QA: OCR kechikdi"
                        return@addOnCompleteListener
                    }
                    val (pkg, visibleNodes) = collectVisibleNodes(frame.width, frame.height)
                    if (!VisionGuard.isMt5Package(pkg)) {
                        resetSwitch()
                        resetClose()
                        currentScreen = Mt5Screen.OTHER_APP
                        screenContextLabel = "Boshqa ilova"
                        lastStatusMsg = "MT5 grafik oynasiga o'ting"
                        return@addOnCompleteListener
                    }
                    val values = if (fastOcr) List(6) { "" } else tasks.map { if (it.isSuccessful) it.result.text else "" }
                    val headerNodes = visibleNodes.filter { n ->
                        n.rect.centerY() in (frame.height * 0.165).toInt()..(frame.height * 0.205).toInt() &&
                        n.rect.centerX() < frame.width * 0.36
                    }.map { it.text }
                    val toolbarNodes = visibleNodes.filter { n ->
                        n.rect.centerY() in (frame.height * 0.055).toInt()..(frame.height * 0.095).toInt() &&
                        n.rect.centerX() in (frame.width * 0.53).toInt()..(frame.width * 0.74).toInt()
                    }.map { it.text }
                    val header = VisionGuard.header(listOf(values[3]) + headerNodes, listOf(values[4]) + toolbarNodes)
                    val bid = VisionGuard.sidePrice(values[0], "SELL")
                    val ask = VisionGuard.sidePrice(values[2], "BUY")
                    val lot = VisionGuard.lot(values[1])
                    val quote = if (bid != null && ask != null && lot != null) VisionGuard.quote(bid, ask, lot) else null
                    val elapsed = System.currentTimeMillis() - frameStartedAt
                    val fullTask = tasks.last()
                    if (!fullTask.isSuccessful) {
                        currentScreen = Mt5Screen.MT5_OTHER
                        screenContextLabel = "MT5: OCR qayta tekshirilmoqda"
                        lastStatusMsg = "Ekran to'liq o'qilmadi"
                        return@addOnCompleteListener
                    }
                    lastScanAliveMs = System.currentTimeMillis()
                    consecutiveCaptureFailures = 0
                    frameLatency.record(elapsed)
                    visionMetrics = frameLatency.summary()
                    if(BrokerHistoryStore.collecting && !isTurboRunning){
                        LiveMt5History.interrupt()
                        if(header!=null)BrokerHistoryStore.observe(header.symbol,header.timeframe,fullTask.result.textBlocks.map{it.text}+fullTask.result.text,frameStartedAt)
                        screenContextLabel="MT5 TARIX O‘QISH (STOP)"
                        lastStatusMsg=BrokerHistoryStore.summary(header?.symbol)
                        return@addOnCompleteListener
                    }
                    lastAcceptedFrameAt=frameStartedAt
                    lastAcceptedWindow=target
                    if(TurboEngine.brainMode==BrainMode.SCREEN_QUANT) ScreenChartResearch.clear()
                    analyzeVision(fullTask.result, frame, frame.width, frame.height, 1f, wasXRay, pkg, visibleNodes, header, quote, values[5], fastOcr)
                    if(header!=null && header.timeframe=="M5" && currentScreen==Mt5Screen.CHART && !fastOcr && closeStage==CloseStage.IDLE && switchStage==SwitchStage.IDLE){
                        if(quote!=null)LiveMt5History.offer(header.symbol,header.timeframe,frameStartedAt,quote.bid,quote.ask)
                        // A single unreadable quote is not a valid observation. The existing
                        // MAX_GAP and boundary gates still reject incomplete sampled candles.
                    }else LiveMt5History.interrupt()
                    if (header != null && quote != null && currentScreen == Mt5Screen.CHART) {
                        screenInsightLine = "${header.symbol} ${header.timeframe} | ${elapsed}ms | $captureMode"
                    }
                } catch (e: Exception) {
                    latestSignal = null
                    screenContextLabel = "MT5: OCR xatosi"
                    lastStatusMsg = "VISION QA: ${e.javaClass.simpleName}"
                } finally {
                    crops.forEach { if (!it.isRecycled) it.recycle() }
                    if (!frame.isRecycled) frame.recycle()
                    if (frameStartedAt == captureStartedAt) isCapturing.set(false)
                }
            }
        } catch (e: Exception) {
            crops.forEach { if (!it.isRecycled) it.recycle() }
            if (!frame.isRecycled) frame.recycle()
            if (frameStartedAt == captureStartedAt) isCapturing.set(false)
            latestSignal = null
            lastStatusMsg = "VISION QA: crop xatosi"
        }
    }

    private fun resetClose() {
        closeStage = CloseStage.IDLE
        closeThresholdVerified = false
        closeStartedAt = 0L
        closeRetries = 0
        emptyTradeFrames = 0
        lastReturnTapAt = 0L
        closeConfirmStreak = 0
        lastCloseDir = ""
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

    private fun isMetaTraderPkg(pkg: String): Boolean = VisionGuard.isMt5Package(pkg)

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
        // Prefer the top application window, not a background MT5 window.

        try {
            val allWins = windows ?: emptyList()
            val topApp = allWins.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                .maxByOrNull { it.layer }
            if (topApp?.root != null) return topApp.root
        } catch (_: Exception) {}
        return active
    }

    private fun collectVisibleNodes(w: Int, h: Int): Pair<String, List<NodeInfo>> {
        val root = findActiveAppRoot() ?: return Pair("", emptyList())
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

    private fun collectDropdownSymbols(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int): List<OcrBox> {
        val list = mutableListOf<OcrBox>()
        val xMax = (w * 0.27).toInt()
        val yMinTop = (h * 0.193).toInt()
        val yMinCenter = (h * 0.198).toInt()
        val yMax = (h * 0.95).toInt()

        for (n in nodes) {
            if (n.rect.top >= yMinTop && n.rect.centerX() in 1..xMax && n.rect.centerY() in yMinCenter..yMax) {
                val m = pureSymRegex.find(n.text)
                if (m != null && m.groupValues[1] !in listOf("CHARTS", "QUOTES", "TRADE", "HISTORY")) {
                    list.add(OcrBox(m.groupValues[1], m.groupValues[1].uppercase(Locale.US), n.rect))
                }
            }
        }
        for (b in boxes) {
            if (b.rect.top >= yMinTop && b.rect.centerX() in 1..xMax && b.rect.centerY() in yMinCenter..yMax) {
                val m = pureSymRegex.find(b.text)
                if (m != null && m.groupValues[1] !in listOf("CHARTS", "QUOTES", "TRADE", "HISTORY")) {
                    list.add(OcrBox(m.groupValues[1], m.groupValues[1].uppercase(Locale.US), b.rect))
                }
            }
        }
        return list.distinctBy { it.rect.centerY() / 32 }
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
        val topHeaderText = (nodes.filter { it.rect.top < (h * 0.13).toInt() }.map { it.upper } +
            boxes.filter { it.rect.top < (h * 0.13).toInt() }.map { it.upper }).joinToString(" ")

        val hasBulkMenu = nodes.any {
            listOf("ГРУППОВЫЕ", "ЗАКРЫТЬ ВСЕ", "BULK OPERATIONS", "CLOSE ALL").any { k -> it.upper.contains(k) }
        } || boxes.any {
            it.rect.top >= (h * 0.65).toInt() &&
                listOf("ГРУППОВЫЕ", "ЗАКРЫТЬ ВСЕ", "BULK OPERATIONS", "CLOSE ALL").any { k -> it.upper.contains(k) }
        }
        if (hasBulkMenu) return Mt5Screen.BULK_MENU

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

        // A list of symbols alone is not evidence of the chart dropdown.
        val explicitPage = VisionGuard.explicitPage(topHeaderText, visibleText)
        when (explicitPage) {
            "HISTORY" -> return Mt5Screen.HISTORY
            "MESSAGES" -> return Mt5Screen.MESSAGES
            "TRADE" -> return Mt5Screen.TRADE
            "QUOTES" -> return Mt5Screen.QUOTES
        }
        if ((hasTopBtns || switchStage==SwitchStage.FIND_AND_TAP_TARGET) && dropSymsCount >= 2) return Mt5Screen.SYMBOL_MENU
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

    private fun analyzeVision(vision: Text, bmp: Bitmap, w: Int, h: Int, scale: Float, wasXRay: Boolean, pkg: String, nodes: List<NodeInfo>, regionalHeader: VisionGuard.Header? = null, regionalQuote: VisionGuard.Quote? = null, regionalPnlText: String = "", fastOcr:Boolean = false) {

        val boxes = mutableListOf<OcrBox>()
        val inv = if (scale > 0f) 1f / scale else 1f

        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val rr = Rect((r.left * inv).toInt(), (r.top * inv).toInt(), (r.right * inv).toInt(), (r.bottom * inv).toInt())
                val t = line.text.trim()
                if (t.isNotEmpty()) boxes.add(OcrBox(t, t.uppercase(Locale.US), rr))
            }
        }

        val full = boxes.joinToString(" ") { it.upper }
        val hasTopBtns = (regionalHeader != null && regionalQuote != null) || hasChartTradeBar(boxes, w, h)
        val dropSyms = collectDropdownSymbols(nodes, boxes, w, h).filter{VisionGuard.exactBase(it.text)!=null}

        // Never infer application identity from OCR alone.
        val screen = detectMt5Screen(pkg, nodes, boxes, full, w, h, hasTopBtns, dropSyms.size)
        // Frame-local observations: never expose a previous asset as the current one.
        latestSignal = null
        liveFloatingPnl = ""
        liveFloatingPnlValue = null
        screenInsightLine = ""
        currentScreen = screen

        if (screen == Mt5Screen.OTHER_APP) {
            returnAfterCloseRequested = false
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
            returnAfterCloseRequested = false
        }
        if (screen == Mt5Screen.CHART && closeStage == CloseStage.IDLE) returnAfterCloseRequested = false

        if (closeStage != CloseStage.IDLE &&
            System.currentTimeMillis() - closeStartedAt > CloseRecovery.stageTimeout(closeStage == CloseStage.VERIFY_CLOSED || closeStage == CloseStage.TO_CHART)) {
            lastStatusMsg = "Yopish/navigatsiya tasdiqlanmadi — MT5 ni tekshiring"
            resetClose()
            return
        }
        if (isTurboRunning && closeStage != CloseStage.IDLE) {
            resetSwitch()
            needXRayNextScan = true
            runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
            return
        }

        if (fastOcr && screen == Mt5Screen.CHART && closeStage == CloseStage.IDLE) {
            // Never open from a frame that skipped the chart-specific quote checks.
            return
        }
        if (switchStage != SwitchStage.IDLE && System.currentTimeMillis() - switchStartedAt > 10_000L) {
            if (targetSwitchBase.isNotEmpty()) unavailableBases[targetSwitchBase] = System.currentTimeMillis() + 300_000L
            lastSwitchAttemptTime = System.currentTimeMillis()
            resetSwitch()
        }
        if (isTurboRunning && switchStage != SwitchStage.IDLE) {
            needXRayNextScan = true
            runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen, regionalHeader)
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
            if(isTurboRunning && TurboEngine.brainMode==BrainMode.SCREEN_QUANT && autoSwitchAssetEnabled && screen==Mt5Screen.CHART && !positionsLockedInMemory){
                screenTarget.clear()
                val next=MarketIntelEngine.getTopPick(unavailableBases.filterValues{it>System.currentTimeMillis()}.keys)
                if(next!=null && startScreenSwitch(closedBase,next.baseSymbol))runAssetSwitchFlow(nodes,boxes,dropSyms,w,h,screen,regionalHeader)
            } else if (VisionGuard.AUTOMATED_EXECUTION && isTurboRunning && autoSwitchAssetEnabled && screen == Mt5Screen.CHART && !positionsLockedInMemory) {
                if (tryStartAutoSwitch(closedBase, 0, forceLeaveCurrent = true)) {
                    needXRayNextScan = true
                    runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen, regionalHeader)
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
                if (isTurboRunning && autoSwitchAssetEnabled && !positionsLockedInMemory && pendingExecution==null) {
                    val curBase = VisionGuard.exactBase(regionalHeader?.symbol ?: lastObservedChartSym).orEmpty()
                    if (tryStartAutoSwitch(curBase, 0, forceLeaveCurrent = true)) {
                        runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen, regionalHeader)
                        return
                    }
                }
                lastStatusMsg = "Aktiv ro'yxati | mos yangi signal kutilmoqda"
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
            val accountPnl = readVerifiedTradePnl(bmp, scale, nodes, boxes, positions, h)
            val allTradeText = full + " " + nodes.joinToString(" ") { it.upper }
            val hasOpenPos = positions.isNotEmpty() || posRowRegex.containsMatchIn(allTradeText) ||
                (accountPnl != null && abs(accountPnl)>0.000001)
            if (isTurboRunning && returnAfterCloseRequested && autoReturnToChart &&
                closeStage == CloseStage.IDLE && !hasOpenPos &&
                isEmptyTrade(nodes,boxes,allTradeText,accountPnl,false,w,h)) {
                closeStage = CloseStage.VERIFY_CLOSED
                closeStartedAt = System.currentTimeMillis()
                emptyTradeFrames = 1
                return
            }
            positionsLockedInMemory = hasOpenPos
            if (hasOpenPos && positions.isNotEmpty()) {
                activeOrderCount = positions.size
            } else if (!hasOpenPos) {
                positionLockUntilMs = 0L
                activeOrderCount = ordersPerSignal
            }

            val verifiedPnl = accountPnl
            liveFloatingPnlValue = verifiedPnl
            liveFloatingPnl = verifiedPnl?.let { fmtUsd(it) } ?: ""

            observeExecution(nodes, boxes, w, h)
            val nPos = if(positions.isNotEmpty()) positions.size else activeOrderCount.coerceAtLeast(1)
            val reqTp = totalTargetTp(nPos)
            val reqSl = totalTargetSl(nPos)

            val equity = readRightValueByLabel(nodes, listOf("СРЕДСТВА", "EQUITY"), w, h)
            screenInsightLine = if (hasOpenPos) {
                "Ochiq: ${nPos} ta (TP:+${fmt2(reqTp)}$ SL:-${fmt2(reqSl)}$)" + (equity?.let { " | ${fmt2(it)}$" } ?: "")
            } else {
                "Ochiq bitim yo‘q | Balans: ${fmt2(knownAccountBalance)}$"
            }

            if (!isTurboRunning) {
                lastStatusMsg = if (hasOpenPos) "${nPos} ta bitim (${liveFloatingPnl}) — ▶ START bosing"
                else "Balans: ${fmt2(knownAccountBalance)}$ | Savdo uchun Чарты ga o‘ting"
                return
            }

            if (autoCloseEnabled && hasOpenPos && verifiedPnl != null) {
                val dir = RiskEngine.exitReason(verifiedPnl, reqTp, reqSl)
                if (dir != null) {
                    startClose(dir, verifiedPnl, CloseStage.TAP_BULK_DOTS)
                    runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                    return
                }
            }
            if (pendingExecution != null) {
                lastStatusMsg = executionSummary
                return
            }
            if (executionTradeNavAt > 0L && autoReturnToChart && isTurboRunning) {
                if (clickBottomTabNode(isTrade = false, w = w, h = h)) {
                    executionTradeNavAt = 0L
                    return
                }
            }
            closeConfirmStreak = 0
            lastCloseDir = ""
            lastStatusMsg = if (!hasOpenPos) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else "${nPos} ta bitim (${liveFloatingPnl}) | Maqsad: +${fmt2(reqTp)}$ / -${fmt2(reqSl)}$"
            return
        }

        // 2. KOTIROVKI RADAR
        if (screen == Mt5Screen.QUOTES) {
            needXRayNextScan = false
            openSignalStreak = 0
            closeConfirmStreak = 0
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
        val (totalChartPnl, hasOpenPosOnChart, inferredCount) = extractChartPnlStrict(bmp, scale, nodes, boxes, w, h, regionalPnlText)
        liveFloatingPnlValue = totalChartPnl
        liveFloatingPnl = totalChartPnl?.let { fmtUsd(it) } ?: ""

        if (hasOpenPosOnChart) {
            positionsLockedInMemory = true
            noPositionScansCount = 0
            if (inferredCount > 0) activeOrderCount = inferredCount
        } else {
            if (System.currentTimeMillis() >= positionLockUntilMs && ++noPositionScansCount >= 5) {
                positionsLockedInMemory = false
                activeOrderCount = ordersPerSignal
            }
        }

        val effCount = activeOrderCount.coerceAtLeast(1)
        val reqTotalTp = totalTargetTp(effCount)
        val reqTotalSl = totalTargetSl(effCount)

        if (isTurboRunning && autoCloseEnabled && hasOpenPosOnChart) {
            // The chart is only a trigger to read the authoritative account-wide Trade P/L.
            val candidate = totalChartPnl ?: boxes.mapNotNull {
                chartPnlRegex.find(it.text)?.groupValues?.get(1)?.let { raw -> VisionGuard.strictMoney(raw) }
            }.firstOrNull { VisionGuard.threshold(it, reqTotalTp, reqTotalSl) != null }
            val dir = candidate?.let { RiskEngine.exitReason(it, reqTotalTp, reqTotalSl) }
            if (dir != null && candidate != null) {
                startClose(dir, candidate, CloseStage.TO_TRADE)
                runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                return
            }
        }
        closeConfirmStreak = 0
        lastCloseDir = ""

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

        val sJoin = sellParts.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("SELL", "") }
        val bJoin = buyParts.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("BUY", "") }
        val bid = regionalQuote?.bid ?: VisionGuard.price(sJoin) ?: 0.0
        val ask = regionalQuote?.ask ?: VisionGuard.price(bJoin) ?: 0.0
        if (regionalQuote != null) {
            sellRect = Rect(0, (h * 0.111).toInt(), (w * 0.285).toInt(), (h * 0.164).toInt())
            buyRect = Rect((w * 0.715).toInt(), (h * 0.111).toInt(), w, (h * 0.164).toInt())
        }
        if (bid > 0.0 && sellRect == null) sellRect = sellParts.firstOrNull()?.rect
        if (ask > 0.0 && buyRect == null) buyRect = buyParts.firstOrNull()?.rect

        if (sellRect == null || buyRect == null) {
            needXRayNextScan = isTurboRunning
            openSignalStreak = 0
            screenContextLabel = "Grafik (Tugmalar kutilmoqda)"
            lastStatusMsg = if (isTurboRunning) "Tugmalar tekshirilmoqda..." else "APEX v19.0 QUANT — ▶ START bosing"
            return
        }

        if (bid <= 0.0 || ask <= bid || (ask - bid) / bid > 0.03) {
            openSignalStreak = 0
            screenContextLabel = "Grafik (Narx tasdiqlanmadi)"
            lastStatusMsg = "BID/ASK o\u2018qilishi tekshirilmoqda"
            return
        }

        val headerTexts = (nodes.map { it.rect to it.text } + boxes.map { it.rect to it.text })
            .filter { (r, _) -> r.top in (h * 0.155).toInt()..(h * 0.205).toInt() && r.centerX() < w * 0.55 }
            .map { it.second }
        val toolbarTexts = (nodes.map { it.rect to it.text } + boxes.map { it.rect to it.text })
            .filter { (r, _) -> r.top in (h * 0.04).toInt()..(h * 0.11).toInt() }
            .map { it.second }
        val header = regionalHeader ?: VisionGuard.header(headerTexts, toolbarTexts)
        val nowMs = System.currentTimeMillis()
        if (header == null) {
            needXRayNextScan = true
            openSignalStreak = 0
            screenContextLabel = "Grafik (Aktiv tasdiqlanmadi)"
            lastStatusMsg = "Aktiv va timeframe bir kadrda tasdiqlanishi kerak"
            return
        }
        val sym = header.symbol
        val readTf = header.timeframe
        lastObservedChartTf = readTf
        val symUpper = sym.uppercase(Locale.US)
        if (lastObservedChartSym.isNotEmpty() && symUpper != lastObservedChartSym.uppercase(Locale.US) && nowMs - lastBotSwitchCompletedAt > 5_000L) {
            manualHoldUntilMs = if (MarketIntelEngine.isAllowedAsset(sym)) nowMs + 90_000L else nowMs + 10_000L
            openSignalStreak = 0
        }
        lastObservedChartSym = sym
        lastObservedChartPrice = bid
        lastSymRect=(nodes.map{it.rect to it.text}+boxes.map{it.rect to it.text}).firstOrNull{(r,t)->r.centerX()<w*.35 && r.centerY() in (h*.155).toInt()..(h*.205).toInt() && VisionGuard.exactBase(t.trim())==VisionGuard.exactBase(sym)}?.first ?: lastSymRect

        val barTop = min(sellRect.top, buyRect.top) - 18
        val barBot = max(sellRect.bottom, buyRect.bottom) + 18
        val lot = regionalQuote?.lot ?: extractLotValue(nodes, boxes, w, barTop, barBot)

        needXRayNextScan = false
        val tf = readTf
        if (VisionGuard.quote(bid, ask, lot) == null || tf != "M5") {
            screenContextLabel = "Grafik (Lot yoki timeframe tasdiqlanmadi)"
            lastStatusMsg = "VISION QA: M5 va haqiqiy lot talab qilinadi"
            return
        }
        screenContextLabel = "$sym ($tf) [X${ordersPerSignal}]"
        if(TurboEngine.brainMode==BrainMode.SCREEN_QUANT){
            ScreenChartResearch.capture(sym,bmp,vision,lastAcceptedFrameAt)
        }

        val sig = TurboEngine.onExnessTick(sym, tf, lot, bid, ask)
        BrokerObservationLog.offer(sym,tf,bid,ask,sig,TurboEngine.brainMode)
        latestSignal = sig.copy(symbol = sym, timeframe = tf, detectedLot = lot, bid = bid, ask = ask, spread = ask - bid)

        if (!isTurboRunning) {
            openSignalStreak = 0
            lastStatusMsg = "APEX v19.0 (${sig.confidence}%) — ▶ START bosing"
            return
        }

        val pending = pendingExecution
        if (pending != null) {
            if (nowMs - pending.sentAt > 12_000L) {
                pendingExecution = null
                executionSummary = "Ijro: aniq tasdiq olinmadi"
            } else if (nowMs - executionTradeNavAt > 1200L) {
                executionTradeNavAt = nowMs
                if (!clickBottomTabNode(isTrade = true, w = w, h = h)) tap(w * 0.50f, h * 0.89f)
            }
            lastStatusMsg = executionSummary
            return
        }
        val lockedNow = hasOpenPosOnChart || positionsLockedInMemory || nowMs < positionLockUntilMs
        if ((waitUntilPositionsClosed || TurboEngine.brainMode==BrainMode.SCREEN_QUANT) && lockedNow) {
            openSignalStreak = 0
            val pnlTxt = totalChartPnl?.let { " (${fmtUsd(it)})" } ?: ""
            lastStatusMsg = "${effCount} ta bitim$pnlTxt | Maqsad: +${fmt2(reqTotalTp)}$ / -${fmt2(reqTotalSl)}$"
            return
        }

        if (!MarketIntelEngine.isNetworkOnline) {
            openSignalStreak = 0
            lastStatusMsg = "🌐 Internet uzildi — qayta ulanish kutilmoqda..."
            return
        }

        // New research mode is deliberately observation-only; never dispatches order taps.
        // Existing exit/close processing above is untouched.
        if (TurboEngine.brainMode == BrainMode.SCALP_RESEARCH) {
            openSignalStreak = 0
            lastStatusMsg = sig.reasoning
            return
        }
        val curBase = MarketIntelEngine.normalizeBase(sym)
        if(TurboEngine.brainMode==BrainMode.SCREEN_QUANT){
            val excluded=unavailableBases.filterValues{it>nowMs}.keys
            val candidates=MarketIntelEngine.latestPicks.values.filter{p->
                p.baseSymbol in MarketIntelEngine.ALLOWED_BASES && p.source in setOf("BINANCE","YAHOO") &&
                nowMs-p.observedAtMs in 0L..360_000L && p.score>=74 && QuantCoordinator.side(p.direction)!=null &&
                p.baseSymbol !in excluded && !TurboEngine.isAssetInCooldown(p.baseSymbol,nowMs) &&
                (autoSwitchAssetEnabled || p.baseSymbol==curBase)
            }.map{ScreenHybridRouter.Candidate(it.baseSymbol,QuantCoordinator.side(it.direction)!!,it.score)}
            val quality=ScreenChartResearch.quality(sym,tf,bid,ask,System.currentTimeMillis())
            val target=screenTarget.choose(nowMs,curBase,candidates,sig.action,quality.issue!=ChartViewportQuality.Issue.READY)
            if(target==null){
                openSignalStreak=0;lastOpenSignalAction=""
                lastStatusMsg="NET: mos yangi signal kutilmoqda | "+sig.reasoning
                return
            }
            if(target.base!=curBase){
                openSignalStreak=0;lastOpenSignalAction=""
                lastStatusMsg="NET: ${target.base} ${target.side} ${target.score}/100 | grafik ochilmoqda"
                if(autoSwitchAssetEnabled && startScreenSwitch(curBase,target.base)){
                    needXRayNextScan=true
                    runAssetSwitchFlow(nodes,boxes,dropSyms,w,h,screen,regionalHeader)
                }
                return
            }
            if(quality.issue!=ChartViewportQuality.Issue.READY){
                openSignalStreak=0;lastOpenSignalAction=""
                // Never adjust an order/position level. Only a verified flat M5 chart.
                val chartText=(boxes.filter{it.rect.centerY() in (h*.17).toInt()..(h*.81).toInt()}.map{it.text}+nodes.filter{it.rect.centerY() in (h*.17).toInt()..(h*.81).toInt()}.map{it.text}).joinToString(" ")
                val obstruction=Regex("""(?i)\b(?:BUY|SELL)\s+(?:LIMIT|STOP|\d+[.,]\d+)|\b(?:SL|TP)\s*[:=]|NEW ORDER|НОВЫЙ ОРДЕР|MODIFY POSITION|ИЗМЕНИТЬ ПОЗИЦ""").containsMatchIn(chartText)
                if(obstruction||lockedNow||pendingExecution!=null){chartFitStatus="AUTO-FIT: order darajasi mavjud";lastStatusMsg=chartFitStatus;return}
                val decision=chartAutoFit.decide(curBase,lastAcceptedFrameAt,System.currentTimeMillis(),quality)
                val detail="${quality.issue} | ${quality.bars} sham | ${quality.spacing.toInt()}px"
                chartFitStatus=when(decision.state){
                    ChartAutoFit.State.MOVE->"AUTO-FIT ${decision.attempt}/5: ${decision.move} | $detail"
                    ChartAutoFit.State.EXHAUSTED->"AUTO-FIT: qayta urinish navbatda | $detail"
                    else->"AUTO-FIT: yangi kadr | $detail"
                }
                lastStatusMsg=chartFitStatus+" | "+sig.reasoning
                if(decision.state==ChartAutoFit.State.EXHAUSTED)screenTarget.defer(curBase,nowMs)
                if(decision.state==ChartAutoFit.State.MOVE && decision.move!=null)adjustChartViewport(curBase,decision.move,w,h)
                return
            }
            chartAutoFit.decide(curBase,lastAcceptedFrameAt,System.currentTimeMillis(),quality)
            chartFitStatus="AUTO-FIT: OK | ${quality.bars} sham"
            if(sig.action!=target.side){
                openSignalStreak=0;lastOpenSignalAction=""
                lastStatusMsg="NET: ${target.side} ${target.score}/100 | EKRAN: ${sig.action} | "+sig.reasoning
                return
            }
        }
        val candidate = MarketIntelEngine.getTopPick(unavailableBases.filterValues { it > nowMs }.keys)
        val route = if(TurboEngine.brainMode==BrainMode.SCREEN_QUANT) QuantCoordinator.Route.LOCAL else QuantCoordinator.route(autoSwitchAssetEnabled, curBase,
            candidate?.let { QuantCoordinator.Candidate(it.baseSymbol,it.direction,it.score) },
            sig.action, lockedNow, waitUntilPositionsClosed)
        when (route) {
            QuantCoordinator.Route.SWITCH_ASSET -> {
                openSignalStreak = 0
                if (tryStartAutoSwitch(curBase, sig.confidence, forceLeaveCurrent = false, selectedPick = candidate)) {
                    needXRayNextScan = true
                    runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen, regionalHeader)
                } else lastStatusMsg = "Radar: ${candidate?.mt5Symbol} | o‘tish navbatda"
                return
            }
            QuantCoordinator.Route.WAIT_SIGNAL -> {
                openSignalStreak = 0
                val global = MarketIntelEngine.getTopPick()
                lastStatusMsg = when {
                    sig.action == "LOT_BLOCKED" -> sig.reasoning
                    global != null && (unavailableBases[global.baseSymbol] ?: 0L) > nowMs ->
                        "Radar: ${global.mt5Symbol} vaqtincha topilmadi; qayta tekshiriladi"
                    TurboEngine.brainMode == BrainMode.PROFIT_VALIDATED -> "PROFIT: tasdiqlangan mos signal kutilmoqda"
                    else -> "Radar: yangi mos signal kutilmoqda"
                }
                return
            }
            QuantCoordinator.Route.WAIT_DIRECTION -> {
                openSignalStreak = 0
                lastStatusMsg = "Radar: ${candidate?.direction} | ${sig.reasoning}"
                return
            }
            QuantCoordinator.Route.MANAGE_POSITIONS -> return
            QuantCoordinator.Route.LOCAL -> {}
        }

        if (sig.action in listOf("WARMING", "SPREAD_HIGH", "LOT_BLOCKED", "NOT_ALLOWED")) {
            openSignalStreak = 0
            lastStatusMsg = sig.reasoning
            return
        }

        if (sig.action == "BUY" || sig.action == "SELL") {
            val signalKey = "$curBase:$tf:${sig.action}"
            openSignalStreak = if (lastOpenSignalAction == signalKey) openSignalStreak + 1 else 1
            lastOpenSignalAction = signalKey
            if (openSignalStreak < 2) {
                lastStatusMsg = "Tasdiqlanmoqda: ${sig.action} X${ordersPerSignal} (${sig.confidence}%)..."
                return
            }

            val requiredCooldown=if(TurboEngine.brainMode==BrainMode.SCREEN_QUANT) minOf(cooldownMs,2000L) else cooldownMs
            val remaining=requiredCooldown-(nowMs-lastTradeTime)
            val left=(remaining+999)/1000
            if (remaining > 0) {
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
                val cnt = ordersPerSignal
                if(burstInProgress || !VisionGuard.frameFresh(lastAcceptedFrameAt,System.currentTimeMillis())){lastStatusMsg="Yangi ijro kadri kutilmoqda";return}
                if (!OrderBatchPolicy.allows(lot, cnt, TurboEngine.maxAllowedLot)) {
                    lastStatusMsg = "XAVF: ${cnt}x${fmt2(lot)} = ${fmt2(lot * cnt)} > limit (${fmt2(TurboEngine.maxAllowedLot)})! 0.01 qo‘ying!"
                    return
                }

                lastTradeTime = nowMs
                openSignalStreak = 0
                activeOrderCount = cnt
                positionsLockedInMemory = true
                positionLockUntilMs = nowMs + 15_000L
                noPositionScansCount = 0

                val rect = if (sig.action == "BUY") buyRect else sellRect
                val cx = if (sig.action == "BUY") max(rect.centerX().toFloat(), w * 0.83f) else min(rect.centerX().toFloat(), w * 0.17f)
                val cy = rect.centerY().toFloat()
                val priceStr = TurboEngine.formatPrice(if (sig.action == "BUY") ask else bid)

                if(TurboEngine.brainMode==BrainMode.SCREEN_QUANT)screenTarget.clear()
                executeOrdersBurst(cx, cy, sig.action, priceStr, curBase, lot, cnt, tf, TurboEngine.brainMode)
            }
        } else {
            openSignalStreak = 0
            lastOpenSignalAction = ""
            lastStatusMsg = sig.reasoning
        }
    }

    /** A paired gesture confined to the chart canvas, never the toolbar or trade panel. */
    private fun adjustChartViewport(base:String,move:ChartAutoFit.Move,w:Int,h:Int){
        val expected=lastAcceptedWindow?:return
        val captured=lastAcceptedFrameAt
        fun allowed():Boolean = isTurboRunning && TurboEngine.brainMode==BrainMode.SCREEN_QUANT &&
            currentScreen==Mt5Screen.CHART && closeStage==CloseStage.IDLE && switchStage==SwitchStage.IDLE &&
            !burstInProgress && !positionsLockedInMemory && pendingExecution==null &&
            System.currentTimeMillis()>=positionLockUntilMs &&
            VisionGuard.exactBase(lastObservedChartSym)==base && lastObservedChartTf=="M5" &&
            captureTarget()==expected && VisionGuard.isMt5Package(findActiveAppRoot()?.packageName?.toString().orEmpty())
        if(viewportBusy||w<300||h<w||expected.multiple||w!=expected.displayWidth||h!=expected.displayHeight||
            !VisionGuard.frameFresh(captured,System.currentTimeMillis())||!allowed()){chartFitStatus="AUTO-FIT: gesture sharti tasdiqlanmadi";return}
        val center=w*.39f;val y=h*.55f
        val wide=w*.23f;val narrow=w*.055f
        fun stroke(x1:Float,x2:Float)=GestureDescription.StrokeDescription(
            Path().apply{moveTo(x1,y);lineTo(x2,y)},0L,420L)
        val builder=GestureDescription.Builder()
        when(move){
            ChartAutoFit.Move.ZOOM_OUT->{builder.addStroke(stroke(center-wide,center-narrow));builder.addStroke(stroke(center+wide,center+narrow))}
            ChartAutoFit.Move.ZOOM_IN->{builder.addStroke(stroke(center-narrow,center-wide));builder.addStroke(stroke(center+narrow,center+wide))}
            ChartAutoFit.Move.PAN_NEWEST->builder.addStroke(stroke(w*.64f,w*.22f))
        }
        viewportBusy=true
        lastAcceptedFrameAt=0L
        ScreenChartResearch.clear()
        latestSignal=null
        FloatingOverlayService.setXRayMode(true)
        serviceScope.launch(Dispatchers.Main){
            try{
                delay(80L)
                if(!allowed()||!VisionGuard.frameFresh(captured,System.currentTimeMillis())){chartFitStatus="AUTO-FIT: kadr eskirdi, harakat yuborilmadi";return@launch}
                val (pkg,n)=collectVisibleNodes(w,h)
                if(!VisionGuard.isMt5Package(pkg))return@launch
                val txt=n.joinToString(" "){it.upper}
                if(listOf("NEW ORDER","НОВЫЙ ОРДЕР","MODIFY POSITION","ИЗМЕНИТЬ ПОЗИЦ","CLOSE ALL POSITIONS","ЗАКРЫТЬ ВСЕ ПОЗИЦИИ").any{txt.contains(it)})return@launch
                val done=CompletableDeferred<Boolean>()
                val accepted=dispatchGesture(builder.build(),object:GestureResultCallback(){
                    override fun onCompleted(gestureDescription:GestureDescription){done.complete(true)}
                    override fun onCancelled(gestureDescription:GestureDescription){done.complete(false)}
                },uiHandler)
                if(accepted && withTimeoutOrNull(900L){done.await()}==true){
                    chartFitStatus="AUTO-FIT: gesture bajarildi, natija skanerlanmoqda"
                    delay(350L)
                }else chartFitStatus="AUTO-FIT: harakat tasdiqlanmadi"
            }finally{
                retryCaptureAfter=System.currentTimeMillis()+120L
                if(closeStage==CloseStage.IDLE&&switchStage==SwitchStage.IDLE)FloatingOverlayService.setXRayMode(false)
                viewportBusy=false
            }
        }
    }

    private fun startScreenSwitch(current:String,target:String):Boolean{
        val now=System.currentTimeMillis()
        if(target==current || target !in MarketIntelEngine.ALLOWED_BASES || positionsLockedInMemory || pendingExecution!=null ||
            now<positionLockUntilMs || switchStage!=SwitchStage.IDLE || now-lastSwitchAttemptTime<1200L)return false
        switchStage=SwitchStage.OPEN_DROPDOWN
        targetSwitchBase=target;targetSwitchLabel=target+"m"
        switchStartedAt=now;lastSwitchAttemptTime=now;switchRetries=0;switchScrollCount=0
        xrayHoldUntilMs=now+9500L
        FloatingOverlayService.setXRayMode(true)
        lastStatusMsg="SCREEN RADAR: $targetSwitchLabel grafik o‘qilmoqda"
        return true
    }

    private fun tryStartAutoSwitch(curBase: String, localConfidence: Int, forceLeaveCurrent: Boolean, selectedPick: WebAssetPick? = null): Boolean {
        val now = System.currentTimeMillis()
        unavailableBases.entries.removeIf { it.value <= now }

        if (now - lastSwitchAttemptTime < 3_000L) return false

        val topPick = selectedPick ?: MarketIntelEngine.getTopPick(unavailableBases.keys) ?: return false
        if (topPick.baseSymbol == curBase || topPick.score < 74 ||
            !(topPick.direction.startsWith("BUY") || topPick.direction.startsWith("SELL"))) return false
        if (!forceLeaveCurrent && now - lastSwitchTime < 5_000L) return false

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
        nodes: List<NodeInfo>, boxes: List<OcrBox>, dropSyms: List<OcrBox>, w: Int, h: Int, screen: Mt5Screen,
        regionalHeader: VisionGuard.Header? = null
    ) {
        if (!isTurboRunning || !autoSwitchAssetEnabled || ((waitUntilPositionsClosed || TurboEngine.brainMode==BrainMode.SCREEN_QUANT) && positionsLockedInMemory)) {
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
                    runAssetSwitchFlow(nodes, boxes, dropSyms, w, h, screen, regionalHeader)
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
                    if (++switchRetries <= 2) return
                    unavailableBases[targetSwitchBase]=System.currentTimeMillis()+30_000L
                    lastStatusMsg="Aktiv menyusi tasdiqlanmadi; takroriy bosish to‘xtatildi"
                    lastSwitchAttemptTime=System.currentTimeMillis();resetSwitch()
                    return
                }

                val targetBox = dropSyms.firstOrNull { VisionGuard.exactBase(it.text) == targetSwitchBase }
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
                    val newSym = regionalHeader?.symbol ?: extractChartHeaderSymbol(nodes, boxes, w, h).first
                    val newBase = VisionGuard.exactBase(newSym.orEmpty()).orEmpty()
                    val now = System.currentTimeMillis()
                    lastSwitchTime = now
                    lastSwitchAttemptTime = now
                    lastBotSwitchCompletedAt = now
                    if (newBase == targetSwitchBase) {
                        if (!newSym.isNullOrBlank()) lastObservedChartSym = newSym
                        lastObservedChartPrice = 0.0
                        openSignalStreak = 0
                        beep(true)
                        lastStatusMsg = "✅ O‘tildi: ${newSym ?: targetSwitchLabel} — Quant tahlil faol!"
                    } else {
                        unavailableBases[targetSwitchBase] = now + 60_000L
                        lastStatusMsg = "Aktiv tasdiqlanmadi: $targetSwitchLabel"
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

    private fun executeOrdersBurst(cx: Float, cy: Float, side: String, priceStr: String, base: String, lot: Double, cnt:Int, tf:String, mode:BrainMode) {
        if (burstInProgress || !OrderBatchPolicy.allows(lot,cnt,TurboEngine.maxAllowedLot)) return
        val frameAt=lastAcceptedFrameAt
        val frameWindow=lastAcceptedWindow ?: return
        val started=System.currentTimeMillis()
        if(!VisionGuard.frameFresh(frameAt,started))return
        burstInProgress=true
        val ob=FloatingOverlayService.overlayBounds
        val needPass=!ob.isEmpty && ob.contains(cx.toInt(),cy.toInt())
        if(needPass){
            xrayHoldUntilMs=max(xrayHoldUntilMs,started+4000L)
            FloatingOverlayService.setXRayMode(true)
        }
        serviceScope.launch(Dispatchers.Main){
            var sent=0
            var completed=0
            try{
                if(needPass)delay(70L)
                for(i in 1..cnt){
                    val now=System.currentTimeMillis()
                    if(!isTurboRunning || currentScreen!=Mt5Screen.CHART || closeStage!=CloseStage.IDLE ||
                        switchStage!=SwitchStage.IDLE || VisionGuard.exactBase(lastObservedChartSym)!=base ||
                        TurboEngine.brainMode!=mode || !OrderBatchPolicy.allows(lot,cnt,TurboEngine.maxAllowedLot) ||
                        now-started !in 0L..2000L || captureTarget()!=frameWindow)break
                    val (pkg,nodes)=collectVisibleNodes(frameWindow.displayWidth,frameWindow.displayHeight)
                    if(!VisionGuard.isMt5Package(pkg))break
                    val text=nodes.joinToString(" "){it.upper}
                    if(listOf("NEW ORDER","НОВЫЙ ОРДЕР","MARKET EXECUTION","ИСПОЛНЕНИЕ ПО РЫНКУ","CLOSE ALL POSITIONS","ЗАКРЫТЬ ВСЕ ПОЗИЦИИ").any{text.contains(it)})break
                    val observed=VisionGuard.header(nodes.filter{it.rect.centerY() in (frameWindow.displayHeight*.155).toInt()..(frameWindow.displayHeight*.205).toInt()}.map{it.text},
                        nodes.filter{it.rect.centerY() in (frameWindow.displayHeight*.04).toInt()..(frameWindow.displayHeight*.11).toInt()}.map{it.text})
                    if(observed!=null && (VisionGuard.exactBase(observed.symbol)!=base || observed.timeframe!=tf))break
                    val result=CompletableDeferred<Boolean>()
                    val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply{moveTo(cx,cy)},0L,60L)).build()
                    val accepted=dispatchGesture(gesture,object:GestureResultCallback(){
                        override fun onCompleted(gestureDescription:GestureDescription){result.complete(true)}
                        override fun onCancelled(gestureDescription:GestureDescription){result.complete(false)}
                    },uiHandler)
                    if(!accepted)break
                    sent++
                    val ok=withTimeoutOrNull(600L){result.await()}==true
                    if(!ok)break
                    completed++
                    lastStatusMsg="SO'ROV ${completed}/$cnt: $side @ $priceStr"
                    if(i<cnt)delay(110L)
                }
            } finally {
                if(sent>0){
                    pendingDesiredCount=cnt
                    activeOrderCount=sent
                    pendingExecution=ExecutionEngine.Request(base,side,lot,sent,System.currentTimeMillis())
                    executionTradeNavAt=0L
                    executionSummary="Ijro: $sent/$cnt yuborildi, $completed gesture yakunlandi | broker tekshirilmoqda"
                }else{
                    executionSummary="Ijro: 0/$cnt | yangi xavfsiz kadr kerak"
                }
                lastStatusMsg=executionSummary
                if(needPass && closeStage==CloseStage.IDLE && switchStage==SwitchStage.IDLE){
                    xrayHoldUntilMs=0L
                    FloatingOverlayService.setXRayMode(false)
                }
                burstInProgress=false
            }
        }
    }

    private fun observeExecution(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int) {
        val request = pendingExecution ?: return
        val rows = (nodes.map { it.text to it.rect } + boxes.map { it.text to it.rect })
            .filter { (_,r) -> r.centerY() in (h*0.24).toInt()..(h*0.84).toInt() && r.centerX() < w*0.67 }
            .mapNotNull { (s,r) -> ExecutionEngine.position(s)?.let { it to r.centerY() } }
            .sortedBy { it.second }.fold(mutableListOf<Pair<ExecutionEngine.Position,Int>>()) { acc,row ->
                if(acc.none { kotlin.math.abs(it.second-row.second)<h*0.012 && it.first==row.first }) acc.add(row)
                acc
            }.map { it.first }
        val obs = ExecutionEngine.observe(request,rows)
        if (obs.matchesRequestedVolume) {
            executionSummary = "Ijro: ${obs.matchingRows}/$pendingDesiredCount mos qator, ${fmt2(obs.matchingVolume)} lot | broker ID tekshirilmagan"
            pendingExecution = null
        } else if (System.currentTimeMillis()-request.sentAt>12_000L) {
            executionSummary = "Ijro: ${obs.matchingRows}/$pendingDesiredCount mos qator | to‘liq tasdiq yo‘q, qayta yuborilmadi"
            pendingExecution = null
        } else {
            executionSummary = "Ijro: ${obs.matchingRows}/$pendingDesiredCount mos qator | tekshirilmoqda"
        }
    }

    private fun analyzeHistoryScreen(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int) {
        val profit = readRightValueByLabel(nodes, listOf("ПРИБЫЛЬ", "PROFIT"), w, h)
        val bal = readRightValueByLabel(nodes, listOf("БАЛАНС", "BALANCE"), w, h)
        if (bal != null && bal > 1.0) knownAccountBalance = bal

        val closedRows = scanPositions(bmp, scale, nodes, boxes, w, h)
        val selectedPositions = try {
            val root = findActiveAppRoot()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            if (root != null) queue.add(root)
            var selected = false
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                val label = n.text?.toString()?.uppercase(Locale.US).orEmpty()
                if (n.isVisibleToUser && (n.isSelected || n.isChecked) && label in listOf("ПОЗИЦИИ","POSITIONS")) selected = true
                for(i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
            selected
        } catch (_:Exception) { false }
        if (selectedPositions) {
            val timeRx = Regex("""\d{4}\.\d{2}\.\d{2} \d{2}:\d{2}:\d{2}""")
            val pxRx = Regex("""[\d., ]+\s*→\s*[\d., ]+""")
            val all = nodes.map { it.text to it.rect } + boxes.map { it.text to it.rect }
            val samples = all.mapNotNull { (raw,r) ->
                val pos = ExecutionEngine.position(raw) ?: return@mapNotNull null
                if (r.centerY() !in (h*0.36).toInt()..(h*0.85).toInt() || r.centerX()>w*0.65) return@mapNotNull null
                val near = all.filter { (_,q) -> kotlin.math.abs(q.centerY()-r.centerY())<h*0.028 }
                val ts = near.mapNotNull { timeRx.find(it.first)?.value }.distinct().singleOrNull() ?: return@mapNotNull null
                val px = near.mapNotNull { pxRx.find(it.first)?.value?.trim() }.distinct().singleOrNull() ?: return@mapNotNull null
                val amounts = near.filter { it.second.centerX()>w*0.83 }.mapNotNull { (s,q) ->
                    VisionGuard.strictMoney(s)?.let { v -> VisionGuard.floatingPill(v,s,detectRectTextColor(bmp,q,scale).name) }
                }.distinct()
                val pnl = amounts.singleOrNull() ?: return@mapNotNull null
                LearningEngine.sample(pos.symbol,pos.side,pos.lot,ts,px,pnl)
            }
            LocalLearningJournal.add(samples)
        }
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

    private fun readVerifiedTradePnl(
        bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, positions: List<PosRow>, h: Int
    ): Double? {
        // Only the account-wide floating P/L in the Trade header is authoritative.
        // Visible rows may be a subset of all positions.
        val candidates = boxes.filter { it.rect.top < h * 0.14 }.map { it.text } +
            nodes.filter { it.rect.top < h * 0.14 }.map { it.text }
        return VisionGuard.accountPnl(candidates)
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
        if (!isTurboRunning || !autoCloseEnabled) return
        closeStage = stage
        closeThresholdVerified = stage == CloseStage.TAP_BULK_DOTS
        closeStartedAt = System.currentTimeMillis()
        closeRetries = 0
        closeReason = reason
        closeTriggeredAt = closeStartedAt
        closePnl = pnl
        xrayHoldUntilMs = System.currentTimeMillis() + 5500L
        FloatingOverlayService.setXRayMode(true)
    }

    private fun runStrictBulkClose(
        bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, full: String, w: Int, h: Int, screen: Mt5Screen
    ) {
        if (!isTurboRunning || !autoCloseEnabled) { resetClose(); return }
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        if (screen == Mt5Screen.BULK_MENU) {
            if (closeStage == CloseStage.VERIFY_CLOSED || closeStage == CloseStage.TO_CHART) return
            if (closeStage != CloseStage.WAIT_BULK_MENU || !closeThresholdVerified) { resetClose(); return }
            val clicked = clickCloseAllNode() || clickCloseAllByOcr(boxes, w, h)
            if (clicked) {
                markCloseRequested()
            } else {
                // Retain the existing bounded transaction while a verified menu is visible.
                // Never substitute guessed screen coordinates for the exact action label.
                lastStatusMsg = "$label -> yopish tugmasi qayta o‘qilmoqda"
            }
            return
        }

        if (screen != Mt5Screen.CHART && screen != Mt5Screen.TRADE) {
            if (closeStage == CloseStage.VERIFY_CLOSED || closeStage == CloseStage.TO_CHART) {
                emptyTradeFrames = 0
                lastStatusMsg = "MT5 oynasi tasdiqlanishi kutilmoqda"
                return
            }
            resetClose(); return
        }

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (screen == Mt5Screen.TRADE) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                } else if (screen == Mt5Screen.CHART) {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    if (!clickBottomTabNode(isTrade = true, w = w, h = h)) tap(w * 0.50f, h * 0.89f)
                    if (++closeRetries >= 2) resetClose()
                } else resetClose()
            }

            CloseStage.TAP_BULK_DOTS -> {
                if (screen != Mt5Screen.TRADE) { resetClose(); return }
                updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)

                val positions = scanPositions(bmp, scale, nodes, boxes, w, h)
                if (positions.isEmpty() && !posRowRegex.containsMatchIn(full) &&
                    readVerifiedTradePnl(bmp, scale, nodes, boxes, positions, h) == null) {
                    lastStatusMsg = "Pozitsiyalar tasdiqlanmoqda"; return
                }

                val realCount = positions.size.coerceAtLeast(1)
                activeOrderCount = realCount
                val realTp = totalTargetTp(realCount)
                val realSl = totalTargetSl(realCount)

                val realPnl = readVerifiedTradePnl(bmp, scale, nodes, boxes, positions, h)
                if (realPnl == null) {
                    lastStatusMsg = "Umumiy PnL o'qilmoqda"; return
                }
                val confirmedReason = VisionGuard.threshold(realPnl, realTp, realSl)
                // Chart P/L starts navigation; the Trade header confirms the basket before the close request.
                if (!closeThresholdVerified) {
                    if (confirmedReason == null) {
                        resetClose()
                        lastStatusMsg = "Umumiy PnL chegaraga yetmagan"
                        return
                    }
                    closeThresholdVerified = true
                    closeReason = confirmedReason
                }
                if (closeReason == "TP" && confirmedReason == "SL") closeReason = "SL"
                closePnl = realPnl

                val tappedDots = clickPositionsDotsNode(w) || run {
                    val posHeader = boxes.firstOrNull {
                        it.rect.centerY() in (h * 0.22).toInt()..(h * 0.42).toInt() &&
                            (it.upper.trim() == "ПОЗИЦИИ" || it.upper.trim() == "POSITIONS")
                    }
                    val firstRowTop = positions.minOfOrNull { it.rect.top }
                    if (posHeader != null) tap(w * 0.933f, posHeader.rect.centerY().toFloat())
                    else if (firstRowTop != null) {
                        val dotsY = (firstRowTop - h * 0.032f).coerceIn(h * 0.27f, h * 0.35f)
                        tap(w * 0.933f, dotsY)
                    } else false
                }

                if (tappedDots) {
                    lastStatusMsg = "$label -> Позиции (...) bosildi, menyu kutilmoqda..."
                    closeStage = CloseStage.WAIT_BULK_MENU
                    closeStartedAt = System.currentTimeMillis()
                } else resetClose()
            }

            CloseStage.WAIT_BULK_MENU -> {
                // Do not toggle the dots while the sheet is still opening or being captured.
                if (screen == Mt5Screen.TRADE &&
                    System.currentTimeMillis() - closeStartedAt < 800L) return
                if (screen == Mt5Screen.TRADE && ++closeRetries <= 1) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                } else {
                    lastStatusMsg = "Menyu ochilmadi — toza bekor qilindi"
                    resetClose()
                }
            }

            CloseStage.VERIFY_CLOSED -> {
                if (screen != Mt5Screen.TRADE) {
                    emptyTradeFrames = 0
                    return
                }
                updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
                val remaining = scanPositions(bmp, scale, nodes, boxes, w, h)
                val remainingPnl = readVerifiedTradePnl(bmp, scale, nodes, boxes, remaining, h)
                val allText = full + " " + nodes.joinToString(" ") { it.upper }
                val empty = isEmptyTrade(nodes,boxes,allText,remainingPnl,remaining.isNotEmpty(),w,h)
                emptyTradeFrames = CloseRecovery.nextEmptyCount(emptyTradeFrames,empty)
                if (emptyTradeFrames < 2) {
                    lastStatusMsg = "Pozitsiyalar yopilgani tekshirilmoqda"
                    return
                }
                positionsLockedInMemory = false; positionLockUntilMs = 0L; activeOrderCount = ordersPerSignal
                lastSwitchTime = 0L; manualHoldUntilMs = 0L
                pendingExecution = null; executionTradeNavAt = 0L
                val isWin = closeReason == "TP"
                if (isWin) tpClosedCount++ else slClosedCount++
                beep(isWin)
                lastStatusMsg = "Pozitsiyalar ko‘rinmayapti ($closeReason); haqiqiy natija tarixda"
                closeStage = CloseStage.TO_CHART
                closeStartedAt = System.currentTimeMillis()
                closeRetries = 0
                lastReturnTapAt = 0L
                if (!autoReturnToChart) { returnAfterCloseRequested = false; resetClose(); return }
                // No extra screenshot before the first return request.
                requestChartReturn(w,h)
            }

            CloseStage.TO_CHART -> {
                if (!autoReturnToChart) { returnAfterCloseRequested = false; resetClose(); return }
                if (screen == Mt5Screen.CHART) {
                    returnAfterCloseRequested = false
                    resetClose()
                    lastStatusMsg = "Grafik ochilgani tasdiqlandi"
                    return
                }
                val now = System.currentTimeMillis()
                if (screen == Mt5Screen.TRADE && CloseRecovery.canRetry(lastReturnTapAt,now,closeRetries)) {
                    requestChartReturn(w,h)
                }
            }

            CloseStage.IDLE -> {}
        }
    }

    private fun requestChartReturn(w:Int,h:Int) {
        lastStatusMsg = "Grafikga qaytilmoqda..."
        if (!clickBottomTabNode(isTrade = false, w = w, h = h)) tap(w * 0.30f, h * 0.89f)
        lastReturnTapAt = System.currentTimeMillis()
        closeRetries++
    }

    private fun isEmptyTrade(nodes:List<NodeInfo>,boxes:List<OcrBox>,allText:String,pnl:Double?,
                             hasRows:Boolean,w:Int,h:Int):Boolean {
        val fields = nodes.map { it.text to it.rect } + boxes.map { it.text to it.rect }
        fun value(vararg labels:String):Double? {
            val labelRects = fields.filter { (text,r) ->
                r.centerX()<w*0.5 && CloseRecovery.exactLabel(text,labels.toList())
            }.map { it.second }
            val values = labelRects.mapNotNull { l ->
                fields.filter { (text,r) -> r.centerX()>w*0.5 &&
                    abs(r.centerY()-l.centerY()) <= h*0.012 && VisionGuard.strictMoney(text)!=null }
                    .minByOrNull { abs(it.second.centerY()-l.centerY()) }
                    ?.let { VisionGuard.strictMoney(it.first) }
            }.distinct()
            return values.singleOrNull()
        }
        val balance=value("БАЛАНС","BALANCE")
        val equity=value("СРЕДСТВА","EQUITY")
        val margin=value("МАРЖА","MARGIN")
        val hasFreeMargin=allText.contains("СВОБОДНАЯ МАРЖА") || allText.contains("FREE MARGIN")
        return CloseRecovery.emptyTrade(hasRows || posRowRegex.containsMatchIn(allText),pnl,hasFreeMargin,balance,equity,margin)
    }

    private fun clickBottomTabNode(isTrade: Boolean, w: Int, h: Int): Boolean {
        if (!isTurboRunning) return false
        val root = findActiveAppRoot() ?: return false
        val keys = if (isTrade) listOf("Торговля", "Trade") else listOf("Чарты", "Charts")
        val targetXMin = if (isTrade) (w * 0.40).toInt() else (w * 0.20).toInt()
        val targetXMax = if (isTrade) (w * 0.60).toInt() else (w * 0.40).toInt()

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.top >= (h * 0.83).toInt() && r.centerX() in targetXMin..targetXMax) {
                val txt = node.text?.toString() ?: ""
                val desc = node.contentDescription?.toString() ?: ""
                if (keys.any { k -> txt.contains(k, ignoreCase = true) || desc.contains(k, ignoreCase = true) }) {
                    if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    var p = node.parent
                    while (p != null) {
                        if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                        p = p.parent
                    }
                    return tap(r.centerX().toFloat(), r.centerY().toFloat())
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun clickPositionsDotsNode(screenW: Int): Boolean {
        if (!isTurboRunning) return false
        val root = findActiveAppRoot() ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val txt = node.text?.toString() ?: ""
            if (txt.equals("Позиции", ignoreCase = true) || txt.equals("Positions", ignoreCase = true)) {
                val parent = node.parent
                if (parent != null) {
                    for (i in 0 until parent.childCount) {
                        val sibling = parent.getChild(i) ?: continue
                        val r = Rect()
                        sibling.getBoundsInScreen(r)
                        if (r.centerX() > screenW * 0.80) {
                            if (sibling.isClickable && sibling.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                            return tap(r.centerX().toFloat(), r.centerY().toFloat())
                        }
                    }
                }
                val rowRect = Rect()
                node.getBoundsInScreen(rowRect)
                if (!rowRect.isEmpty) return tap(screenW * 0.933f, rowRect.centerY().toFloat())
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun clickCloseAllNode(allowGesture:Boolean = true): Boolean {
        if (!isTurboRunning) return false
        val root = findActiveAppRoot() ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val txt = node.text?.toString() ?: ""
            val desc = node.contentDescription?.toString() ?: ""
            if (VisionGuard.isCloseAllLabel(txt) || VisionGuard.isCloseAllLabel(desc)) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                var p = node.parent
                while (p != null) {
                    if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    p = p.parent
                }
                val r = Rect()
                node.getBoundsInScreen(r)
                if (allowGesture && !r.isEmpty) return tap(r.centerX().toFloat(), r.centerY().toFloat())
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun clickCloseAllByOcr(boxes: List<OcrBox>, w: Int, h: Int): Boolean {
        if (!isTurboRunning) return false
        val btn = boxes.firstOrNull {
            it.rect.top in (h * 0.75).toInt()..(h * 0.88).toInt() &&
                it.rect.centerX() < w * 0.70 &&
                VisionGuard.isCloseAllLabel(it.text)
        } ?: return false
        return tap(btn.rect.centerX().toFloat(), btn.rect.centerY().toFloat())
    }

    private fun scanPositions(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int): List<PosRow> {
        val tol = (h * 0.035).toInt()
        val combined = mutableListOf<OcrBox>()
        nodes.forEach { combined.add(OcrBox(it.text, it.upper, it.rect)) }
        boxes.forEach { combined.add(it) }

        return combined.filter { it.rect.top in (h * 0.24).toInt()..(h * 0.84).toInt() && it.rect.centerX() < w * 0.65 }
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

    private fun extractChartPnlStrict(
        bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int, regionalPnlText: String = ""
    ): Triple<Double?, Boolean, Int> {
        val linePnls = boxes
            .filter { it.rect.top in (h * 0.17).toInt()..(h * 0.83).toInt() }
            .mapNotNull { b -> chartPnlRegex.find(b.text)?.let { m -> parsePnl(m.groupValues[1])?.let { Pair(b.rect.centerY(), it) } } }
            .distinctBy { it.first / 30 }
            .map { it.second }

        val hasLineOrder = linePnls.isNotEmpty()
        val pillRect = Rect((w * 0.40).toInt(), (h * 0.885).toInt(), (w * 0.60).toInt(), (h * 0.925).toInt())
        val pillValue = VisionGuard.strictMoney(regionalPnlText)
        if (pillValue != null) {
            val pillColor = detectRectTextColor(bmp, pillRect, scale)
            val signed = VisionGuard.floatingPill(pillValue, regionalPnlText, pillColor.name)
            if (signed != null) return Triple(signed, true, activeOrderCount)
        }

        val tabBox = boxes.firstOrNull {
            it.rect.centerX() in (w * 0.40).toInt()..(w * 0.60).toInt() &&
                it.rect.top >= (h * 0.865).toInt() && it.rect.bottom <= (h * 0.945).toInt() &&
                parsePnl(it.upper) != null
        }
        val tabNode = if (tabBox == null) nodes.firstOrNull {
            it.rect.centerX() in (w * 0.40).toInt()..(w * 0.60).toInt() &&
                it.rect.top >= (h * 0.865).toInt() && it.rect.bottom <= (h * 0.945).toInt() &&
                parsePnl(it.upper) != null
        } else null

        val tabRect = tabBox?.rect ?: tabNode?.rect
        val rawStr = (tabBox?.upper ?: tabNode?.upper)?.trim()
        val tabVal = rawStr?.let { VisionGuard.strictMoney(it) }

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
                return Triple(null, true, activeOrderCount)
            }

            val total = VisionGuard.floatingPill(tabVal, rawStr, color.name)
                ?: return Triple(null, hasLineOrder, if (hasLineOrder) activeOrderCount else 0)
            val inferredCnt = if (linePnls.size == 1 && abs(linePnls[0]) >= 0.04) {
                (abs(total) / abs(linePnls[0])).roundToInt().coerceIn(1, 30)
            } else {
                activeOrderCount
            }
            return Triple(total, true, inferredCnt)
        }

        if (hasLineOrder) return Triple(null, true, activeOrderCount)
        return Triple(null, false, 0)
    }

    private fun applyColorSign(v: Double, color: PillColor): Double = when (color) {
        PillColor.RED -> -abs(v)
        PillColor.BLUE -> abs(v)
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

    private fun dispatchDirectTap(x: Float, y: Float): Boolean {
        if (!isTurboRunning || Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
            !isMetaTraderPkg(findActiveAppRoot()?.packageName?.toString().orEmpty())) return false
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, 60L))
            .build()
        return dispatchGesture(g, null, null)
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
        if (!isTurboRunning || Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
            !isMetaTraderPkg(findActiveAppRoot()?.packageName?.toString().orEmpty())) return false
        val ob = FloatingOverlayService.overlayBounds
        val busyFlow = closeStage != CloseStage.IDLE || switchStage != SwitchStage.IDLE
        val passThrough = busyFlow || (!ob.isEmpty && ob.contains(tx, ty))
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build()
        if (passThrough) {
            val releaseAt = System.currentTimeMillis() + dur + 180L
            if (releaseAt > xrayHoldUntilMs) xrayHoldUntilMs = releaseAt
            FloatingOverlayService.setXRayMode(true)
            uiHandler.postDelayed({ if (isTurboRunning && isMetaTraderPkg(findActiveAppRoot()?.packageName?.toString().orEmpty()) && (closeStage == CloseStage.IDLE || autoCloseEnabled)) dispatchGesture(g, null, null) }, 45L)
            if (!busyFlow) {
                uiHandler.postDelayed({
                    if (closeStage == CloseStage.IDLE && switchStage == SwitchStage.IDLE && System.currentTimeMillis() >= xrayHoldUntilMs - 10L) {
                        FloatingOverlayService.setXRayMode(false)
                    }
                }, dur + 190L)
            }
            return true
        }
        return dispatchGesture(g, null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}
