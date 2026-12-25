package com.keyforgelab.ime

import java.nio.charset.StandardCharsets

object StegoEngine {
    private val zeroDigits = charArrayOf('\u200B', '\u200C', '\u200D', '\u2060')
    private const val START_MARKER = "\uFEFF\u200B\u200D"
    private const val END_MARKER = "\u200D\u200B\uFEFF"

    fun hide(cover: String, secret: String): String {
        val bytes = secret.toByteArray(StandardCharsets.UTF_8)
        val encoded = StringBuilder()
        for (b in bytes) {
            val unsigned = b.toInt() and 0xFF
            encoded.append(zeroDigits[(unsigned shr 6) and 0x03])
            encoded.append(zeroDigits[(unsigned shr 4) and 0x03])
            encoded.append(zeroDigits[(unsigned shr 2) and 0x03])
            encoded.append(zeroDigits[unsigned and 0x03])
        }
        val safeCover = cover.ifBlank { "আজকে সন্ধ্যায় মিটিং আছে।" }
        val mid = (safeCover.length / 2).coerceAtLeast(1).coerceAtMost(safeCover.length)
        return safeCover.substring(0, mid) + START_MARKER + encoded.toString() + END_MARKER + safeCover.substring(mid)
    }

    fun extract(carrier: String): String? {
        val start = carrier.indexOf(START_MARKER)
        val end = carrier.indexOf(END_MARKER)
        if (start == -1 || end == -1 || end <= start) return null
        val payload = carrier.substring(start + START_MARKER.length, end)
        if (payload.length % 4 != 0) return null
        val out = ByteArray(payload.length / 4)
        var idx = 0
        for (i in payload.indices step 4) {
            var byteVal = 0
            for (j in 0 until 4) {
                val digit = zeroDigits.indexOf(payload[i + j])
                if (digit == -1) return null
                byteVal = (byteVal shl 2) or digit
            }
            out[idx++] = byteVal.toByte()
        }
        return String(out, StandardCharsets.UTF_8)
    }
}
