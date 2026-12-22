package tv.tellyport.apps

// Ported from mikelward/typelauncher's AppDisambiguation.kt, which tells regional variants of one
// app apart in its icon grid. Keep the two in step when one learns a new case.

// Recognised reverse-DNS prefixes that effectively act as eTLDs in Android
// package names. Multi-component entries are matched first so e.g.
// `com.au.foo.bar` resolves to brand `foo`, not `au`.
//
// This is intentionally a small hard-coded subset rather than the full Public
// Suffix List — pulling in the PSL just to disambiguate launcher icons would
// be far more weight than the feature warrants.
private val ETLD_PREFIXES: List<List<String>> = listOf(
    "co.uk", "com.au", "co.jp", "co.kr", "co.nz", "com.br", "com.mx", "com.cn",
    "com.tr", "com.sg", "com.hk", "com.tw",
    // com.ie — reverse-DNS of ie.com (used by some Irish/UK apps, e.g. com.ie.capitalone.uk)
    // com.konylabs — Kony/Temenos mobile-platform prefix; the brand follows it
    "com.ie", "com.konylabs",
    "com", "org", "net", "io", "app", "dev", "co",
    "de", "fr", "jp", "ru", "uk", "us",
).map { it.split('.') }
    .sortedByDescending { it.size }

// ISO 3166-1 alpha-2 country codes plus "uk" (which the standard spells "gb"
// but Android packages routinely use the colloquial form). "tv" (Tuvalu) and
// "cd" (DR Congo) are deliberately omitted because they collide with common
// English abbreviations — "Google TV" / "Foo CD" should not be treated as
// regional variants of "Google" / "Foo". Non-ISO regional markers (EMEA,
// APAC, ANZ, etc.) are deliberately excluded — keeping the suffix-recognition
// set to a closed standard avoids false-classifying real brands like
// ANZ-the-bank as regional variants. The single non-ISO marker we *do*
// accept ("intl") lives in REGIONAL_MARKERS below and only fires after the
// suffix gate has already accepted a group via all-same-suffix, so it can't
// expand the set of groups that get treated as regional families.
private val COUNTRY_CODES: Set<String> = buildSet {
    addAll(
        listOf(
            "ad", "ae", "af", "ag", "ai", "al", "am", "ao", "aq", "ar", "as", "at", "au", "aw", "ax", "az",
            "ba", "bb", "bd", "be", "bf", "bg", "bh", "bi", "bj", "bl", "bm", "bn", "bo", "bq", "br", "bs",
            "bt", "bv", "bw", "by", "bz",
            "ca", "cc", "cf", "cg", "ch", "ci", "ck", "cl", "cm", "cn", "co", "cr", "cu", "cv", "cw", "cx",
            "cy", "cz",
            "de", "dj", "dk", "dm", "do", "dz",
            "ec", "ee", "eg", "eh", "er", "es", "et",
            "fi", "fj", "fk", "fm", "fo", "fr",
            "ga", "gb", "gd", "ge", "gf", "gg", "gh", "gi", "gl", "gm", "gn", "gp", "gq", "gr", "gs", "gt",
            "gu", "gw", "gy",
            "hk", "hm", "hn", "hr", "ht", "hu",
            "id", "ie", "il", "im", "in", "io", "iq", "ir", "is", "it",
            "je", "jm", "jo", "jp",
            "ke", "kg", "kh", "ki", "km", "kn", "kp", "kr", "kw", "ky", "kz",
            "la", "lb", "lc", "li", "lk", "lr", "ls", "lt", "lu", "lv", "ly",
            "ma", "mc", "md", "me", "mf", "mg", "mh", "mk", "ml", "mm", "mn", "mo", "mp", "mq", "mr", "ms",
            "mt", "mu", "mv", "mw", "mx", "my", "mz",
            "na", "nc", "ne", "nf", "ng", "ni", "nl", "no", "np", "nr", "nu", "nz",
            "om",
            "pa", "pe", "pf", "pg", "ph", "pk", "pl", "pm", "pn", "pr", "ps", "pt", "pw", "py",
            "qa",
            "re", "ro", "rs", "ru", "rw",
            "sa", "sb", "sc", "sd", "se", "sg", "sh", "si", "sj", "sk", "sl", "sm", "sn", "so", "sr", "ss",
            "st", "sv", "sx", "sy", "sz",
            "tc", "td", "tf", "tg", "th", "tj", "tk", "tl", "tm", "tn", "to", "tr", "tt", "tw", "tz",
            "ua", "ug", "um", "us", "uy", "uz",
            "va", "vc", "ve", "vg", "vi", "vn", "vu",
            "wf", "ws",
            "ye", "yt",
            "za", "zm", "zw",
        ),
    )
    add("uk")
}

