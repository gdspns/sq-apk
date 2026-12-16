package com.dujiao.monitor

import android.content.Context
import android.util.Base64
import androidx.work.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.Signature
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale

class ReceiptUploader(private val context: Context) {
    fun enqueue(platform: String, eventId: String, amount: String, occurredAtMillis: Long) {
        val data = Data.Builder().putString("platform", platform).putString("event_id", eventId).putString("amount", amount).putLong("occurred_at", occurredAtMillis).build()
        val request = OneTimeWorkRequestBuilder<ReceiptWorker>().setInputData(data).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniqueWork("receipt-$eventId", ExistingWorkPolicy.KEEP, request)
    }
}

class ReceiptWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val eventId = inputData.getString("event_id") ?: return Result.failure(); val amount = inputData.getString("amount") ?: return Result.failure()
        val platform = inputData.getString("platform") ?: "alipay"
        val occurredAt = inputData.getLong("occurred_at", 0L); val prefs = applicationContext.getSharedPreferences("monitor", Context.MODE_PRIVATE)
        if (occurredAt <= 0) {
            setCallback(prefs, platform, "通知时间无效，已跳过回调")
            return Result.failure()
        }
        // 授权门槛：先心跳（联网查吊销并续期）；心跳失败（网络）时回退到本地宽限判定。
        // 这样吊销后，下一次到账回调就会被服务器确认并拦截，而不是等 72 小时宽限期耗尽。
        val heartbeatOk = LicenseManager.heartbeat(applicationContext)
        if (!heartbeatOk && !LicenseManager.isActive(applicationContext)) {
            setCallback(prefs, platform, "未授权或授权已被吊销：到账回调已被拦截。")
            return Result.failure()
        }
        val bindings = BindingStore.load(applicationContext, platform)
        if (bindings.isEmpty()) {
            setCallback(prefs, platform, "未绑定可用监控网站（地址须为 https、渠道编号有效），已跳过回调")
            return Result.failure()
        }
        // One site: straight to the receipt endpoint.
        if (bindings.size == 1) return deliver(bindings.first(), platform, eventId, amount, occurredAt, prefs)

        // Several sites: probe each one independently. A site that rejects the
        // device (401), has not bound this platform (400) or is down must be
        // skipped, never abort the batch — the old code returned failure on the
        // first non-2xx site, so every later site stopped receiving receipts.
        val matched = mutableListOf<SiteBinding>()
        val notes = mutableListOf<String>()
        var retryable = false
        for (binding in bindings) {
            val response = try {
                post(binding, platform, eventId, amount, occurredAt, "probe")
            } catch (_: Exception) {
                retryable = true; notes += "${binding.url} 网络异常"; continue
            }
            when {
                response.code in 200..299 && response.matched -> matched += binding
                response.code in 200..299 -> notes += "${binding.url} 无匹配订单"
                response.code >= 500 -> { retryable = true; notes += "${binding.url} HTTP ${response.code}" }
                else -> notes += "${binding.url} HTTP ${response.code}（未绑定该平台或签名不符）"
            }
        }
        if (matched.size == 1) return deliver(matched.first(), platform, eventId, amount, occurredAt, prefs)
        val now = System.currentTimeMillis()
        val note = if (matched.isEmpty()) recentShipped(prefs, platform, amount, now)
            ?: "没有网站匹配该金额：${notes.joinToString("；")}"
        else "¥$amount 同时命中多个网站（${matched.joinToString("、") { it.url }}），为避免重复发货已停止；多为其中一个站还挂着旧的同金额待付订单，付清或删除后重试"
        // A miss tells the duplicate guard to allow a fast retry: WeChat rewrites
        // its grouped notification a second later and that notice often matches.
        prefs.edit().putBoolean("${platform}_last_dispatch_matched", matched.isNotEmpty()).apply()
        setCallback(prefs, platform, note)
        return if (matched.isEmpty() && retryable) Result.retry() else Result.success()
    }

    /**
     * The panel used to keep only the newest callback text, so the re-post of a grouped
     * WeChat notice (which always finds no pending order because the receipt was already
     * shipped) erased the successful delivery above it. Keeping a short history makes the
     * real outcome readable, and a per-site line tells which site answered what.
     */
    private fun setCallback(prefs: android.content.SharedPreferences, platform: String, note: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val old = prefs.getString("${platform}_recent_callbacks", "").orEmpty()
        val lines = (old.split('\n').filter { it.isNotBlank() } + "$stamp $note").takeLast(5)
        prefs.edit()
            .putString("${platform}_last_callback_result", note)
            .putString("${platform}_recent_callbacks", lines.joinToString("\n"))
            .apply()
    }

    /**
     * A grouped WeChat notice is re-posted after the receipt was already shipped, so the
     * later delivery legitimately finds no pending order left. Reporting that as a plain
     * "no match" is what made a successful shipment look like a failure on the panel.
     */
    private fun recentShipped(prefs: android.content.SharedPreferences, platform: String, amount: String, now: Long): String? {
        val shippedAmount = prefs.getString("${platform}_last_shipped_amount", "").orEmpty()
        val shippedAt = prefs.getLong("${platform}_last_shipped_at", 0L)
        val ago = now - shippedAt
        if (shippedAmount != amount || shippedAt <= 0 || ago !in 0..180_000) return null
        val site = prefs.getString("${platform}_last_shipped_site", "").orEmpty()
        return "该笔 ¥$amount 已在 ${ago / 1000} 秒前由更早的通知完成发货${if (site.isBlank()) "" else "（$site）"}，本次重复通知不再处理"
    }

    private fun deliver(binding: SiteBinding, platform: String, eventId: String, amount: String,
                        occurredAt: Long, prefs: android.content.SharedPreferences): Result {
        return try {
            val response = post(binding, platform, eventId, amount, occurredAt, "receipts")
            val matched = response.code in 200..299 && response.matched
            val now = System.currentTimeMillis()
            val note = when {
                matched -> {
                    prefs.edit().putString("${platform}_last_shipped_amount", amount)
                        .putLong("${platform}_last_shipped_at", now)
                        .putString("${platform}_last_shipped_site", binding.url).apply()
                    "${binding.url} 已匹配订单并进入发货流程"
                }
                response.code in 200..299 -> recentShipped(prefs, platform, amount, now)
                    ?: "${binding.url} 已收到通知，但未找到唯一匹配订单，未自动发货"
                response.code == 401 || response.code == 403 -> "${binding.url} 设备/签名校验失败（HTTP ${response.code}），请在该网站重新生成绑定码并重新绑定"
                else -> "${binding.url} 回调失败（HTTP ${response.code}）"
            }
            prefs.edit().putBoolean("${platform}_last_dispatch_matched", matched).apply()
            setCallback(prefs, platform, note)
            when {
                response.code >= 500 -> Result.retry()
                response.code == 401 || response.code == 403 -> Result.failure()
                else -> Result.success()
            }
        } catch (_: Exception) { Result.retry() }
    }

    private data class SiteResponse(val code: Int, val matched: Boolean)

    private fun post(binding: SiteBinding, platform: String, eventId: String, amount: String, occurredAt: Long, action: String): SiteResponse {
        val body = JSONObject().put("platform", platform).put("event_id", eventId).put("channel_id", binding.channelId)
            .put("amount", amount).put("occurred_at", Instant.ofEpochMilli(occurredAt).toString()).toString().toByteArray()
        val timestamp = Instant.now().epochSecond.toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val signer = Signature.getInstance("SHA256withECDSA"); signer.initSign(DeviceIdentity(applicationContext).privateKey())
        signer.update("$timestamp\n$eventId\n${binding.channelId}\n$digest".toByteArray())
        val signature = Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
        val connection = URL("${binding.url}/api/v1/payment-monitor/$action").openConnection() as HttpURLConnection
        connection.requestMethod = "POST"; connection.doOutput = true; connection.connectTimeout = 10_000; connection.readTimeout = 10_000
        connection.setRequestProperty("Content-Type", "application/json"); connection.setRequestProperty("X-Monitor-Device", binding.device)
        connection.setRequestProperty("X-Monitor-Timestamp", timestamp); connection.setRequestProperty("X-Monitor-Signature", signature)
        connection.outputStream.use { it.write(body) }
        val code = connection.responseCode
        val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        connection.disconnect()
        val matched = runCatching { JSONObject(text).let { root -> (root.optJSONObject("data") ?: root).optBoolean("matched", code == 200) } }.getOrDefault(code == 200)
        return SiteResponse(code, matched)
    }
}
