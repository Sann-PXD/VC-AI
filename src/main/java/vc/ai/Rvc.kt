package vc.ai

import ai.onnxruntime.*
import android.content.Context
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

object Rvc {
    private val env = OrtEnvironment.getEnvironment()

    fun convert(ctx: Context, pcm: FloatArray, model: File, semi: Int): Pair<FloatArray, Int> {
        val cv = File(ctx.filesDir, "contentvec.onnx")
        val parts = ArrayList<FloatArray>()
        var rate = 40000
        env.createSession(cv.path).use { enc ->
            env.createSession(model.path).use { gen ->
                // proses per 10 detik supaya hemat RAM
                for (start in pcm.indices step 160000) {
                    var x = pcm.copyOfRange(start, minOf(start + 160000, pcm.size))
                    if (x.size < 8000) x = x.copyOf(8000)
                    val (out, frames) = chunk(enc, gen, x, semi)
                    rate = (out.size * 100.0 / frames).roundToInt()
                    parts.add(out)
                }
            }
        }
        val all = FloatArray(parts.sumOf { it.size })
        var p = 0
        for (a in parts) { a.copyInto(all, p); p += a.size }
        return all to rate
    }

    private fun encoderInput(enc: OrtSession, name: String, x: FloatArray): OnnxTensor {
        val info = enc.inputInfo[name]!!.info as TensorInfo
        val n = x.size
        val flat = longArrayOf(1, n.toLong())
        if (name != "attention_mask") {
            val shape = if (info.shape.size == 3) longArrayOf(1, 1, n.toLong()) else flat
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape)
        }
        // mask berisi 1 semua: seluruh audio dipakai
        return when (info.type) {
            OnnxJavaType.BOOL -> OnnxTensor.createTensor(env, arrayOf(BooleanArray(n) { true }))
            OnnxJavaType.INT32 -> OnnxTensor.createTensor(env, IntBuffer.wrap(IntArray(n) { 1 }), flat)
            OnnxJavaType.FLOAT -> OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(n) { 1f }), flat)
            else -> OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(n) { 1L }), flat)
        }
    }

    private fun chunk(enc: OrtSession, gen: OrtSession, x: FloatArray, semi: Int): Pair<FloatArray, Int> {
        var feats = FloatArray(0)
        var n = 0
        val encInputs = enc.inputNames.associateWith { encoderInput(enc, it, x) }
        try {
            enc.run(encInputs).use { r ->
                val o = r.map { it.value as OnnxTensor }.first { it.info.shape.last() == 768L }
                n = o.info.shape[1].toInt()
                val buf = o.floatBuffer
                feats = FloatArray(n * 2 * 768)
                val row = FloatArray(768)
                for (i in 0 until n) {
                    buf.get(row)
                    row.copyInto(feats, i * 2 * 768)
                    row.copyInto(feats, (i * 2 + 1) * 768)
                }
            }
        } finally {
            encInputs.values.forEach { it.close() }
        }
        val len = n * 2
        val pitchf = FloatArray(len) { f0(x, it * 160) * 2f.pow(semi / 12f) }
        fun mel(f: Float) = 1127f * ln(1f + f / 700f)
        val lo = mel(50f)
        val hi = mel(1100f)
        val pitch = LongArray(len) {
            val m = mel(pitchf[it])
            if (pitchf[it] <= 0f) 1L else ((m - lo) * 254 / (hi - lo) + 1).roundToInt().coerceIn(1, 255).toLong()
        }
        val l = len.toLong()
        fun floats(a: FloatArray, vararg s: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(a), s)
        fun longs(a: LongArray, vararg s: Long) = OnnxTensor.createTensor(env, LongBuffer.wrap(a), s)
        val inputs = gen.inputNames.associateWith { name ->
            when (name) {
                "feats", "phone" -> floats(feats, 1, l, 768)
                "p_len", "phone_lengths" -> longs(longArrayOf(l), 1)
                "pitch" -> longs(pitch, 1, l)
                "pitchf" -> floats(pitchf, 1, l)
                "sid", "ds" -> longs(longArrayOf(0), 1)
                "rnd" -> {
                    val g = Random(1)
                    floats(FloatArray(192 * len) { g.nextGaussian().toFloat() }, 1, 192, l)
                }
                else -> error("Model tidak didukung: input $name")
            }
        }
        try {
            gen.run(inputs).use { r ->
                val b = (r[0] as OnnxTensor).floatBuffer
                return FloatArray(b.remaining()).also { b.get(it) } to len
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    // deteksi nada (YIN), 0 = tidak bersuara
    private fun f0(x: FloatArray, center: Int): Float {
        val w = 800
        val max = 266
        val s = (center - w / 2).coerceAtLeast(0)
        if (s + w + max >= x.size) return 0f
        val d = FloatArray(max + 1)
        var sum = 0f
        for (lag in 1..max) {
            var v = 0f
            for (i in s until s + w) { val e = x[i] - x[i + lag]; v += e * e }
            sum += v
            d[lag] = if (sum > 0f) v * lag / sum else 1f
        }
        var t = 16
        while (t < max) {
            if (d[t] < 0.15f) {
                while (t < max && d[t + 1] < d[t]) t++
                return 16000f / t
            }
            t++
        }
        return 0f
    }
}
