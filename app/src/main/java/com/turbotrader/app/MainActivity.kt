package com.turbotrader.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var metricsText: TextView
    private lateinit var indicatorBoard: TextView
    private lateinit var modeSpinner: Spinner
    private lateinit var lotLimitSpinner: Spinner
    private lateinit var cooldownSpinner: Spinner
    private var monitorJob: Job? = null

    private val modes = BrainMode.values()
    private val lotOptions = arrayOf("Maksimal Lot: 0.01", "Maksimal Lot: 0.05", "Maksimal Lot: 0.10", "Maksimal Lot: 0.50")
    private val lotValues = doubleArrayOf(0.01, 0.05, 0.10, 0.50)

    private val cooldownOptions = arrayOf(
        "Tanaffus: 5 soniya (Ultra)",
        "Tanaffus: 15 soniya (Skalping)",
        "Tanaffus: 30 soniya (O‘rtacha)",
        "Tanaffus: 60 soniya (Xavfsiz)"
    )
    private val cooldownValues = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090D16"))
            setPadding(34, 46, 34, 34)
        }

        val title = TextView(this).apply {
            text = "APEX AI TRADER v5.0"
            textSize = 23f
            setTextColor(Color.parseColor("#00E676"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "ONGLI EKRAN KO‘RISH VA AVTO-SKALPING TIZIMI"
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 20)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#131B2E"))
                cornerRadius = 26f
            }
        }

        modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                modes.map { it.title }
            )
            setSelection(0)
            setBackgroundColor(Color.parseColor("#1E293B"))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    TurboEngine.brainMode = modes[pos]
                    TurboEngine.reset()
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        lotLimitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                lotOptions
            )
            setSelection(1)
            setBackgroundColor(Color.parseColor("#1E293B"))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    TurboEngine.maxAllowedLot = lotValues[pos]
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        cooldownSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                cooldownOptions
            )
            setSelection(1)
            setBackgroundColor(Color.parseColor("#1E293B"))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    Mt5AccessibilityService.cooldownMs = cooldownValues[pos]
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        metricsText = TextView(this).apply {
            text = "Holat tekshirilmoqda..."
            textSize = 12.5f
            setTextColor(Color.WHITE)
            setPadding(0, 16, 0, 10)
            typeface = Typeface.MONOSPACE
        }

        indicatorBoard = TextView(this).apply {
            text = "Rejim: --- | Ishonch: ---\nEMA 9/21/50: ---\nRSI: --- | Stoch: --- | BB: ---"
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(18, 14, 18, 14)
            typeface = Typeface.MONOSPACE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B1120"))
                cornerRadius = 18f
            }
        }

        val overlayPermBtn = Button(this).apply {
            text = "1. EKRAN USTIDA PANEL RUXSATI"
            textSize = 13f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = 20f
            }
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                } else {
                    Toast.makeText(this@MainActivity, "Ruxsat yoqilgan!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val accPermBtn = Button(this).apply {
            text = "2. MT5 KO‘RISH VA BOSHQARISH RUXSATI"
            textSize = 13f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#334155"))
                cornerRadius = 20f
            }
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val launchBtn = Button(this).apply {
            text = "3. APEX AI PANELNI YOQISH VA MT5 OCHISH"
            textSize = 13.5f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 20f
            }
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Avval 1-tugma orqali ruxsat bering!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (Mt5AccessibilityService.instance == null) {
                    Toast.makeText(this@MainActivity, "Avval 2-tugma orqali MT5 ruxsatini yoqing!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                val serviceIntent = Intent(this@MainActivity, FloatingOverlayService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }

                val mt5Intent = packageManager.getLaunchIntentForPackage("net.metaquotes.metatrader5")
                if (mt5Intent != null) {
                    startActivity(mt5Intent)
                } else {
                    Toast.makeText(this@MainActivity, "Panel yoqildi! Endi MetaTrader 5 ni oching.", Toast.LENGTH_LONG).show()
                }
            }
        }

        val spacer = { View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 14) } }

        card.addView(modeSpinner)
        card.addView(spacer())
        card.addView(lotLimitSpinner)
        card.addView(spacer())
        card.addView(cooldownSpinner)
        card.addView(metricsText)
        card.addView(indicatorBoard)
        card.addView(spacer())
        card.addView(overlayPermBtn)
        card.addView(spacer())
        card.addView(accPermBtn)
        card.addView(spacer())
        card.addView(launchBtn)

        val scroll = ScrollView(this).apply { addView(card) }

        root.addView(title)
        root.addView(subtitle)
        root.addView(scroll)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        monitorJob?.cancel()
        monitorJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                val overlayOk = if (Settings.canDrawOverlays(this@MainActivity)) "✓ YOQILGAN" else "✕ YO‘Q"
                val accOk = if (Mt5AccessibilityService.instance != null) "✓ YOQILGAN" else "✕ YO‘Q"
                val sig = Mt5AccessibilityService.latestSignal
                val priceLine = if (sig != null) {
                    "${sig.symbol} (${sig.timeframe}): ${TurboEngine.formatPrice(sig.bid)} / ${TurboEngine.formatPrice(sig.ask)}"
                } else {
                    Mt5AccessibilityService.screenContextLabel
                }

                metricsText.text = "Ekran ustida panel: $overlayOk\n" +
                                   "MT5 Ko‘rish ruxsati: $accOk\n" +
                                   "Ochilgan bitimlar:  ${Mt5AccessibilityService.tradesExecutedCount} ta\n" +
                                   "Aniqlangan oyna:    $priceLine"

                if (sig != null) {
                    indicatorBoard.text = String.format(
                        Locale.US,
                        "Rejim: %s | Ishonch: %d%%\nEMA 9/21/50: %s / %s / %s\nRSI: %.1f | Stoch: %.0f/%.0f | BB: %.0f%%\nIzoh: %s",
                        sig.regime.shortLabel,
                        sig.confidence,
                        TurboEngine.formatPrice(sig.ema9),
                        TurboEngine.formatPrice(sig.ema21),
                        TurboEngine.formatPrice(sig.ema50),
                        sig.rsi,
                        sig.stochK,
                        sig.stochD,
                        sig.bbPercent * 100.0,
                        sig.reasoning
                    )
                }
                delay(500)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        monitorJob?.cancel()
    }
}
