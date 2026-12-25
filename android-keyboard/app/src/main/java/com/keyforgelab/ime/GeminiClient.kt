package com.keyforgelab.ime

import android.content.Context

/** Backwards-compatible delegate forwarding to the universal multi-provider AiClient. */
object GeminiClient {
    fun saveToken(context: Context, token: String) = ImePrefs.setToken(context, token)
    fun getToken(context: Context): String = ImePrefs.getToken(context)
    fun ask(context: Context, prompt: String, callback: (Result<String>) -> Unit) =
        AiClient.ask(context, prompt, callback)
}
