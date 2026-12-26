package tv.tellyport.data

/** The other names people type for a country, for the city searches. */
object CountryNames {
    private val OTHER_NAMES = mapOf(
        "GB" to listOf("UK", "Britain", "Great Britain"),
        "US" to listOf("USA", "America"),
        "AU" to listOf("AUS", "Aussie"),
        "NZ" to listOf("Aotearoa"),
        "AE" to listOf("UAE", "Emirates"),
        "NL" to listOf("Holland"),
        "DE" to listOf("Deutschland"),
        "KR" to listOf("ROK"),
        "ZA" to listOf("RSA")
    )

    fun others(code: String): List<String> = OTHER_NAMES[code].orEmpty()

    /** Whether [text] is exactly this country's [name], its [code], or another name for it. */
    fun matches(text: String, code: String, name: String): Boolean {
        val typed = FuzzyTextMatcher.foldDiacritics(text.trim())
        return typed.equals(code, ignoreCase = true) ||
            typed.equals(FuzzyTextMatcher.foldDiacritics(name), ignoreCase = true) ||
            others(code).any { typed.equals(it, ignoreCase = true) }
    }
}
