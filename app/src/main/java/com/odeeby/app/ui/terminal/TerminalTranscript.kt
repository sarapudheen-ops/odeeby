package com.odeeby.app.ui.terminal

import com.odeeby.core.obd.CommandResult
import com.odeeby.core.obd.Terminal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TerminalLine(val id: Long, val exchange: Long, val text: String, val kind: Kind) {
    enum class Kind { SENT, RECEIVED, REFUSED, NOTE }
}

data class TerminalState(
    val sessionId: Long? = null,
    val lines: List<TerminalLine> = emptyList(),
    val waiting: Boolean = false,
) {
    val canCopy: Boolean get() = sessionId != null && lines.isNotEmpty() && !waiting

    /** Never guess where a VIN ends in a multi-line, hex-encoded answer. */
    fun export(includeReplies: Boolean): String {
        if (!canCopy) return ""
        val visible = if (includeReplies) {
            lines
        } else {
            lines.filter { it.kind == TerminalLine.Kind.SENT || it.kind == TerminalLine.Kind.REFUSED }
        }
        return visible.joinToString("\n") { it.text }
    }
}

/** Main-thread owner of a single session's terminal. The adapter still owns wire serialization. */
class TerminalTranscript {
    class Exchange internal constructor(val id: Long, val command: String)

    private val gate = Terminal()
    private val mutable = MutableStateFlow(TerminalState())
    val state: StateFlow<TerminalState> = mutable.asStateFlow()
    private var pending: Exchange? = null
    private var nextId = 0L

    fun bind(sessionId: Long?) {
        if (sessionId != state.value.sessionId) reset(sessionId)
    }

    fun clear() = reset(state.value.sessionId)

    private fun reset(sessionId: Long?) {
        // Even if the same command is immediately resubmitted, a late answer
        // has the old exchange identity and cannot reappear after Clear.
        pending = null
        gate.clearHistory()
        mutable.value = TerminalState(sessionId)
    }

    fun begin(sessionId: Long, raw: String): Exchange? {
        if (sessionId != state.value.sessionId || pending != null) return null
        val review = gate.review(raw)
        val id = ++nextId
        if (review.refusal != null) {
            append(listOf(TerminalLine(id, id, "Refused: ${review.refusal}", TerminalLine.Kind.REFUSED)))
            return null
        }
        val exchange = Exchange(id, review.command)
        pending = exchange
        append(
            listOf(
                TerminalLine(id, id, "> ${review.command}", TerminalLine.Kind.SENT),
                TerminalLine(++nextId, id, gate.describe(review.command), TerminalLine.Kind.NOTE),
            ),
        )
        return exchange
    }

    fun complete(exchange: Exchange, result: CommandResult) {
        if (pending !== exchange) return
        pending = null
        val answers = result.reply
        val problem = when {
            !result.completed -> result.error ?: if (result.timedOut) "Timed out" else "Command cancelled"
            result.command.replace(" ", "") != exchange.command.replace(" ", "") -> "Unexpected command result; not shown."
            answers.isEmpty() -> "No answer"
            else -> null
        }
        val id = exchange.id
        val reply = buildList {
            if (problem != null) {
                add(TerminalLine(++nextId, id, problem.take(MAX_LINE_LENGTH), TerminalLine.Kind.NOTE))
            } else {
                var chars = 0
                for (answer in answers) {
                    chars += answer.length
                    if (size >= MAX_LINES - 3 || chars > MAX_REPLY_LENGTH || answer.length > MAX_LINE_LENGTH) {
                        add(TerminalLine(++nextId, id, "Reply truncated at the transcript limit.", TerminalLine.Kind.NOTE))
                        break
                    }
                    add(TerminalLine(++nextId, id, "< $answer", TerminalLine.Kind.RECEIVED))
                }
            }
        }
        append(reply)
    }

    /** Trim complete exchanges rather than leaving replies without their command. */
    private fun append(batch: List<TerminalLine>) {
        val previous = state.value
        val all = previous.lines + batch
        var chars = all.sumOf { it.text.length }
        var first = 0
        while (all.size - first > MAX_LINES || chars > MAX_TOTAL_LENGTH) {
            val oldest = all[first].exchange
            while (first < all.size && all[first].exchange == oldest) {
                chars -= all[first++].text.length
            }
        }
        mutable.value = previous.copy(lines = all.drop(first), waiting = pending != null)
    }

    private companion object {
        const val MAX_LINES = 400
        const val MAX_LINE_LENGTH = 4096
        const val MAX_REPLY_LENGTH = 64 * 1024
        const val MAX_TOTAL_LENGTH = 128 * 1024
    }
}
