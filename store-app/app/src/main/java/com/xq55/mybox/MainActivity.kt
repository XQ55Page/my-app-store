package com.xq55.mybox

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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import android.view.View
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UpdateWorker.schedule(this)
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            // Follows the phone: Arabic or English (with its reading direction), light or dark.
            AppLanguage { XQ55Theme { StoreScreen(onInstall = ::install) } }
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
        lifecycleScope.launch { Installer.downloadAndInstall(applicationContext, app, byUser = true) }
    }
}

// XQ55 colours: black bar, gold accents.
private val Bar = Color(0xFF141414)
private val Gold = Color(0xFFE8CB82)
private val DeepGold = Color(0xFF8A6A1F)
private val SiteBlack = Color(0xFF0B0B0D)
private val GoldMid = Color(0xFFD4AF5A)
private val LightColors = lightColorScheme(
    primary = DeepGold, onPrimary = Color.White, secondary = DeepGold,
    primaryContainer = Gold, onPrimaryContainer = Bar,
    secondaryContainer = Gold, onSecondaryContainer = Bar,
    background = Color.White, surface = Color.White,
    surfaceContainerHighest = Color(0xFFF3F0E9), surfaceVariant = Color(0xFFF3F0E9),
)
private val DarkColors = darkColorScheme(
    primary = Gold, onPrimary = Bar, secondary = Gold,
    primaryContainer = DeepGold, onPrimaryContainer = Color.White,
    secondaryContainer = DeepGold, onSecondaryContainer = Color.White,
    background = Color(0xFF0E0E0E), surface = Color(0xFF0E0E0E),
    surfaceContainerHighest = Color(0xFF232323), surfaceVariant = Color(0xFF232323),
)

/** Shows [content] in the language chosen in the app (or the phone's), with its reading direction. */
@Composable
fun AppLanguage(content: @Composable () -> Unit) {
    val base = LocalContext.current
    val lang by Settings.language(base).collectAsState()
    val ctx = remember(base, lang) { Settings.localized(base, lang) }
    val conf = ctx.resources.configuration
    val dir = if (conf.layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(
        LocalContext provides ctx,
        LocalConfiguration provides conf,
        LocalLayoutDirection provides dir,
        content = content,
    )
}

@Composable
fun XQ55Theme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(onInstall: (StoreApp) -> Unit, preview: List<StoreApp>? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<StoreApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val tasks by Installer.tasks.collectAsState()
    val installEvents by Installer.installEvents.collectAsState()

    fun reload() = scope.launch {
        loading = true
        error = null
        try {
            apps = StoreRepository.fetchIndex()
        } catch (e: Exception) {
            error = context.getString(R.string.load_error, e.message ?: "")
        }
        loading = false
    }

    LaunchedEffect(Unit) {
        if (preview != null) { apps = preview; loading = false } else reload()
    }
    // Re-read installed versions when returning to the app or after an install.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshTick++
        if (preview == null) scope.launch { Installer.onStoreResumed(context.applicationContext) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { Installer.onStorePaused() }
    val entries = remember(apps, refreshTick, installEvents) { StoreRepository.withStatus(context, apps) }
    val updates = entries.filter { it.status == AppStatus.UPDATE_AVAILABLE }

    Scaffold(
        topBar = {
            XQ55Header(title = stringResource(R.string.store_title)) {
                IconButton(onClick = { reload() }) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh), tint = Gold) }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.more_options), tint = Gold)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        SettingsMenuItems()
                    }
                }
            }
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = loading, onRefresh = { reload() }, modifier = Modifier.padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                if (updates.size > 1) {
                    item {
                        Button(
                            onClick = { updates.forEach { onInstall(it.app) } },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        ) { Text(stringResource(R.string.update_all, updates.size)) }
                    }
                }
                error?.let { msg ->
                    item { Text(msg, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
                }
                if (!loading && error == null && entries.isEmpty()) {
                    item { Text(stringResource(R.string.no_apps), modifier = Modifier.padding(16.dp)) }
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
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val version = stringResource(R.string.version, app.versionName)
                    val size = stringResource(R.string.size_mb, String.format(java.util.Locale.ROOT, "%.1f", app.size / 1_048_576.0))
                    val sub = if (app.size > 0) "$version • $size" else version
                    val about = app.about[Settings.language(context).collectAsState().value].orEmpty()
                    if (about.isNotBlank()) {
                        Text(about, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                TaskState.Waiting, TaskState.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                is TaskState.Failed -> Text(task.message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp))
                null -> Unit
            }
        }
    }
}

