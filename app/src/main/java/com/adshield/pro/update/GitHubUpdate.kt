package com.adshield.pro.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.adshield.pro.BuildConfig
import com.adshield.pro.R
import com.adshield.pro.ui.UpdatePromptActivity
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class GitHubRelease(val tag: String, val name: String, val code: Int, val apk: String, val sha256: String?, val notes: String)

object GitHubReleaseClient {
    private const val API_BASE = "https://api.github.com/repos/"
    private const val MAX_RELEASE_JSON_BYTES = 1_048_576L
    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun latest(): GitHubRelease? {
        val repository = BuildConfig.GITHUB_UPDATE_REPOSITORY.trim()
        if (!repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) return null
        val endpoint = API_BASE + repository + "/releases/latest"
        val request = Request.Builder().url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "AdShieldPro-Android-Updater").get().build()
        apiClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            val json = JSONObject(readBounded(body, MAX_RELEASE_JSON_BYTES))
            val tag = json.optString("tag_name").trim()
            val match = Regex("""^v?(\d+)\.(\d+)\.(\d+)$""").matchEntire(tag) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            if (minor > 99 || patch > 99) return null
            val versionCode = major.toLong() * 10_000L + minor * 100L + patch
            if (versionCode <= 0L || versionCode > Int.MAX_VALUE.toLong()) return null

            val assets = json.optJSONArray("assets") ?: return null
            var apk: String? = null
            var digest: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (!asset.optString("name").endsWith(".apk", true)) continue
                val candidateDigest = UpdateSecurity.normalizeSha256(asset.optString("digest")) ?: continue
                val candidateUrl = asset.optString("browser_download_url")
                if (!UpdateSecurity.isTrustedApkUrl(candidateUrl)) continue
                apk = candidateUrl
                digest = candidateDigest
                break
            }
            val trustedUrl = apk ?: return null
            val trustedDigest = digest ?: return null
            val notes = json.optString("body").takeUnless { it == "null" }?.trim().orEmpty()
                .take(1800).ifBlank { "Performance improvements and protection updates." }
            return GitHubRelease(
                tag = tag,
                name = tag.removePrefix("v"),
                code = versionCode.toInt(),
                apk = trustedUrl,
                sha256 = trustedDigest,
                notes = notes
            )
        }
    }

    private fun readBounded(body: ResponseBody, limit: Long): String {
        if (body.contentLength() > limit) throw IOException("Release metadata exceeds size limit")
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) throw IOException("Release metadata exceeds size limit")
                output.write(buffer, 0, count)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }
}

@HiltWorker
class GitHubUpdateWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val release = GitHubReleaseClient.latest() ?: return@withContext Result.retry()
            if (release.code <= BuildConfig.VERSION_CODE) return@withContext Result.success()
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return@withContext Result.success()
            val notifications = NotificationManagerCompat.from(applicationContext)
            if (!notifications.areNotificationsEnabled()) return@withContext Result.success()
            val prefs = applicationContext.getSharedPreferences("adshield_update_state", Context.MODE_PRIVATE)
            if (prefs.getInt("notified_code", 0) >= release.code) return@withContext Result.success()

            if (Build.VERSION.SDK_INT >= 26) {
                val system = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                system.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val intent = Intent(applicationContext, UpdatePromptActivity::class.java).apply {
                putExtra(UpdatePromptActivity.TAG, release.tag)
                putExtra(UpdatePromptActivity.NAME, release.name)
                putExtra(UpdatePromptActivity.CODE, release.code)
                putExtra(UpdatePromptActivity.APK, release.apk)
                putExtra(UpdatePromptActivity.SHA, release.sha256)
                putExtra(UpdatePromptActivity.NOTES, release.notes)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(applicationContext, release.code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            notifications.notify(ID, NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(R.drawable.ic_shield_logo)
                .setContentTitle("AdShield Pro " + release.name + " is available")
                .setContentText("Tap to review the update and release notes.")
                .setContentIntent(pending).setAutoCancel(true).build())
            prefs.edit().putInt("notified_code", release.code).apply()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { Result.retry() }
    }

    companion object {
        private const val CHANNEL = "app_updates"
        private const val ID = 7021
        fun schedule(context: Context) {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val work = WorkManager.getInstance(context)
            work.enqueueUniquePeriodicWork("adshield_update_periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<GitHubUpdateWorker>(24, TimeUnit.HOURS).setConstraints(constraints).build())
            work.enqueueUniqueWork("adshield_update_startup", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<GitHubUpdateWorker>().setConstraints(constraints).build())
        }
    }
}

object GitHubApkDownload {
    private const val MAX_APK_BYTES = 250L * 1024L * 1024L
    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        // GitHub release assets legitimately redirect to release-assets.githubusercontent.com,
        // but an HTTPS-to-HTTP downgrade is never acceptable.
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    suspend fun get(context: Context, release: GitHubRelease): File = withContext(Dispatchers.IO) {
        val expectedDigest = UpdateSecurity.normalizeSha256(release.sha256)
            ?: throw IOException("Update metadata has no valid SHA-256 digest; refusing to install.")
        if (!UpdateSecurity.isTrustedApkUrl(release.apk)) {
            throw IOException("Update APK URL is not an approved HTTPS GitHub release URL.")
        }

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val part = File(dir, "adshield-" + release.code + ".apk.part")
        val apk = File(dir, "adshield-" + release.code + ".apk")
        part.delete()
        try {
            val request = Request.Builder().url(release.apk)
                .header("User-Agent", "AdShieldPro-Android-Updater").get().build()
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code}).")
                if (!UpdateSecurity.isTrustedDownloadRedirect(response.request.url.toString())) {
                    throw IOException("Download redirected to an unapproved endpoint.")
                }
                val body = response.body ?: throw IOException("APK download was empty.")
                if (body.contentLength() > MAX_APK_BYTES) {
                    throw IOException("APK exceeds the download size limit.")
                }
                val hash = MessageDigest.getInstance("SHA-256")
                var total = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_APK_BYTES) {
                                throw IOException("APK exceeds the download size limit.")
                            }
                            hash.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                val actual = hash.digest().joinToString("") { "%02x".format(it) }
                if (!UpdateSecurity.matchesSha256(actual, expectedDigest)) {
                    throw IOException("APK checksum verification failed; it was not installed.")
                }
            }

            try {
                Files.move(
                    part.toPath(),
                    apk.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), apk.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            apk
        } catch (error: Exception) {
            part.delete()
            throw error
        }
    }
}