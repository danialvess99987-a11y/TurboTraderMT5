package com.turbotrader.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FusionStartRoutingTest {
    @Test fun tradingViewStartsAnalysisAndMt5RetainsExistingStart() {
        assertEquals(FusionStartRouting.Action.START_OANDA,
            FusionStartRouting.action(true,false,false,false,FusionStartRouting.TRADING_VIEW))
        assertEquals(FusionStartRouting.Action.START_MT5,
            FusionStartRouting.action(true,false,false,false,"net.metaquotes.metatrader5"))
    }

    @Test fun existingTradingOrPreflightStopsBeforeChangingApps() {
        assertEquals(FusionStartRouting.Action.STOP_TRADING,
            FusionStartRouting.action(false,true,false,false,null))
        assertEquals(FusionStartRouting.Action.STOP_PREFLIGHT,
            FusionStartRouting.action(true,false,true,true,"net.metaquotes.metatrader5"))
    }

    @Test fun existingManualAuditCannotBeReplacedWithTrading() {
        assertEquals(FusionStartRouting.Action.WAIT_FOR_AUDIT,
            FusionStartRouting.action(true,false,false,true,"net.metaquotes.metatrader5"))
        assertEquals(FusionStartRouting.Action.SERVICE_REQUIRED,
            FusionStartRouting.action(false,false,false,false,null))
    }
}
