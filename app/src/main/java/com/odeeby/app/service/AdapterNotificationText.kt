package com.odeeby.app.service

import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.LinkState

/**
 * The one line the foreground notification shows for a link state.
 *
 * Pure Kotlin, no Android types, so it can be tested on the JVM and the
 * service stays a thin shell around it.
 */
object AdapterNotificationText {

    fun describe(state: AdapterState): String = when {
        state.initialising -> "Preparing the adapter"
        state.link == LinkState.CONNECTED ->
            state.voltage?.let { "Adapter ready · %.1f V".format(it) } ?: "Adapter ready"
        state.link == LinkState.CONNECTING -> "Connecting to the adapter"
        state.link == LinkState.RECONNECTING -> "Reconnecting to the adapter"
        state.link == LinkState.FAILED -> state.lastError ?: "Adapter connection failed"
        else -> "Waiting for the adapter"
    }
}
