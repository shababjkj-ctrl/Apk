package com.keyforgelab.ime

import kotlin.math.roundToLong

object InlineMathEngine {

    data class EvalResult(val tokenLengthToReplace: Int, val replacement: String)

    fun evaluateTrailingExpression(textBeforeCursor: String): EvalResult? {
        val eqIdx = textBeforeCursor.lastIndexOf('=')
        if (eqIdx == -1) return null
        val rawExpr = textBeforeCursor.substring(eqIdx + 1).trim()
        if (rawExpr.isEmpty()) return null
        val replaceLen = textBeforeCursor.length - eqIdx

        // Currency conversions to BDT
        val currencyRates = listOf(
            "usd" to 120.0,
            "eur" to 130.0,
            "gbp" to 152.0,
            "sar" to 32.0,
            "aed" to 32.7,
            "inr" to 1.43
        )
        for ((code, rate) in currencyRates) {
            val m = Regex("^(\\d+(?:\\.\\d+)?)\\s*$code$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)
            if (m != null) {
                val bdt = (m.groupValues[1].toDouble() * rate).roundToLong()
                return EvalResult(replaceLen, "৳$bdt")
            }
        }

        // Unit & Temperature shortcuts
        Regex("^(-?\\d+(?:\\.\\d+)?)\\s*c$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)?.let {
            val f = ((it.groupValues[1].toDouble() * 9.0 / 5.0) + 32.0).roundToLong()
            return EvalResult(replaceLen, "${f}°F")
        }
        Regex("^(-?\\d+(?:\\.\\d+)?)\\s*f$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)?.let {
            val c = (((it.groupValues[1].toDouble() - 32.0) * 5.0) / 9.0).roundToLong()
            return EvalResult(replaceLen, "${c}°C")
        }
        Regex("^(\\d+(?:\\.\\d+)?)\\s*km$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)?.let {
            val mi = it.groupValues[1].toDouble() * 0.621371
            return EvalResult(replaceLen, String.format("%.2f mi", mi))
        }
        Regex("^(\\d+(?:\\.\\d+)?)\\s*mi$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)?.let {
            val km = it.groupValues[1].toDouble() * 1.60934
            return EvalResult(replaceLen, String.format("%.2f km", km))
        }
        Regex("^(\\d+(?:\\.\\d+)?)\\s*kg$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)?.let {
            val lb = it.groupValues[1].toDouble() * 2.20462
            return EvalResult(replaceLen, String.format("%.2f lb", lb))
        }
        Regex("^(\\d+(?:\\.\\d+)?)\\s*ft$", RegexOption.IGNORE_CASE).matchEntire(rawExpr)?.let {
            val cm = (it.groupValues[1].toDouble() * 30.48).roundToLong()
            return EvalResult(replaceLen, "$cm cm")
        }

        val valNum = evaluateArithmetic(rawExpr) ?: return null
        val formatted = if (valNum % 1.0 == 0.0) valNum.toLong().toString() else String.format("%.2f", valNum)
        return EvalResult(replaceLen, formatted)
    }

    private fun evaluateArithmetic(expr: String): Double? {
        val s = expr.replace(" ", "")
        if (s.isEmpty() || !Regex("^[0-9+\\-*/().%]+$").matches(s)) return null
        var pos = 0

        fun parseExpression(): Double? {
            fun parseFactor(): Double? {
                if (pos >= s.length) return null
                if (s[pos] == '(') {
                    pos++
                    val inner = parseExpression() ?: return null
                    if (pos >= s.length || s[pos] != ')') return null
                    pos++
                    return inner
                }
                var sign = 1.0
                if (s[pos] == '-') {
                    sign = -1.0
                    pos++
                } else if (s[pos] == '+') {
                    pos++
                }
                val start = pos
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                if (pos == start) return null
                var num = s.substring(start, pos).toDoubleOrNull() ?: return null
                if (pos < s.length && s[pos] == '%') {
                    pos++
                    num /= 100.0
                }
                return sign * num
            }

            fun parseTerm(): Double? {
                var left = parseFactor() ?: return null
                while (pos < s.length && (s[pos] == '*' || s[pos] == '/')) {
                    val op = s[pos++]
                    val right = parseFactor() ?: return null
                    if (op == '/') {
                        if (right == 0.0) return null
                        left /= right
                    } else {
                        left *= right
                    }
                }
                return left
            }

            var left = parseTerm() ?: return null
            while (pos < s.length && (s[pos] == '+' || s[pos] == '-')) {
                val op = s[pos++]
                val right = parseTerm() ?: return null
                left = if (op == '+') left + right else left - right
            }
            return left
        }

        val result = parseExpression() ?: return null
        return if (pos == s.length && result.isFinite()) result else null
    }
}
