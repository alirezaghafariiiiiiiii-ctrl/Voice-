package ir.patrick.app

import android.Manifest
import android.app.*
import android.content.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var action: TextView
    private lateinit var attach: TextView
    private lateinit var state: TextView
    private lateinit var wakeChip: TextView
    private lateinit var modeChip: TextView
    @Volatile private var recording = false
    @Volatile private var cancelled = false
    private var player: MediaPlayer? = null
    private var playing: TextView? = null
    private var speech: SpeechRecognizer? = null
    private var listening = false
    private var resumeWake = false
    private lateinit var live: Live
    private lateinit var liveButton: TextView
    private var wakeBeforeLive = false

    private var voiceReply: Boolean
        get() = Net.prefs(this).getBoolean("voiceReply", true)
        set(v) { Net.prefs(this).edit().putBoolean("voiceReply", v).apply() }

    private val night get() = (resources.configuration.uiMode and 48) == 32
    private val dark = mapOf("#0A1220" to "#262624", "#14213A" to "#30302E", "#1F4B73" to "#1A1A19")
    private val light = mapOf("#0A1220" to "#FAF9F5", "#14213A" to "#FFFFFF", "#1F4B73" to "#EFECE3",
        "#EAF2FF" to "#1F1E1D", "#9FB3CC" to "#6B6A65", "#7F93AD" to "#8A887F",
        "#FFB454" to "#A8542F", "#5AD1E6" to "#1F6F8B")
    private fun col(h: String) = Color.parseColor((if (night) dark else light)[h] ?: h)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun shape(color: String, r: Int = 22) = GradientDrawable().apply { setColor(col(color)); cornerRadius = dp(r).toFloat() }
    private fun label(t: String, size: Float = 15f, color: String = "#EAF2FF") =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(col(color)); maxWidth = dp(330); setLineSpacing(0f, 1.25f)
            if (size == 15f && color == "#EAF2FF") copyOnHold(this)
        }
    // نگه داشتن انگشت روی پیام، متنش را کپی می‌کند
    private fun copyOnHold(v: TextView) = v.setOnLongClickListener {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("پاتریک", v.text))
        toast("کپی شد"); true
    }
    private fun circle(t: String, bg: String, f: () -> Unit) = label(t, 20f).apply {
        gravity = Gravity.CENTER; background = shape(bg, 24)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); setOnClickListener { f() }
    }
    private fun chip(t: String, f: (TextView) -> Unit) = label(t, 14f, "#FFB454").apply {
        setPadding(dp(4), dp(8), dp(4), dp(4)); setOnClickListener { f(this) }
    }
    private fun down() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    private fun toast(t: String) = runOnUiThread { Toast.makeText(this, t, Toast.LENGTH_LONG).show() }

    private fun card(mine: Boolean): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10))
            if (mine) background = shape("#1F4B73")
        }
        list.addView(c, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (mine) Gravity.START else Gravity.END; setMargins(dp(12), dp(5), dp(12), dp(5)) })
        down()
        return c
    }

    private fun stopPlay() {
        player?.release(); player = null; WakeService.mute = false
        playing?.let { it.text = it.tag as String }; playing = null
    }
    private fun play(f: File, v: TextView) {
        val same = playing == v
        stopPlay()
        if (same) return
        try {
            player = MediaPlayer().apply { setDataSource(f.path); prepare(); setOnCompletionListener { stopPlay() }; start() }
            WakeService.mute = true
            v.tag = v.text.toString(); v.text = "■  توقف"; playing = v
        } catch (e: Exception) { toast("صدا پخش نشد") }
    }

    private fun listenChip(c: LinearLayout, text: String, auto: Boolean) {
        var file: File? = null
        var busy = false
        val v = chip("🔊  گوش کن") { v ->
            val f = file
            if (f != null) play(f, v) else if (!busy) {
                busy = true; v.text = "در حال ساختن صدا…"
                thread {
                    try {
                        val out = File(cacheDir, "a${System.nanoTime()}.mp3")
                        out.writeBytes(Net.post(this, "/tts", Net.text(text)).inputStream.readBytes())
                        runOnUiThread { file = out; v.text = "▶  ویس پاتریک"; if (!recording) play(out, v) }
                    } catch (e: Exception) { runOnUiThread { busy = false; v.text = "🔊  دوباره امتحان کن" } }
                }
            }
        }
        c.addView(v)
        if (auto) v.performClick()
    }

    private fun sendText(q: String, spoken: Boolean = false) {
        card(true).addView(label(q))
        val c = card(false)
        val t = label("در حال فکر کردن…")
        c.addView(t)
        thread {
            try {
                val r = Net.chat(this, q)
                runOnUiThread { t.text = r; listenChip(c, r, spoken || Net.prefs(this).getBoolean("auto", false)); down() }
            } catch (e: Exception) { runOnUiThread { t.text = "ارتباط برقرار نشد: ${e.message}" } }
        }
    }

    private fun sendVoice(file: File) {
        val speak = voiceReply
        val mine = card(true)
        mine.addView(chip("▶  پیام صوتی") { play(file, it) })
        val heard = label("در حال شنیدن…", 15f)
        mine.addView(heard)
        val c = card(false)
        val t = label(if (speak) "در حال ساختن صدا…" else "در حال فکر کردن…", 13f, "#9FB3CC")
        c.addView(t)
        thread {
            try {
                if (!speak) {
                    val (said, ready) = Net.stt(this, file.readBytes())
                    runOnUiThread { heard.text = said.ifBlank { "(صدایی شنیده نشد)" }; down() }
                    val show = { a: String -> runOnUiThread { t.text = a; t.textSize = 15f; t.setTextColor(col("#EAF2FF")); copyOnHold(t); down() } }
                    if (ready.isNotBlank()) show(ready)
                    else if (said.isNotBlank()) Net.stream(this, said) { show(it) }
                    else show("دوباره امتحان کن")
                    return@thread
                }
                val r = Net.voiceChat(this, file.readBytes(), true)
                runOnUiThread {
                    heard.text = r.transcript.ifBlank { "(صدایی شنیده نشد)" }
                    val a = r.audio
                    if (a != null) {
                        val out = File(cacheDir, "a${System.nanoTime()}.mp3")
                        out.writeBytes(a)
                        c.removeView(t)
                        val v = chip("▶  ویس پاتریک") { play(out, it) }
                        c.addView(v)
                        if (!recording) play(out, v)
                    } else {
                        t.text = r.reply; t.textSize = 15f; t.setTextColor(col("#EAF2FF")); copyOnHold(t)
                    }
                    down()
                }
            } catch (e: Exception) { runOnUiThread { heard.text = "ارسال شد"; t.text = "پاسخی نیامد: ${e.message}" } }
        }
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }

    private fun allowed(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0) return true
        val p = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(p.toTypedArray(), 2)
        return false
    }

    private fun refresh() {
        action.text = if (recording || listening) "■" else if (input.text.isBlank()) "🎤" else "↑"
        attach.text = if (recording || listening) "✕" else "＋"
    }

    private fun endListening() {
        if (!listening) return
        listening = false; input.isEnabled = true; input.hint = "پیام به پاتریک"; refresh()
        if (resumeWake && !isDestroyed) startForegroundService(Intent(this, WakeService::class.java))
    }

    private fun dictate() {
        if (!allowed()) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("تشخیص گفتار گوشی در دسترس نیست؛ صدا ضبط می‌شود")
            record(); return
        }
        stopPlay()
        resumeWake = WakeService.running
        if (resumeWake) stopService(Intent(this, WakeService::class.java))
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val q = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    endListening()
                    if (!q.isNullOrBlank()) sendText(q, true)
                }
                override fun onError(error: Int) {
                    if (!listening) return
                    endListening()
                    toast("متوجه نشدم (کد $error). دوباره بزن، یا میکروفون را نگه دار تا صدا ارسال شود")
                }
                override fun onPartialResults(partial: Bundle?) {
                    partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        ?.let { if (it.isNotBlank()) input.hint = it }
                }
                override fun onReadyForSpeech(params: Bundle?) { input.hint = "گوش می‌دهم…" }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        listening = true; input.isEnabled = false; refresh()
        speech?.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
    }

    private fun record() {
        if (!allowed()) return
        stopPlay()
        val wasWake = WakeService.running
        if (wasWake) stopService(Intent(this, WakeService::class.java))
        recording = true; cancelled = false; input.isEnabled = false; refresh()
        thread {
            val out = ByteArrayOutputStream()
            try {
                val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000)
                val b = ByteArray(3200)
                rec.startRecording()
                var spoke = false; var quiet = 0
                while (recording && out.size() < 32000 * 60) {
                    val n = rec.read(b, 0, b.size)
                    if (n <= 0) continue
                    out.write(b, 0, n)
                    // تشخیص سکوت: بعد از حرف زدن، ۱.۵ ثانیه سکوت یعنی تمام شد
                    val pcm = ByteBuffer.wrap(b, 0, n).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    var sum = 0L
                    for (k in 0 until n / 2) sum += kotlin.math.abs(pcm.get(k).toInt())
                    if (sum / (n / 2).coerceAtLeast(1) > 600) { spoke = true; quiet = 0 } else quiet++
                    if (spoke && quiet > 15) break
                    if (!spoke && quiet > 80) { cancelled = true; toast("صدایی نشنیدم"); break }
                    val s = out.size() / 32000
                    runOnUiThread { if (recording) input.hint = "در حال ضبط… $s ثانیه" }
                }
                rec.release()
            } catch (e: Exception) { toast("خطای میکروفون") }
            runOnUiThread {
                recording = false; input.isEnabled = true; input.hint = "پیام به پاتریک"; refresh()
                if (wasWake && !isDestroyed) startForegroundService(Intent(this, WakeService::class.java))
                if (!cancelled && out.size() > 16000)
                    sendVoice(File(cacheDir, "v${System.nanoTime()}.wav").apply { writeBytes(wav(out.toByteArray())) })
            }
        }
    }

    private fun toggleLive() {
        if (live.on) { live.stop(); return }
        if (recording || listening || !allowed()) return
        if (WakeService.talking) { toast("اول گفتگوی بیدارباش را تمام کن"); return }
        stopPlay()
        wakeBeforeLive = WakeService.running
        if (wakeBeforeLive) stopService(Intent(this, WakeService::class.java))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        liveButton.text = "■"; liveButton.background = shape("#2A8FB5", 24)
        live.start()
    }

    private fun liveEnded() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        liveButton.text = "⚡"; liveButton.background = shape("#0A1220", 24)
        health()
        if (wakeBeforeLive && !isDestroyed)
            try { startForegroundService(Intent(this, WakeService::class.java)) } catch (e: Exception) { wakeBeforeLive = false }
        wakeLabel(wakeBeforeLive)
    }

    private fun modeLabel() { modeChip.text = if (voiceReply) "🔊 صوتی" else "💬 متنی" }

    private fun toggleMode() {
        voiceReply = !voiceReply
        modeLabel()
        toast(if (voiceReply) "حالت صوتی: پاتریک فقط با صدا جواب می‌دهد" else "حالت متنی: پاتریک فقط با متن جواب می‌دهد")
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.statusBarColor = col("#0A1220"); window.navigationBarColor = col("#0A1220")
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(list) }
        input = EditText(this).apply {
            hint = "پیام به پاتریک"; setTextColor(col("#EAF2FF")); setHintTextColor(col("#7F93AD"))
            background = null; setPadding(dp(12), dp(10), dp(12), dp(10)); maxLines = 5
        }
        action = circle("🎤", "#2A8FB5") {
            val q = input.text.toString().trim()
            if (live.on) live.interrupt()
            else if (recording) recording = false
            else if (listening) speech?.stopListening()
            else if (q.isEmpty()) record()
            else { input.setText(""); sendText(q) }
        }
        attach = circle("＋", "#0A1220") {
            if (recording) { cancelled = true; recording = false }
            else if (listening) { speech?.cancel(); endListening() }
            else startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 1)
        }
        action.setOnLongClickListener { if (!live.on && !recording && !listening && input.text.isBlank()) record(); true }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        })
        state = label("", 12f, "#9FB3CC")
        val name = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(label("پاتریک", 22f, "#5AD1E6")); addView(state)
        }
        wakeChip = chip("") { toggle() }
        modeChip = chip("") { toggleMode() }
        modeLabel()
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(10), dp(12), dp(10))
            addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            addView(modeChip); addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(wakeChip)
            addView(label("⚙", 24f, "#9FB3CC").apply { setPadding(dp(16), 0, dp(6), 0); setOnClickListener { settings() } })
        }
        val talk = circle("🎧", "#0A1220") { talk() }
        live = Live(this, { t, mine -> val v = label(t); card(mine).addView(v); v },
            { t -> runOnUiThread { if (live.on) { state.text = t; down() } } }, { liveEnded() })
        liveButton = circle("⚡", "#0A1220") { toggleLive() }
        val buttons = LinearLayout(this).apply {
            addView(attach); addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(liveButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
            addView(talk, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) }); addView(action)
        }
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = shape("#14213A", 28); elevation = dp(4).toFloat()
            setPadding(dp(10), dp(6), dp(10), dp(10)); addView(input); addView(buttons)
        }
        val bar = LinearLayout(this).apply {
            setPadding(dp(10), dp(6), dp(10), dp(10)); addView(composer, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true; setBackgroundColor(col("#0A1220"))
            if (!night) systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            addView(top); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar)
        })
        card(false).addView(label("سلام، من پاتریکم. میکروفون را بزن و حرف بزن؛ وقتی ساکت شوی خودش ارسال می‌شود. دکمه‌ی بالای صفحه نوع جواب را عوض می‌کند: صوتی یا متنی."))
        WakeService.show = { t, mine -> runOnUiThread { card(mine).addView(label(t)); down() } }
    }

    private fun talk() {
        if (live.on || recording || listening || !allowed()) return
        stopPlay()
        val stop = WakeService.talking
        startForegroundService(Intent(this, WakeService::class.java).setAction(if (stop) "end" else "talk"))
        wakeLabel(true)
        toast(if (stop) "گفتگو بعد از این نوبت تمام می‌شود" else "بعد از بوق حرف بزن")
    }

    private fun wakeLabel(on: Boolean) { wakeChip.text = if (on) "● بیدارباش" else "○ بیدارباش" }

    private fun health() {
        state.text = "در حال اتصال…"
        thread {
            val ok = try {
                val base = Net.prefs(this).getString("url", "http://127.0.0.1:8080")!!.trimEnd('/')
                URL("$base/health").readText().contains("ok")
            } catch (e: Exception) { false }
            runOnUiThread { state.text = if (ok) "آنلاین" else "سرور در دسترس نیست" }
        }
    }

    override fun onResume() { super.onResume(); health(); wakeLabel(WakeService.running) }

    override fun onStop() { super.onStop(); live.stop() }

    override fun onDestroy() { cancelled = true; recording = false; stopPlay()
        speech?.destroy(); speech = null
        super.onDestroy() }

    private fun toggle() {
        if (live.on) return
        val i = Intent(this, WakeService::class.java)
        if (WakeService.running) { stopService(i); wakeLabel(false); return }
        if (!allowed()) return
        startForegroundService(i); wakeLabel(true)
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun settings() {
        val p = Net.prefs(this)
        fun field(key: String, def: String, h: String) = EditText(this).apply { hint = h; setText(p.getString(key, def)) }
        val url = field("url", "http://127.0.0.1:8080", "آدرس سرور")
        val token = field("token", "", "APP_SECRET_TOKEN").apply { inputType = 129 }
        val wake = field("wake", "پاتریک,پاتریس,پتریک,باتریک", "کلمات بیدارباش")
        val auto = CheckBox(this).apply { text = "پخش خودکار ویس برای پیام متنی"; isChecked = p.getBoolean("auto", false) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0)
            addView(url); addView(token); addView(wake); addView(auto)
        }
        AlertDialog.Builder(this).setTitle("تنظیمات").setView(box).setPositiveButton("ذخیره") { _, _ ->
            p.edit().putString("url", url.text.toString().trim()).putString("token", token.text.toString().trim())
                .putString("wake", wake.text.toString()).putBoolean("auto", auto.isChecked).apply()
            health()
        }.show()
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data ?: return
        card(true).addView(ImageView(this).apply { adjustViewBounds = true; maxWidth = dp(220); maxHeight = dp(260); setImageURI(uri) })
        val c = card(false)
        val t = label("در حال دیدن تصویر…")
        c.addView(t)
        thread {
            try {
                val r = Net.media(this, "image", contentResolver.openInputStream(uri)!!.use { it.readBytes() }).getString("reply")
                runOnUiThread { t.text = r; listenChip(c, r, false); down() }
            } catch (e: Exception) { runOnUiThread { t.text = "ارسال نشد: ${e.message}" } }
        }
    }
}