// Non-ISO regional markers used as a fallback by the tail picker when no
// country code is present. Kept as a separate set from COUNTRY_CODES so they
// only influence the badge text after the suffix gate has already accepted
// a group via all-same-suffix; they are *not* recognised as suffixes (which
// would risk treating "ANZ Bank" as a regional variant of "Bank"). The
// canonical case is Chase / Chase International — `com.chase.sig.android`
// and `com.chase.intl` ship with the literal display name "Chase", so the
// gate accepts them, and we want the international app to render with an
// "INTL" badge so the user can tell the two apart in the icon grid.
private val REGIONAL_MARKERS: Set<String> = setOf("intl")

// Whitespace splitter shared by every label-token parse in this module. `\s`
// alone matches only ASCII whitespace on the JVM, so `\p{Z}` (the Unicode
// Separator general category) is unioned in to cover non-breaking space
// (U+00A0), narrow no-break space (U+202F), ideographic space (U+3000), and
// the rest of the Unicode space separators. This keeps the split consistent
// with Kotlin's `String.trim()`, which strips Unicode whitespace via
// `Char.isWhitespace()` / `isSpaceChar()`: without it, an app label whose
// brand and tag are joined by a non-breaking space survives `trim()` as a
// single token, so a trailing "(US)" tag would never be recognised and the
// regional badge would silently vanish. Note: the `(?U)` inline flag does the
// same job on the JVM but is a syntax error on Android's ICU regex engine, so
// the explicit `[\s\p{Z}]` class is used instead — both engines accept it.
private val WHITESPACE_REGEX = Regex("""[\s\p{Z}]+""")

/**
 * The "brand" component of an Android package name — the first component after
 * any recognised eTLD prefix. Returns null only for empty input. Examples:
 *  - `com.americanexpress.android.acctsvcs.us` → `americanexpress`
 *  - `com.chase.sig.android`                   → `chase`
 *  - `co.uk.bigbank.app`                       → `bigbank`
 *  - `org.fdroid.fdroid`                       → `fdroid`
 *  - `de.dwd.warnapp`                          → `dwd`
 *  - `typelauncher.app.fake0`                  → `typelauncher`
 */
internal fun brandKey(packageName: String): String? {
    val components = packageName.split('.').filter { it.isNotEmpty() }
    if (components.isEmpty()) return null
    for (parts in ETLD_PREFIXES) {
        if (components.size > parts.size && components.subList(0, parts.size) == parts) {
            return components[parts.size]
        }
    }
    return components.firstOrNull()
}

internal data class AmbiguityKey(val brand: String, val firstWord: String)

private fun ambiguityKey(packageName: String, name: String): AmbiguityKey? {
    val brand = brandKey(packageName) ?: return null
    val word = firstWord(name)
    if (word.isEmpty()) return null
    return AmbiguityKey(brand, word.lowercase())
}

private fun firstWord(name: String): String =
    name.trim().split(WHITESPACE_REGEX).firstOrNull().orEmpty()

