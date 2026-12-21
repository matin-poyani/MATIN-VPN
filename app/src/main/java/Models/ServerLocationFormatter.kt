package Models

/** Extracts country and channel labels from names attached to subscription entries. */
object ServerLocationFormatter {
    private val countryNames = linkedMapOf(
        "US" to "United States",
        "GB" to "United Kingdom",
        "DE" to "Germany",
        "NL" to "Netherlands",
        "FR" to "France",
        "TR" to "Turkey",
        "IR" to "Iran",
        "FI" to "Finland",
        "SE" to "Sweden",
        "CA" to "Canada",
        "AU" to "Australia",
        "JP" to "Japan",
        "SG" to "Singapore",
        "IN" to "India",
        "RU" to "Russia",
        "UA" to "Ukraine",
        "PL" to "Poland",
        "IT" to "Italy",
        "ES" to "Spain",
        "CH" to "Switzerland",
        "AE" to "UAE",
        "HK" to "Hong Kong",
        "KR" to "South Korea",
        "BR" to "Brazil",
        "MX" to "Mexico",
        "NZ" to "New Zealand",
        "TW" to "Taiwan",
        "TH" to "Thailand",
        "MY" to "Malaysia",
        "ID" to "Indonesia",
        "PH" to "Philippines",
        "VN" to "Vietnam",
        "PK" to "Pakistan"
    )
    private val countryCodePattern =
        Regex("(?<![A-Z])(${countryNames.keys.joinToString("|")})(?![A-Z])", RegexOption.IGNORE_CASE)

    /** Returns the normalized location and channel labels shown in server lists. */
    fun format(title: String): Pair<String, String> {
        val normalized = title.trim()
        val (flagInTitle, titleWithoutFlag) = extractFlag(normalized)
        val countryFromFlag = flagInTitle?.let(::countryCodeFromFlag)?.let(countryNames::get)
        val code = countryCodePattern.find(normalized)?.value?.uppercase()
        val labelCountry = titleWithoutFlag
            .replace(Regex("@[A-Za-z0-9_]+"), "")
            .replace(Regex("(?i)\\bXray\\b.*$"), "")
            .replace(Regex("(?i)\\b\\d+\\s*ms\\b"), "")
            .trim(' ', '-', '|', '·')
        val country = countryFromFlag
            ?: countryNames[code]
            ?: countryNames.entries
                .sortedByDescending { it.value.length }
                .firstOrNull { labelCountry.contains(it.value, ignoreCase = true) }
                ?.value
            ?: labelCountry.takeIf(String::isNotBlank)
            ?: normalized.takeIf(String::isNotBlank)
            ?: "Unknown"

        return (flagInTitle ?: code?.let(::flagForCode) ?: "🌐") to country
    }

    fun channelName(title: String): String? =
        Regex("(?:^|\\s)(@[A-Za-z0-9_]+)")
            .find(title)
            ?.groupValues
            ?.getOrNull(1)

    private fun countryCodeFromFlag(flag: String): String? {
        val codePoints = flag.codePoints().toArray()
        if (codePoints.size != 2 || codePoints.any { it !in 0x1F1E6..0x1F1FF }) return null
        return codePoints.joinToString("") { (it - 0x1F1E6 + 'A'.code).toChar().toString() }
    }

    private fun extractFlag(title: String): Pair<String?, String> {
        var offset = 0
        while (offset < title.length) {
            val first = title.codePointAt(offset)
            val nextOffset = offset + Character.charCount(first)
            if (first in 0x1F1E6..0x1F1FF && nextOffset < title.length) {
                val second = title.codePointAt(nextOffset)
                if (second in 0x1F1E6..0x1F1FF) {
                    val flag = String(Character.toChars(first)) + String(Character.toChars(second))
                    val endOffset = nextOffset + Character.charCount(second)
                    return flag to (title.removeRange(offset, endOffset).trim())
                }
            }
            offset = nextOffset
        }
        return null to title
    }

    private fun flagForCode(code: String): String =
        code.map { char ->
            Character.toChars(0x1F1E6 + char.code - 'A'.code).concatToString()
        }.joinToString("")
}
