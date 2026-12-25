package com.keyforgelab.ime

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import kotlin.math.roundToInt

data class KeyTheme(
    val id: String,
    val name: String,
    val canvasBg: Int,
    val toolbarBg: Int,
    val keyTop: Int,
    val keyLip: Int,
    val keyPressed: Int,
    val modTop: Int,
    val modLip: Int,
    val modPressed: Int,
    val accentTop: Int,
    val accentLip: Int,
    val accentPressed: Int,
    val keyText: Int,
    val hintText: Int,
    val accentText: Int,
    val border: Int,
    val popupBg: Int,
    val popupText: Int
)

object KeyThemes {
    val OBSIDIAN = KeyTheme(
        id = "obsidian",
        name = "Obsidian",
        canvasBg = Color.parseColor("#0B0E14"),
        toolbarBg = Color.parseColor("#131823"),
        keyTop = Color.parseColor("#252D3D"),
        keyLip = Color.parseColor("#151A25"),
        keyPressed = Color.parseColor("#3B4761"),
        modTop = Color.parseColor("#19202D"),
        modLip = Color.parseColor("#0D1119"),
        modPressed = Color.parseColor("#2B3548"),
        accentTop = Color.parseColor("#F59E0B"),
        accentLip = Color.parseColor("#B45309"),
        accentPressed = Color.parseColor("#FBBF24"),
        keyText = Color.parseColor("#F8FAFC"),
        hintText = Color.parseColor("#94A3B8"),
        accentText = Color.parseColor("#090B10"),
        border = Color.parseColor("#313B52"),
        popupBg = Color.parseColor("#F59E0B"),
        popupText = Color.parseColor("#090B10")
    )

    val AMOLED = KeyTheme(
        id = "amoled",
        name = "AMOLED",
        canvasBg = Color.parseColor("#000000"),
        toolbarBg = Color.parseColor("#0B0E13"),
        keyTop = Color.parseColor("#171A21"),
        keyLip = Color.parseColor("#0A0C10"),
        keyPressed = Color.parseColor("#2A303D"),
        modTop = Color.parseColor("#0F1218"),
        modLip = Color.parseColor("#050608"),
        modPressed = Color.parseColor("#1F2530"),
        accentTop = Color.parseColor("#06B6D4"),
        accentLip = Color.parseColor("#0E7490"),
        accentPressed = Color.parseColor("#22D3EE"),
        keyText = Color.parseColor("#F1F5F9"),
        hintText = Color.parseColor("#67E8F9"),
        accentText = Color.parseColor("#041014"),
        border = Color.parseColor("#232936"),
        popupBg = Color.parseColor("#06B6D4"),
        popupText = Color.parseColor("#041014")
    )

    val RETRO = KeyTheme(
        id = "retro",
        name = "Retro 84",
        canvasBg = Color.parseColor("#CFC7B5"),
        toolbarBg = Color.parseColor("#BEB6A2"),
        keyTop = Color.parseColor("#F5EFE2"),
        keyLip = Color.parseColor("#B5AC99"),
        keyPressed = Color.parseColor("#E2DAC8"),
        modTop = Color.parseColor("#ABA290"),
        modLip = Color.parseColor("#7E7665"),
        modPressed = Color.parseColor("#9A917F"),
        accentTop = Color.parseColor("#D95D39"),
        accentLip = Color.parseColor("#9C3A1E"),
        accentPressed = Color.parseColor("#E67250"),
        keyText = Color.parseColor("#1F1C18"),
        hintText = Color.parseColor("#6B6253"),
        accentText = Color.parseColor("#FFFFFF"),
        border = Color.parseColor("#BEB5A1"),
        popupBg = Color.parseColor("#D95D39"),
        popupText = Color.parseColor("#FFFFFF")
    )