private fun nameSuffix(name: String): String {
    val parts = name.trim().split(WHITESPACE_REGEX, limit = 2)
    return parts.getOrNull(1).orEmpty()
}

private fun cleanedSuffix(suffix: String): String =
    suffix.trim().trim('(', ')', '[', ']', '-', '–', '—').trim()

// True if the suffix is a recognised country tag — "UK" / "(US)" / "AU" all
// qualify, but "Cloud" / "Premium" / "TV" do not.
private fun isCountryCodeSuffix(suffix: String): Boolean {
    val cleaned = cleanedSuffix(suffix)
    if (cleaned.isEmpty()) return false
    return cleaned.lowercase() in COUNTRY_CODES
}

/** One app as far as telling it apart from others goes. */
data class AppIdentity(val label: String, val packageName: String)

/**
 * A short tag for each app whose name could be mistaken for another app's: apps from the same
 * brand whose names start with the same word, where one name ends in a country code or the
 * names are identical. The tag is the country code in the package name (`com.cbs.ott.uk` is
 * "UK"), or "INTL". Apps that need no tag, or for which none can be found, are left out.
 *
 * Keyed by package name.
 */
fun computeDisambiguators(apps: List<AppIdentity>): Map<String, String> {
    val groups = apps.distinctBy { it.packageName }.groupBy { ambiguityKey(it.packageName, it.label) }
    val result = mutableMapOf<String, String>()
    for ((key, group) in groups) {
        if (key == null || group.size < 2) continue
        val suffixes = group.map { nameSuffix(it.label) }
        val anyCountryCode = suffixes.any { isCountryCodeSuffix(it) }
        val allSameSuffix = suffixes.map { cleanedSuffix(it).lowercase() }.toSet().size == 1
        if (!anyCountryCode && !allSameSuffix) continue
        val tails = group.map { app ->
            val components = app.packageName.split('.').filter { it.isNotEmpty() }
            val brandIndex = components.indexOf(key.brand)
            val tail = if (brandIndex in 0 until (components.size - 1)) {
                components.subList(brandIndex + 1, components.size)
            } else {
                emptyList()
            }
            app to tail
        }
        val commonPrefixLen = longestCommonPrefixLength(tails.map { it.second })
        for ((app, tail) in tails) {
            val badge = pickDisambiguator(tail.drop(commonPrefixLen))
            if (badge.isNotEmpty()) result[app.packageName] = badge
        }
    }
    return result
}

/**
 * Packages whose label is the same as another app's and that [computeDisambiguators] found no
 * tag for: for these, only the package name tells them apart.
 */
fun indistinguishablePackages(apps: List<AppIdentity>, tags: Map<String, String>): Set<String> =
    apps.distinctBy { it.packageName }
        .groupBy { it.label.trim().lowercase() }
        .values
        .filter { it.size > 1 }
        .flatMap { group ->
            // A tag, or the lack of one, tells an app apart only if no other member shares it:
            // "Paramount+" beside "Paramount+ (UK)" needs nothing more.
            val tagCounts = group.groupingBy { tags[it.packageName] }.eachCount()
            group.filter { tagCounts.getValue(tags[it.packageName]) > 1 }
        }
        .map { it.packageName }
        .toSet()

private fun longestCommonPrefixLength(lists: List<List<String>>): Int {
    if (lists.isEmpty()) return 0
    val minLen = lists.minOf { it.size }
    for (i in 0 until minLen) {
        val first = lists[0][i]
        if (lists.any { it[i] != first }) return i
    }
    return minLen
}

private fun pickDisambiguator(remainingTail: List<String>): String {
    val countryCode = remainingTail.firstOrNull { it.lowercase() in COUNTRY_CODES }
    if (countryCode != null) return countryCode.uppercase()
    val regional = remainingTail.firstOrNull { it.lowercase() in REGIONAL_MARKERS }
    return regional?.uppercase().orEmpty()
}

