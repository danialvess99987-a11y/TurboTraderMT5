package com.turbotrader.app

/**
 * Deterministic, read-only navigation brain.
 *
 * Plans ONLY harmless navigation between already-recognized screens. It never
 * decides Buy/Sell, changes a trading account, opens an order, sets a lot,
 * bypasses permission dialogs, or imposes demo/real or daily trade quotas.
 *
 * An executor must acknowledge dispatch exactly once. After a tap, this brain
 * requires a fresh confirmed destination before allowing a subsequent step.
 * A timeout NEVER authorizes an automatic repeat tap.
 */
internal enum class FusionNavigationGoal(
    val app: FusionApp,
    val destination: FusionScreen
) {
    TV_WATCHLIST(FusionApp.TRADING_VIEW, FusionScreen.WATCHLIST),
    TV_SYMBOL_SEARCH(FusionApp.TRADING_VIEW, FusionScreen.SYMBOL_SEARCH),
    TV_INDICATORS(FusionApp.TRADING_VIEW, FusionScreen.INDICATORS),
    TV_CHART(FusionApp.TRADING_VIEW, FusionScreen.CHART),
    MT5_QUOTES(FusionApp.META_TRADER_5, FusionScreen.QUOTES),
    MT5_POSITIONS(FusionApp.META_TRADER_5, FusionScreen.POSITIONS),
    MT5_CHART(FusionApp.META_TRADER_5, FusionScreen.CHART)
}

/** No BUY, SELL, ORDER_TICKET, or security-dialog action exists in this enum. */
internal enum class FusionNavigationAction {
    OPEN_WATCHLIST,
    OPEN_SYMBOL_SEARCH,
    OPEN_INDICATORS,
    OPEN_CHART_TAB,
    OPEN_QUOTES_TAB,
    OPEN_POSITIONS_TAB,
    NAVIGATE_UP
}

internal enum class FusionNavigationStatus {
    READY, WAITING_FOR_SCREEN, WAITING_FOR_TRANSITION, ARRIVED, BLOCKED
}

internal data class FusionNavigationCommand(
    val id: Long,
    val goal: FusionNavigationGoal,
    val app: FusionApp,
    val sourceScreen: FusionScreen,
    val action: FusionNavigationAction,
    val expectedScreen: FusionScreen,
    val createdAtMs: Long
)

internal data class FusionNavigationResult(
    val status: FusionNavigationStatus,
    val reason: String,
    val command: FusionNavigationCommand? = null
)

