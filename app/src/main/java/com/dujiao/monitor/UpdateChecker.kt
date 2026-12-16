package com.dujiao.monitor

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 检查更新：版本清单放在仓库根目录的 update.json，安装包放在 GitHub Release 附件。
 *
 * 清单格式：
 * {
 *   "versionCode": 28,
 *   "versionName": "1.2.24",
 *   "notes": "一句话说明改了什么",
 *   "apkUrl": "https://github.com/xxx/releases/download/v1.2.24/monitor-v1.2.24.apk"
 * }
 *
 * 这里只负责「读清单 / 下载 / 交给系统安装器」三件事，界面上怎么显示由 MainActivity 决定。
 * 没有任何后台自动检查，只有用户点按钮才会联网。
 */
object UpdateChecker {
    // 国内手机直连 raw.githubusercontent.com 基本不通，所以清单和安装包都走自己的静态站点。
    // GitHub 上的同名文件只是备份，不作为下载源。
    private const val MANIFEST_URL = "https://xz.ip520.top/windows/AQ-APK/update.json"
    private const val APK_FILE_NAME = "monitor-update.apk"

    data class Info(val versionCode: Int, val versionName: String, val notes: String, val apkUrl: String)

    /** 读清单是网络操作，调用方需要放在子线程。返回 null 表示清单有问题。 */
    fun fetchManifest(): Info? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(MANIFEST_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (connection.responseCode !in 200..299) return null
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            val code = json.optInt("versionCode", 0)
            val url = json.optString("apkUrl").trim()
            if (code <= 0 || url.isBlank()) return null
            Info(code, json.optString("versionName").trim().ifBlank { "未知版本" }, json.optString("notes").trim(), url)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    fun currentVersionCode(context: Context): Int {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull() ?: return 0
        @Suppress("DEPRECATION")
        return info.versionCode
    }

    fun currentVersionName(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

    /**
     * 用系统 DownloadManager 下载：断网会自己重试，退出 APP 也能继续，比手写 socket 稳。
     * onStatus 会在主线程回调一句话进度，交给界面直接显示。
     */
    fun download(
        context: Context,
        info: Info,
        handler: Handler,
        onStatus: (String) -> Unit,
        onReadyToInstall: (File) -> Unit,
    ) {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val target = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
        if (target.exists()) target.delete()

        val request = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
            setTitle("SQ收款监听 ${info.versionName}")
            setDescription("正在下载更新")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, APK_FILE_NAME)
            setMimeType("application/vnd.android.package-archive")
            // GitHub 的下载重定向到 objects.githubusercontent.com，必须放行。
            addRequestHeader("Accept", "application/octet-stream")
        }

        val downloadId = try {
            manager.enqueue(request)
        } catch (error: Exception) {
            handler.post { onStatus("下载失败：${error.message ?: "无法开始下载"}") }
            return
        }
        handler.post { onStatus("正在下载 ${info.versionName}…") }

        val executor = Executors.newSingleThreadExecutor()
        var lastPercent = -1
        val query = DownloadManager.Query().setFilterById(downloadId)
        var done = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != downloadId) return
                done = true
                runCatching { context.unregisterReceiver(this) }
                executor.shutdown()
                var status = DownloadManager.STATUS_SUCCESSFUL
                var reason = ""
                runCatching { manager.query(query) }.getOrNull()?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)).toString()
                    }
                }
                if (status == DownloadManager.STATUS_SUCCESSFUL && target.exists()) {
                    handler.post { onStatus("下载完成，正在打开安装界面…") }
                    handler.post { onReadyToInstall(target) }
                } else {
                    handler.post { onStatus("下载失败（状态 $status / 原因 $reason），请稍后重试") }
                }
            }
        }

        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }

        // 进度轮询：只用于让按钮上的文字走动，状态判定交给上面的完成广播。
        executor.execute {
            while (!done) {
                val progress = runCatching {
                    manager.query(query).use { cursor ->
                        if (cursor != null && cursor.moveToFirst()) {
                            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                            val downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            if (total > 0) (downloaded * 100 / total).toInt() else -1
                        } else -1
                    }
                }.getOrDefault(-1)
                if (progress in 0..100 && progress != lastPercent) {
                    lastPercent = progress
                    handler.post { onStatus("正在下载 ${info.versionName}…$progress%") }
                }
                runCatching { Thread.sleep(800) }
            }
        }
    }

    /** 把下载好的 APK 交给系统安装器；没有「安装未知应用」权限时先引导去开。 */
    fun install(context: Context, apk: File): String? {
        if (!apk.exists()) return "安装包已丢失，请重新下载"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return "已打开「安装未知应用」设置，请允许SQ收款监听后再点一次更新"
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
            null
        } catch (error: Exception) {
            "无法打开安装界面：${error.message ?: "未知错误"}"
        }
    }
}
