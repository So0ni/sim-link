package dev.simlink.gateway.ui

/** The next useful action. Pairing alone does not prove that any SMS has synced. */
internal enum class GatewayStep {
    LOADING,
    UNAVAILABLE,
    CONNECT,
    RESUME,
    PERMISSIONS,
    SIM,
    MONITOR
}

internal fun gatewayStep(
    loaded: Boolean,
    failed: Boolean,
    paired: Boolean,
    enabled: Boolean,
    receiveGranted: Boolean,
    phoneGranted: Boolean,
    hasSim: Boolean
) = when {
    !loaded -> GatewayStep.LOADING
    failed -> GatewayStep.UNAVAILABLE
    !paired -> GatewayStep.CONNECT
    !enabled -> GatewayStep.RESUME
    !receiveGranted || !phoneGranted -> GatewayStep.PERMISSIONS
    !hasSim -> GatewayStep.SIM
    else -> GatewayStep.MONITOR
}
