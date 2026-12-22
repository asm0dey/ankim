package io.github.asm0dey.ankim.importer

private val digits = Regex("""\p{Nd}+""")

/** Names of decks, level by level, with numbers by their value: "A::2", "A::10", "B". */
internal val naturalOrder: Comparator<String> =
    Comparator { a, b ->
        val levels = a.split("::").zip(b.split("::"))
        levels.firstNotNullOfOrNull { (one, other) -> compareNaturally(one, other).takeIf { it != 0 } }
            ?: compareValuesBy(a, b, { it.split("::").size }, { it })
    }

private fun compareNaturally(
    a: String,
    b: String,
): Int {
    var atA = 0
    var atB = 0
    while (atA < a.length && atB < b.length) {
        val numberA = digits.matchAt(a, atA)
        val numberB = digits.matchAt(b, atB)
        if (numberA != null && numberB != null) {
            val (valueA, valueB) = listOf(numberA, numberB).map { number -> number.value.decimal().trimStart('0') }
            val order = compareValuesBy(valueA, valueB, { it.length }, { it })
            if (order != 0) return order
            atA = numberA.range.last + 1
            atB = numberB.range.last + 1
        } else if (numberA != null || numberB != null) {
            // By code point, digits of different scripts would stand on both sides of a letter.
            return if (numberA != null) -1 else 1
        } else {
            val (charA, charB) = a.codePointAt(atA) to b.codePointAt(atB)
            if (charA != charB) return charA.compareTo(charB)
            atA += Character.charCount(charA)
            atB += Character.charCount(charB)
        }
    }
    return (a.length - atA).compareTo(b.length - atB)
}

/** The digits of any script as 0 to 9. */
private fun String.decimal() = buildString { this@decimal.codePoints().forEach { append(Character.digit(it, 10)) } }
