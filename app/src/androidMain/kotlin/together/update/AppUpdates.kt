package together.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import together.MainActivity
import together.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

internal class AppUpdates(private val context: Context) {
    private val manifestUrl get() = context.getString(R.string.update_manifest_url)
    private val directory get() = File(context.filesDir, "updates")
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val preferences get() = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)

    val enabled: Boolean get() = manifestUrl.isNotBlank()
    val versionName: String? get() = installedPackage(0).versionName

    fun schedule() {
        if (!enabled) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val service = ComponentName(context, UpdateJobService::class.java)
        val interval = JobInfo.getMinPeriodMillis()
        val flex = JobInfo.getMinFlexMillis()
        val scheduled = scheduler.getPendingJob(PERIODIC_JOB)
        if (scheduled?.intervalMillis != interval || scheduled.flexMillis != flex) {
            scheduler.schedule(
                JobInfo.Builder(PERIODIC_JOB, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setPeriodic(interval, flex)
                    .build(),
            )
        }
        val version = PackageInfoCompat.getLongVersionCode(installedPackage(0))
        if (preferences.getLong("scheduled_version", 0) != version &&
            scheduler.schedule(
                JobInfo.Builder(INITIAL_JOB, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build(),
            ) == JobScheduler.RESULT_SUCCESS
        ) {
            preferences.edit().putLong("scheduled_version", version).apply()
        }
    }

    fun shouldRequestNotifications(): Boolean {
        if (!enabled || Build.VERSION.SDK_INT < 33 || notifications.areNotificationsEnabled() ||
            preferences.getBoolean("asked_notifications", false)
        ) return false
        preferences.edit().putBoolean("asked_notifications", true).apply()
        return true
    }

    fun readyApk(): File? {
        if (!enabled) return null
        val version = PackageInfoCompat.getLongVersionCode(installedPackage(0))
        return directory.listFiles().orEmpty()
            .filter { it.isFile && (apkVersion(it) ?: 0) > version }
            .maxByOrNull { apkVersion(it) ?: 0 }
    }

    fun installerIntent(apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    suspend fun checkAndDownload(manual: Boolean = false): File? = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext null
        downloadLock.withLock {
            val installed = installedPackage(signingFlags())
            val installedVersion = PackageInfoCompat.getLongVersionCode(installed)
            directory.listFiles().orEmpty()
                .filter { (apkVersion(it) ?: Long.MAX_VALUE) <= installedVersion || it.name.startsWith("download-") }
                .forEach { it.delete() }
            val release = get(URL(manifestUrl)) { body ->
                val manifest = ByteArrayOutputStream()
                body.copyLimitedTo(manifest, 16 * 1024L)
                Release(JSONObject(manifest.toString(Charsets.UTF_8.name())))
            }
            if (release.version <= installedVersion) {
                notifications.cancel(NOTIFICATION_ID)
                return@withLock null
            }
            if (!manual) notifyAvailable(release.version)
            val staged = File(directory, "${release.version}.apk")
            if (!staged.isFile) {
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Update directory unavailable")
                val temporary = File.createTempFile("download-", ".apk", directory)
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    get(release.apkUrl) { body ->
                        temporary.outputStream().buffered().use { output ->
                            DigestInputStream(body, digest).copyLimitedTo(output, 96 * 1024 * 1024L)
                        }
                    }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    require(actualHash.equals(release.sha256, ignoreCase = true)) { "APK SHA-256 mismatch" }
                    val archive = context.packageManager.getPackageArchiveInfo(temporary.path, signingFlags())
                    require(
                        archive != null && archive.packageName == installed.packageName &&
                            PackageInfoCompat.getLongVersionCode(archive) == release.version &&
                            signatures(archive).isNotEmpty() && signatures(archive) == signatures(installed),
                    ) { "APK package, version or signer mismatch" }
                    coroutineContext.ensureActive()
                    if (!temporary.renameTo(staged)) throw IOException("Could not stage verified APK")
                } finally {
                    temporary.delete()
                }
            }
            if (!manual && readyApk() == staged) {
                try {
                    tryBackgroundInstall(staged, release.version)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("TogetherUpdates", "Background installation could not start", error)
                }
            }
            staged
        }
    }

    private suspend fun tryBackgroundInstall(apk: File, version: Long) {
        if (Build.VERSION.SDK_INT < 31 || !context.packageManager.canRequestPackageInstalls() ||
            preferences.getLong("attempted_auto_version", 0) >= version
        ) return

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    apk.inputStream().buffered().use { input -> input.copyLimitedTo(output, apk.length()) }
                    session.fsync(output)
                }
                coroutineContext.ensureActive()
                val callback = Intent(context, UpdateInstallReceiver::class.java)
                    .putExtra(INSTALL_VERSION, version)
                val result = PendingIntent.getBroadcast(
                    context, sessionId, callback, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT,
                )
                session.commit(result.intentSender)
                committed = true
                preferences.edit().putLong("attempted_auto_version", version).apply()
            }
        } finally {
            if (!committed) installer.abandonSession(sessionId)
        }
    }

    fun onInstallResult(intent: Intent) {
        val version = intent.getLongExtra(INSTALL_VERSION, 0)
        if (version <= 0) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> notifications.cancel(NOTIFICATION_ID)
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (sessionId >= 0) {
                    runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
                }
                notifyAvailable(version)
            }
            else -> notifyAvailable(version)
        }
    }

    private fun notifyAvailable(version: Long) {
        if (!notifications.areNotificationsEnabled() ||
            (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ||
            preferences.getLong("notified_version", 0) == version
        ) return
        val intent = Intent(context, MainActivity::class.java)
            .setAction(OPEN_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val target = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Обновления", NotificationManager.IMPORTANCE_DEFAULT),
            )
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        notifications.notify(
            NOTIFICATION_ID,
            builder.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Доступна новая версия Together")
                .setContentText("Нажмите, чтобы открыть обновление.")
                .setContentIntent(target)
                .setAutoCancel(true)
                .build(),
        )
        preferences.edit().putLong("notified_version", version).apply()
    }

    @Suppress("DEPRECATION")
    private fun installedPackage(flags: Int): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, flags)

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int = if (Build.VERSION.SDK_INT >= 28) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        PackageManager.GET_SIGNATURES
    }

    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) {
        info.signingInfo?.apkContentsSigners.orEmpty().toSet()
    } else {
        info.signatures.orEmpty().toSet()
    }

    private fun apkVersion(file: File): Long? =
        if (file.extension == "apk") file.nameWithoutExtension.toLongOrNull() else null

    private suspend fun <T> get(initialUrl: URL, read: suspend (InputStream) -> T): T {
        var url = initialUrl
        repeat(5) {
            require(url.protocol == "https") { "Update URLs must use HTTPS" }
            coroutineContext.ensureActive()
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                when (val status = connection.responseCode) {
                    200 -> return connection.inputStream.buffered().use { read(it) }
                    301, 302, 303, 307, 308 -> {
                        val target = connection.getHeaderField("Location") ?: throw IOException("Missing redirect")
                        url = URL(url, target)
                    }
                    else -> throw IOException("Update endpoint returned HTTP $status")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many update redirects")
    }

    private suspend fun InputStream.copyLimitedTo(output: OutputStream, limit: Long) {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val count = read(buffer)
            if (count == -1) return
            total += count
            if (total > limit) throw IOException("Update response exceeds size limit")
            output.write(buffer, 0, count)
        }
    }

    private class Release(json: JSONObject) {
        val version = json.getLong("versionCode")
        val apkUrl = URL(json.getString("apkUrl"))
        val sha256 = json.getString("sha256")

        init {
            require(version > 0 && sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Invalid update manifest" }
        }
    }

    companion object {
        const val OPEN_UPDATE = "together.OPEN_UPDATE"
        private const val INSTALL_VERSION = "together.update.VERSION"
        private const val PERIODIC_JOB = 701
        private const val INITIAL_JOB = 702
        private const val CHANNEL_ID = "app_updates"
        private const val NOTIFICATION_ID = 701
        private val downloadLock = Mutex()
    }
}
