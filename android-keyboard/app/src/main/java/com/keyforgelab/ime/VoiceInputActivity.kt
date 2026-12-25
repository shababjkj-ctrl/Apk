package com.keyforgelab.ime

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent

class VoiceInputActivity : Activity() {

    companion object {
        const val ACTION_VOICE_RESULT = "com.keyforgelab.ime.VOICE_RESULT"
        const val EXTRA_TEXT = "voice_text"
        const val EXTRA_LANG = "voice_lang"
        private const val REQ_SPEECH = 7001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lang = intent.getStringExtra(EXTRA_LANG) ?: "bn-BD"
        try {
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_PROMPT, if (lang.startsWith("bn")) "বাংলায় কথা বলুন..." else "Speak now...")
            }
            startActivityForResult(speechIntent, REQ_SPEECH)
        } catch (_: Exception) {
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SPEECH && resultCode == RESULT_OK) {
            val matches = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull()?.trim()
            if (!text.isNullOrEmpty()) {
                val broadcast = Intent(ACTION_VOICE_RESULT).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_TEXT, text)
                }
                sendBroadcast(broadcast)
            }
        }
        finish()
    }
}
