package com.fenyx.jtv.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

object AppUpdateManager {
    private const val TAG = "AppUpdateManager"
    private const val GITHUB_LATEST_RELEASE_URL = "https://api.github.com/repos/F-e-n-y-x/JioTV-AndroidTV-/releases/latest"
    private const val GITHUB_RELEASES_URL = "https://api.github.com/repos/F-e-n-y-x/JioTV-AndroidTV-/releases"

    data class UpdateInfo(
        val versionName: String,
        val tagName: String,
        val changelog: String,
        val downloadUrl: String,
        val apkSize: Long,
        val isUpdateAvailable: Boolean
    )

    fun getCurrentVersionName(context: Context): String {
        return runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    /**
     * Parses semantic version string (e.g., "1.5.3" or "v1.5.3") into a comparable integer list.
     */
    private fun parseVersion(v: String): List<Int> {
        val core = v.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        return core.split(".").mapNotNull { it.takeWhile { c -> c.isDigit() }.toIntOrNull() }
    }

    /** "2.0-beta.3" -> 3, "2.0-beta" -> 1, "2.0" (stable) -> null. */
    private fun preReleaseNumber(v: String): Int? {
        val pre = v.trim().substringAfter('-', "")
        if (pre.isEmpty()) return null
        return pre.takeLastWhile { it.isDigit() }.toIntOrNull() ?: 1
    }

    fun isPreRelease(version: String) = preReleaseNumber(version) != null

    fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val remoteParts = parseVersion(remoteVersion)
        val currentParts = parseVersion(currentVersion)
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        // Same numbers: a stable release beats any beta of it; a later beta beats an earlier one.
        val rp = preReleaseNumber(remoteVersion)
        val cp = preReleaseNumber(currentVersion)
        return when {
            cp == null -> false
            rp == null -> true
            else -> rp > cp
        }
    }

    /**
     * The version a release tag stands for, or null when it isn't an app version (`lite-v0.1.0`).
     * Betas from 3.0 on are tagged `beta-v3.0-beta.1`: apps up to 2.0-beta.43 took the highest version of any
     * release, and can't read that tag, so they stay on stable. See android/release-beta.sh.
     */
    internal fun releaseVersion(tag: String): String? =
        Regex("(?:beta-)?[vV]?(\\d+(?:\\.\\d+)*(?:-.+)?)").matchEntire(tag.trim())?.groupValues?.get(1)

    /** Beta updates until the user chooses: only for someone who already installed a beta of 3.0 or later. The 2.0 betas are the stable line. */
    fun betaByDefault(version: String): Boolean = isPreRelease(version) && (parseVersion(version).firstOrNull() ?: 0) >= 3

    /** The newest release with an APK, stable or beta. */
    internal fun newestRelease(releases: org.json.JSONArray): JSONObject? =
        (0 until releases.length()).map { releases.getJSONObject(it) }
            .filter { !it.optBoolean("draft", false) && releaseVersion(it.optString("tag_name")) != null && apkAsset(it) != null }
            .maxWithOrNull { x, y ->
                val a = releaseVersion(x.optString("tag_name")).orEmpty(); val b = releaseVersion(y.optString("tag_name")).orEmpty()
                when { isNewerVersion(a, b) -> 1; isNewerVersion(b, a) -> -1; else -> 0 }
            }

