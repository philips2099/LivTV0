package com.lizongying.mytv0

import android.app.DownloadManager
import android.app.DownloadManager.Request
import android.content.Context
import android.content.Intent
import android.database.Cursor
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


class UpdateManager(
    private var context: Context,
    private var versionCode: Long
) :
    ConfirmationFragment.ConfirmationListener {

    var release: ReleaseResponse? = null
    private var downloadId: Long = -1
    private val handler = Handler(Looper.getMainLooper())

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

        Log.i(TAG, "startDownload apkUrl=${release.apk_url}, apkName=${release.apk_name}")

        val downloadManager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request =
            Request(Uri.parse(release.apk_url))
        val saveDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        Log.i(TAG, "save dir=$saveDir")
        saveDir?.mkdirs()
        request.setDestinationInExternalFilesDir(
            context,
            Environment.DIRECTORY_DOWNLOADS,
            release.apk_name
        )
        request.setTitle("${context.getString(R.string.app_name)} ${release.version_name}")
        request.setNotificationVisibility(Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        request.setAllowedOverRoaming(false)
        request.setMimeType("application/vnd.android.package-archive")

        downloadId = downloadManager.enqueue(request)
        Log.i(TAG, "downloadId=$downloadId")

        pollDownloadStatus()
    }

    private fun pollDownloadStatus() {
        val downloadManager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        val runnable = object : Runnable {
            override fun run() {
                if (downloadId == -1L) return

                val query = DownloadManager.Query().setFilterById(downloadId)
                val cursor: Cursor = downloadManager.query(query)
                cursor.use {
                    if (!it.moveToFirst()) {
                        Log.w(TAG, "cursor empty, retry")
                        handler.postDelayed(this, 1000)
                        return
                    }

                    val statusIndex = it.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val status = it.getInt(statusIndex)
                    Log.i(TAG, "download status=$status (2=RUNNING,4=SUCCESSFUL,5=FAILED,6=PAUSED)")

                    when (status) {
                        DownloadManager.STATUS_RUNNING,
                        DownloadManager.STATUS_PAUSED,
                        DownloadManager.STATUS_PENDING -> {
                            val bytesDownloaded =
                                it.getInt(it.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            val bytesTotal =
                                it.getInt(it.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                            if (bytesTotal != -1) {
                                val progress = (bytesDownloaded * 100L / bytesTotal).toInt()
                                Log.i(TAG, "Download progress: $progress% ($bytesDownloaded/$bytesTotal)")
                            } else {
                                Log.i(TAG, "Download progress: waiting...")
                            }
                            handler.postDelayed(this, 1000)
                        }

                        DownloadManager.STATUS_SUCCESSFUL -> {
                            Log.i(TAG, "Download successful!")
                            installNewVersion()
                        }

                        DownloadManager.STATUS_FAILED -> {
                            Log.e(TAG, "Download failed")
                            "下载失败".showToast()
                        }
                    }
                }
            }
        }
        handler.post(runnable)
    }

    private fun installNewVersion() {
        val downloadManager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val apkUri = downloadManager.getUriForDownloadedFile(downloadId)

        if (apkUri == null) {
            Log.e(TAG, "getUriForDownloadedFile returned null")
            return
        }
        Log.i(TAG, "installNewVersion apkUri=$apkUri")

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        context.startActivity(installIntent)
        Log.i(TAG, "install intent started")

        handler.postDelayed({
            try {
                downloadManager.remove(downloadId)
                downloadId = -1
                Log.i(TAG, "download removed and cleaned up")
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
        handler.removeCallbacksAndMessages(null)
    }
}