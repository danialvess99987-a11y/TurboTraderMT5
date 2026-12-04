# Accessibility window-selection review — 2026-12-01

Source reviewed: commit a2377ca5ae28c84766fa579e5831ea625daefd5b (Mt5AccessibilityService.kt). This is a static diff review, not a device test.

## Finding A — selection order (needs verification)
`findActiveAppRoot()` selects the first window whose root package matches MT5, rather than the topmost matching layer. If multiple MT5 windows are present (dialog/dropdown + main app), the chosen root may not correspond to the visible foreground interaction. Test with symbol picker, trade dialogs, and system overlay. Candidate fix: select the highest-layer valid MT5 window, with an explicit fallback for root ownership.

## Finding B — package inference (needs verification)
`looksLikeMt5ByVision` may override a non-MT5 package when generic chart elements or a few dropdown-like symbols are recognized. Verify against floating overlays, notifications, and other finance apps. Candidate fix: corroborate visual classification with trusted window/package provenance before enabling trade actions.

## Finding C — regression requirements
Record expected screen type and selected symbol for each test screenshot. Include light/dark themes, device font scaling, rotation, popup windows, and symbol dropdown. Fail closed on uncertain order destination, not on account type.

## Status
No application code changed, no APK built, no server deployment, no live orders. Findings require reproduction before patches.
