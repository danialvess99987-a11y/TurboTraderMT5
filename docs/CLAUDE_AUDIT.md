# TurboTraderMT5 v9.12 — mustaqil kod auditi (Claude)

- **Tekshirilgan branch:** `pro/gpt-fast-v912`, commit `23001ea` ("v9.12 fast GPT scheduler and independent gateway status lane")
- **Versiya:** `versionName "9.12-gpt-fast"`, `versionCode 36`
- **Sana:** 2026-12-01
- **Qamrov:** GPT Strategy, GPT gateway (`gateway/advisor.py`), OCR / vision, tarixiy shamlar (live sampled + native MT5), REVIEW tezligi, hisoblash algoritmlari, xavfsizlik mexanizmlari.
- **Qoida:** dastur kodi **o‘zgartirilmadi**. Faqat shu hujjat qo‘shildi. TT ikonkasi (`app/src/main/res/drawable-nodpi/turbotrader_icon.webp` va manifestdagi `android:icon` / `android:roundIcon`) tegilmagan holda saqlandi.
- **Tekshiruv holati:** `python3 -m unittest discover -s gateway` — 12/12 OK. GitHub Actions: `Build TurboTrader APK` va `GPT advisor gateway offline validation` `23001ea` uchun muvaffaqiyatli.

Har bir topilma: **muammo → dalil (fayl:qator) → oqibat → yechim**. Darajalar: 🔴 KRITIK, 🟠 YUQORI, 🟡 O‘RTA, ⚪ PAST.

---

## 0. Qisqa xulosa

| # | Daraja | Mavzu | Bir qatorda |
|---|---|---|---|
| K1 | 🔴 | Xavfsizlik | Brokerda SL yo‘q: zarar faqat OCR + yoqilgan ekran orqali yopiladi; "Close all" butun hisobni yopadi |
| K2 | 🔴 | Algoritm | TP $0.50 / SL $2.00 → kamida 80% yutuq kerak; tekshiruv modeli real chiqishni sinamaydi |
| K3 | 🔴 | GPT | Kunlik 20 so‘rov limiti ~1.5–2 soatda tugaydi, keyin GPT STRATEGY kun oxirigacha bloklanadi |
| K4 | 🔴 | Tarixiy shamlar | GPT STRATEGY uchun ≥750 uzluksiz ekran shami (≥62.5 soat) kerak; native MT5 tarix quvuri ilovaga ulanmagan |
| Y1 | 🟠 | GPT | GPT yo‘nalishni (BUY/SELL) bilmaydi, REVIEW ikkala tomonga ham ruxsat beradi; kirish ma’lumoti juda kam |
| Y2 | 🟠 | GPT | `max_output_tokens=256` reasoning + o‘zbekcha 600 belgi uchun kam → `incomplete` → 502 → byudjet yonadi |
| Y3 | 🟠 | REVIEW tezligi | REVIEW signal paydo bo‘lgandan keyin so‘raladi; 6 s + 6 s cheklovlar + tarmoq → 5–25 s kechikish |
| Y4 | 🟠 | GPT/Vaqt | Telefon va VPS soat farqi → `HTTP 400 stale`; M5 chegaralari telefon soatiga bog‘liq |
| Y5 | 🟠 | Xavfsizlik | Overlaydagi rejim tugmasi robot ishlayotganda bir bosishda savdo rejimini almashtiradi |
| Y6 | 🟠 | Xavfsizlik | Faqat debug APK yig‘iladi (`debuggable`), release imzo va minify yo‘q |
| Y7 | 🟠 | GPT | Xato javoblar ham byudjetdan yechiladi va 6 s da qayta so‘raladi |
| O1–O8 | 🟡 | OCR, algoritmlar, gateway, unumdorlik | Pastda batafsil |
| P1–P5 | ⚪ | Mayda xatolar | Pastda batafsil |

**Asosiy xulosa:** v9.12 kodi ehtiyotkor ("fail-closed") yozilgan — eskirgan kadr, noaniq aktiv, noto‘g‘ri lot yoki eski ma’lumotda savdo ochilmaydi. Biroq (1) real pul xavfi broker tomonida himoyalanmagan, (2) GPT STRATEGY amalda deyarli hech qachon savdo ochmaydi (tarix yetishmaydi + byudjet tugaydi), (3) GPT filtri qaror sifatini oshirishi isbotlanmagan va yo‘nalishni bilmaydi. Avval K1–K4 ni, keyin Y1–Y7 ni tuzatish tavsiya etiladi.

---

## 1. 🔴 KRITIK topilmalar

### K1. Brokerda Stop-Loss yo‘q — zarar faqat ekran o‘qish orqali yopiladi

