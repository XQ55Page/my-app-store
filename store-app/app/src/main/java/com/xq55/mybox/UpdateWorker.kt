package com.xq55.mybox

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Periodically checks the store for new versions of installed apps. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = Settings.localized(applicationContext)
        val updates = try {
            StoreRepository.withStatusInBackground(ctx, StoreRepository.fetchIndex())
                .filter { it.status == AppStatus.UPDATE_AVAILABLE }
        } catch (e: IOException) {
            XLog.w("update check: index not reachable, will retry", e)
            return Result.retry()
        } catch (e: JSONException) {
            XLog.w("update check: index damaged, will retry", e)
            return Result.retry()
        }
        if (updates.isEmpty()) return Result.success()

        val silentlyUpdated = mutableListOf<String>()
        if (Settings.autoUpdate(ctx) && Build.VERSION.SDK_INT >= 31 &&
            ctx.packageManager.canRequestPackageInstalls()
        ) {
            // Install the store's own update last, since installing it restarts this process.
            for (e in updates.sortedBy { it.app.packageName == ctx.packageName }) {
                Installer.downloadAndInstall(ctx, e.app)
                silentlyUpdated += e.app.name
            }
        }
        notify(ctx, updates.map { it.app.name }, silentlyUpdated.isNotEmpty())
        return Result.success()
    }

    private fun notify(ctx: Context, names: List<String>, autoInstalled: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val title = ctx.getString(if (autoInstalled) R.string.notif_updating else R.string.notif_available, names.size)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(names.joinToString(ctx.getString(R.string.list_separator)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, n)
    }

    companion object {
        private const val CHANNEL = "updates"
        private const val NOTIFICATION_ID = 1

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("update-check", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

object Settings {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun autoUpdate(ctx: Context) = prefs(ctx).getBoolean("auto_update", true)
    fun setAutoUpdate(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("auto_update", v).apply()

    /** App language: "ar" or "en". Starts as the phone's language when it is Arabic, else English. */
    private var language: MutableStateFlow<String>? = null

    private fun phoneLanguage() = if (Locale.getDefault().language == "ar") "ar" else "en"

    fun language(ctx: Context): StateFlow<String> =
        language ?: MutableStateFlow(
            prefs(ctx).getString("language", null)?.takeIf { it == "ar" || it == "en" } ?: phoneLanguage()
        ).also { language = it }

    fun setLanguage(ctx: Context, v: String) {
        if (v != "ar" && v != "en") return
        prefs(ctx).edit().putString("language", v).apply()
        (language(ctx) as MutableStateFlow).value = v
    }

    /** [ctx] with its resources in the chosen language (Activity features still work through it). */
    fun localized(ctx: Context, lang: String = language(ctx).value): Context {
        val locale = Locale(lang)
        val conf = Configuration(ctx.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
        val res = ctx.createConfigurationContext(conf).resources
        return object : ContextWrapper(ctx) {
            override fun getResources(): Resources = res
        }
    }
}
