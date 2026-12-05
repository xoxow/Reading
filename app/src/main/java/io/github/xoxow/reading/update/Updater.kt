package io.github.xoxow.reading.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 앱 안 업데이트: GitHub의 "latest" 릴리스를 확인하고, APK를 받아 안드로이드 설치 화면을 연다.
 * 안드로이드는 스토어 밖 앱이 사용자 확인 없이 스스로 설치하는 것을 막으므로 마지막 "설치"는 사람이 누른다.
 */
object Updater {
    private const val BASE = "https://github.com/xoxow/Reading/releases/download/latest/"
    private const val VERSION_URL = BASE + "version.json"
    private const val APK_URL = BASE + "reading.apk"

    fun installedVersionCode(context: Context): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    /** 새 버전이 있으면 그 정보, 없거나 확인할 수 없으면 null. */
    suspend fun check(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val info = UpdateInfo.parse(get(VERSION_URL).toString(Charsets.UTF_8))
            info.takeIf { it.isUpdateFor(installedVersionCode(context)) }
        }.getOrNull()
    }

    /** APK를 받아 확인한 뒤 파일을 돌려준다. progress: 0~1, 크기를 모르면 -1. */
    suspend fun download(context: Context, info: UpdateInfo, progress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val tmp = File(dir, "reading.apk.part")
            val conn = open(APK_URL)
            try {
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            progress(if (total > 0) done.toFloat() / total else -1f)
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            // 받은 파일이 정말 이 앱의, 알려진 그 버전인지 확인한다(릴리스를 바꾸는 중에 받았을 수도 있다)
            val pkg = context.packageManager.getPackageArchiveInfo(tmp.path, 0)
                ?: throw IOException("받은 파일이 APK가 아닙니다")
            if (pkg.packageName != context.packageName) throw IOException("다른 앱의 APK입니다: ${pkg.packageName}")
            val code = PackageInfoCompat.getLongVersionCode(pkg)
            if (code != info.versionCode) throw IOException("버전이 다릅니다(#$code). 잠시 뒤 다시 시도하세요")
            File(dir, "reading.apk").also { tmp.renameTo(it) }
        }

    /**
     * 설치 화면을 연다. 이 앱에 "출처를 알 수 없는 앱 설치" 권한이 없으면 그 설정 화면을 열고 false.
     */
    fun install(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true // github.com → 내려받기 서버로 넘어간다
        conn.setRequestProperty("Cache-Control", "no-cache")
        if (conn.responseCode !in 200..299) {
            conn.disconnect()
            throw IOException("HTTP ${conn.responseCode}")
        }
        return conn
    }

    private fun get(url: String): ByteArray {
        val conn = open(url)
        try {
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}