    private fun apkAsset(release: JSONObject): JSONObject? {
        val assets = release.optJSONArray("assets") ?: return null
        return (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
    }

    /** [beta]: the newest version, beta or stable. Otherwise the release marked Latest on GitHub, which is never a pre-release. */
    suspend fun checkForUpdate(context: Context, beta: Boolean): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        if (context.packageName.endsWith(".stage")) return@withContext Result.success(null) // side-by-side test build
        var connection: HttpURLConnection? = null
        try {
            val url = URL(if (beta) "$GITHUB_RELEASES_URL?per_page=30" else GITHUB_LATEST_RELEASE_URL)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.setRequestProperty("User-Agent", "JTV-AndroidTV/${getCurrentVersionName(context)}")
            connection.setRequestProperty("Accept", "application/vnd.github.v3+json")

            if (connection.responseCode in 200..299) {
                val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                val json = if (beta) newestRelease(org.json.JSONArray(responseText)) ?: return@withContext Result.success(null)
                           else JSONObject(responseText)
                val tagName = json.optString("tag_name", "")
                val remoteVersionName = releaseVersion(tagName) ?: return@withContext Result.success(null)
                val changelog = json.optString("body", "") // blank: the UI shows its own (translated) default
                val apk = apkAsset(json)
                val apkDownloadUrl = apk?.optString("browser_download_url", "").orEmpty()
                val apkSize = apk?.optLong("size", 0L) ?: 0L

                if (apkDownloadUrl.isEmpty()) {
                    Log.w(TAG, "No APK asset found in latest release $tagName")
                    return@withContext Result.success(null)
                }

                val currentVersion = getCurrentVersionName(context)
                val isAvailable = isNewerVersion(remoteVersionName, currentVersion)

                val updateInfo = UpdateInfo(
                    versionName = remoteVersionName,
                    tagName = tagName,
                    changelog = changelog,
                    downloadUrl = apkDownloadUrl,
                    apkSize = apkSize,
                    isUpdateAvailable = isAvailable
                )
                return@withContext Result.success(updateInfo)
            } else {
                Log.e(TAG, "Failed to check update: HTTP ${connection.responseCode}")
                return@withContext Result.failure(Exception("HTTP ${connection.responseCode} while checking for update"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking update", e)
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        onProgress: (bytesDownloaded: Long, totalBytes: Long, progress: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        // Private cache (file_paths.xml cache-path): on Android 9 and older, any app with storage
        // permission could swap an APK in external app storage before the installer reads it.
        val targetFile = File(context.cacheDir, "JTV_update.apk")
        if (targetFile.exists()) targetFile.delete()
        // Older versions saved it in external app storage; don't leave that copy behind.
        context.getExternalFilesDir(null)?.let { File(it, "JTV_update.apk").delete() }

        var connection: HttpURLConnection? = null
        var inputStream: InputStream? = null
        var outputStream: FileOutputStream? = null

        try {
            var redirectCount = 0
            var currentUrl = downloadUrl
            var conn: HttpURLConnection

            while (true) {
                val url = URL(currentUrl)
                conn = url.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "JTV-AndroidTV/${getCurrentVersionName(context)}")

                val status = conn.responseCode
                if (status in 300..399) {
                    val newUrl = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (newUrl == null || redirectCount++ > 8) {
                        return@withContext Result.failure(Exception("Too many redirects downloading APK"))
                    }
                    currentUrl = newUrl
                } else if (status in 200..299) {
                    connection = conn
                    break
                } else {
                    return@withContext Result.failure(Exception("Failed to download APK: HTTP $status"))
                }
            }

            val totalBytes = connection.contentLengthLong
            inputStream = connection.inputStream
            outputStream = FileOutputStream(targetFile)

            val buffer = ByteArray(32 * 1024)
            var bytesDownloaded = 0L
            var read: Int

            while (inputStream.read(buffer).also { read = it } != -1) {
                outputStream.write(buffer, 0, read)
                bytesDownloaded += read
                val progress = if (totalBytes > 0) bytesDownloaded.toFloat() / totalBytes.toFloat() else 0f
                onProgress(bytesDownloaded, totalBytes, progress)
            }
            outputStream.flush()
            // A connection closed early still ends the read loop normally: never hand a cut-off APK to the installer.
            if (totalBytes > 0 && bytesDownloaded != totalBytes) {
                targetFile.delete()
                return@withContext Result.failure(Exception("Download incomplete ($bytesDownloaded of $totalBytes bytes). Try again."))
            }
            Result.success(targetFile)
        } catch (e: Exception) {
            Log.e(TAG, "Error downloading APK", e)
            if (targetFile.exists()) targetFile.delete()
            Result.failure(e)
        } finally {
            runCatching { outputStream?.close() }
            runCatching { inputStream?.close() }
            connection?.disconnect()
        }
    }

    fun installApk(context: Context, apkFile: File): Result<Unit> {
        return try {
            if (!apkFile.exists()) return Result.failure(Exception("APK file does not exist"))

            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            context.startActivity(intent)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error launching package installer", e)
            Result.failure(e)
        }
    }
}
