package com.lizongying.mytv0

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.fragment.app.FragmentActivity
import com.lizongying.mytv0.Utils.getUrls
import com.lizongying.mytv0.data.Global.gson
import com.lizongying.mytv0.data.ReleaseResponse
import com.lizongying.mytv0.requests.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream


class UpdateManager(
    private var context: Context,
    private var versionCode: Long
) :
    ConfirmationFragment.ConfirmationListener {

    var release: ReleaseResponse? = null

    private suspend fun getRelease(): ReleaseResponse? {
        val urls = getUrls(VERSION_URL)

        for (u in urls) {
            Log.i(TAG, "request $u")
            val result = withContext(Dispatchers.IO) {
                try {
                    val request = okhttp3.Request.Builder().url(u).build()
                    val response = HttpClient.okHttpClient.newCall(request).execute()

                    if (response.isSuccessful) {
                        response.bodyAlias()?.let {
                            return@withContext gson.fromJson(
                                it.string(),
                                ReleaseResponse::class.java
                            )
                        }
                    } else {
                        Log.e(TAG, "getRelease $u ${response.codeAlias()}")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "getRelease $u error")
                }
                null
            }
            if (result != null) return result
        }

        return null
    }

    fun checkAndUpdate() {
        Log.i(TAG, "checkAndUpdate")
        CoroutineScope(Dispatchers.Main).launch {
            var text = "版本获取失败"
            var update = false
            try {
                release = getRelease()
                Log.i(TAG, "versionCode $versionCode ${release?.version_code}")
                if (release?.version_code != null) {
                    if (release?.version_code!! > versionCode) {
                        text = "最新版本：${release?.version_name}"
                        update = true
                    } else {
                        text = "已是最新版本，不需要更新"
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error occurred: ${e.message}", e)
            }
            updateUI(text, update)
        }
    }

    private fun updateUI(text: String, update: Boolean) {
        val ctx = context
        if (ctx is FragmentActivity) {
            val dialog = ConfirmationFragment(this@UpdateManager, text, update)
            dialog.show(ctx.supportFragmentManager, TAG)
        } else {
            Log.e(TAG, "context is not FragmentActivity")
        }
    }

    private fun startDownload(release: ReleaseResponse) {
        if (release.apk_name.isNullOrEmpty() || release.apk_url.isNullOrEmpty()) {
            Log.e(TAG, "apk_name or apk_url is empty")
            return
        }

        val apkUrl = release.apk_url
        val apkName = release.apk_name
        Log.i(TAG, "startDownload apkUrl=$apkUrl, apkName=$apkName")

        val saveDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        Log.i(TAG, "save dir=$saveDir")
        saveDir?.mkdirs()

        val apkFile = File(saveDir, apkName)
        if (apkFile.exists()) apkFile.delete()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val request = okhttp3.Request.Builder().url(apkUrl).build()
                val response = HttpClient.okHttpClient.newCall(request).execute()

                if (!response.isSuccessful) {
                    Log.e(TAG, "download failed: ${response.code}")
                    withContext(Dispatchers.Main) { "下载失败".showToast() }
                    return@launch
                }

                val body = response.body ?: run {
                    Log.e(TAG, "response body is null")
                    withContext(Dispatchers.Main) { "下载失败".showToast() }
                    return@launch
                }

                val totalBytes = body.contentLength()
                Log.i(TAG, "download started, total=$totalBytes")

                body.byteStream().use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(8192)
                        var downloaded = 0L
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                val progress = (downloaded * 100L / totalBytes).toInt()
                                Log.i(TAG, "Download progress: $progress% ($downloaded/$totalBytes)")
                            }
                        }
                        output.flush()
                    }
                }

                Log.i(TAG, "Download successful! file size=${apkFile.length()}")
                withContext(Dispatchers.Main) {
                    installNewVersion(apkFile)
                }
            } catch (e: Exception) {
                Log.e(TAG, "download error: ${e.message}", e)
                withContext(Dispatchers.Main) { "下载失败".showToast() }
            }
        }
    }

    private fun installNewVersion(apkFile: File) {
        Log.i(TAG, "installNewVersion apkFile=$apkFile exists=${apkFile.exists()} size=${apkFile.length()}")

        val apkUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
        } else {
            Uri.fromFile(apkFile)
        }
        Log.i(TAG, "apkUri=$apkUri")

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        context.startActivity(installIntent)
        Log.i(TAG, "install intent started")

        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (apkFile.exists()) {
                    apkFile.delete()
                    Log.i(TAG, "apk file cleaned up")
                }
            } catch (e: Exception) {
                Log.e(TAG, "cleanup error: ${e.message}")
            }
        }, 30000)
    }

    companion object {
        private const val TAG = "UpdateManager"
        private const val VERSION_URL =
            "https://bzcloud.asuscomm.com:8443/IPTV/version.json"
    }

    override fun onConfirm() {
        Log.i(TAG, "onConfirm $release")
        release?.let { startDownload(it) }
    }

    override fun onCancel() {
    }

    fun destroy() {
    }
}