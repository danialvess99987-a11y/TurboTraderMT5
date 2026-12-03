package com.turbotrader.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FusionStartRoutingTest {
    @Test fun idleStartRoutesToTradingView() {
        assertEquals(FusionStartRouting.Action.START_OANDA,
            FusionStartRouting.action(true,false,false,false))
    }

    @Test fun existingTradingOrPreflightStopsBeforeChangingApps() {
        assertEquals(FusionStartRouting.Action.STOP_TRADING,
            FusionStartRouting.action(false,true,false,false))
        assertEquals(FusionStartRouting.Action.STOP_PREFLIGHT,
            FusionStartRouting.action(true,false,true,true))
    }

    @Test fun existingManualAuditCannotBeReplacedWithTrading() {
        assertEquals(FusionStartRouting.Action.WAIT_FOR_AUDIT,
            FusionStartRouting.action(true,false,false,true))
        assertEquals(FusionStartRouting.Action.SERVICE_REQUIRED,
            FusionStartRouting.action(false,false,false,false))
    }
}