**Dalil**
- Buyurtma one-click tugmasiga tap orqali ochiladi, SL/TP o‘rnatilmaydi: `Mt5AccessibilityService.kt:1419-1456` (`executeOrdersBurst` → `dispatchDirectTap`).
- Chiqish faqat OCR bilan o‘qilgan suzuvchi P/L orqali: `Mt5AccessibilityService.kt:1068-1079` (grafik) va `1004-1011` (Торговля), so‘ng `runStrictBulkClose` (`1615-1769`).
- Yopish "Закрыть все позиции / Close all positions" orqali: `VisionGuard.isCloseAllLabel`, `Mt5AccessibilityService.kt:1863-1897`.
- Ekran qulflansa yoki MT5 fonda bo‘lsa `captureTarget()` `null` qaytaradi va `resetClose()` chaqiriladi: `Mt5AccessibilityService.kt:291-303`.

**Oqibat**
- Telefon qulflansa, batareya tugasa, Android xizmatni o‘ldirsa, MT5 dialog ochsa yoki OCR bir necha soniya o‘qiy olmasa — ochiq pozitsiyalar **hech qanday SL’siz** qoladi. Gap/news paytida zarar cheklanmaydi.
- Basket chegarasi hisobdagi **umumiy** P/L bo‘yicha hisoblanadi va "Close all" **qo‘lda ochilgan yoki boshqa aktivdagi** pozitsiyalarni ham yopadi.
- Yopish zanjiri (Чарты → Торговля → ⋯ → menyu → Close all → tasdiq) bir necha kadr talab qiladi; tez bozorda SL chegarasidan ancha oshib ketish (slippage) mumkin.

**Yechim**
1. Eng ishonchli yo‘l: savdoni **MQL5 Expert Advisor**ga ko‘chirish (desktop/VPS MT5). EA `OrderSend` bilan **server tomonidagi SL/TP** qo‘yadi, ilova faqat signal/monitor bo‘ladi. Repo’da allaqachon read-only `native/*.mq5` bor — shu infratuzilmani kengaytirish mumkin.
2. Agar telefon ijrosi qolsa: one-click o‘rniga buyurtma oynasi (Новый ордер) orqali **SL va TP maydonlarini to‘ldirib** ochish; har bir pozitsiyada broker SL bo‘lmaguncha keyingi bitimni bloklash.
3. "Close all" o‘rniga faqat robot ochgan simvol/yo‘nalishdagi qatorlarni yopish yoki hisobda boshqa pozitsiya bo‘lsa robotni ishga tushirmaslik (START oldidan tekshiruv).
4. Ekran o‘chishiga qarshi: robot ishlayotganda `FLAG_KEEP_SCREEN_ON` overlay va "capture yo‘qolsa — ogohlantirish + ovozli signal" (hozir faqat status matni o‘zgaradi).

### K2. Risk/foyda nisbati va tekshiruv modeli real savdoga mos emas

**Dalil**
- Standart: `takeProfitUsd = 0.50`, `stopLossUsd = 2.00` (`Mt5AccessibilityService.kt:61-62`), 3 ta buyurtma → basket +$1.50 / −$6.00.
- Zararsiz nuqta: `p ≥ SL / (TP + SL) = 2 / 2.5 = 80%` (spred P/L ichida, komissiya/slippage hisobga olinmagan). `RiskEngine.basket` buni hisoblaydi (`IntegratedEngines.kt:28-33`), lekin hech qayerda talab sifatida tekshirilmaydi.
- `GptScalpStrategy.evaluate` natijani **keyingi bitta M5 shamning open→close** daromadi bilan o‘lchaydi (`GptScalpStrategy.kt:88-100`), real chiqish esa dollar basket TP/SL. Hujjat izohi ham buni tan oladi (`GptScalpStrategy.kt:7`).
- Live kirish dalil yangi bo‘lgan 5 daqiqa ichida istalgan payt bo‘lishi mumkin (`GptScalpStrategy.fresh`, `:102`), test esa kirishni **keyingi shamning ochilishida** deb faraz qiladi.

**Oqibat**: statistik "dalil" real savdoning kutilgan qiymatini isbotlamaydi. 80% yutuq talab qiladigan strategiyani bir shamlik proxy bilan tasdiqlash — noto‘g‘ri ishonch beradi.

