package com.xq55.appstore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Download progress (0..1) or installing state, keyed by package name. */
sealed interface TaskState {
    data class Downloading(val progress: Float) : TaskState
    /** Downloaded; waits for the install in front of it to finish. */
    data object Waiting : TaskState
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

    // One install at a time: the phone shows one confirmation at a time, and a
    // confirmation started while another is showing is lost.
    private val installLock = Mutex()
    private val finished = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val sessions = ConcurrentHashMap<String, Int>()
    private val targets = ConcurrentHashMap<String, Long>()
    private val awaitingUser = ConcurrentHashMap.newKeySet<String>()

    /** [byUser]: the person tapped Install or Update, so a confirmation may be shown. */
    suspend fun downloadAndInstall(context: Context, app: StoreApp, byUser: Boolean = false) {
        val pkg = app.packageName
        when (_tasks.value[pkg]) {
            is TaskState.Downloading, TaskState.Waiting, TaskState.Installing -> return
            else -> Unit
        }
        try {
            val apk = download(context, app)
            set(pkg, TaskState.Waiting)
            installLock.withLock {
                set(pkg, TaskState.Installing)
                targets[pkg] = app.versionCode
                val done = CompletableDeferred<Unit>().also { finished[pkg] = it }
                install(context, apk, pkg, byUser)
                // A confirmation can close without ever reporting back; don't hold the queue for it.
                if (withTimeoutOrNull(5 * 60_000L) { done.await() } == null) release(context, pkg)
                finished.remove(pkg)
            }
        } catch (e: Exception) {
            set(pkg, TaskState.Failed(e.message ?: e.javaClass.simpleName))
            finished.remove(pkg)?.complete(Unit)
        }
    }

    /**
     * The store is in front again. An app that is now installed is done even if no result
     * came; a confirmation that closed without an answer gets its Install button back.
     */
    suspend fun onStoreResumed(context: Context) {
        val visit = ++visits
        settleInstalled(context)
        // Only confirmations that were open when the store came back can have closed unanswered.
        val closed = awaitingUser.toList()
        if (closed.isEmpty()) return
        delay(10_000)
        settleInstalled(context)
        if (visit != visits) return // the store went to the back since: a confirmation is showing
        for (pkg in closed) if (_tasks.value[pkg] == TaskState.Installing) release(context, pkg)
    }

    /** The store went to the back, usually because a confirmation opened over it. */
    fun onStorePaused() { visits++ }

    @Volatile private var visits = 0

    private fun settleInstalled(context: Context) {
        for ((pkg, code) in targets) {
            val have = StoreRepository.installedVersion(context, pkg) ?: continue
            if (have >= code && _tasks.value[pkg] == TaskState.Installing) {
                onResult(context, pkg, null, PackageInstaller.STATUS_SUCCESS, null)
            }
        }
    }

    /** Stop waiting for [pkg]: drop its session and show its Install or Update button again. */
    private fun release(context: Context, pkg: String) {
        sessions.remove(pkg)?.let { runCatching { context.packageManager.packageInstaller.abandonSession(it) } }
        awaitingUser.remove(pkg)
        set(pkg, null)
        finished[pkg]?.complete(Unit)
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

    private suspend fun install(context: Context, apk: File, pkg: String, byUser: Boolean) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            if (Build.VERSION.SDK_INT >= 31) {
                // Updates to apps this store installed go through without a prompt (Android 12+).
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        sessions.remove(pkg)?.let { runCatching { installer.abandonSession(it) } }
        val sessionId = installer.createSession(params)
        sessions[pkg] = sessionId
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallReceiver::class.java)
                .putExtra(InstallReceiver.EXTRA_PKG, pkg)
                .putExtra(InstallReceiver.EXTRA_APK, apk.absolutePath)
                .putExtra(InstallReceiver.EXTRA_BY_USER, byUser)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pi.intentSender)
        }
    }

    internal fun onResult(context: Context, pkg: String, apkPath: String?, status: Int, message: String?) {
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            awaitingUser += pkg // the confirmation is showing
            return
        }
        awaitingUser.remove(pkg)
        sessions.remove(pkg)
        targets.remove(pkg)
        apkPath?.let { File(it).delete() }
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                set(pkg, null)
                installEvents.update { it + 1 }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> set(pkg, null)
            else -> set(pkg, TaskState.Failed(message ?: Settings.localized(context).getString(R.string.install_failed, status)))
        }
        finished[pkg]?.complete(Unit)
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            Log.i(TAG, "$pkg needs confirmation, byUser=${intent.getBooleanExtra(EXTRA_BY_USER, false)}")
            if (confirm == null || !intent.getBooleanExtra(EXTRA_BY_USER, false)) {
                // An automatic update can't show a confirmation: leave the app with its
                // Update button and the update notification instead.
                Installer.onResult(context, pkg, intent.getStringExtra(EXTRA_APK),
                    PackageInstaller.STATUS_FAILURE_ABORTED, null)
                return
            }
            try {
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                Log.w(TAG, "$pkg: confirmation not shown", e)
                Installer.onResult(context, pkg, intent.getStringExtra(EXTRA_APK),
                    PackageInstaller.STATUS_FAILURE_ABORTED, null)
                return
            }
        } else {
            Log.i(TAG, "$pkg: install status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
        Installer.onResult(
            context, pkg, intent.getStringExtra(EXTRA_APK), status,
            intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
        )
    }

    companion object {
        const val EXTRA_PKG = "pkg"
        const val EXTRA_APK = "apk"
        const val EXTRA_BY_USER = "byUser"
        private const val TAG = "XQ55Store"
    }
}
