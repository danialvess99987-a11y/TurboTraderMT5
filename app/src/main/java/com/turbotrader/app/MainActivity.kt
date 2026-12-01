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

    private lateinit var metricsTv: TextView
    private lateinit var indTv: TextView
    private var monitorJob: Job? = null
    private lateinit var gptResult: TextView
    private val batchChoices=OrderBatchPolicy.choices
    private lateinit var batchSummary:TextView
    private lateinit var batchSpinner:Spinner
    private val importMt5History = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null){
            val app=applicationContext
            CoroutineScope(Dispatchers.Main).launch{
                val message=withContext(Dispatchers.IO){BrokerHistoryStore.importNative(app,uri)}
                Toast.makeText(this@MainActivity,message,Toast.LENGTH_LONG).show()
            }
        }
    }
    private val exportQuotes = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri != null) {
            val app=applicationContext
            CoroutineScope(Dispatchers.Main).launch {
                val ok=withContext(Dispatchers.IO){ BrokerObservationLog.export(app,uri) }
                Toast.makeText(this@MainActivity,if(ok) "Kuzatuv CSV saqlandi" else "CSV saqlanmadi",Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BrokerObservationLog.bind(applicationContext)
        BrokerHistoryStore.bind(applicationContext)
        LiveMt5History.bind(applicationContext)
        MarketIntelEngine.bindNetworkMonitor(applicationContext)
        MarketIntelEngine.start()
        GptAdvisorSession.bind(applicationContext)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090D16"))
            setPadding(30, 36, 30, 30)
        }

        root.addView(label("TurboTrader X v9.8 MT5 LIVE", 22f, "#00E676", true, Gravity.CENTER))
        root.addView(label("M5/M15/H1 | 9 STRATEGIYA + GPT STRATEGY", 11f, "#94A3B8", false, Gravity.CENTER).apply { setPadding(0, 6, 0, 14) })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            background = bg("#131B2E", 24f)
        }

        card.addView(Switch(this).apply {
            text = "Broker kotirovkalari: mahalliy tadqiqot yozuvi"; textSize=13f; setTextColor(Color.WHITE)
            isChecked=BrokerObservationLog.enabled
            setOnCheckedChangeListener { _,c -> BrokerObservationLog.setEnabled(c) }
        })
        card.addView(actionBtn("TADQIQOT CSV SAQLASH", "#334155", Color.WHITE) {
            exportQuotes.launch("turbotrader-broker-observations.csv")
        })
        card.addView(gap())
        card.addView(label("MT5 BROKER TARIXI",12f,"#38BDF8",true))
        card.addView(Switch(this).apply{
            text="MT5 LIVE — avtomatik M5 tarix yig‘ish"
            textSize=13f;setTextColor(Color.WHITE);isChecked=LiveMt5History.enabled
            setOnCheckedChangeListener{_,checked->LiveMt5History.setEnabled(checked)}
        })
        card.addView(label("M5 grafikni ochiq qoldiring. STOP holatida ham yig‘adi. Broker/ hisob yoki server almashsa eski tarixni ishlatmang. OCR namunalari haqiqiy tick arxivi emas.",11f,"#CBD5E1"))
        card.addView(actionBtn("MT5 M5 TARIX CSV IMPORT", "#334155", Color.WHITE) {
            if(Mt5AccessibilityService.isTurboRunning)
                Toast.makeText(this,"Avval STOP bosing",Toast.LENGTH_LONG).show()
            else importMt5History.launch(arrayOf("text/*","application/octet-stream"))
        })
        card.addView(Switch(this).apply{
            text="MT5 Data Window o‘qish (STOP; tarixiy shamni qo‘lda tanlang)"
            textSize=12f;setTextColor(Color.WHITE);isChecked=BrokerHistoryStore.collecting
            setOnCheckedChangeListener{_,checked->
                if(!BrokerHistoryStore.setCollecting(checked)){
                    isChecked=false
                    Toast.makeText(this@MainActivity,"Avval STOP bosing",Toast.LENGTH_LONG).show()
                }
            }
        })
        card.addView(label("GPT STRATEGY: telefonning MT5 LIVE tarixi; CSV zaxira. Tarixlar aralashtirilmaydi.",11f,"#CBD5E1"))
        card.addView(gap())
        card.addView(label("GPT-5.4 mini | TADQIQOT", 12f, "#38BDF8", true))
        gptResult=label(GptAdvisorSession.result,11f,"#CBD5E1")
        card.addView(actionBtn("GPT SOZLAMALARI", "#2563EB", Color.WHITE) {
            val saved=GptGatewayStore.load(this)
            val fields=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12)}
            val endpoint=EditText(this).apply{hint="https://.../v1/analysis";setSingleLine(true);setText(saved?.endpoint?:"")}
            val token=EditText(this).apply{
                hint="Gateway tokeni (OpenAI kaliti emas)"
                inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            fields.addView(endpoint);fields.addView(token)
            val dialog=androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("GPT ulanish sozlamalari")
                .setMessage("Gateway tokeni Android Keystore bilan shifrlanadi. Bo‘sh token eski tokenni saqlaydi. OpenAI kalitini kiritmang.")
                .setView(fields).setNegativeButton("Bekor",null)
                .setNeutralButton("O‘chirish"){_,_->GptAdvisorSession.reset()}
                .setPositiveButton("Saqlash",null).create()
            dialog.setOnShowListener{
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener{
                    val cfg=GptGatewayConfig(endpoint.text.toString().trim(),token.text.toString().trim().ifEmpty{saved?.token?:""})
                    if(!GptGatewayStore.save(this,cfg)){
                        token.error="URL yoki gateway tokeni yaroqsiz";return@setOnClickListener
                    }
                    token.text.clear()
                    GptAdvisorSession.invalidate()
                    GptAdvisorSession.test()
                    dialog.dismiss()
                }
            }
            dialog.show()
        })
        card.addView(actionBtn("ULANISHNI TEKSHIRISH (bepul)", "#334155", Color.WHITE) { GptAdvisorSession.test() })
        card.addView(actionBtn("GPT TAHLIL", "#334155", Color.WHITE) { GptAdvisorSession.manual() })
        val autoSwitch=Switch(this).apply{
            text="Avtomatik GPT tadqiqoti (robot faol, har 5 daqiqada ko‘pi bilan)"
            textSize=13f;setTextColor(Color.WHITE);isChecked=GptAdvisorSession.automatic
            setOnCheckedChangeListener{_,checked->GptAdvisorSession.automatic=checked}
        }
        card.addView(autoSwitch)
        card.addView(Switch(this).apply{
            text="GPT qaror filtri (faqat M5; noaniqlikda yangi bitimni kutadi)"
            textSize=13f;setTextColor(Color.WHITE);isChecked=GptAdvisorSession.gateEnabled()
            setOnCheckedChangeListener{_,checked->
                if(!checked)GptAdvisorSession.setGate(false)
                else androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("GPT qaror filtri")
                    .setMessage("GPT yangi BUY/SELL yaratmaydi. Faqat mahalliy signalni ushlab turadi; xato, limit yoki eski ma’lumotda WAIT. TP/SL o‘zgarmaydi. Pullik so‘rovlar bo‘lishi mumkin.")
                    .setNegativeButton("Bekor"){_,_->isChecked=false}
                    .setOnCancelListener{isChecked=false}
                    .setPositiveButton("Yoqish"){_,_->GptAdvisorSession.setGate(true)}.show()
            }
        })
        card.addView(gptResult)
        card.addView(gap())
        card.addView(label("💰 AVTO-YOPISH (BITIMLAR) VA AVTO-ALMASHUV", 11.5f, "#00E676", true).apply { setPadding(0, 0, 0, 8) })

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

        Mt5AccessibilityService.restoreOrderCount(this)
        batchSummary=label("",12f,"#38BDF8",true)
        batchSpinner=spinner(batchChoices.map{"Har signalda "+it+"x bitim"},batchChoices.indexOf(Mt5AccessibilityService.ordersPerSignal).coerceAtLeast(0)) { idx ->
            if(!Mt5AccessibilityService.selectOrderCount(this,batchChoices[idx]))
                Toast.makeText(this,"Avval STOP bosing va ochiq bitimlar yopilishini kuting",Toast.LENGTH_LONG).show()
        }
        card.addView(batchSpinner)
        card.addView(batchSummary)
        val tpVals = doubleArrayOf(0.30, 0.50, 1.00, 2.00, 5.00)
        card.addView(gap())
        card.addView(spinner(listOf(
            "TP: +$0.30 / bitim",
            "TP: +$0.50 / bitim",
            "TP: +$1.00 / bitim",
            "TP: +$2.00 / bitim",
            "TP: +$5.00 / bitim"
        ), tpVals.indexOfFirst { it == Mt5AccessibilityService.takeProfitUsd }.coerceAtLeast(0)) {
            Mt5AccessibilityService.takeProfitUsd = tpVals[it]
        })

        val slVals = doubleArrayOf(1.00, 2.00, 3.00, 5.00, 10.00)
        card.addView(gap())
        card.addView(spinner(listOf(
            "SL: -$1.00 / bitim",
            "SL: -$2.00 / bitim",
            "SL: -$3.00 / bitim",
            "SL: -$5.00 / bitim",
            "SL: -$10.00 / bitim"
        ), slVals.indexOfFirst { it == Mt5AccessibilityService.stopLossUsd }.coerceAtLeast(0)) {
            Mt5AccessibilityService.stopLossUsd = slVals[it]
        })

        card.addView(label("🧠 QUANT STRATEGIYA VA JAMI LOT HIMOYASI", 11.5f, "#38BDF8", true).apply { setPadding(0, 14, 0, 8) })

        val modes = BrainMode.values()
        card.addView(spinner(modes.map { it.title }, TurboEngine.brainMode.ordinal) { if (TurboEngine.brainMode != modes[it]) { TurboEngine.brainMode = modes[it]; GptAdvisorSession.invalidate(); TurboEngine.reset() } })

        val confVals = intArrayOf(75, 80, 85)
        card.addView(gap())
        card.addView(spinner(listOf("Signal balli: 75", "Signal balli: 80", "Signal balli: 85"), confVals.indexOf(TurboEngine.minConfidenceThreshold).coerceAtLeast(0)) {
            TurboEngine.minConfidenceThreshold = confVals[it]
        })

        val lotVals = doubleArrayOf(0.03, 0.05, 0.30, 1.50)
        card.addView(gap())
        card.addView(spinner(listOf("Maksimal Jami Lot: 0.03", "Maksimal Jami Lot: 0.05", "Maksimal Jami Lot: 0.30", "Maksimal Jami Lot: 1.50"), lotVals.indexOfFirst { it == TurboEngine.maxAllowedLot }.coerceAtLeast(0)) {
            TurboEngine.maxAllowedLot = lotVals[it]
        })

        val cdVals = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)
        card.addView(gap())
        card.addView(spinner(listOf("Tanaffus: 5 soniya", "Tanaffus: 15 soniya", "Tanaffus: 30 soniya", "Tanaffus: 60 soniya"), cdVals.indexOf(Mt5AccessibilityService.cooldownMs).coerceAtLeast(0)) {
            Mt5AccessibilityService.cooldownMs = cdVals[it]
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
                    "Panel: %s | MT5: %s | Net: %s\nOchilgan: %d | Yopish sababi: %d TP / %d SL\nSessiya sof natija: broker tarixida tekshiriladi\nTavsiya: %s\nOyna: %s",
                    ov, ac, net, Mt5AccessibilityService.tradesExecutedCount, Mt5AccessibilityService.tpClosedCount,
                    Mt5AccessibilityService.slClosedCount, TurboEngine.getBestRecommendation(), cur
                )
                val risk = RiskEngine.basket(Mt5AccessibilityService.totalTargetTp(),Mt5AccessibilityService.totalTargetSl(),Mt5AccessibilityService.knownAccountBalance)
                metricsTv.append("\n" + BrokerObservationLog.summary() + "\n" + BrokerHistoryStore.summary(sig?.symbol) + "\n" + LiveMt5History.summary(sig?.symbol) + "\n" + FreeMarketMonitor.summary(sig?.symbol) + "\n" + Mt5AccessibilityService.executionSummary + "\n" + Mt5AccessibilityService.visionMetrics + "\n" + Mt5AccessibilityService.closeLatency + "\n" + LocalLearningJournal.summary() +
                    (risk?.let { "\nRisk: break-even ${String.format(Locale.US,"%.2f",it.breakEven*100)}% (xarajatsiz) | TP/SL ${String.format(Locale.US,"%.2f",it.tp/it.sl)}" +
                        (it.lossPct?.let { pct -> " | SL/balans ${String.format(Locale.US,"%.1f",pct)}%" } ?: "") } ?: ""))
                if (sig != null) {
                    indTv.text = String.format(
                        Locale.US,
                        "Rejim: %s %s | Ball: %d/100 | ADX: %.0f\nLot: %.2f | RSI: %.1f | ST: %.0f\nIzoh: %s",
                        sig.regime.shortLabel, sig.strategyTag, sig.confidence, sig.adx,
                        sig.detectedLot, sig.rsi, sig.stochK, sig.reasoning
                    ) + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.researchSummary ?: "Reference research: ma’lumot yo‘q") + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.forecastSummary ?: "M5 prognoz: ma’lumot yo‘q") + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.validationSummary ?: "PROFIT: ma’lumot yo‘q") + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.institutionalSummary ?: "X LAB: ma’lumot yo‘q") + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.modelSummary ?: "ONNX: ma’lumot yo‘q") + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.structure?.summary() ?: "STRUCTURE: tarix yetarli emas") + "\n" + (MarketIntelEngine.getPickFor(sig.symbol)?.fusionSummary ?: "FUSION: ma’lumot yo‘q")
                } else { indTv.text = Mt5AccessibilityService.screenContextLabel }
                val configuredCount=Mt5AccessibilityService.ordersPerSignal
                val wanted=batchChoices.indexOf(configuredCount)
                if(wanted>=0 && batchSpinner.selectedItemPosition!=wanted)batchSpinner.setSelection(wanted)
                batchSpinner.isEnabled=!Mt5AccessibilityService.isTurboRunning
                batchSummary.text=String.format(Locale.US,"%dx | jami TP +$%.2f / SL -$%.2f",configuredCount,
                    Mt5AccessibilityService.takeProfitUsd*configuredCount,Mt5AccessibilityService.stopLossUsd*configuredCount)
                gptResult.text=GptAdvisorSession.result
                delay(600)
            }
        }
    }

    override fun onPause() { super.onPause(); monitorJob?.cancel() }

    private fun label(t: String, s: Float, c: String, bold: Boolean = false, grav: Int = Gravity.START) = TextView(this).apply {
        text = t; textSize = s; setTextColor(Color.parseColor(c)); gravity = grav
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun spinner(items: List<String>, def: Int, onSel: (Int) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(def); setBackgroundColor(Color.parseColor("#1E293B"))
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onSel(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun actionBtn(t: String, fill: String, fg: Int, bold: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = t; textSize = 13f; setTextColor(fg); background = bg(fill, 18f)
        if (bold) typeface = Typeface.DEFAULT_BOLD; setOnClickListener { click() }
    }

    private fun bg(c: String, r: Float) = GradientDrawable().apply { setColor(Color.parseColor(c)); cornerRadius = r }
    private fun gap() = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 10) }
}
