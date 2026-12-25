package com.keyforgelab.ime

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

class KeyForgeIME : InputMethodService() {

    private enum class DrawerMode {
        NONE, AI, MACRO, CLIPBOARD, EMOJI, FONT, EDIT, STEGO, MORSE
    }

    private enum class EmojiTab {
        SMILEYS, PEOPLE, ROLES, TONES, ANIMALS, FOOD, TRAVEL, ACTIVITY, OBJECTS, SYMBOLS, FLAGS, COMBOS, ART
    }

    private enum class AppContext {
        GENERAL, DEV, CHAT
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private var theme: KeyTheme = KeyThemes.MONO_PRO
    private var cachedKeyStyle: KeyStyle = KeyStyle.LUXE
    private var cachedBanglaLayout: String = "probhat"
    private var activeDrawer: DrawerMode = DrawerMode.NONE
    private var emojiTab: EmojiTab = EmojiTab.SMILEYS
    private var activeFont: FancyFont = FancyFont.NORMAL
    private var appContext: AppContext = AppContext.GENERAL
    private var isNumpadMode = false

    private var isBanglaMode = false       // Phonetic (Avro) mode
    private var isDirectBangla = false     // Direct native Bangla keys (ক খ গ...)
    private var isBanglaVowelPage = false  // Page 2 of direct Bangla (অ আ ই... / ১ ২ ৩...)
    private var emojiRepeat = 1            // Burst repeat (1, 3, or 5)
    private var isShifted = false
    private var isCapsLock = false
    private var isSymbols = false
    private var isSymbolsPage2 = false

    private val phoneticBuffer = StringBuilder()
    private val enWordBuffer = StringBuilder()
    private val aiPromptBuffer = StringBuilder()
    private var aiLastAnswer = ""
    private var aiStatusMsg = ""
    private val morseBuffer = StringBuilder()
    private var morseDownMs = 0L
    private var lastSpaceTapMs = 0L

