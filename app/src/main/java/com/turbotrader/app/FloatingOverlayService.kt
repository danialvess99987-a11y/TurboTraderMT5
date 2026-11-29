package com.turbotrader.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.*
import java.util.Locale

class FloatingOverlayService : Service() {

    companion object {
        @Volatile var overlayBounds: Rect = Rect()
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: LinearLayout
    private lateinit var bodyLayout: LinearLayout
    private lateinit var dragTitle: TextView
    private lateinit var priceText: TextView
    private lateinit var indicatorsText: TextView
    private lateinit var thoughtText: TextView
    private lateinit var startStopBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var minBtn: TextView
    private var uiJob: Job? = null
    private var isMinimized = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        setupOverlay()
        startUiUpdater()
    }

    private fun startForegroundNotification() {
        try {
            val channelId = "turbo_apex_channel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    "Apex AI Scalper Overlay",
                    NotificationManager.IMPORTANCE_LOW
                )
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.createNotificationChannel(channel)
            }
            val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, channelId)
                    .setContentTitle("APEX AI MT5 v5.1")
                    .setContentText("Ongli skalping tizimi faol")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
                    .setContentTitle("APEX AI MT5 v5.1")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .build()
            }
            startForeground(101, notification)
        } catch (_: Exception) {
        }
    }

    private fun setupOverlay() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 25
            y = 340
        }

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 14, 22, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#ED090D16"))
                cornerRadius = 26f
                setStroke(3, Color.parseColor("#00E676"))
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        dragTitle = TextView(this).apply {
            text = "⠿ APEX AI"
            textSize = 11f
            setTextColor(Color.parseColor("#00E676"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 18, 0)
        }

        minBtn = TextView(this).apply {
            text = "  —  "
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                isMinimized = !isMinimized
                bodyLayout.visibility = if (isMinimized) View.GONE else View.VISIBLE
                text = if (isMinimized) "  +  " else "  —  "
                updateOverlayBounds()
            }
        }

        val closeBtn = TextView(this).apply {
            text = "  ✕ "
            textSize = 13f
            setTextColor(Color.parseColor("#FF5252"))
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                Mt5AccessibilityService.isTurboRunning = false
                overlayBounds = Rect()
                stopSelf()
            }
        }

        header.addView(dragTitle)
        header.addView(minBtn)
        header.addView(closeBtn)

        header.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(overlayView, params)
                        updateOverlayBounds()
                        return true
                    }
                }
                return false
            }
        })

        bodyLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        priceText = TextView(this).apply {
            text = "MT5 kutilmoqda..."
            textSize = 12f
            setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE
        }

        indicatorsText = TextView(this).apply {
            text = "Rejim: -- | Kuch: --% | RSI: --"
            textSize = 10.5f
            setTextColor(Color.parseColor("#38BDF8"))
            typeface = Typeface.MONOSPACE
            setPadding(0, 4, 0, 2)
        }

        thoughtText = TextView(this).apply {
            text = "MT5 grafik oynasida START bosing"
            textSize = 10.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, 2, 0, 10)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        startStopBtn = Button(this).apply {
            text = "▶ START"
            textSize = 12f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = 0
            minimumHeight = 0
            setPadding(24, 10, 24, 10)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 18f
            }
            setOnClickListener {
                val newState = !Mt5AccessibilityService.isTurboRunning
                Mt5AccessibilityService.isTurboRunning = newState
                if (newState) TurboEngine.reset()
                updateButtonsVisual(newState)
            }
        }

        modeBtn = Button(this).apply {
            text = "AI AVTO"
            textSize = 11f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = 0
            minimumHeight = 0
            setPadding(18, 10, 18, 10)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = 18f
            }
            setOnClickListener {
                val modes = BrainMode.values()
                val nextIdx = (TurboEngine.brainMode.ordinal + 1) % modes.size
                TurboEngine.brainMode = modes[nextIdx]
                updateButtonsVisual(Mt5AccessibilityService.isTurboRunning)
            }
        }

        val gap = View(this).apply { layoutParams = LinearLayout.LayoutParams(12, 1) }

        btnRow.addView(startStopBtn)
        btnRow.addView(gap)
        btnRow.addView(modeBtn)

        bodyLayout.addView(priceText)
        bodyLayout.addView(indicatorsText)
        bodyLayout.addView(thoughtText)
        bodyLayout.addView(btnRow)

        overlayView.addView(header)
        overlayView.addView(bodyLayout)

        windowManager.addView(overlayView, params)
        overlayView.post { updateOverlayBounds() }
    }

    private fun updateOverlayBounds() {
        try {
            val loc = IntArray(2)
            overlayView.getLocationOnScreen(loc)
            if (overlayView.width > 0 && overlayView.height > 0) {
                overlayBounds = Rect(
                    loc[0] - 10,
                    loc[1] - 10,
                    loc[0] + overlayView.width + 10,
                    loc[1] + overlayView.height + 10
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun updateButtonsVisual(running: Boolean) {
        if (running) {
            startStopBtn.text = "■ STOP"
            startStopBtn.setTextColor(Color.WHITE)
            startStopBtn.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1744"))
                cornerRadius = 18f
            }
        } else {
            startStopBtn.text = "▶ START"
            startStopBtn.setTextColor(Color.BLACK)
            startStopBtn.background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 18f
            }
        }

        modeBtn.text = when (TurboEngine.brainMode) {
            BrainMode.AUTONOMOUS -> "AI AVTO"
            BrainMode.TREND_HUNTER -> "TREND"
            BrainMode.SNIPER_REVERSAL -> "SNIPER"
            BrainMode.SIGNAL_ONLY -> "SIGNAL"
        }
    }

    private fun startUiUpdater() {
        uiJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                updateOverlayBounds()
                val sig = Mt5AccessibilityService.latestSignal
                val ctx = Mt5AccessibilityService.screenContextLabel

                if (sig != null) {
                    val bidStr = TurboEngine.formatPrice(sig.bid)
                    val askStr = TurboEngine.formatPrice(sig.ask)
                    val lotStr = if (sig.detectedLot > 0.0) " | Lot:${sig.detectedLot}" else ""
                    priceText.text = "$bidStr / $askStr$lotStr"

                    indicatorsText.text = String.format(
                        Locale.US,
                        "%s | Kuch:%d%% | RSI:%.0f | ST:%.0f",
                        sig.regime.shortLabel, sig.confidence, sig.rsi, sig.stochK
                    )

                    if (isMinimized) {
                        dragTitle.text = "⠿ ${sig.symbol} | ${sig.confidence}%"
                    } else {
                        dragTitle.text = "⠿ $ctx"
                    }
                } else {
                    priceText.text = "Oyna: $ctx"
                    indicatorsText.text = "Rejim: -- | Kuch: --% | RSI: --"
                    dragTitle.text = "⠿ APEX AI"
                }

                thoughtText.text = Mt5AccessibilityService.lastStatusMsg
                updateButtonsVisual(Mt5AccessibilityService.isTurboRunning)
                delay(250)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiJob?.cancel()
        overlayBounds = Rect()
        try {
            windowManager.removeView(overlayView)
        } catch (_: Exception) {
        }
    }
}
