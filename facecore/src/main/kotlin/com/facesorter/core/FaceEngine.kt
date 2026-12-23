package com.facesorter.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Plain RGB image, 3 bytes per pixel (R,G,B), row-major. No Android classes so it can be unit-tested on a PC. */
class Rgb(val w: Int, val h: Int, val px: ByteArray) {
    init { require(px.size == w * h * 3) }
    fun r(x: Int, y: Int) = px[(y * w + x) * 3].toInt() and 0xFF
    fun g(x: Int, y: Int) = px[(y * w + x) * 3 + 1].toInt() and 0xFF
    fun b(x: Int, y: Int) = px[(y * w + x) * 3 + 2].toInt() and 0xFF
}

class Face(
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val score: Float,
    val kps: FloatArray,            // 5 landmarks: x0,y0,... (left eye, right eye, nose, left mouth, right mouth)
) {
    val width get() = x2 - x1
    val height get() = y2 - y1
}

class FaceEmb(val face: Face, val emb: FloatArray)   // emb is L2-normalised, 512-d

/**
 * Port of InsightFace "buffalo_s" pipeline: SCRFD det_500m (detection + 5 landmarks) and
 * w600k_mbf (ArcFace MobileFaceNet embedding). Mirrors insightface/python-package scrfd.py + arcface_onnx.py.
 */