**Yechim**
1. Backtestni real boshqaruvga moslash: har bir signal uchun basket TP/SL ni **narx masofasiga** o‘tkazish (simvol kontrakt hajmi/lot bo‘yicha) va keyingi shamlarning high/low yo‘li bo‘yicha konservativ (bir shamda ikkalasi tegsa — SL birinchi) simulyatsiya.
2. Kirish narxini "signal vaqtidagi ask/bid + kuzatilgan spred" sifatida modellash; live kirishni shamning birinchi N soniyasi bilan cheklash yoki testga vaqt kechikishini kiritish.
3. `RiskEngine.basket(...).breakEven` ni strategiya dalilining tarixiy yutuq foizi bilan solishtiruvchi majburiy gate qo‘shish (masalan, pastki 95% chegara > breakEven + zaxira).
4. Foydalanuvchiga TP:SL nisbatini kamida 1:1 ga yaqinlashtirish variantini taklif qilish.

### K3. GPT byudjeti tez tugaydi va GPT STRATEGY’ni kun bo‘yi bloklaydi

**Dalil**
- Gateway: `DAILY_CALLS = 20` (`gateway/advisor.py:23`), UTC kun bo‘yicha (`:73-82`).
- Ilova: GPT STRATEGY’da `effectiveGate()` doim `true` (`GptAdvisorSession.kt:49`) → fon sikli har 30 s da (`GptFastTiming.AUTO_MS`) `snapshot()` olib `enqueue(...)` qiladi (`GptAdvisorSession.kt:62-74`).
- `snapshot()` tasdiqlangan pick bo‘lmasa **ekran piksel taxminini** (`mt5_screen_visual`) yuboradi (`:84-91`), u esa hech qachon REVIEW ruxsatini bermaydi (`GptDecisionPolicy.kt:9`, `GptAdvisorSession.kt:132`).
- Har yangi M5 sham → yangi snapshot (`observedAtMs` = sham yopilishi, `TurboEngine.kt:274`) → dedup ishlamaydi. Vizual so‘rovlar ham 5 daqiqalik bucket’da bir marta (`GptAdvisorSession.kt:128-130`).
- Byudjet tugasa `entryAllowed` false: `budgetAvailable()` (`:58`) → `waitReason` "API limiti tugagan" (`:145`).

**Hisob**: 1 aktiv × 12 sham/soat ≈ **12 pullik so‘rov/soat** → 20 ta limit **~100 daqiqada** tugaydi. Undan keyin GPT STRATEGY’da kun oxirigacha (Toshkent vaqti bilan 05:00 gacha) birorta ham bitim ochilmaydi. Bu so‘rovlarning aksariyati savdo signali bo‘lmagan shamlar uchun ketadi.

**Yechim**
1. Avtomatik so‘rovni faqat **ishlatilishi mumkin bo‘lgan** holatda yuborish: `pick.gptEvidence` yangi (`GptScalpStrategy.fresh`) va `MarketStructure.supports(...)` true bo‘lganda. Bu so‘rovlar sonini o‘nlab marta kamaytiradi va REVIEW’ni oldindan tayyorlaydi (Y3 ga qarang).
2. `mt5_screen_visual` so‘rovlarini avtomatik rejimdan butunlay chiqarish (faqat "GPT TAHLIL" tugmasi bilan qo‘lda).
3. Byudjetni ikkiga bo‘lish: "entry review" uchun zaxira (masalan 15) va "research/manual" uchun (5). Gateway `status` javobida alohida hisoblagichlar.
4. Limitni muhit o‘zgaruvchisi qilish (`TURBO_DAILY_CALLS`), kod ichida qattiq yozmaslik.

### K4. Tarixiy shamlar: GPT STRATEGY amalda dalil topa olmaydi, native MT5 tarix ulanmagan

**Dalil**
- GPT STRATEGY faqat ekrandan yig‘ilgan `LiveMt5History` shamlarini ishlatadi (`TurboEngine.kt:252-282`).
- `GptScalpStrategy.evaluate` kamida **750** sham talab qiladi (`GptScalpStrategy.kt:82`), `signal()` esa **180 ta uzluksiz** shamni (`WARMUP`, `AdaptiveResearch.valid` — har qadam aniq 300 000 ms, `AdaptiveQuant.kt:36-40`).
- Bitta sampled sham qabul qilinishi uchun: butun 5 daqiqa davomida ≤12 s bo‘shliq, ≥30 namuna, sham boshlanishi/oxiridan ≤10 s, ≥2 narx o‘zgarishi (`LiveBarAccumulator.kt:9-12, 46-53`). Ekran almashsa, yopish jarayoni boshlansa yoki boshqa ilova ochilsa — `interrupt()` (`Mt5AccessibilityService.kt:292, 514`).
- Native MT5 tarix quvuri (MQL5 collector → gateway `/v1/history/...`) bor, lekin ilovada `BrokerHistoryClient.pull` **hech qayerda chaqirilmaydi** (o‘lik kod, `BrokerHistoryClient.kt`). `"MT5_HISTORY"` manbali pick hech qachon chop etilmaydi.
- Qo‘lda import qilingan native CSV (`BrokerHistoryStore.importNative`) faqat boshqa rejimlardagi `validatedPick` ichida ishlatiladi (`TurboEngine.kt:331-342`), GPT STRATEGY’da emas.

