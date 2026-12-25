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
    private lateinit var heightRow: LinearLayout
    private lateinit var handRow: LinearLayout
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
                text = "K"
                textSize = 22f
                gravity = Gravity.CENTER
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(Color.parseColor("#090B10"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F59E0B"))
                    cornerRadius = dp(12).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                    marginEnd = dp(12)
                }
            })

            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "KeyForge Smart Keyboard"
                    textSize = 21f
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(Color.WHITE)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "3D Keycaps · Bangla Phonetic · AI · Stego · Morse"
                    textSize = 12f
                    setTextColor(Color.parseColor("#94A3B8"))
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
            addView(makeBtn("Step 1: Enable KeyForge in Settings", "#F59E0B", "#090B10") {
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
            hint = "এখানে ট্যাপ করে টেস্ট করুন: বাংলা ফনেটিক, =250*4, =100usd, /pass + Space..."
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

        // 3. Visual Theme Selector
        val themeScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        themeStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        themeScroll.addView(themeStrip)
        val themeCard = makeCard().apply {
            addView(sectionTitle("৩. কীবোর্ড থিম (5 Themes)"))
            addView(themeScroll)
        }

        // 4. Layout & Preferences Card
        heightRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        handRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val prefsCard = makeCard().apply {
            addView(sectionTitle("৪. সাইজ, এক হাত মোড ও সেটিংস"))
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
                    "• Mic বাটন  →  অফলাইন/অনলাইন ভয়েস টাইপিং (বাংলা ও ইংরেজি)",
                    "• Smart Predictions  →  অটো ওয়ার্ড সাজেশন ও নতুন শব্দ মনে রাখা",
                    "• Auto Numpad  →  ফোন/OTP/নম্বর ফিল্ডে অটো বড় নামপ্যাড",
                    "• App Context Strip  →  Browser/Code/Chat অনুযায়ী স্মার্ট শর্টকাট",
                    "• Macro ট্যাব  →  উপরের ম্যানেজার থেকে বানানো ১-ট্যাপ স্নিপেট",
                    "• =250*4+120  →  =Calc বাটনে চাপলেই উত্তর বসবে",
                    "• =100usd / eur / gbp / sar / aed / inr  →  BDT কনভার্ট",
                    "• =36c / 98f / 10km / 5mi / 70kg / 6ft  →  ইউনিট কনভার্ট",
                    "• /pass, /inv, /date, /time, /bd, /id + Space  →  অটো এক্সপ্যান্ড",
                    "• Swipe SPACE  →  কার্সার ডানে-বামে স্লাইড করুন",
                    "• Double-Space  →  বাক্য শেষে অটো ডট (. ) বসবে",
                    "• Swipe Left on ⌫  →  পুরো শব্দ একসাথে মুছুন",
                    "• Double-tap ⇧  →  Caps Lock চালু করুন",
                    "• Long-press যেকোনো অক্ষর  →  দ্রুত সংখ্যা/চিহ্ন টাইপ",
                    "• Stego ট্যাব  →  অদৃশ্য ইউনিকোডে গোপন মেসেজ লুকান/পড়ুন",
                    "• Font ট্যাব  →  𝐁𝐨𝐥𝐝, 𝐼𝑡𝑎𝑙𝑖𝑐, 𝙼𝚘𝚗𝚘, Sᴍᴀʟʟ, Ⓑⓤⓑ ফন্টে টাইপ"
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
                    setStroke(dp(if (selected) 2 else 1), if (selected) Color.parseColor("#F59E0B") else t.border)
                }
                layoutParams = LinearLayout.LayoutParams(dp(92), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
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
                    textSize = 11.5f
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(t.keyText)
                })
                setOnClickListener {
                    ImePrefs.setThemeId(this@MainActivity, t.id)
                    renderThemes()
                }
            }
            themeStrip.addView(card)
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
            setTextColor(if (active) Color.parseColor("#090B10") else Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#F59E0B") else Color.parseColor("#0B0E14"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), if (active) Color.parseColor("#F59E0B") else Color.parseColor("#2A3447"))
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
        keyStatsView.text = "Keys: $total  ·  AI: $aiName  ·  Macros: $macroCount  ·  Learned: $learnedCount  ·  Theme: ${KeyThemes.byId(ImePrefs.getThemeId(this)).name}"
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
