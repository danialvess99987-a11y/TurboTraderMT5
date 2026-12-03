package com.turbotrader.app

import android.app.AlertDialog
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

    private lateinit var metricsTv: TextView
    private lateinit var indTv: TextView
    private var monitorJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MarketIntelEngine.bindNetworkMonitor(applicationContext)
        MarketIntelEngine.start()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090D16"))
            setPadding(30, 36, 30, 30)
        }

        root.addView(label("APEX QUANT v18.0 PRO", 22f, "#00E676", true, Gravity.CENTER))
        root.addView(label("VWAP + SUPERTREND + ADX + ANTI-FREEZE", 11f, "#94A3B8", false, Gravity.CENTER).apply { setPadding(0, 6, 0, 14) })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            background = bg("#131B2E", 24f)
        }

        card.addView(label("💰 AVTO-YOPISH VA AVTO-ALMASHUV", 11.5f, "#00E676", true).apply { setPadding(0, 0, 0, 8) })

        card.addView(Switch(this).apply {
            text = "Avto-Yopish (TP / SL) rejimi"; textSize = 13.5f; setTextColor(Color.WHITE)
            isChecked = Mt5AccessibilityService.autoCloseEnabled
            setOnCheckedChangeListener { _, c -> Mt5AccessibilityService.autoCloseEnabled = c }
        })
        card.addView(Switch(this).apply {
            text = "Internet signalida 8 aktivga avto-o‘tish"; textSize = 13.5f; setTextColor(Color.parseColor("#FACC15"))
            isChecked = Mt5AccessibilityService.autoSwitchAssetEnabled
            setOnCheckedChangeListener { _, c -> Mt5AccessibilityService.autoSwitchAssetEnabled = c }
        })
        card.addView(Switch(this).apply {
            text = "Ochiq bitim yopilishini kutish (Ustma-ust ochmaslik)"; textSize = 13f; setTextColor(Color.parseColor("#CBD5E1"))
            isChecked = Mt5AccessibilityService.waitUntilPositionsClosed
            setOnCheckedChangeListener { _, c -> Mt5AccessibilityService.waitUntilPositionsClosed = c }
        })
        card.addView(Switch(this).apply {
            text = "Yopilgandan so‘ng Grafikga qaytish"; textSize = 13f; setTextColor(Color.parseColor("#CBD5E1"))
            isChecked = Mt5AccessibilityService.autoReturnToChart
            setOnCheckedChangeListener { _, c -> Mt5AccessibilityService.autoReturnToChart = c }
        })

        card.addView(label("Har bitim uchun TP +0.10 USD, SL −1.00 USD. Guruh chegarasi MT5’da aniqlangan ochiq pozitsiyalar soniga ko‘paytiriladi.", 11.5f, "#FFCA28", false))
        card.addView(ownerChoice(listOf("1× bitim", "3× bitim", "5× bitim"),
            listOf(1,3,5), { Mt5AccessibilityService.ordersPerSignal }) {
            Mt5AccessibilityService.ordersPerSignal = it
        })
        card.addView(actionBtn("MT5 broker tickerlari", "#1E293B", Color.WHITE) {
            showBrokerTickerSettings()
        })
        card.addView(label("🧠 QUANT STRATEGIYA VA LOT HIMOYASI (X3)", 11.5f, "#38BDF8", true).apply { setPadding(0, 14, 0, 8) })

        val modes = BrainMode.values()
        card.addView(ownerChoice(modes.map { it.title },modes.toList(),{ TurboEngine.brainMode }) {
            if (TurboEngine.brainMode != it) {
                TurboEngine.brainMode = it
                TurboEngine.reset()
            }
        })

        val confVals = intArrayOf(75, 80, 85)
        card.addView(gap())
        card.addView(ownerChoice(listOf("Aniqlik: 75% (Tezkor)", "Aniqlik: 80% (Yuqori FIK)", "Aniqlik: 85% (Sniper)"),
            confVals.toList(), { TurboEngine.minConfidenceThreshold }) {
            TurboEngine.minConfidenceThreshold = it
        })

        val lotVals = doubleArrayOf(0.03, 0.05, 0.30, 1.50)
        card.addView(gap())
        card.addView(ownerChoice(listOf("Maksimal Jami Lot: 0.03 (3 x 0.01)", "Maksimal Jami Lot: 0.05", "Maksimal Jami Lot: 0.30 (3 x 0.10)", "Maksimal Jami Lot: 1.50 (3 x 0.50)"),
            lotVals.toList(), { TurboEngine.maxAllowedLot }) {
            TurboEngine.maxAllowedLot = it
        })

        val cdVals = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)
        card.addView(gap())
        card.addView(ownerChoice(listOf("Tanaffus: 5 soniya", "Tanaffus: 15 soniya", "Tanaffus: 30 soniya", "Tanaffus: 60 soniya"),
            cdVals.toList(), { Mt5AccessibilityService.cooldownMs }) {
            Mt5AccessibilityService.cooldownMs = it
        })

        metricsTv = label("Holat tekshirilmoqda...", 12f, "#FFFFFF").apply { setPadding(0, 14, 0, 10); typeface = Typeface.MONOSPACE }
        indTv = label("8 aktiv: BTC, ETHBTC, XAU, USOIL, XAG, EUR, JPY, GBP", 11f, "#38BDF8").apply { setPadding(16, 14, 16, 14); typeface = Typeface.MONOSPACE; background = bg("#0B1120", 18f) }
        card.addView(metricsTv); card.addView(indTv); card.addView(gap())

        card.addView(actionBtn("1. EKRAN USTIDA PANEL RUXSATI", "#2563EB", Color.WHITE) {
            if (!Settings.canDrawOverlays(this)) startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            else Toast.makeText(this, "Ruxsat yoqilgan!", Toast.LENGTH_SHORT).show()
        })
        card.addView(gap())
        card.addView(actionBtn("2. MT5 KO‘RISH VA BOSHQARISH RUXSATI", "#334155", Color.WHITE) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        card.addView(gap())
        card.addView(actionBtn("3. APEX v18.0 YOQISH VA MT5 OCHISH", "#00E676", Color.BLACK, true) {
            if (!Settings.canDrawOverlays(this)) { Toast.makeText(this, "Avval 1-tugma ruxsatini bering!", Toast.LENGTH_LONG).show(); return@actionBtn }
            if (Mt5AccessibilityService.instance == null) { Toast.makeText(this, "Avval 2-tugma ruxsatini yoqing!", Toast.LENGTH_LONG).show(); return@actionBtn }
            Mt5AccessibilityService.isTurboRunning = false
            MarketIntelEngine.forceRefreshNow()
            val si = Intent(this, FloatingOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(si) else startService(si)
            packageManager.getLaunchIntentForPackage("net.metaquotes.metatrader5")?.let { startActivity(it) }
                ?: Toast.makeText(this, "Panel yoqildi! Endi MT5 ni oching.", Toast.LENGTH_LONG).show()
        })

        root.addView(ScrollView(this).apply { addView(card) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        monitorJob?.cancel()
        monitorJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                val ov = if (Settings.canDrawOverlays(this@MainActivity)) "✓ YOQILGAN" else "✕ YO‘Q"
                val ac = if (Mt5AccessibilityService.instance != null) "✓ YOQILGAN" else "✕ YO‘Q"
                val net = if (MarketIntelEngine.isNetworkOnline) "✓ ONLAYN" else "⚠ UZILGAN"
                val sig = Mt5AccessibilityService.latestSignal
                val cur = if (sig != null) "${sig.symbol} (${sig.timeframe}): ${TurboEngine.formatPrice(sig.bid)} / ${TurboEngine.formatPrice(sig.ask)}" else Mt5AccessibilityService.screenContextLabel

                metricsTv.text = String.format(
                    Locale.US,
                    "Panel: %s | MT5: %s | Net: %s\nAndroid buyruqlari: %d yuborildi / %d bajarildi\nBroker ochilishi: tasdiqlanmagan\nYopilish hodisalari: %d TP / %d SL\n%s\nTavsiya: %s\nOyna: %s",
                    ov, ac, net, Mt5AccessibilityService.orderGestureSentCount, Mt5AccessibilityService.orderGestureCompletedCount,
                    Mt5AccessibilityService.tpClosedCount,Mt5AccessibilityService.slClosedCount,
                    Mt5AccessibilityService.orderGestureStatus,TurboEngine.getBestRecommendation(),cur
                )
                if (sig != null) {
                    indTv.text = String.format(
                        Locale.US,
                        "Rejim: %s %s | Kuch: %d%% | ADX: %.0f\nLot: %.2f | RSI: %.1f | ST: %.0f\nIzoh: %s",
                        sig.regime.shortLabel, sig.strategyTag, sig.confidence, sig.adx,
                        sig.detectedLot, sig.rsi, sig.stochK, sig.reasoning
                    )
                }
                delay(600)
            }
        }
    }

    override fun onPause() { super.onPause(); monitorJob?.cancel() }

    private fun showBrokerTickerSettings() {
        val stored = FusionBrokerAliasSettings.load(this)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, 0, inset, 0)
        }
        val editors = FusionScreenClassifier.DEFAULT_SYMBOLS.associateWith { symbol ->
            fields.addView(TextView(this).apply { text = "OANDA:$symbol" })
            EditText(this).apply {
                setSingleLine(true)
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                hint = symbol
                contentDescription = "$symbol uchun MT5 tickeri"
                setText(stored[symbol].orEmpty())
                fields.addView(this)
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("MT5 broker tickerlari")
            .setMessage("Tickerlarni MT5 Kotirovkalar bo‘limidagi yozilishi bilan kiriting. Bo‘sh qator uchun shu aktivning OANDA tickeri ishlatiladi.")
            .setView(ScrollView(this).apply { addView(fields) })
            .setNegativeButton("Bekor qilish", null)
            .setPositiveButton("Saqlash", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val aliases = editors.mapValues { (_, field) -> field.text.toString().trim() }
                    .filterValues { it.isNotEmpty() }
                if (FusionBrokerAliasSettings.save(this, aliases)) {
                    dialog.dismiss()
                } else {
                    Toast.makeText(this, "Tickerlar takrorlanmasligi va MT5 yozilishiga mos bo‘lishi kerak.", Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun label(t: String, s: Float, c: String, bold: Boolean = false, grav: Int = Gravity.START) = TextView(this).apply {
        text = t; textSize = s; setTextColor(Color.parseColor(c)); gravity = grav
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    // Constructing/recreating a view is read-only. Only a deliberate
    // dialog item click can mutate a runtime preference.
    private fun <T : Any> ownerChoice(items: List<String>, values: List<T>,
                                     current: () -> T, onSel: (T) -> Unit): Button {
        val choice=FusionOwnerChoice(items,values)
        return Button(this).apply {
            textSize=13f
            setTextColor(Color.WHITE)
            background=bg("#1E293B",18f)
            fun refresh() { text=choice.display(current()) }
            refresh()
            setOnClickListener {
                refresh()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Sozlamani tanlang")
                    .setSingleChoiceItems(items.toTypedArray(),choice.selectedIndex(current())) { dialog,index ->
                        choice.explicitValue(index)?.let { value ->
                            if (value != current()) onSel(value)
                        }
                        refresh()
                        dialog.dismiss()
                    }
                    .setNegativeButton("Bekor qilish",null)
                    .show()
            }
        }
    }

    private fun actionBtn(t: String, fill: String, fg: Int, bold: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = t; textSize = 13f; setTextColor(fg); background = bg(fill, 18f)
        if (bold) typeface = Typeface.DEFAULT_BOLD; setOnClickListener { click() }
    }

    private fun bg(c: String, r: Float) = GradientDrawable().apply { setColor(Color.parseColor(c)); cornerRadius = r }
    private fun gap() = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 10) }
}
