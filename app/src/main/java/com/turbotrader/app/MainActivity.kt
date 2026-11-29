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

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var metricsText: TextView
    private lateinit var cooldownSpinner: Spinner
    private var monitorJob: Job? = null

    private val cooldownOptions = arrayOf("15 soniya (Ultra Turbo)", "30 soniya (O‘rtacha)", "60 soniya (Xavfsiz)")
    private val cooldownValues = longArrayOf(15_000L, 30_000L, 60_000L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F19"))
            setPadding(40, 60, 40, 40)
        }

        val title = TextView(this).apply {
            text = "TURBO TRADER v2.0"
            textSize = 24f
            setTextColor(Color.parseColor("#00E676"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        statusText = TextView(this).apply {
            text = "EXNESS MT5 TO‘G‘RIDAN-TO‘G‘RI TIZIMI"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 28)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(35, 35, 35, 35)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161E2E"))
                cornerRadius = 28f
            }
        }

        val cdLabel = TextView(this).apply {
            text = "Bitimlar orasidagi kutish vaqti (Cooldown):"
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, 0, 10)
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
            text = "Manba: Exness MT5 (Jonli ekran)\nStrategiya: EMA 9/21 + RSI 14\nHolat: Tayyor"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, 24, 0, 24)
            typeface = Typeface.MONOSPACE
        }

        val overlayPermBtn = Button(this).apply {
            text = "1. EKRAN USTIDA TUGMA RUXSATI"
            textSize = 14f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = 22f
            }
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                } else {
                    Toast.makeText(this@MainActivity, "Ekran ustida tugma ruxsati yoqilgan!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val accPermBtn = Button(this).apply {
            text = "2. MT5 AVTO-SAVDO RUXSATI"
            textSize = 14f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#334155"))
                cornerRadius = 22f
            }
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val launchBtn = Button(this).apply {
            text = "3. SUZUVCHI TUGMANI YOQISH VA MT5 OCHISH"
            textSize = 14f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E676"))
                cornerRadius = 22f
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
                    Toast.makeText(this@MainActivity, "Suzuvchi tugma yoqildi! Endi MT5 ni oching.", Toast.LENGTH_LONG).show()
                }
            }
        }

        val spacer = { View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 20) } }

        card.addView(cdLabel)
        card.addView(cooldownSpinner)
        card.addView(metricsText)
        card.addView(overlayPermBtn)
        card.addView(spacer())
        card.addView(accPermBtn)
        card.addView(spacer())
        card.addView(launchBtn)

        val guideText = TextView(this).apply {
            text = "QO‘LLANMA:\n" +
                   "1. 1-tugmani bosib 'Boshqa ilovalar ustidan ko‘rsatish' ruxsatini yoqing.\n" +
                   "2. 2-tugmani bosib 'Maxsus imkoniyatlar' dan TurboTrader MT5 ni yoqing.\n" +
                   "3. 3-tugmani bosing — ekranda kichik boshqaruv paneli chiqadi va MT5 ochiladi.\n" +
                   "4. Exness MT5 da kerakli juftlikni ochib, suzuvchi paneldagi START tugmasini bosing."
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(10, 28, 10, 10)
        }

        root.addView(title)
        root.addView(statusText)
        root.addView(card)
        root.addView(guideText)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        monitorJob?.cancel()
        monitorJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                val overlayOk = if (Settings.canDrawOverlays(this@MainActivity)) "YOQILGAN" else "YO‘Q"
                val accOk = if (Mt5AccessibilityService.instance != null) "YOQILGAN" else "YO‘Q"
                val sig = Mt5AccessibilityService.latestSignal
                val priceLine = if (sig != null) "${sig.symbol}: ${sig.bid} / ${sig.ask}" else "MT5 kutilmoqda"

                metricsText.text = "Ekran ustida ruxsat: $overlayOk\n" +
                                   "MT5 Avto-ruxsat: $accOk\n" +
                                   "Exness narx: $priceLine"
                delay(1000)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        monitorJob?.cancel()
    }
}