**Oqibat**: GPT STRATEGY dalil olishi uchun telefon MT5 grafigini ekranda **kamida ~62.5 soat** (750 × 5 daqiqa) uzluksiz ko‘rsatib turishi kerak, real hayotda bu deyarli imkonsiz. Strategiya "WAIT" holatida qoladi.

**Yechim**
1. `BrokerHistoryClient.pull` ni `MarketIntelEngine` siklida (masalan, har yangi M5 yopilganda, 30–60 s ichida) chaqirish va natijani `MT5_HISTORY` manbasi sifatida chop etish.
2. GPT STRATEGY dalilini **native** shamlar (1500+ ta, broker OHLC) bo‘yicha hisoblash; ekran sampled shamlarini faqat oxirgi 1–3 shamni **tasdiqlash** (native bilan narx farqi ≤ X bp) uchun ishlatish.
3. Import qilingan native CSV’ni ham GPT STRATEGY uchun manba sifatida qabul qilish (oxirgi sham yangi bo‘lsa).
4. MQL5 collector’da `ServerUtcOffsetMinutes` ni qo‘lda kiritish o‘rniga `TimeTradeServer() - TimeGMT()` bilan avtomatik hisoblash va DST o‘zgarishini aniqlash.
5. UI’da "GPT STRATEGY: n/750 sham, eng uzun uzluksiz qator = m" ko‘rsatkichini aniq ko‘rsatish.

---

## 2. 🟠 YUQORI darajadagi topilmalar

### Y1. GPT yo‘nalishni bilmaydi va juda kam ma’lumot oladi

**Dalil**: so‘rov tanasi faqat `symbol, observed_at_ms, score, atr_pct, rsi, adx, trend, source` (`GptResearchClient.kt:56-59`, `gateway/advisor.py:19`). Taklif etilayotgan **BUY/SELL tomoni**, `GptScalpStrategy` dalili (n, PF, net bp), spred, struktura yuborilmaydi. `GptReview` tomon saqlamaydi va `GptDecisionPolicy.allows` tomonni tekshirmaydi (`GptDecisionPolicy.kt:4-11`) — bitta REVIEW 120 s ichida ham BUY, ham SELL uchun ruxsat.

**Oqibat**: GPT haqiqiy savdo g‘oyasini baholay olmaydi; javob 6 ta raqam bo‘yicha deyarli tasodifiy filtr bo‘lib qoladi, lekin har bir kirishga kechikish va pul qo‘shadi. Filtr samaradorligi o‘lchanmaydi.

**Yechim**
1. Snapshot’ga `side`, `setup` (BREAKOUT/PULLBACK), validation/holdout statistikasi, joriy spred bp, `MarketStructure` naqshi, sessiya vaqti qo‘shish; gateway `FIELDS` va testlarni moslash.
2. `GptReview(side=...)` va `allows(..., side)` — REVIEW faqat so‘ralgan tomonga amal qilsin.
3. "Shadow" rejim: GPT javobi va keyingi natija (`LocalLearningJournal`) ni yozib, REVIEW/CAUTION guruhlari natijasini solishtirish. Filtr foyda bermasa — o‘chirish yoki deterministik qoidaga almashtirish.

### Y2. `max_output_tokens = 256` juda kam bo‘lishi mumkin

**Dalil**: `MAX_OUTPUT = 256`, `"reasoning":{"effort":"low"}` (`gateway/advisor.py:21, 103-107`); javobda 600 belgigacha o‘zbekcha `reason` talab qilinadi (`INSTRUCTIONS`, `:28-32`). Reasoning modellarida reasoning tokenlari ham `max_output_tokens` ichiga kiradi; o‘zbek matni tokenizatsiyada uzun chiqadi. `status != "completed"` bo‘lsa `ValueError` → 502 (`:110-112, 278-280`). Gateway hech narsa log qilmaydi (`log_message` bo‘sh, `:182-183`).

**Oqibat**: bir qism so‘rovlar `incomplete` bo‘lib, REVIEW kelmaydi, lekin byudjet slot sarflanadi (Y7). Sababni ko‘rib bo‘lmaydi.

**Yechim**: `MAX_OUTPUT` ni 800–1024 ga oshirish; `reason` ni 200 belgi bilan cheklash; reasoning effort’ni modelda mavjud eng past darajaga tushirish; gateway’da maxfiy ma’lumotsiz minimal log (`status`, `incomplete_details.reason`, `usage`, kechikish ms) yozish.

