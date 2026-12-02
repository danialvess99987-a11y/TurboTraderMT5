# Fusion X8 — OANDA-only va ekran grafigini avtomatik moslash

Holat: ishlab chiqish, Android POCO C65 real qurilma sinovi hali yo'q.
Foydalanuvchi yangi talabni 2026-12-02 kuni TradingView Android qidiruv rasmi bilan aniqlashtirdi.

## 1. Rasm bo'yicha tasdiqlangan dalil
Qidiruv matni: `XAUU`. XAUUSD uchun ICE, Vantage, FOREXCOM, OANDA, Capital.com, FXCM va boshqa qatorlar ko'rinadi. `OANDA` manbali **XAUUSD** qatori mavjud. XAUUSDT.P (OKX/Bybit) boshqa aktivdir; uni XAUUSD bilan aralashtirish mumkin emas. Har bir qatordagi "+" belgisi watchlist'ga qo'shish bo'lishi mumkin; uni grafikni ochish tugmasi deb taxmin qilish mumkin emas.

Ushbu rasm faqat `OANDA:XAUUSD` qatorini tasdiqlaydi. Boshqa yetti aktivning OANDA'da borligi hali rasmdan tasdiqlanmaydi.

## 2. Majburiy source mapping
TradingView scanner `OANDA:<aniq-ticker>` manbasini talab qiladi. Qidiruvda `OANDA` va kerakli instrument bitta natija qatoriga tegishli ekanligi Accessibility orqali tekshiriladi. Qator topilmasa yoki natija noaniq bo'lsa, `OANDA_MISSING` / `AMBIGUOUS_ROWS` qaytadi — boshqa brokerga o'tilmaydi.

MT5 bitim brokeri boshqa bo'lishi mumkin. `OANDA:XAUUSD` grafiki va MT5 `XAUUSDm` instrumentini bir xil narx oqimi deb qabul qilish taqiqlanadi. Spread, bid/ask va order shartlari aynan MT5 brokeridan tekshiriladi.

Asosiy kod:
- `FusionTvOandaPolicy.kt`: OANDA full ticker, yagona qator va provider tasdiqlash
- `FusionTvOandaRowProbe.kt`: TradingView Accessibility daraxtida bir qator ichida provider+symbol bo'lishini read-only tekshirish; hech narsani bosmaydi
- `FusionScanSession.kt`: indikatorlarni qabul qilishdan oldin `OANDA:SYMBOL` chart proof talab qiladi
- `FusionTvOandaPolicyTest.kt`: ICE/FOREXCOM/Vantage va perpetual instrumentlarni rad etish

## 3. Grafik moslash — umumiy jarayon

1. Robot TradingView/MT5 chart oynasini, aktiv nomi va timeframe'ni tasdiqlaydi; TV'da OANDA source tasdiqlanadi.
2. Overlay'siz window screenshot oladi, haqiqiy chizma maydoni (plot rectangle) o'lchamlarini topadi.
3. Shamlar soni, oxirgi sham qayerdaligi, eng yuqori/past ko'rinadigan narx, price scale, indikatorlar oynasi to'siq qilayotganini tahlil qiladi.
4. TV'da price Auto o'chgan bo'lsa Auto'ni yoqishni taklif qiladi; vertikal kesilib qolsa price scale reset. MT5'da grafikka mos o'ziga xos scaling/zoom; TV boshqaruvini MT5 tugmasi bilan adashtirmaydi.
5. Shamlar ko'p bo'lib siqilgan bo'lsa gorizontal zoom-in; shamlar haddan tashqari kam bo'lsa zoom-out; oxirgi sham noto'g'ri joyda bo'lsa pan-to-latest.
6. Har bir sozlashdan keyin YANGI screenshot olinadi; natija avvalgi geometriya bilan solishtiriladi. Yaxshilanmasa bu seansda qayta-qayta ko'r-ko'rona gesture bajarilmaydi.
7. Qulay ko'rinish tasdiqlangandagina indikatorlar tahlili boshlanadi. Chart sozlanishi bitim ochish uchun ruxsat emas.

## 4. Chegaralar va kafolat bermaslik
`FusionChartFit.kt` hozircha matematik chizma o'lchovlariga tayanadigan planning modulidir. Grafikdagi shamlarni avtomatik aniqlovchi real image analyzer, haqiqiy Auto/Reset UI bosish adapteri va POCO C65'dagi sinov hali alohida bajarilishi kerak. Chart Auto (TradingView) rasmiy yordamida bor; mobil build'dagi joylashuvi UI versiyasiga qarab farq qilishi mumkin. MT5 Android pinch/zoom rasmiy hujjatda bor.

## 5. P0 device test kriteriylari
- Search `XAUU`: faqat OANDA XAUUSD row select; ICE, Vantage, Forexcom yo'q.
- OANDA'da yo'q aktiv: boshqa source'ga silent fallback = 0.
- TV va MT5 chartlarida portrait/landscape, klaviatura, popup, indikator pane, chart shift, narx shkala, overlay to'siqlari.
- Noto'g'ri/OANDA aniqlanmagan chartda order = 0.
- Aniq ruxsat berilmagan account/demo/real/lot/daily limit sozlamalarini o'zgartirish = 0.

## 6. Qat'iy loyiha siyosati
Demo/realga qarab maxfiy bloklar, yashirin kunlik kvota va foydalanuvchiga ko'rinmaydigan lot yoki trading cheklovlari qo'shilmaydi. Brokerning haqiqiy talablari, foydalanuvchi tanlagan risk nazorati, manba aniqligi va order dubllarini oldini olish texnik himoya bo'lib qoladi.
