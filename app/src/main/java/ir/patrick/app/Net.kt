import android.content.Context
import android.media.MediaPlayer
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

object Net {
    fun prefs(c: Context) = c.getSharedPreferences("p", Context.MODE_PRIVATE)

    fun post(c: Context, path: String, body: ByteArray): HttpURLConnection {
        val base = prefs(c).getString("url", "http://127.0.0.1:8080")!!.trimEnd('/')
        val h = URL(base + path).openConnection() as HttpURLConnection
        h.requestMethod = "POST"; h.doOutput = true
        h.connectTimeout = 10000; h.readTimeout = 120000
        h.setRequestProperty("X-Token", prefs(c).getString("token", ""))
        h.outputStream.use { it.write(body) }
        if (h.responseCode != 200) error("خطای سرور ${h.responseCode}")
        return h
    }

    fun text(t: String) = JSONObject().put("text", t).toString().toByteArray()

    fun media(c: Context, kind: String, data: ByteArray) =
        JSONObject(post(c, "/media?kind=$kind", data).inputStream.bufferedReader().readText())

    fun chat(c: Context, q: String): String =
        JSONObject(post(c, "/chat", text(q)).inputStream.bufferedReader().readText()).getString("reply")

    class Voice(val transcript: String, val audio: ByteArray?, val reply: String)

    fun voiceChat(c: Context, wav: ByteArray, speak: Boolean): Voice {
        val h = post(c, "/voice-chat?reply=" + (if (speak) "voice" else "text"), wav)
        if (speak) {
            val t = URLDecoder.decode(h.getHeaderField("X-Transcript") ?: "", "UTF-8")
            return Voice(t, h.inputStream.readBytes(), "")
        }
        val j = JSONObject(h.inputStream.bufferedReader().readText())
        return Voice(j.optString("transcript"), null, j.optString("reply"))
    }

    // فقط تبدیل ویس به متن؛ اگر یادآور بود، جوابش هم برمی‌گردد
    fun stt(c: Context, wav: ByteArray): Pair<String, String> {
        val j = JSONObject(post(c, "/voice-chat?reply=stt", wav).inputStream.bufferedReader().readText())
        return Pair(j.optString("transcript"), j.optString("reply"))
    }

    @Synchronized
    fun playBytes(c: Context, data: ByteArray) {
        val f = File(c.cacheDir, "tts.mp3")
        f.writeBytes(data)
        val p = MediaPlayer()
        p.setDataSource(f.path); p.prepare(); p.start()
        Thread.sleep(p.duration + 300L)
        p.release()
    }

    fun stream(c: Context, q: String, on: (String) -> Unit): String {
        var last = ""
        post(c, "/chat/stream", text(q)).inputStream.bufferedReader().forEachLine {
            if (it.startsWith("data: ")) { last = JSONObject(it.drop(6)).getString("text"); on(last) }
        }
        return last
    }

    @Synchronized
    fun speak(c: Context, t: String) {
        val f = File(c.cacheDir, "tts.mp3")
        f.writeBytes(post(c, "/tts", text(t)).inputStream.readBytes())
        val p = MediaPlayer()
        p.setDataSource(f.path); p.prepare(); p.start()
        Thread.sleep(p.duration + 300L)
        p.release()
    }
}