### Y3. REVIEW tezligi — so‘rov kech boshlanadi

**Hozirgi zanjir** (GPT STRATEGY, signal paydo bo‘lgandan tap’gacha):
1. Lokal tick signali BUY/SELL → `entryAllowed` false, `enqueue` (`Mt5AccessibilityService.kt:1248`, `GptAdvisorSession.kt:112-120`).
2. Agar oxirgi 6 s ichida boshqa so‘rov (masalan vizual) ketgan bo‘lsa — kutish (`REQUEST_MS`, `:124-125`), gateway’da ham 6 s `INTERVAL` va bir vaqtda bitta tahlil (`advisor.py:25, 264-268`).
3. Tailscale + OpenAI javobi: odatda 2–8 s, eng ko‘pi 18–20 s (`advisor.py:119`, `GptResearchClient.kt:49`).
4. REVIEW kelgach yana **2 ketma-ket kadr** (`openSignalStreak`, `Mt5AccessibilityService.kt:1254-1260`) ≈ 1–2 s.

Natija: ~5–25 s. Shu vaqt ichida tick-ga asoslangan lokal signal (`buyFlowPct`, EMA9 tick bo‘yicha) o‘zgarib ketishi mumkin.

**Yechim**
1. **Oldindan REVIEW (prefetch)**: M5 sham yopilib `gptEvidence` yangi bo‘lgan zahoti (signal kutmasdan) side-aware so‘rov yuborish. Lokal tick signali kelganda REVIEW allaqachon tayyor bo‘ladi → kechikish ≈ 0. Bu K3 dagi so‘rovlar sonini ham kamaytiradi.
2. Vizual va manual so‘rovlar entry so‘rovini bloklamasin (alohida navbat yoki ustuvorlik).
3. REVIEW amal muddatini (120 s) dalil muddati bilan bog‘lash: `min(120 s, evidence.closedAt + STEP - now)`.

### Y4. Soat farqi (clock skew) va M5 chegaralari

**Dalil**: gateway `0 <= now_ms - observed_at_ms <= 360000` talab qiladi (`advisor.py:56-58`), ilova ham `now >= observedAtMs` (`GptResearchPolicy.kt:13`). `observedAtMs` telefon soati bo‘yicha sham yopilishi. Sampled shamlar `at / 300000` — telefon soati (`LiveBarAccumulator.kt:33`).

**Oqibat**: telefon soati VPS’dan bir necha soniya oldinda bo‘lsa, sham yopilgan zahoti yuborilgan so‘rov `HTTP 400` oladi (aynan eng muhim — eng yangi — paytda). Telefon soati brokerdan >10 s farq qilsa, sampled shamlar chegaralari noto‘g‘ri bo‘ladi (`EDGE=10s`).

**Yechim**: gateway’da −5 s tolerantlik; javob `Date` sarlavhasidan telefon–server offsetini hisoblab saqlash; sampled bucket’larni shu offset bilan to‘g‘rilash yoki MT5 ekranidagi server vaqtini o‘qish.

### Y5. Overlay rejim tugmasi robot ishlayotganda savdo rejimini o‘zgartiradi

**Dalil**: `FloatingOverlayService.kt:209-213` — bitta bosish `BrainMode` ni keyingisiga aylantiradi (SCALP_RESEARCH → GPT_STRATEGY → AUTONOMOUS ...), `isTurboRunning` tekshirilmaydi, tasdiq yo‘q, `TurboEngine.reset()` chaqirilmaydi (MainActivity’da chaqiriladi, `MainActivity.kt:210`).

**Oqibat**: tasodifiy bosish kuzatuv rejimidan (SCALP_RESEARCH / SIGNAL_ONLY) avtomatik savdo rejimiga o‘tkazib yuborishi mumkin; eski rejimning tick xotirasi yangi rejimga o‘tadi.

**Yechim**: robot ishlayotganda rejim tugmasini o‘chirish yoki uzoq bosish + tasdiq dialogi; almashtirishda `TurboEngine.reset()` va `openSignalStreak=0`.

### Y6. Debug APK tarqatiladi

**Dalil**: CI faqat `assembleDebug` qiladi va `app-debug.apk` ni yuklaydi (`.github/workflows/build-apk.yml`); `release { minifyEnabled false }`, imzo konfiguratsiyasi yo‘q (`app/build.gradle`).

**Oqibat**: debug APK `debuggable=true` — ADB orqali `run-as` bilan ilova kontekstida kod ishlatib, Keystore’dagi kalit bilan gateway tokenini ochish mumkin; debug imzo bilan har kim "yangilanish" yasashi mumkin.

