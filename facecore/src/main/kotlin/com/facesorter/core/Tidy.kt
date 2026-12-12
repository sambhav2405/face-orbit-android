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

    /** `priority`: the higher one survives a merge (a named person, then the bigger album). */
    class Info(val id: String, val centroid: FloatArray, val exemplars: List<FloatArray>, val size: Int, val priority: Int)
    class Ask(val a: String, val b: String, val score: Float)
    /** `merges`: each list is one person; the first id is the one to keep. */
    class Result(val merges: List<List<String>>, val ask: List<Ask>)

    fun plan(
        people: List<Info>,
        blocked: (String, String) -> Boolean,           // seen together, named differently, or the user said no
        auto: Float = AUTO,
        ask: Float = ASK,
        maxAsk: Int = 150,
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
        val dead = HashSet<Long>()

        while (true) {
            var bi = -1; var bj = -1; var best = auto
            for (i in 0 until n) if (alive[i]) for (j in i + 1 until n) {
                if (alive[j] && sim[i][j] >= best && key(i, j) !in dead) { bi = i; bj = j; best = sim[i][j] }
            }
            if (bi < 0) break
            if (groupsBlocked(bi, bj)) { dead.add(key(bi, bj)); continue }
            members[bi].addAll(members[bj])
            alive[bj] = false
            for (k in 0 until 512) sums[bi][k] += sums[bj][k]
            centre[bi] = FaceEngine.l2(sums[bi])
            for (j in 0 until n) if (alive[j] && j != bi) { val v = FaceEngine.dot(centre[bi], centre[j]); sim[bi][j] = v; sim[j][bi] = v }
        }

        val looks = Array(n) { i -> if (!alive[i]) emptyList() else (listOf(centre[i]) + members[i].flatMap { order[it].exemplars }.take(5)) }
        val questions = ArrayList<Ask>()
        for (i in 0 until n) if (alive[i]) for (j in i + 1 until n) if (alive[j]) {
            var score = sim[i][j]
            for (a in looks[i]) for (b in looks[j]) { val v = FaceEngine.dot(a, b); if (v > score) score = v }
            if (score >= ask && !groupsBlocked(i, j)) questions.add(Ask(order[i].id, order[j].id, score))
        }
        questions.sortByDescending { it.score }
        val merges = (0 until n).filter { alive[it] && members[it].size > 1 }.map { i -> members[i].map { order[it].id } }
        return Result(merges, questions.take(maxAsk))
    }
}
