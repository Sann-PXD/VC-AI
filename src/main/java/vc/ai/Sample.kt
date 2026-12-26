package vc.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

// membuat suara contoh dari TTS bawaan HP
object Sample {
    fun speak(c: Context, done: (FloatArray?) -> Unit) {
        val file = File(c.cacheDir, "tts.wav")
        var tts: TextToSpeech? = null
        tts = TextToSpeech(c.applicationContext) { status ->
            val t = tts
            if (status != TextToSpeech.SUCCESS || t == null) {
                done(null)
                return@TextToSpeech
            }
            t.language = Locale("id", "ID")
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    t.shutdown()
                    done(runCatching { read(file) }.getOrNull())
                }
                @Deprecated("") override fun onError(id: String?) {
                    t.shutdown()
                    done(null)
                }
            })
            val text = "Tes, tes. Ini adalah suara dari model ini."
            if (t.synthesizeToFile(text, Bundle(), file, "tes") != TextToSpeech.SUCCESS) done(null)
        }
    }

    // baca WAV 16-bit lalu ubah ke 16 kHz
    private fun read(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var p = 12
        var rate = 22050
        var channels = 1
        while (p + 8 <= b.limit()) {
            val id = b.getInt(p)
            var size = b.getInt(p + 4)
            if (id == 0x20746d66) {
                channels = b.getShort(p + 10).toInt()
                rate = b.getInt(p + 12)
            }
            if (id == 0x61746164) {
                if (size <= 0 || p + 8 + size > b.limit()) size = b.limit() - p - 8
                val n = size / 2 / channels
                val a = FloatArray(n) { b.getShort(p + 8 + it * 2 * channels) / 32768f }
                return FloatArray((n * 16000L / rate).toInt()) {
                    val x = it * rate / 16000f
                    val i = x.toInt().coerceAtMost(n - 1)
                    a[i] + (a[minOf(i + 1, n - 1)] - a[i]) * (x - i)
                }
            }
            p += 8 + size + (size and 1)
        }
        error("WAV tidak valid")
    }
}
