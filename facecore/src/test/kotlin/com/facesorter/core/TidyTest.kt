package com.facesorter.core
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.util.Random

class TidyTest {
    private val rnd = Random(7)
    private fun unit(): FloatArray = FaceEngine.l2(FloatArray(512) { rnd.nextGaussian().toFloat() })
    private fun mix(a: FloatArray, wa: Float, b: FloatArray, wb: Float): FloatArray = FaceEngine.l2(FloatArray(512) { a[it] * wa + b[it] * wb })

    /** same identity, different looks: sunglasses (look1) vs plain (look2), with a bridge look in between */
    @Test fun sameManTwoLooksJoinsByLink() {
        val id = unit()
        val l1 = mix(id, 1f, unit(), 1.5f)       // sunglasses
        val l2 = mix(id, 1f, unit(), 1.5f)       // plain
        val bridge = mix(l1, 1f, l2, 1f)
        val a = Tidy.Info("a", l1, listOf(l1, bridge), 1700, 10_001_700)
        val b = Tidy.Info("b", l2, listOf(l2, bridge), 632, 632)
        val c = FaceEngine.dot(l1, l2)
        println("centroid sim = $c")
        assertTrue(c < Tidy.AUTO, "test must exercise the link path, not the centroid path")
        val r = Tidy.plan(listOf(a, b), blocked = { _, _ -> false })
        assertEquals(1, r.merges.size)
        assertEquals("a", r.merges[0][0])
        // without a bridge look nothing joins automatically
        val r2 = Tidy.plan(listOf(Tidy.Info("a", l1, listOf(l1), 1700, 2), Tidy.Info("b", l2, listOf(l2), 632, 1)), blocked = { _, _ -> false })
        assertTrue(r2.merges.isEmpty())
    }

    @Test fun differentPeopleStayApart() {
        val x = unit(); val y = unit()
        val a = Tidy.Info("a", x, listOf(x), 500, 500)
        val b = Tidy.Info("b", y, listOf(y), 400, 400)
        val r = Tidy.plan(listOf(a, b), blocked = { _, _ -> false })
        assertTrue(r.merges.isEmpty())
        assertTrue(r.ask.isEmpty())
    }

    @Test fun seenTogetherIsNeverJoined() {
        val id = unit()
        val l1 = mix(id, 1f, unit(), 0.2f); val l2 = mix(id, 1f, unit(), 0.2f)
        val a = Tidy.Info("a", l1, listOf(l1), 500, 500); val b = Tidy.Info("b", l2, listOf(l2), 400, 400)
        val r = Tidy.plan(listOf(a, b), blocked = { _, _ -> true })
        assertTrue(r.merges.isEmpty()); assertTrue(r.ask.isEmpty())
    }

    @Test fun strictAlbumIsAskedNotJoined() {
        val id = unit()
        val l1 = mix(id, 1f, unit(), 0.2f); val l2 = mix(id, 1f, unit(), 0.2f)
        val a = Tidy.Info("a", l1, listOf(l1), 500, 500); val b = Tidy.Info("b", l2, listOf(l2), 400, 400)
        val r = Tidy.plan(listOf(a, b), blocked = { _, _ -> false }, softBlocked = { _, _ -> true })
        assertTrue(r.merges.isEmpty())
        assertEquals(1, r.ask.size)
    }
}
