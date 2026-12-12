package com.facesorter.app

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * NIMA (Neural Image Assessment): two small networks that rate a photo from 1 to 10, one for how pleasing it looks
 * and one for technical quality. Models: litert-community/NIMA-LiteRT (Apache-2.0, from idealo/image-quality-assessment).
 */
class Nima(ctx: Context) : AutoCloseable {
    private fun load(ctx: Context, name: String): Interpreter {
        val bytes = ctx.assets.open(name).use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes); buf.rewind()
        return Interpreter(buf, Interpreter.Options().setNumThreads(2))
    }

    private val aesthetic = load(ctx, "nima_aesthetic_fp16.tflite")
    private val technical = load(ctx, "nima_technical_fp16.tflite")
    private val input = ByteBuffer.allocateDirect(224 * 224 * 3 * 4).order(ByteOrder.nativeOrder())
    private val pixels = IntArray(224 * 224)

    /** returns aesthetic to technical, each 1..10 */
    fun score(photo: Bitmap): Pair<Float, Float> {
        var b = photo
        while (b.width >= 448 * 2 && b.height >= 448 * 2) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)   // avoid aliasing
        if (b.width > 448 && b.height > 448) b = Bitmap.createScaledBitmap(b, 448, 448, true)
        val small = Bitmap.createScaledBitmap(b, 224, 224, true)
        small.getPixels(pixels, 0, 224, 0, 0, 224, 224)
        input.rewind()
        for (p in pixels) {                       // RGB, -1..1
            input.putFloat(((p shr 16) and 0xFF) / 127.5f - 1f)
            input.putFloat(((p shr 8) and 0xFF) / 127.5f - 1f)
            input.putFloat((p and 0xFF) / 127.5f - 1f)
        }
        return mean(aesthetic) to mean(technical)
    }

    private fun mean(model: Interpreter): Float {
        input.rewind()
        val out = Array(1) { FloatArray(10) }
        model.run(input, out)
        var s = 0f
        for (i in 0 until 10) s += (i + 1) * out[0][i]
        return s
    }

    override fun close() { aesthetic.close(); technical.close() }
}
