package com.example.nexus.tools

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Safe recursive-descent arithmetic parser — zero eval() or dynamic script execution.
 * Supports +, -, *, /, %, ^, parentheses, unary +/-, and sqrt/abs/sin/cos/round.
 */
object SafeCalculator {
    fun evaluate(expression: String): Double {
        val parser = Parser(expression)
        val result = parser.parseExpression()
        parser.expectEnd()
        if (result.isNaN() || result.isInfinite()) {
            throw IllegalArgumentException("Result is undefined or infinite.")
        }
        return result
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                skipWhitespace()
                x = when {
                    eat('+') -> x + parseTerm()
                    eat('-') -> x - parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parsePower()
            while (true) {
                skipWhitespace()
                x = when {
                    eat('*') -> x * parsePower()
                    eat('/') -> {
                        val d = parsePower()
                        if (d == 0.0) throw IllegalArgumentException("Division by zero.")
                        x / d
                    }
                    eat('%') -> {
                        val d = parsePower()
                        if (d == 0.0) throw IllegalArgumentException("Modulo by zero.")
                        x % d
                    }
                    else -> return x
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            skipWhitespace()
            return if (eat('^')) {
                base.pow(parsePower())
            } else {
                base
            }
        }

        private fun parseUnary(): Double {
            skipWhitespace()
            return when {
                eat('+') -> parseUnary()
                eat('-') -> -parseUnary()
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipWhitespace()
            if (eat('(')) {
                val inside = parseExpression()
                if (!eat(')')) throw IllegalArgumentException("Missing closing parenthesis ')'")
                return inside
            }
            if (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) {
                val start = pos
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) {
                    pos++
                }
                return src.substring(start, pos).toDoubleOrNull()
                    ?: throw IllegalArgumentException("Invalid number near '${src.substring(start, pos)}'")
            }
            if (pos < src.length && src[pos].isLetter()) {
                val start = pos
                while (pos < src.length && src[pos].isLetter()) {
                    pos++
                }
                val ident = src.substring(start, pos).lowercase()
                skipWhitespace()
                if (ident == "pi") return Math.PI
                if (ident == "e") return Math.E
                if (!eat('(')) throw IllegalArgumentException("Unknown identifier '$ident'")
                val arg = parseExpression()
                if (!eat(')')) throw IllegalArgumentException("Missing ')' after $ident(...)")
                return when (ident) {
                    "sqrt" -> {
                        if (arg < 0) throw IllegalArgumentException("Square root of negative number.")
                        sqrt(arg)
                    }
                    "abs" -> abs(arg)
                    "sin" -> sin(arg)
                    "cos" -> cos(arg)
                    "round" -> arg.roundToLong().toDouble()
                    else -> throw IllegalArgumentException("Unsupported function '$ident'")
                }
            }
            throw IllegalArgumentException("Unexpected character at position $pos")
        }

        fun expectEnd() {
            skipWhitespace()
            if (pos < src.length) {
                throw IllegalArgumentException("Unexpected trailing token '${src.substring(pos)}'")
            }
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun eat(ch: Char): Boolean {
            skipWhitespace()
            if (pos < src.length && src[pos] == ch) {
                pos++
                return true
            }
            return false
        }
    }
}
