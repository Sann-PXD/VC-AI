package vc.ai

import ai.onnxruntime.OrtEnvironment
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val engineUrl =
        "https://huggingface.co/TigreGotico/voiceclonnx-rvc/resolve/main/contentvec_768l12.onnx"
    @Volatile private var recording = false
    private var recorder: Thread? = null
    private var pcm = FloatArray(0)
    private var player: MediaPlayer? = null
    private val engine by lazy { File(filesDir, "contentvec.onnx") }
    private val models by lazy { File(filesDir, "models").apply { mkdirs() } }
    private val preview by lazy { File(cacheDir, "preview.wav") }
    private val saved by lazy { File(filesDir, "hasil").apply { mkdirs() } }
    private val prefs by lazy { getSharedPreferences("vc", MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var seek: SeekBar
    private lateinit var engineBtn: Button
    private lateinit var modelList: LinearLayout
    private lateinit var savedList: LinearLayout
    private lateinit var root: LinearLayout
    private val buttons = ArrayList<Button>()

    private fun engineReady() = engine.length() > 200_000_000
    private fun selected() = File(models, prefs.getString("model", "-")!!)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root = column().apply { setPadding(48, 48, 48, 48) }
        status = text("")
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.visibility = View.GONE
        root.addView(bar)
        engineBtn = button("Unduh mesin AI (360 MB, sekali saja)") {
            fetch(engine, false) { http(engineUrl) }
        }
        button("Cari model suara (web)") {
            val url = "https://huggingface.co/models?search=rvc%20onnx"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
        button("Unduh model dari link") { askLink() }
        button("Pasang model dari file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 1)
        }
        text("Model (ketuk pilih, tahan hapus)")
        modelList = column().also { root.addView(it) }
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
        button("Convert ke suara AI") { convert(selected(), pcm) }
        button("▶ Dengarkan") { play(preview) }
        button("Simpan") { save() }
        text("Tersimpan (ketuk putar, tahan hapus)")
        savedList = column().also { root.addView(it) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(root) })
        preview.delete()
        refresh()
        status.text = if (engineReady()) "Siap, bisa offline" else "Unduh mesin AI dulu"
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun text(s: String) = TextView(this).apply { text = s; textSize = 16f; root.addView(this) }

    private fun button(s: String, f: (Button) -> Unit) = Button(this).apply {
        text = s
        setOnClickListener { f(this) }
        root.addView(this)
        buttons.add(this)
    }

    private fun item(list: LinearLayout, title: String, tap: () -> Unit, hold: () -> Unit) {
        list.addView(Button(this).apply {
            text = title
            isAllCaps = false
            setOnClickListener { tap() }
            setOnLongClickListener {
                AlertDialog.Builder(this@MainActivity).setMessage("Hapus $title?")
                    .setPositiveButton("Hapus") { _, _ -> hold() }
                    .setNegativeButton("Batal", null).show()
                true
            }
        })
    }

    private fun refresh() {
        engineBtn.visibility = if (engineReady()) View.GONE else View.VISIBLE
        modelList.removeAllViews()
        models.listFiles { f -> f.extension == "onnx" }?.sorted()?.forEach { m ->
            val mark = if (m == selected()) "✔ " else ""
            item(modelList, mark + m.name, {
                prefs.edit().putString("model", m.name).apply()
                refresh()
            }, { m.delete(); refresh() })
            modelList.addView(Button(this).apply {
                text = "▶ Preview ${m.nameWithoutExtension}"
                isAllCaps = false
                setOnClickListener {
                    // contoh 4 detik dari rekaman terakhir
                    convert(m, pcm.copyOf(minOf(pcm.size, 64000)))
                }
            })
        }
        savedList.removeAllViews()
        saved.listFiles()?.sortedDescending()?.forEach { f ->
            item(savedList, f.name, { play(f) }, { f.delete(); refresh() })
        }
    }

    private fun askLink() {
        val input = EditText(this).apply { hint = "Link langsung file .onnx" }
        AlertDialog.Builder(this).setView(input).setPositiveButton("Unduh") { _, _ ->
            val url = input.text.toString().trim().replace("/blob/", "/resolve/")
            val name = Uri.parse(url).lastPathSegment ?: ""
            if (url.startsWith("https://") && name.endsWith(".onnx")) {
                fetch(File(models, name), true) { http(url) }
            } else toast("Link harus file .onnx")
        }.show()
    }

    private fun http(url: String): Pair<InputStream, Long> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = 60000
        if (c.responseCode != 200) throw IOException("Server ${c.responseCode}")
        return c.inputStream to c.contentLengthLong
    }

    private fun fetch(dest: File, isModel: Boolean, open: () -> Pair<InputStream, Long>) {
        busy(true, "Menghubungkan...")
        bar.isIndeterminate = true
        thread {
            val tmp = File(filesDir, "unduh.tmp")
            val msg = try {
                val (input, total) = open()
                input.use { i ->
                    tmp.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L
                        var last = -1L
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            val mb = done shr 20
                            if (mb != last) {
                                last = mb
                                runOnUiThread {
                                    bar.isIndeterminate = total <= 0
                                    if (total > 0) bar.progress = (done * 100 / total).toInt()
                                    status.text = "Mengunduh/memasang: $mb MB" +
                                        if (total > 0) " (${done * 100 / total}%)" else ""
                                }
                            }
                        }
                        if (total > 0 && done != total) throw IOException("Unduhan terputus")
                    }
                }
                if (isModel) {
                    runOnUiThread { bar.isIndeterminate = true; status.text = "Memeriksa model..." }
                    OrtEnvironment.getEnvironment().createSession(tmp.path).use { s ->
                        if ("pitchf" !in s.inputNames) throw IOException("Bukan model suara RVC")
                    }
                }
                if (!tmp.renameTo(dest)) throw IOException("Gagal menyimpan")
                if (isModel) prefs.edit().putString("model", dest.name).apply()
                "Terpasang, bisa dipakai offline"
            } catch (e: Throwable) {
                tmp.delete()
                "Gagal: ${e.message}"
            }
            runOnUiThread { busy(false, msg); refresh() }
        }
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

    private fun convert(model: File, audioIn: FloatArray) {
        if (recording) return toast("Stop rekaman dulu")
        if (!engineReady()) return toast("Unduh mesin AI dulu")
        if (!model.exists()) return toast("Pilih model dulu")
        if (audioIn.isEmpty()) return toast("Rekam dulu")
        val semi = seek.progress
        busy(true, "Mengubah suara...")
        bar.isIndeterminate = true
        preview.delete()
        thread {
            val msg = try {
                val (audio, rate) = Rvc.convert(this, audioIn, model, semi)
                wav(preview, audio, rate)
                "Selesai"
            } catch (e: Throwable) {
                "Gagal: ${e.message}"
            }
            runOnUiThread { busy(false, msg); if (preview.exists()) play(preview) }
        }
    }

    private fun busy(on: Boolean, msg: String) {
        status.text = msg
        bar.visibility = if (on) View.VISIBLE else View.GONE
        buttons.forEach { it.isEnabled = !on }
        for (i in 0 until modelList.childCount) modelList.getChildAt(i).isEnabled = !on
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (res != RESULT_OK) return
        if (req == 1) {
            var name = "model.onnx"
            var size = -1L
            contentResolver.query(uri, null, null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                    size = it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE))
                }
            }
            if (!name.endsWith(".onnx")) return toast("Harus file .onnx")
            fetch(File(models, name), true) { contentResolver.openInputStream(uri)!! to size }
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
