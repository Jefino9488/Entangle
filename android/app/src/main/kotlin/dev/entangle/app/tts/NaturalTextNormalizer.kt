package dev.entangle.app.tts

import java.util.Locale

internal data class PreparedNormalizedSpeech(
    val aligned: AlignedSpeechText,
    val posTokens: List<NativeSpeechPosToken> = emptyList(),
    val usedNativeBackend: Boolean = false,
)

internal class NaturalTextNormalizer(
    private val mode: SpeechNormalizationMode = SpeechNormalizationMode.AUTO_NATIVE_PREFERRED,
    private val cleaner: DocumentSpeechCleaner = DocumentSpeechCleaner(),
    private val nativeBackend: NativeSpeechBackend = UniFfiNativeSpeechBackend(),
) {
    fun normalize(rawText: String): AlignedSpeechText = normalizeWithAnalysis(rawText).aligned

    fun normalizeWithAnalysis(rawText: String): PreparedNormalizedSpeech {
        if (rawText.isEmpty()) {
            return PreparedNormalizedSpeech(AlignedEditBuilder(rawText).build())
        }

        val cleaned = cleaner.clean(rawText)
        val cleanText = cleaned.spokenText

        if (mode != SpeechNormalizationMode.KOTLIN_FALLBACK) {
            val nativeAnalysis = nativeBackend.analyze(cleanText)
            if (nativeAnalysis != null) {
                val edits =
                    nativeAnalysis.spokenSpans.map { sp ->
                        TextRewriteEdit(sp.originalStartUtf16, sp.originalEndUtf16, sp.spoken)
                    }
                val protectedRanges =
                    nativeAnalysis.spokenSpans.map { sp ->
                        sp.originalStartUtf16 until sp.originalEndUtf16
                    }
                val pauseEdits = cleaner.collectProsodyPauseEdits(cleanText, protectedRanges)
                val secondPass = buildAlignedPass(cleanText, edits + pauseEdits)
                val composed = TextAlignmentMapper.composeAlignments(cleaned, secondPass)
                val remappedPos = remapPosTokens(nativeAnalysis.posTokens, secondPass)
                return PreparedNormalizedSpeech(
                    aligned = composed,
                    posTokens = remappedPos,
                    usedNativeBackend = true,
                )
            }
            if (mode == SpeechNormalizationMode.RUST_VERBALIZE_REQUIRED) {
                error("Native Rust speech backend is unavailable in RUST_VERBALIZE_REQUIRED mode.")
            }
        }

        val fallbackEdits = collectKotlinFallbackEdits(cleanText)
        val protectedRanges = fallbackEdits.map { it.start until it.end }
        val pauseEdits = cleaner.collectProsodyPauseEdits(cleanText, protectedRanges)
        val secondPass = buildAlignedPass(cleanText, fallbackEdits + pauseEdits)
        return PreparedNormalizedSpeech(
            aligned = TextAlignmentMapper.composeAlignments(cleaned, secondPass),
            posTokens = emptyList(),
            usedNativeBackend = false,
        )
    }

    private fun buildAlignedPass(
        source: String,
        edits: List<TextRewriteEdit>,
    ): AlignedSpeechText {
        val builder = AlignedEditBuilder(source)
        for (edit in edits.sortedWith(compareBy<TextRewriteEdit> { it.start }.thenBy { it.end })) {
            builder.replace(edit.start, edit.end, edit.replacement)
        }
        return builder.build()
    }

    private fun remapPosTokens(
        tokens: List<NativeSpeechPosToken>,
        pass: AlignedSpeechText,
    ): List<NativeSpeechPosToken> {
        if (tokens.isEmpty() || pass.mappings.isEmpty()) return emptyList()
        val mappings = pass.mappings
        return tokens.mapNotNull { tok ->
            val seg =
                mappings.firstOrNull { m ->
                    tok.startUtf16 >= m.originalStart &&
                        tok.endUtf16 <= m.originalEnd &&
                        (m.spokenEnd - m.spokenStart) == (m.originalEnd - m.originalStart)
                } ?: return@mapNotNull null
            val delta = tok.startUtf16 - seg.originalStart
            val len = tok.endUtf16 - tok.startUtf16
            tok.copy(
                startUtf16 = seg.spokenStart + delta,
                endUtf16 = seg.spokenStart + delta + len,
            )
        }
    }

    private fun collectKotlinFallbackEdits(rawText: String): List<TextRewriteEdit> {
        if (rawText.isEmpty()) return emptyList()
        val edits = mutableListOf<TextRewriteEdit>()

        fun addEdit(
            start: Int,
            end: Int,
            replacement: String,
        ) {
            if (start >= end) return
            if (edits.any { start < it.end && end > it.start }) return
            edits += TextRewriteEdit(start, end, replacement)
        }

        // 3. Chemical / scientific notation with subscripts (e.g., H₂O -> "H two O", CO₂ -> "C O two")
        CHEMICAL_FORMULA_REGEX.findAll(rawText).forEach { m ->
            val spoken = expandChemicalFormula(m.value)
            if (spoken != m.value) {
                addEdit(m.range.first, m.range.last + 1, spoken)
            }
        }

        // 4. Scientific powers (10⁻⁶, 10^6)
        SCI_POWER_REGEX.findAll(rawText).forEach { m ->
            val base = m.groupValues[1]
            val expRaw = normalizeSuperSub(m.groupValues[2])
            val negative = expRaw.startsWith("-") || expRaw.startsWith("−")
            val digits = expRaw.trimStart('-', '−', '+')
            val expNum = digits.toLongOrNull()
            if (expNum != null) {
                val baseWord = numberToWords(base.toLongOrNull() ?: 10L)
                val expWord = numberToWords(expNum)
                val signWord = if (negative) "minus " else ""
                addEdit(m.range.first, m.range.last + 1, "$baseWord to the $signWord$expWord")
            }
        }

        // 5. Full numeric dates (M/D/YYYY, e.g., 1/2/2026 -> January second, twenty twenty-six)
        FULL_DATE_REGEX.findAll(rawText).forEach { m ->
            val month = m.groupValues[1].toIntOrNull() ?: return@forEach
            val day = m.groupValues[2].toIntOrNull() ?: return@forEach
            val year = m.groupValues[3].toIntOrNull() ?: return@forEach
            if (month in 1..12 && day in 1..31 && year in 1000..2999) {
                val monthName = MONTHS[month - 1]
                val dayOrdinal = ordinalToWords(day)
                val yearWords = yearToWords(year)
                addEdit(m.range.first, m.range.last + 1, "$monthName $dayOrdinal, $yearWords")
            }
        }

        // 6. Currency ($42.50 -> forty-two dollars and fifty cents)
        CURRENCY_REGEX.findAll(rawText).forEach { m ->
            val symbol = m.groupValues[1]
            val whole = m.groupValues[2].replace(",", "").toLongOrNull() ?: return@forEach
            val centsStr = m.groupValues[3]
            val unitPair =
                when (symbol) {
                    "$" -> "dollar" to "cent"
                    "€" -> "euro" to "cent"
                    "£" -> "pound" to "pence"
                    else -> "dollar" to "cent"
                }
            val wholePart =
                "${numberToWords(whole)} ${unitPair.first}${if (whole == 1L) "" else "s"}"
            val spoken =
                if (centsStr.isNotEmpty()) {
                    val cents = centsStr.toLongOrNull() ?: 0L
                    if (cents > 0L) {
                        val centWord =
                            if (unitPair.second == "pence") "pence" else "${unitPair.second}${if (cents == 1L) "" else "s"}"
                        "$wholePart and ${numberToWords(cents)} $centWord"
                    } else {
                        wholePart
                    }
                } else {
                    wholePart
                }
            addEdit(m.range.first, m.range.last + 1, spoken)
        }

        // 7. Numeric + Unit pairs (5 mg -> five milligrams, 3.14 mmol/L, 37.5 °C)
        NUMBER_UNIT_REGEX.findAll(rawText).forEach { m ->
            val numStr = m.groupValues[1].replace(",", "")
            val unitRaw = m.groupValues[2]
            val unitEntry = UNIT_EXPANSIONS[unitRaw] ?: UNIT_EXPANSIONS[unitRaw.lowercase(Locale.US)]
            if (unitEntry != null) {
                val numericVal = numStr.toDoubleOrNull()
                val numWords = decimalOrIntegerToWords(numStr)
                val unitWords =
                    if (numericVal != null && numericVal == 1.0) unitEntry.first else unitEntry.second
                addEdit(m.range.first, m.range.last + 1, "$numWords $unitWords")
            }
        }

        // 8. Numeric ranges with en-dash or hyphen (12–16 -> twelve to sixteen, 104–118)
        NUMERIC_RANGE_REGEX.findAll(rawText).forEach { m ->
            val left = m.groupValues[1].toLongOrNull() ?: return@forEach
            val right = m.groupValues[2].toLongOrNull() ?: return@forEach
            addEdit(m.range.first, m.range.last + 1, "${numberToWords(left)} to ${numberToWords(right)}")
        }

        // 9. Percentages (50% -> fifty percent, 3.5% -> three point five percent)
        PERCENT_REGEX.findAll(rawText).forEach { m ->
            val numWords = decimalOrIntegerToWords(m.groupValues[1].replace(",", ""))
            addEdit(m.range.first, m.range.last + 1, "$numWords percent")
        }

        // 10. Fractions (1/2 -> one half, 3/4 -> three quarters) when not adjacent to date/unit slashes
        FRACTION_REGEX.findAll(rawText).forEach { m ->
            val num = m.groupValues[1].toIntOrNull() ?: return@forEach
            val den = m.groupValues[2].toIntOrNull() ?: return@forEach
            if (num in 1..99 && den in 2..99) {
                val spoken = fractionToWords(num, den)
                addEdit(m.range.first, m.range.last + 1, spoken)
            }
        }

        // 11. Standard abbreviations (Dr., Prof., e.g., i.e., Fig., Eq., Ch., pp., vs., et al.)
        ABBREVIATION_REGEX.findAll(rawText).forEach { m ->
            val key = m.value.lowercase(Locale.US)
            val repl = ABBREVIATION_EXPANSIONS[key]
            if (repl != null) {
                addEdit(m.range.first, m.range.last + 1, repl)
            }
        }

        // 12. Time of day & meridiem (8:30 a.m. -> eight thirty A M)
        TIME_REGEX.findAll(rawText).forEach { m ->
            val hour = m.groupValues[1].toIntOrNull() ?: return@forEach
            val min = m.groupValues[2].toIntOrNull() ?: return@forEach
            val meridiem = m.groupValues[3]
            if (hour in 0..23 && min in 0..59) {
                val minPart =
                    when {
                        min == 0 -> if (meridiem.isNotBlank()) "" else " o'clock"
                        min < 10 -> " oh ${numberToWords(min.toLong())}"
                        else -> " ${numberToWords(min.toLong())}"
                    }
                val merPart =
                    when {
                        meridiem.lowercase(Locale.US).startsWith("a") -> " A M"
                        meridiem.lowercase(Locale.US).startsWith("p") -> " P M"
                        else -> ""
                    }
                addEdit(m.range.first, m.range.last + 1, "${numberToWords(hour.toLong())}$minPart$merPart")
            }
        }

        // 13. Ordinals (1st -> first, 21st -> twenty-first)
        ORDINAL_REGEX.findAll(rawText).forEach { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@forEach
            addEdit(m.range.first, m.range.last + 1, ordinalToWords(n))
        }

        // 14. Standalone decimals (3.14 -> three point one four)
        DECIMAL_REGEX.findAll(rawText).forEach { m ->
            addEdit(m.range.first, m.range.last + 1, decimalOrIntegerToWords(m.value.replace(",", "")))
        }

        // 15. Confidence-aware 4-digit year vs identifier (In 2026 vs case 2026)
        FOUR_DIGIT_REGEX.findAll(rawText).forEach { m ->
            val n = m.value.toIntOrNull() ?: return@forEach
            if (n !in 1100..2099) return@forEach
            val prefixWindow = rawText.substring(0, m.range.first).trimEnd()
            val lastWord = prefixWindow.substringAfterLast(' ', prefixWindow).lowercase(Locale.US).trimEnd(':', '#')
            val spoken =
                when {
                    lastWord in ID_CONTEXT_WORDS -> numberToWords(n.toLong())
                    lastWord in YEAR_CONTEXT_WORDS || n in 1800..2099 -> yearToWords(n)
                    else -> numberToWords(n.toLong())
                }
            addEdit(m.range.first, m.range.last + 1, spoken)
        }

        // 16. Standalone Greek letters
        GREEK_REGEX.findAll(rawText).forEach { m ->
            GREEK_NAMES[m.value]?.let { name ->
                addEdit(m.range.first, m.range.last + 1, name)
            }
        }

        return edits
    }

    private fun expandChemicalFormula(token: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < token.length) {
            val ch = token[i]
            val subDigit = SUBSCRIPT_DIGITS[ch]
            when {
                subDigit != null -> {
                    if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                    sb.append(numberToWords(subDigit.toLong())).append(' ')
                }
                ch.isDigit() -> {
                    val start = i
                    while (i < token.length && token[i].isDigit()) i++
                    val num = token.substring(start, i).toLongOrNull()
                    if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                    if (num != null) sb.append(numberToWords(num)).append(' ')
                    continue
                }
                ch.isUpperCase() -> {
                    if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun normalizeSuperSub(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                append(SUPERSCRIPT_MAP[ch] ?: SUBSCRIPT_DIGITS[ch]?.digitToChar() ?: ch)
            }
        }

    private fun decimalOrIntegerToWords(raw: String): String {
        val clean = raw.trim()
        val parts = clean.split('.')
        val whole = parts[0].toLongOrNull() ?: return raw
        val wholeWords = numberToWords(whole)
        if (parts.size == 1 || parts[1].isEmpty()) return wholeWords
        val fracWords = parts[1].mapNotNull { ch -> ch.digitToIntOrNull()?.let { DIGIT_WORDS[it] } }.joinToString(" ")
        return "$wholeWords point $fracWords"
    }

    private fun fractionToWords(
        num: Int,
        den: Int,
    ): String {
        val numWord = numberToWords(num.toLong())
        val denWord =
            when (den) {
                2 -> if (num == 1) "half" else "halves"
                4 -> if (num == 1) "quarter" else "quarters"
                else -> {
                    val base = ordinalToWords(den)
                    if (num == 1) base else "${base}s"
                }
            }
        return "$numWord $denWord"
    }

    private fun yearToWords(year: Int): String {
        if (year == 2000) return "two thousand"
        if (year in 2001..2009) return "two thousand ${numberToWords((year - 2000).toLong())}"
        val hi = year / 100
        val lo = year % 100
        return when {
            lo == 0 -> "${numberToWords(hi.toLong())} hundred"
            lo < 10 -> "${numberToWords(hi.toLong())} oh ${numberToWords(lo.toLong())}"
            else -> "${numberToWords(hi.toLong())} ${numberToWords(lo.toLong())}"
        }
    }

    private fun ordinalToWords(n: Int): String {
        ORDINAL_SPECIALS[n]?.let { return it }
        if (n < 100) {
            val tens = (n / 10) * 10
            val ones = n % 10
            if (ones == 0) {
                val base = numberToWords(tens.toLong())
                return if (base.endsWith("y")) "${base.dropLast(1)}ieth" else "${base}th"
            }
            return "${numberToWords(tens.toLong())}-${ordinalToWords(ones)}"
        }
        val words = numberToWords(n.toLong())
        val lastSep = maxOf(words.lastIndexOf(' '), words.lastIndexOf('-'))
        val tail = if (lastSep >= 0) words.substring(lastSep + 1) else words
        val prefix = if (lastSep >= 0) words.substring(0, lastSep + 1) else ""
        val tailOrdinal =
            when (tail) {
                "one" -> "first"
                "two" -> "second"
                "three" -> "third"
                "five" -> "fifth"
                "eight" -> "eighth"
                "nine" -> "ninth"
                "twelve" -> "twelfth"
                else -> if (tail.endsWith("y")) "${tail.dropLast(1)}ieth" else "${tail}th"
            }
        return "$prefix$tailOrdinal"
    }

    fun numberToWords(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) return "minus ${numberToWords(-n)}"
        val parts = mutableListOf<String>()
        var rem = n
        var scaleIdx = 0
        while (rem > 0L && scaleIdx < SCALES.size) {
            val chunk = (rem % 1000L).toInt()
            if (chunk > 0) {
                val words = underThousandToWords(chunk)
                val scale = SCALES[scaleIdx]
                parts += if (scale.isEmpty()) words else "$words $scale"
            }
            rem /= 1000L
            scaleIdx++
        }
        return parts.reversed().joinToString(" ")
    }

    private fun underThousandToWords(n: Int): String {
        val parts = mutableListOf<String>()
        val hundreds = n / 100
        val rem = n % 100
        if (hundreds > 0) {
            parts += "${ONES[hundreds]} hundred"
        }
        if (rem > 0) {
            if (rem < 20) {
                parts += ONES[rem]
            } else {
                val tens = TENS[rem / 10]
                val ones = rem % 10
                parts += if (ones > 0) "$tens-${ONES[ones]}" else tens
            }
        }
        return parts.joinToString(" ")
    }

    companion object {
        private val CHEMICAL_FORMULA_REGEX =
            Regex("""\b(?:[A-Z][a-z]?(?:[₀-₉]+|\d*)){1,5}[₀-₉][A-Za-z₀-₉]*\b|\bH2O\b|\bCO2\b|\bO2\b|\bN2\b|\bCH4\b""")
        private val SCI_POWER_REGEX = Regex("""\b(\d+)\s*(?:\^(?=[\-+⁰¹²³⁴⁵⁶⁷⁸⁹\d])|(?=[⁻⁺⁰¹²³⁴⁵⁶⁷⁸⁹]))([⁻⁺\-+]?[⁰¹²³⁴⁵⁶⁷⁸⁹\d]+)""")
        private val FULL_DATE_REGEX = Regex("""\b(\d{1,2})/(\d{1,2})/(\d{4})\b""")
        private val CURRENCY_REGEX = Regex("""([$€£])(\d[\d,]*)(?:\.(\d{2}))?\b""")
        private val NUMBER_UNIT_REGEX =
            Regex(
                """\b(\d[\d,]*(?:\.\d+)?)\s*(mg|mcg|μg|ug|g|kg|mL|ml|L|mmol/L|mg/dL|mmHg|°C|°F|km/h|m/s|Hz|kHz|MHz|GHz|KB|MB|GB|KiB|MiB|GiB|ms|s|min|hr|hrs|nm|μm|mm|cm|km)\b""",
            )
        private val NUMERIC_RANGE_REGEX = Regex("""\b(\d{1,5})\s*[–\-]\s*(\d{1,5})\b""")
        private val PERCENT_REGEX = Regex("""\b(\d[\d,]*(?:\.\d+)?)%""")
        private val FRACTION_REGEX = Regex("""(?<![/\d])(\d{1,2})/(\d{1,2})(?![/\dA-Za-z])""")
        private val ABBREVIATION_REGEX =
            Regex(
                """\b(?:Dr|Prof|Mr|Mrs|Ms|Fig|Eq|Ch|Sec|Vol|vs|etc|pp|p)\.|(?i:\bNo\.(?=\s*\d)|\be\.g\.|i\.e\.|et\s+al\.|D\.C\.|U\.S\.)""",
            )
        private val TIME_REGEX = Regex("""\b(\d{1,2}):(\d{2})(?:\s*(a\.m\.|p\.m\.|AM|PM|am|pm))?\b""")
        private val ORDINAL_REGEX = Regex("""\b(\d{1,4})(?:st|nd|rd|th)\b""")
        private val DECIMAL_REGEX = Regex("""\b\d[\d,]*\.\d+\b""")
        private val FOUR_DIGIT_REGEX = Regex("""\b\d{4}\b""")
        private val GREEK_REGEX = Regex("[αβγδΔλμσπΩ]")

        private val SUBSCRIPT_DIGITS =
            mapOf('₀' to 0, '₁' to 1, '₂' to 2, '₃' to 3, '₄' to 4, '₅' to 5, '₆' to 6, '₇' to 7, '₈' to 8, '₉' to 9)

        private val SUPERSCRIPT_MAP =
            mapOf(
                '⁰' to '0',
                '¹' to '1',
                '²' to '2',
                '³' to '3',
                '⁴' to '4',
                '⁵' to '5',
                '⁶' to '6',
                '⁷' to '7',
                '⁸' to '8',
                '⁹' to '9',
                '⁻' to '-',
                '⁺' to '+',
            )

        private val MONTHS =
            listOf(
                "January",
                "February",
                "March",
                "April",
                "May",
                "June",
                "July",
                "August",
                "September",
                "October",
                "November",
                "December",
            )

        private val DIGIT_WORDS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
        private val ONES =
            listOf(
                "",
                "one",
                "two",
                "three",
                "four",
                "five",
                "six",
                "seven",
                "eight",
                "nine",
                "ten",
                "eleven",
                "twelve",
                "thirteen",
                "fourteen",
                "fifteen",
                "sixteen",
                "seventeen",
                "eighteen",
                "nineteen",
            )
        private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        private val SCALES = listOf("", "thousand", "million", "billion")

        private val ORDINAL_SPECIALS =
            mapOf(
                1 to "first",
                2 to "second",
                3 to "third",
                4 to "fourth",
                5 to "fifth",
                6 to "sixth",
                7 to "seventh",
                8 to "eighth",
                9 to "ninth",
                10 to "tenth",
                11 to "eleventh",
                12 to "twelfth",
                13 to "thirteenth",
                14 to "fourteenth",
                15 to "fifteenth",
                16 to "sixteenth",
                17 to "seventeenth",
                18 to "eighteenth",
                19 to "nineteenth",
                20 to "twentieth",
                30 to "thirtieth",
            )

        private val YEAR_CONTEXT_WORDS = setOf("in", "on", "from", "since", "until", "circa", "around", "before", "after", "year")
        private val ID_CONTEXT_WORDS =
            setOf("case", "id", "code", "number", "no", "port", "room", "patient", "item", "lot", "model", "version", "build")

        private val UNIT_EXPANSIONS =
            mapOf(
                "mg" to ("milligram" to "milligrams"),
                "mcg" to ("microgram" to "micrograms"),
                "μg" to ("microgram" to "micrograms"),
                "ug" to ("microgram" to "micrograms"),
                "g" to ("gram" to "grams"),
                "kg" to ("kilogram" to "kilograms"),
                "mL" to ("milliliter" to "milliliters"),
                "ml" to ("milliliter" to "milliliters"),
                "L" to ("liter" to "liters"),
                "mmol/L" to ("millimole per liter" to "millimoles per liter"),
                "mg/dL" to ("milligram per deciliter" to "milligrams per deciliter"),
                "mmHg" to ("millimeter of mercury" to "millimeters of mercury"),
                "°C" to ("degree Celsius" to "degrees Celsius"),
                "°F" to ("degree Fahrenheit" to "degrees Fahrenheit"),
                "km/h" to ("kilometer per hour" to "kilometers per hour"),
                "m/s" to ("meter per second" to "meters per second"),
                "Hz" to ("hertz" to "hertz"),
                "kHz" to ("kilohertz" to "kilohertz"),
                "MHz" to ("megahertz" to "megahertz"),
                "GHz" to ("gigahertz" to "gigahertz"),
                "KB" to ("kilobyte" to "kilobytes"),
                "MB" to ("megabyte" to "megabytes"),
                "GB" to ("gigabyte" to "gigabytes"),
                "KiB" to ("kibibyte" to "kibibytes"),
                "MiB" to ("mebibyte" to "mebibytes"),
                "GiB" to ("gibibyte" to "gibibytes"),
                "ms" to ("millisecond" to "milliseconds"),
                "s" to ("second" to "seconds"),
                "min" to ("minute" to "minutes"),
                "hr" to ("hour" to "hours"),
                "hrs" to ("hour" to "hours"),
                "nm" to ("nanometer" to "nanometers"),
                "μm" to ("micrometer" to "micrometers"),
                "mm" to ("millimeter" to "millimeters"),
                "cm" to ("centimeter" to "centimeters"),
                "km" to ("kilometer" to "kilometers"),
            )

        private val ABBREVIATION_EXPANSIONS =
            mapOf(
                "dr." to "Doctor",
                "prof." to "Professor",
                "mr." to "Mister",
                "mrs." to "Missus",
                "ms." to "Ms",
                "fig." to "Figure",
                "eq." to "Equation",
                "ch." to "Chapter",
                "sec." to "Section",
                "vol." to "Volume",
                "no." to "Number",
                "vs." to "versus",
                "etc." to "et cetera",
                "pp." to "pages",
                "p." to "page",
                "e.g." to "for example",
                "i.e." to "that is",
                "et al." to "et al",
                "d.c." to "D C",
                "u.s." to "U S",
            )

        private val GREEK_NAMES =
            mapOf(
                "α" to "alpha",
                "β" to "beta",
                "γ" to "gamma",
                "δ" to "delta",
                "Δ" to "delta",
                "λ" to "lambda",
                "μ" to "mu",
                "σ" to "sigma",
                "π" to "pi",
                "Ω" to "omega",
            )
    }
}
