package com.facesorter.core

class FaceGroup {
    val sum = FloatArray(512)
    var centroid = FloatArray(512)          // kept up to date on add, so comparing costs no new memory
    val keys = LinkedHashSet<String>()
    var bestKey = ""
    var best = 0f
}

/** Online grouping of faces into people: join the most similar group above `minSim`, else start a new one. */
class FaceGrouper(private val minSim: Float) {
    val groups = ArrayList<FaceGroup>()
    private val used = HashSet<FaceGroup>()

    /** Call before the faces of one photo: two faces in the same photo are never the same person. */
    fun newPhoto() = used.clear()

    fun add(key: String, emb: FloatArray, weight: Float) {
        var found: FaceGroup? = null
        var s = minSim
        for (g in groups) {
            val c = g.centroid
            var v = 0f
            for (i in 0 until 512) v += c[i] * emb[i]
            if (v > s && g !in used) { s = v; found = g }
        }
        val g = found ?: FaceGroup().also { groups.add(it) }
        for (i in 0 until 512) g.sum[i] += emb[i]
        g.centroid = FaceEngine.l2(g.sum)
        g.keys.add(key)
        if (weight > g.best) { g.best = weight; g.bestKey = key }
        used.add(g)
    }
}
