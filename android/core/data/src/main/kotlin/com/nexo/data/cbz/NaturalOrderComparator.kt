package com.nexo.data.cbz

/**
 * Natural (human-friendly) comparator for comic archive entry names.
 *
 * Compares contiguous numeric runs by numeric value rather than lexicographically,
 * so `page2.jpg` sorts before `page10.jpg` and `ch1/002.png` sorts before `ch1/10.png`.
 * Handles arbitrarily long digit sequences without integer overflow and falls back to
 * case-sensitive comparison when two strings are equal ignoring case so the order is
 * strictly deterministic.
 */
object NaturalOrderComparator : Comparator<String> {
    override fun compare(
        a: String?,
        b: String?,
    ): Int {
        if (a === b) return 0
        if (a == null) return -1
        if (b == null) return 1

        var i = 0
        var j = 0
        val lenA = a.length
        val lenB = b.length

        while (i < lenA && j < lenB) {
            val charA = a[i]
            val charB = b[j]

            if (charA.isAsciiDigit() && charB.isAsciiDigit()) {
                val startA = i
                while (i < lenA && a[i].isAsciiDigit()) i++
                val startB = j
                while (j < lenB && b[j].isAsciiDigit()) j++

                val numCmp = compareDigitRuns(a, startA, i, b, startB, j)
                if (numCmp != 0) return numCmp
            } else {
                val lowerA = charA.lowercaseChar()
                val lowerB = charB.lowercaseChar()
                if (lowerA != lowerB) return lowerA.compareTo(lowerB)
                i++
                j++
            }
        }

        if (i < lenA) return 1
        if (j < lenB) return -1
        return a.compareTo(b)
    }

    private fun compareDigitRuns(
        a: String,
        startA: Int,
        endA: Int,
        b: String,
        startB: Int,
        endB: Int,
    ): Int {
        var sigA = startA
        while (sigA < endA && a[sigA] == '0') sigA++
        var sigB = startB
        while (sigB < endB && b[sigB] == '0') sigB++

        val sigLenA = endA - sigA
        val sigLenB = endB - sigB
        if (sigLenA != sigLenB) return sigLenA.compareTo(sigLenB)

        var idxA = sigA
        var idxB = sigB
        while (idxA < endA) {
            val diff = a[idxA].compareTo(b[idxB])
            if (diff != 0) return diff
            idxA++
            idxB++
        }

        // Same numeric value (e.g. "02" vs "2"): fewer leading zeros first for determinism.
        val rawLenA = endA - startA
        val rawLenB = endB - startB
        return rawLenA.compareTo(rawLenB)
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'
}
