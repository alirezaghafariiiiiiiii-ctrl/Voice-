package com.example.myvpn

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private val ask = registerForActivityResult(StartActivityForResult()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .filter { it.first != packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }

        setContent {
            var url by remember { mutableStateOf(prefs.getString("url", "")!!) }
            var servers by remember { mutableStateOf(prefs.getString("servers", "")!!) }
            var status by remember { mutableStateOf("") }
            var excluded by remember {
                mutableStateOf(prefs.getStringSet("excluded", emptySet())!!.toSet())
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(),
                    label = { Text("لینک اشتراک") }, singleLine = true)
                Button({
                    status = "در حال دریافت..."
                    val link = url.trim()
                    prefs.edit().putString("url", link).apply()
                    thread {
                        val result = runCatching { fetchServers(link) }
                        runOnUiThread {
                            result.onSuccess {
                                servers = it.joinToString("\n")
                                prefs.edit().putString("servers", servers).apply()
                                status = "${it.size} سرور دریافت شد"
                            }.onFailure { status = "خطا در دریافت اشتراک" }
                        }
                    }
                }) { Text("بروزرسانی اشتراک") }
                Button({
                    status = "در حال تست..."
                    thread {
                        val result = runCatching { speedTest() }
                        runOnUiThread {
                            status = result.map { "سرعت دانلود: %.1f Mbps".format(it) }
                                .getOrDefault("تست ناموفق بود")
                        }
                    }
                }) { Text("تست سرعت") }
                Button({ VpnService.prepare(this@MainActivity)?.let(ask::launch) }) {
                    Text("اجازه VPN")
                }
                Text(status)
                Text("سرورهای ذخیره‌شده: ${servers.lines().count { it.isNotBlank() }}")
                Text("برنامه‌هایی که از VPN استفاده نکنند:")
                LazyColumn(Modifier.weight(1f)) {
                    items(apps) { (pkg, name) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(pkg in excluded, { on ->
                                excluded = if (on) excluded + pkg else excluded - pkg
                                prefs.edit().putStringSet("excluded", excluded).apply()
                            })
                            Text(name)
                        }
                    }
                }
            }
        }
    }

    private fun fetchServers(link: String): List<String> {
        require(link.startsWith("https://"))
        val c = URL(link).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        val body = c.inputStream.bufferedReader().use { it.readText() }.trim()
        val text = if ("://" in body) body else String(Base64.decode(body, Base64.DEFAULT))
        return text.lines().map { it.trim() }.filter { "://" in it }
            .also { require(it.isNotEmpty()) }
    }

    private fun speedTest(): Double {
        val c = URL("https://speed.cloudflare.com/__down?bytes=5000000")
            .openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        val start = System.nanoTime()
        var total = 0L
        c.inputStream.use { input ->
            val buffer = ByteArray(16384)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
            }
        }
        return total * 8 / 1e6 / ((System.nanoTime() - start) / 1e9)
    }
}
