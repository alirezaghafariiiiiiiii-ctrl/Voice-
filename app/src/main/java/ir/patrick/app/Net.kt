import android.content.Context
import android.media.MediaPlayer
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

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
