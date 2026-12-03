package com.turbotrader.app

import kotlin.math.abs

/**
 * Pure order-intent ledger prototype. It never clicks or submits an order.
 * In particular, a successful Android gesture does NOT mean broker execution.
 *
 * Before real order execution, store ledger transitions durably (encrypted
 * local journal) and implement a verifiable MT5 ticket-to-intent correlation
 * adapter. In-memory ledger alone is not restart-safe or production-ready.
 *
 * No DEMO/REAL account checks, daily trade quotas or hidden lot caps.
 */
internal enum class FusionOrderPhase {
    PREPARED, SUBMITTING_UNVERIFIED, UNRESOLVED,
    BROKER_CONFIRMED, BROKER_REJECTED
}
internal data class FusionOrderIntent(
    val clientIntentId: String,
    val brokerSymbol: String,
    val side: FusionTradeSide,
    val volume: Double,
    val createdAtMs: Long
)
internal data class FusionBrokerReceipt(
    /** Set only when UI/history adapter can reliably correlate this receipt. */
    val linkedClientIntentId: String?,
    val brokerOrderTicket: String,
    val brokerSymbol: String,
    val side: FusionTradeSide,
    val filledVolume: Double,
    val executedAtMs: Long,
    val explicitlyRejected: Boolean = false
)
internal data class FusionOrderLedgerEntry(
    val intent: FusionOrderIntent,
    val phase: FusionOrderPhase,
    val submittedAtMs: Long? = null,
    val confirmedBrokerTicket: String? = null,
    val explanation: String
)

internal class FusionOrderReconciler {
    private val entries = LinkedHashMap<String, FusionOrderLedgerEntry>()

    fun get(id: String): FusionOrderLedgerEntry? = entries[id]
    fun all(): List<FusionOrderLedgerEntry> = entries.values.toList()

    fun register(intent: FusionOrderIntent): Boolean {
        if (intent.clientIntentId.isBlank() || intent.clientIntentId in entries) return false
        if (intent.brokerSymbol.isBlank() || intent.side == FusionTradeSide.NONE ||
            !intent.volume.isFinite() || intent.volume <= 0.0 ||
            intent.createdAtMs < 0L) return false
        entries[intent.clientIntentId] = FusionOrderLedgerEntry(
            intent, FusionOrderPhase.PREPARED, explanation = "intent-registered-not-sent"
        )
        return true
    }

    /**
     * Reserve BEFORE issuing an MT5 UI gesture. Returning false prohibits
     * subsequent attempts for the same intent ID.
     */
    fun beginSubmission(id: String, atMs: Long): Boolean {
        val current = entries[id] ?: return false
        if (current.phase != FusionOrderPhase.PREPARED ||
            atMs < current.intent.createdAtMs) return false
        entries[id] = current.copy(
            phase = FusionOrderPhase.SUBMITTING_UNVERIFIED,
            submittedAtMs = atMs,
            explanation = "intent-reserved-gesture-not-broker-proof"
        )
        return true
    }

    /**
     * Android Accessibility gesture dispatch is not order confirmation.
     * Even when the gesture callback is successful, await broker receipt.
     */
    fun noteGestureResult(id: String, gestureDispatched: Boolean): Boolean {
        val c = entries[id] ?: return false
        if (c.phase != FusionOrderPhase.SUBMITTING_UNVERIFIED) return false
        if (!gestureDispatched) {
            entries[id] = c.copy(
                phase = FusionOrderPhase.UNRESOLVED,
                explanation = "gesture-failed-or-ambiguous-reconcile-before-new-intent"
            )
        }
        return true
    }

    fun markTimeout(id: String): Boolean {
        val c = entries[id] ?: return false
        if (c.phase != FusionOrderPhase.SUBMITTING_UNVERIFIED) return false
        entries[id] = c.copy(
            phase = FusionOrderPhase.UNRESOLVED,
            explanation = "broker-result-not-confirmed-never-auto-resubmit"
        )
        return true
    }

    fun reconcile(id: String, receipt: FusionBrokerReceipt): FusionOrderLedgerEntry? {
        val current = entries[id] ?: return null
        if (current.phase !in setOf(FusionOrderPhase.SUBMITTING_UNVERIFIED,
                FusionOrderPhase.UNRESOLVED)) return current
        val submitted = current.submittedAtMs ?: return current

        // Do NOT infer a new position solely from matching symbol+volume.
        // A manual trade could have identical values.
        if (receipt.linkedClientIntentId != id ||
            receipt.brokerOrderTicket.isBlank() ||
            receipt.brokerSymbol != current.intent.brokerSymbol ||
            receipt.side != current.intent.side ||
            receipt.executedAtMs < submitted ||
            !receipt.filledVolume.isFinite()) return current

        val ticketOwnedByAnotherIntent = entries.values.any {
            it.intent.clientIntentId != id &&
                it.confirmedBrokerTicket == receipt.brokerOrderTicket
        }
        if (ticketOwnedByAnotherIntent) return current

        if (receipt.explicitlyRejected) {
            if (receipt.filledVolume != 0.0) return current
            val done = current.copy(
                phase = FusionOrderPhase.BROKER_REJECTED,
                confirmedBrokerTicket = receipt.brokerOrderTicket,
                explanation = "broker-rejection-correlated"
            )
            entries[id] = done
            return done
        }

        if (receipt.filledVolume <= 0.0 ||
            abs(receipt.filledVolume - current.intent.volume) > VOLUME_EPSILON)
            return current // partial fills require separate ledger treatment

        val done = current.copy(
            phase = FusionOrderPhase.BROKER_CONFIRMED,
            confirmedBrokerTicket = receipt.brokerOrderTicket,
            explanation = "correlated-broker-ticket-confirmed"
        )
        entries[id] = done
        return done
    }

    companion object {
        // Floating point equality tolerance only, NOT a lot-size quota.
        private const val VOLUME_EPSILON = 1e-7
    }
}
