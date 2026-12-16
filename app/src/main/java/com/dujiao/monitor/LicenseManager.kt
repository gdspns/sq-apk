package com.dujiao.monitor

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.Signature

/**
 * 授权模块（阶段1+2骨架）。
 *
 * 架构：控制面走授权服务器（激活/心跳/吊销），数据面（到账回调）仍直连对方商城。
 * 本模块只负责「激活 → 缓存票据 → 心跳续期 → 本地有效性判定」，不改动 ReceiptUploader 的直连回调。
 *
 * 接入点（TODO，等接入时再改调用方）：
 * 1. 首次进入/绑定前调用 [activate]，成功后 [LicenseStore] 会自动缓存票据与下发配置。
 * 2. 到账回调前用 [isActive] 做本地宽限判定；离线超时则先 [heartbeat] 尝试续期。
 * 3. 对方商城的 URL/渠道号应由 [config] 返回的下发值覆盖，而不是用户手填。
 *
 * 所有联网方法都在当前线程同步执行，调用方放到子线程（本仓库惯例用 `thread {}`）。
 */
object LicenseManager {
    // 授权服务器地址（控制面）。正式构建建议用 BuildConfig 注入。
    private const val LICENSE_SERVER = "https://sq.92fk.top"

    // 离线宽限：72 小时内无网络仍判定为可用，超出需重新心跳续期。
    private const val OFFLINE_GRACE_MS = 72L * 60 * 60 * 1000

    enum class ActivationError { NETWORK, MISSING, INVALID_KEY, REVOKED, EXPIRED, DEVICE_LIMIT, DEVICE_CONFLICT, SERVER, UNEXPECTED }

    class ActivationException(val code: ActivationError, message: String) : Exception(message)

    /** 激活授权。成功返回并持久化 [LicenseState]，失败抛 [ActivationException]。 */
    fun activate(context: Context, licenseKey: String): LicenseState {
        val key = licenseKey.trim()
        if (key.isBlank()) throw ActivationException(ActivationError.MISSING, "授权码不能为空")
        if (LICENSE_SERVER.contains("example.com")) throw ActivationException(ActivationError.MISSING, "授权服务器地址未配置，请修改 LicenseManager.LICENSE_SERVER")

        val identity = DeviceIdentity(context)
        val deviceId = identity.deviceId()
        val timestamp = System.currentTimeMillis() / 1000
        val signature = signDevice(context, timestamp, deviceId)
        val headers = mapOf("X-Monitor-Timestamp" to timestamp.toString(), "X-Monitor-Signature" to signature)
        val body = JSONObject()
            .put("license_key", key)
            .put("device_id", deviceId)
            .put("device_public_key", Base64.encodeToString(identity.publicKey(), Base64.NO_WRAP))
            .toString().toByteArray()

        val (code, text) = post("/v1/activate", token = null, body = body, extraHeaders = headers)
        if (code !in 200..299) throw errorFrom(code, text)

        val data = JSONObject(text)
        val appToken = data.optString("app_token").ifBlank { throw ActivationException(ActivationError.SERVER, "服务器未返回 app_token") }
        val siteUrl = data.optString("site_url").ifBlank { throw ActivationException(ActivationError.SERVER, "服务器未返回 site_url") }
        val channelId = data.optLong("channel_id", 0L).takeIf { it > 0 }
            ?: throw ActivationException(ActivationError.SERVER, "服务器未返回有效 channel_id")
        val expiresAt = data.optLong("expires_at", 0L) * 1000 // 服务器返回 epoch 秒，转毫秒
        val now = System.currentTimeMillis()
        return LicenseState(appToken, siteUrl, channelId, expiresAt, now, now).also { LicenseStore.save(context, it); LicenseStore.clearStatus(context) }
    }

    /** 心跳：续期 + 上报用量 + 吊销检查。失效/吊销返回 false；纯网络/异常保持本地状态且不抛错。 */
    fun heartbeat(context: Context): Boolean = runCatching { heartbeatChecked(context) }.getOrDefault(false)