@Composable
private fun ActionButton(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, onOpen: () -> Unit) {
    val busy = task is TaskState.Downloading || task == TaskState.Waiting || task == TaskState.Installing
    when {
        busy -> OutlinedButton(onClick = {}, enabled = false) { Text(stringResource(R.string.working)) }
        entry.status == AppStatus.COMING_SOON -> OutlinedButton(onClick = {}, enabled = false) { Text(stringResource(R.string.coming_soon)) }
        entry.status == AppStatus.INCOMPATIBLE -> OutlinedButton(onClick = {}, enabled = false) { Text(stringResource(R.string.incompatible)) }
        entry.status == AppStatus.NOT_INSTALLED -> Button(onClick = { onInstall(entry.app) }) { Text(stringResource(R.string.install)) }
        entry.status == AppStatus.UPDATE_AVAILABLE -> Button(onClick = { onInstall(entry.app) }) { Text(stringResource(R.string.update)) }
        else -> OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.open)) }
    }
}

@Composable
private fun AppIcon(app: StoreApp) {
    val mod = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
    if (app.iconUrl != null) {
        AsyncImage(model = app.iconUrl, contentDescription = null, modifier = mod)
    } else {
        Box(mod.background(Gold), contentAlignment = Alignment.Center) {
            Text(app.name.take(1), color = Bar, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * The site's black-and-gold header, as in XQ55 Website: near-black with a soft top glow,
 * the XQ55 logo as a faint gold watermark rising to the top edge, a gold thread underneath,
 * and the logo in its gold badge beside the name. Reaches up behind the status bar.
 */
@Composable
fun XQ55Header(title: String, actions: @Composable RowScope.() -> Unit) {
    val logo = ImageBitmap.imageResource(R.drawable.xq55_logo)
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(SiteBlack)
                drawRect(
                    Brush.radialGradient(
                        0f to Color(0xFF1C1C21), 0.65f to SiteBlack,
                        center = Offset(size.width / 2f, 0f), radius = size.width * 0.6f,
                    )
                )
                val w = 180.dp.toPx()
                val h = w * logo.height / logo.width
                clipRect {
                    drawImage(
                        logo,
                        dstOffset = IntOffset(((size.width - w) / 2f).toInt(), 4.dp.toPx().toInt()),
                        dstSize = IntSize(w.toInt(), h.toInt()),
                        alpha = 0.05f,
                        colorFilter = ColorFilter.tint(GoldMid, BlendMode.SrcIn),
                    )
                }
                val line = 2.dp.toPx()
                drawRect(
                    Brush.horizontalGradient(
                        0f to Color(0x009A7424), 0.15f to Color(0xFF9A7424), 0.5f to Color(0xFFF1D894),
                        0.85f to Color(0xFF9A7424), 1f to Color(0x009A7424),
                    ),
                    topLeft = Offset(0f, size.height - line), size = Size(size.width, line),
                )
            }
            .statusBarsPadding()
            .heightIn(min = 66.dp)
            .padding(start = 10.dp, end = 4.dp, bottom = 2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFFF1D894), Color(0xFFD4AF5A), Color(0xFF9A7424))))
                    .padding(7.dp),
            ) { Image(logo, contentDescription = null, modifier = Modifier.fillMaxSize()) }
            Spacer(Modifier.width(10.dp))
            Text(
                buildAnnotatedString {
                    // XQ<b>55</b> as in the site name: white with a gold 55.
                    val i = title.indexOf("55")
                    if (i < 0) append(title) else {
                        append(title.substring(0, i))
                        withStyle(SpanStyle(color = GoldMid)) { append("55") }
                        append(title.substring(i + 2))
                    }
                },
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 21.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            actions()
        }
    }
}

/** The ⋮ menu: auto-update on/off and the app language. */
@Composable
fun SettingsMenuItems() {
    val context = LocalContext.current
    var autoUpdate by remember { mutableStateOf(Settings.autoUpdate(context)) }
    val lang by Settings.language(context).collectAsState()
    DropdownMenuItem(
        text = { Text(stringResource(R.string.auto_update)) },
        onClick = { autoUpdate = !autoUpdate; Settings.setAutoUpdate(context, autoUpdate) },
        trailingIcon = {
            Checkbox(checked = autoUpdate, onCheckedChange = { autoUpdate = it; Settings.setAutoUpdate(context, it) })
        },
    )
    HorizontalDivider()
    Text(
        stringResource(R.string.language),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    )
    // Language names are written in their own language, so each is readable whatever is chosen.
    listOf("ar" to "العربية", "en" to "English").forEach { (code, label) ->
        DropdownMenuItem(
            text = { Text(label) },
            onClick = { Settings.setLanguage(context, code) },
            leadingIcon = {
                if (lang == code) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                else Spacer(Modifier.size(24.dp))
            },
        )
    }
}
