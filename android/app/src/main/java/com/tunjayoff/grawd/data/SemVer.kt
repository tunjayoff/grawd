package com.tunjayoff.grawd.data

/** A version such as `v2.0.0` or `2.1.0-beta.1`, ordered as semver.org describes. A missing number counts as zero. */
class SemVer private constructor(private val numbers: List<Long>, private val preRelease: List<String>) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            val order = numbers.getOrElse(i) { 0 }.compareTo(other.numbers.getOrElse(i) { 0 })
            if (order != 0) return order
        }
        if (preRelease.isEmpty() || other.preRelease.isEmpty()) {
            return preRelease.isEmpty().compareTo(other.preRelease.isEmpty())
        }
        for ((own, others) in preRelease.zip(other.preRelease)) {
            val order = compareIdentifiers(own, others)
            if (order != 0) return order
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    companion object {
        private val PATTERN = Regex("""[vV]?(\d+(?:\.\d+)*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z.-]+)?""")

        /** Null for what is no version. */
        fun parse(raw: String): SemVer? {
            val match = PATTERN.matchEntire(raw.trim()) ?: return null
            val numbers = match.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
            return SemVer(numbers, match.groupValues[2].split('.').filter { it.isNotEmpty() })
        }

        /** False as well when one of the two is no version. */
        fun isNewer(candidate: String, current: String): Boolean {
            return (parse(candidate) ?: return false) > (parse(current) ?: return false)
        }

        /** Numbers by their value and before words. */
        private fun compareIdentifiers(a: String, b: String): Int {
            val aNumber = a.toLongOrNull()
            val bNumber = b.toLongOrNull()
            return when {
                aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
                aNumber != null -> -1
                bNumber != null -> 1
                else -> a.compareTo(b)
            }
        }
    }
}
