package com.turbotrader.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private var turboJob: Job? = null
    private var isRunning = false
    private lateinit var statusText: TextView
    private lateinit var metricsText: TextView
    private lateinit var logText: TextView
    private lateinit var turboButton: Button
    private lateinit var symbolSpinner: Spinner

    private val symbols = arrayOf("PAXGUSDT", "BTCUSDT", "EURUSDT", "SOLUSDT")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F19"))
            setPadding(40, 60, 40, 40)
        }

        val title = TextView(this).apply {
            text = "TURBO TRADER MT5"
            textSize = 24f
            setTextColor(Color.parseColor("#00E676"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        statusText = TextView(this).apply {
            text = "HOLAT: KUTISH REJIMI"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 30)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(35, 35, 35, 35)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161E2E"))
                cornerRadius = 28f
            }
        }

        symbolSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                symbols
            )
            setBackgroundColor(Color.parseColor("#1E293B"))
        }

        metricsText = TextView(this).apply {
            text = "Narx: ---\nEMA 9 / 21: --- / ---\nRSI (14): ---"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, 28, 0, 28)
            typeface = Typeface.MONOSPACE
        }

        turboButton = Button(this).apply {
            text = "TURBO REJIMNI YOQISH"
            textSize = 16f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 22f
            }
            setOnClickListener { toggleTurbo() }
        }

        val permButton = Button(this).apply {
            text = "1. MT5 AVTO-RUXSATNI YOQISH"
            textSize = 14f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = 22f
            }
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val openMt5Button = Button(this).apply {
            text = "2. MT5 ILOVASINI OCHISH"
            textSize = 14f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#334155"))
                cornerRadius = 22f
            }
            setOnClickListener {
                val intent = packageManager.getLaunchIntentForPackage("net.metaquotes.metatrader5")
                if (intent != null) startActivity(intent)
                else Toast.makeText(this@MainActivity, "MT5 topilmadi!", Toast.LENGTH_SHORT).show()
            }
        }

        val spacer = { View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 22) } }

        card.addView(symbolSpinner)
        card.addView(metricsText)
        card.addView(turboButton)
        card.addView(spacer())
        card.addView(permButton)
        card.addView(spacer())
        card.addView(openMt5Button)

        logText = TextView(this).apply {
            text = "Tizim tayyor. Avval MT5 ruxsatini yoqing.\n"
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            typeface = Typeface.MONOSPACE
            setPadding(10, 30, 10, 10)
        }

        val scrollView = ScrollView(this).apply { addView(logText) }

        root.addView(title)
        root.addView(statusText)
        root.addView(card)
        root.addView(scrollView)
        setContentView(root)
    }

    private fun toggleTurbo() {
        if (isRunning) {
            isRunning = false
            turboJob?.cancel()
            turboButton.text = "TURBO REJIMNI YOQISH"
            turboButton.background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 22f
            }
            statusText.text = "HOLAT: TO‘XTATILDI"
            appendLog("Turbo rejim to‘xtatildi.")
        } else {
            isRunning = true
            turboButton.text = "TURBO REJIMNI TO‘XTATISH"
            turboButton.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1744"))
                cornerRadius = 22f
            }
            statusText.text = "HOLAT: TURBO FAOL (M1 SKALPING)"
            startTurboLoop()
        }
    }

    private fun startTurboLoop() {
        val selectedSymbol = symbolSpinner.selectedItem.toString()
        appendLog("Turbo boshlandi: $selectedSymbol (M1)")

        turboJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive && isRunning) {
                try {
                    val signal = TurboEngine.analyze(selectedSymbol, "1m")
                    withContext(Dispatchers.Main) {
                        metricsText.text = String.format(
                            "Juftlik: %s\nNarx: %.4f\nEMA 9 / 21: %.4f / %.4f\nRSI (14): %.1f | Signal: %s",
                            signal.symbol, signal.price, signal.emaFast, signal.emaSlow, signal.rsi, signal.action
                        )
                        if (signal.action == "BUY" || signal.action == "SELL") {
                            val executed = Mt5AccessibilityService.instance?.executeMt5Order(signal.action) ?: false
                            if (executed) {
                                appendLog("BAJARILDI -> MT5 da ${signal.action} bosildi!")
                            } else {
                                appendLog("SIGNAL: ${signal.action} (MT5 oynasi ochiq emas yoki Cooldown)")
                            }
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        appendLog("Xatolik: ${e.message}")
                    }
                }
                delay(3000)
            }
        }
    }

    private fun appendLog(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logText.text = "[$time] $msg\n" + logText.text
    }
}
