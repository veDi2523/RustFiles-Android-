package com.zomofile.manager

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.WindowManager
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Screen { HOME, BROWSER, TRASH, VAULT, CLEANUP }
private enum class SortKey(val label: String) { NAME("Name"), DATE("Date"), SIZE("Size"), TYPE("Type") }

class MainActivity : FragmentActivity() {
    lateinit var vault: VaultManager
    private var autoLockSignal = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        preferHighRefreshRate()
        vault = VaultManager(this)
        vault.clearPreviews() // Crash-safe cleanup of any leftover decrypted previews
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            FileActions.openAllFilesSettings(this)
        }
        setContent {
            val reduced = rememberReducedMotion()
            CompositionLocalProvider(LocalReducedMotion provides reduced) {
                RustfilesApp(activity = this, vault = vault, autoLockSignal = autoLockSignal.intValue)
            }
        }
    }

    private fun preferHighRefreshRate() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val curDisplay = display ?: return
                val curMode = curDisplay.mode
                val best = curDisplay.supportedModes
                    .filter { it.physicalWidth == curMode.physicalWidth && it.physicalHeight == curMode.physicalHeight }
                    .maxByOrNull { it.refreshRate }
                if (best != null && best.refreshRate > 60f) {
                    window.attributes = window.attributes.apply {
                        preferredDisplayModeId = best.modeId
                    }
                }
            }
        } catch (_: Exception) { }
    }

    override fun onStop() {
        super.onStop()
        if (vault.suppressAutoLockOnce) {
            vault.suppressAutoLockOnce = false
            return
        }
        if (vault.unlockedDek != null) {
            vault.lock()
            autoLockSignal.intValue++
        }
    }

    override fun onDestroy() {
        vault.lock()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun RustfilesApp(activity: FragmentActivity, vault: VaultManager, autoLockSignal: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("rustfiles_prefs", Context.MODE_PRIVATE) }

    var appTheme by remember {
        val saved = prefs.getString("theme", null)
        val initial = when (saved) {
            "LIGHT" -> AppTheme.LIGHT
            "DARK" -> AppTheme.DARK
            "CAMO" -> AppTheme.CAMO
            else -> if (prefs.getBoolean("dark", false)) AppTheme.DARK else AppTheme.LIGHT
        }
        mutableStateOf(initial)
    }
    var glassIcons by remember {
        val hasSaved = prefs.contains("glass_icons")
        mutableStateOf(if (hasSaved) prefs.getBoolean("glass_icons", false) else appTheme == AppTheme.CAMO)
    }
    var wallpaperPath by remember { mutableStateOf(prefs.getString("wallpaper_path", null)?.takeIf { File(it).exists() }) }
    var wallpaperZoom by remember { mutableFloatStateOf(prefs.getFloat("wallpaper_zoom", 1.0f).coerceIn(1.0f, 3.0f)) }
    var wallpaperBrightness by remember { mutableFloatStateOf(prefs.getFloat("wallpaper_brightness", -0.25f).coerceIn(-0.75f, 0.45f)) }
    var wallpaperBmp by remember { mutableStateOf<Bitmap?>(null) }
    var animSpeed by remember { mutableFloatStateOf(prefs.getFloat("anim_speed", 1.0f).coerceIn(0.5f, 2.0f)) }
    var bounciness by remember { mutableFloatStateOf(prefs.getFloat("bounciness", 0.65f).coerceIn(0.0f, 1.0f)) }
    var accentKey by remember { mutableStateOf(prefs.getString("accent", "purple") ?: "purple") }
    var deletingPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showHidden by remember { mutableStateOf(prefs.getBoolean("hidden", false)) }
    var showRecents by remember { mutableStateOf(prefs.getBoolean("recents", true)) }
    var gridView by remember { mutableStateOf(prefs.getBoolean("grid", false)) }
    var gridCols by remember { mutableIntStateOf(prefs.getInt("grid_cols", 2).coerceIn(2, 5)) }
    var showGridSlider by remember { mutableStateOf(false) }
    var gridSliderTick by remember { mutableIntStateOf(0) }
    var sortKey by remember { mutableStateOf(SortKey.entries.firstOrNull { it.name == prefs.getString("sort", "NAME") } ?: SortKey.NAME) }
    var sortAsc by remember { mutableStateOf(prefs.getBoolean("sort_asc", true)) }

    val colors = rfColors(appTheme, accentByKey(accentKey))

    var screen by remember { mutableStateOf(Screen.HOME) }
    var rootPath by remember { mutableStateOf("/storage/emulated/0") }
    var currentPath by remember { mutableStateOf("/storage/emulated/0") }
    var browserTitle by remember { mutableStateOf("Storage") }
    var activeCategory by remember { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var storage by remember { mutableStateOf(StorageInfo("/storage/emulated/0", 0, 0, 0, 0.0, true)) }
    var breakdown by remember { mutableStateOf(CategoryBreakdown(0, 0, 0, 0, 0, 0)) }
    var recentFiles by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var browserItems by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var trashItems by remember { mutableStateOf<List<TrashEntry>>(emptyList()) }
    var trashCount by remember { mutableIntStateOf(0) }
    var cleanupReport by remember { mutableStateOf<CleanupReport?>(null) }
    var cleanupLoading by remember { mutableStateOf(false) }
    var lastBreakdownAt by remember { mutableLongStateOf(0L) }
    var undoTrashLabel by remember { mutableStateOf<String?>(null) }
    var undoTick by remember { mutableIntStateOf(0) }
    var vaultStatus by remember { mutableStateOf(vault.status()) }
    var vaultItems by remember { mutableStateOf<List<VaultItem>>(emptyList()) }

    var selectMode by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var clipMode by remember { mutableStateOf<String?>(null) } // "copy" | "move"
    var clipPaths by remember { mutableStateOf<List<String>>(emptyList()) }

    // Sheets / Modals
    var showSettings by remember { mutableStateOf(false) }
    var showWallpaperPicker by remember { mutableStateOf(false) }
    var wallpaperGallery by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var wallpaperLoading by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var createIsFile by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var detailsTarget by remember { mutableStateOf<EntryInfo?>(null) }
    var showVaultSetup by remember { mutableStateOf(false) }
    var showVaultUnlock by remember { mutableStateOf(false) }
    var showVaultReset by remember { mutableStateOf(false) }
    var recoveryCodeShown by remember { mutableStateOf<String?>(null) }
    var pendingVaultHide by remember { mutableStateOf<List<String>>(emptyList()) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateStatus by remember { mutableStateOf("Check ›") }
    var updateBusy by remember { mutableStateOf(false) }

    // Universal Swipeable Viewer (works for ANY file type in sequence!)
    var universalViewerItems by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var universalViewerStart by remember { mutableIntStateOf(0) }
    var viewerIsVault by remember { mutableStateOf(false) }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    // Load downsampled wallpaper bitmap whenever wallpaperPath changes
    LaunchedEffect(wallpaperPath) {
        wallpaperBmp = wallpaperPath?.let { p ->
            withContext(Dispatchers.IO) {
                try {
                    val f = File(p)
                    if (!f.exists() || f.length() == 0L) return@withContext null
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(p, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                    val sample = (maxOf(bounds.outWidth, bounds.outHeight) / 1400).coerceAtLeast(1)
                    val opts = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    android.graphics.BitmapFactory.decodeFile(p, opts)
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }

    val wallpaperPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    val oldPath = wallpaperPath
                    val dest = File(ctx.filesDir, "wallpaper_${System.currentTimeMillis()}.jpg")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    } ?: return@withContext null
                    if (dest.length() == 0L) {
                        dest.delete()
                        return@withContext null
                    }
                    // Verify bitmap decodes before switching
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(dest.absolutePath, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        dest.delete()
                        return@withContext null
                    }
                    if (oldPath != null && oldPath != dest.absolutePath) {
                        runCatching { File(oldPath).delete() }
                    }
                    dest.absolutePath
                } catch (_: Throwable) {
                    null
                }
            }
            if (saved != null) {
                wallpaperPath = saved
                prefs.edit().putString("wallpaper_path", saved).apply()
                toast("Wallpaper updated")
            } else {
                toast("Could not load selected image")
            }
        }
    }

    fun applyWallpaperFromFile(sourcePath: String) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    val src = File(sourcePath)
                    if (!src.exists() || src.length() == 0L) return@withContext null
                    val oldPath = wallpaperPath
                    val dest = File(ctx.filesDir, "wallpaper_${System.currentTimeMillis()}.jpg")
                    src.inputStream().use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (dest.length() == 0L) {
                        dest.delete()
                        return@withContext null
                    }
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(dest.absolutePath, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        dest.delete()
                        return@withContext null
                    }
                    if (oldPath != null && oldPath != dest.absolutePath) {
                        runCatching { File(oldPath).delete() }
                    }
                    dest.absolutePath
                } catch (_: Throwable) {
                    null
                }
            }
            if (saved != null) {
                wallpaperPath = saved
                prefs.edit().putString("wallpaper_path", saved).apply()
                showWallpaperPicker = false
                toast("Wallpaper updated")
            } else {
                toast("Could not load selected image")
            }
        }
    }

    fun openInAppWallpaperPicker() {
        showSettings = false
        showWallpaperPicker = true
        wallpaperLoading = true
        scope.launch {
            wallpaperGallery = withContext(Dispatchers.IO) {
                try {
                    RustCore.parseEntries(RustCore.scanCategory("picture"))
                        .filter { !it.isDir && File(it.path).exists() }
                        .sortedByDescending { it.modified }
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            wallpaperLoading = false
        }
    }

    fun sortEntries(list: List<FileEntry>): List<FileEntry> {
        val cmp = Comparator<FileEntry> { a, b ->
            if (a.isDir != b.isDir) return@Comparator if (a.isDir) -1 else 1
            val r = when (sortKey) {
                SortKey.NAME -> a.name.lowercase().compareTo(b.name.lowercase())
                SortKey.DATE -> a.modified.compareTo(b.modified)
                SortKey.SIZE -> a.size.compareTo(b.size)
                SortKey.TYPE -> a.ext.lowercase().compareTo(b.ext.lowercase()).takeIf { it != 0 }
                    ?: a.name.lowercase().compareTo(b.name.lowercase())
            }
            if (sortAsc) r else -r
        }
        return list.sortedWith(cmp)
    }

    fun refreshStats(forceBreakdown: Boolean = false) {
        scope.launch {
            val st = withContext(Dispatchers.IO) { RustCore.storageInfo() }
            val tc = withContext(Dispatchers.IO) { RustCore.getTrashCount() }
            storage = st; rootPath = st.root; trashCount = tc
            vaultStatus = vault.status()
            val now = System.currentTimeMillis()
            if (forceBreakdown || lastBreakdownAt == 0L || now - lastBreakdownAt > 60_000L) {
                lastBreakdownAt = now
                val bd = withContext(Dispatchers.IO) { RustCore.breakdown() }
                breakdown = bd
            }
            if (showRecents) {
                recentFiles = withContext(Dispatchers.IO) { RustCore.parseEntries(RustCore.scanCategory("recents")).take(6) }
            }
        }
    }

    fun openCleanup() {
        if (screen == Screen.VAULT) { vault.lock(); vaultStatus = vault.status() }
        screen = Screen.CLEANUP; cleanupLoading = true
        scope.launch {
            cleanupReport = withContext(Dispatchers.IO) { RustCore.cleanupReport(50L) }
            cleanupLoading = false
        }
    }

    fun openDir(path: String, title: String = File(path).name.ifEmpty { "Storage" }) {
        if (screen == Screen.VAULT) { vault.lock(); vaultStatus = vault.status() }
        screen = Screen.BROWSER; activeCategory = null
        currentPath = path; browserTitle = title; selectMode = false; selectedPaths = emptySet()
        scope.launch {
            val items = withContext(Dispatchers.IO) { RustCore.parseEntries(RustCore.listDir(path, showHidden)) }
            browserItems = sortEntries(items)
        }
    }

    fun openCategory(cat: String, title: String) {
        if (screen == Screen.VAULT) { vault.lock(); vaultStatus = vault.status() }
        screen = Screen.BROWSER; activeCategory = cat
        browserTitle = title; selectMode = false; selectedPaths = emptySet()
        scope.launch {
            val items = withContext(Dispatchers.IO) { RustCore.parseEntries(RustCore.scanCategory(cat)) }
            browserItems = sortEntries(items)
        }
    }

    fun openTrash() {
        if (screen == Screen.VAULT) { vault.lock(); vaultStatus = vault.status() }
        screen = Screen.TRASH; selectMode = false; selectedPaths = emptySet()
        scope.launch {
            trashItems = withContext(Dispatchers.IO) { RustCore.parseTrash(RustCore.listTrash()) }
            trashCount = trashItems.size
        }
    }

    fun openVaultScreen() {
        screen = Screen.VAULT; selectMode = false; selectedPaths = emptySet()
        vaultStatus = vault.status()
        scope.launch { vaultItems = withContext(Dispatchers.IO) { vault.listItems() } }
    }

    fun goHome() {
        if (screen == Screen.VAULT) { vault.lock(); vaultItems = emptyList(); toast("Vault locked") }
        screen = Screen.HOME; activeCategory = null; selectMode = false; selectedPaths = emptySet()
        searchOpen = false; searchQuery = ""
        refreshStats()
    }

    fun triggerVaultEntry() {
        val st = vault.status()
        vaultStatus = st
        when {
            !st.setup -> showVaultSetup = true
            !st.unlocked -> {
                showVaultUnlock = true
                if (st.bioAvailable && st.bioEnabled) {
                    vault.promptBiometric(activity, onSuccess = {
                        showVaultUnlock = false; vaultStatus = vault.status()
                        if (pendingVaultHide.isNotEmpty()) {
                            val list = pendingVaultHide; pendingVaultHide = emptyList()
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { vault.hideFiles(list) }
                                r.onSuccess { toast("Encrypted $it file(s)"); refreshStats() }
                            }
                        } else openVaultScreen()
                    }, onFallback = { msg -> if (msg != null) toast(msg) })
                }
            }
            else -> openVaultScreen()
        }
    }

    fun hideInVault(paths: List<String>) {
        val filesOnly = paths.filter { File(it).isFile }
        if (filesOnly.isEmpty()) { toast("Select files (not folders) for Vault"); return }
        val st = vault.status()
        if (!st.setup || !st.unlocked) {
            pendingVaultHide = filesOnly; triggerVaultEntry(); return
        }
        scope.launch {
            val r = withContext(Dispatchers.IO) { vault.hideFiles(filesOnly) }
            r.onSuccess {
                toast("Encrypted $it file(s) in Vault")
                refreshStats()
                if (screen == Screen.BROWSER) {
                    if (activeCategory != null) openCategory(activeCategory!!, browserTitle)
                    else openDir(currentPath, browserTitle)
                }
            }.onFailure { toast(it.message ?: "Vault error") }
        }
    }

    fun closeViewer() {
        universalViewerItems = emptyList()
        if (viewerIsVault) { viewerIsVault = false; vault.clearPreviews() }
    }

    fun openSmart(entry: FileEntry, pool: List<FileEntry>, fromVault: Boolean = false) {
        val filesOnly = pool.filter { !it.isDir }
        val list = if (filesOnly.any { it.path == entry.path }) filesOnly else listOf(entry)
        viewerIsVault = fromVault
        universalViewerItems = list
        universalViewerStart = list.indexOfFirst { it.path == entry.path }.coerceAtLeast(0)
    }

    // Block screenshots & recents thumbnail whenever Private Vault or a vaulted preview is open
    DisposableEffect(screen, viewerIsVault) {
        if (screen == Screen.VAULT || viewerIsVault) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose { }
    }

    // Auto-dismiss Undo pill after 4 seconds
    LaunchedEffect(undoTick) {
        if (undoTrashLabel != null) {
            delay(4000)
            undoTrashLabel = null
        }
    }

    // Auto-lock when backgrounded
    LaunchedEffect(autoLockSignal) {
        if (autoLockSignal > 0 && screen == Screen.VAULT) {
            closeViewer(); vaultItems = emptyList(); vaultStatus = vault.status(); screen = Screen.HOME
            toast("Vault auto-locked")
        }
    }

    LaunchedEffect(Unit) {
        refreshStats()
        while (true) {
            delay(6000)
            val st = withContext(Dispatchers.IO) { RustCore.storageInfo() }
            storage = st
        }
    }

    BackHandler(enabled = universalViewerItems.isNotEmpty() || selectMode || searchOpen || screen != Screen.HOME) {
        when {
            universalViewerItems.isNotEmpty() -> closeViewer()
            selectMode -> { selectMode = false; selectedPaths = emptySet() }
            searchOpen -> { searchOpen = false; searchQuery = "" }
            screen == Screen.VAULT || screen == Screen.TRASH || screen == Screen.CLEANUP -> goHome()
            screen == Screen.BROWSER -> {
                val parent = File(currentPath).parent
                if (activeCategory == null && parent != null && currentPath != rootPath && parent.startsWith(rootPath)) {
                    openDir(parent)
                } else goHome()
            }
        }
    }

    // Auto-hide Grid Columns slider after 2.6s of inactivity
    LaunchedEffect(showGridSlider, gridSliderTick) {
        if (showGridSlider) {
            delay(2600)
            showGridSlider = false
        }
    }

    // Root Layout
    val reducedMotion = LocalReducedMotion.current
    CompositionLocalProvider(
        LocalAnimSpeed provides animSpeed,
        LocalBounciness provides bounciness,
        LocalGlassIcons provides glassIcons
    ) {
    Box(Modifier.fillMaxSize().background(colors.bg)) {
        // Custom Wallpaper background (zoom + dim/brightness controls)
        if (wallpaperBmp != null) {
            Image(
                bitmap = wallpaperBmp!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = wallpaperZoom
                        scaleY = wallpaperZoom
                    }
            )
            if (wallpaperBrightness < 0f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = (-wallpaperBrightness).coerceIn(0f, 0.85f))))
            } else if (wallpaperBrightness > 0f) {
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = wallpaperBrightness.coerceIn(0f, 0.65f))))
            }
        } else if (colors.isCamo) {
            // Camo Theme smoky obsidian-iridescent background when no wallpaper set
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                drawRect(Brush.verticalGradient(listOf(Color(0xFF0A1018), Color(0xFF060A10), Color(0xFF0B111A))))
                drawCircle(Brush.radialGradient(listOf(Color(0x3338BDF8), Color.Transparent), Offset(w * 0.2f, h * 0.08f), w * 0.9f), w * 0.9f, Offset(w * 0.2f, h * 0.08f))
                drawCircle(Brush.radialGradient(listOf(Color(0x28A78BFA), Color.Transparent), Offset(w * 0.88f, h * 0.35f), w * 0.8f), w * 0.8f, Offset(w * 0.88f, h * 0.35f))
                drawCircle(Brush.radialGradient(listOf(Color(0x222DD4BF), Color.Transparent), Offset(w * 0.35f, h * 0.78f), w * 0.85f), w * 0.85f, Offset(w * 0.35f, h * 0.78f))
            }
        }

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // Top Bar
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedVisibility(
                    visible = screen != Screen.HOME,
                    enter = fadeIn(LiquidPhysics.morphSpring(reducedMotion, animSpeed, bounciness)) + scaleIn(LiquidPhysics.tactileSpring(reducedMotion, animSpeed, bounciness)),
                    exit = fadeOut() + scaleOut()
                ) {
                    IconBtn(Icons.Rounded.ArrowBackIosNew, colors) {
                        if (screen == Screen.VAULT || screen == Screen.TRASH || screen == Screen.CLEANUP) goHome()
                        else {
                            val parent = File(currentPath).parent
                            if (activeCategory == null && parent != null && currentPath != rootPath && parent.startsWith(rootPath)) openDir(parent)
                            else goHome()
                        }
                    }
                }
                if (screen != Screen.HOME) Spacer(Modifier.width(10.dp))
                Text(
                    text = when (screen) {
                        Screen.HOME -> "Rustfiles"
                        Screen.BROWSER -> browserTitle
                        Screen.TRASH -> "Recycle Bin"
                        Screen.VAULT -> "Private Vault"
                        Screen.CLEANUP -> "Storage Cleanup"
                    },
                    color = colors.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                AnimatedVisibility(
                    visible = screen == Screen.BROWSER,
                    enter = fadeIn(LiquidPhysics.morphSpring(reducedMotion, animSpeed, bounciness)) + scaleIn(LiquidPhysics.tactileSpring(reducedMotion, animSpeed, bounciness)),
                    exit = fadeOut() + scaleOut()
                ) {
                    Row {
                        IconBtn(if (gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView, colors) {
                            gridView = !gridView
                            prefs.edit().putBoolean("grid", gridView).apply()
                            if (gridView) { showGridSlider = true; gridSliderTick++ } else showGridSlider = false
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                }
                // Storage Cleaner icon right next to Search (top right)
                if (screen != Screen.CLEANUP) {
                    IconBtn(Icons.Rounded.CleaningServices, colors) { openCleanup() }
                    Spacer(Modifier.width(8.dp))
                }
                IconBtn(if (searchOpen) Icons.Rounded.Close else Icons.Rounded.Search, colors) {
                    searchOpen = !searchOpen
                    if (!searchOpen) searchQuery = ""
                }
            }

            // Morphing Search Bar
            AnimatedVisibility(
                visible = searchOpen,
                enter = fadeIn(LiquidPhysics.morphSpring(reducedMotion, animSpeed, bounciness)) + scaleIn(LiquidPhysics.morphSpring(reducedMotion, animSpeed, bounciness), initialScale = 0.88f) + slideInVertically(LiquidPhysics.morphSpring(reducedMotion, animSpeed, bounciness)) { -it / 2 },
                exit = fadeOut() + scaleOut(targetScale = 0.92f) + slideOutVertically { -it / 2 }
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .rfCard(colors, RoundedCornerShape(18.dp))
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { q ->
                            searchQuery = q
                            if (q.isNotBlank()) {
                                screen = Screen.BROWSER; activeCategory = "search"; browserTitle = "Search: $q"
                                scope.launch {
                                    browserItems = sortEntries(withContext(Dispatchers.IO) { RustCore.parseEntries(RustCore.searchFiles(q)) })
                                }
                            }
                        },
                        placeholder = { Text("Search files & folders...", color = colors.muted) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = colors.accent.p1) },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedTextColor = colors.text,
                            unfocusedTextColor = colors.text
                        )
                    )
                }
            }

            // Animated Screen Morph Content
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    (fadeIn(snappySpring()) + scaleIn(bouncySpring(), initialScale = 0.94f)) togetherWith
                        (fadeOut(snappySpring()) + scaleOut(snappySpring(), targetScale = 0.96f))
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "screen_morph"
            ) { target ->
                when (target) {
                    Screen.HOME -> HomeView(
                        colors = colors,
                        storage = storage,
                        breakdown = breakdown,
                        trashCount = trashCount,
                        vaultStatus = vaultStatus,
                        recents = if (showRecents) recentFiles else emptyList(),
                        showRecents = showRecents,
                        gridView = gridView,
                        gridCols = gridCols,
                        onGrantPerm = { FileActions.openAllFilesSettings(ctx) },
                        onOpenStorage = { openDir(rootPath, "Storage") },
                        onOpenCategory = { cat, title -> openCategory(cat, title) },
                        onOpenVault = { triggerVaultEntry() },
                        onOpenTrash = { openTrash() },
                        onOpenCleanup = { openCleanup() },
                        onTapRecent = { openSmart(it, recentFiles) }
                    )
                    Screen.BROWSER -> BrowserView(
                        colors = colors,
                        rootPath = rootPath,
                        currentPath = currentPath,
                        activeCategory = activeCategory,
                        items = browserItems,
                        gridView = gridView,
                        gridCols = gridCols,
                        showGridSlider = showGridSlider,
                        sortKey = sortKey,
                        sortAsc = sortAsc,
                        selectMode = selectMode,
                        selectedPaths = selectedPaths,
                        deletingPaths = deletingPaths,
                        onCrumbClick = { openDir(it) },
                        onGridColsChange = {
                            gridCols = it; prefs.edit().putInt("grid_cols", it).apply()
                            showGridSlider = true; gridSliderTick++
                        },
                        onToggleSelect = { selectMode = !selectMode; if (!selectMode) selectedPaths = emptySet() },
                        onOpenSort = { showSort = true },
                        onItemClick = { entry ->
                            if (selectMode) {
                                selectedPaths = if (entry.path in selectedPaths) selectedPaths - entry.path else selectedPaths + entry.path
                            } else if (entry.isDir) openDir(entry.path, entry.name)
                            else openSmart(entry, browserItems)
                        },
                        onItemLongClick = { entry ->
                            selectMode = true; selectedPaths = selectedPaths + entry.path
                        },
                        onAction = { action, entry ->
                            when (action) {
                                "open" -> if (entry.isDir) openDir(entry.path, entry.name) else openSmart(entry, browserItems)
                                "openWith" -> FileActions.openExternal(ctx, entry.path, forceChooser = true)
                                "share" -> FileActions.share(ctx, listOf(entry.path))
                                "rename" -> renameTarget = entry
                                "zip" -> scope.launch {
                                    val base = entry.name.substringBeforeLast('.')
                                    val outDir = File(entry.path).parentFile ?: File(rootPath)
                                    val res = withContext(Dispatchers.IO) { FileActions.compressToZip(listOf(entry.path), File(outDir, "$base.zip")) }
                                    res.onSuccess { toast("Created ${it.name}"); if (activeCategory == null) openDir(currentPath, browserTitle) }
                                        .onFailure { toast(it.message ?: "ZIP failed") }
                                }
                                "unzip" -> scope.launch {
                                    val base = entry.name.substringBeforeLast('.')
                                    val outDir = File(entry.path).parentFile ?: File(rootPath)
                                    toast("Extracting...")
                                    val res = withContext(Dispatchers.IO) { FileActions.extractZip(entry.path, File(outDir, base)) }
                                    res.onSuccess { toast("Extracted to ${it.name}"); if (activeCategory == null) openDir(currentPath, browserTitle) }
                                        .onFailure { toast(it.message ?: "Extract failed") }
                                }
                                "vault" -> hideInVault(listOf(entry.path))
                                "copy" -> { clipMode = "copy"; clipPaths = listOf(entry.path); toast("Tap Paste in destination") }
                                "move" -> { clipMode = "move"; clipPaths = listOf(entry.path); toast("Tap Paste in destination") }
                                "details" -> scope.launch { detailsTarget = withContext(Dispatchers.IO) { RustCore.entryInfo(entry.path) } }
                                "trash" -> scope.launch {
                                    deletingPaths = deletingPaths + entry.path
                                    delay((260 * animSpeed).toLong().coerceIn(80, 520))
                                    val r = withContext(Dispatchers.IO) { RustCore.moveToTrash(entry.path) }
                                    deletingPaths = deletingPaths - entry.path
                                    if (r.startsWith("OK")) {
                                        undoTrashLabel = entry.name; undoTick++
                                        refreshStats(forceBreakdown = true)
                                        if (activeCategory != null) openCategory(activeCategory!!, browserTitle) else openDir(currentPath, browserTitle)
                                    } else toast(r.removePrefix("ERR:"))
                                }
                            }
                        }
                    )
                    Screen.TRASH -> TrashView(
                        colors = colors,
                        items = trashItems,
                        onEmpty = {
                            scope.launch {
                                withContext(Dispatchers.IO) { RustCore.emptyTrash() }
                                toast("Recycle Bin emptied"); openTrash(); refreshStats()
                            }
                        },
                        onRestore = { id ->
                            scope.launch {
                                withContext(Dispatchers.IO) { RustCore.restoreFromTrash(id) }
                                toast("Restored"); openTrash(); refreshStats()
                            }
                        },
                        onDelete = { id ->
                            scope.launch {
                                withContext(Dispatchers.IO) { RustCore.deleteFromTrash(id) }
                                toast("Deleted permanently"); openTrash(); refreshStats()
                            }
                        }
                    )
                    Screen.VAULT -> VaultView(
                        colors = colors,
                        vault = vault,
                        items = vaultItems,
                        onLock = { goHome() },
                        onPreview = { item ->
                            scope.launch {
                                val f = withContext(Dispatchers.IO) { vault.preparePreview(item) }
                                if (f != null) {
                                    val fe = FileEntry(item.name, f.absolutePath, false, item.size, item.ext, 0, item.addedAt)
                                    openSmart(fe, listOf(fe), fromVault = true)
                                } else toast("Preview failed")
                            }
                        },
                        onRestore = { id ->
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { vault.restore(id) }
                                r.onSuccess { toast("Restored $it"); vaultItems = vault.listItems(); refreshStats() }
                                    .onFailure { toast(it.message ?: "Restore failed") }
                            }
                        },
                        onDelete = { id ->
                            scope.launch {
                                withContext(Dispatchers.IO) { vault.delete(id) }
                                toast("Deleted from Vault"); vaultItems = vault.listItems(); refreshStats()
                            }
                        }
                    )
                    Screen.CLEANUP -> CleanupView(
                        colors = colors,
                        report = cleanupReport,
                        loading = cleanupLoading,
                        onRescan = { openCleanup() },
                        onTrash = { entry ->
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { RustCore.moveToTrash(entry.path) }
                                if (r.startsWith("OK")) {
                                    undoTrashLabel = entry.name; undoTick++
                                    refreshStats(forceBreakdown = true)
                                    openCleanup()
                                } else toast(r.removePrefix("ERR:"))
                            }
                        }
                    )
                }
            }
        }

        // Floating Multi-Select Bar (horizontally scrollable so Trash is NEVER clipped!)
        AnimatedVisibility(
            visible = selectMode && selectedPaths.isNotEmpty(),
            enter = slideInVertically(LiquidPhysics.morphSpring(reducedMotion)) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 86.dp, start = 12.dp, end = 12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(0xF01C1936))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(20.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("${selectedPaths.size}", color = Color.White, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 6.dp))
                SmallBarBtn("All") {
                    selectedPaths = if (selectedPaths.size == browserItems.size) emptySet() else browserItems.map { it.path }.toSet()
                }
                SmallBarBtn("Share") {
                    val l = selectedPaths.toList()
                    FileActions.share(ctx, l); selectMode = false; selectedPaths = emptySet()
                }
                SmallBarBtn("Zip") {
                    val list = selectedPaths.toList()
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { FileActions.compressToZip(list, File(currentPath, "Rustfiles_${System.currentTimeMillis() % 10000}.zip")) }
                        res.onSuccess { toast("Created ${it.name}"); selectMode = false; selectedPaths = emptySet(); openDir(currentPath, browserTitle) }
                            .onFailure { toast(it.message ?: "ZIP failed") }
                    }
                }
                SmallBarBtn("Vault") {
                    val l = selectedPaths.toList(); selectMode = false; selectedPaths = emptySet(); hideInVault(l)
                }
                SmallBarBtn("Copy") {
                    clipMode = "copy"; clipPaths = selectedPaths.toList(); selectMode = false; selectedPaths = emptySet(); toast("Tap Paste in destination")
                }
                SmallBarBtn("Move") {
                    clipMode = "move"; clipPaths = selectedPaths.toList(); selectMode = false; selectedPaths = emptySet(); toast("Tap Paste in destination")
                }
                SmallBarBtn("Trash", danger = true) {
                    val list = selectedPaths.toList()
                    scope.launch {
                        deletingPaths = deletingPaths + list
                        delay((260 * animSpeed).toLong().coerceIn(80, 520))
                        var moved = 0
                        var lastErr: String? = null
                        withContext(Dispatchers.IO) {
                            list.forEach { p ->
                                val r = RustCore.moveToTrash(p)
                                if (r.startsWith("OK")) moved++ else lastErr = r.removePrefix("ERR:")
                            }
                        }
                        deletingPaths = deletingPaths - list.toSet()
                        if (moved > 0) toast("Moved $moved item(s) to Recycle Bin")
                        else toast(lastErr ?: "Could not move to Recycle Bin")
                        selectMode = false; selectedPaths = emptySet(); refreshStats()
                        if (activeCategory != null) openCategory(activeCategory!!, browserTitle) else openDir(currentPath, browserTitle)
                    }
                }
            }
        }

        // Floating Paste Clipboard Bar
        AnimatedVisibility(
            visible = clipMode != null && clipPaths.isNotEmpty() && !selectMode,
            enter = slideInVertically(bouncySpring()) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 86.dp, start = 18.dp, end = 18.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(Brush.horizontalGradient(listOf(colors.accent.p1, colors.accent.p3)))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${if (clipMode == "move") "Cut" else "Copied"}: ${clipPaths.size} item(s)", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { clipMode = null; clipPaths = emptyList() }) { Text("Cancel", color = Color.White) }
                Button(
                    onClick = {
                        val m = clipMode; val ps = clipPaths
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                ps.forEach { if (m == "move") RustCore.moveEntry(it, currentPath) else RustCore.copyEntry(it, currentPath) }
                            }
                            toast("${if (m == "move") "Moved" else "Copied"} ${ps.size} item(s)")
                            clipMode = null; clipPaths = emptyList(); refreshStats(); openDir(currentPath, browserTitle)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF74F2C6), contentColor = Color(0xFF0B2E27))
                ) { Text("Paste", fontWeight = FontWeight.Bold) }
            }
        }

        // Floating Undo Delete Pill
        AnimatedVisibility(
            visible = undoTrashLabel != null && !selectMode && clipMode == null,
            enter = slideInVertically(LiquidPhysics.morphSpring(reducedMotion)) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 86.dp, start = 18.dp, end = 18.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xF01C1936))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Trashed: ${undoTrashLabel ?: ""}", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Button(
                    onClick = {
                        undoTrashLabel = null
                        scope.launch {
                            val latest = withContext(Dispatchers.IO) { RustCore.parseTrash(RustCore.listTrash()).firstOrNull() }
                            if (latest != null) {
                                withContext(Dispatchers.IO) { RustCore.restoreFromTrash(latest.id) }
                                toast("Restored ${latest.name}")
                                refreshStats(forceBreakdown = true)
                                if (screen == Screen.BROWSER) {
                                    if (activeCategory != null) openCategory(activeCategory!!, browserTitle) else openDir(currentPath, browserTitle)
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF74F2C6), contentColor = Color(0xFF0B2E27))
                ) { Text("Undo", fontWeight = FontWeight.ExtraBold) }
            }
        }

        // Gliding Morph Floating Bottom Navigation Bar (+ button ONLY visible inside folders)
        FloatingBottomNav(
            colors = colors,
            activeIndex = when (screen) { Screen.HOME -> 0; Screen.BROWSER -> 1; else -> 0 },
            showCreate = screen == Screen.BROWSER && activeCategory == null,
            onHome = { goHome() },
            onFiles = { openDir(rootPath, "Storage") },
            onCreate = { createIsFile = false; showCreate = true },
            onSettings = { showSettings = true },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 14.dp, start = 18.dp, end = 18.dp)
        )

        // Universal Swipeable Viewer for ANY file type (Photo, Video w/ -10s/+10s, Audio, Text, PDF/DOC/APK)
        if (universalViewerItems.isNotEmpty()) {
            UniversalPagerViewer(
                items = universalViewerItems,
                startIndex = universalViewerStart,
                colors = colors,
                onClose = { closeViewer() },
                onShare = { FileActions.share(ctx, listOf(it.path)) },
                onOpenExternal = {
                    if (viewerIsVault) vault.suppressAutoLockOnce = true
                    FileActions.openExternal(ctx, it.path, forceChooser = true)
                }
            )
        }
    }
    }

    // Settings Modal (animation speed + bounciness sliders, no frosted glass)
    if (showSettings) {
        ModalBottomSheet(onDismissRequest = { showSettings = false }, containerColor = colors.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp).padding(bottom = 26.dp)) {
                Text("Settings & Appearance", color = colors.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(10.dp))
                Text("Theme", color = colors.text, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppTheme.entries.forEach { t ->
                        val active = appTheme == t
                        Box(
                            Modifier
                                .weight(1f)
                                .liquidPress(onClick = {
                                    appTheme = t
                                    prefs.edit().putString("theme", t.name).putBoolean("dark", t != AppTheme.LIGHT).apply()
                                }, pressScaleX = 0.92f, pressScaleY = 0.90f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) colors.accent.p1 else colors.surface2)
                                .border(1.dp, if (active) Color.Transparent else colors.border, RoundedCornerShape(14.dp))
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(t.label, color = if (active) Color.White else colors.text, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Icon Style", color = colors.text, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(false to "Minimal Icons", true to "Glass Icons").forEach { (isGlass, label) ->
                        val active = glassIcons == isGlass
                        Box(
                            Modifier
                                .weight(1f)
                                .liquidPress(onClick = {
                                    glassIcons = isGlass
                                    prefs.edit().putBoolean("glass_icons", isGlass).apply()
                                }, pressScaleX = 0.92f, pressScaleY = 0.90f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) colors.accent.p1 else colors.surface2)
                                .border(1.dp, if (active) Color.Transparent else colors.border, RoundedCornerShape(14.dp))
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(label, color = if (active) Color.White else colors.text, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Background Wallpaper", color = colors.text, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { openInAppWallpaperPicker() },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent.p1, contentColor = Color.White),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (wallpaperPath != null) "Change Wallpaper" else "Choose Wallpaper", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                    if (wallpaperPath != null) {
                        OutlinedButton(
                            onClick = {
                                wallpaperPath?.let { runCatching { File(it).delete() } }
                                wallpaperPath = null
                                wallpaperBmp = null
                                prefs.edit().remove("wallpaper_path").apply()
                                toast("Wallpaper removed")
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Remove", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        }
                    }
                }
                if (wallpaperPath != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Wallpaper Zoom", color = colors.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        Text("${String.format("%.2f", wallpaperZoom)}×", color = colors.accent.p1, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = wallpaperZoom,
                        onValueChange = { wallpaperZoom = it; prefs.edit().putFloat("wallpaper_zoom", it).apply() },
                        valueRange = 1.0f..3.0f
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Dim / Brightness", color = colors.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        val pct = (wallpaperBrightness * 100).toInt()
                        Text(
                            when {
                                pct < 0 -> "Dim ${-pct}%"
                                pct > 0 -> "Bright +$pct%"
                                else -> "Original"
                            },
                            color = colors.accent.p1,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = wallpaperBrightness,
                        onValueChange = { wallpaperBrightness = it; prefs.edit().putFloat("wallpaper_brightness", it).apply() },
                        valueRange = -0.75f..0.45f
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Animation Speed", color = colors.text, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            animSpeed <= 0.7f -> "Snappy (${String.format("%.1f", animSpeed)}×)"
                            animSpeed >= 1.4f -> "Relaxed (${String.format("%.1f", animSpeed)}×)"
                            else -> "Normal (${String.format("%.1f", animSpeed)}×)"
                        },
                        color = colors.accent.p1,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = animSpeed,
                    onValueChange = { animSpeed = it; prefs.edit().putFloat("anim_speed", it).apply() },
                    valueRange = 0.5f..2.0f
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Bounciness", color = colors.text, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            bounciness < 0.25f -> "Smooth"
                            bounciness > 0.75f -> "Extra Bouncy"
                            else -> "Bouncy (${(bounciness * 100).toInt()}%)"
                        },
                        color = colors.accent.p1,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = bounciness,
                    onValueChange = { bounciness = it; prefs.edit().putFloat("bounciness", it).apply() },
                    valueRange = 0.0f..1.0f
                )
                ToggleRow("Show Hidden Files", "Reveal dot-files in folders", showHidden, colors) {
                    showHidden = it; prefs.edit().putBoolean("hidden", it).apply()
                    if (screen == Screen.BROWSER && activeCategory == null) openDir(currentPath, browserTitle)
                }
                ToggleRow("Show Recent Files", "Display recents on Home", showRecents, colors) {
                    showRecents = it; prefs.edit().putBoolean("recents", it).apply(); refreshStats()
                }
                ToggleRow("Biometric Vault Unlock", "Fingerprint / Face unlock", vaultStatus.bioEnabled, colors) { en ->
                    val r = vault.setBiometric(en)
                    r.onSuccess { vaultStatus = vault.status(); toast(if (en) "Biometric enabled" else "Biometric disabled") }
                        .onFailure { toast(it.message ?: "Unlock Vault first") }
                }
                Spacer(Modifier.height(8.dp))
                Text("Accent Colour", color = colors.text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AccentPalettes.forEach { pal ->
                        val sel = pal.key == accentKey
                        Box(
                            Modifier.size(if (sel) 34.dp else 30.dp).clip(CircleShape)
                                .background(Brush.linearGradient(listOf(pal.p1, pal.p3)))
                                .then(if (sel) Modifier.border(3.dp, colors.text, CircleShape) else Modifier)
                                .clickable { accentKey = pal.key; prefs.edit().putString("accent", pal.key).apply() }
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surface2)
                        .clickable { FileActions.openAllFilesSettings(ctx) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("All Files Access", color = colors.text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("Open ›", color = colors.accent.p1, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surface2)
                        .clickable {
                            updateStatus = "Checking..."
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { FileActions.checkUpdate(ctx) }
                                r.onSuccess { info ->
                                    if (info.hasUpdate) { updateInfo = info; updateStatus = info.latestTag; showSettings = false }
                                    else { updateStatus = "Up to date"; toast("Latest version (v${info.currentVersion})") }
                                }.onFailure { updateStatus = "Retry ›"; toast(it.message ?: "Update check failed") }
                            }
                        }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Check for Updates", color = colors.text, fontWeight = FontWeight.Bold)
                        Text("Rustfiles v2.9.1 Native (Rust + Kotlin)", color = colors.muted, fontSize = 11.sp)
                    }
                    Text(updateStatus, color = colors.accent.p1, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // Built-in Wallpaper Gallery Picker (uses native Rust picture scan, zero external picker dependency)
    if (showWallpaperPicker) {
        ModalBottomSheet(onDismissRequest = { showWallpaperPicker = false }, containerColor = colors.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Choose Wallpaper", color = colors.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        try {
                            wallpaperPicker.launch(android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                                type = "image/*"
                            })
                        } catch (_: Throwable) {
                            toast("Using built-in gallery")
                        }
                    }) {
                        Text("Other App", color = colors.accent.p1, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                when {
                    wallpaperLoading -> Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.accent.p1)
                    }
                    wallpaperGallery.isEmpty() -> Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("No photos found on device", color = colors.muted, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text("Make sure All Files Access is granted.", color = colors.muted, fontSize = 12.sp)
                        }
                    }
                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(bottom = 12.dp)
                    ) {
                        items(wallpaperGallery, key = { it.path }) { img ->
                            Box(
                                Modifier
                                    .aspectRatio(0.78f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { applyWallpaperFromFile(img.path) }
                            ) {
                                EntryThumb(img, Modifier.fillMaxSize(), isCamo = false)
                            }
                        }
                    }
                }
            }
        }
    }

    // Sort Sheet
    if (showSort) {
        ModalBottomSheet(onDismissRequest = { showSort = false }, containerColor = colors.surface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
                Text("Sort Files By", color = colors.text, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(10.dp))
                SortKey.entries.forEach { k ->
                    val active = k == sortKey
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (active) colors.accent.p1.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable {
                                if (sortKey == k) sortAsc = !sortAsc else { sortKey = k; sortAsc = k == SortKey.NAME || k == SortKey.TYPE }
                                prefs.edit().putString("sort", sortKey.name).putBoolean("sort_asc", sortAsc).apply()
                                browserItems = sortEntries(browserItems); showSort = false
                            }.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(k.label, color = if (active) colors.accent.p1 else colors.text, fontWeight = FontWeight.Bold)
                        if (active) Text(if (sortAsc) "↑" else "↓", color = colors.accent.p1, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // Create Folder / File Dialog
    if (showCreate) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreate = false },
            containerColor = colors.surface,
            title = { Text(if (createIsFile) "New File" else "New Folder", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !createIsFile, onClick = { createIsFile = false }, label = { Text("Folder") })
                        FilterChip(selected = createIsFile, onClick = { createIsFile = true }, label = { Text("File") })
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text(if (createIsFile) "notes.txt" else "Projects") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    val clean = name.trim()
                    if (clean.isNotEmpty()) {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { if (createIsFile) RustCore.createFile(currentPath, clean) else RustCore.createFolder(currentPath, clean) }
                            if (r.startsWith("OK")) { toast("Created $clean"); showCreate = false; openDir(currentPath, browserTitle) }
                            else toast(r.removePrefix("ERR:"))
                        }
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } }
        )
    }

    // Rename Dialog
    renameTarget?.let { target ->
        var newName by remember { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = colors.surface,
            title = { Text("Rename", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { RustCore.renameEntry(target.path, newName.trim()) }
                        if (r.startsWith("OK")) { toast("Renamed"); renameTarget = null; openDir(currentPath, browserTitle) }
                        else toast(r.removePrefix("ERR:"))
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    // Details Dialog
    detailsTarget?.let { info ->
        AlertDialog(
            onDismissRequest = { detailsTarget = null },
            containerColor = colors.surface,
            title = { Text("Details", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Name: ${info.name}", color = colors.text, fontSize = 13.sp)
                    Text("Type: ${if (info.isDir) "Folder" else info.ext.uppercase().ifEmpty { "FILE" }}", color = colors.text, fontSize = 13.sp)
                    Text("Size: ${fmtSize(info.size)}", color = colors.text, fontSize = 13.sp)
                    if (info.isDir) Text("Items: ${info.itemCount}", color = colors.text, fontSize = 13.sp)
                    Text("Modified: ${fmtDate(info.modified)}", color = colors.text, fontSize = 13.sp)
                    Text("Path: ${info.path}", color = colors.muted, fontSize = 11.sp)
                }
            },
            confirmButton = { Button(onClick = { detailsTarget = null }) { Text("Close") } }
        )
    }

    // Vault Setup Dialog (password only — recovery key auto-generated, zero email)
    if (showVaultSetup) {
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showVaultSetup = false },
            containerColor = colors.surface,
            title = { Text("Create Private Vault", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("AES-128-GCM encrypted & hidden from all galleries. Reset using Biometrics or your generated 16-char Recovery Key.", color = colors.muted, fontSize = 12.sp)
                    OutlinedTextField(value = pw, onValueChange = { pw = it }, label = { Text("Password (min 4 chars)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    vault.setup(pw).onSuccess { code ->
                        showVaultSetup = false; recoveryCodeShown = code; vaultStatus = vault.status()
                    }.onFailure { toast(it.message ?: "Setup failed") }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showVaultSetup = false }) { Text("Cancel") } }
        )
    }

    // Recovery Key Dialog (no email — copy or write down)
    recoveryCodeShown?.let { code ->
        val clip = androidx.compose.ui.platform.LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { recoveryCodeShown = null; openVaultScreen() },
            containerColor = colors.surface,
            title = { Text("Save Recovery Key", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Use this key (or Biometrics) to reset your Vault password anytime without losing files.", color = colors.muted, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = colors.accent.p1)
                }
            },
            confirmButton = { Button(onClick = { recoveryCodeShown = null; openVaultScreen() }) { Text("Open Vault") } },
            dismissButton = {
                TextButton(onClick = {
                    clip.setText(androidx.compose.ui.text.AnnotatedString(code))
                    toast("Recovery key copied")
                }) { Text("Copy Key") }
            }
        )
    }

    // Vault Unlock Dialog (Password / Biometric / Reset via Biometric or Key ONLY)
    if (showVaultUnlock) {
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showVaultUnlock = false },
            containerColor = colors.surface,
            title = { Text("Unlock Private Vault", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = pw, onValueChange = { pw = it }, label = { Text("Vault Password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    if (vaultStatus.bioAvailable && vaultStatus.bioEnabled) {
                        OutlinedButton(onClick = {
                            vault.promptBiometric(activity, onSuccess = {
                                showVaultUnlock = false; vaultStatus = vault.status(); openVaultScreen()
                            }, onFallback = { if (it != null) toast(it) })
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.Fingerprint, null); Spacer(Modifier.width(6.dp)); Text("Use Fingerprint / Face")
                        }
                    }
                    TextButton(onClick = { showVaultUnlock = false; showVaultReset = true }) { Text("Forgot password? Reset with Biometric or Key") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (vault.unlock(pw)) {
                        showVaultUnlock = false; vaultStatus = vault.status(); openVaultScreen()
                    } else toast("Incorrect password")
                }) { Text("Unlock") }
            },
            dismissButton = { TextButton(onClick = { showVaultUnlock = false }) { Text("Cancel") } }
        )
    }

    // Vault Reset Dialog — ONLY Biometric OR 16-char Recovery Key
    if (showVaultReset) {
        var code by remember { mutableStateOf("") }
        var newPw by remember { mutableStateOf("") }
        var bioVerified by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showVaultReset = false },
            containerColor = colors.surface,
            title = { Text("Reset Vault Password", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Reset using either Biometrics or your 16-character Recovery Key.", color = colors.muted, fontSize = 12.sp)
                    if (vaultStatus.bioAvailable && vaultStatus.bioEnabled && !bioVerified) {
                        OutlinedButton(
                            onClick = {
                                vault.promptBiometric(activity, onSuccess = {
                                    bioVerified = true; toast("Verified! Enter your new password.")
                                }, onFallback = { if (it != null) toast(it) })
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Fingerprint, null); Spacer(Modifier.width(6.dp)); Text("Verify with Biometrics")
                        }
                    }
                    if (!bioVerified) {
                        OutlinedTextField(value = code, onValueChange = { code = it }, label = { Text("16-char Recovery Key") }, singleLine = true)
                    } else {
                        Text("✓ Identity verified via Biometrics", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedTextField(value = newPw, onValueChange = { newPw = it }, label = { Text("New Password (min 4 chars)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val res = if (bioVerified) vault.resetPasswordWithUnlockedDek(newPw)
                    else vault.resetPassword(code, newPw)
                    res.onSuccess { nc ->
                        showVaultReset = false; recoveryCodeShown = nc; vaultStatus = vault.status()
                    }.onFailure { toast(it.message ?: "Invalid recovery key") }
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { showVaultReset = false }) { Text("Cancel") } }
        )
    }

    // Update Available Dialog
    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { updateInfo = null },
            containerColor = colors.surface,
            title = { Text("Update to ${info.latestTag}", color = colors.text, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Current: v${info.currentVersion} → New: v${info.latestVersion} (${fmtSize(info.apkSize)})", color = colors.muted, fontSize = 12.sp)
                    if (info.notes.isNotBlank()) Text(info.notes, color = colors.text, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(enabled = !updateBusy, onClick = {
                    updateBusy = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { FileActions.downloadAndInstall(ctx, info.apkUrl) }
                        updateBusy = false
                        r.onSuccess { updateInfo = null }.onFailure { toast(it.message ?: "Download failed") }
                    }
                }) { Text(if (updateBusy) "Downloading..." else "Download & Install") }
            },
            dismissButton = { TextButton(onClick = { updateInfo = null }) { Text("Later") } }
        )
    }
}

@Composable
private fun IconBtn(icon: ImageVector, colors: RfColors, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .liquidPress(onClick = onClick, pressScaleX = 0.84f, pressScaleY = 0.82f)
            .rfCard(colors, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center
    ) {
        MorphIcon(icon = icon, tint = colors.text, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SmallBarBtn(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (danger) Color(0xFFF43F5E) else Color(0x28FFFFFF)
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
    }
}

@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean, colors: RfColors, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(sub, color = colors.muted, fontSize = 11.5.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = colors.accent.p1))
    }
}

@Composable
private fun FloatingBottomNav(
    colors: RfColors,
    activeIndex: Int,
    showCreate: Boolean,
    onHome: () -> Unit,
    onFiles: () -> Unit,
    onCreate: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(66.dp)
            .rfCard(colors, RoundedCornerShape(32.dp), fillTint = colors.navBg)
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            NavIcon(Icons.Rounded.Home, R.drawable.ic_camo_home, activeIndex == 0, colors, onHome)
            NavIcon(if (activeIndex == 1) Icons.Rounded.FolderOpen else Icons.Rounded.Folder, R.drawable.ic_camo_folder, activeIndex == 1, colors, onFiles)
            AnimatedVisibility(
                visible = showCreate,
                enter = fadeIn(LiquidPhysics.morphSpring()) + scaleIn(LiquidPhysics.tactileSpring(), initialScale = 0.4f),
                exit = fadeOut() + scaleOut(targetScale = 0.4f)
            ) {
                val useGlass = LocalGlassIcons.current
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .liquidPress(onClick = onCreate, pressScaleX = 0.80f, pressScaleY = 0.86f)
                        .clip(if (useGlass) RoundedCornerShape(14.dp) else CircleShape)
                        .then(
                            if (useGlass) Modifier
                            else Modifier
                                .background(Brush.linearGradient(listOf(colors.accent.p1, colors.accent.p3)))
                                .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (useGlass) {
                        Image(
                            painter = painterResource(R.drawable.ic_camo_add),
                            contentDescription = "Create",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Rounded.Add, null, tint = Color.White, modifier = Modifier.size(27.dp))
                    }
                }
            }
            NavIcon(Icons.Rounded.Settings, R.drawable.ic_camo_settings, false, colors, onSettings)
        }
    }
}

