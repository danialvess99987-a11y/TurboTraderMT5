package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionNavigationBrainTest {
    private fun s(
        app: FusionApp,
        screen: FusionScreen,
        at: Long,
        confirmed: Boolean = true,
        symbol: String? = null
    ) = FusionState(
        reading = FusionReading(app, screen, if (confirmed) 90 else 60, "fixture", symbol),
        confirmed = confirmed, observedAtMs = at, consecutiveMatches = if (confirmed) 2 else 1
    )

    private val tv = FusionApp.TRADING_VIEW
    private val mt5 = FusionApp.META_TRADER_5

    @Test fun requiresExplicitGoalBeforeSuggestingAction() {
        val b = FusionNavigationBrain()
        assertEquals(FusionNavigationStatus.BLOCKED, b.next(s(tv, FusionScreen.CHART, 100), 120).status)
    }

    @Test fun twoStepSymbolSearchRequiresPostActionVerification() {
        val b = FusionNavigationBrain()
        assertTrue(b.request(FusionNavigationGoal.TV_SYMBOL_SEARCH))
        val step1 = b.next(s(tv, FusionScreen.CHART, 1_000), 1_000)
        assertEquals(FusionNavigationStatus.READY, step1.status)
        assertEquals(FusionNavigationAction.OPEN_WATCHLIST, step1.command!!.action)
        assertTrue(b.acknowledgeDispatched(step1.command.id, 1_030))
        assertEquals(
            FusionNavigationStatus.WAITING_FOR_TRANSITION,
            b.next(s(tv, FusionScreen.CHART, 1_020), 1_100).status
        )
        val step2 = b.next(s(tv, FusionScreen.WATCHLIST, 1_330), 1_340)
        assertEquals(FusionNavigationStatus.READY, step2.status)
        assertEquals(FusionNavigationAction.OPEN_SYMBOL_SEARCH, step2.command!!.action)
        assertNotEquals(step1.command.id, step2.command.id)
        assertTrue(b.acknowledgeDispatched(step2.command.id, 1_350))
        assertEquals(
            FusionNavigationStatus.ARRIVED,
            b.next(s(tv, FusionScreen.SYMBOL_SEARCH, 1_700), 1_710).status
        )
        assertNull(b.activeGoal)
    }

    @Test fun neverRetriesUnacknowledgedActionByGeneratingNewId() {
        val b = FusionNavigationBrain()
        assertTrue(b.request(FusionNavigationGoal.TV_INDICATORS))
        val first = b.next(s(tv, FusionScreen.CHART, 1_000), 1_000)
        val second = b.next(s(tv, FusionScreen.CHART, 1_150), 1_160)
        assertEquals(first.command!!.id, second.command!!.id)
    }

    @Test fun timeoutCancelsWithoutRepeatingGesture() {
        val b = FusionNavigationBrain(transitionTimeoutMs = 1_000)
        b.request(FusionNavigationGoal.TV_INDICATORS)
        val c = b.next(s(tv, FusionScreen.CHART, 1_000), 1_000).command!!
        b.acknowledgeDispatched(c.id, 1_100)
        val timedOut = b.next(s(tv, FusionScreen.CHART, 2_150), 2_150)
        assertEquals(FusionNavigationStatus.BLOCKED, timedOut.status)
        assertEquals("transition-timeout-no-auto-repeat", timedOut.reason)
        assertNull(b.activeGoal)
        assertEquals(FusionNavigationStatus.BLOCKED, b.next(s(tv, FusionScreen.CHART, 2_200), 2_200).status)
    }

    @Test fun orderTicketCannotBeNavigatedBlindly() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.MT5_POSITIONS)
        val d = b.next(s(mt5, FusionScreen.ORDER_TICKET, 1_000), 1_000)
        assertEquals(FusionNavigationStatus.BLOCKED, d.status)
        assertEquals("sensitive-or-ad-dialog", d.reason)
    }

    @Test fun adDialogNeverTriggersClick() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.TV_WATCHLIST)
        val d = b.next(s(tv, FusionScreen.AD_DIALOG, 1_000), 1_000)
        assertEquals(FusionNavigationStatus.BLOCKED, d.status)
        assertNull(d.command)
    }

    @Test fun unconfirmedOrOldSnapshotDoesNotAuthorizeGesture() {
        val b = FusionNavigationBrain(maxObservationAgeMs = 1_000)
        b.request(FusionNavigationGoal.TV_WATCHLIST)
        assertEquals(
            FusionNavigationStatus.WAITING_FOR_SCREEN,
            b.next(s(tv, FusionScreen.CHART, 1_000, confirmed = false), 1_100).status
        )
        assertEquals(
            FusionNavigationStatus.WAITING_FOR_SCREEN,
            b.next(s(tv, FusionScreen.CHART, 1_000), 2_500).status
        )
    }

    @Test fun wrongAppGoalIsBlocked() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.TV_INDICATORS)
        assertEquals(
            "goal-app-not-foreground",
            b.next(s(mt5, FusionScreen.CHART, 1_000), 1_100).reason
        )
    }

    @Test fun wrongAppDuringTransitionInvalidatesPendingAction() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.TV_INDICATORS)
        val c = b.next(s(tv, FusionScreen.CHART, 1_000), 1_000).command!!
        b.acknowledgeDispatched(c.id, 1_050)
        val d = b.next(s(mt5, FusionScreen.CHART, 1_400), 1_400)
        assertEquals(FusionNavigationStatus.BLOCKED, d.status)
        assertNull(b.activeGoal)
    }

    @Test fun stalePreClickDestinationCannotConfirmAction() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.MT5_POSITIONS)
        val cmd = b.next(s(mt5, FusionScreen.CHART, 1_000), 1_000).command!!
        b.acknowledgeDispatched(cmd.id, 1_050)
        val stale = b.next(s(mt5, FusionScreen.POSITIONS, 1_020), 1_100)
        assertEquals(FusionNavigationStatus.WAITING_FOR_TRANSITION, stale.status)
        assertEquals(
            FusionNavigationStatus.ARRIVED,
            b.next(s(mt5, FusionScreen.POSITIONS, 1_200), 1_240).status
        )
    }

    @Test fun rejectDispatchRequiresSameCommandId() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.TV_INDICATORS)
        val cmd = b.next(s(tv, FusionScreen.CHART, 1_000), 1_000).command!!
        assertFalse(b.rejectDispatch(cmd.id + 1))
        assertTrue(b.rejectDispatch(cmd.id))
        assertNull(b.activeGoal)
    }

    @Test fun onlyReadOnlyNavigationActionsAreAllowed() {
        val actions = FusionNavigationAction.values().map { it.name }
        assertTrue(actions.none { it.contains("BUY") || it.contains("SELL") ||
            it.contains("EXECUTE") || it.contains("ORDER") ||
            it.contains("DEMO") || it.contains("REAL") })
    }

    @Test fun demoAndRealAccountHaveIdenticalNavigationPath() {
        for (account in listOf("Demo", "Real")) {
            val b = FusionNavigationBrain()
            b.request(FusionNavigationGoal.MT5_POSITIONS)
            val state = FusionScreenClassifier.classify(
                FusionEvidence("net.metaquotes.metatrader5", listOf("XAUUSD", "M5", account))
            )
            assertEquals(FusionScreen.CHART, state.screen)
            val action = b.next(
                FusionState(state, true, 1_000, 2), 1_100
            )
            assertEquals(FusionNavigationAction.OPEN_POSITIONS_TAB, action.command!!.action)
        }
    }

    @Test fun userCannotOverrideInFlightGoalWithoutCancellation() {
        val b = FusionNavigationBrain()
        assertTrue(b.request(FusionNavigationGoal.TV_INDICATORS))
        assertFalse(b.request(FusionNavigationGoal.MT5_POSITIONS))
        assertEquals(FusionNavigationGoal.TV_INDICATORS, b.activeGoal)
        b.cancel()
        assertTrue(b.request(FusionNavigationGoal.MT5_POSITIONS))
    }

    @Test fun identicalDestinationArrivesWithoutAnyClick() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.TV_WATCHLIST)
        val d = b.next(s(tv, FusionScreen.WATCHLIST, 2_000), 2_000)
        assertEquals(FusionNavigationStatus.ARRIVED, d.status)
        assertNull(d.command)
    }

    @Test fun forgedNavigationCommandWithValidIdIsRejected() {
        val b = FusionNavigationBrain()
        b.request(FusionNavigationGoal.TV_WATCHLIST)
        val original = b.next(s(tv, FusionScreen.CHART, 1_000), 1_000).command!!
        assertTrue(b.isCurrentProposal(original))
        assertFalse(b.isCurrentProposal(
            original.copy(action = FusionNavigationAction.OPEN_POSITIONS_TAB)
        ))
        assertFalse(b.isCurrentProposal(
            original.copy(expectedScreen = FusionScreen.ORDER_TICKET)
        ))
    }
}