    private fun heartbeatChecked(context: Context): Boolean {
        val state = LicenseStore.load(context) ?: return false
        val (code, text) = try {
            val deviceId = DeviceIdentity(context).deviceId()
            val timestamp = System.currentTimeMillis() / 1000
            val signature = signDevice(context, timestamp, deviceId)
            val headers = mapOf("X-Monitor-Timestamp" to timestamp.toString(), "X-Monitor-Signature" to signature)
            val body = JSONObject().put("device_id", deviceId).put("callback_count", callbackCount(context)).toString().toByteArray()
            post("/v1/heartbeat", token = state.appToken, body = body, extraHeaders = headers)
        } catch (_: Exception) {
            return false // 网络异常：不动本地状态，交给离线宽限兜底
        }
        return when (code) {
            in 200..299 -> {
                val data = JSONObject(text)
                if (data.optBoolean("revoked", false)) { LicenseStore.clear(context); LicenseStore.markStatus(context, "revoked"); false }
                else { LicenseStore.save(context, state.copy(lastSeenAt = System.currentTimeMillis())); LicenseStore.clearStatus(context); true }
            }
            401 -> { LicenseStore.clear(context); LicenseStore.markStatus(context, "revoked"); false } // 票据失效
            403 -> {
                val err = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                LicenseStore.clear(context)
                LicenseStore.markStatus(context, if (err == "expired") "expired" else "revoked")
                false
            }
            else -> false // 5xx 等：保持本地状态，留给离线宽限
        }
    }

    /** 本地有效性判定：有缓存、未超过授权到期、且在离线宽限期内。 */
    fun isActive(context: Context): Boolean {
        val state = LicenseStore.load(context) ?: return false
        if (state.expiresAt > 0 && System.currentTimeMillis() > state.expiresAt) return false
        return System.currentTimeMillis() - state.lastSeenAt < OFFLINE_GRACE_MS
    }

    enum class DisplayStatus { NotActivated, Active, Revoked, Expired, Offline }

    /** 综合本地缓存 + 最近一次服务器判定的显示状态，用于首页授权状态栏。 */
    fun displayStatus(context: Context): DisplayStatus {
        val state = LicenseStore.load(context)
        if (state == null) {
            return when (LicenseStore.readStatus(context)) {
                "revoked" -> DisplayStatus.Revoked
                "expired" -> DisplayStatus.Expired
                else -> DisplayStatus.NotActivated
            }
        }
        if (state.expiresAt > 0 && System.currentTimeMillis() > state.expiresAt) return DisplayStatus.Expired
        return if (System.currentTimeMillis() - state.lastSeenAt < OFFLINE_GRACE_MS) DisplayStatus.Active else DisplayStatus.Offline
    }

    /** 子线程调用：联网同步一次心跳，再返回最新显示状态（吊销后界面即时变为「已被吊销」）。 */
    fun refreshRemote(context: Context): DisplayStatus {
        if (LicenseStore.load(context) != null) runCatching { heartbeat(context) }
        return displayStatus(context)
    }

    /** 授权服务器下发的商城配置；未激活返回 null。 */
    fun config(context: Context): LicenseConfig? = LicenseStore.load(context)?.toConfig()

    private fun callbackCount(context: Context): Int {
        val p = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
        return p.getInt("alipay_notification_count", 0) + p.getInt("wechat_notification_count", 0)
    }

    private fun errorFrom(code: Int, text: String): ActivationException {
        val serverError = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
        return when (code) {
            401 -> ActivationException(ActivationError.INVALID_KEY, "授权码无效")
            403 -> if (serverError == "expired") ActivationException(ActivationError.EXPIRED, "授权已到期")
                   else ActivationException(ActivationError.REVOKED, "授权已被吊销")
            409 -> if (serverError == "device_conflict") ActivationException(ActivationError.DEVICE_CONFLICT, "该设备已绑定其他授权")
                   else ActivationException(ActivationError.DEVICE_LIMIT, "授权设备数已用满")
            else -> ActivationException(ActivationError.SERVER, "激活失败（HTTP $code）")
        }
    }

    /** 用设备私钥签名（复用与到账回调一致的 SHA256withECDSA），防伪造 + 配合时间戳防重放。 */
    private fun signDevice(context: Context, timestampSeconds: Long, deviceId: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(DeviceIdentity(context).privateKey())
        signer.update("$timestampSeconds\n$deviceId".toByteArray())
        return Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
    }

    private fun post(path: String, token: String?, body: ByteArray, extraHeaders: Map<String, String> = emptyMap()): Pair<Int, String> {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(LICENSE_SERVER + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Content-Type", "application/json")
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } catch (_: Exception) {
            throw ActivationException(ActivationError.NETWORK, "网络异常，请稍后重试")
        } finally {
            runCatching { connection?.disconnect() }
        }
    }
}