package vc.ai

import ai.onnxruntime.*
import android.content.Context
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.*

object Rvc {
    private val env = OrtEnvironment.getEnvironment()

    // semi null = nada otomatis
    fun convert(ctx: Context, raw: FloatArray, model: File, semi: Int?): Triple<FloatArray, Int, Int> {
        val x = clean(raw)
        val pad = 8000
        val full = FloatArray((x.size + pad * 2 + 319) / 320 * 320)
        for (i in 0 until x.size + pad * 2) {
            var j = i - pad
            if (j < 0) j = -j
            if (j >= x.size) j = 2 * x.size - 2 - j
            full[i] = x[j.coerceIn(0, x.size - 1)]
        }
        val pitchAll = smooth(FloatArray(full.size / 160) { f0(full, it * 160) })
        val voiced = pitchAll.filter { it > 0f }.sorted()
        val shift = semi ?: if (voiced.isEmpty()) 0
            else (12 * log2(260f / voiced[voiced.size / 2])).roundToInt().coerceIn(-12, 19)
        val parts = ArrayList<FloatArray>()
        var rate = 40000
        env.createSession(File(ctx.filesDir, "contentvec.onnx").path).use { enc ->
            env.createSession(model.path).use { gen ->
                for (start in 0 until x.size step 160000) {
                    val real = minOf(160000, x.size - start)
                    // tiap potongan diberi konteks 0,5 detik di kedua sisi
                    val seg = full.copyOfRange(start, start + (real + pad * 2 + 319) / 320 * 320)
                    val (out, frames) = chunk(enc, gen, seg, pitchAll, start / 160, shift)
                    rate = (out.size * 100.0 / frames).roundToInt()
                    val from = (pad.toLong() * rate / 16000).toInt()
                    val count = (real.toLong() * rate / 16000).toInt()
                    parts.add(out.copyOfRange(from, from + count))
                }
            }
        }
        val all = FloatArray(parts.sumOf { it.size })
        var p = 0
        for (a in parts) { a.copyInto(all, p); p += a.size }
        gate(all, rate, x)
        return Triple(all, rate, shift)
    }

    // buang dengung rendah dan samakan volume
    private fun clean(a: FloatArray): FloatArray {
        val y = FloatArray(a.size)
        for (i in 1 until a.size) y[i] = 0.977f * (y[i - 1] + a[i] - a[i - 1])
        var peak = 0.01f
        for (v in y) peak = max(peak, abs(v))
        val g = min(0.9f / peak, 8f)
        for (i in y.indices) y[i] *= g
        return y
    }

    // redam bagian hening supaya tidak berbunyi robot
    private fun gate(out: FloatArray, rate: Int, x: FloatArray) {
        val level = FloatArray(x.size / 160 + 1) { f ->
            var s = 0f
            var n = 0
            for (i in f * 160 until min(x.size, f * 160 + 160)) { s += x[i] * x[i]; n++ }
            val rms = if (n > 0) sqrt(s / n) else 0f
            ((rms - 0.006f) / 0.014f).coerceIn(0.03f, 1f)
        }
        var g = level[0]
        for (i in out.indices) {
            val f = (i * 100L / rate).toInt()
            val target = maxOf(level[min(f, level.lastIndex)], level[min(f + 3, level.lastIndex)],
                level[(f - 5).coerceIn(0, level.lastIndex)])
            g += (target - g) * 0.004f
            out[i] *= g
        }
    }

    private fun smooth(p: FloatArray): FloatArray {
        val m = FloatArray(p.size) { i ->
            val w = (i - 2..i + 2).mapNotNull { p.getOrNull(it) }.filter { it > 0f }.sorted()
            if (w.size >= 3) w[w.size / 2] else 0f
        }
        // sambung celah pendek agar suara tidak patah
        var last = -1
        for (i in m.indices) if (m[i] > 0f) {
            if (last >= 0 && i - last in 2..12)
                for (j in last + 1 until i) m[j] = m[last] + (m[i] - m[last]) * (j - last) / (i - last)
            last = i
        }
        return m
    }

    private fun encoderInput(enc: OrtSession, name: String, x: FloatArray): OnnxTensor {
        val info = enc.inputInfo[name]!!.info as TensorInfo
        val n = x.size
        val flat = longArrayOf(1, n.toLong())
        if (name != "attention_mask") {
            val shape = if (info.shape.size == 3) longArrayOf(1, 1, n.toLong()) else flat
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape)
        }
        return when (info.type) {
            OnnxJavaType.BOOL -> OnnxTensor.createTensor(env, arrayOf(BooleanArray(n) { true }))
            OnnxJavaType.INT32 -> OnnxTensor.createTensor(env, IntBuffer.wrap(IntArray(n) { 1 }), flat)
            OnnxJavaType.FLOAT -> OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(n) { 1f }), flat)
            else -> OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(n) { 1L }), flat)
        }
    }

    private fun chunk(enc: OrtSession, gen: OrtSession, x: FloatArray, f0s: FloatArray,
                      offset: Int, semi: Int): Pair<FloatArray, Int> {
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
        val factor = 2f.pow(semi / 12f)
        val pitchf = FloatArray(len) { f0s[min(offset + it, f0s.lastIndex)] * factor }
        fun mel(f: Float) = 1127f * ln(1f + f / 700f)
        val lo = mel(50f)
        val hi = mel(1100f)
        val pitch = LongArray(len) {
            if (pitchf[it] <= 0f) 1L
            else ((mel(pitchf[it]) - lo) * 254 / (hi - lo) + 1).roundToInt().coerceIn(1, 255).toLong()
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
                    floats(FloatArray(192 * len) { g.nextGaussian().toFloat() * 0.66f }, 1, 192, l)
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
        val max = 320
        val s = (center - w / 2).coerceIn(0, maxOf(0, x.size - w - max - 1))
        if (s + w + max >= x.size) return 0f
        val d = FloatArray(max + 1) { 1f }
        var sum = 0f
        var energy = 0f
        for (i in s until s + w) energy += x[i] * x[i]
        if (energy / w < 0.0001f) return 0f
        for (lag in 1..max) {
            var v = 0f
            for (i in s until s + w) { val e = x[i] - x[i + lag]; v += e * e }
            sum += v
            if (sum > 0f) d[lag] = v * lag / sum
        }
        var best = 20
        for (t in 20 until max) {
            if (d[t] < d[best]) best = t
            if (d[t] < 0.15f && d[t + 1] >= d[t]) return 16000f / t
        }
        return if (d[best] < 0.45f) 16000f / best else 0f
    }
}
