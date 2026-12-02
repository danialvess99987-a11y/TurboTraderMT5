# TurboTrader Fusion X8 — ishlab chiqish holati

Sana: 2026-12-02. Bu hujjat faqat GitHub kodida mavjud va CI'da tekshiriladigan ishlarni qayd etadi. **Yakuniy Android savdo roboti tayyor emas.**

## Qat'iy foydalanuvchi siyosati

- Hech qanday DEMO/REAL hisobga qarab sun'iy blok qo'ymaslik.
- Yashirin kunlik bitim soni, lot/aktiv/account kvotasi, maxfiy cooldown yoki kill-switch kiritmaslik.
- Foydalanuvchi roziligisiz strategiya va risk sozlamalarini o'zgartirmaslik.
- Brokerning haqiqiy qoidalari, foydalanuvchi tanlagan risk chegaralari, yangiligi tekshirilmagan ma'lumotni rad etish va bir orderni ikki marta yubormaslik nazorati saqlanadi.

## Amalda yozilgan modullar

| Modul | Bor kod | Nima yetishmayapti |
|---|---|---|
| Accessibility observer / ekran klassifikatori | FusionScreenClassifier, FusionAccessibilityObserver | Haqiqiy POCO C65 ekran fixture'lari, event storm benchmark |
| Semantic navigator | FusionNavigationBrain, FusionSemanticControl, FusionSemanticNavigationExecutor | Ekran boshqaruvini xavfsiz aktivlashtirish, qurilmadagi aniq tugma xaritasi |
| Suzuvchi oynasiz ko'rish | FusionWindowCapture, FusionWindowCoordinates | Window screenshot/OCR pipeline va koordinata kalibrovkasi |
| 8 aktivni solishtirish | FusionMarketRanking | Ruxsatli va ishonchli real vaqt ma'lumotlari bilan tasdiqlangan adapter |
| Skanerlash sessiyasi | FusionScanSession, FusionScanAssembler | TradingView ichida aktiv/timeframe tanlash, indikatorni jonli olish |
| MT5 order tasdiqlash | FusionOrderReconciler | Android order UI adapter, broker ticket/deal receiptni moslashtirish, restart-safe local journal |

## Loyiha PR ketma-ketligi (hammasi draft)

- #6 — Android Accessibility observation
- #8 — Claude P0 observation fixes
- #9 — verified navigation planning
- #11 — window-only screenshot + geometry
- #14 — Claude P0 navigation bug fixes
- #15 — M1/M5/M15 ranking
- #16 — MT5 order intent ledger
- #17 — 8 aktiv x 3 timeframe scan session va quote assembler

PR'lar **main'ga merge qilinmagan**. Har biri oldingi feature branch'ga bog'langan. Barcha PR'larni avtomatik merge qilish taqiqlanadi; oldin alohida test va code review kerak.

## Hali bajarilmagan end-to-end sinov

1. TradingView ilovasini Android Accessibility orqali ochib aynan 8 ta aktivni haqiqatda aylanib ko'rish.
2. Reklama, modal, qotish, internet uzilishi, turli tillar va orientatsiyadan ishonchli tiklanish.
3. M1/M5/M15 indikatorlarni broker narxlaridan ajratilgan manba bilan aslida o'qib olish; soxta narx yaratmaslik.
4. MT5 bilan mutlaqo mos broker symbol, volume, lot qiymati va buy/sell side'ni tekshirish.
5. Bir pozitsiyani ikki marta ochib yubormasdan, brokerning haqiqiy ticket/deal natijasini tasdiqlash.
6. Android ilova yopilgach yoki telefon qayta yoqilgach ham order intent jurnalini tiklash.
7. Legacy moduldagi foydalanuvchiga aytilmagan avtomatik aktiv cooldown va majburiy X3 takroriy bosish muammolarini foydalanuvchi nazorat qiladigan sozlama va broker-result nazorati bilan almashtirish.
8. Foydalanuvchining POCO C65 Android 15 qurilmasida ko'p soatlik real UI stress sinovlari; avval xavfsiz sinov muhiti.

## Qabul qilish mezonlari

- Noma'lum ekranda trading action = yo'q.
- Ko'rinmaydigan yoki bir nechta bir xil tugma aniqlansa click = yo'q.
- Bir nav action bosilgach, natija tasdiqlanmay turib takror bosish = yo'q.
- Demo va real interfeyslar uchun bir xil navigation code path.
- Narx yoki indikator eskirgan/yetishmaydigan bo'lsa natija "ma'lumot yo'q", o'ylab topilgan signal emas.
- Android UI tap broker deal deb hisoblanmaydi.
- GitHub CI, Claude audit, device e2e test natijalari mavjud bo'lmaguncha "100% tayyor" deb e'lon qilinmaydi.

**Muhim:** Ushbu loyiha hali haqiqiy orderlar bilan avtomatik savdo qilish huquqini beradigan tayyor release emas. Kodni foydalanuvchi ruxsatisiz asosiy ilovaga almashtirmang.