**Yechim**: release keystore (GitHub Secrets), `assembleRelease`, `minifyEnabled true` + R8 qoidalari (ML Kit/ONNX uchun keep), `android:allowBackup="false"`.

### Y7. Xato javoblar ham byudjetni yeydi va tez qayta urinadi

**Dalil**: gateway avval `reserve()` qiladi, keyin OpenAI chaqiradi; xatoda slot qaytarilmaydi (`advisor.py:269-280`). Ilova xatoda `lastRequested=null` qiladi (`GptAdvisorSession.kt:178`) → signal turgan bo‘lsa har 6 s da qayta so‘rov.

**Oqibat**: OpenAI 5xx/timeout yoki Y2 `incomplete` holatida 20 ta slot ~2 daqiqada tugashi mumkin.

**Yechim**: ilovada eksponensial backoff (6 s → 30 s → 120 s), xato turi bo‘yicha; gateway’da `usage` bo‘lmagan (upstream’ga yetmagan) xatolarda slotni qaytarish yoki alohida "failed" hisoblagich.

---

## 3. 🟡 O‘RTA darajadagi topilmalar

### O1. OCR faqat bitta qurilma maketiga bog‘langan
`VisionGuard.chartRegions` (`VisionGuard.kt:17-25`), `ScreenChartResearch` (`:22`) va ko‘plab `h * 0.xx` koordinatalar POCO C65 portret maketidan o‘lchangan. Boshqa ekran nisbati, shrift masshtabi, MT5 versiyasi yoki landshaftda header/quote topilmaydi. Yaxshi tomoni — tizim "fail-closed" (savdo ochmaydi). **Yechim**: kalibrlash rejimi (foydalanuvchi bir marta SELL/BUY/lot/header’ni ko‘rsatadi, nisbiy koordinatalar saqlanadi) yoki Accessibility tugunlaridan (view id) foydalanishni birinchi o‘ringa qo‘yish.

### O2. Narx OCR validatsiyasi bo‘sh
`VisionGuard.price` faqat `\d{1,7}\.\d{1,8}` ni tekshiradi; spred chegarasi 3% (`VisionGuard.kt:77, 81`, `Mt5AccessibilityService.kt:1117`). MT5 one-click panelida oxirgi raqam kichik (superscript) yoziladi — OCR uni tashlab yuborsa narx bir xona qisqaradi va spred noto‘g‘ri hisoblanadi, lekin tekshiruvdan o‘tadi. **Yechim**: har bir simvol uchun kasr xonalari soni (EURUSD/GBPUSD 5, USDJPY 3, XAUUSD 2–3, XAGUSD 3, USOIL 2–3, BTCUSD 2, ETHBTC 5) va simvolga xos maksimal spred (bp) jadvali; xona soni mos kelmasa kadrni rad etish; bid va ask bir xil xona soniga ega bo‘lishi shart.

### O3. Og‘ir ishlar asosiy (main) oqimda
`Tasks.whenAllComplete(...).addOnCompleteListener` executor’siz → `analyzeVision`, Accessibility daraxtini bir necha marta to‘liq aylanib chiqish, `TurboEngine.onExnessTick` (jumladan `calcMacd` — har tickda ~15 ta EMA 500 nuqta bo‘yicha) main thread’da bajariladi (`Mt5AccessibilityService.kt:447-527`, `TurboEngine.kt:1152-1161`). Har ~550 ms da to‘liq kadr + 6 ta crop OCR. **Oqibat**: overlay qotishi, qizish, batareya, OCR p95 o‘sishi → `FRAME_MAX_AGE_MS=2500` dan oshib kadrlar tashlanadi va sampled shamlar uziladi (K4). **Yechim**: listener’ni `Dispatchers.Default` executor’ga o‘tkazish (UI o‘zgarishlarini `post` qilish), MACD’ni inkremental hisoblash, chart rejimida to‘liq kadr OCR’ni har N-kadrda bir marta qilish (crop’lar yetarli).

### O4. Outlier filtrining "oldingi signalni qaytarish" shoxi ishlamaydi
`TurboEngine.kt:816-819` birinchi outlier’da `Mt5AccessibilityService.latestSignal` ni qaytarmoqchi, lekin `analyzeVision` uni `onExnessTick` dan oldin `null` qiladi (`Mt5AccessibilityService.kt:819`). Natijada shox o‘lik; outlier narx hisobga kiradi (median-of-3 qisman yumshatadi). Ketma-ket 2 ta OCR xatosi barcha tick tarixini o‘chiradi (`:820`). **Yechim**: outlier’da `WARMING`/`WAIT` signal qaytarish va narxni `prices` ga qo‘shmaslik; chegarani simvolga xos (masalan 10 × ATR) qilish.

