package dev.simlink.gateway

import dev.simlink.gateway.ui.GatewayStep
import dev.simlink.gateway.ui.gatewayStep
import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayStatusTest {
    @Test fun loadingAndReadFailureDoNotPromptForNewPairing() {
        assertEquals(GatewayStep.LOADING, gatewayStep(false, false, false, false, false, false, false))
        assertEquals(GatewayStep.UNAVAILABLE, gatewayStep(true, true, false, false, false, false, false))
    }

    @Test fun eachStepIdentifiesTheNextAction() {
        assertEquals(GatewayStep.CONNECT, gatewayStep(true, false, false, false, false, false, false))
        assertEquals(GatewayStep.RESUME, gatewayStep(true, false, true, false, false, false, false))
        assertEquals(GatewayStep.PERMISSIONS, gatewayStep(true, false, true, true, true, false, false))
        assertEquals(GatewayStep.PERMISSIONS, gatewayStep(true, false, true, true, false, true, true))
        assertEquals(GatewayStep.SIM, gatewayStep(true, false, true, true, true, true, false))
        assertEquals(GatewayStep.MONITOR, gatewayStep(true, false, true, true, true, true, true))
    }
}
