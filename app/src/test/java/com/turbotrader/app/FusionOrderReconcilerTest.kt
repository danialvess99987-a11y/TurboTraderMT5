package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionOrderReconcilerTest {
    private fun intent(id: String = "intent-1", vol: Double = 0.07) =
        FusionOrderIntent(id, "XAUUSDm", FusionTradeSide.BUY, vol, 1_000)
    private fun receipt(
        link: String? = "intent-1", ticket: String = "broker-123",
        volume: Double = 0.07, rejected: Boolean = false
    ) = FusionBrokerReceipt(link, ticket, "XAUUSDm", FusionTradeSide.BUY,
        volume, 1_500, rejected)

    @Test fun preparedIntentDoesNotCountAsOrder() {
        val l = FusionOrderReconciler()
        assertTrue(l.register(intent()))
        assertEquals(FusionOrderPhase.PREPARED, l.get("intent-1")!!.phase)
        assertNull(l.get("intent-1")!!.confirmedBrokerTicket)
    }

    @Test fun duplicateIntentCannotBeRegisteredOrSubmittedTwice() {
        val l = FusionOrderReconciler()
        assertTrue(l.register(intent()))
        assertFalse(l.register(intent()))
        assertTrue(l.beginSubmission("intent-1", 1_050))
        assertFalse(l.beginSubmission("intent-1", 1_100))
    }

    @Test fun successfulGestureDoesNotConfirmBrokerOrder() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        assertTrue(l.noteGestureResult("intent-1", true))
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED, l.get("intent-1")!!.phase)
    }

    @Test fun gestureFailureIsUnresolvedNotSafeToRepeat() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        l.noteGestureResult("intent-1", false)
        assertEquals(FusionOrderPhase.UNRESOLVED, l.get("intent-1")!!.phase)
        assertFalse(l.beginSubmission("intent-1", 1_100))
    }

    @Test fun timeoutNeverAuthorizesSecondAttempt() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        assertTrue(l.markTimeout("intent-1"))
        assertFalse(l.beginSubmission("intent-1", 1_200))
        assertEquals(FusionOrderPhase.UNRESOLVED, l.get("intent-1")!!.phase)
    }

    @Test fun matchingSymbolAndVolumeAloneCannotConfirmManualTrade() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        val result = l.reconcile("intent-1", receipt(link = null))!!
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED, result.phase)
    }

    @Test fun correlatedReceiptConfirmsExactlyOnce() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        assertEquals(FusionOrderPhase.BROKER_CONFIRMED,
            l.reconcile("intent-1", receipt())!!.phase)
        assertEquals("broker-123", l.get("intent-1")!!.confirmedBrokerTicket)
        assertFalse(l.beginSubmission("intent-1", 2_000))
    }

    @Test fun correlatedReceiptStillWorksAfterUncertainTimeout() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        l.markTimeout("intent-1")
        assertEquals(FusionOrderPhase.BROKER_CONFIRMED,
            l.reconcile("intent-1", receipt())!!.phase)
    }

    @Test fun mismatchedBrokerSideCannotConfirm() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        val wrong = receipt().copy(side = FusionTradeSide.SELL)
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED,
            l.reconcile("intent-1", wrong)!!.phase)
    }

    @Test fun mismatchedVolumeAndPartialFillCannotConfirmFullOrder() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED,
            l.reconcile("intent-1", receipt(volume = 0.03))!!.phase)
    }

    @Test fun brokerRejectMustBeExplicitlyCorrelated() {
        val l = FusionOrderReconciler()
        l.register(intent())
        l.beginSubmission("intent-1", 1_050)
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED,
            l.reconcile("intent-1", receipt(link = null, volume = 0.0, rejected = true))!!.phase)
        assertEquals(FusionOrderPhase.BROKER_REJECTED,
            l.reconcile("intent-1", receipt(volume = 0.0, rejected = true))!!.phase)
    }

    @Test fun orderReceiptTicketMustNotBeAssignedToTwoIntents() {
        val l = FusionOrderReconciler()
        l.register(intent("intent-1"))
        l.register(intent("intent-2"))
        l.beginSubmission("intent-1", 1_050)
        l.beginSubmission("intent-2", 1_060)
        l.reconcile("intent-1", receipt())
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED,
            l.reconcile("intent-2", receipt(link="intent-2"))!!.phase)
    }

    @Test fun rejectedOrderTicketCannotConfirmADifferentIntent() {
        val ledger = FusionOrderReconciler()
        assertTrue(ledger.register(intent("intent-1")))
        assertTrue(ledger.register(intent("intent-2")))
        assertTrue(ledger.beginSubmission("intent-1", 1_050))
        assertTrue(ledger.beginSubmission("intent-2", 1_060))
        val rejection = ledger.reconcile("intent-1", receipt(volume = 0.0, rejected = true))
        assertEquals(FusionOrderPhase.BROKER_REJECTED, rejection?.phase)
        assertEquals("broker-123", rejection?.confirmedBrokerTicket)
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED,
            ledger.reconcile("intent-2", receipt(link = "intent-2"))?.phase)
    }

    @Test fun filledOrderTicketCannotRejectADifferentIntent() {
        val ledger = FusionOrderReconciler()
        assertTrue(ledger.register(intent("intent-1")))
        assertTrue(ledger.register(intent("intent-2")))
        assertTrue(ledger.beginSubmission("intent-1", 1_050))
        assertTrue(ledger.beginSubmission("intent-2", 1_060))
        assertEquals(FusionOrderPhase.BROKER_CONFIRMED, ledger.reconcile("intent-1", receipt())?.phase)
        assertEquals(FusionOrderPhase.SUBMITTING_UNVERIFIED, ledger.reconcile(
            "intent-2", receipt(link = "intent-2", volume = 0.0, rejected = true))?.phase)
    }

    @Test fun invalidVolumeCannotBeRegisteredButArbitraryPositiveLotCan() {
        val l = FusionOrderReconciler()
        assertFalse(l.register(intent("nan", Double.NaN)))
        assertFalse(l.register(intent("zero", 0.0)))
        assertTrue(l.register(intent("user-chosen", 3.14)))
    }

    @Test fun noDailyTradeQuotaOrDemoRealGate() {
        val l = FusionOrderReconciler()
        for (i in 1..100) {
            assertTrue(l.register(intent("intent-$i")))
        }
        assertEquals(100, l.all().size)
    }
}
