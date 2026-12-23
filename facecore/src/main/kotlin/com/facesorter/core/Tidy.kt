package com.facesorter.core

import kotlin.math.max

/**
 * Joins albums that belong to one person. Very similar albums are merged automatically; less sure pairs are
 * returned so the user can answer "same person?". The limits were chosen on real photos (mbf embeddings):
 * different people never scored above 0.47 there.
 */
object Tidy {
    const val AUTO = 0.52f
    const val ASK = 0.34f
    /**
     * Pose-to-pose evidence: the average faces of two albums can look different (sunglasses, angle, age, filters)
     * while several real photos match each other very closely. Two such strong matches join the albums by themselves.
     */
    const val LINK = 0.62f
    private const val LINK_PREFILTER = 0.20f
    private const val MAX_LOOKS = 11

    /** `priority`: the higher one survives a merge (a named person, then the bigger album). */
    class Info(val id: String, val centroid: FloatArray, val exemplars: List<FloatArray>, val size: Int, val priority: Int)
    class Ask(val a: String, val b: String, val score: Float)
    /** `merges`: each list is one person; the first id is the one to keep. */
    class Result(val merges: List<List<String>>, val ask: List<Ask>)

    fun plan(
        people: List<Info>,
        blocked: (String, String) -> Boolean,           // seen together, named differently, or the user said no
        softBlocked: (String, String) -> Boolean = { _, _ -> false },   // may be asked about, but never joined without a yes
        auto: Float = AUTO,
        ask: Float = ASK,
        maxAsk: Int = 150,
        link: Float = LINK,
    ): Result {
        val order = people.sortedByDescending { it.priority }
        val n = order.size
        val members = Array(n) { arrayListOf(it) }
        val sums = Array(n) { i -> val w = max(1, order[i].size); FloatArray(512) { order[i].centroid[it] * w } }
        val centre = Array(n) { order[it].centroid }
        val alive = BooleanArray(n) { true }
        val sim = Array(n) { FloatArray(n) }
        for (i in 0 until n) for (j in 0 until i) { val v = FaceEngine.dot(centre[i], centre[j]); sim[i][j] = v; sim[j][i] = v }

        val memo = HashMap<Long, Boolean>()
        fun key(i: Int, j: Int) = i.toLong() * 1_000_000L + j
        fun no(i: Int, j: Int) = memo.getOrPut(key(minOf(i, j), maxOf(i, j))) { blocked(order[i].id, order[j].id) }
        fun groupsBlocked(i: Int, j: Int) = members[i].any { a -> members[j].any { b -> no(a, b) } }
        val softMemo = HashMap<Long, Boolean>()
        fun soft(i: Int, j: Int) = softMemo.getOrPut(key(minOf(i, j), maxOf(i, j))) { softBlocked(order[i].id, order[j].id) }
        fun groupsSoft(i: Int, j: Int) = members[i].any { a -> members[j].any { b -> soft(a, b) } }
        val dead = HashSet<Long>()

        val looksCache = arrayOfNulls<List<FloatArray>>(n)
        val linkCache = Array(n) { FloatArray(n) { Float.NaN } }
        fun join(bi: Int, bj: Int) {
            members[bi].addAll(members[bj])
            alive[bj] = false
            looksCache[bi] = null
            for (k in 0 until n) { linkCache[bi][k] = Float.NaN; linkCache[k][bi] = Float.NaN }
            for (k in 0 until 512) sums[bi][k] += sums[bj][k]
            centre[bi] = FaceEngine.l2(sums[bi])
            for (j in 0 until n) if (alive[j] && j != bi) { val v = FaceEngine.dot(centre[bi], centre[j]); sim[bi][j] = v; sim[j][bi] = v }
        }
        fun looksOf(i: Int): List<FloatArray> = looksCache[i] ?: (listOf(centre[i]) + members[i].flatMap { order[it].exemplars }.take(MAX_LOOKS)).also { looksCache[i] = it }
        /** mean of the two best face-to-face matches: one lucky pair is not enough */
        fun linkScore(la: List<FloatArray>, lb: List<FloatArray>): Float {
            var b1 = -1f; var b2 = -1f
            for (a in la) for (b in lb) { val v = FaceEngine.dot(a, b); if (v > b1) { b2 = b1; b1 = v } else if (v > b2) b2 = v }
            return if (b2 < 0f) b1 else (b1 + b2) / 2f
        }
        fun linkOf(i: Int, j: Int): Float {
            val c = linkCache[i][j]
            if (!c.isNaN()) return c
            return linkScore(looksOf(i), looksOf(j)).also { linkCache[i][j] = it; linkCache[j][i] = it }
        }

        while (true) {
            var bi = -1; var bj = -1; var best = auto
            for (i in 0 until n) if (alive[i]) for (j in i + 1 until n) {
                if (alive[j] && sim[i][j] >= best && key(i, j) !in dead) { bi = i; bj = j; best = sim[i][j] }
            }
            if (bi < 0) break
            if (groupsBlocked(bi, bj) || groupsSoft(bi, bj)) { dead.add(key(bi, bj)); continue }
            join(bi, bj)
        }

        // second pass: strong pose-to-pose matches between albums whose average faces differ
        run {
            val dead2 = HashSet<Long>()
            while (true) {
                var bi = -1; var bj = -1; var best = link
                for (i in 0 until n) if (alive[i]) {
                    for (j in i + 1 until n) if (alive[j] && sim[i][j] >= LINK_PREFILTER && key(i, j) !in dead2) {
                        val v = linkOf(i, j)
                        if (v >= best) { bi = i; bj = j; best = v }
                    }
                }
                if (bi < 0) break
                if (groupsBlocked(bi, bj) || groupsSoft(bi, bj)) { dead2.add(key(bi, bj)); continue }
                join(bi, bj)
            }
        }

        val questions = ArrayList<Ask>()
        for (i in 0 until n) if (alive[i]) for (j in i + 1 until n) if (alive[j]) {
            var score = sim[i][j]
            if (score >= LINK_PREFILTER) score = maxOf(score, linkOf(i, j))
            if (score >= ask && !groupsBlocked(i, j)) questions.add(Ask(order[i].id, order[j].id, score))
        }
        questions.sortByDescending { it.score }
        val merges = (0 until n).filter { alive[it] && members[it].size > 1 }.map { i -> members[i].map { order[it].id } }
        return Result(merges, questions.take(maxAsk))
    }
}
