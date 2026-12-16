package com.mystore.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UpdateWorker.schedule(this)
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = lightColorScheme(primary = Green, secondary = Green)) {
                    StoreScreen(onInstall = ::install)
                }
            }
        }
    }

    private fun install(app: StoreApp) {
        if (!packageManager.canRequestPackageInstalls()) {
            // Ask the user (once) to allow this store to install apps.
            startActivity(
                Intent(SysSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }
        lifecycleScope.launch { Installer.downloadAndInstall(applicationContext, app) }
    }
}

private val Green = Color(0xFF1E6B52)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(onInstall: (StoreApp) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<StoreApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val tasks by Installer.tasks.collectAsState()
    val installEvents by Installer.installEvents.collectAsState()
    var autoUpdate by remember { mutableStateOf(Settings.autoUpdate(context)) }

    fun reload() = scope.launch {
        loading = true
        error = null
        try {
            apps = StoreRepository.fetchIndex()
        } catch (e: Exception) {
            error = "تعذّر تحميل المتجر: ${e.message}"
        }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }
    // Re-read installed versions when returning to the app or after an install.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshTick++ }
    val entries = remember(apps, refreshTick, installEvents) { StoreRepository.withStatus(context, apps) }
    val updates = entries.filter { it.status == AppStatus.UPDATE_AVAILABLE }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(context.getString(R.string.app_name), fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { reload() }) { Icon(Icons.Default.Refresh, "تحديث") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Green, titleContentColor = Color.White, actionIconContentColor = Color.White
                ),
            )
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = loading, onRefresh = { reload() }, modifier = Modifier.padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                item {
                    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("التحديث التلقائي", fontWeight = FontWeight.SemiBold)
                                Text(
                                    "تثبيت التحديثات في الخلفية تلقائياً",
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = autoUpdate, onCheckedChange = {
                                autoUpdate = it; Settings.setAutoUpdate(context, it)
                            })
                        }
                    }
                }
                if (updates.size > 1) {
                    item {
                        Button(
                            onClick = { updates.forEach { onInstall(it.app) } },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        ) { Text("تحديث الكل (${updates.size})") }
                    }
                }
                error?.let { msg ->
                    item { Text(msg, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
                }
                if (!loading && error == null && entries.isEmpty()) {
                    item { Text("لا توجد تطبيقات بعد.", modifier = Modifier.padding(16.dp)) }
                }
                items(entries, key = { it.app.packageName }) { entry ->
                    AppCard(entry, tasks[entry.app.packageName], onInstall)
                }
            }
        }
    }
}

@Composable
fun AppCard(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit) {
    val context = LocalContext.current
    val app = entry.app
    var expanded by remember { mutableStateOf(false) }
    Card(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = buildString {
                        append("الإصدار ${app.versionName}")
                        if (app.size > 0) append(" • ${"%.1f".format(app.size / 1_048_576.0)} م.ب")
                    }
                    Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                ActionButton(entry, task, onInstall, onOpen = {
                    context.packageManager.getLaunchIntentForPackage(app.packageName)?.let(context::startActivity)
                })
            }
            when (task) {
                is TaskState.Downloading -> LinearProgressIndicator(
                    progress = { task.progress }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                )
                is TaskState.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                is TaskState.Failed -> Text(task.message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp))
                null -> Unit
            }
            if (expanded && app.changelog.isNotBlank()) {
                Text("ما الجديد", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
                Text(app.changelog, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun ActionButton(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, onOpen: () -> Unit) {
    val busy = task is TaskState.Downloading || task is TaskState.Installing
    when {
        busy -> OutlinedButton(onClick = {}, enabled = false) { Text("جارٍ…") }
        entry.status == AppStatus.INCOMPATIBLE -> OutlinedButton(onClick = {}, enabled = false) { Text("غير متوافق") }
        entry.status == AppStatus.NOT_INSTALLED -> Button(onClick = { onInstall(entry.app) }) { Text("تثبيت") }
        entry.status == AppStatus.UPDATE_AVAILABLE -> Button(onClick = { onInstall(entry.app) }) { Text("تحديث") }
        else -> OutlinedButton(onClick = onOpen) { Text("فتح") }
    }
}

@Composable
private fun AppIcon(app: StoreApp) {
    val mod = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
    if (app.iconUrl != null) {
        AsyncImage(model = app.iconUrl, contentDescription = null, modifier = mod)
    } else {
        Box(mod.background(Green), contentAlignment = Alignment.Center) {
            Text(app.name.take(1), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}