    val MATCHA = KeyTheme(
        id = "matcha",
        name = "Matcha",
        canvasBg = Color.parseColor("#141B16"),
        toolbarBg = Color.parseColor("#1D2720"),
        keyTop = Color.parseColor("#2A382E"),
        keyLip = Color.parseColor("#19221C"),
        keyPressed = Color.parseColor("#3D5243"),
        modTop = Color.parseColor("#1E2921"),
        modLip = Color.parseColor("#111713"),
        modPressed = Color.parseColor("#2E3E33"),
        accentTop = Color.parseColor("#65A30D"),
        accentLip = Color.parseColor("#3F6212"),
        accentPressed = Color.parseColor("#84CC16"),
        keyText = Color.parseColor("#ECFCCB"),
        hintText = Color.parseColor("#A3B899"),
        accentText = Color.parseColor("#0D1508"),
        border = Color.parseColor("#394B3E"),
        popupBg = Color.parseColor("#65A30D"),
        popupText = Color.parseColor("#0D1508")
    )

    val COBALT = KeyTheme(
        id = "cobalt",
        name = "Cobalt",
        canvasBg = Color.parseColor("#08101E"),
        toolbarBg = Color.parseColor("#101D35"),
        keyTop = Color.parseColor("#1A2D4D"),
        keyLip = Color.parseColor("#0F1B30"),
        keyPressed = Color.parseColor("#2A4675"),
        modTop = Color.parseColor("#111F36"),
        modLip = Color.parseColor("#09111F"),
        modPressed = Color.parseColor("#1E3356"),
        accentTop = Color.parseColor("#38BDF8"),
        accentLip = Color.parseColor("#0369A1"),
        accentPressed = Color.parseColor("#7DD3FC"),
        keyText = Color.parseColor("#F0F9FF"),
        hintText = Color.parseColor("#7DD3FC"),
        accentText = Color.parseColor("#08121E"),
        border = Color.parseColor("#273E66"),
        popupBg = Color.parseColor("#38BDF8"),
        popupText = Color.parseColor("#08121E")
    )

    val MATRIX = KeyTheme(
        id = "matrix",
        name = "Matrix",
        canvasBg = Color.parseColor("#020604"),
        toolbarBg = Color.parseColor("#040B07"),
        keyTop = Color.parseColor("#06130B"),
        keyLip = Color.parseColor("#004D1F"),
        keyPressed = Color.parseColor("#0E3D22"),
        modTop = Color.parseColor("#040D08"),
        modLip = Color.parseColor("#003816"),
        modPressed = Color.parseColor("#0A2E19"),
        accentTop = Color.parseColor("#00FF66"),
        accentLip = Color.parseColor("#00993D"),
        accentPressed = Color.parseColor("#66FF99"),
        keyText = Color.parseColor("#00FF66"),
        hintText = Color.parseColor("#2DD477"),
        accentText = Color.parseColor("#020A05"),
        border = Color.parseColor("#0D5C2E"),
        popupBg = Color.parseColor("#00FF66"),
        popupText = Color.parseColor("#020A05")
    )

    val CYBERDECK = KeyTheme(
        id = "cyberdeck",
        name = "Cyber Deck",
        canvasBg = Color.parseColor("#04070D"),
        toolbarBg = Color.parseColor("#070D17"),
        keyTop = Color.parseColor("#091322"),
        keyLip = Color.parseColor("#004D61"),
        keyPressed = Color.parseColor("#0F2C45"),
        modTop = Color.parseColor("#060C16"),
        modLip = Color.parseColor("#003647"),
        modPressed = Color.parseColor("#0B2136"),
        accentTop = Color.parseColor("#00F0FF"),
        accentLip = Color.parseColor("#008FA3"),
        accentPressed = Color.parseColor("#66F6FF"),
        keyText = Color.parseColor("#7DF9FF"),
        hintText = Color.parseColor("#22D3EE"),
        accentText = Color.parseColor("#031016"),
        border = Color.parseColor("#0C4A5E"),
        popupBg = Color.parseColor("#00F0FF"),
        popupText = Color.parseColor("#031016")
    )

