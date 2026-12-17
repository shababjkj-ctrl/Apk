package com.packetshield.vpncapture

object CaptureConfig {
    const val CAPTURE_TCP = true
    const val CAPTURE_UDP = true
    const val CAPTURE_HTTP = true
    const val ENABLE_LOCAL_PROXY = false
    const val LOCAL_HTTP_PORT = 3030
    const val EXCLUDE_SELF = true
    const val SAVE_RAW_UDP = true

    private fun parseKeySpec(spec: String, fallbackHex: String): ByteArray {
        val t = spec.trim()
        if (Regex("^[0-9a-fA-F]{32}\$").matches(t)) {
            return ByteArray(16) { i -> t.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
        val raw = t.toByteArray(Charsets.UTF_8)
        if (raw.size == 16) return raw
        return ByteArray(16) { i -> fallbackHex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    val STATIC_AES_KEY = parseKeySpec("&l87h*%W9j45j\$ya", "266c3837682a2557396a34356a247961")
    val STATIC_AES_IV = parseKeySpec("Jh7%\$ga\$yei*tap#", "4a683725246761247965692a74617023")
    val STATIC_TCP_AES_KEY = parseKeySpec("5967267463254445756836255a635e38", "5967267463254445756836255a635e38")
    val STATIC_TCP_AES_IV = parseKeySpec("366f795a4472323245337963686a4d25", "366f795a4472323245337963686a4d25")
    val UDP_AUTH_AES_KEY = parseKeySpec("1947b974d973f37f4206013842001030", "1947b974d973f37f4206013842001030")
    val UDP_AUTH_AES_IV = parseKeySpec("287fca7af967f37a6502011040400030", "287fca7af967f37a6502011040400030")
}
