package com.keyforgelab.ime

import android.content.Context
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FancyFont(val label: String) {
    NORMAL("Normal"),
    BOLD("𝐁𝐨𝐥𝐝"),
    ITALIC("𝐼𝑡𝑎𝑙𝑖𝑐"),
    MONO("𝙼𝚘𝚗𝚘"),
    SMALL_CAPS("Sᴍᴀʟʟ"),
    STRIKE("S̶t̶r̶i̶k̶e̶"),
    BUBBLE("Ⓑⓤⓑ")
}

object TextToolsEngine {
    private val rng = SecureRandom()

    private val smallCapsMap = mapOf(
        'a' to 'ᴀ', 'b' to 'ʙ', 'c' to 'ᴄ', 'd' to 'ᴅ', 'e' to 'ᴇ', 'f' to 'ꜰ',
        'g' to 'ɢ', 'h' to 'ʜ', 'i' to 'ɪ', 'j' to 'ᴊ', 'k' to 'ᴋ', 'l' to 'ʟ',
        'm' to 'ᴍ', 'n' to 'ɴ', 'o' to 'ᴏ', 'p' to 'ᴘ', 'q' to 'ǫ', 'r' to 'ʀ',
        's' to 'ꜱ', 't' to 'ᴛ', 'u' to 'ᴜ', 'v' to 'ᴠ', 'w' to 'ᴡ', 'x' to 'x',
        'y' to 'ʏ', 'z' to 'ᴢ'
    )

    fun styleText(input: String, font: FancyFont): String {
        if (font == FancyFont.NORMAL || input.isEmpty()) return input
        val sb = StringBuilder()
        for (ch in input) {
            when (font) {
                FancyFont.BOLD -> sb.append(mapMath(ch, 0x1D400, 0x1D41A, 0x1D7CE))
                FancyFont.ITALIC -> sb.append(mapItalic(ch))
                FancyFont.MONO -> sb.append(mapMath(ch, 0x1D670, 0x1D68A, 0x1D7F6))
                FancyFont.SMALL_CAPS -> sb.append(smallCapsMap[ch.lowercaseChar()] ?: ch)
                FancyFont.STRIKE -> {
                    sb.append(ch)
                    if (!ch.isWhitespace()) sb.append('\u0336')
                }
                FancyFont.BUBBLE -> sb.append(mapBubble(ch))
                FancyFont.NORMAL -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun mapMath(ch: Char, upperBase: Int, lowerBase: Int, digitBase: Int): String {
        val codePoint = when (ch) {
            in 'A'..'Z' -> upperBase + (ch - 'A')
            in 'a'..'z' -> lowerBase + (ch - 'a')
            in '0'..'9' -> digitBase + (ch - '0')
            else -> return ch.toString()
        }
        return String(Character.toChars(codePoint))
    }

    private fun mapItalic(ch: Char): String {
        if (ch == 'h') return "ℎ"
        val codePoint = when (ch) {
            in 'A'..'Z' -> 0x1D434 + (ch - 'A')
            in 'a'..'z' -> 0x1D44E + (ch - 'a')
            else -> return ch.toString()
        }
        return String(Character.toChars(codePoint))
    }

    private fun mapBubble(ch: Char): String {
        val codePoint = when (ch) {
            in 'A'..'Z' -> 0x24B6 + (ch - 'A')
            in 'a'..'z' -> 0x24D0 + (ch - 'a')
            '0' -> 0x24EA
            in '1'..'9' -> 0x2460 + (ch - '1')
            else -> return ch.toString()
        }
        return String(Character.toChars(codePoint))
    }

    data class SlashResult(val replaceLength: Int, val replacement: String, val label: String)

    fun tryExpandSlash(context: Context, textBeforeCursor: String): SlashResult? {
        return when {
            textBeforeCursor.endsWith("/pass") -> {
                val pw = generatePassword(14)
                SlashResult(5, pw, "/pass → Password generated")
            }
            textBeforeCursor.endsWith("/inv") -> {
                val num = ImePrefs.nextInvoiceNumber(context)
                val inv = String.format(Locale.US, "INV-%04d", num)
                SlashResult(4, inv, "/inv → $inv")
            }
            textBeforeCursor.endsWith("/date") -> {
                val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                SlashResult(5, d, "/date → $d")
            }
            textBeforeCursor.endsWith("/time") -> {
                val t = SimpleDateFormat("hh:mm a", Locale.US).format(Date())
                SlashResult(5, t, "/time → $t")
            }
            textBeforeCursor.endsWith("/bd") -> {
                val g = "আসসালামু আলাইকুম, কেমন আছেন?"
                SlashResult(3, g, "/bd → Bangla Greeting")
            }
            textBeforeCursor.endsWith("/id") -> {
                val id = "KF-" + generatePassword(6, lettersDigitsOnly = true).uppercase(Locale.US)
                SlashResult(3, id, "/id → $id")
            }
            else -> null
        }
    }

    fun generatePassword(length: Int = 14, lettersDigitsOnly: Boolean = false): String {
        val alphabet = if (lettersDigitsOnly) {
            "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        } else {
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%&*"
        }
        return buildString {
            repeat(length) {
                append(alphabet[rng.nextInt(alphabet.length)])
            }
        }
    }

    val POPULAR_EMOJIS = listOf(
        "😀", "😂", "🥰", "😍", "😎", "🤩", "🤔", "😭",
        "🔥", "❤️", "👍", "🙏", "👏", "💯", "✨", "🎉",
        "🚀", "💡", "⚡", "🎯", "🤝", "😊", "🫡", "😴",
        "🫶", "🤣", "😅", "🥺", "😤", "🙌", "💪", "🇧🇩"
    )

    val KAOMOJI = listOf(
        "¯\\_(ツ)_/¯", "( ͡° ͜ʖ ͡°)", "(づ｡◕‿‿◕｡)づ", "(ง •̀_•́)ง",
        "(*^ω^*)", "(╯°□°)╯︵ ┻━┻", "(っ˘̩╭╮˘̩)っ", "(•̀ᴗ•́)و",
        "٩(◕‿◕｡)۶", "(¬_¬ )", "(☉_☉)", "♡(˃͈ દ ˂͈ ༶ )"
    )

    val BANGLA_PHRASES = listOf(
        "আসসালামু আলাইকুম",
        "কেমন আছেন?",
        "আলহামদুলিল্লাহ ভালো",
        "অসংখ্য ধন্যবাদ!",
        "একটু পরে কথা বলছি",
        "ঠিক আছে, বুঝতে পেরেছি",
        "আমি রাস্তায় আছি",
        "ইনশাআল্লাহ দেখা হবে"
    )
}
