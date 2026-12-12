package ir.patrick.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

class WakeService : Service() {
    companion object {
        @Volatile var running = false
        @Volatile var talking = false
        @Volatile var mute = false
        var show: ((String, Boolean) -> Unit)? = null
    }
    @Volatile private var force = false
    @Volatile private var end = false
    private var worker: Thread? = null
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?) = null

    private fun note(t: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "w").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("پاتریک").setContentText(t).setContentIntent(open).setOnlyAlertOnce(true).build()
    }
    private fun status(t: String) = getSystemService(NotificationManager::class.java).notify(1, note(t))

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == "talk") { end = false; force = true }
        if (i?.action == "end") end = true
        if (worker != null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("w", "پاتریک", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 30)
            startForeground(1, note("در حال آماده‌سازی…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, note("در حال آماده‌سازی…"))
        lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "patrick:wake").apply { acquire() }
        running = true
        worker = Thread {
            try { listen() } catch (e: Exception) { show?.invoke("خطای میکروفون: ${e.message}", false); stopSelf() }
        }.apply { start() }
        return START_NOT_STICKY
    }

    private fun model(): Model {
        val dir = File(filesDir, "model")
        val done = File(dir, ".ok")
        if (!done.exists()) {
            ZipInputStream(assets.open("model.zip")).use { z ->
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
        return Model(dir.path)
    }

    private fun listen() {
        val m = model()
        val kr = Recognizer(m, 16000f)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000)
        val buf = ShortArray(3200)
        rec.startRecording()
        status("گوش‌به‌زنگم؛ بگو «پاتریک»")
        while (running) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) continue
            if (mute && !force) { kr.reset(); continue }
            var hit = force
            if (!hit) {
                val j = JSONObject(if (kr.acceptWaveForm(buf, n)) kr.result else kr.partialResult)
                val heard = j.optString("text") + j.optString("partial")
                val words = Net.prefs(this).getString("wake", "پاتریک,پاتریس,پتریک,باتریک")!!
                hit = words.split(",").any { it.isNotBlank() && heard.contains(it.trim()) }
            }
            if (!hit) continue
            force = false
            talking = true
            beep()
            // گفتگوی پیوسته: گوش دادن، جواب، دوباره گوش دادن
            while (running && !end) {
                status("بفرما، گوش می‌دم")
                val wav = record(rec) ?: break
                if (end) break
                rec.stop() // تا وقتی پاتریک حرف می‌زند میکروفون خاموش است
                var again = false
                try {
                    status("در حال فکر کردن…")
                    val speak = Net.prefs(this).getBoolean("voiceReply", true)
                    val r = Net.voiceChat(this, wav, speak)
                    val said = r.transcript
                    show?.invoke(said, true)
                    val a = r.audio
                    if (a != null) {
                        status("پاتریک در حال صحبت…")
                        Net.playBytes(this, a)
                    } else show?.invoke(r.reply, false)
                    again = !said.contains("خداحافظ")
                } catch (e: Exception) { show?.invoke("ارتباط برقرار نشد: ${e.message}", false) }
                if (!running) break
                rec.startRecording()
                if (!again) break
                beep()
            }
            talking = false; end = false; kr.reset()
            if (running) status("گوش‌به‌زنگم؛ بگو «پاتریک»")
        }
        rec.release(); kr.close(); m.close()
    }

    private fun beep() = ToneGenerator(AudioManager.STREAM_MUSIC, 80).run {
        startTone(ToneGenerator.TONE_PROP_BEEP); Thread.sleep(250); release()
    }

    private fun record(rec: AudioRecord): ByteArray? {
        val out = ByteArrayOutputStream()
        val b = ShortArray(1600)
        var spoke = false; var quiet = 0; var total = 0
        while (running && !end && total < 120) {
            val n = rec.read(b, 0, b.size)
            if (n <= 0) continue
            val level = (0 until n).sumOf { kotlin.math.abs(b[it].toInt()) } / n
            if (level > 600) { spoke = true; quiet = 0 } else quiet++
            val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
            bytes.asShortBuffer().put(b, 0, n)
            out.write(bytes.array())
            total++
            if (spoke && quiet > 15) break
            if (!spoke && total > 50) return null
        }
        val pcm = out.toByteArray()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }

    override fun onDestroy() {
        running = false; talking = false
        lock?.release()
        super.onDestroy()
    }
}
