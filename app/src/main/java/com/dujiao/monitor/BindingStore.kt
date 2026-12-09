package com.dujiao.monitor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SiteBinding(
    val url: String,
    val registrationCode: String,
    val device: String,
    val channelId: Long,
    val keywords: String = "",
)

object BindingStore {
    fun load(context: Context, platform: String): MutableList<SiteBinding> {
        val prefs = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
        val key = "${platform}_bindings"
        val stored = prefs.getString(key, null)
        if (stored != null) return decode(stored)

        // Upgrade both the original single binding and v1.1 platform-prefixed binding.
        val prefix = "${platform}_"
        val channelId = prefs.getLong(prefix + "channel_id", if (platform == "alipay") prefs.getLong("channel_id", 0) else 0)
        val migrated = mutableListOf<SiteBinding>()
        if (channelId > 0) {
            migrated += SiteBinding(
                prefs.getString(prefix + "url", if (platform == "alipay") prefs.getString("url", "") else "").orEmpty(),
                prefs.getString(prefix + "registration_code", if (platform == "alipay") prefs.getString("registration_code", "") else "").orEmpty(),
                prefs.getString(prefix + "device", if (platform == "alipay") prefs.getString("device", "") else "").orEmpty(),
                channelId,
                defaultKeywords(platform),
            )
        }
        save(context, platform, migrated)
        return migrated
    }

    fun save(context: Context, platform: String, bindings: List<SiteBinding>) {
        val array = JSONArray()
        bindings.forEach { binding ->
            array.put(JSONObject().put("url", binding.url).put("registration_code", binding.registrationCode)
                .put("device", binding.device).put("channel_id", binding.channelId).put("keywords", binding.keywords))
        }
        context.getSharedPreferences("monitor", Context.MODE_PRIVATE).edit().putString("${platform}_bindings", array.toString()).apply()
    }

    fun defaultKeywords(platform: String): String = if (platform == "wechat")
        "微信支付收款,微信收款助手,收款到账,成功收款"
    else "支付宝到账,收款到账,成功收款,你有一笔"

    private fun decode(raw: String): MutableList<SiteBinding> = runCatching {
        val array = JSONArray(raw)
        MutableList(array.length()) { index ->
            val item = array.getJSONObject(index)
            SiteBinding(item.optString("url"), item.optString("registration_code"), item.optString("device"),
                item.optLong("channel_id"), item.optString("keywords"))
        }.filter { it.url.startsWith("https://") && it.channelId > 0 }.toMutableList()
    }.getOrDefault(mutableListOf())
}
