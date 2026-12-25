package com.keyforgelab.ime

import android.content.Context
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FancyFont(val label: String, val sample: String) {
    NORMAL("Normal", "Normal"),
    BOLD("Bold", "𝐁𝐨𝐥𝐝"),
    ITALIC("Italic", "𝐼𝑡𝑎𝑙𝑖𝑐"),
    BOLD_ITALIC("Bold Italic", "𝑩𝒐𝒍𝒅"),
    SCRIPT("Script", "𝓢𝓬𝓻𝓲𝓹𝓽"),
    FRAKTUR("Gothic", "𝔉𝔯𝔞𝔨𝔱𝔲𝔯"),
    DOUBLE_STRUCK("Double", "𝔻𝕠𝕦𝕓𝕝𝕖"),
    SANS("Sans", "𝖲𝖺𝗇𝗌"),
    SANS_BOLD("Sans Bold", "𝗦𝗮𝗻𝘀"),
    SANS_ITALIC("Sans Italic", "𝘚𝘢𝘯𝘴"),
    MONO("Mono", "𝙼𝚘𝚗𝚘"),
    SMALL_CAPS("Small Caps", "Sᴍᴀʟʟ"),
    BUBBLE("Bubble", "Ⓑⓤⓑ"),
    FILLED_BUBBLE("Dark Bubble", "🅑🅛🅐🅒🅚"),
    SQUARE("Square", "🅂🅀🅄"),
    WIDE("Wide", "Ｗｉｄｅ"),
    STRIKE("Strike", "S̶t̶r̶i̶k̶e̶"),
    UNDERLINE("Underline", "U̲n̲d̲e̲r̲")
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

    private val frakturExceptions = mapOf(
        'C' to "ℭ", 'H' to "ℌ", 'I' to "ℑ", 'R' to "ℜ", 'Z' to "ℨ"
    )

    private val doubleStruckExceptions = mapOf(
        'C' to "ℂ", 'H' to "ℍ", 'N' to "ℕ", 'P' to "ℙ", 'Q' to "ℚ", 'R' to "ℝ", 'Z' to "ℤ"
    )

    fun styleText(input: String, font: FancyFont): String {
        if (font == FancyFont.NORMAL || input.isEmpty()) return input
        val sb = StringBuilder()
        for (ch in input) {
            when (font) {
                FancyFont.BOLD -> sb.append(mapMath(ch, 0x1D400, 0x1D41A, 0x1D7CE))
                FancyFont.ITALIC -> sb.append(mapItalic(ch))
                FancyFont.BOLD_ITALIC -> sb.append(mapMath(ch, 0x1D468, 0x1D482, 0x1D7CE))
                FancyFont.SCRIPT -> sb.append(mapMath(ch, 0x1D4D0, 0x1D4EA, null))
                FancyFont.FRAKTUR -> sb.append(frakturExceptions[ch] ?: mapMath(ch, 0x1D504, 0x1D51E, null))
                FancyFont.DOUBLE_STRUCK -> sb.append(doubleStruckExceptions[ch] ?: mapMath(ch, 0x1D538, 0x1D552, 0x1D7D8))
                FancyFont.SANS -> sb.append(mapMath(ch, 0x1D5A0, 0x1D5BA, 0x1D7E2))
                FancyFont.SANS_BOLD -> sb.append(mapMath(ch, 0x1D5D4, 0x1D5EE, 0x1D7EC))
                FancyFont.SANS_ITALIC -> sb.append(mapMath(ch, 0x1D608, 0x1D622, null))
                FancyFont.MONO -> sb.append(mapMath(ch, 0x1D670, 0x1D68A, 0x1D7F6))
                FancyFont.SMALL_CAPS -> sb.append(smallCapsMap[ch.lowercaseChar()] ?: ch)
                FancyFont.BUBBLE -> sb.append(mapBubble(ch))
                FancyFont.FILLED_BUBBLE -> sb.append(mapOffsetUpper(ch, 0x1F150))
                FancyFont.SQUARE -> sb.append(mapOffsetUpper(ch, 0x1F130))
                FancyFont.WIDE -> sb.append(mapWide(ch))
                FancyFont.STRIKE -> {
                    sb.append(ch)
                    if (!ch.isWhitespace()) sb.append('\u0336')
                }
                FancyFont.UNDERLINE -> {
                    sb.append(ch)
                    if (!ch.isWhitespace()) sb.append('\u0332')
                }
                FancyFont.NORMAL -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun mapMath(ch: Char, upperBase: Int, lowerBase: Int, digitBase: Int?): String {
        val codePoint = when {
            ch in 'A'..'Z' -> upperBase + (ch - 'A')
            ch in 'a'..'z' -> lowerBase + (ch - 'a')
            digitBase != null && ch in '0'..'9' -> digitBase + (ch - '0')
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

    private fun mapOffsetUpper(ch: Char, upperBase: Int): String {
        val up = ch.uppercaseChar()
        return if (up in 'A'..'Z') {
            String(Character.toChars(upperBase + (up - 'A')))
        } else {
            ch.toString()
        }
    }

    private fun mapWide(ch: Char): String {
        return when (ch) {
            ' ' -> "\u3000"
            in '!'..'~' -> String(Character.toChars(0xFF01 + (ch - '!')))
            else -> ch.toString()
        }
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

    val EMOJI_SMILEYS = listOf(
        "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂",
        "🙂", "🙃", "🫠", "😉", "😊", "😇", "🥰", "😍",
        "🤩", "😘", "😗", "☺️", "😚", "😙", "🥲", "😋",
        "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🫢",
        "🫣", "🤫", "🤔", "🫡", "🤐", "🤨", "😐", "😑",
        "😶", "🫥", "😶‍🌫️", "😏", "😒", "🙄", "😬", "😮‍💨",
        "🤥", "🫨", "😌", "😔", "😪", "🤤", "😴", "😷",
        "🤒", "🤕", "🤢", "🤮", "🤧", "🥵", "🥶", "🥴",
        "😵", "😵‍💫", "🤯", "🤠", "🥳", "🥸", "😎", "🤓",
        "🧐", "😕", "🫤", "😟", "🙁", "☹️", "😮", "😯",
        "😲", "😳", "🥺", "🥹", "😦", "😧", "😨", "😰",
        "😥", "😢", "😭", "😱", "😖", "😣", "😞", "😓",
        "😩", "😫", "🥱", "😤", "😡", "😠", "🤬", "😈",
        "👿", "💀", "☠️", "💩", "🤡", "👹", "👺", "👻",
        "👽", "👾", "🤖", "😺", "😸", "😹", "😻", "😼",
        "😽", "🙀", "😿", "😾", "🙈", "🙉", "🙊", "💋",
        "💯", "💢", "💥", "💫", "💦", "💨", "🕳️", "💤",
        "💬", "👁️‍🗨️", "🗨️", "🗯️", "💭", "🗣️", "👤", "👥",
        "🫂", "👣", "🧠", "🫀", "🫁", "🦷", "🦴", "👀",
        "👁️", "👅", "👄", "🫦", "👶", "🧒", "👦", "👧"
    )

    val EMOJI_PEOPLE = listOf(
        "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍",
        "🤎", "🩵", "🩶", "🩷", "💔", "❤️‍🔥", "❤️‍🩹", "❣️",
        "💕", "💞", "💓", "💗", "💖", "💘", "💝", "💟",
        "🫶", "💌", "💐", "👋", "🤚", "🖐️", "✋", "🖖",
        "🫱", "🫲", "🫳", "🫴", "🫷", "🫸", "👌", "🤌",
        "🤏", "✌️", "🤞", "🫰", "🤟", "🤘", "🤙", "👈",
        "👉", "👆", "🖕", "👇", "☝️", "🫵", "👍", "👎",
        "✊", "👊", "🤛", "🤜", "👏", "🙌", "👐", "🤲",
        "🤝", "🙏", "✍️", "💅", "🤳", "💪", "🦾", "🦿",
        "🦵", "🦶", "👂", "🦻", "👃", "🧑", "👨", "👩",
        "🧔", "👱", "🧓", "👴", "👵", "🙍", "🙎", "🙅",
        "🙆", "💁", "🙋", "🧏", "🙇", "🤦", "🤷", "👮",
        "🕵️", "💂", "🥷", "👷", "🫅", "🤴", "👸", "👳",
        "👲", "🧕", "🤵", "👰", "🤰", "🤱", "👼", "🎅",
        "🤶", "🦸", "🦹", "🧙", "🧚", "🧛", "🧜", "🧝",
        "🧞", "🧟", "💆", "💇", "🚶", "🧍", "🧎", "🏃",
        "💃", "🕺", "🕴️", "👯", "🧖", "🧗", "🤺", "🏇",
        "⛷️", "🏂", "🏌️", "🏄", "🚣", "🏊", "⛹️", "🏋️",
        "🚴", "🚵", "🤸", "🤼", "🤽", "🤾", "🤹", "🧘",
        "👑", "🎩", "🧢", "👒", "🎓", "🪖", "🕶️", "👓"
    )

    val EMOJI_ANIMALS = listOf(
        "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼",
        "🐻‍❄️", "🐨", "🐯", "🦁", "🐮", "🐷", "🐽", "🐸",
        "🐵", "🐔", "🐧", "🐦", "🐤", "🐣", "🐥", "🦆",
        "🦅", "🦉", "🦇", "🐺", "🐗", "🐴", "🦄", "🐝",
        "🪱", "🐛", "🦋", "🐌", "🐞", "🐜", "🪰", "🪲",
        "🪳", "🦟", "🦗", "🕷️", "🕸️", "🦂", "🐢", "🐍",
        "🦎", "🦖", "🦕", "🐙", "🦑", "🦐", "🦞", "🦀",
        "🐡", "🐠", "🐟", "🐬", "🐳", "🐋", "🦈", "🦭",
        "🐊", "🐅", "🐆", "🦓", "🦍", "🦧", "🦣", "🐘",
        "🦛", "🦏", "🐪", "🐫", "🦒", "🦘", "🦬", "🐃",
        "🐂", "🐄", "🐎", "🐖", "🐏", "🐑", "🦙", "🐐",
        "🦌", "🐕", "🐩", "🦮", "🐈", "🐈‍⬛", "🐓", "🦃",
        "🦤", "🦚", "🦜", "🦢", "🦩", "🕊️", "🐇", "🦝",
        "🦨", "🦡", "🦫", "🦦", "🦥", "🐁", "🐀", "🐿️",
        "🦔", "🐾", "🐉", "🐲", "🌵", "🎄", "🌲", "🌳",
        "🌴", "🪵", "🌱", "🌿", "☘️", "🍀", "🎍", "🪴",
        "🎋", "🍃", "🍂", "🍁", "🍄", "🐚", "🪨", "🌾",
        "🌷", "🪷", "🌹", "🥀", "🌺", "🌸", "🌼", "🌻"
    )

    val EMOJI_FOOD = listOf(
        "🍇", "🍈", "🍉", "🍊", "🍋", "🍌", "🍍", "🥭",
        "🍎", "🍏", "🍐", "🍑", "🍒", "🍓", "🫐", "🥝",
        "🍅", "🫒", "🥥", "🥑", "🍆", "🥔", "🥕", "🌽",
        "🌶️", "🫑", "🥒", "🥬", "🥦", "🧄", "🧅", "🥜",
        "🫘", "🌰", "🫚", "🫛", "🍞", "🥐", "🥖", "🫓",
        "🥨", "🥯", "🥞", "🧇", "🧀", "🍖", "🍗", "🥩",
        "🥓", "🍔", "🍟", "🍕", "🌭", "🥪", "🌮", "🌯",
        "🫔", "🥙", "🧆", "🥚", "🍳", "🥘", "🍲", "🫕",
        "🥣", "🥗", "🍿", "🧈", "🧂", "🥫", "🍱", "🍘",
        "🍙", "🍚", "🍛", "🍜", "🍝", "🍠", "🍢", "🍣",
        "🍤", "🍥", "🥮", "🍡", "🥟", "🥠", "🥡", "🦀",
        "🍦", "🍧", "🍨", "🍩", "🍪", "🎂", "🍰", "🧁",
        "🥧", "🍫", "🍬", "🍭", "🍮", "🍯", "🍼", "🥛",
        "☕", "🫖", "🍵", "🍶", "🍾", "🍷", "🍸", "🍹",
        "🍺", "🍻", "🥂", "🥃", "🫗", "🥤", "🧋", "🧃",
        "🧉", "🧊", "🥢", "🍽️", "🍴", "🥄", "🔪", "🫙"
    )

    val EMOJI_TRAVEL = listOf(
        "🌍", "🌎", "🌏", "🌐", "🗺️", "🧭", "🏔️", "⛰️",
        "🌋", "🗻", "🏕️", "🏖️", "🏜️", "🏝️", "🏞️", "🏟️",
        "🏛️", "🏗️", "🧱", "🪨", "🛖", "🏘️", "🏚️", "🏠",
        "🏡", "🏢", "🏣", "🏤", "🏥", "🏦", "🏨", "🏩",
        "🏪", "🏫", "🏬", "🏭", "🏯", "🏰", "💒", "🗼",
        "🗽", "⛪", "🕌", "🛕", "🕍", "⛩️", "🕋", "⛲",
        "⛺", "🌁", "🌃", "🏙️", "🌄", "🌅", "🌆", "🌇",
        "🌉", "♨️", "🎠", "🛝", "🎡", "🎢", "💈", "🎪",
        "🚂", "🚃", "🚄", "🚅", "🚆", "🚇", "🚈", "🚉",
        "🚊", "🚝", "🚞", "🚋", "🚌", "🚍", "🚎", "🚐",
        "🚑", "🚒", "🚓", "🚔", "🚕", "🚖", "🚗", "🚘",
        "🚙", "🛻", "🚚", "🚛", "🚜", "🏎️", "🏍️", "🛵",
        "🦽", "🦼", "🛺", "🚲", "🛴", "🛹", "🛼", "🚏",
        "🛣️", "🛤️", "🛢️", "⛽", "🛞", "🚨", "🚥", "🚦",
        "🛑", "🚧", "⚓", "🛟", "⛵", "🛶", "🚤", "🛳️",
        "⛴️", "🛥️", "🚢", "✈️", "🛩️", "🛫", "🛬", "🪂",
        "💺", "🚁", "🚟", "🚠", "🚡", "🛰️", "🚀", "🛸",
        "☀️", "🌝", "🌛", "🌜", "🌙", "🌚", "⭐", "🌟",
        "🌠", "🌌", "☁️", "⛅", "⛈️", "🌤️", "🌥️", "🌦️",
        "🌧️", "🌨️", "🌩️", "🌪️", "🌫️", "🌬️", "🌈", "☔"
    )

    val EMOJI_ACTIVITY = listOf(
        "🎃", "🎄", "🎆", "🎇", "🧨", "✨", "🎈", "🎉",
        "🎊", "🎋", "🎍", "🎎", "🎏", "🎐", "🎑", "🧧",
        "🎀", "🎁", "🎗️", "🎟️", "🎫", "🎖️", "🏆", "🏅",
        "🥇", "🥈", "🥉", "⚽", "⚾", "🥎", "🏀", "🏐",
        "🏈", "🏉", "🎾", "🥏", "🎳", "🏏", "🏑", "🏒",
        "🥍", "🏓", "🏸", "🥊", "🥋", "🥅", "⛳", "⛸️",
        "🎣", "🤿", "🎽", "🎿", "🛷", "🥌", "🎯", "🪀",
        "🪁", "🔫", "🎱", "🔮", "🪄", "🎮", "🕹️", "🎰",
        "🎲", "🧩", "🧸", "🪅", "🪩", "🪆", "♠️", "♥️",
        "♦️", "♣️", "♟️", "🃏", "🀄", "🎴", "🎭", "🖼️",
        "🎨", "🧵", "🪡", "🧶", "🪢", "🎵", "🎶", "🎼",
        "🎙️", "🎚️", "🎛️", "🎤", "🎧", "📻", "🎷", "🪗",
        "🎸", "🎹", "🎺", "🎻", "🪕", "🥁", "🪘", "🪇",
        "🪈", "🎬", "📺", "📸", "📷", "📹", "📼", "🔎",
        "🕯️", "🔥", "⚡", "❄️", "💧", "🌊", "☔", "🌬️"
    )

    val EMOJI_OBJECTS = listOf(
        "⌚", "📱", "📲", "💻", "⌨️", "🖥️", "🖨️", "🖱️",
        "🖲️", "🕹️", "🗜️", "💽", "💾", "💿", "📀", "📼",
        "🔍", "🔦", "🏮", "🪔", "📔", "📕", "📖", "📗",
        "📘", "📙", "📚", "📓", "📒", "📃", "📜", "📄",
        "📰", "🗞️", "📑", "🔖", "🏷️", "💰", "🪙", "💴",
        "💵", "💶", "💷", "💸", "💳", "🧾", "💹", "✉️",
        "📧", "📨", "📩", "📤", "📥", "📦", "📫", "📪",
        "📬", "📭", "📮", "🗳️", "✏️", "✒️", "🖋️", "🖊️",
        "🖌️", "🖍️", "📝", "💼", "📁", "📂", "🗂️", "📅",
        "📆", "🗒️", "🗓️", "📇", "📈", "📉", "📊", "📋",
        "📌", "📍", "📎", "🖇️", "📏", "📐", "✂️", "🗃️",
        "🗄️", "🗑️", "🔒", "🔓", "🔏", "🔐", "🔑", "🗝️",
        "🔨", "🪓", "⛏️", "⚒️", "🛠️", "🗡️", "⚔️", "💣",
        "🪃", "🏹", "🛡️", "🪚", "🔧", "🪛", "🔩", "⚙️",
        "🗜️", "⚖️", "🦯", "🔗", "⛓️", "🪝", "🧰", "🧲",
        "🪜", "⚗️", "🧪", "🧫", "🧬", "🔬", "🔭", "📡",
        "💉", "🩸", "💊", "🩹", "🩺", "🩻", "🚪", "🛗",
        "🪞", "🪟", "🛏️", "🛋️", "🪑", "🚽", "🪠", "🚿",
        "🛁", "🪤", "🪒", "🧴", "🧷", "🧹", "🧺", "🧻",
        "🪣", "🧼", "🫧", "🪥", "🧽", "🧯", "🛒", "💎"
    )

    val EMOJI_SYMBOLS = listOf(
        "🏧", "🚮", "🚰", "♿", "🚹", "🚺", "🚻", "🚼",
        "🚾", "🛂", "🛃", "🛄", "🛅", "⚠️", "🚸", "⛔",
        "🚫", "🚳", "🚭", "🚯", "🚱", "🚷", "📵", "🔞",
        "☢️", "☣️", "⬆️", "↗️", "➡️", "↘️", "⬇️", "↙️",
        "⬅️", "↖️", "↕️", "↔️", "↩️", "↪️", "⤴️", "⤵️",
        "🔃", "🔄", "🔙", "🔚", "🔛", "🔜", "🔝", "🛐",
        "⚛️", "🕉️", "✡️", "☸️", "☯️", "✝️", "☦️", "☪️",
        "☮️", "🕎", "🔯", "🪯", "♈", "♉", "♊", "♋",
        "♌", "♍", "♎", "♏", "♐", "♑", "♒", "♓",
        "⛎", "🔀", "🔁", "🔂", "▶️", "⏩", "⏭️", "⏯️",
        "◀️", "⏪", "⏮️", "🔼", "⏫", "🔽", "⏬", "⏸️",
        "⏹️", "⏺️", "⏏️", "🎦", "🔅", "🔆", "📶", "🛜",
        "📳", "📴", "♀️", "♂️", "⚧️", "✖️", "➕", "➖",
        "➗", "🟰", "♾️", "‼️", "⁉️", "❓", "❔", "❕",
        "❗", "〰️", "💱", "💲", "⚕️", "♻️", "⚜️", "🔱",
        "📛", "🔰", "⭕", "✅", "☑️", "✔️", "❌", "❎",
        "➰", "➿", "〽️", "✳️", "✴️", "❇️", "©️", "®️",
        "™️", "🔴", "🟠", "🟡", "🟢", "🔵", "🟣", "🟤",
        "⚫", "⚪", "🟥", "🟧", "🟨", "🟩", "🟦", "🟪",
        "🇧🇩", "🇮🇳", "🇵🇰", "🇺🇸", "🇬🇧", "🇨🇦", "🇦🇺", "🇸🇦",
        "🇦🇪", "🇶🇦", "🇲🇾", "🇸🇬", "🇯🇵", "🇰🇷", "🇨🇳", "🇹🇷",
        "🇩🇪", "🇫🇷", "🇮🇹", "🇪🇸", "🇧🇷", "🇷🇺", "🇳🇵", "🇱🇰"
    )

    val POPULAR_EMOJIS = EMOJI_SMILEYS + EMOJI_PEOPLE

    val EMOJI_COMBOS = listOf(
        "❤️‍🔥✨", "😂🤣💀", "🙏✨🌙", "🇧🇩❤️🎉",
        "🥰🌹💖", "😎🔥💯", "😭💔🥀", "🤝✨🚀",
        "🎂🎉🎁", "☕📚💡", "👑🔥⚡", "🌸🦋💫",
        "🫶✨💗", "🤩🎊👏", "😴🌙⭐", "🤯💥🔥",
        "🥺👉👈", "💪🏆🥇", "🎮🕹️⚡", "🌧️☕🎧",
        "🕌🌙🤲", "✨🌟💎", "😍💕🔥", "🫡💯🚀",
        "💀⚡🛡️", "💻🔐🚀", "🌐🔵⚙️", "👾🔥💎"
    )

    val TEXT_ART = listOf(
        "★彡 নাম 彡★",
        "꧁༒☬ নাম ☬༒꧂",
        "♡━━━━━━♡",
        "✦ ─── ✦ ─── ✦",
        "•°¯`•• স্টাইল ••´¯°•",
        "╔═══❖•ೋ° °ೋ•❖═══╗",
        "╚═══❖•ೋ° °ೋ•❖═══╝",
        "🌸°•.¸.•°🌸",
        "✧･ﾟ: *✧･ﾟ:* *:･ﾟ✧*:･ﾟ✧",
        "꧁༺ 𝐁𝐢𝐨 ༻꧂",
        "─── ･ ｡ﾟ☆: *.☽ .* :☆ﾟ. ───",
        "❤️❤️❤️\n❤️   ❤️\n❤️❤️❤️",
        "╰☆☆ স্টাইল ☆☆╯",
        "▄︻デ══━一",
        "✿◕ ‿ ◕✿",
        "♥‿♥",
        "★·.·´¯`·.·★",
        "꧁♡ ♡꧂",
        "∘₊✧──────✧₊∘",
        "•●◉✿ ✿◉●•"
    )
}

