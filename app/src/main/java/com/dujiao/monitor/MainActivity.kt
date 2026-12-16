package com.dujiao.monitor

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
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
    private lateinit var diagnostics: TextView
    private lateinit var bind: Button
    private lateinit var bindingList: LinearLayout
    private lateinit var bindingForm: View
    private lateinit var licenseStatus: TextView
    private lateinit var licenseActivate: Button
    private var platform = "alipay"
    private var editingIndex = -1
    // 检查更新：null 表示还没查过，查到结果后按钮上直接显示最新版本号
    private var updateButton: Button? = null
    private var latestInfo: UpdateChecker.Info? = null
    private var updateBusy = false
    // 新增：常驻通知开关按钮
    private var keepAliveButton: Button? = null
    private val requestPostNotificationsCode = 2107
    private var pendingKeepAliveStart = false
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshStatus = object : Runnable {
        override fun run() {
            if (::status.isInitialized) renderStatus(BindingStore.load(this@MainActivity, platform))
            refreshHandler.postDelayed(this, 2_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); setContentView(R.layout.activity_main)
        val versionName = packageManager.getPackageInfo(packageName, 0).versionName
        supportActionBar?.title = "SQ收款监听 v$versionName"
        prefs = getSharedPreferences("monitor", MODE_PRIVATE)
        url = findViewById(R.id.serverUrl); code = findViewById(R.id.registrationCode)
        status = findViewById(R.id.status); monitorHealth = findViewById(R.id.monitorHealth); diagnostics = findViewById(R.id.diagnostics)
        // Long-press copies the full diagnostic block (including the raw notification
        // fields and the recent notice list that the panel no longer displays).
        diagnostics.setOnLongClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SQ收款监听诊断", "${diagnostics.text}\n\n${diagnosticsDetail()}"))
            Toast.makeText(this, "诊断信息已复制", Toast.LENGTH_SHORT).show()
            true
        }
        bind = findViewById(R.id.bind); bindingList = findViewById(R.id.bindingList); bindingForm = findViewById(R.id.bindingForm)
        findViewById<RadioGroup>(R.id.platformTabs).setOnCheckedChangeListener { _, id ->
            saveDraftIfVisible()
            platform = if (id == R.id.tabWechat) "wechat" else "alipay"; editingIndex = -1; loadPlatform()
        }
        findViewById<Button>(R.id.addSite).setOnClickListener { clearDraft(); showBindingForm(null, -1) }
        findViewById<Button>(R.id.rebind).apply { text = "取消"; setOnClickListener { bindingForm.visibility = View.GONE; editingIndex = -1 } }
        bind.setOnClickListener { bindCurrentSite() }
        findViewById<Button>(R.id.permission).setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        findViewById<Button>(R.id.accessibility).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            catch (_: Exception) { Toast.makeText(this, "请到系统设置里手动开启无障碍服务", Toast.LENGTH_LONG).show() }
        }
        findViewById<Button>(R.id.battery).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        // 新增：常驻通知开关（纯保活，不参与通知解析/上报）
        keepAliveButton = findViewById(R.id.keepAlive)
        updateKeepAliveButtonText()
        keepAliveButton?.setOnClickListener { toggleKeepAlive() }
        // 新增：打开应用详情页，供用户在国产 ROM 里手动开「自启动」
        findViewById<Button>(R.id.autostart).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                Toast.makeText(this, "请到系统设置 → 应用 → SQ收款监听 → 自启动 手动开启", Toast.LENGTH_LONG).show()
            }
        }
        licenseStatus = findViewById(R.id.licenseStatus); licenseActivate = findViewById(R.id.licenseActivate)
        licenseActivate.setOnClickListener { activateLicense() }
        renderLicenseStatus()
        scheduleMonitorSelfCheck(); loadPlatform()
        setupUpdateButton()
    }

    // ---------- 新增：常驻通知（前台服务）与开机自启引导 ----------
    private fun keepAliveEnabled() = prefs.getBoolean("keepalive_enabled", false)

    private fun updateKeepAliveButtonText() {
        val button = keepAliveButton ?: return
        button.text = if (KeepAliveService.isRunning(this)) "关闭常驻通知（运行中）" else "开启常驻通知（保活）"
    }

    private fun toggleKeepAlive() {
        if (keepAliveEnabled()) {
            prefs.edit().putBoolean("keepalive_enabled", false).apply()
            KeepAliveService.stop(this)
            updateKeepAliveButtonText()
            Toast.makeText(this, "已关闭常驻通知，监听仍可工作但更易被系统回收", Toast.LENGTH_LONG).show()
            return
        }
        // Android 13+ 需要通知权限才能显示常驻通知；先申请，拿到结果再启动服务。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingKeepAliveStart = true
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), requestPostNotificationsCode)
            return
        }
        startKeepAliveNow()
    }

    private fun startKeepAliveNow() {
        prefs.edit().putBoolean("keepalive_enabled", true).apply()
        try {
            KeepAliveService.start(this)
            Toast.makeText(this, "常驻通知已开启，通知栏会保留一条提示", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            // 个别 ROM 即使豁免也可能拒绝；失败就回退开关，绝不影响监听主流程。
            prefs.edit().putBoolean("keepalive_enabled", false).apply()
            Toast.makeText(this, "本机型拒绝常驻通知：${e.message ?: "未知原因"}，监听功能不受影响", Toast.LENGTH_LONG).show()
        }
        updateKeepAliveButtonText()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != requestPostNotificationsCode) return
        pendingKeepAliveStart = false
        // 用户拒绝也照常启动服务：没通知权限时前台服务仍能在任务管理器里保活，
        // 只是通知栏可能不显示常驻提示；不阻断监听。
        startKeepAliveNow()
        if (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "未授予通知权限：通知栏可能看不到常驻提示，但保活仍生效", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- 检查更新（只新增，不碰监听与绑定逻辑） ----------
    private fun setupUpdateButton() {
        val button = findViewById<Button>(R.id.checkUpdate)
        updateButton = button
        val current = packageManager.getPackageInfo(packageName, 0).versionName
        button.text = "检查更新（当前 v$current）"
        button.setOnClickListener { onUpdateClicked() }
    }

    private fun onUpdateClicked() {
        if (updateBusy) return
        val button = updateButton ?: return
        val info = latestInfo
        // 已经查到新版本：第二次点击就直接下载
        if (info != null && info.versionCode > UpdateChecker.currentVersionCode(this)) {
            startUpdateDownload(info)
            return
        }
        updateBusy = true
        button.isEnabled = false
        button.text = "正在检查更新…"
        thread {
            val remote = UpdateChecker.fetchManifest()
            runOnUiThread {
                updateBusy = false
                button.isEnabled = true
                val current = UpdateChecker.currentVersionCode(this)
                val currentName = UpdateChecker.currentVersionName(this)
                when {
                    remote == null -> {
                        button.text = "检查更新（当前 v$currentName）"
                        Toast.makeText(this, "检查更新失败：网络不通或版本清单读取失败，请稍后再试", Toast.LENGTH_LONG).show()
                    }
                    remote.versionCode > current -> {
                        latestInfo = remote
                        button.text = "发现新版本 v${remote.versionName}，点此更新"
                        AlertDialog.Builder(this)
                            .setTitle("发现新版本 v${remote.versionName}")
                            .setMessage((if (remote.notes.isBlank()) "本次为常规更新。" else remote.notes) +
                                "\n\n下载完成后会弹出系统安装界面，确认安装即可覆盖当前版本，绑定关系与设置都会保留。")
                            .setPositiveButton("立即下载") { _, _ -> startUpdateDownload(remote) }
                            .setNegativeButton("以后再说", null)
                            .show()
                    }
                    else -> {
                        latestInfo = remote
                        button.text = "已是最新版本 v$currentName"
                        Toast.makeText(this, "当前已是最新版本 v$currentName", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun startUpdateDownload(info: UpdateChecker.Info) {
        if (updateBusy) return
        updateBusy = true
        val button = updateButton ?: return
        button.isEnabled = false
        button.text = "正在下载 v${info.versionName}…"
        val handler = Handler(Looper.getMainLooper())
        UpdateChecker.download(
            this, info, handler,
            onStatus = { text -> button.text = text },
            onReadyToInstall = { apk ->
                updateBusy = false
                button.isEnabled = true
                button.text = "发现新版本 v${info.versionName}，点此更新"
                val problem = UpdateChecker.install(this, apk)
                if (problem != null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            },
        )
    }

    private fun activateLicense() {
        val input = EditText(this)
        input.hint = "授权码 DUJIAO-XXXX-XXXX-XXXX-XXXX"
        AlertDialog.Builder(this)
            .setTitle("激活授权")
            .setMessage("输入授权码激活后，到账回调才会工作；未授权时回调会被拦截。")
            .setView(input)
            .setPositiveButton("激活") { _, _ ->
                val key = input.text.toString().trim()
                if (key.isBlank()) { Toast.makeText(this, "授权码不能为空", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                thread {
                    try {
                        LicenseManager.activate(this, key)
                        runOnUiThread { renderLicenseStatus(); Toast.makeText(this, "授权激活成功", Toast.LENGTH_LONG).show() }
                    } catch (e: LicenseManager.ActivationException) {
                        runOnUiThread { Toast.makeText(this, e.message ?: "激活失败", Toast.LENGTH_LONG).show() }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderLicenseStatus() {
        if (!::licenseStatus.isInitialized) return
        val c = LicenseManager.config(this)
        licenseStatus.text = when (LicenseManager.displayStatus(this)) {
            LicenseManager.DisplayStatus.NotActivated -> "授权：未激活（未授权时到账回调会被拦截）"
            LicenseManager.DisplayStatus.Active -> "授权：已激活 · ${c?.siteUrl} · 渠道 ${c?.channelId} · 到期 ${formatExpiry(c?.expiresAt ?: 0L)}"
            LicenseManager.DisplayStatus.Revoked -> "授权：授权码已被吊销，到账回调已拦截，请联系提供方"
            LicenseManager.DisplayStatus.Expired -> "授权：授权已到期，到账回调已拦截，请续费后重新激活"
            LicenseManager.DisplayStatus.Offline -> "授权：离线超时/连接失败，到账回调暂按宽限处理，请联网后重新激活"
        }
    }

    private fun bindCurrentSite() {
        val base = url.text.toString().trim().trimEnd('/'); val registrationCode = code.text.toString().trim()
        if (!base.startsWith("https://") || registrationCode.isBlank()) { status.text = "网站必须使用 HTTPS，设备绑定码不能为空。"; return }
        val licensedSite = LicenseManager.config(this)?.siteUrl?.trimEnd('/')
        if (licensedSite != null && !base.equals(licensedSite, ignoreCase = true)) {
            status.text = "绑定失败：当前授权只允许绑定 $licensedSite，如需更换网站请先重新激活授权。"
            return
        }
        bind.isEnabled = false; bind.text = "正在绑定${platformName()}网站……"; status.text = bind.text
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
                connection.disconnect(); if (responseCode !in 200..299) error("绑定失败（HTTP $responseCode），请重新生成设备绑定码。")
                val payload = JSONObject(responseText).let { it.optJSONObject("data") ?: it }
                val channelId = payload.optLong("channel_id"); if (channelId <= 0) error("服务器未返回支付渠道编号。")
                val keywords = payload.optString("notification_keywords").ifBlank {
                    payload.optString(if (platform == "wechat") "notification_keywords_wechat" else "notification_keywords_alipay")
                }.ifBlank { BindingStore.defaultKeywords(platform) }
                val bindings = BindingStore.load(this, platform)
                val item = SiteBinding(base, registrationCode, identity.deviceId(), channelId, keywords)
                val existing = bindings.indexOfFirst { it.url.equals(base, true) && it.channelId == channelId }
                when {
                    editingIndex in bindings.indices -> bindings[editingIndex] = item
                    existing >= 0 -> bindings[existing] = item
                    else -> bindings += item
                }
                BindingStore.save(this, platform, bindings)
                clearDraft()
                runOnUiThread {
                    bindingForm.visibility = View.GONE; editingIndex = -1; loadPlatform()
                    status.text = "$base ${platformName()}绑定成功。"
                    Toast.makeText(this, "${platformName()}网站绑定成功", Toast.LENGTH_LONG).show()
                    AlertDialog.Builder(this).setTitle("绑定成功")
                        .setMessage("${platformName()}网站：$base\n渠道编号：$channelId\n\n已开始监听该网站的到账通知。")
                        .setPositiveButton("知道了", null).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    val message = (e.message ?: "绑定失败，请检查网络和设备绑定码。") +
                        "\n\n注意：支付宝和微信不能重复使用同一个已使用的绑定码，请在网站后台重新生成。"
                    status.text = message
                    AlertDialog.Builder(this).setTitle("绑定失败").setMessage(message).setPositiveButton("知道了", null).show()
                }
            } finally {
                runOnUiThread {
                    bind.isEnabled = true
                    bind.text = if (editingIndex >= 0) "使用新绑定码重新绑定" else "绑定${platformName()}网站"
                }
            }
        }
    }

    private fun loadPlatform() {
        val bindings = BindingStore.load(this, platform)
        bindingList.removeAllViews()
        bindings.forEachIndexed { index, item -> bindingList.addView(bindingCard(item, index)) }
        val hasDraft = !prefs.getString("${platform}_draft_url", "").isNullOrBlank() || !prefs.getString("${platform}_draft_code", "").isNullOrBlank()
        if (bindings.isEmpty() || hasDraft) showBindingForm(null, -1) else if (editingIndex < 0) bindingForm.visibility = View.GONE
        renderStatus(bindings)
    }

    private fun bindingCard(item: SiteBinding, index: Int): View {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(0xffeef6ff.toInt()) }
        card.addView(TextView(this).apply { text = "${item.url}\n渠道编号：${item.channelId}\n设备绑定码：${item.registrationCode}\n状态：绑定成功"; textSize = 15f })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Button(this).apply { text = "重新绑定"; setOnClickListener { showBindingForm(item, index) } }, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.addView(Button(this).apply { text = "删除"; setOnClickListener { confirmDelete(index) } }, LinearLayout.LayoutParams(0, dp(48), 1f))
        card.addView(actions); card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        return card
    }

    private fun showBindingForm(item: SiteBinding?, index: Int) {
        editingIndex = index; bindingForm.visibility = View.VISIBLE
        val prefilled = prefs.getString("${platform}_draft_url", "").orEmpty()
        url.setText(item?.url ?: prefilled.ifBlank { LicenseManager.config(this)?.siteUrl.orEmpty() })
        code.setText(item?.registrationCode ?: prefs.getString("${platform}_draft_code", "").orEmpty())
        url.isEnabled = true; code.isEnabled = true; bind.isEnabled = true
        bind.text = if (item == null) "绑定${platformName()}网站" else "使用新绑定码重新绑定"
        status.text = if (item == null) "请填写网站地址和${platformName()}渠道的设备绑定码。" else "更换手机或重新绑定时，请在网站后台生成新绑定码并替换下方旧码。"
    }

    private fun confirmDelete(index: Int) {
        AlertDialog.Builder(this).setTitle("删除网站绑定").setMessage("删除后该网站将不再收到到账回调。")
            .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                val bindings = BindingStore.load(this, platform); if (index in bindings.indices) bindings.removeAt(index)
                BindingStore.save(this, platform, bindings); editingIndex = -1; loadPlatform()
            }.show()
    }

    override fun onResume() {
        super.onResume()
        if (isNotificationListenerEnabled()) NotificationListenerService.requestRebind(ComponentName(this, AlipayNotificationService::class.java))
        // 新增：开机自启/常驻状态可能在系统设置页里变化，返回时刷新按钮文字
        updateKeepAliveButtonText()
        if (::status.isInitialized) renderStatus(BindingStore.load(this, platform))
        if (::licenseStatus.isInitialized) {
            renderLicenseStatus()
            // 联网同步一次（吊销/到期即时反映到界面），回调仍在子线程
            thread { LicenseManager.refreshRemote(this); if (!isFinishing) runOnUiThread { renderLicenseStatus() } }
        }
        refreshHandler.removeCallbacks(refreshStatus); refreshHandler.post(refreshStatus)
    }

    override fun onPause() {
        saveDraftIfVisible()
        refreshHandler.removeCallbacks(refreshStatus)
        super.onPause()
    }

    private fun renderStatus(bindings: List<SiteBinding>) {
        val listener = isNotificationListenerEnabled(); val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (bindingForm.visibility != View.VISIBLE) status.text = when {
            bindings.isEmpty() -> "${platformName()}尚未添加网站。"
            !listener -> "已绑定 ${bindings.size} 个网站，但尚未开启通知使用权。"
            !power.isIgnoringBatteryOptimizations(packageName) -> "已绑定 ${bindings.size} 个网站。请关闭电池优化并允许后台运行。"
            else -> "${platformName()}正在监听，已绑定 ${bindings.size} 个网站。"
        }
        val connectedAt = prefs.getLong("listener_connected_at", 0); val checkedAt = prefs.getLong("last_self_check", 0)
        val serviceState = if (listener && connectedAt > 0) "已连接" else if (listener) "正在连接" else "未连接"
        val platformState = when {
            bindings.isEmpty() -> "未添加监控网站"
            !listener -> "系统通知权限未开启"
            else -> "正在监听 ${bindings.size} 个网站"
        }
        val keepAliveState = if (KeepAliveService.isRunning(this)) "已开启（常驻通知）" else "未开启"
        monitorHealth.text = "系统通知监听服务（支付宝/微信共用）：$serviceState\n无障碍兜底（支付宝自定义通知需要）：${if (isAccessibilityEnabled()) "已开启" else "未开启"}\n${platformName()}监控状态：$platformState\n常驻保活：$keepAliveState\n开机自启：国产手机请在系统设置中允许（见下方按钮说明）\n最近连接：${formatTime(connectedAt)}\n最近自检：${formatTime(checkedAt)}"
        val anyCount = prefs.getInt("all_notification_count", 0)
        val anyAt = prefs.getLong("all_last_notification_at", 0)
        val platformCount = prefs.getInt("${platform}_notification_count", 0)
        val platformAt = prefs.getLong("${platform}_last_notification_at", 0)
        val platformError = prefs.getString("${platform}_last_error", "").orEmpty()
        diagnostics.text = buildString {
            if (!listener) appendLine("⚠ 通知使用权未开启：请点上方“通知使用权”，勾选“SQ收款监听”后再试")
            appendLine("系统收到的通知：累计 $anyCount 条，最近 ${formatTime(anyAt)}")
            appendLine("${platformName()}通知：累计 $platformCount 条，最近 ${formatTime(platformAt)}（来源：${prefs.getString("${platform}_last_source", "无")}）")
            appendLine("通知内容：${prefs.getString("${platform}_last_notification_preview", "暂无")}")
            appendLine("${platformName()}解析结果：${prefs.getString("${platform}_last_parse_result", "暂无金额解析记录")}")
            val ignored = prefs.getString("${platform}_last_ignored_notice", "").orEmpty()
            if (ignored.isNotBlank()) appendLine("最近忽略的通知：$ignored")
            val callbacks = prefs.getString("${platform}_recent_callbacks", "").orEmpty()
            if (callbacks.isNotBlank()) {
                appendLine("${platformName()}最近回调（新→旧）：")
                callbacks.split('\n').filter { it.isNotBlank() }.takeLast(3).reversed().forEach { appendLine("  ${it.take(120)}") }
            } else {
                appendLine("${platformName()}最近回调：${prefs.getString("${platform}_last_callback_result", "暂无")}")
            }
            val shippedAt = prefs.getLong("${platform}_last_shipped_at", 0L)
            if (shippedAt > 0) appendLine("${platformName()}最近发货：¥${prefs.getString("${platform}_last_shipped_amount", "?")} ${formatTime(shippedAt)}（${prefs.getString("${platform}_last_shipped_site", "")}）")
            if (platformError.isNotBlank()) appendLine("最近错误：$platformError")
            if (platformCount > 0 && ignored.contains("系统未提供")) {
                appendLine("⚠ 通知里没有文字：多为语音助手代播顶掉了原始通知，见上方黄色提示")
            }
        }
    }

    /**
     * The raw extras dump and the notice list are only useful while diagnosing, so they
     * stay out of the panel and ride along in the long-press copy instead.
     */
    private fun diagnosticsDetail(): String = buildString {
        val otherPackage = prefs.getString("other_last_package", "").orEmpty()
        val recentTexts = prefs.getString("${platform}_recent_texts", "").orEmpty()
        val extrasDump = prefs.getString("${platform}_last_extras_dump", "").orEmpty()
        appendLine("──────────")
        appendLine("诊断详情（仅长按复制时提供）")
        if (otherPackage.isNotBlank()) appendLine("最近其他应用通知来源：$otherPackage")
        if (recentTexts.isNotBlank()) {
            appendLine("最近${platformName()}通知（新→旧）：")
            recentTexts.split('\n').filter { it.isNotBlank() }.reversed().forEach { appendLine("  $it") }
        }
        if (extrasDump.isNotBlank()) {
            appendLine("${platformName()}通知原始字段：")
            append(extrasDump)
        }
    }

    private fun saveDraftIfVisible() {
        if (::bindingForm.isInitialized && bindingForm.visibility == View.VISIBLE) {
            prefs.edit().putString("${platform}_draft_url", url.text.toString())
                .putString("${platform}_draft_code", code.text.toString()).apply()
        }
    }

    private fun clearDraft() {
        prefs.edit().remove("${platform}_draft_url").remove("${platform}_draft_code").apply()
    }

    private fun platformName() = if (platform == "wechat") "微信" else "支付宝"
    private fun isNotificationListenerEnabled() = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun isAccessibilityEnabled(): Boolean {
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo?.serviceInfo?.packageName == packageName }
    }
    private fun scheduleMonitorSelfCheck() = WorkManager.getInstance(this).enqueueUniquePeriodicWork(
        "monitor-self-check", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<MonitorSelfCheckWorker>(15, TimeUnit.MINUTES).build())
    private fun formatExpiry(value: Long) = if (value <= 0) "永久" else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(value))
    private fun formatTime(value: Long) = if (value <= 0) "暂无" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(value))
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
