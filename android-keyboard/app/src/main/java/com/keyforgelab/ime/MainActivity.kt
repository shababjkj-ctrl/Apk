package com.keyforgelab.ime

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#090B10"))
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        val title = TextView(this).apply {
            text = "KeyForge Smart Keyboard"
            textSize = 24f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.WHITE)
        }

        val subtitle = TextView(this).apply {
            text = "Bangla Phonetic · Inline AI · =Calc · Zero-Width Stego · Morse"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(20))
        }

        // Step 1 & 2 Setup Card
        val setupCard = makeCard().apply {
            addView(sectionTitle("১. ফোনে কীবোর্ড চালু করুন (Enable System IME)"))
            addView(
                makePrimaryButton("Step 1: Enable KeyForge in Settings", "#F59E0B", "#090B10") {
                    startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
            )
            addView(spacer(10))
            addView(
                makePrimaryButton("Step 2: Select KeyForge Keyboard", "#1E293B", "#F8FAFC") {
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showInputMethodPicker()
                }
            )
        }

        // API Token Card
        val tokenInput = EditText(this).apply {
            hint = "Paste Gemini API Token here..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(GeminiClient.getToken(this@MainActivity))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = makeInputBg()
        }

        val tokenCard = makeCard().apply {
            addView(sectionTitle("২. AI Token সেভ করুন (কীবোর্ড থেকে সরাসরি প্রশ্নের উত্তরের জন্য)"))
            addView(tokenInput)
            addView(spacer(10))
            addView(
                makePrimaryButton("Save AI API Token", "#38BDF8", "#090B10") {
                    GeminiClient.saveToken(this@MainActivity, tokenInput.text.toString())
                    Toast.makeText(this@MainActivity, "API Token saved securely on device!", Toast.LENGTH_SHORT).show()
                }
            )
        }

        // Test Pad Card
        val testField = EditText(this).apply {
            hint = "এখানে ট্যাপ করে আপনার KeyForge কীবোর্ড টেস্ট করুন (যেমন: =250*4 বা বাংলা ফনেটিক)..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = makeInputBg()
        }

        val testCard = makeCard().apply {
            addView(sectionTitle("৩. লাইভ টেস্ট প্যাড"))
            addView(testField)
        }

        container.addView(title)
        container.addView(subtitle)
        container.addView(setupCard)
        container.addView(spacer(14))
        container.addView(tokenCard)
        container.addView(spacer(14))
        container.addView(testCard)

        rootScroll.addView(container)
        setContentView(rootScroll)
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#131720"))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.parseColor("#242B3A"))
        }
    }

    private fun makeInputBg(): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor("#090B10"))
        cornerRadius = dp(10).toFloat()
        setStroke(dp(1), Color.parseColor("#293245"))
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(Color.parseColor("#E2E8F0"))
        setPadding(0, 0, 0, dp(10))
    }

    private fun makePrimaryButton(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(dpHeight: Int): android.view.View = android.view.View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(dpHeight)
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