### O5. Indikator nomlari hisoblashga mos emas
- "VWAP": MT5/Yahoo FX’da hajm 0 → oddiy typical-price SMA (`TurboEngine.kt:447-454`).
- RSI — Wilder emas, oddiy o‘rtacha (Cutler) (`:627-636`, `:1115-1124`).
- ADX — oxirgi 14 DX ning oddiy o‘rtachasi, 42 sham ichida warm-up yetarli emas (`:564-593`).
- Binance/Yahoo’da shakllanayotgan (yopilmagan) sham indikatorlarga kiradi (`:363-374`, `:405-419`) → signal "repaint" qiladi; `volRatio` ham yarim shamni ishlatadi.
- Lokal "EMA9/21/50" tick (o‘zgargan OCR narxi) bo‘yicha, vaqt bo‘yicha emas (`:866-870`).
**Yechim**: nomlarni haqiqiy hisobga moslash yoki standart formulalarni (Wilder RSI/ADX) ishlatish; tashqi manbalarda faqat yopilgan shamlar; tick indikatorlarini vaqt oynasiga (masalan 1 s bucket) o‘tkazish.

### O6. Statistik tekshiruv namunasi kichik
`GptScalpStrategy.MIN_TRADES = 12` va `ScalpResearch.stats` 5 talik guruhlar bo‘yicha SE hisoblaydi → 12 bitimda atigi 2 guruh, SE 1 erkinlik darajasida (`GptScalpStrategy.kt:15, 72-73`, `ScalpResearch.kt:37-48`). 1500 sham ≈ 5.2 kun — bitta bozor rejimi. **Yechim**: native tarix bilan (K4) 20 000+ sham, `MIN_TRADES ≥ 30` har blokda, walk-forward bir necha oynada, natijani spred/komissiya + slippage bilan.

### O7. Gateway kuzatuvchanligi va kun chegarasi
- Hech qanday log yo‘q — muammolarni aniqlab bo‘lmaydi (`advisor.py:182-183`).
- Kunlik limit UTC 00:00 da (Toshkentda 05:00) yangilanadi; UI buni ko‘rsatmaydi.
- `with sqlite3.connect(...)` ulanishni yopmaydi (faqat commit), CPython GC yopadi — kichik resurs xavfi.
**Yechim**: strukturali log (vaqt, endpoint, kod, kechikish, xato sinfi — token/kalit/prompt’siz), `reset_at` maydonini `/v1/status` ga qo‘shish, `contextlib.closing`.

### O8. Doimiy fon so‘rovlari
`GptAdvisorSession` sikli har 1.5 s uyg‘onadi va robot ishlayotganda har 6 s `/v1/status` so‘raydi (`GptFastTiming.kt`, `GptAdvisorSession.kt:75-79`); panel "ONLINE" uchun 120 s yetarli. **Yechim**: status’ni 30–60 s ga, robot to‘xtaganda siklni to‘xtatish.

---

## 4. ⚪ PAST darajadagi topilmalar

- **P1. ToneGenerator chiqarilmaydi** — `beep()` har safar yangi `ToneGenerator` yaratadi va `release()` qilmaydi (`Mt5AccessibilityService.kt:2075-2077`). Uzoq sessiyada audio resurslari tugaydi. Yechim: bitta instansiya yoki `startTone` dan keyin `postDelayed { release() }`.
- **P2. Token uzunligi tekshiruvi mos emas** — `analyze` 24..256 (`GptResearchClient.kt:39`), `validToken` 32..128 (`GptResearchPolicy.kt:28`). Bitta funksiyadan foydalanish.
- **P3. Qisman basket** — burst o‘rtasida REVIEW muddati tugasa (`Mt5AccessibilityService.kt:1436`) 3 tadan 1–2 tasi ochiladi, TP/SL esa `ordersPerSignal` bo‘yicha qoladi (`:87-88`). Yechim: burst boshida bir marta tekshirish yoki TP/SL ni haqiqiy ochilgan soniga moslash.
- **P4. `allowBackup="true"`** — maxfiy fayllar `noBackupFilesDir` da (yaxshi), lekin SharedPreferences zaxiralanadi. `false` qilish tavsiya.
- **P5. Token terminalda chiqariladi** — `update-private.sh`/`update-history.sh` yangi tokenni stdout’ga yozadi (scrollback/log). Yechim: faylga 0600 bilan yozish yoki QR ko‘rsatish.

---

## 5. Ijobiy tomonlar (saqlab qolish kerak)

