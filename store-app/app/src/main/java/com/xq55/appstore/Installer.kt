package com.xq55.appstore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Download progress (0..1) or installing state, keyed by package name. */
sealed interface TaskState {
    data class Downloading(val progress: Float) : TaskState
    data object Installing : TaskState
    data class Failed(val message: String) : TaskState
}

object Installer {
    private val _tasks = MutableStateFlow<Map<String, TaskState>>(emptyMap())
    val tasks = _tasks.asStateFlow()

    /** Fires whenever an install finishes, so the UI can refresh installed versions. */
    val installEvents = MutableStateFlow(0)

    private fun set(pkg: String, state: TaskState?) = _tasks.update {
        if (state == null) it - pkg else it + (pkg to state)
    }

    suspend fun downloadAndInstall(context: Context, app: StoreApp) {
        try {
            val apk = download(context, app)
            set(app.packageName, TaskState.Installing)
            install(context, apk, app.packageName)
        } catch (e: Exception) {
            set(app.packageName, TaskState.Failed(e.message ?: e.javaClass.simpleName))
        }
    }

    private suspend fun download(context: Context, app: StoreApp): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "apks").apply { mkdirs() }
        val out = File(dir, "${app.packageName}-${app.versionCode}.apk")
        set(app.packageName, TaskState.Downloading(0f))
        var url = URL(app.apkUrl)
        var conn: HttpURLConnection
        // Follow redirects manually (GitHub release downloads redirect to another host).
        var hops = 0
        while (true) {
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
            }
            val code = conn.responseCode
            if (code in 300..399 && hops++ < 5) {
                url = URL(url, conn.getHeaderField("Location"))
                conn.disconnect()
                continue
            }
            if (code != 200) error("HTTP $code")
            break
        }
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: app.size
        conn.inputStream.use { input ->
            out.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    done += n
                    if (total > 0 && done - lastReport > 128 * 1024) {
                        lastReport = done
                        set(app.packageName, TaskState.Downloading(done.toFloat() / total))
                    }
                }
            }
        }
        conn.disconnect()
        out
    }

    private suspend fun install(context: Context, apk: File, pkg: String) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            if (Build.VERSION.SDK_INT >= 31) {
                // Updates to apps this store installed go through without a prompt (Android 12+).
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallReceiver::class.java)
                .putExtra(InstallReceiver.EXTRA_PKG, pkg)
                .putExtra(InstallReceiver.EXTRA_APK, apk.absolutePath)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pi.intentSender)
        }
    }

    internal fun onResult(context: Context, pkg: String, apkPath: String?, status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Unit // confirmation dialog is showing
            PackageInstaller.STATUS_SUCCESS -> {
                set(pkg, null)
                apkPath?.let { File(it).delete() }
                installEvents.update { it + 1 }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                set(pkg, null)
                apkPath?.let { File(it).delete() }
            }
            else -> {
                set(pkg, TaskState.Failed(message ?: Settings.localized(context).getString(R.string.install_failed, status)))
                apkPath?.let { File(it).delete() }
            }
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
        }
        Installer.onResult(
            context, pkg, intent.getStringExtra(EXTRA_APK), status,
            intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
        )
    }

    companion object {
        const val EXTRA_PKG = "pkg"
        const val EXTRA_APK = "apk"
    }
}