    val CYBER_BLUE = KeyTheme(
        id = "cyber_blue",
        name = "Hacker Blue",
        canvasBg = Color.parseColor("#01050C"),
        toolbarBg = Color.parseColor("#040B18"),
        keyTop = Color.parseColor("#061429"),
        keyLip = Color.parseColor("#004080"),
        keyPressed = Color.parseColor("#0E3B75"),
        modTop = Color.parseColor("#030B17"),
        modLip = Color.parseColor("#002B59"),
        modPressed = Color.parseColor("#0A2C57"),
        accentTop = Color.parseColor("#00A8FF"),
        accentLip = Color.parseColor("#005A9E"),
        accentPressed = Color.parseColor("#5CD1FF"),
        keyText = Color.parseColor("#38BDF8"),
        hintText = Color.parseColor("#60A5FA"),
        accentText = Color.parseColor("#010814"),
        border = Color.parseColor("#0F5599"),
        popupBg = Color.parseColor("#00A8FF"),
        popupText = Color.parseColor("#010814")
    )

    val MONO_PRO = KeyTheme(
        id = "mono_pro",
        name = "Black & White",
        canvasBg = Color.parseColor("#050506"),
        toolbarBg = Color.parseColor("#0E0E11"),
        keyTop = Color.parseColor("#19191D"),
        keyLip = Color.parseColor("#09090B"),
        keyPressed = Color.parseColor("#34343C"),
        modTop = Color.parseColor("#101013"),
        modLip = Color.parseColor("#060608"),
        modPressed = Color.parseColor("#27272E"),
        accentTop = Color.parseColor("#FFFFFF"),
        accentLip = Color.parseColor("#9CA3AF"),
        accentPressed = Color.parseColor("#E4E4E7"),
        keyText = Color.parseColor("#FAFAFA"),
        hintText = Color.parseColor("#A1A1AA"),
        accentText = Color.parseColor("#09090B"),
        border = Color.parseColor("#2E2E35"),
        popupBg = Color.parseColor("#FFFFFF"),
        popupText = Color.parseColor("#09090B")
    )

    val PAPER_WHITE = KeyTheme(
        id = "paper_white",
        name = "Pure White",
        canvasBg = Color.parseColor("#E4E4E7"),
        toolbarBg = Color.parseColor("#F4F4F5"),
        keyTop = Color.parseColor("#FFFFFF"),
        keyLip = Color.parseColor("#C4C4CC"),
        keyPressed = Color.parseColor("#D4D4D8"),
        modTop = Color.parseColor("#D4D4D8"),
        modLip = Color.parseColor("#A1A1AA"),
        modPressed = Color.parseColor("#BDBDC6"),
        accentTop = Color.parseColor("#09090B"),
        accentLip = Color.parseColor("#3F3F46"),
        accentPressed = Color.parseColor("#27272A"),
        keyText = Color.parseColor("#09090B"),
        hintText = Color.parseColor("#52525B"),
        accentText = Color.parseColor("#FFFFFF"),
        border = Color.parseColor("#D1D1D6"),
        popupBg = Color.parseColor("#09090B"),
        popupText = Color.parseColor("#FFFFFF")
    )

    val ALL: List<KeyTheme> = listOf(MONO_PRO, PAPER_WHITE, OBSIDIAN, AMOLED, CYBER_BLUE, CYBERDECK, COBALT, RETRO, MATCHA, MATRIX)

    fun byId(id: String): KeyTheme = ALL.find { it.id == id } ?: MONO_PRO
}

enum class KeyStyle(val id: String, val label: String, val bnHint: String) {
    LUXE("luxe", "Mono Luxe", "প্রিমিয়াম ৩ডি"),
    SCULPTED("sculpted", "3D Keycap", "উঁচু ৩ডি"),
    PILL("pill", "Pill Round", "গোল ক্যাপসুল"),
    FLAT("flat", "Minimal Flat", "ফ্ল্যাট"),
    BORDERLESS("borderless", "Borderless", "বর্ডার ছাড়া"),
    TERMINAL("terminal", "Hacker Term", "টার্মিনাল"),
    SHARP("sharp", "Sharp Cyber", "কোণাকুনি"),
    NEON("neon", "Neon Outline", "নিয়ন বর্ডার"),
    GLASS("glass", "Soft Glass", "গ্লাস গ্রেডিয়েন্ট"),
    ELEVATED("elevated", "Tall 3D", "বড় ৩ডি বাটন");

