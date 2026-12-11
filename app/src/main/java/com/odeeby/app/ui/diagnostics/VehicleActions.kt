package com.odeeby.app.ui.diagnostics

/** Everything the vehicle screen can ask for. */
data class VehicleActions(
    val onRefresh: () -> Unit,
    val onBack: () -> Unit,
)
