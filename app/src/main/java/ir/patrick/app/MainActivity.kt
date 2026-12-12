package ir.patrick.app

import android.Manifest
import android.app.*
import android.content.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private val cyan = Color.parseColor("#48D7F0")

    private fun row(vararg v: View) = LinearLayout(this).apply { v.forEach { addView(it) } }
    private fun btn(t: String, f: () -> Unit) = Button(this).apply {
        text = t; setTextColor(cyan); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { f() }
    }

    private fun bubble(t: String, mine: Boolean): TextView {
        val v = TextView(this).apply {
            text = t; textSize = 16f; setTextColor(Color.parseColor("#E6F4FF")); setPadding(32, 22, 32, 22)
            background = GradientDrawable().apply {
                cornerRadius = 36f
                setColor(Color.parseColor(if (mine) "#1B3A5C" else "#0F1E33"))
                if (!mine) setStroke(2, cyan)
            }
        }
        if (!mine) v.setOnClickListener { speak(v.text.toString()) }
        list.addView(v, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (mine) Gravity.START else Gravity.END; setMargins(24, 10, 24, 10) })
        down()
        return v
    }
    private fun down() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    private fun speak(t: String) = thread { try { Net.speak(this, t) } catch (e: Exception) { toast("صدا پخش نشد") } }
    private fun toast(t: String) = runOnUiThread { Toast.makeText(this, t, Toast.LENGTH_LONG).show() }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(list) }
        val input = EditText(this).apply { hint = "پیام به پاتریک"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        val send = btn("ارسال") {
            val q = input.text.toString().trim()
            if (q.isNotEmpty()) {
                input.setText(""); bubble(q, true)
                val a = bubble("…", false)
                thread {
                    try {
                        val r = Net.stream(this, q) { p -> runOnUiThread { a.text = p; down() } }
                        if (Net.prefs(this).getBoolean("auto", false)) speak(r)
                    } catch (e: Exception) { runOnUiThread { a.text = "ارتباط برقرار نشد: ${e.message}" } }
                }
            }
        }
        val top = row(btn("تنظیمات") { settings() }, btn("بیدارباش روشن/خاموش") { toggle() })
        val tools = row(
            btn("🎤 بگو") { if (allowed()) startForegroundService(Intent(this, WakeService::class.java).setAction("listen")) },
            btn("عکس / صدا") {
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "audio/*")), 1)
            })
        val bar = row().apply { addView(input, LinearLayout.LayoutParams(0, -2, 1f)); addView(send) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true; setBackgroundColor(Color.parseColor("#060D19"))
            addView(top); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); addView(tools); addView(bar)
        })
        WakeService.show = { t, mine -> runOnUiThread { bubble(t, mine) } }
    }

    private fun allowed(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0) return true
        val p = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(p.toTypedArray(), 2)
        return false
    }

    private fun toggle() {
        val i = Intent(this, WakeService::class.java)
        if (WakeService.running) { stopService(i); toast("خاموش شد"); return }
        if (!allowed()) return
        startForegroundService(i); toast("روشن شد")
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun settings() {
        val p = Net.prefs(this)
        fun field(key: String, def: String, h: String) = EditText(this).apply { hint = h; setText(p.getString(key, def)) }
        val url = field("url", "http://127.0.0.1:8080", "آدرس سرور")
        val token = field("token", "", "APP_SECRET_TOKEN").apply { inputType = 129 }
        val wake = field("wake", "پاتریک,پاتریس,پتریک,باتریک", "کلمات بیدارباش")
        val auto = CheckBox(this).apply { text = "پخش خودکار جواب"; isChecked = p.getBoolean("auto", false) }
        val box = row(url, token, wake, auto).apply { orientation = LinearLayout.VERTICAL }
        AlertDialog.Builder(this).setTitle("تنظیمات").setView(box).setPositiveButton("ذخیره") { _, _ ->
            p.edit().putString("url", url.text.toString().trim()).putString("token", token.text.toString().trim())
                .putString("wake", wake.text.toString()).putBoolean("auto", auto.isChecked).apply()
        }.show()
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data ?: return
        val kind = if (contentResolver.getType(uri)?.startsWith("audio") == true) "voice" else "image"
        bubble("فایل ارسال شد", true)
        val a = bubble("…", false)
        thread {
            val t = try { Net.media(this, kind, contentResolver.openInputStream(uri)!!.use { it.readBytes() }).getString("reply") }
                    catch (e: Exception) { "ارسال نشد: ${e.message}" }
            runOnUiThread { a.text = t; down() }
        }
    }
}
