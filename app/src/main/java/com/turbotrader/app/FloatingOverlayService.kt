package com.turbotrader.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.*
import android.widget.*
import kotlinx.coroutines.*
import java.util.Locale

class FloatingOverlayService : Service() {

    companion object {
        @Volatile var overlayBounds = Rect()
        private val overlayCommands = FusionOverlayCommands()
        val isXRayHidden: Boolean get() = overlayCommands.hidden()
        internal fun overlayCaptureState(): Pair<Boolean,Long> =
            (activeInstance?.overlayHiddenApplied ?: true) to overlayRenderRevision
        @Volatile private var overlayRenderRevision = 0L
        @Volatile private var activeInstance: FloatingOverlayService? = null
        private val mainHandler = Handler(Looper.getMainLooper())

        fun setXRayMode(hidden: Boolean) = renderOverlay(overlayCommands.request(hidden))

        internal fun holdOverlayForBurst(owner: Any): Boolean {
            val request = overlayCommands.holdForBurst(owner) ?: return false
            renderOverlay(request)
            return true
        }

        internal fun releaseOverlayForBurst(owner: Any) {
            overlayCommands.releaseBurst(owner)?.let(::renderOverlay)
        }

        private fun renderOverlay(request: FusionOverlayCommands.Request) {
            val apply = Runnable {
                overlayCommands.applyIfCurrent(request) { value ->
                    activeInstance?.applyXRay(value)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) apply.run() else mainHandler.post(apply)
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var rootView: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var titleTv: TextView
    private lateinit var priceTv: TextView
    private lateinit var tpSlTv: TextView
    private lateinit var indTv: TextView
    private lateinit var radarTv: TextView
    private lateinit var msgTv: TextView
    private lateinit var startBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var tpBtn: Button
    private var layoutParams: WindowManager.LayoutParams? = null
    private var uiJob: Job? = null
    @Volatile private var overlayHiddenApplied = false
    private var minimized = false
    private var pulseTick = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        overlayRenderRevision++
        MarketIntelEngine.bindNetworkMonitor(applicationContext)
        MarketIntelEngine.start()
        startNotif()
        buildUi()
        overlayCommands.applyLatest { applyXRay(it) }
        startLoop()
    }

    private fun applyXRay(hidden: Boolean) {
        overlayRenderRevision++
        val p = layoutParams ?: return
        try {
            p.alpha = if (hidden) 0f else 1f
            p.flags = if (hidden) {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }
            wm.updateViewLayout(rootView, p)
            overlayHiddenApplied = hidden
        } catch (_: Exception) { overlayHiddenApplied = false }
    }

    private fun startNotif() {
        try {
            val chId = "apex_v18"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .createNotificationChannel(NotificationChannel(chId, "Apex v18.0 Quant", NotificationManager.IMPORTANCE_LOW))
                startForeground(101, Notification.Builder(this, chId).setContentTitle("APEX QUANT v18.0 PRO").setSmallIcon(android.R.drawable.ic_media_play).build())
            }
        } catch (_: Exception) {}
    }

    private fun buildUi() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val startY = (resources.displayMetrics.heightPixels * 0.245).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 22; y = startY }
        layoutParams = params

        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 14, 20, 15)
            background = boxBg("#EE090D16", 24f, "#475569")
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleTv = tv("⠿ APEX v18.0 [KUZATUV]", 11f, "#94A3B8", true).apply { setPadding(0, 0, 16, 0) }
        val minTv = tv("  —  ", 14f, "#FFFFFF", true).apply {
            setOnClickListener {
                minimized = !minimized
                body.visibility = if (minimized) View.GONE else View.VISIBLE
                text = if (minimized) "  +  " else "  —  "
                updateBounds()
            }
        }
        val closeTv = tv("  ✕ ", 13f, "#FF5252", true).apply {
            setOnClickListener {
                Mt5AccessibilityService.instance?.cancelStartPreflight()
                Mt5AccessibilityService.isTurboRunning = false
                overlayBounds = Rect()
                stopSelf()
            }
        }
        header.addView(titleTv); header.addView(minTv); header.addView(closeTv)

        header.setOnTouchListener(object : View.OnTouchListener {
            var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
            override fun onTouch(v: View?, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = e.rawX; ty = e.rawY; return true }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = ix + (e.rawX - tx).toInt()
                        params.y = iy + (e.rawY - ty).toInt()
                        wm.updateViewLayout(rootView, params)
                        updateBounds()
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val safeTopY = (resources.displayMetrics.heightPixels * 0.235).toInt()
                        if (params.y < safeTopY) {
                            params.y = safeTopY
                            wm.updateViewLayout(rootView, params)
                            updateBounds()
                        }
                        return true
                    }
                }
                return false
            }
        })

        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 6, 0, 0) }
        priceTv = tv("MT5 kutilmoqda...", 11.5f, "#FFFFFF", false, true)
        tpSlTv = tv("⏸ Kutish rejimi (START bosing)", 10.5f, "#94A3B8", false, true)
        indTv = tv("Rejim: -- | Kuch: --% | ADX: --", 10.5f, "#38BDF8", false, true)
        radarTv = tv("🌐 8 aktiv Quant tahlili yuklanmoqda...", 10.5f, "#FACC15", true)
        msgTv = tv("APEX v18.0 tayyor — START bosing", 10.5f, "#E2E8F0").apply { setPadding(0, 2, 0, 8) }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = miniBtn("▶ START", "#00E676", Color.BLACK) {
            val service = Mt5AccessibilityService.instance
            val activePackage = service?.rootInActiveWindow?.packageName?.toString()
            when (FusionStartRouting.action(service != null, Mt5AccessibilityService.isTurboRunning,
                service?.isStartPreflightRunning() == true,
                service?.isFusionSourceAuditRunning() == true, activePackage)) {
                FusionStartRouting.Action.STOP_TRADING -> Mt5AccessibilityService.isTurboRunning = false
                FusionStartRouting.Action.STOP_PREFLIGHT -> service?.cancelStartPreflight()
                FusionStartRouting.Action.SERVICE_REQUIRED ->
                    Toast.makeText(this,"Accessibility xizmatini tekshiring",Toast.LENGTH_LONG).show()
                FusionStartRouting.Action.WAIT_FOR_AUDIT ->
                    Toast.makeText(this,"OANDA tahlili yakunlanishini kuting",Toast.LENGTH_SHORT).show()
                FusionStartRouting.Action.START_OANDA -> {
                    if (service?.startOandaPreflight() == false) {
                        Toast.makeText(this,Mt5AccessibilityService.fusionAuditStatus,Toast.LENGTH_SHORT).show()
                    }
                }
                FusionStartRouting.Action.START_MT5 -> {
                    val pkg = "net.metaquotes.metatrader5"
                    try {
                        if (activePackage != pkg) {
                            val intent = packageManager.getLaunchIntentForPackage(pkg)
                                ?: throw IllegalStateException()
                            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    } catch (_: RuntimeException) {
                        Toast.makeText(this,"MT5 ochilmadi",Toast.LENGTH_LONG).show()
                        return@miniBtn
                    }
                    Mt5AccessibilityService.isTurboRunning = true
                    TurboEngine.reset()
                    MarketIntelEngine.forceRefreshNow()
                }
            }
        }
        modeBtn = miniBtn("QUANT", "#1E293B", Color.WHITE) {
            val all = BrainMode.values()
            TurboEngine.brainMode = all[(TurboEngine.brainMode.ordinal + 1) % all.size]
        }
        tpBtn = miniBtn("TP/SL:ON", "#0F291E", Color.parseColor("#00E676")) {
            Mt5AccessibilityService.autoCloseEnabled = !Mt5AccessibilityService.autoCloseEnabled
        }

        row.addView(startBtn); row.addView(space(8)); row.addView(modeBtn); row.addView(space(8)); row.addView(tpBtn)
        val probeBtn = miniBtn("TV OCR TEST", "#1E293B", Color.WHITE) {
            val service = Mt5AccessibilityService.instance
            if (service == null) {
                Toast.makeText(this,"Accessibility xizmatini yoqing",Toast.LENGTH_SHORT).show()
            } else service.probeFusionChartText()
        }
        val auditBtn = miniBtn("OANDA X8 TEST", "#1E293B", Color.WHITE) {
            val service = Mt5AccessibilityService.instance
            if (service == null) {
                Toast.makeText(this,"Accessibility xizmatini yoqing",Toast.LENGTH_SHORT).show()
            } else service.toggleFusionSourceAudit()
        }
        val chartAuditBtn = miniBtn("OANDA X8 MTF TEST", "#1E293B", Color.WHITE) {
            val service = Mt5AccessibilityService.instance
            if (service == null) {
                Toast.makeText(this,"Accessibility xizmatini yoqing",Toast.LENGTH_SHORT).show()
            } else service.toggleFusionSourceAudit(openCharts = true)
        }
        val reportBtn = miniBtn("X8 COPY REPORT", "#1E293B", Color.WHITE) {
            val report=Mt5AccessibilityService.fusionAuditReport
            if (report.isBlank()) {
                Toast.makeText(this,"Avval X8 sinovini ishga tushiring",Toast.LENGTH_SHORT).show()
            } else {
                try {
                    val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Fusion X8 audit",report))
                    Toast.makeText(this,"X8 hisobot nusxalandi",Toast.LENGTH_SHORT).show()
                } catch (_: RuntimeException) {
                    Toast.makeText(this,"Hisobot nusxalanmadi",Toast.LENGTH_SHORT).show()
                }
            }
        }
        listOf(priceTv, tpSlTv, indTv, radarTv, msgTv, row, probeBtn, auditBtn, chartAuditBtn,reportBtn).forEach { body.addView(it) }
        rootView.addView(header); rootView.addView(body)
        wm.addView(rootView, params)
        rootView.post { updateBounds() }
    }

    private fun startLoop() {
        uiJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                pulseTick = !pulseTick
                val run = Mt5AccessibilityService.isTurboRunning
                val sig = Mt5AccessibilityService.latestSignal
                val ctx = Mt5AccessibilityService.screenContextLabel
                val insight = Mt5AccessibilityService.screenInsightLine
                val pnl = Mt5AccessibilityService.liveFloatingPnl
                val pVal = Mt5AccessibilityService.liveFloatingPnlValue
                val cnt = Mt5AccessibilityService.sessionOrders
                val positions = Mt5AccessibilityService.verifiedPositionCount
                val alive = System.currentTimeMillis() - Mt5AccessibilityService.lastScanAliveMs < 3_500L
                val dot = if (!alive) "◌" else if (pulseTick) "●" else "○"

                val borderColor = when {
                    !MarketIntelEngine.isNetworkOnline -> "#F59E0B"
                    run -> "#00E676"
                    else -> "#475569"
                }
                rootView.background = boxBg("#EE090D16", 24f, borderColor)
                titleTv.setTextColor(Color.parseColor(if (run) "#00E676" else "#94A3B8"))

                val isChartCtx = ctx.contains("[X3]") || ctx.startsWith("Grafik")
                if (sig != null && isChartCtx) {
                    val lotS = if (sig.detectedLot > 0.0) " | L:${sig.detectedLot}" else ""
                    val pnlS = if (pnl.isNotEmpty()) " | $pnl" else ""
                    priceTv.text = "${TurboEngine.formatPrice(sig.bid)} / ${TurboEngine.formatPrice(sig.ask)}$lotS$pnlS"
                    val tagS = if (sig.strategyTag.isNotEmpty()) " ${sig.strategyTag}" else ""
                    val adxS = if (sig.adx > 0.0) " | ADX:${sig.adx.toInt()}" else ""
                    indTv.text = String.format(Locale.US, "%s%s | Kuch:%d%%%s | RSI:%.0f", sig.regime.shortLabel, tagS, sig.confidence, adxS, sig.rsi)
                    titleTv.text = if (minimized) "$dot ${sig.symbol} $pnl" else if (run) "$dot $ctx" else "$dot $ctx [KUZATUV]"
                } else {
                    priceTv.text = if (pnl.isNotEmpty() && ctx == "TORGOVLYA") "Oyna: $ctx | $pnl" else "Oyna: $ctx"
                    indTv.text = if (insight.isNotEmpty()) insight else String.format(
                        Locale.US, "Yopilgan: %d TP / %d SL | Sof: %+.2f$",
                        Mt5AccessibilityService.tpClosedCount, Mt5AccessibilityService.slClosedCount, Mt5AccessibilityService.sessionNetPnlUsd
                    )
                    titleTv.text = if (run) "$dot $ctx" else "$dot $ctx [KUZATUV]"
                }

                priceTv.setTextColor(when {
                    pVal != null && pVal > 0.001 && (isChartCtx || ctx == "TORGOVLYA") -> Color.parseColor("#00E676")
                    pVal != null && pVal < -0.001 && (isChartCtx || ctx == "TORGOVLYA") -> Color.parseColor("#FF5252")
                    else -> Color.WHITE
                })

                tpSlTv.text = when {
                    !run -> "⏸ TO‘XTATILGAN [${cnt}×]"
                    Mt5AccessibilityService.autoCloseEnabled && positions != null ->
                        String.format(Locale.US, "%d pozitsiya | TP +$%.2f | SL −$%.2f", positions,
                            FusionCloseEvidence.profitTarget(positions), FusionCloseEvidence.lossTarget(positions))
                    Mt5AccessibilityService.autoCloseEnabled -> "TP/SL: MT5 Trade soni kutilmoqda"
                    else -> "🎯 TP / 🛡 SL: O‘chirilgan [${cnt}x]"
                }
                tpSlTv.setTextColor(Color.parseColor(if (run && Mt5AccessibilityService.autoCloseEnabled) "#4ADE80" else "#94A3B8"))

                radarTv.text = TurboEngine.getBestRecommendation()
                val drain = Mt5AccessibilityService.fusionDrainStatus
                msgTv.text = Mt5AccessibilityService.lastStatusMsg + "\n👁 " +
                    Mt5AccessibilityService.fusionUiStatus +
                    (if (drain.isNotEmpty()) "\n⚠ " + drain else "") +
                    (if (Mt5AccessibilityService.fusionProbeStatus.isNotEmpty())
                        "\n" + Mt5AccessibilityService.fusionProbeStatus else "") +
                    (if (Mt5AccessibilityService.fusionAuditStatus.isNotEmpty())
                        "\n" + Mt5AccessibilityService.fusionAuditStatus else "")

                val preflight = Mt5AccessibilityService.instance?.isStartPreflightRunning() == true
                val canStop = run || preflight
                startBtn.text = if (preflight) "■ OANDA STOP" else if (run) "■ STOP" else "▶ START"
                startBtn.setTextColor(if (canStop) Color.WHITE else Color.BLACK)
                startBtn.background = boxBg(if (canStop) "#FF1744" else "#00E676", 18f)

                modeBtn.text = when (TurboEngine.brainMode) {
                    BrainMode.AUTONOMOUS -> "QUANT"; BrainMode.TREND_HUNTER -> "TREND"
                    BrainMode.SNIPER_REVERSAL -> "SNIPER"; BrainMode.SIGNAL_ONLY -> "SIGNAL"
                }

                val tpOn = Mt5AccessibilityService.autoCloseEnabled
                tpBtn.text = if (tpOn) "TP/SL:ON" else "TP/SL:OFF"
                tpBtn.setTextColor(Color.parseColor(if (tpOn) "#00E676" else "#94A3B8"))
                tpBtn.background = boxBg(if (tpOn) "#0F291E" else "#1E293B", 18f)

                updateBounds()
                delay(400)
            }
        }
    }

    private fun updateBounds() {
        try {
            val loc = IntArray(2); rootView.getLocationOnScreen(loc)
            if (rootView.width > 0) overlayBounds = Rect(loc[0] - 8, loc[1] - 8, loc[0] + rootView.width + 8, loc[1] + rootView.height + 8)
        } catch (_: Exception) {}
    }

    private fun tv(t: String, s: Float, c: String, b: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = t; textSize = s; setTextColor(Color.parseColor(c))
        if (b) typeface = Typeface.DEFAULT_BOLD; if (mono) typeface = Typeface.MONOSPACE
    }

    private fun miniBtn(t: String, bg: String, fg: Int, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 11f; setTextColor(fg); typeface = Typeface.DEFAULT_BOLD
        minHeight = 0; minimumHeight = 0; setPadding(16, 9, 16, 9)
        background = boxBg(bg, 18f); setOnClickListener { onClick() }
    }

    private fun boxBg(fill: String, r: Float, stroke: String? = null) = GradientDrawable().apply {
        setColor(Color.parseColor(fill)); cornerRadius = r
        if (stroke != null) setStroke(3, Color.parseColor(stroke))
    }

    private fun space(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) {
            Mt5AccessibilityService.instance?.cancelStartPreflight()
            activeInstance = null
            overlayCommands.reset()
        }
        uiJob?.cancel()
        overlayBounds = Rect()
        try { wm.removeView(rootView) } catch (_: Exception) {}
    }
}