@Composable
private fun NavIcon(icon: ImageVector, camoIconRes: Int, active: Boolean, colors: RfColors, onClick: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val speed = LocalAnimSpeed.current
    val bounce = LocalBounciness.current
    val useGlass = LocalGlassIcons.current
    val bg by animateColorAsState(if (active) colors.accent.p1.copy(alpha = if (useGlass) 0.24f else 0.16f) else Color.Transparent, LiquidPhysics.morphSpring(reduced, speed, bounce), label = "nav_bg")
    val sc by animateFloatAsState(if (active) 1.14f else 1f, LiquidPhysics.tactileSpring(reduced, speed, bounce), label = "nav_sc")
    Box(
        Modifier.size(44.dp).scale(sc).clip(RoundedCornerShape(14.dp)).background(bg).liquidPress(onClick = onClick, pressScaleX = 0.84f, pressScaleY = 0.80f),
        contentAlignment = Alignment.Center
    ) {
        if (useGlass) {
            Image(
                painter = painterResource(camoIconRes),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
            )
        } else {
            MorphIcon(icon = icon, tint = if (active) colors.accent.p1 else colors.muted, modifier = Modifier.size(23.dp))
        }
    }
}

@Composable
private fun HomeView(
    colors: RfColors,
    storage: StorageInfo,
    breakdown: CategoryBreakdown,
    trashCount: Int,
    vaultStatus: VaultStatus,
    recents: List<FileEntry>,
    showRecents: Boolean,
    gridView: Boolean,
    gridCols: Int,
    onGrantPerm: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenCategory: (String, String) -> Unit,
    onOpenVault: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenCleanup: () -> Unit,
    onTapRecent: (FileEntry) -> Unit
) {
    val total = storage.totalBytes.coerceAtLeast(1L).toFloat()
    val pctAnim by animateFloatAsState((storage.usedPercent / 100.0).toFloat().coerceIn(0.03f, 1f), bouncySpring(), label = "hero_bar")

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!storage.hasPermission) {
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0x22F43F5E))
                        .border(1.dp, Color(0x55F43F5E), RoundedCornerShape(16.dp))
                        .clickable { onGrantPerm() }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Warning, null, tint = Color(0xFFF43F5E))
                    Spacer(Modifier.width(8.dp))
                    Text("Tap to grant All Files Access", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
        }
        item {
            val heroModifier = if (colors.isCamo) {
                Modifier.fillMaxWidth()
                    .liquidPress(onClick = onOpenStorage, pressScaleX = 0.96f, pressScaleY = 0.94f)
                    .rfCard(colors, RoundedCornerShape(28.dp))
                    .padding(20.dp)
            } else {
                Modifier.fillMaxWidth()
                    .liquidPress(onClick = onOpenStorage, pressScaleX = 0.96f, pressScaleY = 0.94f)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Brush.linearGradient(listOf(colors.accent.p1, colors.accent.p2, colors.accent.p3)))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(28.dp))
                    .padding(20.dp)
            }
            Column(heroModifier) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val useGlass = LocalGlassIcons.current
                    if (useGlass) {
                        Image(
                            painter = painterResource(R.drawable.ic_camo_folder),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(14.dp))
                        )
                    } else {
                        val badgeBg = if (colors.isDark) {
                            Brush.linearGradient(listOf(Color.White.copy(alpha = 0.26f), colors.accent.p3.copy(alpha = 0.55f)))
                        } else {
                            Brush.linearGradient(listOf(Color.White.copy(alpha = 0.92f), Color.White.copy(alpha = 0.72f)))
                        }
                        val iconTint = if (colors.isDark) Color.White else colors.accent.p2
                        Box(
                            Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(badgeBg)
                                .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Folder, null, tint = iconTint, modifier = Modifier.size(28.dp))
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text("Device Storage", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
                        Text("${fmtSize(storage.freeBytes)} free", color = if (colors.isCamo) Color(0xFF93C5FD) else Color.White.copy(alpha = 0.88f), fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${fmtSize(storage.usedBytes)} of ${fmtSize(storage.totalBytes)} used", color = Color.White.copy(alpha = 0.92f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("${storage.usedPercent.toInt()}%", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.20f))) {
                    val barBrush = if (colors.isCamo) {
                        Brush.horizontalGradient(listOf(Color(0xFF3B82F6), Color(0xFF67E8F9)))
                    } else {
                        Brush.horizontalGradient(listOf(Color(0xFF5EEAD4), Color(0xFF99F6E4)))
                    }
                    Box(Modifier.fillMaxWidth(pctAnim).fillMaxHeight().clip(CircleShape).background(barBrush))
                }
            }
        }
        item {
            data class CatMeta(val key: String, val title: String, val iconRes: Int?, val vec: ImageVector, val tint: Color, val bytes: Long)
            val cats = listOf(
                CatMeta("picture", "Picture", R.drawable.ic_camo_picture, Icons.Rounded.Image, Color(0xFFEC4899), breakdown.pictureBytes),
                CatMeta("video", "Video", R.drawable.ic_camo_video, Icons.Rounded.Videocam, Color(0xFFF97316), breakdown.videoBytes),
                CatMeta("audio", "Audio", R.drawable.ic_camo_audio, Icons.Rounded.MusicNote, Color(0xFF7C3AED), breakdown.audioBytes),
                CatMeta("docs", "Docs", R.drawable.ic_camo_docs, Icons.Rounded.Description, Color(0xFF4F46E5), breakdown.docsBytes),
                CatMeta("storage", "My File", R.drawable.ic_camo_folder, Icons.Rounded.Folder, Color(0xFF38BDF8), storage.usedBytes),
                CatMeta("apps", "Apps", R.drawable.ic_camo_apps, Icons.Rounded.Apps, Color(0xFF14B8A6), breakdown.appsBytes)
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cats.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { c ->
                            CategoryCard(c.title, fmtSize(c.bytes), (c.bytes / total).coerceIn(0f, 1f), c.iconRes, c.vec, c.tint, colors, Modifier.weight(1f)) {
                                if (c.key == "storage") onOpenStorage() else onOpenCategory(c.key, c.title)
                            }
                        }
                    }
                }
            }
        }
        item {
            QuickCard("Recents", "Recently modified files across storage", "Open", R.drawable.ic_camo_recents, Icons.Rounded.History, Color(0xFF0EA5E9), colors) {
                onOpenCategory("recents", "Recents")
            }
        }
        item {
            val vBadge = if (!vaultStatus.setup) "Setup" else if (vaultStatus.unlocked) "${vaultStatus.count} ${if (vaultStatus.count == 1) "item" else "items"}" else "Locked"
            QuickCard("Private Vault", "AES-128 encrypted • Hidden from apps", vBadge, R.drawable.ic_camo_vault, Icons.Rounded.Lock, colors.accent.p1, colors, onOpenVault)
        }
        item {
            QuickCard("Recycle Bin", "Restore or permanently delete", "$trashCount ${if (trashCount == 1) "item" else "items"}", R.drawable.ic_camo_trash, Icons.Rounded.DeleteOutline, Color(0xFFF43F5E), colors, onOpenTrash)
        }
        if (showRecents && recents.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent Files", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    Text("View All", color = colors.accent.p1, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.clickable { onOpenCategory("recents", "Recents") })
                }
            }
            items(recents, key = { it.path }) { entry ->
                FileRowCard(entry, colors, false, false, false, { onTapRecent(entry) }, {}, { _, _ -> })
            }
        }
    }
}

