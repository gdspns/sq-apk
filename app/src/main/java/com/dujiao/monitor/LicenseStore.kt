package com.dujiao.monitor

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** 授权服务器下发给这台设备的配置，覆盖用户手填的商城地址/渠道号。 */
data class LicenseConfig(val siteUrl: String, val channelId: Long, val expiresAt: Long)

/** 本地缓存的授权状态。 */
data class LicenseState(
    val appToken: String,
    val siteUrl: String,
    val channelId: Long,
    val expiresAt: Long,
    val activatedAt: Long,
    val lastSeenAt: Long,
) {
    fun toConfig(): LicenseConfig = LicenseConfig(siteUrl, channelId, expiresAt)
}

/**
 * 授权状态的本地持久化：SharedPreferences 存 JSON，再用 Android KeyStore 里的 HMAC 键签名。
 * 目的：防「直接改 SQLite/SharedPreferences 里的商城地址、渠道号、票据」这类最简单篡改。
 * 注意这只是抬门槛，Root + Frida 仍可绕过，真正兜底是授权服务器吊销。
 */
object LicenseStore {
    private const val PREFS = "license"
    private const val KEY_STATE = "state"
    private const val KEY_STATUS = "server_status"
    private const val KEY_ALIAS = "dujiao_license_hmac"

    /** 记录服务器最近一次判定（"revoked"/"expired"），用于界面区分"未激活"与"已吊销/已到期"。 */
    fun markStatus(context: Context, status: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STATUS, status).apply()
    }

    fun readStatus(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATUS, null)

    fun clearStatus(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_STATUS).apply()
    }

    fun load(context: Context): LicenseState? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATE, null) ?: return null
        val sep = raw.lastIndexOf(':')
        if (sep <= 0) return null
        val payload = raw.substring(0, sep)
        val mac = raw.substring(sep + 1)
        val engine = mac(context) ?: return null
        val expected = engine.doFinal(payload.toByteArray())
        val given = Base64.decode(mac, Base64.NO_WRAP)
        if (!MessageDigest.isEqual(expected, given)) return null // 被篡改，视为未授权
        return decode(payload)
    }

    fun save(context: Context, state: LicenseState) {
        val payload = encode(state)
        val engine = mac(context) ?: return
        val mac = Base64.encodeToString(engine.doFinal(payload.toByteArray()), Base64.NO_WRAP)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STATE, "$payload:$mac").apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_STATE).apply()
    }

    private fun encode(state: LicenseState): String = JSONObject()
        .put("app_token", state.appToken)
        .put("site_url", state.siteUrl)
        .put("channel_id", state.channelId)
        .put("expires_at", state.expiresAt)
        .put("activated_at", state.activatedAt)
        .put("last_seen_at", state.lastSeenAt)
        .toString()

    private fun decode(raw: String): LicenseState? = runCatching {
        val o = JSONObject(raw)
        LicenseState(
            appToken = o.getString("app_token"),
            siteUrl = o.getString("site_url"),
            channelId = o.getLong("channel_id"),
            expiresAt = o.optLong("expires_at", 0L),
            activatedAt = o.optLong("activated_at", 0L),
            lastSeenAt = o.optLong("last_seen_at", 0L),
        )
    }.getOrNull()

    private fun mac(context: Context): Mac? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = KEY_ALIAS
        if (!ks.containsAlias(alias)) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY).build())
            generator.generateKey()
        }
        val key = ks.getKey(alias, null) as SecretKey
        Mac.getInstance("HmacSHA256").apply { init(key) }
    } catch (_: Exception) { null }
}