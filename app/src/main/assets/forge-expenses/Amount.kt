package org.forge.expenses

/** Храним сотые доли целыми числами, чтобы при сложении не терялись копейки. */
internal object Amount {
    private val syntax = Regex("""[0-9]{1,9}([,.][0-9]{1,2})?""")
    const val MAX = 99_999_999_999L

    fun parse(text: String): Long? {
        val value = text.trim().replace(',', '.')
        if (!syntax.matches(value)) return null
        val units = value.substringBefore('.').toLong()
        val fraction = value.substringAfter('.', "").padEnd(2, '0').toLong()
        return (units * 100 + fraction).takeIf { it in 1..MAX }
    }

    fun show(cents: Long) = "${cents / 100},${(cents % 100).toString().padStart(2, '0')}"
}
