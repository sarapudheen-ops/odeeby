package com.odeeby.core.obd

/**
 * The expert raw terminal, minus every safety decision.
 *
 * This class never sends anything. It decides what *may* be sent, and the
 * caller (the session layer) is what actually talks to the adapter. The rules:
 *
 * - Adapter setup and read-only routing commands are allowed (AT/ST/VT).
 * - A bare hex payload is allowed only when its service is read-only.
 * - The blocklist always wins, even over an allowed-looking prefix.
 * - The terminal can never obtain a [WriteGrant]; [SafetyGate] is not reachable
 *   from here at all.
 */
class Terminal {

    /** One line the user typed, with the verdict already applied. */
    data class Submission(val command: String, val refusal: String?)

    private val history = ArrayDeque<String>(HISTORY_CAPACITY)

    fun historySnapshot(): List<String> = history.toList()

    fun clearHistory() = history.clear()

    /**
     * Decides whether [input] may be sent. A refusal is returned as plain text
     * so the UI can show exactly why the terminal said no.
     */
    fun review(input: String): Submission {
        val command = input.trim().uppercase()
        if (command.isEmpty()) return Submission(command, "Type a command first.")
        val refusal = when {
            // The blocklist decides almost everything: it knows the adapter
            // commands, the state-changing services and the protected DIDs.
            isHexPayload(command) -> {
                if (CommandBlocklist.isBlocked(command)) CommandBlocklist.reasonFor(command) else null
            }
            isAdapterCommand(command) -> {
                if (CommandBlocklist.isBlocked(command)) CommandBlocklist.reasonFor(command) else null
            }
            else -> "Only adapter commands (AT/ST/VT) or a read-only hex message may be typed here."
        }
        if (refusal == null) {
            if (history.size >= HISTORY_CAPACITY) history.removeFirst()
            history.addLast(command)
        }
        return Submission(command, refusal)
    }

    /** True when the text is a bare hex diagnostic message such as 0100 or 22F190. */
    fun isHexPayload(text: String): Boolean {
        // The service is always two hex digits, so a bare "10" or "03" is a
        // complete request for a service without sub-functions.
        val compact = text.replace(" ", "")
        if (compact.length < 2 || compact.length % 2 != 0) return false
        return compact.all { it in '0'..'9' || it in 'A'..'F' }
    }

    private fun isAdapterCommand(text: String): Boolean {
        val compact = text.replace(" ", "")
        val allowed = compact.all { it in '0'..'9' || it in 'A'..'Z' || it == '@' }
        if (!allowed) return false
        return ADAPTER_PREFIXES.any { compact.startsWith(it) }
    }

    /** Tells the UI which of the four kinds of line the user typed. */
    fun describe(input: String): String = when {
        input.isBlank() -> "Nothing typed."
        isHexPayload(input) -> {
            val compact = input.replace(" ", "")
            val service = compact.take(2)
            when {
                !CommandBlocklist.isReadOnlyService(service) ->
                    "Diagnostic request, but service $service changes the car. Refused."
                !CommandBlocklist.isAllowedServicePayload(compact) ->
                    "Diagnostic request, but this sub-function is not allowed from the terminal. Refused."
                else -> "Read-only diagnostic request (service $service)."
            }
        }
        isAdapterCommand(input) -> "Adapter command."
        else -> "Not an adapter command."
    }

    companion object {
        const val HISTORY_CAPACITY = 200

        /** Command families the adapter understands; the blocklist then filters. */
        private val ADAPTER_PREFIXES = listOf("AT", "ST", "VT")
    }
}
