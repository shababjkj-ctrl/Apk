package com.keyforgelab.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class KeyForgeIME : InputMethodService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var isBanglaMode = false
    private var isShifted = false
    private var isSymbols = false
    private var isAiMode = false
    private var isMorseMode = false

    private var phoneticBuffer = StringBuilder()
    private var aiPromptBuffer = StringBuilder()
    private var aiLastAnswer = ""
    private var morseBuffer = StringBuilder()
    private var morseDownMs = 0L

    private lateinit var statusStrip: TextView
    private lateinit var aiActionBar: LinearLayout
    private lateinit var morseBar: LinearLayout
    private lateinit var keysContainer: LinearLayout

    private val morseMap = mapOf(
        ".-" to "A", "-..." to "B", "-.-." to "C", "-.." to "D", "." to "E",
        "..-." to "F", "--." to "G", "...." to "H", ".." to "I", ".---" to "J",
        "-.-" to "K", ".-.." to "L", "--" to "M", "-." to "N", "---" to "O",
        ".--." to "P", "--.-" to "Q", ".-." to "R", "..." to "S", "-" to "T",
        "..-" to "U", "...-" to "V", ".--" to "W", "-..-" to "X", "-.--" to "Y",
        "--.." to "Z", "-----" to "0", ".----" to "1", "..---" to "2", "...--" to "3",
        "....-" to "4", "....." to "5", "-...." to "6", "--..." to "7", "---.." to "8",
        "----." to "9"
    )

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090B10"))
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }

        // Uncommon Feature Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }

        topBar.addView(makeChipBtn("EN/বাংলা", "#1E293B", "#F8FAFC") {
            commitPhonetic(" ")
            isBanglaMode = !isBanglaMode
            updateStrip()
            rebuildKeys()
        })
        topBar.addView(makeChipBtn("=Calc", "#1E293B", "#F59E0B") {
            runInlineCalc()
        })
        topBar.addView(makeChipBtn("Stego", "#1E293B", "#38BDF8") {
            runStegoToggle()
        })
        topBar.addView(makeChipBtn("Morse", "#1E293B", "#E2E8F0") {
            isMorseMode = !isMorseMode
            morseBar.visibility = if (isMorseMode) View.VISIBLE else View.GONE
            updateStrip()
        })
        topBar.addView(makeChipBtn("Ask AI", "#F59E0B", "#090B10") {
            isAiMode = !isAiMode
            aiActionBar.visibility = if (isAiMode) View.VISIBLE else View.GONE
            updateStrip()
        })

        // Live OLED Telemetry / Buffer Strip
        statusStrip = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(8), dp(4), dp(8), dp(6))
            maxLines = 2
        }

        // AI Inline Action Strip
        aiActionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }
        aiActionBar.addView(makeChipBtn("Send Prompt", "#38BDF8", "#090B10") {
            sendAiQuery()
        })
        aiActionBar.addView(makeChipBtn("Insert Answer", "#22C55E", "#090B10") {
            if (aiLastAnswer.isNotEmpty()) {
                currentInputConnection?.commitText(aiLastAnswer, 1)
                isAiMode = false
                aiActionBar.visibility = View.GONE
                updateStrip()
            }
        })
        aiActionBar.addView(makeChipBtn("Clear AI", "#1E293B", "#CBD5E1") {
            aiPromptBuffer.clear()
            aiLastAnswer = ""
            updateStrip()
        })

        // Single-Tap Morse Bar
        morseBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }
        val tapPad = makeChipBtn("TAP (.) / HOLD (-)", "#334155", "#F59E0B") {}
        tapPad.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    morseDownMs = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val held = System.currentTimeMillis() - morseDownMs
                    morseBuffer.append(if (held >= 180) "-" else ".")
                    updateStrip()
                    true
                }
                else -> false
            }
        }
        morseBar.addView(tapPad)
        morseBar.addView(makeChipBtn("Commit Letter", "#F59E0B", "#090B10") {
            val ch = morseMap[morseBuffer.toString()]
            if (ch != null) {
                currentInputConnection?.commitText(ch, 1)
            }
            morseBuffer.clear()
            updateStrip()
        })

        keysContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        root.addView(topBar)
        root.addView(statusStrip)
        root.addView(aiActionBar)
        root.addView(morseBar)
        root.addView(keysContainer)

        updateStrip()
        rebuildKeys()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        phoneticBuffer.clear()
        updateStrip()
    }

    private fun rebuildKeys() {
        keysContainer.removeAllViews()

        val rows: List<List<String>> = if (isSymbols) {
            listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/"),
                listOf("=", "*", "\"", "'", ":", ";", "!", "?", "⌫"),
                listOf("ABC", ",", "SPACE", ".", "↵")
            )
        } else {
            listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
                listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"),
                listOf("123", ",", "SPACE", ".", "↵")
            )
        }

        for (row in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(5)
                }
            }

            for (key in row) {
                val weight = when (key) {
                    "SPACE" -> 4.2f
                    "⇧", "⌫", "↵", "123", "ABC" -> 1.45f
                    else -> 1f
                }

                val displayText = when {
                    key == "SPACE" -> if (isBanglaMode) "বাংলা · স্পেস" else "KEYFORGE"
                    isShifted && key.length == 1 -> key.uppercase()
                    else -> key
                }

                val isAccent = key == "↵"
                val isMod = key in setOf("⇧", "⌫", "123", "ABC")

                val bgHex = when {
                    isAccent -> "#F59E0B"
                    isMod -> "#161B26"
                    else -> "#1F2633"
                }
                val fgHex = if (isAccent) "#090B10" else "#F1F5F9"

                val btn = Button(this).apply {
                    text = displayText
                    isAllCaps = false
                    textSize = if (key == "SPACE") 11f else 15f
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(Color.parseColor(fgHex))
                    setPadding(0, 0, 0, 0)
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor(bgHex))
                        cornerRadius = dp(7).toFloat()
                        setStroke(dp(1), Color.parseColor("#2B3446"))
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(46), weight).apply {
                        marginStart = dp(2)
                        marginEnd = dp(2)
                    }
                    setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        handleKeyPress(key)
                    }
                }
                rowLayout.addView(btn)
            }
            keysContainer.addView(rowLayout)
        }
    }

    private fun handleKeyPress(key: String) {
        when (key) {
            "⇧" -> {
                isShifted = !isShifted
                rebuildKeys()
            }
            "123", "ABC" -> {
                isSymbols = !isSymbols
                rebuildKeys()
            }
            "⌫" -> {
                if (isAiMode) {
                    if (aiPromptBuffer.isNotEmpty()) aiPromptBuffer.deleteCharAt(aiPromptBuffer.length - 1)
                    updateStrip()
                    return
                }
                if (isBanglaMode && phoneticBuffer.isNotEmpty()) {
                    phoneticBuffer.deleteCharAt(phoneticBuffer.length - 1)
                    updateStrip()
                    return
                }
                currentInputConnection?.deleteSurroundingText(1, 0)
            }
            "SPACE" -> {
                if (isAiMode) {
                    aiPromptBuffer.append(" ")
                    updateStrip()
                    return
                }
                if (isBanglaMode) {
                    commitPhonetic(" ")
                } else {
                    currentInputConnection?.commitText(" ", 1)
                }
            }
            "↵" -> {
                if (isAiMode) {
                    sendAiQuery()
                    return
                }
                if (isBanglaMode) commitPhonetic("")
                currentInputConnection?.commitText("\n", 1)
            }
            else -> {
                val charOut = if (isShifted) key.uppercase() else key
                if (isAiMode) {
                    aiPromptBuffer.append(charOut)
                    updateStrip()
                    return
                }
                if (isBanglaMode && !isSymbols) {
                    phoneticBuffer.append(charOut)
                    updateStrip()
                } else {
                    currentInputConnection?.commitText(charOut, 1)
                }
                if (isShifted) {
                    isShifted = false
                    rebuildKeys()
                }
            }
        }
    }

    private fun commitPhonetic(suffix: String) {
        if (phoneticBuffer.isNotEmpty()) {
            val bangla = BanglaPhoneticEngine.convert(phoneticBuffer.toString())
            currentInputConnection?.commitText(bangla + suffix, 1)
            phoneticBuffer.clear()
            updateStrip()
        } else if (suffix.isNotEmpty()) {
            currentInputConnection?.commitText(suffix, 1)
        }
    }

    private fun runInlineCalc() {
        val before = currentInputConnection?.getTextBeforeCursor(60, 0)?.toString() ?: return
        val res = InlineMathEngine.evaluateTrailingExpression(before)
        if (res != null) {
            currentInputConnection?.deleteSurroundingText(res.tokenLengthToReplace, 0)
            currentInputConnection?.commitText(res.replacement, 1)
            statusStrip.text = "Calc → ${res.replacement}"
        } else {
            statusStrip.text = "Type =formula first (e.g. =250*4 or =100usd)"
        }
    }

    private fun runStegoToggle() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
        val decoded = StegoEngine.extract(clipText)
        if (decoded != null) {
            statusStrip.text = "Decoded Secret: $decoded"
            return
        }
        val typed = currentInputConnection?.getTextBeforeCursor(120, 0)?.toString() ?: ""
        if (typed.isNotBlank()) {
            val hidden = StegoEngine.hide("আজকে সন্ধ্যায় দেখা হবে।", typed)
            currentInputConnection?.deleteSurroundingText(typed.length, 0)
            currentInputConnection?.commitText(hidden, 1)
            statusStrip.text = "Secret hidden invisibly inside cover text!"
        } else {
            statusStrip.text = "Type a secret first, or copy a Stego message to decode."
        }
    }

    private fun sendAiQuery() {
        val q = aiPromptBuffer.toString().trim()
        if (q.isEmpty()) {
            statusStrip.text = "AI Mode: Type your question on the keyboard first, then tap Send Prompt."
            return
        }
        statusStrip.text = "Asking AI: $q ..."
        GeminiClient.ask(this, q) { result ->
            mainHandler.post {
                result.onSuccess { ans ->
                    aiLastAnswer = ans
                    statusStrip.text = "AI: $ans"
                }.onFailure { err ->
                    statusStrip.text = "AI Error: ${err.message}"
                }
            }
        }
    }

    private fun updateStrip() {
        statusStrip.text = when {
            isAiMode -> "AI Prompt: ${if (aiPromptBuffer.isEmpty()) "(type question on keys)" else aiPromptBuffer} ${if (aiLastAnswer.isNotEmpty()) "| Ans: $aiLastAnswer" else ""}"
            isMorseMode -> "Morse Buffer: ${if (morseBuffer.isEmpty()) "(tap . or hold -)" else morseBuffer}"
            isBanglaMode -> "বাংলা ফনেটিক: ${if (phoneticBuffer.isEmpty()) "Ready" else "${phoneticBuffer} → ${BanglaPhoneticEngine.convert(phoneticBuffer.toString())}"}"
            else -> "KeyForge IME · =Calc · Stego · Morse · Ask AI"
        }
    }

    private fun makeChipBtn(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(6).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
