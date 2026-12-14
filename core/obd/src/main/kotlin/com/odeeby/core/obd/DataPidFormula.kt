package com.odeeby.core.obd

/** Evaluates the deliberately small, non-executable data-pack arithmetic language. */
object DataPidFormula {
    fun evaluate(formula: String, data: ByteArray): Double? {
        if (data.isEmpty() || data.size > 8) return null
        val values = DoubleArray(8) { index -> if (index < data.size) data[index].toInt().and(0xFF).toDouble() else 0.0 }
        return try {
            val value = Parser(formula, values, data.size).parse()
            value.takeIf { it.isFinite() }
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private class Parser(
        private val text: String,
        private val values: DoubleArray,
        private val dataSize: Int,
    ) {
        private var index = 0

        fun parse(): Double {
            val value = expression()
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
                when (take('*')) {
                    true -> value *= factor()
                    false -> {
                        if (take('/')) {
                            val divisor = factor()
                            if (divisor == 0.0) throw ArithmeticException("Division by zero")
                            value /= divisor
                        } else {
                            return value
                        }
                    }
                }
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
            val start = index
            var dotSeen = false
            while (true) {
                val character = peek() ?: break
                when {
                    character.isDigit() -> index++
                    character == '.' && !dotSeen -> {
                        dotSeen = true
                        index++
                    }
                    else -> break
                }
            }
            if (start == index) error("Expected a number at $index")
            return text.substring(start, index).toDouble()
        }

        private fun take(expected: Char): Boolean {
            if (peek() != expected) return false
            index++
            return true
        }

        private fun peek(): Char? = text.getOrNull(index)
    }
}
