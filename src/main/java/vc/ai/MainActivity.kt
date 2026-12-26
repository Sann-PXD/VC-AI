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
    private val engine by lazy { File(filesDir, "contentvec.onnx") }
    private val models by lazy { File(filesDir, "models").apply { mkdirs() } }
    private val original by lazy { File(cacheDir, "asli.wav") }
    private val preview by lazy { File(cacheDir, "preview.wav") }
    private val saved by lazy { File(filesDir, "hasil").apply { mkdirs() } }
    private val prefs by lazy { getSharedPreferences("vc", MODE_PRIVATE) }
    private lateinit var ui: Ui
    private lateinit var orb: Ui.Orb
    private lateinit var hint: TextView
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var recorded: LinearLayout
    private lateinit var result: LinearLayout
    private lateinit var modelList: LinearLayout
    private lateinit var savedList: LinearLayout
    private lateinit var engineInfo: TextView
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
            setBackgroundColor(ui.base)
            fitsSystemWindows = true
            setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14))
        }
        ui.text(root, "VC AI", 30f).setTextColor(ui.violet)
        status = ui.text(root, if (engineReady()) "Siap, bisa offline" else "Unduh mesin AI dulu")
        status.alpha = 0.65f
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.visibility = View.GONE
        root.addView(bar)
        val holder = FrameLayout(this)
        repeat(4) { pages.add(ui.column().also { holder.addView(it) }) }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(holder)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        buildRecord(pages[0])
        buildDownload(pages[1])
        ui.button(pages[2], "Pasang model dari file", true) {
            if (!working) startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 1)
        }
        modelList = ui.column().apply { setPadding(0, ui.dp(16), 0, 0) }
        pages[2].addView(modelList)
        savedList = ui.column().also { pages[3].addView(it) }

        val nav = LinearLayout(this).apply {
            background = ui.glass(50)
            setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        }
        listOf("Rekam", "Unduh", "Model", "Hasil").forEachIndexed { i, s ->
            val t = TextView(this).apply {
                text = s
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(13), 0, ui.dp(13))
                setOnClickListener { show(i) }
            }
            ui.press(t)
            tabs.add(t)
            nav.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
        reset()
        refresh()
        show(0)
    }

    private fun show(i: Int) {
        pages.forEachIndexed { n, p -> p.visibility = if (n == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { n, t ->
            t.background = if (n == i) ui.glass(50, true) else null
            t.setTextColor(if (n == i) -1 else ui.fg)
        }
        rise(pages[i])
        scroll.scrollTo(0, 0)
    }

    private fun rise(v: View) {
        v.alpha = 0f
        v.translationY = ui.dp(32).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(320).start()
    }

    private fun buildRecord(page: LinearLayout) {
        orb = ui.Orb(this)
        page.addView(orb, LinearLayout.LayoutParams(-1, ui.dp(230)))
        hint = ui.text(page, "")
        hint.gravity = Gravity.CENTER
        orb.setOnClickListener { record() }
        ui.press(orb)
        ui.button(page, "↺ Reset rekaman") { if (!working) reset() }
        page.addView(View(this), LinearLayout.LayoutParams(1, ui.dp(16)))

        recorded = ui.card(page)
        ui.text(recorded, "Suara asli", 17f)
        ui.button(recorded, "▶ Dengar rekaman") { play(original) }
        auto = Switch(this).apply {
            text = "Nada otomatis"
            setTextColor(ui.fg)
            isChecked = true
            setPadding(0, ui.dp(14), 0, ui.dp(6))
        }
        recorded.addView(auto)
        seek = SeekBar(this).apply {
            max = 36
            progress = 12
            isEnabled = false
        }
        recorded.addView(seek)
        auto.setOnCheckedChangeListener { _, on -> seek.isEnabled = !on }
        ui.button(recorded, "✨ Convert ke suara AI", true) { convert() }

        result = ui.card(page)
        ui.text(result, "Suara AI", 17f)
        ui.button(result, "▶ Dengarkan", true) { play(preview) }
        ui.button(result, "Simpan") { save() }
    }

    private fun reset() {
        recording = false
        recorder?.join()
        player?.release()
        player = null
        pcm = FloatArray(0)
        original.delete()
        preview.delete()
        orb.active = false
        hint.text = "Ketuk bola untuk merekam"
        recorded.visibility = View.GONE
        result.visibility = View.GONE
    }

    private fun buildDownload(page: LinearLayout) {
        val e = ui.card(page)
        ui.text(e, "Mesin AI · 360 MB", 17f)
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
        ui.button(m, "Unduh model", true) {
            val url = input.text.toString().trim().replace("/blob/", "/resolve/")
            val name = Uri.parse(url).lastPathSegment ?: ""
            if (url.startsWith("https://") && name.endsWith(".onnx"))
                fetch(File(models, name), true) { http(url) }
            else toast("Link harus file .onnx")
        }
        ui.button(m, "Cari model di web") {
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
            ui.text(card, f.nameWithoutExtension, 16f)
            ui.button(card, "▶ Tes suara model") { test(f) }
            ui.button(card, if (on) "✔ Dipakai" else "Pakai model ini", on) {
                prefs.edit().putString("model", f.name).apply()
                refresh()
            }
            ui.button(card, "Hapus") { confirm(f) }
        }
        savedList.removeAllViews()
        val results = saved.listFiles()?.sortedDescending() ?: emptyList()
        if (results.isEmpty()) ui.text(savedList, "Belum ada hasil tersimpan")
        results.forEachIndexed { i, f ->
            val card = ui.card(savedList)
            ui.text(card, "Rekaman ${results.size - i} · ${f.length() / 1024} KB", 16f)
            ui.button(card, "▶ Putar", true) { play(f) }
            ui.button(card, "Hapus") { confirm(f) }
        }
    }

    private fun confirm(f: File) {
        if (working) return
        AlertDialog.Builder(this).setMessage("Hapus ${f.name}?")
            .setPositiveButton("Hapus") { _, _ ->
                f.delete()
                File(cacheDir, "tes_${f.name}.wav").delete()
                refresh()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun test(model: File) {
        if (working || recording) return toast("Tunggu proses selesai")
        val demo = File(cacheDir, "tes_${model.name}.wav")
        if (demo.exists()) return play(demo)
        if (!engineReady()) return toast("Unduh mesin AI dulu")
        busy(true, "Membuat suara tes...")
        Sample.speak(this) { voice ->
            thread {
                val msg = try {
                    if (voice == null) error("TTS HP tidak tersedia")
                    val (audio, rate, _) = Rvc.convert(this, voice, model, null)
                    wav(demo, audio, rate)
                    "Selesai"
                } catch (e: Throwable) {
                    "Gagal: ${e.message}"
                }
                runOnUiThread { busy(false, msg); if (demo.exists()) play(demo) }
            }
        }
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
                if (isModel) {
                    File(cacheDir, "tes_${dest.name}.wav").delete()
                    prefs.edit().putString("model", dest.name).apply()
                }
                "Terpasang, bisa dipakai offline"
            } catch (e: Throwable) {
                tmp.delete()
                "Gagal: ${e.message}"
            }
            runOnUiThread { busy(false, msg); refresh() }
        }
    }

    private fun record() {
        if (working) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0)
            return
        }
        if (recording) {
            recording = false
            recorder?.join()
            orb.active = false
            if (pcm.isEmpty()) return reset()
            wav(original, pcm, 16000)
            hint.text = "Rekaman ${pcm.size / 16000} detik"
            recorded.visibility = View.VISIBLE
            rise(recorded)
            return
        }
        reset()
        recording = true
        orb.active = true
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

    private fun convert() {
        val model = selected()
        if (working || recording) return toast("Tunggu proses selesai")
        if (!engineReady()) return toast("Unduh mesin AI dulu")
        if (!model.exists()) return toast("Pilih model di tab Model")
        val semi = if (auto.isChecked) null else seek.progress - 12
        player?.release()
        player = null
        preview.delete()
        result.visibility = View.GONE
        busy(true, "Mengubah suara...")
        thread {
            val msg = try {
                val (audio, rate, used) = Rvc.convert(this, pcm, model, semi)
                wav(preview, audio, rate)
                "Selesai (nada $used)"
            } catch (e: Throwable) {
                "Gagal: ${e.message}"
            }
            runOnUiThread {
                busy(false, msg)
                if (preview.exists()) {
                    result.visibility = View.VISIBLE
                    rise(result)
                }
            }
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
        if (!f.exists()) return toast("Belum ada suara")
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