internal class FusionNavigationBrain(
    private val maxObservationAgeMs: Long = 1_200L,
    private val transitionTimeoutMs: Long = 5_000L
) {
    init {
        require(maxObservationAgeMs > 0)
        require(transitionTimeoutMs > 0)
    }

    private data class Pending(
        val command: FusionNavigationCommand,
        val sentAtMs: Long
    )

    private var goal: FusionNavigationGoal? = null
    private var proposed: FusionNavigationCommand? = null
    private var pending: Pending? = null
    private var commandSequence = 0L

    val activeGoal: FusionNavigationGoal? get() = goal

    /** Executor must reject any stale, cancelled or fabricated command ID. */
    fun isCurrentProposal(command: FusionNavigationCommand): Boolean =
        proposed == command && goal == proposed?.goal && pending == null

    /** Explicit goal, not an automatic consequence of a trading signal. */
    fun request(newGoal: FusionNavigationGoal): Boolean {
        if (goal != null) return false
        goal = newGoal
        proposed = null
        pending = null
        return true
    }

    /** Cancel is idempotent and invalidates all previous command IDs. */
    fun cancel() {
        goal = null
        proposed = null
        pending = null
    }

    /**
     * Called by the executor ONLY after a confirmed, unique semantic control
     * has actually been activated. This is never called speculatively.
     */
    fun acknowledgeDispatched(commandId: Long, atMs: Long): Boolean {
        val c = proposed ?: return false
        if (goal != c.goal || c.id != commandId || atMs < c.createdAtMs) return false
        proposed = null
        pending = Pending(c, atMs)
        return true
    }

    /** Failed/no-such-target click means NO ACTION, not retry another coordinate. */
    fun rejectDispatch(commandId: Long): Boolean {
        if (proposed?.id != commandId) return false
        cancel()
        return true
    }

    fun next(state: FusionState, nowMs: Long): FusionNavigationResult {
        val currentGoal = goal ?: return blocked("no-active-goal")
        val reading = state.reading
        val fresh = state.observedAtMs >= 0L &&
            nowMs >= state.observedAtMs &&
            nowMs - state.observedAtMs <= maxObservationAgeMs

        val inFlight = pending
        if (inFlight != null) {
            val command = inFlight.command
            if (nowMs < inFlight.sentAtMs) return blockedAndCancel("clock-reversed")
            if (reading.app != FusionApp.UNKNOWN && reading.app != command.app &&
                fresh && state.confirmed) {
                return blockedAndCancel("unexpected-foreground-app")
            }
            // DO NOT reuse an old pre-dispatch snapshot as a post-tap success.
            val verifiedDestination = fresh && state.confirmed &&
                state.observedAtMs > inFlight.sentAtMs &&
                reading.app == command.app &&
                reading.screen == command.expectedScreen
            if (verifiedDestination) {
                pending = null
                if (reading.screen == currentGoal.destination) {
                    cancel()
                    return FusionNavigationResult(FusionNavigationStatus.ARRIVED, "destination-confirmed")
                }
                // A multi-step navigation requires a *new* next() to issue
                // the subsequent command, still using the confirmed UI state.
                return planFromConfirmed(currentGoal, state, nowMs)
            }
            if (nowMs - inFlight.sentAtMs >= transitionTimeoutMs) {
                return blockedAndCancel("transition-timeout-no-auto-repeat")
            }
            return FusionNavigationResult(FusionNavigationStatus.WAITING_FOR_TRANSITION, "verify-after-action")
        }

        if (!fresh || !state.confirmed || reading.screen == FusionScreen.UNKNOWN ||
            reading.confidence < 80) {
            proposed = null
            return FusionNavigationResult(FusionNavigationStatus.WAITING_FOR_SCREEN, "screen-not-verified")
        }
        if (reading.app != currentGoal.app) {
            return blockedAndCancel("goal-app-not-foreground")
        }
        if (reading.screen == FusionScreen.AD_DIALOG ||
            reading.screen == FusionScreen.ORDER_TICKET) {
            return blockedAndCancel("sensitive-or-ad-dialog")
        }
        if (reading.screen == currentGoal.destination) {
            cancel()
            return FusionNavigationResult(FusionNavigationStatus.ARRIVED, "destination-already-open")
        }
        return planFromConfirmed(currentGoal, state, nowMs)
    }

    private fun planFromConfirmed(
        currentGoal: FusionNavigationGoal,
        state: FusionState,
        nowMs: Long
    ): FusionNavigationResult {
        val from = state.reading.screen
        val step = route(currentGoal, from) ?: return blockedAndCancel("no-verified-route")
        val existing = proposed
        if (existing != null && existing.sourceScreen == from &&
            existing.action == step.first && existing.expectedScreen == step.second) {
            return FusionNavigationResult(FusionNavigationStatus.READY, "semantic-action-ready", existing)
        }
        val cmd = FusionNavigationCommand(
            id = ++commandSequence,
            goal = currentGoal,
            app = currentGoal.app,
            sourceScreen = from,
            action = step.first,
            expectedScreen = step.second,
            createdAtMs = nowMs
        )
        proposed = cmd
        return FusionNavigationResult(FusionNavigationStatus.READY, "semantic-action-ready", cmd)
    }

    private fun route(
        goal: FusionNavigationGoal,
        from: FusionScreen
    ): Pair<FusionNavigationAction, FusionScreen>? = when (goal) {
        FusionNavigationGoal.TV_WATCHLIST ->
            when (from) {
                FusionScreen.CHART -> FusionNavigationAction.OPEN_WATCHLIST to FusionScreen.WATCHLIST
                FusionScreen.SYMBOL_SEARCH -> FusionNavigationAction.NAVIGATE_UP to FusionScreen.WATCHLIST
                else -> null
            }
        FusionNavigationGoal.TV_SYMBOL_SEARCH ->
            when (from) {
                FusionScreen.CHART -> FusionNavigationAction.OPEN_WATCHLIST to FusionScreen.WATCHLIST
                FusionScreen.WATCHLIST -> FusionNavigationAction.OPEN_SYMBOL_SEARCH to FusionScreen.SYMBOL_SEARCH
                else -> null
            }
        FusionNavigationGoal.TV_INDICATORS ->
            when (from) {
                FusionScreen.CHART -> FusionNavigationAction.OPEN_INDICATORS to FusionScreen.INDICATORS
                else -> null
            }
        FusionNavigationGoal.TV_CHART ->
            when (from) {
                FusionScreen.INDICATORS, FusionScreen.SETTINGS ->
                    FusionNavigationAction.NAVIGATE_UP to FusionScreen.CHART
                else -> null
            }
        FusionNavigationGoal.MT5_QUOTES ->
            when (from) {
                FusionScreen.CHART, FusionScreen.POSITIONS ->
                    FusionNavigationAction.OPEN_QUOTES_TAB to FusionScreen.QUOTES
                else -> null
            }
        FusionNavigationGoal.MT5_POSITIONS ->
            when (from) {
                FusionScreen.CHART, FusionScreen.QUOTES ->
                    FusionNavigationAction.OPEN_POSITIONS_TAB to FusionScreen.POSITIONS
                else -> null
            }
        FusionNavigationGoal.MT5_CHART ->
            when (from) {
                FusionScreen.POSITIONS, FusionScreen.QUOTES ->
                    FusionNavigationAction.OPEN_CHART_TAB to FusionScreen.CHART
                else -> null
            }
    }

    private fun blocked(reason: String) =
        FusionNavigationResult(FusionNavigationStatus.BLOCKED, reason)

    private fun blockedAndCancel(reason: String): FusionNavigationResult {
        cancel()
        return blocked(reason)
    }
}
