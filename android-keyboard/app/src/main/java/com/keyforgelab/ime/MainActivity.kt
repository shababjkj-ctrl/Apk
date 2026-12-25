package com.keyforgelab.ime

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusBanner: TextView
    private lateinit var keyStatsView: TextView
    private lateinit var themeStrip: LinearLayout
    private lateinit var styleStrip: LinearLayout
    private lateinit var heightRow: LinearLayout
    private lateinit var handRow: LinearLayout
    private lateinit var banglaLayoutRow: LinearLayout
    private lateinit var macroListLayout: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#090B10"))
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(32))
        }

        // Brand Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))

            addView(TextView(this@MainActivity).apply {
                text = ">_"
                textSize = 18f
                gravity = Gravity.CENTER
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.parseColor("#010814"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00A8FF"))
                    cornerRadius = dp(4).toFloat()
                    setStroke(dp(1), Color.parseColor("#5CD1FF"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                    marginEnd = dp(12)
                }
            })

            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "KeyForge Terminal IME"
                    textSize = 20f
                    setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                    setTextColor(Color.parseColor("#38BDF8"))
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Blue Hacker Keycaps · Ridmik বাংলা · AI"
                    textSize = 11.5f
                    setTypeface(Typeface.MONOSPACE)
                    setTextColor(Color.parseColor("#60A5FA"))
                })
            })
        }

        statusBanner = TextView(this).apply {
            textSize = 13f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = cardBg("#131823", "#2A3447", 12)
        }

        keyStatsView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }

        // 1. Activation Card
        val setupCard = makeCard().apply {
            addView(sectionTitle("১. ফোনে কীবোর্ড চালু ও সিলেক্ট করুন"))
            addView(makeBtn("Step 1: Enable KeyForge in Settings", "#00A8FF", "#010814") {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            })
            addView(spacer(9))
            addView(makeBtn("Step 2: Select KeyForge Keyboard", "#1F2937", "#F8FAFC") {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            })
        }

        // 2. Live Test Pad Card
        val testInput = EditText(this).apply {
            hint = "এখানে ট্যাপ করে টেস্ট করুন: বাংলা ফনেটিক, ইমোজি, ফন্ট, AI, /pass + Space..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 14f
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = cardBg("#090B10", "#2A3447", 10)
        }
        val testCard = makeCard().apply {
            addView(sectionTitle("২. লাইভ টেস্ট প্যাড"))
            addView(testInput)
        }

        // 3. Visual Theme & Button Style Selector
        val themeScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        themeStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        themeScroll.addView(themeStrip)
        val styleScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        styleStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        styleScroll.addView(styleStrip)
        val themeCard = makeCard().apply {
            addView(sectionTitle("৩. কীবোর্ড থিম ও বাটন স্টাইল"))
            addView(subLabel("থিম বাছাই করুন (8 Themes · Hacker Blue ডিফল্ট নীল)"))
            addView(themeScroll)
            addView(spacer(12))
            addView(subLabel("বাটন স্টাইল বাছাই করুন (9 Button Styles)"))
            addView(styleScroll)
        }

        // 4. Layout & Preferences Card
        heightRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        handRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        banglaLayoutRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val prefsCard = makeCard().apply {
            addView(sectionTitle("৪. সাইজ, বাংলা লেআউট ও সেটিংস"))
            addView(subLabel("বাংলা কীবোর্ড লেআউট (Ridmik স্টাইল)"))
            addView(banglaLayoutRow)
            addView(spacer(10))
            addView(subLabel("Keyboard Height"))
            addView(heightRow)
            addView(spacer(10))
            addView(subLabel("One-Handed Layout"))
            addView(handRow)
            addView(spacer(10))
            addView(makeSwitchRow("Haptic Vibration Feedback", ImePrefs.isHapticEnabled(this@MainActivity)) {
                ImePrefs.setHapticEnabled(this@MainActivity, it)
            })
            addView(makeSwitchRow("Key Click Sound", ImePrefs.isSoundEnabled(this@MainActivity)) {
                ImePrefs.setSoundEnabled(this@MainActivity, it)
            })
            addView(makeSwitchRow("Floating Key Popup Preview", ImePrefs.isPopupEnabled(this@MainActivity)) {
                ImePrefs.setPopupEnabled(this@MainActivity, it)
            })
            addView(makeSwitchRow("Dedicated Number Row (1–0)", ImePrefs.isNumberRowEnabled(this@MainActivity)) {
                ImePrefs.setNumberRowEnabled(this@MainActivity, it)
            })
            addView(makeSwitchRow("Show Bangla Key Hints", ImePrefs.isBanglaHintsEnabled(this@MainActivity)) {
                ImePrefs.setBanglaHintsEnabled(this@MainActivity, it)
            })
            addView(makeSwitchRow("Auto-Capitalize Sentence Start", ImePrefs.isAutoCapEnabled(this@MainActivity)) {
                ImePrefs.setAutoCapEnabled(this@MainActivity, it)
            })
            addView(makeSwitchRow("Double-Space for Period (. )", ImePrefs.isDoubleSpaceDotEnabled(this@MainActivity)) {
                ImePrefs.setDoubleSpaceDotEnabled(this@MainActivity, it)
            })
        }

        // 5. Universal Multi-Provider AI Setup Card
        var selectedProvider = AiProvider.byId(ImePrefs.getAiProvider(this))

        val providerScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val providerStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        providerScroll.addView(providerStrip)

        val tokenInput = EditText(this).apply {
            hint = "Paste API Token (${selectedProvider.tokenHint})"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(ImePrefs.getToken(this@MainActivity))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = cardBg("#090B10", "#2A3447", 10)
        }

        val modelInput = EditText(this).apply {
            hint = "Model (e.g., ${selectedProvider.defaultModel})"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setText(ImePrefs.getAiModel(this@MainActivity))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#090B10", "#2A3447", 10)
        }

        val urlInput = EditText(this).apply {
            hint = "Endpoint URL (${selectedProvider.defaultUrl})"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setText(ImePrefs.getAiBaseUrl(this@MainActivity))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#090B10", "#2A3447", 10)
        }

        val aiStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(8), 0, 0)
            text = "যেকোনো AI টোকেন (Gemini, ChatGPT, OpenRouter, Groq, Grok/xAI, DeepSeek, Claude বা Custom API) বসিয়ে Save ও Test AI চাপুন।"
        }

        fun renderAiProviders() {
            providerStrip.removeAllViews()
            AiProvider.values().forEach { p ->
                val active = p == selectedProvider
                providerStrip.addView(TextView(this@MainActivity).apply {
                    text = p.label
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(if (active) Color.parseColor("#090B10") else Color.parseColor("#CBD5E1"))
                    background = GradientDrawable().apply {
                        setColor(if (active) Color.parseColor("#38BDF8") else Color.parseColor("#0B0E14"))
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(1), if (active) Color.parseColor("#38BDF8") else Color.parseColor("#2A3447"))
                    }
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = dp(6)
                    }
                    setOnClickListener {
                        selectedProvider = p
                        tokenInput.hint = "Paste ${p.label} API Token (${p.tokenHint})"
                        modelInput.setText(p.defaultModel)
                        urlInput.setText(p.defaultUrl)
                        urlInput.visibility = if (p == AiProvider.CUSTOM) View.VISIBLE else View.GONE
                        aiStatus.text = "${p.label} সিলেক্ট হয়েছে — টোকেন পেস্ট করে Save করুন।"
                        renderAiProviders()
                    }
                })
            }
            urlInput.visibility = if (selectedProvider == AiProvider.CUSTOM) View.VISIBLE else View.GONE
        }
        renderAiProviders()

        fun saveAiConfig(): String {
            val rawToken = tokenInput.text.toString().trim()
            val detected = AiProvider.detectFromToken(rawToken, selectedProvider)
            var note = ""
            if (detected != null && detected != selectedProvider && (selectedProvider != AiProvider.CUSTOM || detected == AiProvider.XAI)) {
                selectedProvider = detected
                modelInput.setText(detected.defaultModel)
                urlInput.setText(detected.defaultUrl)
                renderAiProviders()
                note = " (Auto-detected: ${detected.label})"
            }
            ImePrefs.setAiProvider(this@MainActivity, selectedProvider.id)
            ImePrefs.setToken(this@MainActivity, rawToken)
            ImePrefs.setAiModel(this@MainActivity, modelInput.text.toString())
            ImePrefs.setAiBaseUrl(this@MainActivity, urlInput.text.toString())
            updateImeStatus()
            return note
        }

        val aiBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makeBtn("Save Token", "#38BDF8", "#090B10") {
                val note = saveAiConfig()
                aiStatus.text = "${selectedProvider.label} টোকেন ও মডেল সেভ হয়েছে!$note"
                Toast.makeText(this@MainActivity, "AI settings saved!", Toast.LENGTH_SHORT).show()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            })
            addView(makeBtn("Test AI", "#1F2937", "#F8FAFC") {
                val note = saveAiConfig()
                aiStatus.text = "Testing ${selectedProvider.label}...$note"
                AiClient.ask(this@MainActivity, "Say 'AI Working!' in Bengali in 1 short sentence.") { res ->
                    runOnUiThread {
                        res.onSuccess { ans -> aiStatus.text = "✓ (${selectedProvider.label}) $ans" }
                            .onFailure { err -> aiStatus.text = "Error: ${err.message}" }
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }

        val aiCard = makeCard().apply {
            addView(sectionTitle("৫. Universal AI Token সেটআপ (যেকোনো AI)"))
            addView(subLabel("প্রোভাইডার বাছাই করুন (টোকেন পেস্ট করলে অটো-ডিটেক্টও করবে)"))
            addView(providerScroll)
            addView(spacer(9))
            addView(tokenInput)
            addView(spacer(8))
            addView(modelInput)
            addView(spacer(8))
            addView(urlInput)
            addView(spacer(10))
            addView(aiBtnRow)
            addView(aiStatus)
        }

        // 6. Custom Macro Manager Card
        val macroTitleInput = EditText(this).apply {
            hint = "Macro Title (e.g., Address, Email, bKash)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 13f
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#090B10", "#2A3447", 10)
        }
        val macroTextInput = EditText(this).apply {
            hint = "Text to insert in 1 tap..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 13f
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#090B10", "#2A3447", 10)
        }
        macroListLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val macroCard = makeCard().apply {
            addView(sectionTitle("৬. কাস্টম ম্যাক্রো ম্যানেজার (One-Tap Macro)"))
            addView(subLabel("কীবোর্ডের 'Macro' বাটনে চাপলেই এগুলো ১-ট্যাপে টাইপ হবে (সর্বোচ্চ ২৪টি)"))
            addView(macroTitleInput)
            addView(spacer(7))
            addView(macroTextInput)
            addView(spacer(8))
            addView(makeBtn("+ Add Macro", "#10B981", "#090B10") {
                val title = macroTitleInput.text.toString().trim()
                val text = macroTextInput.text.toString()
                if (title.isEmpty() || text.isBlank()) {
                    Toast.makeText(this@MainActivity, "Title এবং Text দুটিই লিখুন", Toast.LENGTH_SHORT).show()
                } else {
                    val list = ImePrefs.getMacros(this@MainActivity)
                    list.add(0, ImePrefs.MacroItem(title, text))
                    ImePrefs.setMacros(this@MainActivity, list)
                    macroTitleInput.setText("")
                    macroTextInput.setText("")
                    renderMacros()
                    updateImeStatus()
                    Toast.makeText(this@MainActivity, "Macro added!", Toast.LENGTH_SHORT).show()
                }
            })
            addView(spacer(10))
            addView(macroListLayout)
        }

        // 7. Pro Shortcuts Cheat Sheet
        val cheatCard = makeCard().apply {
            addView(sectionTitle("৭. গোপন শর্টকাট ও আনকমন ফিচারস"))
            addView(TextView(this@MainActivity).apply {
                textSize = 12.5f
                setLineSpacing(dp(4).toFloat(), 1f)
                setTextColor(Color.parseColor("#CBD5E1"))
                text = listOf(
                    "• বাংলা বাটন  →  Ridmik স্টাইল সরাসরি বাংলা (প্রভাত / জাতীয়) ও ফনেটিক",
                    "• AI বাটন  →  বাংলা/ইংরেজি প্রশ্ন লিখুন, Paste, Edit, Del All ও Copy Ans",
                    "• Mic বাটন  →  ভয়েস টাইপিং (বাংলা ও ইংরেজি, AI-তেও কাজ করে)",
                    "• Clip বাটন  →  সব কপি করা লেখা ও পিন করা স্নিপেট",
                    "• ☺ বাটন  →  ১,১০০+ স্মুথ ইমোজি (৮টি ক্যাটাগরি + Combos + Art + ×3/×5)",
                    "• Font বাটন  →  ১৮টি স্টাইলিশ ফন্টে সরাসরি টাইপ করুন",
                    "• Smart Predictions  →  অটো ওয়ার্ড সাজেশন ও নতুন শব্দ মনে রাখা",
                    "• Auto Numpad  →  ফোন/OTP/নম্বর ফিল্ডে অটো বড় নামপ্যাড",
                    "• /pass, /inv, /date, /time, /bd, /id + Space  →  অটো এক্সপ্যান্ড",
                    "• Swipe SPACE  →  কার্সার ডানে-বামে স্লাইড করুন",
                    "• Double-Space  →  বাক্য শেষে অটো ডট (. ) বসবে",
                    "• Swipe Left on ⌫  →  পুরো শব্দ একসাথে মুছুন",
                    "• Double-tap ⇧  →  Caps Lock চালু করুন",
                    "• Long-press যেকোনো অক্ষর  →  দ্রুত সংখ্যা/চিহ্ন টাইপ"
                ).joinToString("\n")
            })
        }

        container.addView(header)
        container.addView(statusBanner)
        container.addView(keyStatsView)
        container.addView(spacer(12))
        container.addView(setupCard)
        container.addView(spacer(12))
        container.addView(testCard)
        container.addView(spacer(12))
        container.addView(themeCard)
        container.addView(spacer(12))
        container.addView(prefsCard)
        container.addView(spacer(12))
        container.addView(aiCard)
        container.addView(spacer(12))
        container.addView(macroCard)
        container.addView(spacer(12))
        container.addView(cheatCard)

        rootScroll.addView(container)
        setContentView(rootScroll)

        renderThemes()
        renderStyles()
        renderBanglaLayoutRow()
        renderHeightRow()
        renderHandRow()
        renderMacros()
    }

    override fun onResume() {
        super.onResume()
        updateImeStatus()
    }

    private fun renderThemes() {
        themeStrip.removeAllViews()
        val current = ImePrefs.getThemeId(this)
        KeyThemes.ALL.forEach { t ->
            val selected = t.id == current
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(t.canvasBg)
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(if (selected) 2 else 1), if (selected) t.accentTop else t.border)
                }
                layoutParams = LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, dp(6))
                    addView(swatch(t.keyTop, t.border))
                    addView(swatch(t.accentTop, t.accentLip))
                })
                addView(TextView(this@MainActivity).apply {
                    text = t.name + if (selected) " ✓" else ""
                    textSize = 11.2f
                    maxLines = 1
                    setTypeface(
                        if (t.id == KeyThemes.CYBER_BLUE.id || t.id == KeyThemes.CYBERDECK.id || t.id == KeyThemes.MATRIX.id) Typeface.MONOSPACE else Typeface.DEFAULT,
                        Typeface.BOLD
                    )
                    setTextColor(t.keyText)
                })
                setOnClickListener {
                    ImePrefs.setThemeId(this@MainActivity, t.id)
                    renderThemes()
                    renderStyles()
                    updateImeStatus()
                }
            }
            themeStrip.addView(card)
        }
    }

    private fun renderStyles() {
        styleStrip.removeAllViews()
        val currentStyleId = ImePrefs.getKeyStyleId(this)
        val activeTheme = KeyThemes.byId(ImePrefs.getThemeId(this))
        val density = resources.displayMetrics.density

        KeyStyle.ALL.forEach { st ->
            val selected = st.id == currentStyleId
            val isHacker = KeyStyleRenderer.isHackerStyle(st, activeTheme)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(10), dp(10), dp(9))
                background = GradientDrawable().apply {
                    setColor(activeTheme.canvasBg)
                    cornerRadius = if (st == KeyStyle.TERMINAL || st == KeyStyle.SHARP) dp(4).toFloat() else dp(10).toFloat()
                    setStroke(
                        dp(if (selected) 2 else 1),
                        if (selected) activeTheme.accentTop else activeTheme.border
                    )
                }
                layoutParams = LinearLayout.LayoutParams(dp(118), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }

                // Live miniature keycap preview row
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, dp(7))
                    addView(miniKeyCap("অ", st, activeTheme, density, isAccent = false))
                    addView(miniKeyCap("K", st, activeTheme, density, isAccent = false))
                    addView(miniKeyCap("↵", st, activeTheme, density, isAccent = true))
                })

                addView(TextView(this@MainActivity).apply {
                    text = st.label + if (selected) " ✓" else ""
                    textSize = 11f
                    maxLines = 1
                    setTypeface(if (isHacker) Typeface.MONOSPACE else Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(activeTheme.keyText)
                })
                addView(TextView(this@MainActivity).apply {
                    text = st.bnHint
                    textSize = 10f
                    maxLines = 1
                    setTextColor(activeTheme.hintText)
                })

                setOnClickListener {
                    ImePrefs.setKeyStyleId(this@MainActivity, st.id)
                    renderStyles()
                    updateImeStatus()
                }
            }
            styleStrip.addView(card)
        }
    }

    private fun miniKeyCap(
        label: String,
        style: KeyStyle,
        theme: KeyTheme,
        density: Float,
        isAccent: Boolean
    ): TextView = TextView(this).apply {
        val isHacker = KeyStyleRenderer.isHackerStyle(style, theme)
        text = label
        textSize = 11.5f
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTypeface(if (isHacker) Typeface.MONOSPACE else Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(if (isAccent) theme.accentText else theme.keyText)
        setPadding(0, 0, 0, dp(KeyStyleRenderer.lipOffsetDp(style)))
        background = KeyStyleRenderer.build(
            density = density,
            style = style,
            theme = theme,
            topColor = if (isAccent) theme.accentTop else theme.keyTop,
            lipColor = if (isAccent) theme.accentLip else theme.keyLip,
            pressedColor = if (isAccent) theme.accentPressed else theme.keyPressed,
            strokeColor = theme.border,
            baseRadiusDp = 6,
            isAccent = isAccent,
            isMod = false
        )
        layoutParams = LinearLayout.LayoutParams(dp(28), dp(26)).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }
    }

    private fun swatch(color: Int, stroke: Int): View = View(this).apply {
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(6).toFloat()
            setStroke(dp(1), stroke)
        }
        layoutParams = LinearLayout.LayoutParams(dp(22), dp(18)).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }
    }

    private fun renderBanglaLayoutRow() {
        banglaLayoutRow.removeAllViews()
        val current = ImePrefs.getBanglaLayout(this)
        listOf("probhat" to "প্রভাত (Probhat)", "jatiyo" to "জাতীয় (Jatiyo)").forEach { (id, label) ->
            banglaLayoutRow.addView(makeSegmentBtn(label, current == id) {
                ImePrefs.setBanglaLayout(this, id)
                renderBanglaLayoutRow()
                updateImeStatus()
            })
        }
    }

    private fun renderHeightRow() {
        heightRow.removeAllViews()
        val current = ImePrefs.getHeightMode(this)
        listOf("compact" to "Compact", "normal" to "Normal", "tall" to "Tall").forEach { (id, label) ->
            heightRow.addView(makeSegmentBtn(label, current == id) {
                ImePrefs.setHeightMode(this, id)
                renderHeightRow()
            })
        }
    }

    private fun renderHandRow() {
        handRow.removeAllViews()
        val current = ImePrefs.getHandMode(this)
        listOf("full" to "Full Width", "left" to "Left Hand", "right" to "Right Hand").forEach { (id, label) ->
            handRow.addView(makeSegmentBtn(label, current == id) {
                ImePrefs.setHandMode(this, id)
                renderHandRow()
            })
        }
    }

    private fun renderMacros() {
        macroListLayout.removeAllViews()
        val macros = ImePrefs.getMacros(this)
        if (macros.isEmpty()) {
            macroListLayout.addView(TextView(this).apply {
                text = "কোনো কাস্টম ম্যাক্রো সেভ করা নেই।"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(dp(4), dp(4), dp(4), dp(4))
            })
            return
        }
        macros.forEachIndexed { index, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(10), dp(9))
                background = cardBg("#090B10", "#2A3447", 10)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }

                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8)
                    }
                    addView(TextView(this@MainActivity).apply {
                        text = item.title
                        textSize = 12.5f
                        setTypeface(Typeface.DEFAULT_BOLD)
                        setTextColor(Color.parseColor("#34D399"))
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = item.text
                        textSize = 11.5f
                        maxLines = 2
                        setTextColor(Color.parseColor("#CBD5E1"))
                    })
                })

                addView(TextView(this@MainActivity).apply {
                    text = "✕"
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(Color.parseColor("#F87171"))
                    background = cardBg("#1F1215", "#7F1D1D", 8)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                    setOnClickListener {
                        val updated = ImePrefs.getMacros(this@MainActivity)
                        if (index in updated.indices) {
                            updated.removeAt(index)
                            ImePrefs.setMacros(this@MainActivity, updated)
                            renderMacros()
                            updateImeStatus()
                        }
                    }
                })
            }
            macroListLayout.addView(row)
        }
    }

    private fun makeSegmentBtn(label: String, active: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (active) Color.parseColor("#010814") else Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#00A8FF") else Color.parseColor("#07101F"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), if (active) Color.parseColor("#5CD1FF") else Color.parseColor("#1E3A5F"))
            }
            setPadding(dp(8), dp(9), dp(8), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSwitchRow(label: String, initial: Boolean, onToggle: (Boolean) -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 13f
                setTextColor(Color.parseColor("#E2E8F0"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Switch(this@MainActivity).apply {
                isChecked = initial
                setOnCheckedChangeListener { _, checked -> onToggle(checked) }
            })
        }
    }

    private fun updateImeStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val activeId = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val active = activeId.contains(packageName)

        when {
            active -> {
                statusBanner.text = "● KeyForge Active ✓ — যেকোনো অ্যাপে এখন ব্যবহার করতে পারবেন"
                statusBanner.setTextColor(Color.parseColor("#4ADE80"))
            }
            enabled -> {
                statusBanner.text = "● Enabled ✓ — এবার Step 2 চেপে KeyForge সিলেক্ট করুন"
                statusBanner.setTextColor(Color.parseColor("#FBBF24"))
            }
            else -> {
                statusBanner.text = "● Not Enabled — Step 1 চেপে Settings থেকে চালু করুন"
                statusBanner.setTextColor(Color.parseColor("#F87171"))
            }
        }
        val total = ImePrefs.getTotalKeyCount(this)
        val macroCount = ImePrefs.getMacros(this).size
        val learnedCount = ImePrefs.getLearnedWords(this).size
        val aiName = AiProvider.byId(ImePrefs.getAiProvider(this)).label
        val themeName = KeyThemes.byId(ImePrefs.getThemeId(this)).name
        val styleName = KeyStyle.byId(ImePrefs.getKeyStyleId(this)).label
        val bnLayoutName = if (ImePrefs.getBanglaLayout(this) == "jatiyo") "Jatiyo" else "Probhat"
        keyStatsView.text = "Keys: $total · AI: $aiName · BN: $bnLayoutName · Theme: $themeName · Style: $styleName"
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(15), dp(16), dp(15))
        background = cardBg("#131823", "#2A3447", 14)
    }

    private fun cardBg(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.parseColor(strokeHex))
        }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(Color.parseColor("#F8FAFC"))
        setPadding(0, 0, 0, dp(10))
    }

    private fun subLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 11.5f
        setTextColor(Color.parseColor("#94A3B8"))
        setPadding(0, 0, 0, dp(6))
    }

    private fun makeBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { onClick() }
        }

    private fun spacer(dpHeight: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(dpHeight)
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