    companion object {
        val ALL: List<KeyStyle> = values().toList()
        fun byId(id: String): KeyStyle = ALL.find { it.id == id } ?: LUXE
    }
}

object KeyStyleRenderer {

    fun isHackerStyle(style: KeyStyle, theme: KeyTheme): Boolean =
        style == KeyStyle.TERMINAL ||
            theme.id == KeyThemes.CYBER_BLUE.id ||
            theme.id == KeyThemes.CYBERDECK.id ||
            theme.id == KeyThemes.MATRIX.id

    fun lipOffsetDp(style: KeyStyle): Int = when (style) {
        KeyStyle.ELEVATED -> 3
        KeyStyle.LUXE, KeyStyle.SCULPTED, KeyStyle.SHARP, KeyStyle.TERMINAL -> 2
        else -> 0
    }

    fun build(
        density: Float,
        style: KeyStyle,
        theme: KeyTheme,
        topColor: Int,
        lipColor: Int,
        pressedColor: Int,
        strokeColor: Int,
        baseRadiusDp: Int,
        isAccent: Boolean = false,
        isMod: Boolean = false
    ): StateListDrawable {
        fun dp(v: Int): Int = (v * density).roundToInt()

        val r = when (style) {
            KeyStyle.PILL -> dp(24).toFloat()
            KeyStyle.SHARP, KeyStyle.TERMINAL -> dp(2).toFloat()
            KeyStyle.LUXE -> dp((baseRadiusDp + 1).coerceAtLeast(9)).toFloat()
            KeyStyle.GLASS -> dp((baseRadiusDp + 4).coerceAtLeast(10)).toFloat()
            KeyStyle.ELEVATED -> dp((baseRadiusDp + 2).coerceAtLeast(9)).toFloat()
            KeyStyle.NEON, KeyStyle.BORDERLESS -> dp((baseRadiusDp + 2).coerceAtLeast(9)).toFloat()
            else -> dp(baseRadiusDp).toFloat()
        }

        val (normalDrawable, pressedDrawable) = when (style) {
            KeyStyle.LUXE -> {
                val lip = GradientDrawable().apply {
                    setColor(lipColor)
                    cornerRadius = r
                }
                val topSheen = GradientDrawable().apply {
                    setColor(if (isAccent) adjustAlpha(Color.WHITE, 0.55f) else adjustAlpha(Color.WHITE, 0.16f))
                    cornerRadius = r
                }
                val face = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        if (isAccent) topColor else lighten(topColor, 0.06f),
                        if (isAccent) darken(topColor, 0.04f) else darken(topColor, 0.06f)
                    )
                ).apply {
                    cornerRadius = r
                    setStroke(dp(1), if (isAccent) theme.accentLip else blendColor(Color.WHITE, strokeColor, 0.14f))
                }
                val pFace = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(lighten(pressedColor, 0.04f), pressedColor)
                ).apply {
                    cornerRadius = r
                    setStroke(dp(1), theme.accentTop)
                }
                val n = LayerDrawable(arrayOf(lip, topSheen, face)).apply {
                    setLayerInset(1, dp(1), 0, dp(1), dp(2))
                    setLayerInset(2, 0, dp(1), 0, dp(2))
                }
                val p = LayerDrawable(arrayOf(lip, pFace)).apply {
                    setLayerInset(1, 0, dp(1), 0, dp(1))
                }
                n to p
            }

            KeyStyle.TERMINAL -> {
                val glowStroke = when {
                    isAccent -> lighten(theme.accentTop, 0.28f)
                    isMod -> blendColor(theme.accentTop, strokeColor, 0.65f)
                    else -> blendColor(theme.accentTop, strokeColor, 0.48f)
                }
                val glowLip = if (isAccent) {
                    darken(theme.accentTop, 0.40f)
                } else {
                    blendColor(theme.accentTop, lipColor, 0.35f)
                }
                val topRim = GradientDrawable().apply {
                    setColor(if (isAccent) lighten(theme.accentTop, 0.45f) else adjustAlpha(theme.accentTop, if (isMod) 0.55f else 0.72f))
                    cornerRadius = r
                }
                val lip = GradientDrawable().apply {
                    setColor(glowLip)
                    cornerRadius = r
                }
                val face = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        if (isAccent) lighten(topColor, 0.12f) else lighten(topColor, 0.06f),
                        if (isAccent) darken(topColor, 0.14f) else darken(topColor, 0.36f)
                    )
                ).apply {
                    cornerRadius = r
                    setStroke(dp(1), glowStroke)
                }
                val pFace = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        if (isAccent) pressedColor else blendColor(theme.accentTop, pressedColor, 0.55f),
                        if (isAccent) darken(pressedColor, 0.15f) else blendColor(theme.accentTop, pressedColor, 0.28f)
                    )
                ).apply {
                    cornerRadius = r
                    setStroke(dp(2), lighten(theme.accentTop, 0.25f))
                }
                val n = LayerDrawable(arrayOf(lip, topRim, face)).apply {
                    setLayerInset(1, dp(1), 0, dp(1), dp(2))
                    setLayerInset(2, 0, dp(1), 0, dp(2))
                }
                val p = LayerDrawable(arrayOf(lip, pFace)).apply {
                    setLayerInset(1, 0, dp(1), 0, dp(1))
                }
                n to p
            }

            KeyStyle.FLAT -> {
                val n = GradientDrawable().apply {
                    setColor(topColor)
                    cornerRadius = r
                    setStroke(dp(1), adjustAlpha(strokeColor, 0.7f))
                }
                val p = GradientDrawable().apply {
                    setColor(pressedColor)
                    cornerRadius = r
                    setStroke(dp(1), theme.accentTop)
                }
                n to p
            }

            KeyStyle.BORDERLESS -> {
                val normalFill = when {
                    isAccent -> topColor
                    isMod -> adjustAlpha(topColor, 0.55f)
                    else -> Color.TRANSPARENT
                }
                val n = GradientDrawable().apply {
                    setColor(normalFill)
                    cornerRadius = r
                }
                val p = GradientDrawable().apply {
                    setColor(if (isAccent) pressedColor else adjustAlpha(pressedColor, 0.85f))
                    cornerRadius = r
                }
                n to p
            }

            KeyStyle.PILL -> {
                val lip = GradientDrawable().apply {
                    setColor(adjustAlpha(lipColor, 0.85f))
                    cornerRadius = r
                }
                val face = GradientDrawable().apply {
                    setColor(topColor)
                    cornerRadius = r
                    setStroke(dp(1), strokeColor)
                }
                val pFace = GradientDrawable().apply {
                    setColor(pressedColor)
                    cornerRadius = r
                    setStroke(dp(1), theme.accentTop)
                }
                val n = LayerDrawable(arrayOf(lip, face)).apply {
                    setLayerInset(1, 0, 0, 0, dp(1))
                }
                val p = LayerDrawable(arrayOf(lip, pFace)).apply {
                    setLayerInset(1, 0, dp(1), 0, 0)
                }
                n to p
            }

            KeyStyle.SHARP -> {
                val lip = GradientDrawable().apply {
                    setColor(lipColor)
                    cornerRadius = r
                }
                val face = GradientDrawable().apply {
                    setColor(topColor)
                    cornerRadius = r
                    setStroke(dp(1), blendColor(strokeColor, theme.accentTop, if (isAccent) 0.6f else 0.25f))
                }
                val pFace = GradientDrawable().apply {
                    setColor(pressedColor)
                    cornerRadius = r
                    setStroke(dp(2), theme.accentTop)
                }
                val n = LayerDrawable(arrayOf(lip, face)).apply {
                    setLayerInset(1, 0, 0, 0, dp(2))
                }
                val p = LayerDrawable(arrayOf(lip, pFace)).apply {
                    setLayerInset(1, 0, dp(2), 0, 0)
                }
                n to p
            }

            KeyStyle.NEON -> {
                val borderCol = if (isAccent) {
                    theme.accentTop
                } else if (isMod) {
                    blendColor(theme.accentTop, strokeColor, 0.55f)
                } else {
                    blendColor(theme.accentTop, strokeColor, 0.42f)
                }
                val n = GradientDrawable().apply {
                    setColor(if (isAccent) topColor else adjustAlpha(topColor, 0.28f))
                    cornerRadius = r
                    setStroke(dp(if (isAccent) 2 else 1), borderCol)
                }
                val p = GradientDrawable().apply {
                    setColor(if (isAccent) pressedColor else adjustAlpha(theme.accentTop, 0.35f))
                    cornerRadius = r
                    setStroke(dp(2), theme.accentTop)
                }
                n to p
            }

            KeyStyle.GLASS -> {
                val topGrad = lighten(topColor, 0.16f)
                val botGrad = darken(topColor, 0.10f)
                val rim = blendColor(Color.WHITE, strokeColor, 0.32f)
                val n = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(adjustAlpha(topGrad, 0.90f), adjustAlpha(botGrad, 0.78f))
                ).apply {
                    cornerRadius = r
                    setStroke(dp(1), adjustAlpha(rim, 0.75f))
                }
                val p = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(adjustAlpha(lighten(pressedColor, 0.12f), 0.95f), adjustAlpha(pressedColor, 0.90f))
                ).apply {
                    cornerRadius = r
                    setStroke(dp(1), theme.accentTop)
                }
                n to p
            }

            KeyStyle.ELEVATED -> {
                val lip = GradientDrawable().apply {
                    setColor(darken(lipColor, 0.15f))
                    cornerRadius = r
                }
                val face = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(lighten(topColor, 0.08f), topColor)
                ).apply {
                    cornerRadius = r
                    setStroke(dp(1), strokeColor)
                }
                val pFace = GradientDrawable().apply {
                    setColor(pressedColor)
                    cornerRadius = r
                    setStroke(dp(1), theme.accentTop)
                }
                val n = LayerDrawable(arrayOf(lip, face)).apply {
                    setLayerInset(1, 0, 0, 0, dp(4))
                }
                val p = LayerDrawable(arrayOf(lip, pFace)).apply {
                    setLayerInset(1, 0, dp(3), 0, dp(1))
                }
                n to p
            }

            KeyStyle.SCULPTED -> {
                val lip = GradientDrawable().apply {
                    setColor(lipColor)
                    cornerRadius = r
                }
                val face = GradientDrawable().apply {
                    setColor(topColor)
                    cornerRadius = r
                    setStroke(dp(1), strokeColor)
                }
                val pFace = GradientDrawable().apply {
                    setColor(pressedColor)
                    cornerRadius = r
                    setStroke(dp(1), theme.accentTop)
                }
                val n = LayerDrawable(arrayOf(lip, face)).apply {
                    setLayerInset(1, 0, 0, 0, dp(2))
                }
                val p = LayerDrawable(arrayOf(lip, pFace)).apply {
                    setLayerInset(1, 0, dp(1), 0, dp(1))
                }
                n to p
            }
        }

        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedDrawable)
            addState(intArrayOf(), normalDrawable)
        }
    }

    private fun adjustAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blendColor(c1: Int, c2: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(c1) * ratio + Color.red(c2) * inv).roundToInt().coerceIn(0, 255)
        val g = (Color.green(c1) * ratio + Color.green(c2) * inv).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(c1) * ratio + Color.blue(c2) * inv).roundToInt().coerceIn(0, 255)
        return Color.argb(255, r, g, b)
    }

    private fun lighten(color: Int, amount: Float): Int = blendColor(Color.WHITE, color, amount)
    private fun darken(color: Int, amount: Float): Int = blendColor(Color.BLACK, color, amount)
}