@Composable
private fun CategoryCard(title: String, sizeLabel: String, fraction: Float, iconRes: Int?, vecIcon: ImageVector, tint: Color, colors: RfColors, modifier: Modifier, onClick: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val speed = LocalAnimSpeed.current
    val bounce = LocalBounciness.current
    val sweep by animateFloatAsState(fraction * 360f, LiquidPhysics.morphSpring(reduced, speed, bounce), label = "ring")
    val pct = (fraction * 100).toInt()
    Row(
        modifier
            .liquidPress(onClick = onClick, pressScaleX = 0.93f, pressScaleY = 0.90f)
            .rfCard(colors, RoundedCornerShape(22.dp))
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (LocalGlassIcons.current && iconRes != null) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
            )
        } else {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
                Icon(vecIcon, title, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.text, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sizeLabel, color = colors.muted, fontSize = 10.5.sp, maxLines = 1)
        }
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                drawArc(colors.surface2, 0f, 360f, false, style = stroke, topLeft = Offset(2f, 2f), size = Size(size.width - 4f, size.height - 4f))
                drawArc(tint, -90f, sweep, false, style = stroke, topLeft = Offset(2f, 2f), size = Size(size.width - 4f, size.height - 4f))
            }
            Text(if (fraction > 0f && pct == 0) "<1%" else "$pct%", color = colors.text, fontSize = 7.5.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun QuickCard(title: String, sub: String, badge: String, iconRes: Int, vecIcon: ImageVector, tint: Color, colors: RfColors, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .liquidPress(onClick = onClick, pressScaleX = 0.95f, pressScaleY = 0.92f)
            .rfCard(colors, RoundedCornerShape(20.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (LocalGlassIcons.current) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(42.dp).clip(RoundedCornerShape(10.dp))
            )
        } else {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tint), contentAlignment = Alignment.Center) {
                Icon(vecIcon, title, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(sub, color = colors.muted, fontSize = 11.sp)
        }
        Box(Modifier.clip(CircleShape).background(tint.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
            Text(badge, color = tint, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun BrowserView(
    colors: RfColors,
    rootPath: String,
    currentPath: String,
    activeCategory: String?,
    items: List<FileEntry>,
    gridView: Boolean,
    gridCols: Int,
    showGridSlider: Boolean,
    sortKey: SortKey,
    sortAsc: Boolean,
    selectMode: Boolean,
    selectedPaths: Set<String>,
    deletingPaths: Set<String>,
    onCrumbClick: (String) -> Unit,
    onGridColsChange: (Int) -> Unit,
    onToggleSelect: () -> Unit,
    onOpenSort: () -> Unit,
    onItemClick: (FileEntry) -> Unit,
    onItemLongClick: (FileEntry) -> Unit,
    onAction: (String, FileEntry) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        // Breadcrumbs
        if (activeCategory == null && currentPath.startsWith(rootPath)) {
            val rel = currentPath.removePrefix(rootPath).split("/").filter { it.isNotEmpty() }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                var acc = rootPath
                CrumbChip("Internal", rel.isEmpty(), colors) { onCrumbClick(rootPath) }
                rel.forEachIndexed { idx, seg ->
                    acc += "/$seg"
                    val target = acc
                    Text("›", color = colors.muted)
                    CrumbChip(seg, idx == rel.lastIndex, colors) { onCrumbClick(target) }
                }
            }
        }
        // Toolbar (Recents segmented bar removed — Recents now lives on Home)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${items.size} items", color = colors.muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            SmallPill(if (selectMode) "Done" else "Select", colors, onToggleSelect)
            Spacer(Modifier.width(6.dp))
            SmallPill("${sortKey.label} ${if (sortAsc) "↑" else "↓"}", colors, onOpenSort)
        }
        AnimatedVisibility(visible = gridView && showGridSlider) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(14.dp)).background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Grid", color = colors.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Slider(value = gridCols.toFloat(), onValueChange = { onGridColsChange(it.toInt().coerceIn(2, 5)) }, valueRange = 2f..5f, steps = 2, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                Text("$gridCols cols", color = colors.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("No files found", color = colors.muted) }
        } else if (gridView) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridCols),
                contentPadding = PaddingValues(bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(items, key = { it.path }) { entry ->
                    AnimatedVisibility(
                        visible = entry.path !in deletingPaths,
                        exit = fadeOut() + scaleOut(targetScale = 0.8f)
                    ) {
                        FileGridCard(entry, colors, selectMode, entry.path in selectedPaths, { onItemClick(entry) }, { onItemLongClick(entry) }, onAction)
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 110.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                items(items, key = { it.path }) { entry ->
                    AnimatedVisibility(
                        visible = entry.path !in deletingPaths,
                        exit = fadeOut() + scaleOut(targetScale = 0.85f) + androidx.compose.animation.shrinkVertically()
                    ) {
                        FileRowCard(entry, colors, selectMode, entry.path in selectedPaths, false, { onItemClick(entry) }, { onItemLongClick(entry) }, onAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun CrumbChip(label: String, active: Boolean, colors: RfColors, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape).background(if (active) colors.accent.p1.copy(alpha = 0.16f) else colors.surface2)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(label, color = if (active) colors.accent.p1 else colors.muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SmallPill(label: String, colors: RfColors, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape).background(colors.surface).border(1.dp, colors.border, CircleShape)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(label, color = colors.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun EntryThumb(entry: FileEntry, modifier: Modifier, isCamo: Boolean = false) {
    val ctx = LocalContext.current
    var frames by remember(entry.path, entry.modified, entry.itemCount) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var frameIdx by remember { mutableIntStateOf(0) }
    val ext = entry.ext.lowercase()
    val hasDynamicThumb = if (entry.isDir) entry.itemCount > 0 else (ext in IMG_EXTS || ext in VID_EXTS || ext == "pdf" || ext == "apk")

    LaunchedEffect(entry.path, entry.modified, entry.itemCount) {
        if (hasDynamicThumb) frames = withContext(Dispatchers.IO) { ThumbEngine.loadFrames(ctx, entry) }
    }
    LaunchedEffect(frames.size, entry.isDir) {
        if (!entry.isDir && frames.size > 1) {
            while (true) { delay(1200); frameIdx = (frameIdx + 1) % frames.size }
        }
    }

    val bg = when {
        entry.isDir && entry.itemCount == 0 -> Color(0xFF94A3B8)
        entry.isDir -> Color(0xFFF59E0B)
        ext in IMG_EXTS -> Color(0xFFEC4899)
        ext in VID_EXTS -> Color(0xFFF97316)
        ext in AUD_EXTS -> Color(0xFF7C3AED)
        ext == "apk" -> Color(0xFF14B8A6)
        else -> Color(0xFF6366F1)
    }
    Box(modifier.clip(RoundedCornerShape(13.dp)).background(bg), contentAlignment = Alignment.Center) {
        if (entry.isDir && frames.isNotEmpty()) {
            // Dynamic 2x2 folder content mosaic preview!
            if (frames.size == 1) {
                Image(bitmap = frames[0].asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Column(Modifier.fillMaxSize().padding(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Image(bitmap = frames[0].asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)))
                        if (frames.size > 1) Image(bitmap = frames[1].asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)))
                    }
                    if (frames.size > 2) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Image(bitmap = frames[2].asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)))
                            if (frames.size > 3) Image(bitmap = frames[3].asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)))
                        }
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(2.dp).size(14.dp).clip(CircleShape).background(Color(0xBBF59E0B)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Folder, null, tint = Color.White, modifier = Modifier.size(9.dp))
            }
        } else if (frames.isNotEmpty()) {
            Image(bitmap = frames[frameIdx % frames.size].asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else if (isCamo) {
            val camoRes = when {
                entry.isDir -> R.drawable.ic_camo_folder
                ext in IMG_EXTS -> R.drawable.ic_camo_picture
                ext in VID_EXTS -> R.drawable.ic_camo_video
                ext in AUD_EXTS -> R.drawable.ic_camo_audio
                ext == "apk" -> R.drawable.ic_camo_apps
                else -> R.drawable.ic_camo_docs
            }
            Image(
                painter = painterResource(camoRes),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(2.dp)
            )
        } else {
            val icon = when {
                entry.isDir && entry.itemCount == 0 -> Icons.Rounded.FolderOpen
                entry.isDir -> Icons.Rounded.Folder
                ext in IMG_EXTS -> Icons.Rounded.Image
                ext in VID_EXTS -> Icons.Rounded.Videocam
                ext in AUD_EXTS -> Icons.Rounded.MusicNote
                else -> Icons.Rounded.Description
            }
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        if (ext in VID_EXTS) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
        if (!entry.isDir && ext.isNotEmpty() && ext !in IMG_EXTS) {
            Box(Modifier.align(Alignment.BottomStart).padding(3.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xAA000000)).padding(horizontal = 4.dp, vertical = 1.dp)) {
                Text(ext.take(4).uppercase(), color = Color.White, fontSize = 7.5.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRowCard(
    entry: FileEntry,
    colors: RfColors,
    selectMode: Boolean,
    selected: Boolean,
    isVault: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAction: (String, FileEntry) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .liquidPress(onClick = onClick, onLongClick = onLongClick, pressScaleX = 0.96f, pressScaleY = 0.93f)
            .rfCard(
                colors = colors,
                shape = RoundedCornerShape(20.dp),
                fillTint = if (selected) colors.accent.p1.copy(alpha = 0.16f) else null
            )
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectMode) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(if (selected) colors.accent.p1 else colors.surface2), contentAlignment = Alignment.Center) {
                if (selected) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
            Spacer(Modifier.width(8.dp))
        }
        EntryThumb(entry, Modifier.size(44.dp), isCamo = LocalGlassIcons.current)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, color = colors.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (entry.isDir) "${entry.itemCount} items" else "${entry.ext.uppercase().ifEmpty { "FILE" }} • ${fmtSize(entry.size)}", color = colors.muted, fontSize = 11.sp)
        }
        if (!selectMode && !isVault) {
            Box {
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreVert, null, tint = colors.muted) }
                AnchoredFileMenu(menuOpen, entry, onDismiss = { menuOpen = false }, onAction = { menuOpen = false; onAction(it, entry) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridCard(
    entry: FileEntry,
    colors: RfColors,
    selectMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAction: (String, FileEntry) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .liquidPress(onClick = onClick, onLongClick = onLongClick, pressScaleX = 0.93f, pressScaleY = 0.90f)
            .rfCard(
                colors = colors,
                shape = RoundedCornerShape(20.dp),
                fillTint = if (selected) colors.accent.p1.copy(alpha = 0.16f) else null
            )
            .padding(7.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.08f)) {
            EntryThumb(entry, Modifier.fillMaxSize(), isCamo = LocalGlassIcons.current)
            if (selectMode) {
                Box(Modifier.align(Alignment.TopStart).padding(5.dp).size(20.dp).clip(CircleShape).background(if (selected) colors.accent.p1 else Color(0x88000000)), contentAlignment = Alignment.Center) {
                    if (selected) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(13.dp))
                }
            } else {
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x88000000)).clickable { menuOpen = true }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.MoreVert, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                    AnchoredFileMenu(menuOpen, entry, onDismiss = { menuOpen = false }, onAction = { menuOpen = false; onAction(it, entry) })
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(entry.name, color = colors.text, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(if (entry.isDir) "${entry.itemCount} items" else fmtSize(entry.size), color = colors.muted, fontSize = 9.5.sp, maxLines = 1)
    }
}

@Composable
private fun AnchoredFileMenu(expanded: Boolean, entry: FileEntry, onDismiss: () -> Unit, onAction: (String) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("Open") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) }, onClick = { onAction("open") })
        if (!entry.isDir) {
            DropdownMenuItem(text = { Text("Open With") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Launch, null) }, onClick = { onAction("openWith") })
            DropdownMenuItem(text = { Text("Share") }, leadingIcon = { Icon(Icons.Rounded.Share, null) }, onClick = { onAction("share") })
            DropdownMenuItem(text = { Text("Move to Vault") }, leadingIcon = { Icon(Icons.Rounded.Lock, null) }, onClick = { onAction("vault") })
            if (entry.ext.equals("zip", ignoreCase = true)) {
                DropdownMenuItem(text = { Text("Extract ZIP") }, leadingIcon = { Icon(Icons.Rounded.Unarchive, null) }, onClick = { onAction("unzip") })
            }
        }
        DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { onAction("rename") })
        DropdownMenuItem(text = { Text("Compress (ZIP)") }, leadingIcon = { Icon(Icons.Rounded.FolderZip, null) }, onClick = { onAction("zip") })
        DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = { onAction("copy") })
        DropdownMenuItem(text = { Text("Move") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, null) }, onClick = { onAction("move") })
        DropdownMenuItem(text = { Text("Details") }, leadingIcon = { Icon(Icons.Rounded.Info, null) }, onClick = { onAction("details") })
        DropdownMenuItem(text = { Text("Recycle Bin", color = Color(0xFFF43F5E)) }, leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = Color(0xFFF43F5E)) }, onClick = { onAction("trash") })
    }
}

