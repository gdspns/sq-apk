package com.dujiao.monitor

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); setContentView(R.layout.activity_main)
        val prefs = getSharedPreferences("monitor", MODE_PRIVATE)
        val url = findViewById<EditText>(R.id.serverUrl); val code = findViewById<EditText>(R.id.registrationCode)
        val status = findViewById<TextView>(R.id.status); val bind = findViewById<Button>(R.id.bind)
        url.setText(prefs.getString("url", ""))
        status.text = if (prefs.getLong("channel_id", 0) > 0) "设备已绑定，可以监听支付宝到账通知。" else "请填写网站地址和支付渠道中显示的注册码。"
        bind.setOnClickListener {
            val base = url.text.toString().trim().trimEnd('/'); val registrationCode = code.text.toString().trim()
            if (!base.startsWith("https://") || registrationCode.isBlank()) { status.text = "网站必须使用 HTTPS，注册码不能为空。"; return@setOnClickListener }
            bind.isEnabled = false; status.text = "正在绑定……"
            thread {
                try {
                    val identity = DeviceIdentity(this)
                    val body = JSONObject().put("code", registrationCode).put("device_id", identity.deviceId())
                        .put("public_key", Base64.encodeToString(identity.publicKey(), Base64.NO_WRAP)).toString().toByteArray()
                    val connection = URL("$base/api/v1/payment-monitor/register").openConnection() as HttpURLConnection
                    connection.requestMethod = "POST"; connection.doOutput = true; connection.connectTimeout = 10_000; connection.readTimeout = 10_000
                    connection.setRequestProperty("Content-Type", "application/json"); connection.outputStream.use { it.write(body) }
                    val responseCode = connection.responseCode
                    val responseText = (if (responseCode in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    connection.disconnect(); if (responseCode !in 200..299) error("绑定失败（HTTP $responseCode），请重新生成注册码。")
                    val response = JSONObject(responseText)
                    val payload = response.optJSONObject("data") ?: response
                    val channelId = payload.optLong("channel_id")
                    if (channelId <= 0) error("服务器未返回支付渠道编号。")
                    prefs.edit().putString("url", base).putString("device", identity.deviceId()).putLong("channel_id", channelId).apply()
                    runOnUiThread { code.text.clear(); status.text = "绑定成功。请开启通知使用权，并关闭本应用的电池优化。" }
                } catch (e: Exception) { runOnUiThread { status.text = e.message ?: "绑定失败，请检查网络和注册码。" } }
                finally { runOnUiThread { bind.isEnabled = true } }
            }
        }
        findViewById<Button>(R.id.permission).setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
    }
}
