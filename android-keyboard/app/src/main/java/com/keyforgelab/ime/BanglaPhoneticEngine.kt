package com.keyforgelab.ime

object BanglaPhoneticEngine {
    private data class Rule(
        val latin: String,
        val bangla: String,
        val kar: String = "",
        val isVowel: Boolean = false
    )

    private val rules = listOf(
        Rule("chh", "ছ"),
        Rule("kSh", "ক্ষ"),
        Rule("ngk", "ঙ্ক"),
        Rule("ngg", "ঙ্গ"),
        Rule("shch", "শ্চ"),
        Rule("shr", "শ্র"),
        Rule("ndh", "ন্ধ"),
        Rule("sth", "স্থ"),
        Rule("kkh", "ক্ষ"),
        Rule("ng", "ং"),
        Rule("Ng", "ঙ"),
        Rule("kh", "খ"),
        Rule("gh", "ঘ"),
        Rule("ch", "চ"),
        Rule("jh", "ঝ"),
        Rule("Th", "ঠ"),
        Rule("Dh", "ঢ"),
        Rule("th", "থ"),
        Rule("dh", "ধ"),
        Rule("ph", "ফ"),
        Rule("bh", "ভ"),
        Rule("sh", "শ"),
        Rule("Sh", "ষ"),
        Rule("Rh", "ঢ়"),
        Rule("kk", "ক্ক"),
        Rule("kt", "ক্ত"),
        Rule("kr", "ক্র"),
        Rule("gr", "গ্র"),
        Rule("tr", "ত্র"),
        Rule("dr", "দ্র"),
        Rule("pr", "প্র"),
        Rule("br", "ব্র"),
        Rule("nt", "ন্ত"),
        Rule("nd", "ন্দ"),
        Rule("st", "স্ত"),
        Rule("sp", "স্প"),
        Rule("sk", "স্ক"),
        Rule(",,", "্"),
        Rule("ee", "ঈ", "ী", true),
        Rule("oo", "ঊ", "ূ", true),
        Rule("oi", "ঐ", "ৈ", true),
        Rule("ou", "ঔ", "ৌ", true),
        Rule("ri", "ঋ", "ৃ", true),
        Rule("a", "আ", "া", true),
        Rule("i", "ই", "ি", true),
        Rule("I", "ঈ", "ী", true),
        Rule("u", "উ", "ু", true),
        Rule("U", "ঊ", "ূ", true),
        Rule("e", "এ", "ে", true),
        Rule("O", "ও", "ো", true),
        Rule("o", "অ", "", true),
        Rule("k", "ক"),
        Rule("g", "গ"),
        Rule("c", "চ"),
        Rule("j", "জ"),
        Rule("T", "ট"),
        Rule("D", "ড"),
        Rule("N", "ণ"),
        Rule("t", "ত"),
        Rule("d", "দ"),
        Rule("n", "ন"),
        Rule("p", "প"),
        Rule("f", "ফ"),
        Rule("b", "ব"),
        Rule("v", "ভ"),
        Rule("m", "ম"),
        Rule("z", "য"),
        Rule("y", "য়"),
        Rule("Y", "য"),
        Rule("r", "র"),
        Rule("l", "ল"),
        Rule("S", "শ"),
        Rule("s", "স"),
        Rule("h", "হ"),
        Rule("R", "ড়"),
        Rule("q", "ক"),
        Rule("w", "ও"),
        Rule("x", "ক্স"),
        Rule("^", "ঁ"),
        Rule(":", "ঃ"),
        Rule("+", "্"),
        Rule("0", "০"),
        Rule("1", "১"),
        Rule("2", "২"),
        Rule("3", "৩"),
        Rule("4", "৪"),
        Rule("5", "৫"),
        Rule("6", "৬"),
        Rule("7", "৭"),
        Rule("8", "৮"),
        Rule("9", "৯"),
        Rule(".", "।")
    )

    private val nonConsonantSigns = setOf("ং", "ঃ", "ঁ", "্", "।", "০", "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯")

    fun convert(input: String): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder()
        var i = 0
        var lastWasConsonant = false

        while (i < input.length) {
            var matched: Rule? = null
            for (rule in rules) {
                if (input.startsWith(rule.latin, i)) {
                    matched = rule
                    break
                }
            }
            if (matched == null) {
                out.append(input[i])
                lastWasConsonant = false
                i += 1
                continue
            }
            if (matched.isVowel) {
                if (lastWasConsonant) {
                    out.append(matched.kar)
                } else {
                    out.append(matched.bangla)
                }
                lastWasConsonant = false
            } else {
                out.append(matched.bangla)
                lastWasConsonant = !nonConsonantSigns.contains(matched.bangla)
            }
            i += matched.latin.length
        }
        return out.toString()
    }
}