- "Fail-closed" falsafasi: eskirgan kadr (`FRAME_MAX_AGE_MS`), aktiv/timeframe bir kadrda tasdiqlanmasa, lot o‘qilmasa — savdo yo‘q.
- Gateway: faqat `127.0.0.1` + Tailscale Serve (Funnel taqiqlangan), `hmac.compare_digest`, qat’iy JSON sxema (dublikat kalit, NaN rad), so‘rov/javob hajmi chegaralari, redirect’siz, proxy’siz OpenAI chaqiruvi, `store:false`.
- Token Android Keystore AES-GCM bilan shifrlangan, `noBackupFilesDir`, OpenAI kaliti telefonga tushmaydi.
- systemd hardening (`ProtectSystem=strict`, `NoNewPrivileges`, bo‘sh `CapabilityBoundingSet`).
- Look-ahead’dan himoya: dalil faqat yopilgan shamlarda, train/validation/holdout ajratilgan, tomon bo‘yicha alohida.
- Lot × buyurtma soni umumiy limit bilan cheklangan (`OrderBatchPolicy`, `RiskEngine.withinLot`).
- Generation/version tekshiruvlari bilan eski GPT javobi yangi holatga qo‘llanmaydi.

---

## 6. Tavsiya etilgan tuzatish tartibi (ChatGPT bilan hamkorlik uchun)

Har bir bosqich alohida PR, alohida test bilan. Kod o‘zgarishlari TT ikonkasiga va manifestdagi ikonka atributlariga tegmasligi shart.

1. **v9.13 — Xavfsizlik asosi (K1, Y5, Y6, P1)**
   - START oldidan hisobda begona pozitsiya yo‘qligini tekshirish; "Close all" xavfini UI’da ochiq ko‘rsatish.
   - Overlay rejim tugmasini robot ishlayotganda bloklash.
   - Release imzo + `allowBackup=false`.
   - `ToneGenerator` tuzatish.
   - Uzoq muddatli reja: MQL5 EA ijrosi + server SL/TP.
2. **v9.14 — Tarixiy shamlar (K4, O6)**
   - `BrokerHistoryClient.pull` ni ulash, `MT5_HISTORY` pick’ni chop etish, native shamlar bo‘yicha `GptScalpStrategy`.
   - Sampled shamlarni faqat tasdiqlash uchun ishlatish. Testlar: native + sampled moslik, eskirgan native rad etilishi.
3. **v9.15 — GPT byudjeti va REVIEW tezligi (K3, Y1, Y2, Y3, Y7, Y4)**
   - Side-aware snapshot/review, evidence-gated prefetch, vizual so‘rovlarni avtomatikdan chiqarish, backoff, `MAX_OUTPUT` oshirish, gateway log, clock-skew tolerantligi.
   - Testlar: `GptDecisionPolicy` tomon tekshiruvi; `enqueue` evidence yo‘q bo‘lsa so‘rov yubormasligi; gateway `-5 s` tolerantlik.
4. **v9.16 — Algoritm to‘g‘riligi (K2, O4, O5)**
   - Basket TP/SL’ni narx yo‘li bo‘yicha simulyatsiya qiluvchi backtest, breakEven gate, outlier filtri, Wilder RSI/ADX, yopilgan shamlar.
5. **v9.17 — OCR va unumdorlik (O1, O2, O3, O8)**
   - Simvolga xos kasr/spred jadvali, kalibrlash, OCR listener’ni fon oqimiga ko‘chirish, status poll kamaytirish.

---

## 7. Tekshiruv uchun aniq test g‘oyalari

- `GptAdvisorSessionTest`: GPT STRATEGY’da `gptEvidence == null` bo‘lsa 30 s siklida `enqueue` chaqirilmasligi.
- `GptDecisionPolicyTest`: BUY uchun olingan REVIEW SELL’ga ruxsat bermasligi.
- `VisionGuardTest`: `"1.0834"` (4 xona) EURUSD uchun rad etilishi; XAUUSD uchun 3% spred rad etilishi.
- `TurboEngine` outlier testi: bitta 3% sakrash `prices` ga qo‘shilmasligi.
- `gateway/test_advisor.py`: `observed_at_ms` 3 s kelajakda bo‘lsa qabul qilinishi; upstream xatoda slot qaytishi; `incomplete` javob log yozuvi.
- Backtest testi: bir shamda TP va SL ikkalasi tegsa SL hisoblanishi.

---

*Ushbu audit faqat statik kod o‘qish va gateway offline testlari asosida tayyorlandi. Real MT5/broker muhitida OCR aniqligi, GPT javob vaqti va to‘ldirish (fill) sifati o‘lchanmadi — yuqoridagi vaqt va son baholari kod parametrlaridan hisoblangan. Bu moliyaviy maslahat emas; real hisobda ishlatishdan oldin demo hisobda sinash tavsiya etiladi.*
