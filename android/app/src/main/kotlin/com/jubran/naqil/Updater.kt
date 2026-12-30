package com.jubran.naqil

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Keeps the app up to date without a store: downloads the newest APK and installs it while the app is not in use.
 * From Android 12 this needs no tap, once the person has allowed this app to install apps. Android itself refuses an
 * APK that is not signed with this app's key, so whoever holds the download place cannot swap in another app.
 */
class Updater(private val context: Context, private val source: String = SOURCE) {
    private val folder = File(context.cacheDir, "update")
    private val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    private val _ready = MutableStateFlow(staged() != null)
    /** A newer version is downloaded and waiting. */
    val ready: StateFlow<Boolean> = _ready

    /** Downloads a newer version, if there is one. Blocks. */
    @Synchronized
    fun check() {
        runCatching {
            val latest = JSONObject(open("latest.json").use { it.readBytes().decodeToString() })
            val version = latest.getLong("versionCode")
            val current = staged()
            if (version <= installed || current?.nameWithoutExtension == version.toString()) return
            folder.deleteRecursively()
            folder.mkdirs()
            val part = File(folder, "part")
            val digest = MessageDigest.getInstance("SHA-256")
            open(latest.getString("apk")).use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != latest.getString("sha256")) throw IOException("sha256")
            part.renameTo(File(folder, "$version.apk"))
        }
        _ready.value = staged() != null
    }

    /** With [silently] nothing shows: when Android wants a tap, the update waits for the banner on the home screen. */
    fun install(silently: Boolean) {
        thread(name = "naqil-update") { installNow(silently) }
    }

    @Synchronized
    fun installNow(silently: Boolean) {
        val apk = staged() ?: return
        if (silently && (Build.VERSION.SDK_INT < 31 || !context.packageManager.canRequestPackageInstalls())) return
        runCatching {
            val installer = context.packageManager.packageInstaller
            installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apk.length())
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("naqil", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                // The system adds the outcome to this intent, so it has to be mutable. It names our own receiver.
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context, id, Intent(context, InstallResult::class.java).putExtra(InstallResult.SILENT, silently),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                )
                session.commit(result.intentSender)
            }
        }
    }

    private fun staged(): File? = folder.listFiles()?.firstOrNull { it.extension == "apk" && (it.nameWithoutExtension.toLongOrNull() ?: 0) > installed }

    private fun open(path: String) = (URL(source + path).openConnection() as HttpURLConnection).run {
        connectTimeout = 10_000
        readTimeout = 20_000
        useCaches = false
        if (responseCode != 200) { disconnect(); throw IOException("HTTP $responseCode") }
        inputStream
    }

    companion object {
        /** The default branch of the public repository. scripts/release-android.sh fills it. */
        const val SOURCE = "https://raw.githubusercontent.com/jubran/naqil/HEAD/downloads/"
    }
}

/** Hears from the system how an install went. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, 0) != PackageInstaller.STATUS_PENDING_USER_ACTION) return
        if (intent.getBooleanExtra(SILENT, true)) {
            val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            runCatching { context.packageManager.packageInstaller.abandonSession(id) }
        } else {
            val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
            runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    companion object { const val SILENT = "silent" }
}

/** Looks for an update twice a day, and once shortly after the app is left. Installs it if the app is not in use. */
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val transfers = (application as NaqilApp).transfers
        thread(name = "naqil-update-job") {
            transfers.updater.check()
            if (transfers.isIdle) transfers.updater.installNow(silently = true)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private fun job(context: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(context, UpdateJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(1) == null) {
                scheduler.schedule(job(context, 1).setPeriodic(12 * 3600_000L).setPersisted(true).build())
            }
        }

        fun soon(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(job(context, 2).setMinimumLatency(120_000).build())
        }

        fun notNow(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(2)
    }
}

/** Runs after an update, which starts the app's process and with it the schedule. */
class Updated : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {}
}
