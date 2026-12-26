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
import android.view.Gravity
import android.view.View
import android.view.Window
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
    private var working = false
    private var tab = 0
    private val engine by lazy { File(filesDir, "contentvec.onnx") }
    private val models by lazy { File(filesDir, "models").apply { mkdirs() } }
    private val preview by lazy { File(cacheDir, "preview.wav") }
    private val saved by lazy { File(filesDir, "hasil").apply { mkdirs() } }
    private val prefs by lazy { getSharedPreferences("vc", MODE_PRIVATE) }
    private lateinit var ui: Ui
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var engineInfo: TextView
    private lateinit var modelList: LinearLayout
    private lateinit var savedList: LinearLayout
    private lateinit var auto: Switch
    private lateinit var seek: SeekBar
    private lateinit var scroll: ScrollView
    private val pages = ArrayList<LinearLayout>()
    private val tabs = ArrayList<TextView>()

    private fun engineReady() = engine.length() > 200_000_000
    private fun selected() = File(models, prefs.getString("model", "-")!!)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        ui = Ui(this)
        window.statusBarColor = ui.base
        window.navigationBarColor = ui.base
        if (!ui.dark) window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        val root = ui.column().apply {
            background = ui.background()
            fitsSystemWindows = true
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        ui.text(root, "VC AI ✨", 28f)
        status = ui.text(root, if (engineReady()) "Siap, bisa offline" else "Unduh mesin AI di tab Unduh")
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.visibility = View.GONE
        root.addView(bar)
        val holder = FrameLayout(this)
        repeat(4) { pages.add(ui.column().also { holder.addView(it) }) }
        scroll = ScrollView(this).apply { addView(holder) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        buildRecord(pages[0])
        buildDownload(pages[1])
        val m = ui.card(pages[2])
        ui.button(m, "📂 Pasang model dari file", true) {
            if (!working) startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 1)
        }
        modelList = ui.column().also { pages[2].addView(it) }
        savedList = ui.column().also { pages[3].addView(it) }

        val nav = LinearLayout(this).apply {
            background = ui.glass(30)
            setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        }
        listOf("🎙️\nRekam", "⬇️\nUnduh", "🧠\nModel", "🎧\nHasil").forEachIndexed { i, s ->
            val t = TextView(this).apply {
                text = s
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(8), 0, ui.dp(8))
                setOnClickListener { show(i) }
            }
            tabs.add(t)
            nav.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
        preview.delete()
        refresh()
        show(0)
    }

    private fun show(i: Int) {
        tab = i
        pages.forEachIndexed { n, p -> p.visibility = if (n == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { n, t ->
            t.background = if (n == i) ui.glass(24, true) else null
            t.setTextColor(if (n == i) -1 else ui.fg)
        }
        pages[i].alpha = 0f
        pages[i].translationY = ui.dp(24).toFloat()
        pages[i].animate().alpha(1f).translationY(0f).setDuration(250).start()
        scroll.scrollTo(0, 0)
    }

    private fun buildRecord(page: LinearLayout) {
        val top = ui.card(page)
        top.gravity = Gravity.CENTER
        val mic = TextView(this).apply {
            text = "🎙️"
            textSize = 44f
            gravity = Gravity.CENTER
            background = ui.glass(70, true)
        }
        top.addView(mic, LinearLayout.LayoutParams(ui.dp(140), ui.dp(140)))
        val hint = ui.text(top, "Ketuk untuk merekam")
        hint.gravity = Gravity.CENTER
        ui.press(mic)
        mic.setOnClickListener { record(mic, hint) }

        val tune = ui.card(page)
        auto = Switch(this).apply {
            text = "Nada otomatis"
            setTextColor(ui.fg)
            isChecked = true
        }
        tune.addView(auto)
        val label = ui.text(tune, "Nada manual: 0")
        seek = SeekBar(this).apply {
            max = 36
            progress = 12
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) {
                    label.text = "Nada manual: ${p - 12}"
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        tune.addView(seek)
        auto.setOnCheckedChangeListener { _, on -> seek.isEnabled = !on }

        val out = ui.card(page)
        ui.button(out, "✨ Convert ke suara AI", true) { convert(selected(), pcm) }
        ui.button(out, "▶ Dengarkan") { play(preview) }
        ui.button(out, "💾 Simpan") { save() }
    }

    private fun buildDownload(page: LinearLayout) {
        val e = ui.card(page)
        ui.text(e, "Mesin AI (360 MB, sekali saja)", 17f)
        engineInfo = ui.text(e, "")
        ui.button(e, "Unduh mesin AI", true) {
            if (engineReady()) toast("Sudah terpasang")
            else fetch(engine, false) { http(engineUrl) }
        }
        val m = ui.card(page)
        ui.text(m, "Model suara (.onnx RVC v2)", 17f)
        val input = EditText(this).apply {
            hint = "Tempel link file .onnx"
            setSingleLine()
            setTextColor(ui.fg)
            setHintTextColor(0x88888888.toInt())
        }
        m.addView(input)
        ui.button(m, "⬇️ Unduh model", true) {
            val url = input.text.toString().trim().replace("/blob/", "/resolve/")
            val name = Uri.parse(url).lastPathSegment ?: ""
            if (url.startsWith("https://") && name.endsWith(".onnx"))
                fetch(File(models, name), true) { http(url) }
            else toast("Link harus file .onnx")
        }
        ui.button(m, "🔎 Cari model di web") {
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://huggingface.co/models?search=rvc%20onnx")))
        }
    }

    private fun refresh() {
        engineInfo.text = if (engineReady()) "✔ Terpasang" else "Belum terpasang"
        modelList.removeAllViews()
        val list = models.listFiles { f -> f.extension == "onnx" }?.sorted() ?: emptyList()
        if (list.isEmpty()) ui.text(modelList, "Belum ada model")
        list.forEach { f ->
            val card = ui.card(modelList)
            val on = f == selected()
            ui.text(card, (if (on) "✔ " else "") + f.nameWithoutExtension, 16f)
            ui.button(card, if (on) "Dipakai" else "Pilih", on) {
                prefs.edit().putString("model", f.name).apply()
                refresh()
            }
            // contoh 4 detik dari rekaman terakhir
            ui.button(card, "▶ Preview") { convert(f, pcm.copyOf(minOf(pcm.size, 64000))) }
            ui.button(card, "🗑 Hapus") { confirm(f) }
        }
        savedList.removeAllViews()
        val results = saved.listFiles()?.sortedDescending() ?: emptyList()
        if (results.isEmpty()) ui.text(savedList, "Belum ada hasil tersimpan")
        results.forEachIndexed { i, f ->
            val card = ui.card(savedList)
            ui.text(card, "Rekaman ${results.size - i} · ${f.length() / 1024} KB", 16f)
            ui.button(card, "▶ Putar", true) { play(f) }
            ui.button(card, "🗑 Hapus") { confirm(f) }
        }
    }

    private fun confirm(f: File) {
        if (working) return
        AlertDialog.Builder(this).setMessage("Hapus ${f.name}?")
            .setPositiveButton("Hapus") { _, _ -> f.delete(); refresh() }
            .setNegativeButton("Batal", null).show()
    }

    private fun http(url: String): Pair<InputStream, Long> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = 60000
        if (c.responseCode != 200) throw IOException("Server ${c.responseCode}")
        return c.inputStream to c.contentLengthLong
    }

    private fun fetch(dest: File, isModel: Boolean, open: () -> Pair<InputStream, Long>) {
        if (working) return toast("Tunggu proses selesai")
        busy(true, "Menghubungkan...")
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
                                    status.text = "Mengunduh/memasang: $mb MB"
                                }
                            }
                        }
                        if (total > 0 && done != total) throw IOException("Unduhan terputus")
                    }
                }
                if (isModel) OrtEnvironment.getEnvironment().createSession(tmp.path).use { s ->
                    if ("pitchf" !in s.inputNames) throw IOException("Bukan model suara RVC")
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

    private fun record(mic: TextView, hint: TextView) {
        if (working) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0)
            return
        }
        if (recording) {
            recording = false
            recorder?.join()
            mic.text = "🎙️"
            hint.text = "Rekaman ${pcm.size / 16000} detik"
            return
        }
        recording = true
        preview.delete()
        mic.text = "⏹"
        hint.text = "Merekam... ketuk untuk berhenti"
        recorder = thread {
            val min = AudioRecord.getMinBufferSize(16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, 64000))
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
        if (working) return toast("Tunggu proses selesai")
        if (recording) return toast("Stop rekaman dulu")
        if (!engineReady()) return toast("Unduh mesin AI dulu")
        if (!model.exists()) return toast("Pilih model dulu")
        if (audioIn.isEmpty()) return toast("Rekam dulu")
        val semi = if (auto.isChecked) null else seek.progress - 12
        player?.release()
        player = null
        preview.delete()
        busy(true, "Mengubah suara...")
        thread {
            val msg = try {
                val (audio, rate, used) = Rvc.convert(this, audioIn, model, semi)
                wav(preview, audio, rate)
                "Selesai (nada $used)"
            } catch (e: Throwable) {
                "Gagal: ${e.message}"
            }
            runOnUiThread { busy(false, msg); if (preview.exists()) play(preview) }
        }
    }

    private fun busy(on: Boolean, msg: String) {
        working = on
        status.text = msg
        bar.isIndeterminate = true
        bar.visibility = if (on) View.VISIBLE else View.GONE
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
