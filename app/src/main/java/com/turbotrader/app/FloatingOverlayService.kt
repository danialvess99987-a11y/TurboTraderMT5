package com.turbotrader.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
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

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: LinearLayout
    private lateinit var bodyLayout: LinearLayout
    private lateinit var dragTitle: TextView
    private lateinit var priceText: TextView
    private lateinit var indicatorsText: TextView
    private lateinit var infoText: TextView
    private lateinit var startStopBtn: Button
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
            val channelId = "turbo_overlay_channel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    "TurboTrader Pro Overlay",
                    NotificationManager.IMPORTANCE_LOW
                )
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.createNotificationChannel(channel)
            }
            val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, channelId)
                    .setContentTitle("TurboTrader v3.0 PRO")
                    .setContentText("Exness skalping paneli faol")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
                    .setContentTitle("TurboTrader v3.0 PRO")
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
            x = 30
            y = 260
        }

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 16, 22, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB0B0F19"))
                cornerRadius = 26f
                setStroke(3, Color.parseColor("#00E676"))
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        dragTitle = TextView(this).apply {
            text = "⠿ TURBO PRO"
            textSize = 11f
            setTextColor(Color.parseColor("#00E676"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 20, 0)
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
            }
        }

        val closeBtn = TextView(this).apply {
            text = "  ✕ "
            textSize = 13f
            setTextColor(Color.parseColor("#FF5252"))
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                Mt5AccessibilityService.isTurboRunning = false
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
            text = "Exness: MT5 kutilmoqda"
            textSize = 12f
            setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE
        }

        indicatorsText = TextView(this).apply {
            text = "EMA: -- | RSI: -- | STOCH: -- | MACD: --"
            textSize = 10.5f
            setTextColor(Color.parseColor("#38BDF8"))
            typeface = Typeface.MONOSPACE
            setPadding(0, 4, 0, 2)
        }

        infoText = TextView(this).apply {
            text = "MT5 grafik oynasida START bosing"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 2, 0, 10)
        }

        startStopBtn = Button(this).apply {
            text = "▶ START"
            textSize = 13f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = 0
            minimumHeight = 0
            setPadding(24, 12, 24, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 18f
            }
            setOnClickListener {
                val newState = !Mt5AccessibilityService.isTurboRunning
                Mt5AccessibilityService.isTurboRunning = newState
                if (newState) {
                    TurboEngine.reset()
                }
                updateButtonVisual(newState)
            }
        }

        bodyLayout.addView(priceText)
        bodyLayout.addView(indicatorsText)
        bodyLayout.addView(infoText)
        bodyLayout.addView(startStopBtn)

        overlayView.addView(header)
        overlayView.addView(bodyLayout)

        windowManager.addView(overlayView, params)
    }

    private fun updateButtonVisual(running: Boolean) {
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
    }

    private fun startUiUpdater() {
        uiJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                val sig = Mt5AccessibilityService.latestSignal
                if (sig != null) {
                    val bidStr = TurboEngine.formatPrice(sig.bid)
                    val askStr = TurboEngine.formatPrice(sig.ask)
                    priceText.text = "${sig.symbol}: $bidStr / $askStr"

                    val emaArrow = if (sig.ema9 > sig.ema21) "▲" else if (sig.ema9 < sig.ema21) "▼" else "="
                    val macdSign = if (sig.macdHist > 0) "+" else "-"
                    indicatorsText.text = String.format(
                        Locale.US,
                        "EMA:%s | RSI:%.0f | ST:%.0f | MACD:%s | %d%%",
                        emaArrow, sig.rsi, sig.stochK, macdSign, sig.confluenceScore
                    )

                    if (isMinimized) {
                        dragTitle.text = "⠿ ${sig.symbol} | $bidStr"
                    } else {
                        dragTitle.text = "⠿ TURBO PRO [${sig.strategyName}]"
                    }
                } else {
                    priceText.text = "Exness: MT5 kutilmoqda"
                    indicatorsText.text = "EMA: -- | RSI: -- | ST: -- | MACD: --"
                    dragTitle.text = "⠿ TURBO PRO"
                }

                infoText.text = Mt5AccessibilityService.lastStatusMsg
                updateButtonVisual(Mt5AccessibilityService.isTurboRunning)
                delay(250)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiJob?.cancel()
        try {
            windowManager.removeView(overlayView)
        } catch (_: Exception) {
        }
    }
}
