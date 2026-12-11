package com.habib.webapp

import java.nio.charset.StandardCharsets

/**
 * Stores sensitive configuration in obfuscated byte arrays so neither the
 * GitHub repository slug nor fallback endpoints appear in plaintext strings.
 *
 * Deployment Mode: railway-cloud-setup
 */
object ConfigVault {
    private val ENDPOINT_KEY = byteArrayOf(
        0x68.toByte(), 0x52.toByte(), 0x38.toByte(), 0xCC.toByte(), 0xBF.toByte(), 0xDC.toByte(), 0x08.toByte(), 0x31.toByte(), 0x46.toByte(), 0x28.toByte(), 0x89.toByte(), 0xB1.toByte(), 0xE6.toByte(), 0x0F.toByte(), 0x3A.toByte(), 0x44.toByte()
    )

    private val ENCODED_ENDPOINT = byteArrayOf(
        0x00.toByte(), 0x26.toByte(), 0x4C.toByte(), 0xBC.toByte(), 0xCC.toByte(), 0xE6.toByte(), 0x27.toByte(), 0x1E.toByte(), 0x2E.toByte(), 0x49.toByte(), 0xEB.toByte(), 0xD8.toByte(), 0x84.toByte(), 0x22.toByte(), 0x48.toByte(), 0x21.toByte(), 0x04.toByte(), 0x33.toByte(), 0x41.toByte(), 0xE2.toByte(), 0xCA.toByte(), 0xAC.toByte(), 0x26.toByte(), 0x43.toByte(), 0x27.toByte(), 0x41.toByte(), 0xE5.toByte(), 0xC6.toByte(), 0x87.toByte(), 0x76.toByte(), 0x14.toByte(), 0x25.toByte(), 0x18.toByte(), 0x22.toByte()
    )

    private val REPO_KEY = byteArrayOf(
        0x68.toByte(), 0x52.toByte(), 0x38.toByte(), 0xCC.toByte(), 0xB4.toByte(), 0xD7.toByte(), 0x04.toByte(), 0x29.toByte(), 0x4E.toByte(), 0x2C.toByte(), 0x81.toByte(), 0xBB.toByte(), 0xE2.toByte(), 0x12.toByte(), 0x34.toByte(), 0x42.toByte()
    )

    private val ENCODED_REPO = byteArrayOf(
        0x1B.toByte(), 0x3A.toByte(), 0x59.toByte(), 0xAE.toByte(), 0xD5.toByte(), 0xB5.toByte(), 0x6E.toByte(), 0x42.toByte(), 0x24.toByte(), 0x01.toByte(), 0xE2.toByte(), 0xCF.toByte(), 0x90.toByte(), 0x7E.toByte(), 0x1B.toByte(), 0x0A.toByte(), 0x09.toByte(), 0x30.toByte(), 0x51.toByte(), 0xAE.toByte()
    )

    private val FIREBASE_KEY = byteArrayOf(
        0x68.toByte(), 0x52.toByte(), 0x38.toByte(), 0xCC.toByte(), 0xB8.toByte(), 0xDC.toByte(), 0x08.toByte(), 0x31.toByte(), 0x46.toByte(), 0x28.toByte(), 0x81.toByte(), 0xB1.toByte(), 0xE6.toByte(), 0x0F.toByte(), 0x3A.toByte(), 0x52.toByte()
    )

    private val ENCODED_FIREBASE = byteArrayOf(
        0x00.toByte(), 0x26.toByte(), 0x4C.toByte(), 0xBC.toByte(), 0xCB.toByte(), 0xE6.toByte(), 0x27.toByte(), 0x1E.toByte(), 0x20.toByte(), 0x5C.toByte(), 0xE2.toByte(), 0x9C.toByte(), 0x81.toByte(), 0x63.toByte(), 0x55.toByte(), 0x20.toByte(), 0x11.toByte(), 0x7F.toByte(), 0x5C.toByte(), 0xA9.toByte(), 0xDE.toByte(), 0xBD.toByte(), 0x7D.toByte(), 0x5D.toByte(), 0x32.toByte(), 0x05.toByte(), 0xF3.toByte(), 0xC5.toByte(), 0x82.toByte(), 0x6D.toByte(), 0x14.toByte(), 0x34.toByte(), 0x01.toByte(), 0x20.toByte(), 0x5D.toByte(), 0xAE.toByte(), 0xD9.toByte(), 0xAF.toByte(), 0x6D.toByte(), 0x58.toByte(), 0x29.toByte(), 0x06.toByte(), 0xE2.toByte(), 0xDE.toByte(), 0x8B.toByte()
    )

    private val DEMO_KEY = byteArrayOf(
        0x68.toByte(), 0x52.toByte(), 0x38.toByte(), 0xCC.toByte(), 0xB4.toByte(), 0xD7.toByte(), 0x04.toByte(), 0x29.toByte(), 0x4E.toByte(), 0x31.toByte(), 0x81.toByte(), 0xBB.toByte(), 0xE2.toByte(), 0x12.toByte(), 0x34.toByte(), 0x42.toByte()
    )

    private val ENCODED_DEMO = byteArrayOf(
        0x2C.toByte(), 0x17.toByte(), 0x75.toByte(), 0x83.toByte(), 0x99.toByte(), 0x9F.toByte(), 0x45.toByte(), 0x6B.toByte(), 0x07.toByte(), 0x73.toByte(), 0xAC.toByte(), 0xE9.toByte(), 0xA3.toByte(), 0x5B.toByte(), 0x78.toByte(), 0x15.toByte(), 0x29.toByte(), 0x0B.toByte(), 0x15.toByte(), 0xFE.toByte(), 0x84.toByte(), 0xE5.toByte(), 0x32.toByte()
    )

    fun resolveEndpoint(): String = unmask(ENCODED_ENDPOINT, ENDPOINT_KEY)

    fun resolveHiddenRepo(): String = unmask(ENCODED_REPO, REPO_KEY)

    fun resolveFirebaseDbUrl(): String = unmask(ENCODED_FIREBASE, FIREBASE_KEY)

    fun resolveDemoToken(): String = unmask(ENCODED_DEMO, DEMO_KEY)

    private fun unmask(payload: ByteArray, key: ByteArray): String {
        val decoded = ByteArray(payload.size)
        for (index in payload.indices) {
            val masked = payload[index].toInt()
            val keyByte = key[index % key.size].toInt()
            decoded[index] = (masked xor keyByte).toByte()
        }
        return String(decoded, StandardCharsets.UTF_8)
    }
}
