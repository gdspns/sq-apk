package com.dujiao.monitor

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var url: EditText
    private lateinit var code: EditText
    private lateinit var status: TextView
    private lateinit var monitorHealth: TextView
    private lateinit var bind: Button
    private lateinit var rebind: Button
    private var platform = "alipay"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("monitor", MODE_PRIVATE); migrateLegacyAlipayBinding()
        url = findViewById(R.id.serverUrl); code = findViewById(R.id.registrationCode)
        status = findViewById(R.id.status); monitorHealth = findViewById(R.id.monitorHealth)
        bind = findViewById(R.id.bind); rebind = findViewById(R.id.rebind)
        findViewById<RadioGroup>(R.id.platformTabs).setOnCheckedChangeListener { _, id ->
            platform = if (id == R.id.tabWechat) "wechat" else "alipay"; loadPlatform()
        }
        scheduleMonitorSelfCheck(); loadPlatform()
        bind.setOnClickListener { bindCurrentPlatform() }
        rebind.setOnClickListener {
            prefs.edit().remove(key("channel_id")).remove(key("device")).apply()
            renderBindingState(); code.requestFocus()
            status.text = "请填写新的域名和${platformName()}注册码，然后点击绑定网站。"
        }
        findViewById<Button>(R.id.permission).setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        findViewById<Button>(R.id.battery).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun bindCurrentPlatform() {
        val base = url.text.toString().trim().trimEnd('/'); val registrationCode = code.text.toString().trim()
        if (!base.startsWith("https://") || registrationCode.isBlank()) { status.text = "网站必须使用 HTTPS，注册码不能为空。"; return }
        bind.isEnabled = false; status.text = "正在绑定${platformName()}渠道……"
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
                val payload = JSONObject(responseText).let { it.optJSONObject("data") ?: it }
                val channelId = payload.optLong("channel_id"); if (channelId <= 0) error("服务器未返回支付渠道编号。")
                prefs.edit().putString(key("url"), base).putString(key("registration_code"), registrationCode)
                    .putString(key("device"), identity.deviceId()).putLong(key("channel_id"), channelId).apply()
                runOnUiThread { renderBindingState() }
            } catch (e: Exception) { runOnUiThread { status.text = e.message ?: "绑定失败，请检查网络和注册码。" } }
            finally { runOnUiThread { bind.isEnabled = prefs.getLong(key("channel_id"), 0) <= 0 } }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isNotificationListenerEnabled()) NotificationListenerService.requestRebind(ComponentName(this, AlipayNotificationService::class.java))
        if (::status.isInitialized) renderBindingState()
    }

    private fun loadPlatform() {
        url.setText(prefs.getString(key("url"), "")); code.setText(prefs.getString(key("registration_code"), "")); renderBindingState()
    }

    private fun renderBindingState() {
        val bound = prefs.getLong(key("channel_id"), 0) > 0
        url.isEnabled = !bound; code.isEnabled = !bound; bind.isEnabled = !bound
        bind.text = if (bound) "${platformName()}绑定成功" else "绑定${platformName()}"
        rebind.visibility = if (bound) View.VISIBLE else View.GONE
        val listener = isNotificationListenerEnabled(); val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        status.text = when {
            !bound -> "请填写网站地址和${platformName()}支付渠道显示的注册码。"
            !listener -> "${platformName()}渠道已绑定，但尚未开启通知使用权。"
            !power.isIgnoringBatteryOptimizations(packageName) -> "${platformName()}渠道已绑定。请关闭电池优化并允许后台运行。"
            else -> "${platformName()}绑定成功，正在监听到账通知。"
        }
        val connectedAt = prefs.getLong("listener_connected_at", 0); val checkedAt = prefs.getLong("last_self_check", 0)
        monitorHealth.text = if (!bound) "监听状态：${platformName()}尚未绑定" else
            "监听状态：${if (listener && connectedAt > 0) "已连接" else if (listener) "正在连接" else "未连接"}\n最近连接：${formatTime(connectedAt)}\n最近自检：${formatTime(checkedAt)}\n系统每 15 分钟自动检查并尝试恢复监听。"
    }

    private fun key(name: String) = "${platform}_$name"
    private fun platformName() = if (platform == "wechat") "微信" else "支付宝"
    private fun isNotificationListenerEnabled() = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    private fun scheduleMonitorSelfCheck() = WorkManager.getInstance(this).enqueueUniquePeriodicWork(
        "monitor-self-check", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<MonitorSelfCheckWorker>(15, TimeUnit.MINUTES).build())
    private fun formatTime(value: Long) = if (value <= 0) "暂无" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(value))
    private fun migrateLegacyAlipayBinding() {
        if (!prefs.contains("alipay_channel_id") && prefs.getLong("channel_id", 0) > 0) {
            prefs.edit().putString("alipay_url", prefs.getString("url", "")).putString("alipay_registration_code", prefs.getString("registration_code", ""))
                .putString("alipay_device", prefs.getString("device", "")).putLong("alipay_channel_id", prefs.getLong("channel_id", 0)).apply()
        }
    }
}
