package com.odeeby.app.ui.terminal

/** Everything the terminal screen can ask the app to do. */
data class TerminalActions(
    val onSend: (String) -> Unit,
    val onClear: () -> Unit,
)
