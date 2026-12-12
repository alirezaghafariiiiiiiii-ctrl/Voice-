package ir.patrick.app

import android.app.Activity
import android.content.Context
import android.media.*
import android.widget.TextView
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

// گفتگوی زنده: گوش دادن، نوشتن، جواب صوتی جمله‌به‌جمله، دوباره گوش دادن
class Live(
    private val app: Activity,
    private val bubble: (String, Boolean) -> TextView,
    private val state: (String) -> Unit,
    private val stopped: () -> Unit
) {
    @Volatile var on = false
        private set
    @Volatile private var turn = 0
    @Volatile private var skip = false

    // قطع کردن حرف پاتریک و برگشتن به گوش دادن
    fun interrupt() { skip = true }
    private var mine: TextView? = null // حباب متن کاربر؛ فقط روی UI thread

    // مدل Vosk فقط برای نمایش زنده‌ی کلمه‌ها؛ متن نهایی را whisper سرور می‌نویسد
    companion object {
        @Volatile private var model: Model? = null

        @Synchronized
        private fun load(c: Context) {
            if (model != null) return
            val dir = File(c.filesDir, "model")
            val done = File(dir, ".ok")
            if (!done.exists()) {
                ZipInputStream(c.assets.open("model.zip")).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        val f = File(dir, e.name.substringAfter('/'))
                        require(f.canonicalPath.startsWith(dir.canonicalPath))
                        if (e.isDirectory) f.mkdirs()
                        else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
                    }
                }
                done.createNewFile()
            }
            model = Model(dir.path)
        }
    }

    private fun preview(me: Int, text: String) = ui(me) {
        (mine ?: bubble("", true).also { mine = it }).text = text
    }

    fun start() {
        if (on) return
        on = true
        val me = ++turn
        mine = null
        thread { try { load(app.applicationContext) } catch (e: Exception) {} }
        thread {
            try {
                while (alive(me)) {
                    state("⚡ گوش می‌دهم…")
                    val wav = listen(me) ?: break
                    if (!answer(me, wav)) break
                }
            } catch (e: Exception) { ui(me) { bubble("خطا در حالت زنده: ${e.message}", false) } }
            app.runOnUiThread { if (turn == me) stop() }
        }
    }

    fun stop() {
        if (!on) return
        on = false
        stopped()
    }

    private fun alive(me: Int) = on && turn == me
    private fun ui(me: Int, f: () -> Unit) = app.runOnUiThread { if (alive(me)) f() }

    private fun listen(me: Int): ByteArray? {
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000)
        val b = ByteArray(3200) // ۰.۱ ثانیه
        val before = ArrayDeque<ByteArray>() // نیم ثانیه‌ی قبل از شروع حرف
        val out = ByteArrayOutputStream()
        var spoke = false; var quiet = 0; var waited = 0
        var kr: Recognizer? = null
        var sentences = ""
        var heard = ""
        var still = 0 // چند دهم ثانیه است که کلمه‌ی تازه‌ای نیامده
        // کلمه‌ها را همزمان با حرف زدن نشان بده
        fun type(data: ByteArray, len: Int) {
            val m = model ?: return
            val r = kr ?: Recognizer(m, 16000f).also { kr = it }
            val done = r.acceptWaveForm(data, len)
            val j = JSONObject(if (done) r.result else r.partialResult)
            val now = j.optString(if (done) "text" else "partial")
            if (done) sentences = "$sentences $now".trim()
            val all = if (done) sentences else "$sentences $now".trim()
            if (all.isNotBlank() && all != heard) { heard = all; still = 0; preview(me, all) }
        }
        try {
            rec.startRecording()
            while (alive(me) && out.size() < 32000 * 30) {
                val n = rec.read(b, 0, b.size)
                if (n <= 0) { if (n < 0) error("میکروفون در دسترس نیست"); continue }
                val pcm = ByteBuffer.wrap(b, 0, n).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                var sum = 0L
                for (k in 0 until n / 2) sum += kotlin.math.abs(pcm.get(k).toInt())
                val loud = sum / (n / 2).coerceAtLeast(1) > 600
                if (!spoke) {
                    before.addLast(b.copyOf(n))
                    if (before.size > 5) before.removeFirst()
                    if (loud) { spoke = true; before.forEach { out.write(it); type(it, it.size) } }
                    else if (++waited > 300) return null // ۳۰ ثانیه سکوت: خاموش شو
                } else {
                    out.write(b, 0, n)
                    still++
                    type(b, n)
                    if (loud) quiet = 0 else quiet++
                    // ۱ ثانیه سکوت، یا ۱.۲ ثانیه بدون کلمه‌ی تازه (وقتی محیط شلوغ است): بفرست
                    if (quiet >= 10 || (heard.isNotEmpty() && still >= 12)) break
                }
            }
        } finally { rec.release(); kr?.close() }
        return if (alive(me)) wav(out.toByteArray()) else null
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }

    // false یعنی گفتگو تمام شود
    private fun answer(me: Int, wav: ByteArray): Boolean {
        skip = false
        val t0 = System.currentTimeMillis()
        fun secs() = "%.1f".format((System.currentTimeMillis() - t0) / 1000.0)
        state("⚡ در حال نوشتن حرف شما…")
        val (said, ready) = Net.stt(app, wav)
        if (!alive(me)) return false
        val heardAt = secs()
        ui(me) {
            val v = mine
            if (said.isNotBlank()) { if (v != null) v.text = said else bubble(said, true) }
            else v?.text = "(متوجه نشدم)"
            mine = null
        }
        if (said.isBlank()) return true
        state("⚡ در حال فکر کردن…")
        var view: TextView? = null
        fun write(text: String) = ui(me) { (view ?: bubble("", false).also { view = it }).text = text }

        val tts = Executors.newFixedThreadPool(2)
        val queue = LinkedBlockingQueue<Future<File?>>()
        val end = tts.submit(Callable<File?> { null })
        var first = true
        val speaker = thread {
            while (true) {
                val job = queue.take()
                if (job === end) break
                val file = try { job.get() } catch (e: Exception) { null } ?: continue
                if (alive(me) && !skip) {
                    if (first) { first = false; state("⚡ شنیدن $heardAt ثانیه، شروع صدا ${secs()} ثانیه") }
                    play(me, file)
                }
                file.delete()
            }
        }
        var done = 0
        var parts = 0
        fun say(part: String) {
            // ویرگول‌ها حذف می‌شوند تا صدا وسط جمله مکث نکند
            val clean = part.replace(Regex("[*_#`]"), "").replace(Regex("[،,؛;]"), " ").trim()
            if (clean.none { it.isLetterOrDigit() }) return
            // از جمله‌ی دوم به بعد سرور سکوت اول و آخر صدا را حذف می‌کند
            val path = if (parts++ == 0) "/tts" else "/tts?gap=0"
            queue.put(tts.submit(Callable<File?> {
                if (!alive(me) || skip) null else File.createTempFile("live", ".mp3", app.cacheDir).apply {
                    writeBytes(Net.post(app, path, Net.text(clean)).inputStream.readBytes())
                }
            }))
        }
        try {
            val full = if (ready.isNotBlank()) ready.also { write(it) } else Net.stream(app, said) { text ->
                write(text)
                // هر جمله‌ی کامل را همان لحظه به صدا تبدیل کن
                var cut = done
                for (i in done until text.length - 1)
                    if (text[i] in ".!?؟\n" && text[i + 1].isWhitespace() && i - done >= 12) cut = i + 1
                if (cut > done && alive(me)) { say(text.substring(done, cut)); done = cut }
            }
            if (done < full.length) say(full.substring(done))
        } finally {
            queue.put(end)
            speaker.join()
            tts.shutdown()
        }
        return alive(me) && !said.contains("خداحافظ")
    }

    private fun play(me: Int, f: File) {
        val p = MediaPlayer()
        try {
            p.setDataSource(f.path); p.prepare(); p.start()
            while (alive(me) && !skip && p.isPlaying) Thread.sleep(50)
        } catch (e: Exception) {
        } finally { p.release() }
    }
}