/** `recFile` loads a large recognition model straight from disk instead of from `recModel` bytes. */
class FaceEngine(detModel: ByteArray, recModel: ByteArray, threads: Int = 4, recFile: String? = null) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val det: OrtSession
    private val rec: OrtSession
    private val detInput: String
    private val recInput: String

    init {
        val opts = { OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) } }
        det = env.createSession(detModel, opts())
        rec = if (recFile != null) env.createSession(recFile, opts()) else env.createSession(recModel, opts())
        detInput = det.inputNames.first()
        recInput = rec.inputNames.first()
    }

    /** YuNet (MIT) + SFace (Apache-2.0) are recognised by their output names; anything else is SCRFD + ArcFace. */
    private val yunet = "cls_8" in det.outputNames
    init { if (yunet) useSFaceScale() }

    var detThresh = 0.5f
    var nmsThresh = 0.4f
    private val detSize = 640

    // ------------------------------------------------------------------ detection
    fun detect(img: Rgb): List<Face> {
        if (yunet) return detectYuNet(img)
        val size = detSize
        val imRatio = img.h.toFloat() / img.w
        val newH: Int
        val newW: Int
        if (imRatio > 1f) { newH = size; newW = (newH / imRatio).toInt() } else { newW = size; newH = (newW * imRatio).toInt() }
        val scale = newH.toFloat() / img.h

        // resize (bilinear) into top-left of a size x size canvas, normalise (v-127.5)/128, NCHW RGB; padding = 0 -> (0-127.5)/128
        val blob = FloatArray(3 * size * size)
        val pad = (0f - 127.5f) / 128f
        java.util.Arrays.fill(blob, pad)
        val plane = size * size
        val sx = img.w.toFloat() / newW
        val sy = img.h.toFloat() / newH
        for (y in 0 until newH) {
            val fy = (y + 0.5f) * sy - 0.5f
            val y0 = fy.toInt().coerceIn(0, img.h - 1); val y1 = min(y0 + 1, img.h - 1)
            val wy = (fy - y0).coerceIn(0f, 1f)
            for (x in 0 until newW) {
                val fx = (x + 0.5f) * sx - 0.5f
                val x0 = fx.toInt().coerceIn(0, img.w - 1); val x1 = min(x0 + 1, img.w - 1)
                val wx = (fx - x0).coerceIn(0f, 1f)
                val o = y * size + x
                for (c in 0..2) {
                    val a = ch(img, x0, y0, c); val b = ch(img, x1, y0, c)
                    val cc = ch(img, x0, y1, c); val d = ch(img, x1, y1, c)
                    val v = (a * (1 - wx) + b * wx) * (1 - wy) + (cc * (1 - wx) + d * wx) * wy
                    blob[c * plane + o] = (v - 127.5f) / 128f
                }
            }
        }

        val out = OnnxTensor.createTensor(env, FloatBuffer.wrap(blob), longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            det.run(mapOf(detInput to t)).use { res -> res.map { (it.value as OnnxTensor).floatBuffer.let { fb -> FloatArray(fb.remaining()).also { arr -> fb.get(arr) } } } }
        }

        val strides = intArrayOf(8, 16, 32)
        val fmc = 3
        val anchors = 2
        val faces = ArrayList<Face>()
        for ((idx, stride) in strides.withIndex()) {
            val scores = out[idx]
            val bbox = out[idx + fmc]
            val kps = out[idx + fmc * 2]
            val g = size / stride
            for (row in 0 until g) for (col in 0 until g) for (a in 0 until anchors) {
                val i = (row * g + col) * anchors + a
                val s = scores[i]
                if (s < detThresh) continue
                val cx = (col * stride).toFloat(); val cy = (row * stride).toFloat()
                val x1 = (cx - bbox[i * 4] * stride) / scale
                val y1 = (cy - bbox[i * 4 + 1] * stride) / scale
                val x2 = (cx + bbox[i * 4 + 2] * stride) / scale
                val y2 = (cy + bbox[i * 4 + 3] * stride) / scale
                val k = FloatArray(10)
                for (p in 0 until 5) {
                    k[p * 2] = (cx + kps[i * 10 + p * 2] * stride) / scale
                    k[p * 2 + 1] = (cy + kps[i * 10 + p * 2 + 1] * stride) / scale
                }
                faces.add(Face(x1, y1, x2, y2, s, k))
            }
        }
        return nms(faces)
    }

    /** YuNet: 640x640, B,G,R order, values 0..255, picture in the top-left corner. */
    private fun detectYuNet(img: Rgb): List<Face> {
        val size = detSize
        val scale = min(size.toFloat() / img.w, size.toFloat() / img.h)
        val newW = max(1, (img.w * scale).toInt()); val newH = max(1, (img.h * scale).toInt())
        val blob = FloatArray(3 * size * size)
        val plane = size * size
        val sx = img.w.toFloat() / newW; val sy = img.h.toFloat() / newH
        for (y in 0 until newH) {
            val fy = (y + 0.5f) * sy - 0.5f
            val y0 = fy.toInt().coerceIn(0, img.h - 1); val y1 = min(y0 + 1, img.h - 1); val wy = (fy - y0).coerceIn(0f, 1f)
            for (x in 0 until newW) {
                val fx = (x + 0.5f) * sx - 0.5f
                val x0 = fx.toInt().coerceIn(0, img.w - 1); val x1 = min(x0 + 1, img.w - 1); val wx = (fx - x0).coerceIn(0f, 1f)
                for (c in 0..2) {
                    val v = (ch(img, x0, y0, c) * (1 - wx) + ch(img, x1, y0, c) * wx) * (1 - wy) + (ch(img, x0, y1, c) * (1 - wx) + ch(img, x1, y1, c) * wx) * wy
                    blob[(2 - c) * plane + y * size + x] = v
                }
            }
        }
        val names = ArrayList<String>()
        val out = OnnxTensor.createTensor(env, FloatBuffer.wrap(blob), longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            det.run(mapOf(detInput to t)).use { res ->
                res.associate { e -> e.key to (e.value as OnnxTensor).floatBuffer.let { fb -> FloatArray(fb.remaining()).also { fb.get(it) } } }
            }
        }
        val faces = ArrayList<Face>()
        for (stride in intArrayOf(8, 16, 32)) {
            val cls = out.getValue("cls_$stride"); val obj = out.getValue("obj_$stride")
            val box = out.getValue("bbox_$stride"); val kps = out.getValue("kps_$stride")
            val g = size / stride
            for (row in 0 until g) for (col in 0 until g) {
                val i = row * g + col
                val s = sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                if (s < 0.8f) continue
                val cx = (col + box[i * 4]) * stride; val cy = (row + box[i * 4 + 1]) * stride
                val w = kotlin.math.exp(box[i * 4 + 2]) * stride; val h = kotlin.math.exp(box[i * 4 + 3]) * stride
                val k = FloatArray(10)
                for (p in 0 until 5) { k[p * 2] = (kps[i * 10 + p * 2] + col) * stride / scale; k[p * 2 + 1] = (kps[i * 10 + p * 2 + 1] + row) * stride / scale }
                faces.add(Face((cx - w / 2) / scale, (cy - h / 2) / scale, (cx + w / 2) / scale, (cy + h / 2) / scale, s, k))
            }
        }
        return nms(faces)
    }

    private fun ch(img: Rgb, x: Int, y: Int, c: Int): Float = (img.px[(y * img.w + x) * 3 + c].toInt() and 0xFF).toFloat()

    private fun nms(all: List<Face>): List<Face> {
        val order = all.sortedByDescending { it.score }
        val keep = ArrayList<Face>()
        for (f in order) {
            var ok = true
            for (k in keep) {
                val xx1 = max(f.x1, k.x1); val yy1 = max(f.y1, k.y1)
                val xx2 = min(f.x2, k.x2); val yy2 = min(f.y2, k.y2)
                val w = max(0f, xx2 - xx1 + 1); val h = max(0f, yy2 - yy1 + 1)
                val inter = w * h
                val ua = (f.x2 - f.x1 + 1) * (f.y2 - f.y1 + 1) + (k.x2 - k.x1 + 1) * (k.y2 - k.y1 + 1) - inter
                if (inter / ua > nmsThresh) { ok = false; break }
            }
            if (ok) keep.add(f)
        }
        return keep
    }

    // ------------------------------------------------------------------ embedding
    private val arcDst = floatArrayOf(
        38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f,
    )

    fun embed(img: Rgb, face: Face): FloatArray {
        val sz = 112
        // least-squares similarity transform  src(kps) -> dst(arcface template)
        val n = 5
        var mx = 0.0; var my = 0.0; var dx = 0.0; var dy = 0.0
        for (i in 0 until n) { mx += face.kps[i * 2]; my += face.kps[i * 2 + 1]; dx += arcDst[i * 2]; dy += arcDst[i * 2 + 1] }
        mx /= n; my /= n; dx /= n; dy /= n
        var sa = 0.0; var sb = 0.0; var sn = 0.0
        for (i in 0 until n) {
            val ax = face.kps[i * 2] - mx; val ay = face.kps[i * 2 + 1] - my
            val bx = arcDst[i * 2] - dx; val by = arcDst[i * 2 + 1] - dy
            sa += ax * bx + ay * by
            sb += ax * by - ay * bx
            sn += ax * ax + ay * ay
        }
        val a = sa / sn; val b = sb / sn
        // forward M = [[a,-b,tx],[b,a,ty]];  t = dstMean - R*srcMean
        val tx = dx - (a * mx - b * my); val ty = dy - (b * mx + a * my)
        // inverse map for warping: p_src = R^-1 (p_dst - t)
        val det = a * a + b * b
        val ia = a / det; val ib = -b / det

        val blob = FloatArray(3 * sz * sz)
        val plane = sz * sz
        for (v in 0 until sz) for (u in 0 until sz) {
            val px = u - tx; val py = v - ty
            val sx = ia * px - ib * py
            val sy = ib * px + ia * py
            for (c in 0..2) blob[c * plane + v * sz + u] = bilinear(img, sx.toFloat(), sy.toFloat(), c).let { if (yunet) it else (it - 127.5f) / 127.5f }   // SFace takes 0..255
        }
        val raw = OnnxTensor.createTensor(env, FloatBuffer.wrap(blob), longArrayOf(1, 3, sz.toLong(), sz.toLong())).use { t ->
            rec.run(mapOf(recInput to t)).use { res -> (res[0] as OnnxTensor).floatBuffer.let { fb -> FloatArray(fb.remaining()).also { arr -> fb.get(arr) } } }
        }
        // SFace gives 128 numbers; zeros pad them to the 512 the rest of the app stores (likeness is unchanged)
        return l2(if (raw.size == 512) raw else raw.copyOf(512))
    }

    /** cv2.warpAffine-like sampling: outside the image -> 0 */
    private fun bilinear(img: Rgb, x: Float, y: Float, c: Int): Float {
        val x0 = Math.floor(x.toDouble()).toInt(); val y0 = Math.floor(y.toDouble()).toInt()
        val wx = x - x0; val wy = y - y0
        fun p(xx: Int, yy: Int): Float = if (xx < 0 || yy < 0 || xx >= img.w || yy >= img.h) 0f else ch(img, xx, yy, c)
        return (p(x0, y0) * (1 - wx) + p(x0 + 1, y0) * wx) * (1 - wy) + (p(x0, y0 + 1) * (1 - wx) + p(x0 + 1, y0 + 1) * wx) * wy
    }

    fun facesWithEmbeddings(img: Rgb, minScore: Float = 0.5f): List<FaceEmb> =
        detect(img).filter { it.score >= minScore }.map { FaceEmb(it, embed(img, it)) }

    override fun close() { det.close(); rec.close() }

    companion object {
        fun l2(v: FloatArray): FloatArray {
            var s = 0.0
            for (x in v) s += x * x
            val n = sqrt(s).toFloat().coerceAtLeast(1e-9f)
            return FloatArray(v.size) { v[it] / n }
        }
        fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return if (sfaceScale) onArcScale(s) else s }

        /** Set when the albums hold SFace numbers: likeness is then translated to the scale every threshold in the app uses. */
        @Volatile var sfaceScale = false
        fun useSFaceScale() { sfaceScale = true }
        // measured on LFW pairs: SFace likeness = 0.7647 * MobileFaceNet likeness + 0.1874
        fun onArcScale(s: Float): Float = (s - 0.1874f) / 0.7647f
        fun centroid(list: List<FloatArray>): FloatArray {
            val m = FloatArray(list.first().size)
            for (e in list) for (i in m.indices) m[i] += e[i]
            return l2(m)
        }
    }
}
