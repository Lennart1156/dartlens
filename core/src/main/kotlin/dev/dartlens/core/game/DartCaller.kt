package dev.dartlens.core.game

/** English caller phrases for the voice caller, like a referee on the microphone. */
object DartCaller {
    private val ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val TENS = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    /** Words for 0 to 999, for example 180 -> "one hundred and eighty". */
    fun numberWords(n: Int): String {
        if (n < 0) return "minus " + numberWords(-n)
        if (n < 20) return ONES[n]
        if (n < 100) {
            val t = n / 10
            val r = n % 10
            return if (r == 0) TENS[t] else TENS[t] + " " + ONES[r]
        }
        if (n < 1000) {
            val h = n / 100
            val r = n % 100
            return if (r == 0) ONES[h] + " hundred" else ONES[h] + " hundred and " + numberWords(r)
        }
        return n.toString()
    }

    private fun cap(s: String): String = s.replaceFirstChar { it.uppercaseChar() }

    /**
     * Caller line for one completed turn, or null when nothing should be said.
     * [legWon] and [setWon] apply to the last turn of a leg or set; [matchWon] wins over both.
     */
    fun forTurn(
        scored: Int, darts: Int, bust: Boolean, checkout: Boolean,
        legWon: Boolean = false, setWon: Boolean = false, matchWon: Boolean = false
    ): String? = when {
        bust -> "Bust"
        matchWon -> "Game shot and the match"
        setWon -> "Game shot and the set"
        legWon -> "Game shot and the leg"
        checkout -> "Game shot"
        darts <= 0 -> null
        scored == 180 && darts == 3 -> "One hundred and eighty"
        scored == 0 -> "No score"
        else -> cap(numberWords(scored))
    }
}