@Composable
private fun CleanupView(
    colors: RfColors,
    report: CleanupReport?,
    loading: Boolean,
    onRescan: () -> Unit,
    onTrash: (FileEntry) -> Unit
) {
    val tabs = listOf("All", "Large", "Duplicates", "Empty", "Images", "Videos", "Audio", "Docs", "APKs")
    var activeTab by remember { mutableStateOf("All") }

    fun matchesType(ext: String, tab: String): Boolean {
        val e = ext.lowercase()
        return when (tab) {
            "Images" -> e in IMG_EXTS
            "Videos" -> e in VID_EXTS
            "Audio" -> e in AUD_EXTS
            "Docs" -> e in TXT_EXTS || e == "pdf" || e == "doc" || e == "docx" || e == "xls" || e == "xlsx" || e == "ppt" || e == "pptx"
            "APKs" -> e == "apk" || e == "apks" || e == "xapk"
            else -> true
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (report != null) "Reclaimable: ${fmtSize(report.reclaimableBytes)}" else "Scanning storage...",
                color = colors.muted, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)
            )
            SmallPill("Rescan", colors, onRescan)
        }
        // All + File Type Filter Tabs
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            tabs.forEach { tab ->
                val sel = activeTab == tab
                Box(
                    Modifier
                        .liquidPress(onClick = { activeTab = tab }, pressScaleX = 0.90f, pressScaleY = 0.88f)
                        .clip(CircleShape)
                        .background(if (sel) colors.accent.p1 else colors.surface2)
                        .border(1.dp, if (sel) Color.Transparent else colors.border, CircleShape)
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Text(tab, color = if (sel) Color.White else colors.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (loading || report == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = colors.accent.p1) }
        } else {
            val isTypeTab = activeTab in listOf("Images", "Videos", "Audio", "Docs", "APKs")
            val filteredLarge = report.largeFiles.filter { !isTypeTab || matchesType(it.ext, activeTab) }
            val filteredDups = report.duplicateGroups.mapNotNull { g ->
                val f = g.filter { !isTypeTab || matchesType(it.ext, activeTab) }
                if (f.size >= 2) f else null
            }
            val showLarge = activeTab == "All" || activeTab == "Large" || isTypeTab
            val showDups = activeTab == "All" || activeTab == "Duplicates" || isTypeTab
            val showEmpty = activeTab == "All" || activeTab == "Empty"

            LazyColumn(contentPadding = PaddingValues(bottom = 104.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (showLarge) {
                    item {
                        Text("Large Files (>50 MB) • ${filteredLarge.size}", color = colors.text, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    }
                    if (filteredLarge.isEmpty()) item { Text("None found", color = colors.muted, fontSize = 12.sp) }
                    items(filteredLarge, key = { "lf_${it.path}" }) { e ->
                        Row(Modifier.fillMaxWidth().rfCard(colors, RoundedCornerShape(16.dp)).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            EntryThumb(e, Modifier.size(40.dp), isCamo = LocalGlassIcons.current)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.name, color = colors.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(fmtSize(e.size), color = colors.muted, fontSize = 11.sp)
                            }
                            TextButton(onClick = { onTrash(e) }) { Text("Trash", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold) }
                        }
                    }
                }
                if (showDups) {
                    item {
                        Spacer(Modifier.height(6.dp))
                        Text("Duplicate Groups • ${filteredDups.size}", color = colors.text, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    }
                    if (filteredDups.isEmpty()) item { Text("No duplicates detected", color = colors.muted, fontSize = 12.sp) }
                    items(filteredDups.size) { idx ->
                        val group = filteredDups[idx]
                        Column(Modifier.fillMaxWidth().rfCard(colors, RoundedCornerShape(16.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${group.size}× copies • ${fmtSize(group.firstOrNull()?.size ?: 0)}", color = colors.accent.p1, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            group.forEachIndexed { gi, f ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(f.name, color = colors.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    if (gi > 0) TextButton(onClick = { onTrash(f) }) { Text("Remove", color = Color(0xFFF43F5E), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                }
                            }
                        }
                    }
                }
                if (showEmpty) {
                    item {
                        Spacer(Modifier.height(6.dp))
                        Text("Empty Folders • ${report.emptyDirs.size}", color = colors.text, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    }
                    if (report.emptyDirs.isEmpty()) item { Text("No empty folders", color = colors.muted, fontSize = 12.sp) }
                    items(report.emptyDirs, key = { "ed_${it.path}" }) { d ->
                        Row(Modifier.fillMaxWidth().rfCard(colors, RoundedCornerShape(16.dp)).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (LocalGlassIcons.current) {
                                Image(painterResource(R.drawable.ic_camo_folder), null, modifier = Modifier.size(28.dp))
                            } else {
                                Icon(Icons.Rounded.FolderOpen, null, tint = colors.muted)
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(d.name, color = colors.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            TextButton(onClick = { onTrash(d) }) { Text("Trash", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashView(colors: RfColors, items: List<TrashEntry>, onEmpty: () -> Unit, onRestore: (String) -> Unit, onDelete: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${items.size} trashed items", color = colors.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onEmpty) { Text("Empty Bin", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold) }
        }
        if (items.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Recycle Bin is empty", color = colors.muted) }
        else LazyColumn(contentPadding = PaddingValues(bottom = 104.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            items(items, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surface).border(1.dp, colors.border, RoundedCornerShape(18.dp)).padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                    val useGlass = LocalGlassIcons.current
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (useGlass) Color.Transparent else Color(0xFFF43F5E)), contentAlignment = Alignment.Center) {
                        if (useGlass) {
                            Image(painterResource(if (e.isDir) R.drawable.ic_camo_folder else R.drawable.ic_camo_trash), null, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(if (e.isDir) Icons.Rounded.Folder else Icons.Rounded.DeleteOutline, null, tint = Color.White)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.name, color = colors.text, fontWeight = FontWeight.Bold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (e.isDir) "Folder" else fmtSize(e.size), color = colors.muted, fontSize = 11.sp)
                    }
                    TextButton(onClick = { onRestore(e.id) }) { Text("Restore", color = Color(0xFF14B8A6), fontWeight = FontWeight.Bold) }
                    TextButton(onClick = { onDelete(e.id) }) { Text("Delete", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@Composable
private fun VaultView(colors: RfColors, vault: VaultManager, items: List<VaultItem>, onLock: () -> Unit, onPreview: (VaultItem) -> Unit, onRestore: (String) -> Unit, onDelete: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${items.size} encrypted file(s)", color = colors.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            SmallPill("Lock", colors, onLock)
        }
        if (items.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Vault is empty — hide files via ⋮ → Move to Vault", color = colors.muted) }
        else LazyColumn(contentPadding = PaddingValues(bottom = 104.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            items(items, key = { it.id }) { item ->
                var thumb by remember(item.id) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(item.id) { if (item.ext.lowercase() in IMG_EXTS) thumb = withContext(Dispatchers.IO) { vault.decodeThumb(item) } }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surface).border(1.dp, colors.border, RoundedCornerShape(18.dp))
                        .clickable { onPreview(item) }.padding(11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val useGlass = LocalGlassIcons.current
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(if (useGlass && thumb == null) Color.Transparent else colors.accent.p1), contentAlignment = Alignment.Center) {
                        if (thumb != null) Image(thumb!!.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else if (useGlass) Image(painterResource(R.drawable.ic_camo_vault), null, modifier = Modifier.fillMaxSize())
                        else Icon(Icons.Rounded.Lock, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = colors.text, fontWeight = FontWeight.Bold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("AES-128 • ${fmtSize(item.size)}", color = colors.muted, fontSize = 11.sp)
                    }
                    TextButton(onClick = { onRestore(item.id) }) { Text("Unhide", color = Color(0xFF14B8A6), fontWeight = FontWeight.Bold) }
                    TextButton(onClick = { onDelete(item.id) }) { Text("Delete", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UniversalPagerViewer(
    items: List<FileEntry>,
    startIndex: Int,
    colors: RfColors,
    onClose: () -> Unit,
    onShare: (FileEntry) -> Unit,
    onOpenExternal: (FileEntry) -> Unit
) {
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))) { items.size }
    val curItem = items.getOrNull(pager.currentPage)
    Box(Modifier.fillMaxSize().background(Color(0xFA090814)).statusBarsPadding().navigationBarsPadding()) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            val item = items[page]
            val ext = item.ext.lowercase()
            val isActive = pager.currentPage == page
            when {
                ext in IMG_EXTS -> {
                    var bmp by remember(item.path) { mutableStateOf<Bitmap?>(null) }
                    var scale by remember { mutableFloatStateOf(1f) }
                    var offset by remember { mutableStateOf(Offset.Zero) }
                    LaunchedEffect(item.path) {
                        bmp = withContext(Dispatchers.IO) {
                            runCatching {
                                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                android.graphics.BitmapFactory.decodeFile(item.path, bounds)
                                val sample = (maxOf(bounds.outWidth, bounds.outHeight) / 1600).coerceAtLeast(1)
                                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                                android.graphics.BitmapFactory.decodeFile(item.path, opts)
                            }.getOrNull()
                        }
                    }
                    Box(
                        Modifier.fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { scale = if (scale > 1.2f) 1f else 2.5f; offset = Offset.Zero })
                            }
                            .pointerInput(scale) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val next = (scale * zoom).coerceIn(1f, 4f)
                                    scale = next
                                    offset = if (next > 1.05f) offset + pan else Offset.Zero
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (bmp != null) {
                            Image(
                                bmp!!.asImageBitmap(), null, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
                            )
                        } else CircularProgressIndicator(color = Color.White)
                    }
                }
                ext in VID_EXTS -> {
                    var skipLabel by remember { mutableStateOf<String?>(null) }
                    var videoRef by remember { mutableStateOf<VideoView?>(null) }
                    LaunchedEffect(skipLabel) {
                        if (skipLabel != null) { delay(750); skipLabel = null }
                    }
                    LaunchedEffect(isActive) {
                        if (!isActive) runCatching { videoRef?.pause() }
                    }
                    Box(
                        Modifier.fillMaxSize().pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = { pos ->
                                    val vv = videoRef ?: return@detectTapGestures
                                    val delta = if (pos.x < size.width / 2f) -10_000 else 10_000
                                    val next = (vv.currentPosition + delta).coerceIn(0, vv.duration.coerceAtLeast(0))
                                    vv.seekTo(next)
                                    skipLabel = if (delta < 0) "⏪ -10s" else "⏩ +10s"
                                },
                                onTap = {
                                    val vv = videoRef ?: return@detectTapGestures
                                    if (vv.isPlaying) vv.pause() else vv.start()
                                }
                            )
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isActive) {
                            AndroidView(
                                factory = { ctx ->
                                    VideoView(ctx).apply {
                                        setVideoURI(Uri.fromFile(File(item.path)))
                                        setMediaController(android.widget.MediaController(ctx).also { it.setAnchorView(this) })
                                        start()
                                        videoRef = this
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            EntryThumb(item, Modifier.size(180.dp))
                        }
                        AnimatedVisibility(visible = skipLabel != null, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                            Box(Modifier.clip(CircleShape).background(Color(0xBB000000)).padding(horizontal = 22.dp, vertical = 12.dp)) {
                                Text(skipLabel ?: "", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                }
                ext in AUD_EXTS -> {
                    var playing by remember { mutableStateOf(false) }
                    val player = remember(item.path) {
                        runCatching { MediaPlayer().apply { setDataSource(item.path); prepare() } }.getOrNull()
                    }
                    LaunchedEffect(isActive) {
                        if (isActive) { runCatching { player?.start(); playing = true } }
                        else { runCatching { player?.pause(); playing = false } }
                    }
                    DisposableEffect(item.path) { onDispose { runCatching { player?.stop(); player?.release() } } }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            Modifier.padding(24.dp).clip(RoundedCornerShape(28.dp)).background(Color(0xFF1A1830)).padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(Modifier.size(96.dp).clip(CircleShape).background(Brush.linearGradient(listOf(colors.accent.p1, Color(0xFFEC4899)))), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.MusicNote, null, tint = Color.White, modifier = Modifier.size(44.dp))
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(item.name, color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                            Text(fmtSize(item.size), color = Color(0xFFB4B0D6), fontSize = 12.sp)
                            Spacer(Modifier.height(14.dp))
                            Button(onClick = {
                                if (player?.isPlaying == true) { player.pause(); playing = false }
                                else { player?.start(); playing = true }
                            }) { Text(if (playing) "Pause" else "Play") }
                        }
                    }
                }
                ext in TXT_EXTS -> {
                    var content by remember(item.path) { mutableStateOf("Loading...") }
                    LaunchedEffect(item.path) {
                        content = withContext(Dispatchers.IO) { RustCore.readTextPreview(item.path) }
                    }
                    Text(
                        content.ifEmpty { "(Empty file)" },
                        color = Color(0xFFE2E8F0),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        modifier = Modifier.fillMaxSize().padding(top = 68.dp, start = 14.dp, end = 14.dp, bottom = 20.dp)
                            .clip(RoundedCornerShape(14.dp)).background(Color(0xFF17162A)).verticalScroll(rememberScrollState()).padding(14.dp)
                    )
                }
                else -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                            EntryThumb(item, Modifier.size(160.dp), isCamo = LocalGlassIcons.current)
                            Spacer(Modifier.height(16.dp))
                            Text(item.name, color = Color.White, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, fontSize = 16.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("${ext.uppercase().ifEmpty { "FILE" }} • ${fmtSize(item.size)}", color = Color(0xFFB4B0D6), fontSize = 12.5.sp)
                            Spacer(Modifier.height(18.dp))
                            Button(onClick = { onOpenExternal(item) }) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null); Spacer(Modifier.width(6.dp)); Text("Open With App")
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onClose, colors = ButtonDefaults.buttonColors(containerColor = Color(0x44000000))) { Text("Close", color = Color.White) }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(curItem?.name ?: "", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${pager.currentPage + 1} / ${items.size} • Swipe", color = Color(0xCCFFFFFF), fontSize = 10.sp)
            }
            if (curItem != null) {
                Button(onClick = { onShare(curItem) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0x44000000))) { Text("Share", color = Color.White) }
            }
        }
    }
}
