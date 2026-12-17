package com.xq55.mybox

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One app as published in repo/apps.json. */
data class StoreApp(
    val packageName: String,
    val name: String,
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val iconUrl: String?,
    val changelog: String,
    val size: Long,
    val updatedAt: String,
    val minSdk: Int,
    /** Half-line description by language: "ar" and "en". */
    val about: Map<String, String> = emptyMap(),
    /** False for an app that is listed but not ready to download yet. */
    val available: Boolean = true,
)

enum class AppStatus { NOT_INSTALLED, UPDATE_AVAILABLE, UP_TO_DATE, INCOMPATIBLE, COMING_SOON }

data class StoreEntry(val app: StoreApp, val installedVersion: Long?, val status: AppStatus)

object StoreRepository {

    suspend fun fetchIndex(): List<StoreApp> = withContext(Dispatchers.IO) {
        // A cache-busting query parameter makes sure we see a fresh index.
        val url = URL(BuildConfig.INDEX_URL + "?t=" + System.currentTimeMillis())
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            useCaches = false
        }
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            parse(text)
        } finally {
            conn.disconnect()
        }
    }

    fun parse(json: String): List<StoreApp> {
        val arr = JSONObject(json).optJSONArray("apps") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            StoreApp(
                packageName = o.getString("packageName"),
                name = o.optString("name", o.getString("packageName")),
                versionCode = o.getLong("versionCode"),
                versionName = o.optString("versionName", ""),
                apkUrl = o.getString("apkUrl"),
                iconUrl = o.optString("iconUrl").takeIf { it.isNotBlank() },
                changelog = o.optString("changelog", ""),
                size = o.optLong("size", 0),
                updatedAt = o.optString("updatedAt", ""),
                minSdk = o.optInt("minSdk", 1),
                about = o.optJSONObject("about")?.let { a -> mapOf("ar" to a.optString("ar"), "en" to a.optString("en")) } ?: emptyMap(),
                available = o.optBoolean("available", true),
            )
        }
    }

    fun installedVersion(context: Context, pkg: String): Long? = try {
        val info = context.packageManager.getPackageInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun withStatus(context: Context, apps: List<StoreApp>): List<StoreEntry> = apps.map { app ->
        val installed = installedVersion(context, app.packageName)
        val status = when {
            Build.VERSION.SDK_INT < app.minSdk -> AppStatus.INCOMPATIBLE
            !app.available -> if (installed == null) AppStatus.COMING_SOON else AppStatus.UP_TO_DATE
            installed == null -> AppStatus.NOT_INSTALLED
            installed < app.versionCode -> AppStatus.UPDATE_AVAILABLE
            else -> AppStatus.UP_TO_DATE
        }
        StoreEntry(app, installed, status)
    }
}
