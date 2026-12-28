package com.artemchep.keyguard.common.service.similarity.util

object JaroWinklerStrategy {
    private const val DEFAULT_SCALING_FACTOR = 0.1
    private const val MAX_PREFIX_LENGTH = 4

    /** One scratch buffer per serial batch. No text or matches survive the batch. */
    internal class Batch(private val minimumScore: Float = 0f) {
        private val positions = LongArray(128)

        fun score(first: String, second: String) = score(first, second, positions, minimumScore)
    }

    fun score(first: String, second: String): Double = score(first, second, null, 0f)

    private fun score(
        first: String,
        second: String,
        positions: LongArray?,
        minimumScore: Float,
    ): Double {
        val normalizedFirst = first.lowercase()
        val normalizedSecond = second.lowercase()
        val shorter: String
        val longer: String
        if (normalizedFirst.length > normalizedSecond.length) {
            shorter = normalizedSecond
            longer = normalizedFirst
        } else {
            shorter = normalizedFirst
            longer = normalizedSecond
        }

        val prefix = commonPrefixLength(shorter, longer)
        val jaro = when {
            shorter.isEmpty() -> 0.0
            minimumScore > 0f && !canReach(shorter, longer, prefix, minimumScore) -> 0.0
            positions != null && longer.length <= Long.SIZE_BITS ->
                shortJaroScore(shorter, longer, positions, prefix, minimumScore)
            else -> jaroScore(shorter, longer)
        }
        return if (jaro == 0.0) 0.0 else winkler(jaro, prefix)
    }

    // A character present in only one input cannot match. Collisions
    // in these masks can only make the bound more permissive.
    private fun canReach(a: String, b: String, prefix: Int, minimumScore: Float): Boolean {
        fun characterMask(value: String): Long {
            var mask = 0L
            for (c in value) mask = mask or (1L shl (c.code % Long.SIZE_BITS))
            return mask
        }

        val left = characterMask(a)
        val right = characterMask(b)
        val maximum = minOf(
            a.length - (left and right.inv()).countOneBits(),
            b.length - (right and left.inv()).countOneBits(),
        )
        return maximum > 0 && winkler(jaroRatio(a, b, maximum, 0), prefix).toFloat() >= minimumScore
    }

    private fun winkler(jaro: Double, prefix: Int): Double =
        jaro + DEFAULT_SCALING_FACTOR * prefix * (1.0 - jaro)

    private fun jaroScore(
        shorter: String,
        longer: String,
    ): Double {
        val matchingRange = shorter.length / 2 + 1
        val shorterMatches = matchingCharactersWithin(
            source = shorter,
            target = longer,
            limit = matchingRange,
        )
        val longerMatches = matchingCharactersWithin(
            source = longer,
            target = shorter,
            limit = matchingRange,
        )

        if (shorterMatches.isEmpty() || shorterMatches.length != longerMatches.length) {
            return 0.0
        }

        val transpositions = transpositions(shorterMatches, longerMatches)
        return jaroRatio(shorter, longer, shorterMatches.length, transpositions)
    }

    private fun shortJaroScore(
        shorter: String,
        longer: String,
        positions: LongArray,
        prefix: Int,
        minimumScore: Float,
    ): Double {
        val limit = shorter.length / 2 + 1
        var left = matchingPositions(shorter, longer, limit, positions)
        val count = left.countOneBits()
        // The reverse pass can only reject this match count or add transpositions.
        val possible = count > 0 && winkler(jaroRatio(shorter, longer, count, 0), prefix).toFloat() >= minimumScore
        var right = if (possible) matchingPositions(longer, shorter, limit, positions) else 0L
        if (count == 0 || count != right.countOneBits()) return 0.0

        // Walk the two matched subsequences in their original order.
        var differences = 0
        while (left != 0L) {
            if (shorter[left.countTrailingZeroBits()] != longer[right.countTrailingZeroBits()]) differences++
            left = left xor left.takeLowestOneBit()
            right = right xor right.takeLowestOneBit()
        }
        return jaroRatio(shorter, longer, count, differences / 2)
    }

    // The bits for a character mark its unused positions in the target.
    // Select the first in the same half-open window as matchingCharactersWithin.
    private fun matchingPositions(
        source: String,
        target: String,
        limit: Int,
        positions: LongArray,
    ): Long {
        positions.fill(0L)
        for (i in target.indices) {
            val code = target[i].code and positions.lastIndex
            positions[code] = positions[code] or (1L shl i)
        }
        var matched = 0L
        for (i in source.indices) {
            val start = maxOf(0, i - limit)
            val end = minOf(i + limit, target.length)
            if (start >= end) break
            val window = (-1L shl start) and (-1L ushr (Long.SIZE_BITS - end))
            val code = source[i].code and positions.lastIndex
            var available = positions[code] and window
            // A bucket can include distinct UTF-16 units with the same low bits.
            while (available != 0L) {
                val bit = available.takeLowestOneBit()
                if (source[i] == target[available.countTrailingZeroBits()]) {
                    positions[code] = positions[code] xor bit
                    matched = matched or (1L shl i)
                    break
                }
                available = available xor bit
            }
        }
        return matched
    }

    private fun jaroRatio(
        shorter: String,
        longer: String,
        count: Int,
        transpositions: Int,
    ): Double {
        val matches = count.toDouble()
        val sourceRatio = matches / shorter.length
        val targetRatio = matches / longer.length
        val transpositionRatio = (matches - transpositions) / matches
        return (sourceRatio + targetRatio + transpositionRatio) / 3.0
    }

    private fun matchingCharactersWithin(
        source: String,
        target: String,
        limit: Int,
    ): String {
        val matches = StringBuilder()
        val targetMatches = BooleanArray(target.length)
        for (i in source.indices) {
            val start = maxOf(0, i - limit)
            val end = minOf(i + limit, target.length)
            for (j in start until end) {
                if (!targetMatches[j] && source[i] == target[j]) {
                    matches.append(source[i])
                    targetMatches[j] = true
                    break
                }
            }
        }
        return matches.toString()
    }

    private fun transpositions(
        first: String,
        second: String,
    ): Int {
        var transpositions = 0
        for (i in first.indices) {
            if (first[i] != second[i]) {
                transpositions++
            }
        }
        return transpositions / 2
    }

    private fun commonPrefixLength(
        first: String,
        second: String,
    ): Int {
        val maxPrefixLength = minOf(MAX_PREFIX_LENGTH, first.length, second.length)
        for (i in 0 until maxPrefixLength) {
            if (first[i] != second[i]) {
                return i
            }
        }
        return maxPrefixLength
    }
}
