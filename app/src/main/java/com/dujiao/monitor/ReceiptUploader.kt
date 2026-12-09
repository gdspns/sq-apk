package com.dujiao.monitor

import android.content.Context
import android.util.Base64
import androidx.work.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.Signature
import java.time.Instant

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
        val base = prefs.getString("${platform}_url", if (platform == "alipay") prefs.getString("url", "") else "") ?: return Result.failure()
        val device = prefs.getString("${platform}_device", if (platform == "alipay") prefs.getString("device", "") else "") ?: return Result.failure()
        val channelId = prefs.getLong("${platform}_channel_id", if (platform == "alipay") prefs.getLong("channel_id", 0) else 0)
        if (!base.startsWith("https://") || device.isBlank() || channelId <= 0 || occurredAt <= 0) return Result.failure()
        val body = JSONObject().put("platform", platform).put("event_id", eventId).put("channel_id", channelId).put("amount", amount).put("occurred_at", Instant.ofEpochMilli(occurredAt).toString()).toString().toByteArray()
        val timestamp = Instant.now().epochSecond.toString(); val digest = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val signer = Signature.getInstance("SHA256withECDSA"); signer.initSign(DeviceIdentity(applicationContext).privateKey()); signer.update("$timestamp\n$eventId\n$channelId\n$digest".toByteArray())
        val signature = Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
        return try {
            val connection = URL("$base/api/v1/payment-monitor/receipts").openConnection() as HttpURLConnection
            connection.requestMethod = "POST"; connection.doOutput = true; connection.connectTimeout = 10_000; connection.readTimeout = 10_000
            connection.setRequestProperty("Content-Type", "application/json"); connection.setRequestProperty("X-Monitor-Device", device); connection.setRequestProperty("X-Monitor-Timestamp", timestamp); connection.setRequestProperty("X-Monitor-Signature", signature)
            connection.outputStream.use { it.write(body) }; val responseCode = connection.responseCode; connection.disconnect()
            when { responseCode in 200..299 -> Result.success(); responseCode >= 500 -> Result.retry(); else -> Result.failure() }
        } catch (_: Exception) { Result.retry() }
    }
}
