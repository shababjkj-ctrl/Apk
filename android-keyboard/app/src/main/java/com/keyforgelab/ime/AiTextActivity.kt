package com.keyforgelab.ime

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class AiTextActivity : Activity() {
    companion object {
        const val ACTION_AI_PROMPT_UPDATED = "com.keyforgelab.ime.AI_PROMPT_UPDATED"
        const val EXTRA_MODE = "mode"
        const val EXTRA_TEXT = "text"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val mode = intent.getStringExtra(EXTRA_MODE) ?: "answer"
        val initialText = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        val isPromptMode = mode == "prompt"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E6090B10"))
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(24), dp(18), dp(24))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#131823"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#2A3447"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val title = TextView(this).apply {
            text = if (isPromptMode) "AI প্রশ্ন এডিট / ডিলিট করুন" else "AI উত্তর সিলেক্ট ও কপি করুন"
            textSize = 16f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(4))
        }

        val hint = TextView(this).apply {
            text = if (isPromptMode) {
                "যেকোনো অংশ সিলেক্ট করুন, Paste করুন অথবা 'Delete All' চাপুন।"
            } else {
                "যেকোনো অংশ লং-প্রেস করে সিলেক্ট ও Copy করুন, অথবা 'Copy All' চাপুন।"
            }
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(10))
        }

        val editor = EditText(this).apply {
            setText(initialText)
            setSelection(text.length)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            textSize = 14.5f
            minLines = 5
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            setTextIsSelectable(true)
            isFocusableInTouchMode = isPromptMode
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#090B10"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }

        if (isPromptMode) {
            btnRow.addView(makeBtn("Select All", "#1F2937", "#F8FAFC") {
                editor.selectAll()
            })
            btnRow.addView(makeBtn("Delete All", "#7F1D1D", "#FCA5A5") {
                editor.setText("")
            })
            btnRow.addView(makeBtn("Save", "#F59E0B", "#090B10") {
                val broadcast = Intent(ACTION_AI_PROMPT_UPDATED).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_TEXT, editor.text.toString())
                }
                sendBroadcast(broadcast)
                finish()
            })
        } else {
            btnRow.addView(makeBtn("Select All", "#1F2937", "#F8FAFC") {
                editor.requestFocus()
                editor.selectAll()
            })
            btnRow.addView(makeBtn("Copy All", "#38BDF8", "#090B10") {
                val start = editor.selectionStart
                val end = editor.selectionEnd
                val chosen = if (start >= 0 && end > start) {
                    editor.text.substring(start, end)
                } else {
                    editor.text.toString()
                }
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("KeyForge AI", chosen))
                ImePrefs.addRecentClip(this, chosen)
                Toast.makeText(this, "কপি হয়েছে!", Toast.LENGTH_SHORT).show()
            })
            btnRow.addView(makeBtn("Close", "#F59E0B", "#090B10") {
                finish()
            })
        }

        card.addView(title)
        card.addView(hint)
        card.addView(editor)
        card.addView(btnRow)
        root.addView(card)
        setContentView(root)
    }

    private fun makeBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(9).toFloat()
            }
            setPadding(dp(8), dp(11), dp(8), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
