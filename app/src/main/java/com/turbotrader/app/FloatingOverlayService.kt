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
        @Volatile var isXRayHidden = false
        @Volatile private var activeInstance: FloatingOverlayService? = null
        private val mainHandler = Handler(Looper.getMainLooper())
        private var cleanCaptureToken: Long? = null

        fun setXRayMode(hidden: Boolean) {
            if (isXRayHidden == hidden) return
            isXRayHidden = hidden
            mainHandler.post { activeInstance?.applyXRay(isXRayHidden || cleanCaptureToken != null) }
        }
        // Legacy / separate dialog fallback only. A lease keeps capture hiding independent
        // of gesture pass-through, and waits for the compositor before taking the screenshot.
        fun withCleanCapture(token:Long, ready:((()->Unit)->Unit)) {
            mainHandler.post {
                val overlay=activeInstance
                if(overlay==null) { ready({}); return@post }
                cleanCaptureToken=token
                if(!overlay.applyXRay(true)) {
                    cleanCaptureToken=null
                    overlay.applyXRay(isXRayHidden)
                    return@post
                }
                android.view.Choreographer.getInstance().postFrameCallback {
                    android.view.Choreographer.getInstance().postFrameCallback {
                        if(cleanCaptureToken==token) ready { cancelCleanCapture(token) }
                    }
                }
                mainHandler.postDelayed({ cancelCleanCapture(token) }, 1800L)
            }
        }

        fun cancelCleanCapture(token:Long) {
            mainHandler.post {
                if(cleanCaptureToken==token) {
                    cleanCaptureToken=null
                    activeInstance?.applyXRay(isXRayHidden)
                }
            }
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
    private lateinit var screenTv: TextView
    private lateinit var screenReasonTv: TextView
    private lateinit var startBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var tpBtn: Button
    private var layoutParams: WindowManager.LayoutParams? = null
    private var uiJob: Job? = null
    private var minimized = false
    private var pulseTick = false
    private var lastBorderColor = ""
    private var lastStartAppearance: Boolean? = null
    private var lastTpAppearance: Boolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        MarketIntelEngine.bindNetworkMonitor(applicationContext)
        MarketIntelEngine.start()
        LegacyCredentialCleanup.run(applicationContext)
        startNotif()
        buildUi()
        startLoop()
    }

    private fun applyXRay(hidden: Boolean): Boolean {
        val p = layoutParams ?: return false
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
            return true
        } catch (_: Exception) { return false }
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
            setOnClickListener { Mt5AccessibilityService.isTurboRunning = false; overlayBounds = Rect(); stopSelf() }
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

        screenTv = tv("SCREEN QUANT: KUTILMOQDA", 10f, "#94A3B8", true).apply {
            maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
            maxWidth=(resources.displayMetrics.widthPixels-100).coerceAtLeast(120)
        }
        screenReasonTv = tv("Ekran tahlili hali yo‘q", 9.5f, "#CBD5E1").apply {
            maxLines=2; ellipsize=android.text.TextUtils.TruncateAt.END
            maxWidth=(resources.displayMetrics.widthPixels-100).coerceAtLeast(120)
        }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = miniBtn("▶ START", "#00E676", Color.BLACK) {
            val next = !Mt5AccessibilityService.isTurboRunning
            Mt5AccessibilityService.isTurboRunning = next
            if (next) {
                BrokerHistoryStore.setCollecting(false)
                TurboEngine.reset()
                MarketIntelEngine.forceRefreshNow()
            }
        }
        modeBtn = miniBtn("QUANT", "#1E293B", Color.WHITE) {
            val all = BrainMode.values()
            TurboEngine.brainMode = all[(TurboEngine.brainMode.ordinal + 1) % all.size]
            TurboEngine.reset()
        }
        tpBtn = miniBtn("TP:ON", "#0F291E", Color.parseColor("#00E676")) {
            Mt5AccessibilityService.autoCloseEnabled = !Mt5AccessibilityService.autoCloseEnabled
        }

        row.addView(startBtn); row.addView(space(8)); row.addView(modeBtn); row.addView(space(8)); row.addView(tpBtn)
        listOf(priceTv, tpSlTv, indTv, radarTv, screenTv, screenReasonTv, msgTv, row).forEach { body.addView(it) }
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
                val cnt = Mt5AccessibilityService.activeOrderCount.coerceAtLeast(1)
                val totTp = Mt5AccessibilityService.totalTargetTp(cnt)
                val totSl = Mt5AccessibilityService.totalTargetSl(cnt)
                val alive = System.currentTimeMillis() - Mt5AccessibilityService.lastScanAliveMs < 3_500L
                val dot = if (!alive) "◌" else "●"

                val borderColor = when {
                    TurboEngine.brainMode!=BrainMode.SCREEN_QUANT && !MarketIntelEngine.isNetworkOnline -> "#F59E0B"
                    run -> "#00E676"
                    else -> "#475569"
                }
                if (lastBorderColor != borderColor) {
                    rootView.background = boxBg("#EE090D16", 24f, borderColor)
                    lastBorderColor = borderColor
                }
                titleTv.setTextColor(Color.parseColor(if (run) "#00E676" else "#94A3B8"))

                val isChartCtx = ctx.contains("[X") || ctx.startsWith("Grafik")
                if (sig != null && isChartCtx && alive) {
                    val lotS = if (sig.detectedLot > 0.0) " | L:${sig.detectedLot}" else ""
                    val pnlS = if (pnl.isNotEmpty()) " | $pnl" else ""
                    priceTv.text = "${sig.bid} / ${sig.ask}$lotS$pnlS"
                    val tagS = if (sig.strategyTag.isNotEmpty()) " ${sig.strategyTag}" else ""
                    val adxS = if (sig.adx > 0.0) " | ADX:${sig.adx.toInt()}" else ""
                    indTv.text = String.format(Locale.US, "%s%s | Ball:%d/100%s | RSI:%.0f", sig.regime.shortLabel, tagS, sig.confidence, adxS, sig.rsi)
                    titleTv.text = if (minimized) "$dot ${sig.symbol} $pnl" else if (run) "$dot $ctx" else "$dot $ctx [KUZATUV]"
                } else {
                    priceTv.text = if (pnl.isNotEmpty() && ctx == "TORGOVLYA") "Oyna: $ctx | $pnl" else "Oyna: $ctx"
                    indTv.text = if (insight.isNotEmpty()) insight else String.format(
                        Locale.US, "Yopish sababi: %d TP / %d SL | Sof: tasdiqlanmagan",
                        Mt5AccessibilityService.tpClosedCount, Mt5AccessibilityService.slClosedCount
                    )
                    titleTv.text = if (run) "$dot $ctx" else "$dot $ctx [KUZATUV]"
                }

                priceTv.setTextColor(when {
                    pVal != null && pVal > 0.001 && (isChartCtx || ctx == "TORGOVLYA") -> Color.parseColor("#00E676")
                    pVal != null && pVal < -0.001 && (isChartCtx || ctx == "TORGOVLYA") -> Color.parseColor("#FF5252")
                    else -> Color.WHITE
                })

                tpSlTv.text = when {
                    !run -> String.format(Locale.US, "⏸ TO‘XTATILGAN (TP:+$%.2f / SL:-$%.2f) [%dx]", totTp, totSl, cnt)
                    Mt5AccessibilityService.autoCloseEnabled -> String.format(Locale.US, "🎯 TP: +$%.2f (%dx%.2f) | 🛡 SL: -$%.2f", totTp, cnt, Mt5AccessibilityService.takeProfitUsd, totSl)
                    else -> "🎯 TP / 🛡 SL: O‘chirilgan [X${Mt5AccessibilityService.ordersPerSignal}]"
                }
                tpSlTv.setTextColor(Color.parseColor(if (run && Mt5AccessibilityService.autoCloseEnabled) "#4ADE80" else "#94A3B8"))

                val radar=TurboEngine.getBestRecommendation()
                if(radarTv.text.toString()!=radar)radarTv.text=radar
                val message=Mt5AccessibilityService.lastStatusMsg
                if(msgTv.text.toString()!=message)msgTv.text=message
                val local=TurboEngine.brainMode==BrainMode.SCREEN_QUANT
                screenTv.visibility=if(local) android.view.View.VISIBLE else android.view.View.GONE
                screenReasonTv.visibility=if(local) android.view.View.VISIBLE else android.view.View.GONE
                screenTv.text=if(local) "SCREEN QUANT | LOKAL | ${sig?.action ?: "WAIT"}" else ""
                screenReasonTv.text=if(local && sig!=null) String.format(Locale.US,"ATR %.5f | ADX %.1f | EMA9 %.5f | EMA21 %.5f",sig.atr,sig.adx,sig.ema9,sig.ema21) else ""

                if (lastStartAppearance != run) {
                    startBtn.text = if (run) "■ STOP" else "▶ START"
                    startBtn.setTextColor(if (run) Color.WHITE else Color.BLACK)
                    startBtn.background = boxBg(if (run) "#FF1744" else "#00E676", 18f)
                    lastStartAppearance = run
                }

                modeBtn.text = when (TurboEngine.brainMode) {
                    BrainMode.AUTONOMOUS -> "QUANT"; BrainMode.TREND_HUNTER -> "TREND"
                    BrainMode.SNIPER_REVERSAL -> "SNIPER"; BrainMode.SIGNAL_ONLY -> "SIGNAL"
                    BrainMode.PROFIT_VALIDATED -> "PROFIT"
                    BrainMode.SCALP_RESEARCH -> "SCALP X"
                    BrainMode.SCREEN_QUANT -> "SCREEN QUANT"
                }

                val tpOn = Mt5AccessibilityService.autoCloseEnabled
                if (lastTpAppearance != tpOn) {
                    tpBtn.text = if (tpOn) "TP:ON" else "TP:OFF"
                    tpBtn.setTextColor(Color.parseColor(if (tpOn) "#00E676" else "#94A3B8"))
                    tpBtn.background = boxBg(if (tpOn) "#0F291E" else "#1E293B", 18f)
                    lastTpAppearance = tpOn
                }

                if (!isXRayHidden) updateBounds()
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
        if (activeInstance === this) { activeInstance = null; cleanCaptureToken = null }
        isXRayHidden = false
        uiJob?.cancel()
        overlayBounds = Rect()
        try { wm.removeView(rootView) } catch (_: Exception) {}
    }
}