    private val aiPromptReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val updated = intent?.getStringExtra(AiTextActivity.EXTRA_TEXT) ?: return
            phoneticBuffer.clear()
            aiPromptBuffer.clear()
            aiPromptBuffer.append(updated)
            updateAiPromptDisplay()
            refreshStrip()
        }
    }

    private val voiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val spoken = intent?.getStringExtra(VoiceInputActivity.EXTRA_TEXT)?.trim()
            if (!spoken.isNullOrEmpty()) {
                if (activeDrawer == DrawerMode.AI) {
                    flushPhoneticIntoAi()
                    if (aiPromptBuffer.isNotEmpty() && !aiPromptBuffer.endsWith(" ")) aiPromptBuffer.append(" ")
                    aiPromptBuffer.append(spoken)
                    aiLastAnswer = ""
                    updateAiPromptDisplay()
                    refreshStrip()
                } else {
                    commitPlainText("$spoken ")
                    showStatus("Voice: $spoken")
                }
            }
        }
    }

    private lateinit var rootOuter: LinearLayout
    private lateinit var deckFrame: LinearLayout
    private lateinit var toolbarRow: LinearLayout
    private lateinit var stripRow: LinearLayout
    private lateinit var drawerContainer: FrameLayout
    private lateinit var keysContainer: LinearLayout
    private var statusTextView: TextView? = null
    private var aiOutputView: TextView? = null
    private var aiAnswerView: TextView? = null

    // Performance caches to keep fast typing silky smooth
    private var audioManager: AudioManager? = null
    private var cachedHaptic = true
    private var cachedSound = false
    private var cachedPopup = true
    private var cachedAutoCap = true
    private var cachedDoubleSpaceDot = true
    private var pendingKeyCount = 0

    // Track letter, Bangla shift & shift views so Shift updates happen in-place without rebuilding the keyboard
    private val letterKeyLabels = mutableListOf<Pair<String, TextView>>()
    private val banglaShiftViews = mutableListOf<Triple<String, TextView, TextView?>>()
    private var shiftKeyFrame: FrameLayout? = null
    private var shiftKeyLabel: TextView? = null
    private var popupAccentBg: GradientDrawable? = null

    private var clipboardManager: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncCurrentClipToHistory()
        if (activeDrawer == DrawerMode.CLIPBOARD) {
            mainHandler.post { renderDrawerContent() }
        }
    }

    private fun readCurrentClip(): String? {
        return try {
            val primary = clipboardManager?.primaryClip ?: return null
            if (primary.itemCount <= 0) return null
            primary.getItemAt(0)?.coerceToText(this)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun syncCurrentClipToHistory() {
        val clip = readCurrentClip() ?: return
        ImePrefs.addRecentClip(this, clip)
    }

    // Floating key popup preview
    private var keyPopup: PopupWindow? = null
    private var keyPopupText: TextView? = null

    // Backspace hold-to-repeat + swipe word delete
    private var backspaceHeld = false
    private var backspaceDownX = 0f
    private var backspaceSwiped = false
    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (backspaceHeld && !backspaceSwiped) {
                performBackspace()
                mainHandler.postDelayed(this, 60)
            }
        }
    }

    // Spacebar swipe cursor control
    private var spaceLastStepX = 0f
    private var spaceMoved = false

    // Double-tap Shift for Caps Lock
    private var lastShiftTapMs = 0L

    // Suppress composing clear when we ourselves commit
    private var selfUpdating = false

    private val banglaHintMap = mapOf(
        "q" to "ঙ", "w" to "য", "e" to "এ", "r" to "র", "t" to "ত",
        "y" to "য়", "u" to "উ", "i" to "ই", "o" to "অ", "p" to "প",
        "a" to "আ", "s" to "স", "d" to "দ", "f" to "ফ", "g" to "গ",
        "h" to "হ", "j" to "জ", "k" to "ক", "l" to "ল",
        "z" to "য", "x" to "ক্স", "c" to "চ", "v" to "ভ", "b" to "ব",
        "n" to "ন", "m" to "ম"
    )

    private val longPressAltMap = mapOf(
        "q" to "1", "w" to "2", "e" to "3", "r" to "4", "t" to "5",
        "y" to "6", "u" to "7", "i" to "8", "o" to "9", "p" to "0",
        "a" to "@", "s" to "#", "d" to "৳", "f" to "$", "g" to "%",
        "h" to "&", "j" to "-", "k" to "+", "l" to "=",
        "z" to "!", "x" to "?", "c" to ":", "v" to ";", "b" to "\"",
        "n" to "'", "m" to "/"
    )

    private val banglaKars = listOf("া", "ি", "ী", "ু", "ূ", "ৃ", "ে", "ৈ", "ো", "ৌ", "্", "ং", "ঃ", "ঁ", "।", "৳", "অ", "আ", "ই", "ঈ", "উ", "ঊ", "ঋ", "এ", "ঐ", "ও", "ঔ")

    // Ridmik Probhat (প্রভাত) exact normal -> Shift character map (all essential kars on main rows!)
    private val probhatShiftMap = mapOf(
        "দ" to "ধ", "ূ" to "ঊ", "ী" to "ঈ", "র" to "ড়", "ট" to "ঠ",
        "এ" to "ঐ", "ু" to "উ", "ি" to "ই", "ও" to "ঔ", "প" to "ফ",
        "া" to "অ", "স" to "ষ", "ড" to "ঢ", "ত" to "থ", "গ" to "ঘ",
        "হ" to "ঃ", "জ" to "ঝ", "ক" to "খ", "ল" to "ং", "ে" to "ৈ",
        "য়" to "য", "শ" to "ঢ়", "চ" to "ছ", "আ" to "ঋ", "ব" to "ভ",
        "ন" to "ণ", "ম" to "ঙ", "ো" to "ৌ",
        "।" to ",", "্" to "ঁ", "ৃ" to "ৎ"
    )
    // 1-tap যুক্তাক্ষর (Conjuncts) & quick rare chars strip just like Ridmik Keyboard
    private val probhatKarStrip = listOf(
        "ক্ষ", "জ্ঞ", "ত্র", "শ্র", "ন্ত", "ন্দ", "স্ত", "ক্ত", "ঙ্গ", "ত্ত",
        "দ্ধ", "স্থ", "প্র", "ক্র", "ব্র", "ন্ন", "ল্ল", "ম্ম", "ট্ট", "ষ্ণ",
        "ঞ্জ", "ঞ", "ৎ", "ঁ", "ং", "ঃ", "৳", ",", "?", "!",
        "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০"
    )

    // Ridmik Jatiyo (জাতীয় / National) normal -> Shift character map
    private val jatiyoShiftMap = mapOf(
        "ৌ" to "ঔ", "ৈ" to "ঐ", "া" to "অ", "ী" to "ঈ", "ূ" to "ঊ",
        "ব" to "ভ", "হ" to "ঃ", "গ" to "ঘ", "দ" to "ধ", "জ" to "ঝ",
        "ো" to "ও", "ে" to "এ", "্" to "আ", "ি" to "ই", "ু" to "উ",
        "প" to "ফ", "র" to "ড়", "ক" to "খ", "ত" to "থ", "চ" to "ছ",
        "ং" to "ঙ", "ম" to "শ", "ন" to "ণ", "ট" to "ঠ", "ল" to "ষ",
        "স" to "ড", "য" to "য়", "ড়" to "ঢ",
        "।" to "?", "," to "!", "ৃ" to "ঋ"
    )
    private val jatiyoKarStrip = listOf(
        "ক্ষ", "জ্ঞ", "ত্র", "শ্র", "ন্ত", "ন্দ", "স্ত", "ক্ত", "ঙ্গ", "ত্ত",
        "দ্ধ", "স্থ", "প্র", "ক্র", "ব্র", "ন্ন", "ল্ল", "ম্ম", "ট্ট", "ষ্ণ",
        "ঞ্জ", "ঞ", "ৎ", "ঁ", "ঢ়", "৳", "?", "!",
        "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০"
    )

    private fun currentBanglaShiftMap(): Map<String, String> =
        if (cachedBanglaLayout == "jatiyo") jatiyoShiftMap else probhatShiftMap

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

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
        refreshPerfCaches()
        val filter = IntentFilter(VoiceInputActivity.ACTION_VOICE_RESULT)
        val aiFilter = IntentFilter(AiTextActivity.ACTION_AI_PROMPT_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(voiceReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(aiPromptReceiver, aiFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(voiceReceiver, filter)
            registerReceiver(aiPromptReceiver, aiFilter)
        }
    }

    private fun refreshPerfCaches() {
        cachedKeyStyle = KeyStyle.byId(ImePrefs.getKeyStyleId(this))
        cachedBanglaLayout = ImePrefs.getBanglaLayout(this)
        cachedHaptic = ImePrefs.isHapticEnabled(this)
        cachedSound = ImePrefs.isSoundEnabled(this)
        cachedPopup = ImePrefs.isPopupEnabled(this)
        cachedAutoCap = ImePrefs.isAutoCapEnabled(this)
        cachedDoubleSpaceDot = ImePrefs.isDoubleSpaceDotEnabled(this)
    }

    private fun flushKeyCount() {
        if (pendingKeyCount > 0) {
            repeat(pendingKeyCount) { ImePrefs.incrementKeyCount(this) }
            pendingKeyCount = 0
        }
    }

    override fun onDestroy() {
        flushKeyCount()
        dismissKeyPopup()
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        try {
            unregisterReceiver(voiceReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(aiPromptReceiver)
        } catch (_: Exception) {
        }
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        theme = KeyThemes.byId(ImePrefs.getThemeId(this))

        rootOuter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(theme.canvasBg)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        deckFrame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(5), dp(4), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        // 1. Clean 6-Button Full-Width Toolbar (No scrolling needed!)
        toolbarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // 2. Smart Suggestion / Bangla Kar Strip
        val stripScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36)
            )
        }
        stripRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), 0, dp(5), 0)
        }
        stripScroll.addView(stripRow)

        // 3. Dynamic Feature Drawer Container
        drawerContainer = FrameLayout(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(4), dp(2), dp(4), dp(5))
            }
        }

        // 4. Sculpted Keys Container
        keysContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        deckFrame.addView(toolbarRow)
        deckFrame.addView(stripScroll)
        deckFrame.addView(drawerContainer)
        deckFrame.addView(keysContainer)

        setupPopupPreview()
        applyHandModeAndRebuild()
        return rootOuter
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!::rootOuter.isInitialized) return
        theme = KeyThemes.byId(ImePrefs.getThemeId(this))
        refreshPerfCaches()
        popupAccentBg = null
        phoneticBuffer.clear()
        enWordBuffer.clear()
        syncCurrentClipToHistory()

        val inputClass = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        isNumpadMode = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME

        val pkg = info?.packageName?.lowercase().orEmpty()
        appContext = when {
            pkg.contains("termux") || pkg.contains("vscode") || pkg.contains("acode") || pkg.contains("code") -> AppContext.DEV
            pkg.contains("whatsapp") || pkg.contains("orca") || pkg.contains("telegram") || pkg.contains("mms") || pkg.contains("messaging") -> AppContext.CHAT
            else -> AppContext.GENERAL
        }

        // Auto-capitalize at start of empty field or after sentence terminator
        if (ImePrefs.isAutoCapEnabled(this) && !isBanglaMode && !isNumpadMode) {
            val before = currentInputConnection?.getTextBeforeCursor(3, 0)?.toString().orEmpty()
            isShifted = before.isEmpty() || before.endsWith(". ") || before.endsWith("\n") || before.endsWith("? ") || before.endsWith("! ")
        } else {
            isShifted = false
        }

        applyHandModeAndRebuild()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        flushKeyCount()
        dismissKeyPopup()
        phoneticBuffer.clear()
        backspaceHeld = false
        mainHandler.removeCallbacks(backspaceRepeatRunnable)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (!selfUpdating && phoneticBuffer.isNotEmpty() && candidatesStart == -1 && candidatesEnd == -1) {
            phoneticBuffer.clear()
            refreshStrip()
        }
    }

    private fun applyHandModeAndRebuild() {
        rootOuter.removeAllViews()
        rootOuter.setBackgroundColor(theme.canvasBg)

        val handMode = ImePrefs.getHandMode(this)
        when (handMode) {
            "left" -> {
                rootOuter.addView(deckFrame.apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.82f)
                })
                rootOuter.addView(makeOneHandSideRail(toLeft = false))
            }
            "right" -> {
                rootOuter.addView(makeOneHandSideRail(toLeft = true))
                rootOuter.addView(deckFrame.apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.82f)
                })
            }
            else -> {
                rootOuter.addView(deckFrame.apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
            }
        }

        rebuildToolbar()
        refreshStrip()
        renderDrawerContent()
        rebuildKeys()
    }

    private fun makeOneHandSideRail(toLeft: Boolean): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.18f)

            addView(makeSideRailButton("⤢") {
                ImePrefs.setHandMode(this@KeyForgeIME, "full")
                applyHandModeAndRebuild()
            })
            addView(View(this@KeyForgeIME).apply {
                layoutParams = LinearLayout.LayoutParams(1, dp(10))
            })
            addView(makeSideRailButton(if (toLeft) "→" else "←") {
                ImePrefs.setHandMode(this@KeyForgeIME, if (toLeft) "left" else "right")
                applyHandModeAndRebuild()
            })
        }
    }

    private fun makeSideRailButton(symbol: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = symbol
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(theme.keyText)
            background = makeKey3D(theme.modTop, theme.modLip, theme.modPressed, theme.border, 10)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener {
                playFeedback(it)
                onClick()
            }
        }
    }

    private fun rebuildToolbar() {
        toolbarRow.removeAllViews()

        val langLabel = when {
            isDirectBangla -> "বাংলা"
            isBanglaMode -> "ফনেটিক"
            else -> "EN"
        }
        toolbarRow.addView(makeToolbarPill(langLabel, isDirectBangla || isBanglaMode) {
            commitPhonetic("")
            when {
                !isDirectBangla && !isBanglaMode -> {
                    isDirectBangla = true
                    isBanglaMode = false
                    isBanglaVowelPage = false
                    isSymbols = false
                }
                isDirectBangla -> {
                    isDirectBangla = false
                    isBanglaMode = true
                    isBanglaVowelPage = false
                    isSymbols = false
                }
                else -> {
                    isDirectBangla = false
                    isBanglaMode = false
                    isBanglaVowelPage = false
                    isSymbols = false
                }
            }
            rebuildToolbar()
            refreshStrip()
            rebuildKeys()
        })

        toolbarRow.addView(makeToolbarPill("AI", activeDrawer == DrawerMode.AI) {
            toggleDrawer(DrawerMode.AI)
        })

        toolbarRow.addView(makeToolbarPill("Mic", false) {
            val voiceIntent = Intent(this, VoiceInputActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(VoiceInputActivity.EXTRA_LANG, if (isDirectBangla || isBanglaMode) "bn-BD" else "en-US")
            }
            try {
                startActivity(voiceIntent)
            } catch (_: Exception) {
                showStatus("Voice input not available on this device.")
            }
        })

        toolbarRow.addView(makeToolbarPill("Clip", activeDrawer == DrawerMode.CLIPBOARD) {
            toggleDrawer(DrawerMode.CLIPBOARD)
        })

        toolbarRow.addView(makeToolbarPill("☺", activeDrawer == DrawerMode.EMOJI) {
            toggleDrawer(DrawerMode.EMOJI)
        })

        val fontLabel = if (activeFont == FancyFont.NORMAL) "Font" else "Aa*"
        toolbarRow.addView(makeToolbarPill(fontLabel, activeDrawer == DrawerMode.FONT || activeFont != FancyFont.NORMAL) {
            toggleDrawer(DrawerMode.FONT)
        })
    }

    private fun toggleDrawer(mode: DrawerMode) {
        activeDrawer = if (activeDrawer == mode) DrawerMode.NONE else mode
        rebuildToolbar()
        renderDrawerContent()
        refreshStrip()
    }

    private fun renderDrawerContent() {
        drawerContainer.removeAllViews()
        if (activeDrawer == DrawerMode.NONE) {
            drawerContainer.visibility = View.GONE
            return
        }
        drawerContainer.visibility = View.VISIBLE

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(theme.toolbarBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), theme.border)
            }
        }

        when (activeDrawer) {
            DrawerMode.AI -> buildAiDrawer(panel)
            DrawerMode.MACRO -> buildMacroDrawer(panel)
            DrawerMode.CLIPBOARD -> buildClipboardDrawer(panel)
            DrawerMode.EMOJI -> buildEmojiDrawer(panel)
            DrawerMode.FONT -> buildFontDrawer(panel)
            DrawerMode.EDIT -> buildEditDrawer(panel)
            DrawerMode.STEGO -> buildStegoDrawer(panel)
            DrawerMode.MORSE -> buildMorseDrawer(panel)
            DrawerMode.NONE -> {}
        }

        drawerContainer.addView(panel)
    }

    private fun openSettingsApp() {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            showStatus("Open KeyForge app from launcher.")
        }
    }

    private fun getLiveAiPromptText(): String {
        val pendingBn = if (isBanglaMode && phoneticBuffer.isNotEmpty()) {
            BanglaPhoneticEngine.convert(phoneticBuffer.toString())
        } else {
            ""
        }
        return aiPromptBuffer.toString() + pendingBn
    }

    private fun flushPhoneticIntoAi(suffix: String = "") {
        if (isBanglaMode && phoneticBuffer.isNotEmpty()) {
            aiPromptBuffer.append(BanglaPhoneticEngine.convert(phoneticBuffer.toString()))
            phoneticBuffer.clear()
        }
        if (suffix.isNotEmpty()) {
            aiPromptBuffer.append(suffix)
        }
    }

    private fun openAiTextModal(mode: String, text: String) {
        try {
            val intent = Intent(this, AiTextActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(AiTextActivity.EXTRA_MODE, mode)
                putExtra(AiTextActivity.EXTRA_TEXT, text)
            }
            startActivity(intent)
        } catch (_: Exception) {
            showStatus("Unable to open text editor.")
        }
    }

    private fun updateAiPromptDisplay() {
        val live = getLiveAiPromptText()
        aiOutputView?.text = if (live.isNotEmpty()) {
            live
        } else {
            "এখানে সরাসরি বাংলা/ইংরেজিতে লিখুন অথবা Paste চাপুন..."
        }
        aiAnswerView?.text = when {
            aiStatusMsg.isNotEmpty() -> aiStatusMsg
            aiLastAnswer.isNotEmpty() -> aiLastAnswer
            else -> ""
        }
    }

    private fun buildAiDrawer(panel: LinearLayout) {
        val provider = AiProvider.byId(ImePrefs.getAiProvider(this))
        val modelName = ImePrefs.getAiModel(this)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(4))
            addView(TextView(this@KeyForgeIME).apply {
                text = "${provider.label} · $modelName"
                textSize = 10f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(theme.accentTop)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(makeChip("Paste", false) {
                val clip = readCurrentClip()
                if (!clip.isNullOrEmpty()) {
                    flushPhoneticIntoAi()
                    if (aiPromptBuffer.isNotEmpty() && !aiPromptBuffer.endsWith(" ")) aiPromptBuffer.append(" ")
                    aiPromptBuffer.append(clip)
                    aiStatusMsg = ""
                    updateAiPromptDisplay()
                    refreshStrip()
                } else {
                    aiStatusMsg = "ক্লিপবোর্ডে কোনো লেখা নেই।"
                    updateAiPromptDisplay()
                }
            })
            addView(makeChip("Edit", false) {
                flushPhoneticIntoAi()
                openAiTextModal("prompt", aiPromptBuffer.toString())
            })
            addView(makeChip("Del All", false) {
                phoneticBuffer.clear()
                aiPromptBuffer.clear()
                aiStatusMsg = ""
                updateAiPromptDisplay()
                refreshStrip()
            })
            addView(makeChip("⚙", false) { openSettingsApp() })
        }

        // Box 1: Prompt Box
        val promptScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                bottomMargin = dp(4)
            }
            background = GradientDrawable().apply {
                setColor(theme.canvasBg)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), theme.border)
            }
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        val promptTv = TextView(this).apply {
            textSize = 12f
            setTextColor(theme.keyText)
            setTextIsSelectable(true)
            val live = getLiveAiPromptText()
            text = live.ifEmpty { "এখানে সরাসরি বাংলা/ইংরেজিতে লিখুন অথবা Paste চাপুন..." }
        }
        aiOutputView = promptTv
        promptScroll.addView(promptTv)

        // Box 2: Answer Box (always separately selectable & copyable!)
        val answerScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(60)
            ).apply {
                bottomMargin = dp(5)
            }
            background = GradientDrawable().apply {
                setColor(theme.modTop)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), theme.accentTop)
            }
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = if (aiLastAnswer.isNotEmpty() || aiStatusMsg.isNotEmpty()) View.VISIBLE else View.GONE
        }
        val answerTv = TextView(this).apply {
            textSize = 12f
            setTextColor(theme.keyText)
            setTextIsSelectable(true)
            text = aiStatusMsg.ifEmpty { aiLastAnswer }
        }
        aiAnswerView = answerTv
        answerScroll.addView(answerTv)

        val actionsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makeChip("Send", true) { runAi("ask") })
            addView(makeChip("Copy Ans", true) {
                if (aiLastAnswer.isNotEmpty()) {
                    clipboardManager?.setPrimaryClip(ClipData.newPlainText("KeyForge AI", aiLastAnswer))
                    ImePrefs.addRecentClip(this@KeyForgeIME, aiLastAnswer)
                    showStatus("AI উত্তর কপি হয়েছে!")
                }
            })
            addView(makeChip("Select Ans", false) {
                if (aiLastAnswer.isNotEmpty()) {
                    openAiTextModal("answer", aiLastAnswer)
                }
            })
            addView(makeChip("Insert", false) {
                if (aiLastAnswer.isNotEmpty()) {
                    commitPlainText(aiLastAnswer)
                    toggleDrawer(DrawerMode.NONE)
                }
            })
            addView(makeChip("Replace", false) {
                if (aiLastAnswer.isNotEmpty()) {
                    val before = currentInputConnection?.getTextBeforeCursor(500, 0)?.length ?: 0
                    val after = currentInputConnection?.getTextAfterCursor(500, 0)?.length ?: 0
                    currentInputConnection?.deleteSurroundingText(before, after)
                    commitPlainText(aiLastAnswer)
                    toggleDrawer(DrawerMode.NONE)
                }
            })
            addView(makeChip("From Box", false) {
                val boxText = currentInputConnection?.getTextBeforeCursor(500, 0)?.toString()?.trim().orEmpty()
                if (boxText.isNotEmpty()) {
                    flushPhoneticIntoAi()
                    aiPromptBuffer.clear()
                    aiPromptBuffer.append(boxText)
                    aiStatusMsg = ""
                    updateAiPromptDisplay()
                    refreshStrip()
                } else {
                    aiStatusMsg = "টাইপ বক্সে কোনো লেখা নেই।"
                    renderDrawerContent()
                }
            })
            addView(makeChip("Polish", false) { runAi("polish") })
            addView(makeChip("EN ↔ বাংলা", false) { runAi("translate") })
            addView(makeChip("Reply", false) { runAi("reply") })
            addView(makeChip("Clear All", false) {
                phoneticBuffer.clear()
                aiPromptBuffer.clear()
                aiLastAnswer = ""
                aiStatusMsg = ""
                renderDrawerContent()
                refreshStrip()
            })
        }
        actionsScroll.addView(row)

        panel.addView(header)
        panel.addView(promptScroll)
        panel.addView(answerScroll)
        panel.addView(actionsScroll)
    }

    private fun buildMacroDrawer(panel: LinearLayout) {
        val macros = ImePrefs.getMacros(this)
        panel.addView(TextView(this).apply {
            text = "Custom Macros (KeyForge অ্যাপে নতুন ম্যাক্রো যোগ বা ডিলিট করুন)"
            textSize = 11f
            setTextColor(theme.hintText)
            setPadding(dp(2), 0, dp(2), dp(6))
        })
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(110)
            )
        }
        val grid = GridLayout(this).apply { columnCount = 2 }
        if (macros.isEmpty()) {
            grid.addView(TextView(this).apply {
                text = "কোনো ম্যাক্রো সেভ করা নেই।"
                textSize = 12f
                setTextColor(theme.hintText)
            })
        } else {
            macros.forEach { m ->
                grid.addView(TextView(this).apply {
                    text = m.title
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(theme.keyText)
                    background = makeKey3D(theme.modTop, theme.modLip, theme.modPressed, theme.border, 8)
                    setPadding(dp(8), dp(9), dp(8), dp(9))
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                        setMargins(dp(2), dp(2), dp(2), dp(2))
                    }
                    setOnClickListener {
                        playFeedback(it)
                        commitPlainText(m.text)
                    }
                })
            }
        }
        scroll.addView(grid)
        panel.addView(scroll)
    }

    private fun buildClipboardDrawer(panel: LinearLayout) {
        syncCurrentClipToHistory()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(6))
            addView(TextView(this@KeyForgeIME).apply {
                text = "Clipboard Vault"
                textSize = 12f
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(theme.keyText)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(makeChip("Pin Current", true) {
                val clip = readCurrentClip()
                if (!clip.isNullOrEmpty()) {
                    val pins = ImePrefs.getPinnedClips(this@KeyForgeIME)
                    pins.remove(clip)
                    pins.add(0, clip)
                    ImePrefs.setPinnedClips(this@KeyForgeIME, pins)
                    renderDrawerContent()
                }
            })
            addView(makeChip("Clear Recent", false) {
                ImePrefs.clearRecentClips(this@KeyForgeIME)
                renderDrawerContent()
            })
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(116)
            )
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val pinned = ImePrefs.getPinnedClips(this)
        val recent = ImePrefs.getRecentClips(this).filterNot { pinned.contains(it) }

        if (pinned.isEmpty() && recent.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "কোনো কপি করা টেক্সট নেই।"
                textSize = 12f
                setTextColor(theme.hintText)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            })
        } else {
            pinned.forEachIndexed { idx, clip ->
                list.addView(makeClipRow("📌 $clip", clip, isPinned = true) {
                    val updated = ImePrefs.getPinnedClips(this).apply { removeAt(idx) }
                    ImePrefs.setPinnedClips(this, updated)
                    renderDrawerContent()
                })
            }
            recent.forEach { clip ->
                list.addView(makeClipRow(clip, clip, isPinned = false) {
                    val pins = ImePrefs.getPinnedClips(this)
                    pins.add(0, clip)
                    ImePrefs.setPinnedClips(this, pins)
                    renderDrawerContent()
                })
            }
        }

        scroll.addView(list)
        panel.addView(header)
        panel.addView(scroll)
    }

    private fun makeClipRow(label: String, value: String, isPinned: Boolean, onAction: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(theme.modTop)
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(8), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }

            addView(TextView(this@KeyForgeIME).apply {
                text = label
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.keyText)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    playFeedback(it)
                    commitPlainText(value)
                }
            })

            addView(TextView(this@KeyForgeIME).apply {
                text = if (isPinned) "✕" else "Pin"
                textSize = 11f
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(if (isPinned) Color.parseColor("#F87171") else theme.accentTop)
                setPadding(dp(10), dp(2), dp(6), dp(2))
                setOnClickListener {
                    playFeedback(it)
                    onAction()
                }
            })
        }
    }

    private fun buildEmojiDrawer(panel: LinearLayout) {
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, dp(6))
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makeChip("×$emojiRepeat", emojiRepeat > 1) {
                emojiRepeat = when (emojiRepeat) {
                    1 -> 3
                    3 -> 5
                    else -> 1
                }
                renderDrawerContent()
            })
            val tabs = listOf(
                EmojiTab.SMILEYS to "😀",
                EmojiTab.PEOPLE to "❤️",
                EmojiTab.ROLES to "🧑‍💻",
                EmojiTab.TONES to "👌🏼",
                EmojiTab.ANIMALS to "🐶",
                EmojiTab.FOOD to "🍔",
                EmojiTab.TRAVEL to "🚀",
                EmojiTab.ACTIVITY to "🎮",
                EmojiTab.OBJECTS to "💻",
                EmojiTab.SYMBOLS to "◆",
                EmojiTab.FLAGS to "🇧🇩",
                EmojiTab.COMBOS to "✨",
                EmojiTab.ART to "🎨"
            )
            tabs.forEach { (tab, label) ->
                addView(makeChip(label, emojiTab == tab) {
                    emojiTab = tab
                    renderDrawerContent()
                })
            }
        }
        tabScroll.addView(tabRow)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(168)
            )
        }

        fun sendEmojiItem(item: String) {
            val out = if (emojiRepeat > 1 && emojiTab != EmojiTab.COMBOS && emojiTab != EmojiTab.ART) {
                item.repeat(emojiRepeat)
            } else {
                item
            }
            if (activeDrawer == DrawerMode.AI) {
                flushPhoneticIntoAi(out)
                updateAiPromptDisplay()
            } else {
                commitPlainText(out)
            }
        }

        // Fast LinearLayout row builder (avoids heavy GridLayout constraint passes for silky smooth scrolling)
        fun fastEmojiRows(items: List<String>) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            items.chunked(8).forEach { chunk ->
                val row = LinearLayout(this@KeyForgeIME).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                chunk.forEach { emoji ->
                    row.addView(TextView(this@KeyForgeIME).apply {
                        text = emoji
                        textSize = 22f
                        maxLines = 1
                        includeFontPadding = false
                        gravity = Gravity.CENTER
                        setPadding(0, dp(6), 0, dp(6))
                        layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
                        setOnClickListener {
                            playFeedback(it)
                            sendEmojiItem(emoji)
                        }
                    })
                }
                repeat(8 - chunk.size) {
                    row.addView(View(this@KeyForgeIME).apply {
                        layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
                    })
                }
                addView(row)
            }
        }

        fun fastCardRows(items: List<String>, cols: Int, textSp: Float, suffix: String = "") = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val cardRadius = if (KeyStyleRenderer.isHackerStyle(cachedKeyStyle, theme)) dp(3).toFloat() else dp(8).toFloat()
            items.chunked(cols).forEach { chunk ->
                val row = LinearLayout(this@KeyForgeIME).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                }
                chunk.forEach { item ->
                    row.addView(TextView(this@KeyForgeIME).apply {
                        text = item
                        textSize = textSp
                        gravity = Gravity.CENTER
                        setTextColor(theme.keyText)
                        background = GradientDrawable().apply {
                            setColor(theme.modTop)
                            cornerRadius = cardRadius
                            setStroke(dp(1), theme.border)
                        }
                        setPadding(dp(6), dp(8), dp(6), dp(8))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(2)
                            marginEnd = dp(2)
                        }
                        setOnClickListener {
                            playFeedback(it)
                            sendEmojiItem(item + suffix)
                        }
                    })
                }
                repeat(cols - chunk.size) {
                    row.addView(View(this@KeyForgeIME).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                }
                addView(row)
            }
        }

        val content: View = when (emojiTab) {
            EmojiTab.SMILEYS -> fastEmojiRows(TextToolsEngine.EMOJI_SMILEYS)
            EmojiTab.PEOPLE -> fastEmojiRows(TextToolsEngine.EMOJI_PEOPLE)
            EmojiTab.ROLES -> fastEmojiRows(TextToolsEngine.EMOJI_ROLES)
            EmojiTab.TONES -> fastEmojiRows(TextToolsEngine.EMOJI_TONES)
            EmojiTab.ANIMALS -> fastEmojiRows(TextToolsEngine.EMOJI_ANIMALS)
            EmojiTab.FOOD -> fastEmojiRows(TextToolsEngine.EMOJI_FOOD)
            EmojiTab.TRAVEL -> fastEmojiRows(TextToolsEngine.EMOJI_TRAVEL)
            EmojiTab.ACTIVITY -> fastEmojiRows(TextToolsEngine.EMOJI_ACTIVITY)
            EmojiTab.OBJECTS -> fastEmojiRows(TextToolsEngine.EMOJI_OBJECTS)
            EmojiTab.SYMBOLS -> fastEmojiRows(TextToolsEngine.EMOJI_SYMBOLS)
            EmojiTab.FLAGS -> fastEmojiRows(TextToolsEngine.EMOJI_FLAGS)
            EmojiTab.COMBOS -> fastCardRows(TextToolsEngine.EMOJI_COMBOS, cols = 3, textSp = 17f, suffix = " ")
            EmojiTab.ART -> fastCardRows(TextToolsEngine.TEXT_ART, cols = 2, textSp = 12f)
        }

        scroll.addView(content)
        panel.addView(tabScroll)
        panel.addView(scroll)
    }

    private fun buildFontDrawer(panel: LinearLayout) {
        panel.addView(TextView(this).apply {
            text = "১৮টি স্টাইলিশ ফন্ট — সিলেক্ট করলেই WhatsApp / FB Bio-তে ওই ফন্টে টাইপ হবে:"
            textSize = 11f
            setTextColor(theme.hintText)
            setPadding(dp(2), 0, dp(2), dp(6))
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(136)
            )
        }
        val grid = GridLayout(this).apply { columnCount = 2 }
        FancyFont.values().forEach { font ->
            val selected = activeFont == font
            grid.addView(TextView(this).apply {
                text = "${font.sample}  ·  ${font.label}"
                textSize = 12.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (selected) theme.accentText else theme.keyText)
                background = makeKey3D(
                    if (selected) theme.accentTop else theme.modTop,
                    if (selected) theme.accentLip else theme.modLip,
                    if (selected) theme.accentPressed else theme.modPressed,
                    theme.border,
                    8
                )
                setPadding(dp(8), dp(9), dp(8), dp(9))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                setOnClickListener {
                    playFeedback(it)
                    activeFont = font
                    renderDrawerContent()
                    rebuildToolbar()
                    refreshStrip()
                }
            })
        }
        scroll.addView(grid)
        panel.addView(scroll)
    }

    private fun buildEditDrawer(panel: LinearLayout) {
        val grid = GridLayout(this).apply { columnCount = 4 }
        val buttons = listOf(
            "◀ Left" to { sendKey(KeyEvent.KEYCODE_DPAD_LEFT) },
            "▲ Up" to { sendKey(KeyEvent.KEYCODE_DPAD_UP) },
            "▼ Down" to { sendKey(KeyEvent.KEYCODE_DPAD_DOWN) },
            "▶ Right" to { sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) },
            "Select All" to { currentInputConnection?.performContextMenuAction(android.R.id.selectAll); Unit },
            "Copy" to { currentInputConnection?.performContextMenuAction(android.R.id.copy); Unit },
            "Cut" to { currentInputConnection?.performContextMenuAction(android.R.id.cut); Unit },
            "Paste" to { currentInputConnection?.performContextMenuAction(android.R.id.paste); Unit },
            "Home" to { sendKey(KeyEvent.KEYCODE_MOVE_HOME) },
            "End" to { sendKey(KeyEvent.KEYCODE_MOVE_END) },
            "Del Word" to { deletePreviousWord() },
            "Clear All" to {
                val b = currentInputConnection?.getTextBeforeCursor(1000, 0)?.length ?: 0
                val a = currentInputConnection?.getTextAfterCursor(1000, 0)?.length ?: 0
                currentInputConnection?.deleteSurroundingText(b, a)
                Unit
            }
        )

        buttons.forEach { (label, action) ->
            grid.addView(TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(theme.keyText)
                background = makeKey3D(theme.modTop, theme.modLip, theme.modPressed, theme.border, 8)
                setPadding(dp(4), dp(9), dp(4), dp(9))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                setOnClickListener {
                    playFeedback(it)
                    action()
                }
            })
        }
        panel.addView(grid)
    }

    private fun buildStegoDrawer(panel: LinearLayout) {
        val info = TextView(this).apply {
            text = "অদৃশ্য ইউনিকোড স্টিগানোগ্রাফি: সাধারণ বাংলা বাক্যের ভেতরে গোপন মেসেজ লুকিয়ে পাঠান অথবা কপি করা মেসেজ ডিকোড করুন।"
            textSize = 11f
            setTextColor(theme.hintText)
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makeChip("Hide Typed Secret", true) {
                commitPhonetic("")
                val typed = currentInputConnection?.getTextBeforeCursor(160, 0)?.toString().orEmpty()
                if (typed.isNotBlank()) {
                    val hidden = StegoEngine.hide("আজকে সন্ধ্যায় মিটিং আছে।", typed)
                    currentInputConnection?.deleteSurroundingText(typed.length, 0)
                    commitPlainText(hidden)
                    showStatus("Secret hidden inside invisible Unicode!")
                } else {
                    showStatus("আগে টেক্সট বক্সে গোপন মেসেজটি লিখুন।")
                }
            })
            addView(makeChip("Decode Clipboard", false) {
                val clip = readCurrentClip().orEmpty()
                val secret = StegoEngine.extract(clip)
                showStatus(if (secret != null) "Secret: $secret" else "ক্লিপবোর্ডে কোনো লুকানো মেসেজ পাওয়া যায়নি।")
            })
        }
        panel.addView(info)
        panel.addView(row)
    }

    private fun buildMorseDrawer(panel: LinearLayout) {
        val pad = TextView(this).apply {
            text = "TAP (.)  /  HOLD (-)   •   Buffer: ${if (morseBuffer.isEmpty()) "ready" else morseBuffer}"
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(theme.accentTop)
            background = makeKey3D(theme.modTop, theme.modLip, theme.modPressed, theme.border, 10)
            setPadding(dp(10), dp(12), dp(10), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply {
                bottomMargin = dp(6)
            }
            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        playFeedback(v)
                        morseDownMs = System.currentTimeMillis()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        val held = System.currentTimeMillis() - morseDownMs
                        morseBuffer.append(if (held >= 180) "-" else ".")
                        renderDrawerContent()
                        refreshStrip()
                        true
                    }
                    else -> false
                }
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makeChip("Commit (${morseMap[morseBuffer.toString()] ?: "?"})", true) {
                val ch = morseMap[morseBuffer.toString()]
                if (ch != null) commitPlainText(ch)
                morseBuffer.clear()
                renderDrawerContent()
                refreshStrip()
            })
            addView(makeChip("Clear", false) {
                morseBuffer.clear()
                renderDrawerContent()
                refreshStrip()
            })
            addView(TextView(this@KeyForgeIME).apply {
                text = "A=.-  B=-...  S=..."
                textSize = 11f
                setTextColor(theme.hintText)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, 0, 0)
            })
        }

        panel.addView(pad)
        panel.addView(btnRow)
    }

    private fun rebuildKeys() {
        keysContainer.removeAllViews()
        letterKeyLabels.clear()
        banglaShiftViews.clear()
        shiftKeyFrame = null
        shiftKeyLabel = null

        val showNumbers = ImePrefs.isNumberRowEnabled(this)
        val showBnHints = ImePrefs.isBanglaHintsEnabled(this) && isBanglaMode && !isSymbols
        val bnShiftMap = currentBanglaShiftMap()

        val baseHeightDp = when (ImePrefs.getHeightMode(this)) {
            "compact" -> 42
            "tall" -> 54
            else -> 48
        }

        val rows: List<List<String>> = when {
            isNumpadMode -> listOf(
                listOf("1", "2", "3", "-"),
                listOf("4", "5", "6", "+"),
                listOf("7", "8", "9", "⌫"),
                listOf("*", "0", "#", "↵")
            )
            isSymbols && isSymbolsPage2 -> listOf(
                listOf("~", "`", "|", "•", "√", "π", "÷", "×", "¶", "Δ"),
                listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\"),
                listOf("=\\<", "%", "©", "®", "™", "[", "]", "⌫"),
                listOf("ABC", "🌐", ",", "SPACE", ".", "↵")
            )
            isSymbols -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                listOf("@", "#", "৳", "_", "&", "-", "+", "(", ")", "/"),
                listOf("=\\<", "*", "\"", "'", ":", ";", "!", "?", "⌫"),
                listOf("ABC", "🌐", ",", "SPACE", ".", "↵")
            )
            isDirectBangla && cachedBanglaLayout == "jatiyo" -> buildList {
                if (showNumbers) add(listOf("১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০"))
                add(listOf("ৌ", "ৈ", "া", "ী", "ূ", "ব", "হ", "গ", "দ", "জ"))
                add(listOf("ো", "ে", "্", "ি", "ু", "প", "র", "ক", "ত", "চ"))
                add(listOf("⇧", "ং", "ম", "ন", "ট", "ল", "স", "য", "ড়", "⌫"))
                add(listOf("?123", "🌐", "।", "SPACE", "ৃ", ",", "↵"))
            }
            isDirectBangla -> buildList {
                // Full Ridmik Probhat (প্রভাত) — ALL kars (া ি ী ু ূ ে ৈ ো ৌ ্ ৃ ঁ ৎ) directly on main keyboard!
                if (showNumbers) add(listOf("১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০"))
                add(listOf("দ", "ূ", "ী", "র", "ট", "এ", "ু", "ি", "ও", "প"))
                add(listOf("া", "স", "ড", "ত", "গ", "হ", "জ", "ক", "ল", "ে"))
                add(listOf("⇧", "য়", "শ", "চ", "আ", "ব", "ন", "ম", "ো", "⌫"))
                add(listOf("?123", "🌐", "।", "SPACE", "্", "ৃ", "↵"))
            }
            else -> buildList {
                if (showNumbers) add(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"))
                add(listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"))
                add(listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"))
                add(listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"))
                add(listOf("?123", "🌐", ",", "SPACE", ".", "↵"))
            }
        }

        rows.forEachIndexed { rowIdx, row ->
            val isNumberRow = !isSymbols && showNumbers && rowIdx == 0
            val isHomeRow = !isSymbols && !isDirectBangla && ((showNumbers && rowIdx == 2) || (!showNumbers && rowIdx == 1))
            val rowHeight = dp(if (isNumberRow) baseHeightDp - 11 else baseHeightDp)

            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(5)
                }
            }

            if (isHomeRow) {
                rowLayout.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, rowHeight, 0.45f)
                })
            }

            for (key in row) {
                val weight = when {
                    key == "SPACE" && isDirectBangla -> 3.35f
                    key == "SPACE" -> 3.9f
                    (key == "⇧" || key == "⌫") && isDirectBangla -> 1.28f
                    key == "⇧" || key == "⌫" || key == "↵" -> 1.48f
                    key in setOf("?123", "ABC", "=\\<", "অআ", "কখ") && isDirectBangla -> 1.18f
                    key in setOf("?123", "ABC", "=\\<", "অআ", "কখ") -> 1.38f
                    key in setOf("।", "্", "ৃ", ",") && isDirectBangla -> 0.92f
                    else -> 1f
                }

                val isAccent = key == "↵"
                val isMod = key in setOf("⇧", "⌫", "?123", "ABC", "🌐", "=\\<", "অআ", "কখ")
                val isShiftLit = key == "⇧" && (isShifted || isCapsLock)

                val topColor = when {
                    isAccent -> theme.accentTop
                    isShiftLit -> theme.accentTop
                    isMod -> theme.modTop
                    else -> theme.keyTop
                }
                val lipColor = when {
                    isAccent || isShiftLit -> theme.accentLip
                    isMod -> theme.modLip
                    else -> theme.keyLip
                }
                val pressColor = when {
                    isAccent || isShiftLit -> theme.accentPressed
                    isMod -> theme.modPressed
                    else -> theme.keyPressed
                }
                val fgColor = if (isAccent || isShiftLit) theme.accentText else theme.keyText

                val isHacker = KeyStyleRenderer.isHackerStyle(cachedKeyStyle, theme)
                val bnShiftedGlyph = if (isDirectBangla && !isSymbols && !isNumpadMode) bnShiftMap[key] else null
                val displayText = when {
                    key == "SPACE" -> when {
                        isDirectBangla -> if (cachedBanglaLayout == "jatiyo") "বাংলা · জাতীয়" else "বাংলা · প্রভাত"
                        isBanglaMode -> "ফনেটিক · স্পেস"
                        activeFont != FancyFont.NORMAL -> TextToolsEngine.styleText("KeyForge", activeFont)
                        isHacker -> ">_ KEYFORGE"
                        else -> "KeyForge"
                    }
                    key == "⇧" && isCapsLock -> "⇪"
                    key == "⇧" && isShifted -> "⬆"
                    bnShiftedGlyph != null && (isShifted || isCapsLock) -> bnShiftedGlyph
                    (isShifted || isCapsLock) && key.length == 1 && key[0].isLetter() && !isDirectBangla -> {
                        val up = key.uppercase()
                        if (activeFont != FancyFont.NORMAL && !isBanglaMode) TextToolsEngine.styleText(up, activeFont) else up
                    }
                    key.length == 1 && key[0].isLetter() && activeFont != FancyFont.NORMAL && !isBanglaMode && !isDirectBangla -> {
                        TextToolsEngine.styleText(key, activeFont)
                    }
                    else -> key
                }

                val cornerHint = when {
                    bnShiftedGlyph != null -> if (isShifted || isCapsLock) key else bnShiftedGlyph
                    showBnHints -> banglaHintMap[key]
                    !isSymbols && !isDirectBangla && !isNumberRow && !showNumbers -> longPressAltMap[key]
                    else -> null
                }

                val keyFrame = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, rowHeight, weight).apply {
                        marginStart = dp(2)
                        marginEnd = dp(2)
                    }
                    background = makeKey3D(
                        topColor, lipColor, pressColor, theme.border, 8,
                        isAccent = isAccent || isShiftLit,
                        isMod = isMod
                    )
                    isClickable = true
                    isFocusable = true
                }

                val mainLabel = TextView(this).apply {
                    text = displayText
                    textSize = when {
                        key == "SPACE" -> 12f
                        isNumberRow -> 14f
                        key.length > 1 -> 12.5f
                        isDirectBangla -> 16.5f
                        else -> 18f
                    }
                    val keyFont = if (isHacker) Typeface.MONOSPACE else Typeface.DEFAULT
                    setTypeface(keyFont, if (key.length > 1 && key != "SPACE" || isHacker) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(fgColor)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setPadding(0, 0, 0, dp(KeyStyleRenderer.lipOffsetDp(cachedKeyStyle))) // Optical lift above 3D bottom lip
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                keyFrame.addView(mainLabel)

                var hintViewRef: TextView? = null
                if (cornerHint != null) {
                    val hv = TextView(this).apply {
                        text = cornerHint
                        textSize = if (isDirectBangla) 9.5f else 9f
                        if (isHacker) setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(if (isAccent || isShiftLit) theme.accentText else theme.hintText)
                        includeFontPadding = false
                        setPadding(0, dp(2), dp(4), 0)
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END
                        )
                    }
                    hintViewRef = hv
                    keyFrame.addView(hv)
                }

                if (key == "⇧") {
                    shiftKeyFrame = keyFrame
                    shiftKeyLabel = mainLabel
                } else if (bnShiftedGlyph != null) {
                    banglaShiftViews.add(Triple(key, mainLabel, hintViewRef))
                } else if (key.length == 1 && key[0].isLetter() && !isDirectBangla) {
                    letterKeyLabels.add(key to mainLabel)
                }

                when (key) {
                    "⌫" -> {
                        keyFrame.setOnTouchListener { v, event ->
                            when (event.action) {
                                MotionEvent.ACTION_DOWN -> {
                                    v.isPressed = true
                                    playFeedback(v)
                                    backspaceDownX = event.x
                                    backspaceSwiped = false
                                    performBackspace()
                                    backspaceHeld = true
                                    mainHandler.postDelayed(backspaceRepeatRunnable, 360)
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (!backspaceSwiped && event.x - backspaceDownX < -dp(26)) {
                                        backspaceSwiped = true
                                        backspaceHeld = false
                                        mainHandler.removeCallbacks(backspaceRepeatRunnable)
                                        deletePreviousWord()
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    v.isPressed = false
                                    backspaceHeld = false
                                    mainHandler.removeCallbacks(backspaceRepeatRunnable)
                                    true
                                }
                                else -> false
                            }
                        }
                    }
                    "SPACE" -> {
                        keyFrame.setOnTouchListener { v, event ->
                            when (event.action) {
                                MotionEvent.ACTION_DOWN -> {
                                    v.isPressed = true
                                    playFeedback(v)
                                    spaceLastStepX = event.x
                                    spaceMoved = false
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    val diff = event.x - spaceLastStepX
                                    if (abs(diff) >= dp(18)) {
                                        spaceMoved = true
                                        sendKey(if (diff > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
                                        spaceLastStepX = event.x
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    v.isPressed = false
                                    if (!spaceMoved && event.action == MotionEvent.ACTION_UP) {
                                        handleKeyPress("SPACE")
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                    }
                    else -> {
                        val isSingleChar = key.length == 1
                        val alt = when {
                            isSymbols -> null
                            isDirectBangla -> bnShiftMap[key]
                            else -> longPressAltMap[key]
                        }
                        var longPressed = false
                        val longPressTask = Runnable {
                            if (alt != null) {
                                longPressed = true
                                playFeedback(keyFrame)
                                showKeyPopup(keyFrame, alt, autoHideMs = 180)
                                if (activeDrawer == DrawerMode.AI) {
                                    flushPhoneticIntoAi()
                                    aiPromptBuffer.append(alt)
                                    updateAiPromptDisplay()
                                    refreshStrip()
                                } else {
                                    commitPlainText(alt)
                                }
                            }
                        }
                        keyFrame.setOnTouchListener { v, event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    longPressed = false
                                    v.isPressed = true
                                    playFeedback(v)
                                    val liveLabel = when {
                                        isDirectBangla && (isShifted || isCapsLock) && bnShiftMap[key] != null -> bnShiftMap[key]!!
                                        !isDirectBangla && isSingleChar && key[0].isLetter() && (isShifted || isCapsLock) -> key.uppercase()
                                        else -> displayText
                                    }
                                    if (isSingleChar) showKeyPopup(v, liveLabel, autoHideMs = 0)
                                    if (alt != null) mainHandler.postDelayed(longPressTask, 380)
                                    true
                                }
                                MotionEvent.ACTION_UP -> {
                                    mainHandler.removeCallbacks(longPressTask)
                                    v.isPressed = false
                                    scheduleDismissPopup(65)
                                    if (!longPressed) handleKeyPress(key)
                                    true
                                }
                                MotionEvent.ACTION_CANCEL -> {
                                    mainHandler.removeCallbacks(longPressTask)
                                    v.isPressed = false
                                    dismissKeyPopup()
                                    true
                                }
                                else -> false
                            }
                        }
                    }
                }

                rowLayout.addView(keyFrame)
            }

            if (isHomeRow) {
                rowLayout.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, rowHeight, 0.45f)
                })
            }

            keysContainer.addView(rowLayout)
        }
    }

    /** Instant in-place shift update — avoids tearing down & rebuilding 40+ Views on every Shift tap! */
    private fun updateShiftStateInPlace() {
        val upper = isShifted || isCapsLock
        val fancy = activeFont != FancyFont.NORMAL && !isBanglaMode
        letterKeyLabels.forEach { (base, label) ->
            val raw = if (upper) base.uppercase() else base
            label.text = if (fancy) TextToolsEngine.styleText(raw, activeFont) else raw
        }
        if (isDirectBangla) {
            val bnMap = currentBanglaShiftMap()
            banglaShiftViews.forEach { (base, mainTv, hintTv) ->
                val shifted = bnMap[base]
                if (shifted != null) {
                    mainTv.text = if (upper) shifted else base
                    hintTv?.text = if (upper) base else shifted
                }
            }
        }
        val sf = shiftKeyFrame
        val sl = shiftKeyLabel
        if (sf != null && sl != null) {
            sl.text = when {
                isCapsLock -> "⇪"
                isShifted -> "⬆"
                else -> "⇧"
            }
            val top = if (upper) theme.accentTop else theme.modTop
            val lip = if (upper) theme.accentLip else theme.modLip
            val press = if (upper) theme.accentPressed else theme.modPressed
            sf.background = makeKey3D(top, lip, press, theme.border, 8, isAccent = upper, isMod = !upper)
            sl.setTextColor(if (upper) theme.accentText else theme.keyText)
        }
    }

    private fun handleKeyPress(key: String) {
        pendingKeyCount++
        if (pendingKeyCount >= 10) flushKeyCount()
        when (key) {
            "⇧" -> {
                val now = System.currentTimeMillis()
                if (isCapsLock) {
                    isCapsLock = false
                    isShifted = false
                } else if (isShifted && now - lastShiftTapMs < 400) {
                    isCapsLock = true
                } else {
                    isShifted = !isShifted
                }
                lastShiftTapMs = now
                updateShiftStateInPlace()
            }
            "?123" -> {
                isSymbols = true
                isSymbolsPage2 = false
                rebuildKeys()
            }
            "ABC" -> {
                isSymbols = false
                isSymbolsPage2 = false
                rebuildKeys()
            }
            "=\\<" -> {
                isSymbolsPage2 = !isSymbolsPage2
                rebuildKeys()
            }
            "অআ" -> {
                isBanglaVowelPage = true
                rebuildKeys()
            }
            "কখ" -> {
                isBanglaVowelPage = false
                rebuildKeys()
            }
            "🌐" -> {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
            "SPACE" -> {
                if (activeDrawer == DrawerMode.AI) {
                    flushPhoneticIntoAi(" ")
                    aiLastAnswer = ""
                    updateAiPromptDisplay()
                    refreshStrip()
                    return
                }
                if (isBanglaMode && phoneticBuffer.isNotEmpty()) {
                    commitPhonetic(" ")
                    return
                }
                // Learn completed English word
                if (enWordBuffer.length >= 3) {
                    ImePrefs.learnWord(this, enWordBuffer.toString())
                }
                enWordBuffer.clear()

                val before = currentInputConnection?.getTextBeforeCursor(20, 0)?.toString().orEmpty()
                val slash = TextToolsEngine.tryExpandSlash(this, before)
                if (slash != null) {
                    currentInputConnection?.deleteSurroundingText(slash.replaceLength, 0)
                    commitPlainText("${slash.replacement} ")
                    showStatus(slash.label)
                    return
                }

                // Double-space shortcut → ". " + Auto-Capitalize
                val now = System.currentTimeMillis()
                if (cachedDoubleSpaceDot &&
                    now - lastSpaceTapMs < 380 &&
                    before.endsWith(" ") &&
                    before.length >= 2 &&
                    before[before.length - 2].isLetterOrDigit()
                ) {
                    currentInputConnection?.deleteSurroundingText(1, 0)
                    commitPlainText(". ")
                    if (cachedAutoCap && !isBanglaMode) {
                        isShifted = true
                        updateShiftStateInPlace()
                    }
                    lastSpaceTapMs = 0L
                    refreshStrip()
                    return
                }
                lastSpaceTapMs = now
                commitPlainText(" ")
                refreshStrip()
            }
            "↵" -> {
                if (activeDrawer == DrawerMode.AI) {
                    flushPhoneticIntoAi()
                    runAi("ask")
                    return
                }
                enWordBuffer.clear()
                if (isBanglaMode) commitPhonetic("")
                commitPlainText("\n")
                if (cachedAutoCap && !isBanglaMode && !isNumpadMode) {
                    isShifted = true
                    updateShiftStateInPlace()
                }
            }
            else -> {
                val rawOut = when {
                    isDirectBangla && !isSymbols && !isNumpadMode && (isShifted || isCapsLock) -> currentBanglaShiftMap()[key] ?: key
                    (isShifted || isCapsLock) && !isDirectBangla -> key.uppercase()
                    else -> key
                }
                if (activeDrawer == DrawerMode.AI) {
                    aiStatusMsg = ""
                    if (isBanglaMode && !isDirectBangla && !isSymbols && !isNumpadMode && key.length == 1 && key[0].isLetter()) {
                        phoneticBuffer.append(rawOut)
                    } else {
                        flushPhoneticIntoAi()
                        aiPromptBuffer.append(rawOut)
                    }
                    updateAiPromptDisplay()
                    refreshStrip()
                    if (isShifted && !isCapsLock) {
                        isShifted = false
                        updateShiftStateInPlace()
                    }
                    return
                }
                if (isBanglaMode && !isDirectBangla && !isSymbols && !isNumpadMode && key.length == 1 && key[0].isLetter()) {
                    phoneticBuffer.append(rawOut)
                    val banglaLive = BanglaPhoneticEngine.convert(phoneticBuffer.toString())
                    selfUpdating = true
                    currentInputConnection?.setComposingText(banglaLive, 1)
                    selfUpdating = false
                    refreshStrip()
                } else {
                    if (isBanglaMode) commitPhonetic("")
                    if (!isBanglaMode && !isDirectBangla && !isNumpadMode && key.length == 1 && key[0].isLetter()) {
                        enWordBuffer.append(rawOut)
                    } else {
                        enWordBuffer.clear()
                    }
                    val styled = if (!isBanglaMode && !isDirectBangla && !isNumpadMode && activeFont != FancyFont.NORMAL) {
                        TextToolsEngine.styleText(rawOut, activeFont)
                    } else {
                        rawOut
                    }
                    commitPlainText(styled)
                    refreshStrip()
                }
                if (isShifted && !isCapsLock) {
                    isShifted = false
                    updateShiftStateInPlace()
                }
            }
        }
    }

    private fun performBackspace() {
        if (activeDrawer == DrawerMode.AI) {
            if (isBanglaMode && phoneticBuffer.isNotEmpty()) {
                phoneticBuffer.deleteCharAt(phoneticBuffer.length - 1)
            } else if (aiPromptBuffer.isNotEmpty()) {
                aiPromptBuffer.deleteCharAt(aiPromptBuffer.length - 1)
            }
            updateAiPromptDisplay()
            refreshStrip()
            return
        }
        if (isBanglaMode && phoneticBuffer.isNotEmpty()) {
            phoneticBuffer.deleteCharAt(phoneticBuffer.length - 1)
            selfUpdating = true
            if (phoneticBuffer.isEmpty()) {
                currentInputConnection?.setComposingText("", 1)
            } else {
                currentInputConnection?.setComposingText(BanglaPhoneticEngine.convert(phoneticBuffer.toString()), 1)
            }
            selfUpdating = false
            refreshStrip()
            return
        }
        if (enWordBuffer.isNotEmpty()) {
            enWordBuffer.deleteCharAt(enWordBuffer.length - 1)
        }
        val selected = currentInputConnection?.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            currentInputConnection?.commitText("", 1)
        } else {
            currentInputConnection?.deleteSurroundingText(1, 0)
        }
        refreshStrip()
    }

    private fun deletePreviousWord() {
        if (activeDrawer == DrawerMode.AI) {
            flushPhoneticIntoAi()
            if (aiPromptBuffer.isEmpty()) return
            val trimmed = aiPromptBuffer.toString().trimEnd()
            val lastSpace = trimmed.lastIndexOfAny(charArrayOf(' ', '\n'))
            if (lastSpace == -1) aiPromptBuffer.clear() else aiPromptBuffer.delete(lastSpace + 1, aiPromptBuffer.length)
            updateAiPromptDisplay()
            refreshStrip()
            return
        }
        val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString() ?: return
        if (before.isEmpty()) return
        val trimmed = before.trimEnd()
        val lastSpace = trimmed.lastIndexOfAny(charArrayOf(' ', '\n'))
        val deleteCount = if (lastSpace == -1) before.length else before.length - lastSpace - 1
        currentInputConnection?.deleteSurroundingText(deleteCount.coerceAtLeast(1), 0)
    }

    private fun commitPhonetic(suffix: String) {
        if (phoneticBuffer.isNotEmpty()) {
            val bangla = BanglaPhoneticEngine.convert(phoneticBuffer.toString())
            selfUpdating = true
            currentInputConnection?.commitText(bangla + suffix, 1)
            selfUpdating = false
            phoneticBuffer.clear()
            refreshStrip()
        } else if (suffix.isNotEmpty()) {
            commitPlainText(suffix)
        }
    }

    private fun commitPlainText(text: String) {
        selfUpdating = true
        currentInputConnection?.commitText(text, 1)
        selfUpdating = false
    }

    private fun sendKey(code: Int) {
        currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun runAi(mode: String) {
        flushPhoneticIntoAi()
        val contextText = currentInputConnection?.getTextBeforeCursor(400, 0)?.toString()?.trim().orEmpty()
        val prompt = when (mode) {
            "polish" -> {
                val target = aiPromptBuffer.toString().trim().ifEmpty { contextText }
                if (target.isEmpty()) {
                    aiStatusMsg = "আগে টেক্সট বক্সে কিছু লিখুন বা Paste চাপুন।"
                    if (activeDrawer == DrawerMode.AI) renderDrawerContent()
                    return
                }
                "Fix grammar, spelling, and clarity concisely (keep original language, return only improved text):\n$target"
            }
            "translate" -> {
                val target = aiPromptBuffer.toString().trim().ifEmpty { contextText }
                if (target.isEmpty()) {
                    aiStatusMsg = "অনুবাদ করার জন্য আগে কিছু লিখুন বা Paste চাপুন।"
                    if (activeDrawer == DrawerMode.AI) renderDrawerContent()
                    return
                }
                "If Bengali translate to natural English; if English translate to natural Bengali (return only translation):\n$target"
            }
            "reply" -> {
                val target = aiPromptBuffer.toString().trim().ifEmpty { contextText }
                if (target.isEmpty()) {
                    aiStatusMsg = "রিপ্লাই লিখতে আগে মেসেজটি পেস্ট করুন বা টেক্সট বক্সে রাখুন।"
                    if (activeDrawer == DrawerMode.AI) renderDrawerContent()
                    return
                }
                "Write a short, polite reply in the same language:\n$target"
            }
            else -> {
                val q = aiPromptBuffer.toString().trim()
                if (q.isEmpty()) {
                    aiStatusMsg = "বাংলা বা ইংরেজিতে প্রশ্ন লিখুন (অথবা Paste চাপুন) এবং Send চাপুন।"
                    if (activeDrawer == DrawerMode.AI) renderDrawerContent()
                    return
                }
                q
            }
        }

        aiStatusMsg = "Thinking..."
        if (activeDrawer == DrawerMode.AI) renderDrawerContent()
        AiClient.ask(this, prompt) { result ->
            mainHandler.post {
                result.onSuccess { ans ->
                    aiStatusMsg = ""
                    aiLastAnswer = ans
                    if (activeDrawer == DrawerMode.AI) renderDrawerContent()
                }.onFailure { err ->
                    aiStatusMsg = "Error: ${err.message}"
                    if (activeDrawer == DrawerMode.AI) renderDrawerContent()
                }
            }
        }
    }

    private fun showStatus(message: String) {
        stripRow.removeAllViews()
        val tv = TextView(this).apply {
            text = message
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.accentTop)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        statusTextView = tv
        stripRow.addView(tv)
    }

    private fun refreshStrip() {
        stripRow.removeAllViews()

        if (activeDrawer == DrawerMode.AI && !isBanglaMode && !isDirectBangla) {
            val live = getLiveAiPromptText()
            showStatus("AI: ${if (live.isEmpty()) "Type question or tap Paste" else live}")
            return
        }
        if (activeDrawer == DrawerMode.MORSE) {
            showStatus("Morse: ${if (morseBuffer.isEmpty()) "tap (.) or hold (-)" else morseBuffer}")
            return
        }

        if (isBanglaMode || isDirectBangla) {
            if (phoneticBuffer.isNotEmpty()) {
                val suggestions = SmartDictEngine.suggestBangla(phoneticBuffer.toString())
                suggestions.forEachIndexed { idx, word ->
                    stripRow.addView(makeChip(word, idx == 0) {
                        if (activeDrawer == DrawerMode.AI) {
                            aiPromptBuffer.append("$word ")
                            phoneticBuffer.clear()
                            updateAiPromptDisplay()
                        } else {
                            selfUpdating = true
                            currentInputConnection?.commitText("$word ", 1)
                            selfUpdating = false
                            phoneticBuffer.clear()
                        }
                        refreshStrip()
                    })
                }
                stripRow.addView(makeChip(phoneticBuffer.toString(), false) {
                    val raw = phoneticBuffer.toString()
                    phoneticBuffer.clear()
                    if (activeDrawer == DrawerMode.AI) {
                        aiPromptBuffer.append("$raw ")
                        updateAiPromptDisplay()
                    } else {
                        commitPlainText("$raw ")
                    }
                    refreshStrip()
                })
            }
            val stripItems = when {
                isDirectBangla && cachedBanglaLayout == "jatiyo" -> jatiyoKarStrip
                isDirectBangla -> probhatKarStrip
                else -> banglaKars
            }
            stripItems.forEach { kar ->
                stripRow.addView(TextView(this).apply {
                    text = kar
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(theme.keyText)
                    background = makeKey3D(theme.keyTop, theme.keyLip, theme.keyPressed, theme.border, 6)
                    setPadding(dp(10), dp(3), dp(10), dp(3))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(29)
                    ).apply { marginEnd = dp(4) }
                    setOnClickListener {
                        playFeedback(it)
                        if (activeDrawer == DrawerMode.AI) {
                            flushPhoneticIntoAi(kar)
                            updateAiPromptDisplay()
                            refreshStrip()
                        } else {
                            commitPhonetic("")
                            commitPlainText(kar)
                        }
                    }
                })
            }
            return
        }

        // Smart English Next-Word / Prefix Suggestions
        if (enWordBuffer.isNotEmpty() && !isNumpadMode) {
            val matches = SmartDictEngine.suggestEnglish(this, enWordBuffer.toString(), 4)
            if (matches.isNotEmpty()) {
                matches.forEachIndexed { idx, word ->
                    val out = if (enWordBuffer[0].isUpperCase()) word.replaceFirstChar { it.uppercase() } else word
                    stripRow.addView(makeChip(out, idx == 0) {
                        currentInputConnection?.deleteSurroundingText(enWordBuffer.length, 0)
                        commitPlainText("$out ")
                        ImePrefs.learnWord(this, out)
                        enWordBuffer.clear()
                        refreshStrip()
                    })
                }
                return
            }
        }

        // App-Aware Context Shortcut Strip
        val contextChips = when (appContext) {
            AppContext.DEV -> listOf("{}", "()", "=>", "!=", ";")
            AppContext.CHAT -> listOf("আসছি", "ধন্যবাদ!", "ঠিক আছে", "😂")
            AppContext.GENERAL -> emptyList()
        }
        if (contextChips.isNotEmpty() && !isNumpadMode) {
            contextChips.forEach { token ->
                stripRow.addView(makeChip(token, false) {
                    commitPlainText(token)
                })
            }
            return
        }

        val isHacker = KeyStyleRenderer.isHackerStyle(cachedKeyStyle, theme)
        val hint = if (isNumpadMode) {
            "Numpad Mode (Auto-detected numeric field)"
        } else if (activeFont != FancyFont.NORMAL) {
            "Font: ${activeFont.label} · Swipe Spacebar for cursor"
        } else if (isHacker) {
            ">_ ROOT@KEYFORGE // /pass /inv /date · Swipe SPACE"
        } else {
            "KeyForge · /pass /inv /date · Swipe Spacebar · Hold ⌫"
        }
        val tv = TextView(this).apply {
            text = hint
            textSize = 11f
            if (isHacker) setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(theme.hintText)
        }
        statusTextView = tv
        stripRow.addView(tv)
    }

    private fun setupPopupPreview() {
        val tv = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(theme.popupText)
            background = GradientDrawable().apply {
                setColor(theme.popupBg)
                cornerRadius = dp(10).toFloat()
            }
            elevation = dp(8).toFloat()
        }
        keyPopupText = tv
        keyPopup = PopupWindow(tv, dp(46), dp(52), false).apply {
            isTouchable = false
            isClippingEnabled = false
        }
    }

    private fun showKeyPopup(anchor: View, label: String, autoHideMs: Long = 130) {
        if (!cachedPopup) return
        val popup = keyPopup ?: return
        val tv = keyPopupText ?: return
        val isHacker = KeyStyleRenderer.isHackerStyle(cachedKeyStyle, theme)
        tv.text = label
        tv.setTypeface(if (isHacker) Typeface.MONOSPACE else Typeface.DEFAULT, Typeface.BOLD)
        tv.setTextColor(theme.popupText)
        if (popupAccentBg == null) {
            val popupRadius = if (isHacker || cachedKeyStyle == KeyStyle.SHARP) dp(3).toFloat() else dp(10).toFloat()
            popupAccentBg = GradientDrawable().apply {
                setColor(theme.popupBg)
                cornerRadius = popupRadius
                if (isHacker) setStroke(dp(1), theme.keyText)
            }
        }
        tv.background = popupAccentBg
        try {
            val offsetX = (anchor.width - dp(46)) / 2
            val offsetY = -anchor.height - dp(56)
            if (popup.isShowing) {
                popup.update(anchor, offsetX, offsetY, dp(46), dp(52))
            } else {
                popup.showAsDropDown(anchor, offsetX, offsetY)
            }
            mainHandler.removeCallbacks(hidePopupRunnable)
            if (autoHideMs > 0) {
                mainHandler.postDelayed(hidePopupRunnable, autoHideMs)
            }
        } catch (_: Exception) {
            // Safe guard if window detached
        }
    }

    private val hidePopupRunnable = Runnable { dismissKeyPopup() }

    private fun scheduleDismissPopup(delayMs: Long) {
        mainHandler.removeCallbacks(hidePopupRunnable)
        mainHandler.postDelayed(hidePopupRunnable, delayMs)
    }

    private fun dismissKeyPopup() {
        try {
            if (keyPopup?.isShowing == true) keyPopup?.dismiss()
        } catch (_: Exception) {
        }
    }

    private fun playFeedback(view: View) {
        if (cachedHaptic) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        if (cachedSound) {
            audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.5f)
        }
    }

    private fun makeToolbarPill(label: String, active: Boolean, onClick: () -> Unit): TextView {
        val top = if (active) theme.accentTop else theme.toolbarBg
        val lip = if (active) theme.accentLip else theme.modLip
        val fg = if (active) theme.accentText else theme.keyText
        val isHacker = KeyStyleRenderer.isHackerStyle(cachedKeyStyle, theme)
        return TextView(this).apply {
            text = label
            textSize = if (isHacker) 11f else 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setTypeface(if (isHacker) Typeface.MONOSPACE else Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(fg)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = makeKey3D(top, lip, theme.keyPressed, theme.border, 12, isAccent = active, isMod = !active)
            layoutParams = LinearLayout.LayoutParams(
                0,
                dp(34),
                1f
            ).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener {
                playFeedback(it)
                onClick()
            }
        }
    }

    private fun makeChip(label: String, accent: Boolean, onClick: () -> Unit): TextView {
        val top = if (accent) theme.accentTop else theme.modTop
        val lip = if (accent) theme.accentLip else theme.modLip
        val fg = if (accent) theme.accentText else theme.keyText
        val isHacker = KeyStyleRenderer.isHackerStyle(cachedKeyStyle, theme)
        return TextView(this).apply {
            text = label
            textSize = if (isHacker) 11f else 11.5f
            maxLines = 1
            includeFontPadding = false
            setTypeface(if (isHacker) Typeface.MONOSPACE else Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(fg)
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(5), dp(11), dp(5))
            background = makeKey3D(top, lip, theme.keyPressed, theme.border, 8, isAccent = accent, isMod = !accent)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(31)
            ).apply {
                marginEnd = dp(5)
            }
            setOnClickListener {
                playFeedback(it)
                onClick()
            }
        }
    }

    /** Styled Keycap Drawable powered by KeyStyleRenderer */
    private fun makeKey3D(
        topColor: Int,
        lipColor: Int,
        pressedColor: Int,
        strokeColor: Int,
        radiusDp: Int,
        isAccent: Boolean = false,
        isMod: Boolean = false
    ): StateListDrawable {
        return KeyStyleRenderer.build(
            density = resources.displayMetrics.density,
            style = cachedKeyStyle,
            theme = theme,
            topColor = topColor,
            lipColor = lipColor,
            pressedColor = pressedColor,
            strokeColor = strokeColor,
            baseRadiusDp = radiusDp,
            isAccent = isAccent,
            isMod = isMod
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
