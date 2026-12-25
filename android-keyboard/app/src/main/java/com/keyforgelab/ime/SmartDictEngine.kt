package com.keyforgelab.ime

import android.content.Context

object SmartDictEngine {

    private val commonEnglish = listOf(
        "about", "after", "again", "always", "amazing", "android", "answer", "anything",
        "because", "before", "better", "between", "birthday", "business", "button",
        "cannot", "change", "check", "coming", "company", "computer", "confirm", "contact",
        "custom", "delivery", "details", "dinner", "doctor", "during", "email", "english",
        "evening", "everyone", "everything", "example", "family", "favorite", "feature",
        "finish", "follow", "friend", "friends", "friday", "future", "github", "going",
        "google", "great", "happy", "hello", "helpful", "here", "home", "hours", "house",
        "however", "important", "information", "inside", "invoice", "keyboard", "later",
        "learning", "letter", "little", "location", "looking", "love", "market", "maybe",
        "meeting", "message", "minute", "mobile", "money", "morning", "mother", "music",
        "needed", "never", "night", "nothing", "number", "office", "online", "order",
        "other", "outside", "payment", "people", "perfect", "person", "phone", "photo",
        "picture", "please", "point", "possible", "power", "price", "problem", "project",
        "question", "quick", "ready", "really", "reason", "remember", "reply", "report",
        "request", "result", "right", "school", "search", "second", "secret", "send",
        "sending", "service", "share", "should", "simple", "smart", "something", "sorry",
        "special", "start", "status", "still", "story", "study", "sunday", "support",
        "system", "thank", "thanks", "their", "there", "these", "thing", "think", "today",
        "together", "tomorrow", "tonight", "travel", "update", "using", "video", "voice",
        "waiting", "water", "welcome", "where", "which", "while", "without", "work",
        "working", "world", "would", "write", "wrong", "yesterday", "yours"
    )

    private val banglaPhoneticSuggestions = listOf(
        "ami" to "আমি", "amar" to "আমার", "amra" to "আমরা", "amader" to "আমাদের",
        "apni" to "আপনি", "apnar" to "আপনার", "tumi" to "তুমি", "tomar" to "তোমার",
        "kemon" to "কেমন", "achen" to "আছেন", "acho" to "আছো", "bhalo" to "ভালো",
        "valo" to "ভালো", "khub" to "খুব", "dhonnobad" to "ধন্যবাদ", "bangla" to "বাংলা",
        "bangladesh" to "বাংলাদেশ", "bhai" to "ভাই", "vai" to "ভাই", "apu" to "আপু",
        "kotha" to "কথা", "kothay" to "কোথায়", "jabo" to "যাব", "aschi" to "আসছি",
        "asbo" to "আসব", "ekhon" to "এখন", "pore" to "পরে", "ajke" to "আজকে",
        "kalke" to "কালকে", "sokale" to "সকালে", "rate" to "রাতে", "bari" to "বাড়ি",
        "office" to "অফিস", "taka" to "টাকা", "dam" to "দাম", "koto" to "কত",
        "sundor" to "সুন্দর", "thik" to "ঠিক", "ache" to "আছে", "nai" to "নাই",
        "hobe" to "হবে", "korbo" to "করব", "koren" to "করেন", "dekha" to "দেখা",
        "bujhte" to "বুঝতে", "perechi" to "পেরেছি", "salam" to "সালাম", "assalamu" to "আসসালামু",
        "alaikum" to "আলাইকুম", "inshallah" to "ইনশাআল্লাহ", "alhamdulillah" to "আলহামদুলিল্লাহ",
        "khabar" to "খাবার", "pani" to "পানি", "somoy" to "সময়", "phone" to "ফোন",
        "message" to "মেসেজ", "pathao" to "পাঠাও", "dain" to "দিন", "daon" to "দাও",
        "bondhu" to "বন্ধু", "baba" to "বাবা", "ma" to "মা", "basha" to "বাসা"
    )

    fun suggestEnglish(context: Context, prefix: String, limit: Int = 4): List<String> {
        val clean = prefix.trim().lowercase()
        if (clean.isEmpty()) return emptyList()
        val learned = ImePrefs.getLearnedWords(context)
            .filter { it.lowercase().startsWith(clean) && it.lowercase() != clean }
        val builtIn = commonEnglish.filter { it.startsWith(clean) && it != clean }
        return (learned + builtIn).distinctBy { it.lowercase() }.take(limit)
    }

    fun suggestBangla(rawLatin: String, limit: Int = 4): List<String> {
        val clean = rawLatin.trim().lowercase()
        if (clean.isEmpty()) return emptyList()
        val converted = BanglaPhoneticEngine.convert(rawLatin)
        val matched = banglaPhoneticSuggestions
            .filter { it.first.startsWith(clean) }
            .map { it.second }
        return (listOf(converted) + matched).distinct().take(limit)
    }
}
