package com.odeeby.app.ui.diagnostics

/** Everything the vehicle screen can ask for. */
data class VehicleActions(
    val onRefresh: () -> Unit,
    val onBack: () -> Unit,
    val onDatabase: () -> Unit = {},
)

/**
 * The first real diagnostic screen: what the car is, what it reports, and the
 * live values a mechanic looks at first.
 *
 * Read-only. Codes are shown exactly as the ECU reports them; nothing here can
 * clear them, and nothing is inferred from a missing answer.
 */
