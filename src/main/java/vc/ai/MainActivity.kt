package vc.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class MainActivity : Activity() {
    @Volatile private var recording = false
    private var recorder: Thread? = null
    private var pcm = FloatArray(0)
    private var player: MediaPlayer? = null
    private val model by lazy { File(filesDir, "voice.onnx") }
    private val preview by lazy { File(cacheDir, "preview.wav") }
    private val saved by lazy { File(filesDir, "hasil").apply { mkdirs() } }
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var bar: ProgressBar
    private lateinit var seek: SeekBar
    private val buttons = ArrayList<Button>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        fun text(s: String) = TextView(this).apply { text = s; textSize = 16f; root.addView(this) }
        fun button(s: String, f: (Button) -> Unit) = Button(this).apply {
            text = s
            setOnClickListener { f(this) }
            root.addView(this)
            buttons.add(this)
        }
        status = text(if (model.exists()) "Model suara siap" else "Upload model suara dulu (.onnx)")
        button("Download suara (web)") {
            val url = "https://huggingface.co/wok000/vcclient_model/tree/main/rvc_v2_alpha"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
        button("Upload model suara") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 1)
        }
        button("● Rekam") { record(it) }
        val label = text("Nada: +12 (suara cowok +12, cewek 0)")
        seek = SeekBar(this).apply {
            max = 24
            progress = 12
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) {
                    label.text = "Nada: +$p (suara cowok +12, cewek 0)"
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        root.addView(seek)
        button("Convert ke suara AI") { convert() }
        bar = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(bar)
        button("▶ Dengarkan") { play(preview) }
        button("Simpan") { save() }
        text("Tersimpan (ketuk untuk putar)")
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(root) })
        preview.delete()
        refresh()
    }

    private fun record(btn: Button) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0)
            return
        }
        if (recording) {
            recording = false
            recorder?.join()
            btn.text = "● Rekam"
            status.text = "Rekaman ${pcm.size / 16000} detik"
            return
        }
        recording = true
        preview.delete()
        btn.text = "■ Stop"
        status.text = "Merekam..."
        recorder = thread {
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(3200)
            rec.startRecording()
            while (recording) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) out.write(buf, 0, n)
            }
            rec.stop()
            rec.release()
            val s = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            pcm = FloatArray(s.remaining()) { s.get(it) / 32768f }
        }
    }

    private fun convert() {
        if (recording) return toast("Stop rekaman dulu")
        if (!model.exists()) return toast("Upload model dulu")
        if (pcm.isEmpty()) return toast("Rekam dulu")
        val semi = seek.progress
        busy(true, "Mengubah suara...")
        thread {
            val msg = try {
                val (audio, rate) = Rvc.convert(this, pcm, model, semi)
                wav(preview, audio, rate)
                "Selesai, dengarkan dulu"
            } catch (e: Throwable) {
                "Gagal: ${e.message}"
            }
            runOnUiThread { busy(false, msg) }
        }
    }

    private fun busy(on: Boolean, msg: String) {
        status.text = msg
        bar.visibility = if (on) View.VISIBLE else View.GONE
        buttons.forEach { it.isEnabled = !on }
    }

    private fun wav(f: File, a: FloatArray, rate: Int) {
        val b = ByteBuffer.allocate(44 + a.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + a.size * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(a.size * 2)
        a.forEach { b.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        f.writeBytes(b.array())
    }

    private fun play(f: File) {
        if (!f.exists()) return toast("Belum ada hasil")
        player?.release()
        player = MediaPlayer().apply { setDataSource(f.path); prepare(); start() }
    }

    private fun save() {
        if (!preview.exists()) return toast("Convert dulu")
        AlertDialog.Builder(this).setItems(arrayOf("Di aplikasi", "Di file")) { _, i ->
            if (i == 0) keep()
            else startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType("audio/wav").putExtra(Intent.EXTRA_TITLE, "vcai.wav"), 2)
        }.show()
    }

    private fun keep() {
        preview.copyTo(File(saved, "vcai_${System.currentTimeMillis()}.wav"), true)
        refresh()
        toast("Tersimpan")
    }

    private fun refresh() {
        list.removeAllViews()
        saved.listFiles()?.sortedDescending()?.forEach { f ->
            list.addView(Button(this).apply {
                text = f.name
                isAllCaps = false
                setOnClickListener { play(f) }
                setOnLongClickListener { f.delete(); refresh(); true }
            })
        }
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (res != RESULT_OK) return
        if (req == 1) {
            busy(true, "Menyalin model...")
            thread {
                val msg = try {
                    val tmp = File(filesDir, "voice.tmp")
                    contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    tmp.renameTo(model)
                    "Model suara siap"
                } catch (e: Exception) {
                    "Gagal: ${e.message}"
                }
                runOnUiThread { busy(false, msg) }
            }
        } else if (req == 2) {
            contentResolver.openOutputStream(uri)!!.use { o -> preview.inputStream().use { it.copyTo(o) } }
            keep()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        recording = false
        player?.release()
        super.onDestroy()
    }
}
