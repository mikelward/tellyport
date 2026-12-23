package tv.tellyport.data

/** Android package names, and recovering one from text pasted around it. */
object PackageNames {
    private val pattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun isValid(text: String): Boolean = text.length <= 255 && pattern.matches(text)

    /**
     * [text] as a package name: itself if it is one, else the last word in it that is one (text
     * copied with an app's package name can carry a version and line breaks with it), else null.
     */
    fun clean(text: String): String? {
        val trimmed = text.trim()
        if (isValid(trimmed)) return trimmed
        return trimmed.split(Regex("\\s+")).lastOrNull { isValid(it) }
    }
}
