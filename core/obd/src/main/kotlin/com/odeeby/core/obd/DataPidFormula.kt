package com.odeeby.core.obd

/** Evaluates the deliberately small, non-executable data-pack arithmetic language. */
object DataPidFormula {
    fun evaluate(formula: String, data: ByteArray): Double? {
        if (data.isEmpty()) return null
        val values = DoubleArray(8) { index -> if (index < data.size) data[index].toInt().and(0xFF).toDouble() else 0.0 }
        return try {
            val value = Parser(formula, values, data.size).parse()
            value.takeIf { it.isFinite() }
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    /**
     * True when [formula] can be calculated for some reading. Dividing by zero
     * depends on the data, so it is not a mistake in the formula itself.
     */
    fun isWellFormed(formula: String): Boolean = try {
        Parser(formula, DoubleArray(8) { 1.0 }, 8).parse()
        true
    } catch (_: ArithmeticException) {
        true
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: IllegalStateException) {
        false
    }

    private class Parser(
        private val text: String,
        private val values: DoubleArray,
        private val dataSize: Int,
    ) {
        private var index = 0

        fun parse(): Double {
            val value = expression()
            skipSpaces()
            if (index != text.length) error("Unexpected character at $index")
            return value
        }

        private fun expression(): Double {
            var value = term()
            while (true) {
                when (take('+')) {
                    true -> value += term()
                    false -> {
                        if (take('-')) value -= term() else return value
                    }
                }
            }
        }

        private fun term(): Double {
            var value = factor()
            while (true) {
                if (take('*')) {
                    value *= factor()
                    continue
                }
                if (!take('/')) return value
                val divisor = factor()
                if (divisor == 0.0) throw ArithmeticException("Division by zero")
                value /= divisor
            }
        }

        private fun factor(): Double {
            if (take('+')) return factor()
            if (take('-')) return -factor()
            if (take('(')) {
                val value = expression()
                if (!take(')')) error("Missing closing parenthesis at $index")
                return value
            }
            val character = peek() ?: error("Expected a value at $index")
            if (character in 'A'..'H') {
                index++
                val variable = character - 'A'
                if (variable >= dataSize) error("Missing byte $character")
                return values[variable]
            }
            return number()
        }

        private fun number(): Double {
            skipSpaces()
            val start = index
            // Read the raw text here, not peek(): a space ends a number, so
            // "1 2" stays an error instead of becoming twelve.
            while (isDigitAt(index)) index++
            if (text.getOrNull(index) == '.') {
                index++
                while (isDigitAt(index)) index++
            }
            if (start == index) error("Expected a number at $index")
            return text.substring(start, index).toDouble()
        }

        private fun take(expected: Char): Boolean {
            if (peek() != expected) return false
            index++
            return true
        }

        /** The next character that is not a space. The validator allows spaces anywhere. */
        private fun peek(): Char? {
            skipSpaces()
            return text.getOrNull(index)
        }

        private fun skipSpaces() {
            while (text.getOrNull(index)?.isWhitespace() == true) index++
        }

        private fun isDigitAt(position: Int): Boolean = text.getOrNull(position)?.let { it in '0'..'9' } == true
    }
}
