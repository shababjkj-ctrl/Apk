package com.keyforgelab.ime

import android.graphics.Color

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

    val ALL: List<KeyTheme> = listOf(OBSIDIAN, AMOLED, RETRO, MATCHA, COBALT)

    fun byId(id: String): KeyTheme = ALL.find { it.id == id } ?: OBSIDIAN
}
