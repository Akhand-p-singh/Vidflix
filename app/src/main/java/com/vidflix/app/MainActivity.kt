package com.vidflix.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContent { VidflixTheme { App(resumeTick.intValue) } }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

sealed interface Screen {
    data object Search : Screen
    data object Stream : Screen
    data object Private : Screen
    data object Music : Screen
    data class Folder(val dir: String, val name: String) : Screen
    data class Playlist(val name: String) : Screen
}

// Full path of the folder a file sits in. Two folders with the same name stay separate.
val MediaItem.dir: String get() = path.substringBeforeLast('/')

// Which items are ticked in multi-select mode.
class Selection {
    var paths by mutableStateOf(emptySet<String>())
    var shown: List<MediaItem> = emptyList()
    val active: Boolean get() = paths.isNotEmpty()

    fun toggle(m: MediaItem) {
        paths = if (m.path in paths) paths - m.path else paths + m.path
    }

    fun selectAll() {
        paths = shown.map { it.path }.toSet()
    }

    fun clear() {
        if (paths.isNotEmpty()) paths = emptySet()
    }
}

fun mediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_AUDIO,
        Manifest.permission.POST_NOTIFICATIONS
    ) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

fun hasMediaPermission(ctx: Context): Boolean = ctx.checkSelfPermission(
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE
) == PackageManager.PERMISSION_GRANTED

// Android 10 and older need storage write access before the app can delete a file.
fun needsWritePermission(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < 30 &&
        ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

@Composable
fun App(resumeTick: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(hasMediaPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasMediaPermission(ctx) }

    var videos by remember { mutableStateOf(emptyList<MediaItem>()) }
    var music by remember { mutableStateOf(emptyList<MediaItem>()) }
    var reload by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var screen by remember { mutableStateOf<Screen?>(null) }
    var actionItem by remember { mutableStateOf<MediaItem?>(null) }
    var confirmList by remember { mutableStateOf<List<MediaItem>?>(null) }
    var pendingPaths by rememberSaveable { mutableStateOf("") }
    var pendingVault by rememberSaveable { mutableStateOf<String?>(null) }
    val sel = remember { Selection() }
    val byPath = remember(videos, music) { (videos + music).associateBy { it.path } }

    LaunchedEffect(granted, reload, resumeTick) {
        if (granted) {
            videos = withContext(Dispatchers.IO) { MediaRepo.videos(ctx) }
            music = withContext(Dispatchers.IO) { MediaRepo.music(ctx) }
        }
    }

    // leaving a screen ends multi-select
    LaunchedEffect(screen, tab) { sel.clear() }

    // Result of Android's own "Allow Vidflix to delete?" popup (Android 11+).
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        val vault = pendingVault
        if (res.resultCode == Activity.RESULT_OK) {
            Prefs.forgetAll(pendingPaths.split("\n").filter { it.isNotEmpty() })
        } else if (vault != null) {
            File(vault).delete()
            ctx.toast("Move cancelled")
        }
        pendingPaths = ""
        pendingVault = null
        sel.clear()
        reload++
    }

    val writeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        ctx.toast(if (ok) "Access allowed. Please try again" else "Storage access is needed for this")
    }

    // Removes the original files. vaultPath is set when this is part of "Move to Private".
    val removeOriginals: (List<MediaItem>, String?) -> Unit = { list, vaultPath ->
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                pendingPaths = list.joinToString("\n") { it.path }
                pendingVault = vaultPath
                val sender = MediaStore.createDeleteRequest(
                    ctx.contentResolver, list.map { it.uri }
                ).intentSender
                deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (e: Exception) {
                pendingPaths = ""
                pendingVault = null
                ctx.toast(
                    if (vaultPath != null) "Copied to Private, but the original could not be removed"
                    else "Could not delete"
                )
            }
        } else {
            scope.launch {
                val done = withContext(Dispatchers.IO) { list.filter { deleteLegacy(ctx, it) } }
                Prefs.forgetAll(done.map { it.path })
                if (vaultPath != null) {
                    if (done.isEmpty()) ctx.toast("Copied to Private, but the original could not be removed")
                } else {
                    ctx.toast(
                        if (done.size == list.size) "Deleted"
                        else "Deleted ${done.size} of ${list.size}"
                    )
                }
                sel.clear()
                reload++
            }
        }
    }

    val moveToPrivate: (MediaItem) -> Unit = { item ->
        if (!Prefs.hasPin()) {
            ctx.toast("Open Private from Home and create a PIN first")
        } else if (needsWritePermission(ctx)) {
            writeLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            scope.launch {
                ctx.toast("Moving to Private…")
                val copy = withContext(Dispatchers.IO) { PrivateVault.copyIn(ctx, item) }
                if (copy == null) {
                    ctx.toast("Could not move this file")
                } else {
                    removeOriginals(listOf(item), copy.path)
                }
            }
        }
    }

    // Android 11+ shows its own confirmation, so the app only asks on older versions.
    val askDelete: (List<MediaItem>) -> Unit = { list ->
        if (list.isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= 30) removeOriginals(list, null) else confirmList = list
        }
    }

    BackHandler(enabled = sel.active || screen != null || tab != 0) {
        if (sel.active) sel.clear() else if (screen != null) screen = null else tab = 0
    }

    val tabs = listOf(
        "Home" to Icons.Default.Home,
        "Videos" to Icons.Default.Movie,
        "Playlists" to Icons.Default.PlaylistPlay,
        "Folders" to Icons.Default.Folder,
        "Settings" to Icons.Default.Settings
    )

    Scaffold(
        bottomBar = {
            if (screen == null) {
                NavigationBar {
                    tabs.forEachIndexed { i, t ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Icon(t.second, t.first) },
                            label = { Text(t.first, fontSize = 10.sp) }
                        )
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val onMenu: (MediaItem) -> Unit = { actionItem = it }
            val open: (Screen) -> Unit = { screen = it }
            val back: () -> Unit = { screen = null }

            if (!granted) {
                PermissionScreen { permLauncher.launch(mediaPermissions()) }
            } else when (val s = screen) {
                null -> when (tab) {
                    0 -> HomeScreen(videos, open, onMenu)
                    1 -> VideosScreen(videos, open, onMenu, sel)
                    2 -> PlaylistsScreen(byPath, open, onMenu, sel)
                    3 -> FoldersScreen(videos, open, askDelete)
                    else -> SettingsScreen()
                }
                Screen.Search -> SearchScreen(videos + music, back, onMenu, sel)
                Screen.Stream -> StreamScreen(back)
                Screen.Private -> PrivateScreen(back)
                Screen.Music -> Column {
                    Header("Music", back)
                    MediaList(music, onMenu, sel)
                }
                is Screen.Folder -> Column {
                    Header(s.name, back)
                    MediaList(videos.filter { it.dir == s.dir }, onMenu, sel)
                }
                is Screen.Playlist -> Column {
                    val v = Prefs.version
                    Header(s.name, back)
                    MediaList(Prefs.playlists()[s.name].orEmpty().mapNotNull { byPath[it] }, onMenu, sel)
                }
            }

            if (granted && sel.active) {
                SelectionBar(
                    count = sel.paths.size,
                    onClose = { sel.clear() },
                    onSelectAll = { sel.selectAll() },
                    onDelete = { askDelete(sel.paths.mapNotNull { byPath[it] }) }
                )
            }
        }
    }

    actionItem?.let { item ->
        ItemActions(
            item = item,
            playlist = (screen as? Screen.Playlist)?.name,
            onDismiss = { actionItem = null },
            onPrivate = moveToPrivate,
            onDelete = { askDelete(listOf(it)) }
        )
    }

    confirmList?.let { list ->
        val one = list.size == 1
        ConfirmDialog(
            title = when {
                !one -> "Delete ${list.size} items?"
                list[0].isAudio -> "Delete this song?"
                else -> "Delete this video?"
            },
            text = if (one) "It will be removed from your phone for good. This cannot be undone."
            else "They will be removed from your phone for good. This cannot be undone.",
            confirm = "Delete",
            onConfirm = {
                confirmList = null
                if (needsWritePermission(ctx)) {
                    writeLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else {
                    removeOriginals(list, null)
                }
            },
            onDismiss = { confirmList = null }
        )
    }
}

@Composable
fun SelectionBar(count: Int, onClose: () -> Unit, onSelectAll: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Cancel selection") }
        Text(
            "$count selected", fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onSelectAll) { Icon(Icons.Default.DoneAll, "Select all") }
        IconButton(onClick = onDelete) {
            Icon(Icons.Default.Delete, "Delete selected", tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun PermissionScreen(onGrant: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(72.dp))
        Text("Vidflix needs access to your videos and music", fontSize = 16.sp)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onGrant) { Text("Allow access") }
    }
}

@Composable
fun Header(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
        } else {
            Spacer(Modifier.width(8.dp))
        }
        Text(
            title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        actions()
    }
}

@Composable
fun Empty(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Thumb(item: MediaItem, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val v = Prefs.version
    val bmp by produceState<Bitmap?>(null, item.path) {
        if (!item.isAudio) value = withContext(Dispatchers.IO) { Thumbs.load(ctx, item) }
    }
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(
                if (item.isAudio) Icons.Default.MusicNote else Icons.Default.Movie,
                null, tint = MaterialTheme.colorScheme.primary
            )
        }
        val pos = Prefs.position(item.path)
        if (pos > 0 && item.durationMs > 0) {
            Box(
                Modifier.align(Alignment.BottomStart)
                    .fillMaxWidth((pos.toFloat() / item.durationMs).coerceIn(0f, 1f))
                    .height(3.dp).background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

// checked = null means normal mode; true/false shows a tick circle for multi-select.
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaRow(
    item: MediaItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    checked: Boolean? = null,
    trailing: @Composable () -> Unit = {}
) {
    val v = Prefs.version
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (checked != null) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).then(
                    if (checked) Modifier.background(MaterialTheme.colorScheme.primary)
                    else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
                ),
                contentAlignment = Alignment.Center
            ) {
                if (checked) {
                    Icon(
                        Icons.Default.Check, null,
                        tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Thumb(item, Modifier.size(width = 92.dp, height = 54.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            val sub = buildString {
                if (item.isAudio && item.artist.isNotBlank()) append(item.artist).append(" · ")
                if (item.durationMs > 0) append(fmtTime(item.durationMs)).append(" · ")
                append(fmtSize(item.size))
            }
            Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (item.path in Prefs.favourites()) {
            Icon(Icons.Default.Favorite, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(16.dp))
        }
        trailing()
    }
}

// Long-press a row to start selecting; while selecting, a tap ticks or unticks.
@Composable
fun MediaList(items: List<MediaItem>, onMenu: (MediaItem) -> Unit, sel: Selection? = null) {
    val ctx = LocalContext.current
    if (sel != null) SideEffect { sel.shown = items }
    val selecting = sel != null && sel.active
    if (items.isEmpty()) {
        Empty("Nothing here yet")
    } else {
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(items) { i, m ->
                MediaRow(
                    m,
                    onClick = {
                        if (sel != null && sel.active) sel.toggle(m) else playItems(ctx, items, i)
                    },
                    onLongClick = if (sel != null) ({ sel.toggle(m) }) else null,
                    checked = if (sel != null && selecting) m.path in sel.paths else null
                ) {
                    if (!selecting) {
                        IconButton(onClick = { onMenu(m) }) { Icon(Icons.Default.MoreVert, "More") }
                    }
                }
            }
        }
    }
}

@Composable
fun HomeScreen(videos: List<MediaItem>, open: (Screen) -> Unit, onMenu: (MediaItem) -> Unit) {
    val ctx = LocalContext.current
    val v = Prefs.version
    val last = videos.firstOrNull { it.path == Prefs.lastPlayed }
    val recent = videos.take(10)
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                Text("Vid", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("flix", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { open(Screen.Search) }) { Icon(Icons.Default.Search, "Search") }
            }
        }
        if (last != null) item {
            Column(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { playItems(ctx, listOf(last), 0) }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Thumb(last, Modifier.fillMaxWidth().height(160.dp))
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(Color.White),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.PlayArrow, "Play", tint = Night) }
                }
                Column(Modifier.padding(12.dp)) {
                    Text("Continue watching", fontWeight = FontWeight.SemiBold)
                    val left = (last.durationMs - Prefs.position(last.path)).coerceAtLeast(0)
                    Text(
                        "${last.title} · ${fmtTime(left)} left", fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(Icons.Default.MusicNote, "Music", Modifier.weight(1f)) { open(Screen.Music) }
                Tile(Icons.Default.Public, "Stream", Modifier.weight(1f)) { open(Screen.Stream) }
                Tile(Icons.Default.Lock, "Private", Modifier.weight(1f)) { open(Screen.Private) }
            }
        }
        item {
            Text(
                "Recently added", fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        item {
            if (recent.isEmpty()) {
                Text(
                    "No videos found on this phone yet",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(recent) { i, m ->
                        Column(Modifier.width(150.dp).clickable { playItems(ctx, recent, i) }) {
                            Thumb(m, Modifier.fillMaxWidth().height(88.dp))
                            Text(m.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                            Text(fmtTime(m.durationMs), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun Tile(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(label, fontSize = 12.sp)
    }
}

@Composable
fun VideosScreen(videos: List<MediaItem>, open: (Screen) -> Unit, onMenu: (MediaItem) -> Unit, sel: Selection) {
    var sort by remember { mutableIntStateOf(0) }
    val sorted = remember(videos, sort) {
        when (sort) {
            1 -> videos.sortedBy { it.title.lowercase() }
            2 -> videos.sortedByDescending { it.size }
            3 -> videos.sortedByDescending { it.durationMs }
            else -> videos
        }
    }
    val ctx = LocalContext.current
    Column {
        Header("All videos") {
            IconButton(onClick = { open(Screen.Search) }) { Icon(Icons.Default.Search, "Search") }
            IconButton(onClick = {
                sort = (sort + 1) % 4
                ctx.toast("Sorted by " + listOf("date", "name", "size", "length")[sort])
            }) { Icon(Icons.Default.Sort, "Sort") }
        }
        MediaList(sorted, onMenu, sel)
    }
}

@Composable
fun FoldersScreen(videos: List<MediaItem>, open: (Screen) -> Unit, onDelete: (List<MediaItem>) -> Unit) {
    val ctx = LocalContext.current
    val folders = remember(videos) {
        videos.groupBy { it.dir }.toList().sortedBy { it.second.first().folder.lowercase() }
    }
    var menu by remember { mutableStateOf<String?>(null) }
    Column {
        Header("Folders")
        if (folders.isEmpty()) Empty("No folders with videos yet")
        else LazyColumn(Modifier.fillMaxSize()) {
            items(folders) { (dir, list) ->
                val name = list.first().folder
                Row(
                    Modifier.fillMaxWidth().clickable { open(Screen.Folder(dir, name)) }
                        .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(width = 48.dp, height = 40.dp).clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.onPrimary) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${list.size} videos · ${fmtSize(list.sumOf { it.size })}",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = dir }) { Icon(Icons.Default.MoreVert, "Folder options") }
                        DropdownMenu(expanded = menu == dir, onDismissRequest = { menu = null }) {
                            DropdownMenuItem(
                                text = { Text("Play all") },
                                leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                                onClick = {
                                    menu = null
                                    playItems(ctx, list, 0)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete folder", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = {
                                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                                },
                                onClick = {
                                    menu = null
                                    onDelete(list)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PlaylistsScreen(
    byPath: Map<String, MediaItem>,
    open: (Screen) -> Unit,
    onMenu: (MediaItem) -> Unit,
    sel: Selection
) {
    var favTab by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var del by remember { mutableStateOf<String?>(null) }
    val v = Prefs.version
    Column {
        Header("Playlists & favourites") {
            IconButton(onClick = { create = true }) { Icon(Icons.Default.Add, "New playlist") }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !favTab,
                onClick = { favTab = false; sel.clear() },
                label = { Text("Playlists") }
            )
            FilterChip(
                selected = favTab,
                onClick = { favTab = true; sel.clear() },
                label = { Text("Favourites") }
            )
        }
        if (favTab) {
            MediaList(Prefs.favourites().mapNotNull { byPath[it] }, onMenu, sel)
        } else {
            val pl = Prefs.playlists()
            if (pl.isEmpty()) Empty("Tap + to create your first playlist")
            else LazyColumn(Modifier.fillMaxSize()) {
                items(pl.keys.toList()) { n ->
                    Row(
                        Modifier.fillMaxWidth().clickable { open(Screen.Playlist(n)) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.PlaylistPlay, null, tint = MaterialTheme.colorScheme.onPrimary) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(n, fontWeight = FontWeight.Medium)
                            Text(
                                "${pl[n]?.size ?: 0} items", fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { del = n }) { Icon(Icons.Default.Delete, "Delete playlist") }
                    }
                }
            }
        }
    }
    if (create) {
        AlertDialog(
            onDismissRequest = { create = false },
            title = { Text("New playlist") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) Prefs.createPlaylist(name.trim())
                    name = ""; create = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { create = false }) { Text("Cancel") } }
        )
    }
    del?.let { n ->
        ConfirmDialog(
            title = "Delete this playlist?",
            text = "\"$n\" will be removed. The videos stay on your phone.",
            confirm = "Delete",
            onConfirm = { Prefs.deletePlaylist(n); del = null },
            onDismiss = { del = null }
        )
    }
}

@Composable
fun SearchScreen(all: List<MediaItem>, onBack: () -> Unit, onMenu: (MediaItem) -> Unit, sel: Selection) {
    var q by remember { mutableStateOf("") }
    Column {
        Header("Search", onBack)
        OutlinedTextField(
            q, { q = it }, singleLine = true,
            placeholder = { Text("Search videos and music…") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        if (q.isBlank()) Empty("Type a name to search")
        else MediaList(all.filter { it.title.contains(q.trim(), ignoreCase = true) }, onMenu, sel)
    }
}

@Composable
fun StreamScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf("") }
    val v = Prefs.version
    val playUrl: (String) -> Unit = { u ->
        val clean = u.trim()
        if (clean.isNotEmpty()) {
            Prefs.addStream(clean)
            playItems(ctx, listOf(MediaItem(0, Uri.parse(clean), clean, clean.substringAfterLast('/'), 0, 0, "", 0)), 0)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            playItems(ctx, listOf(MediaItem(0, uri, uri.toString(), uri.lastPathSegment ?: "File", 0, 0, "", 0)), 0)
        }
    }
    Column {
        Header("Stream", onBack)
        OutlinedTextField(
            url, { url = it }, singleLine = true,
            placeholder = { Text("Paste a video link (http, m3u8, rtsp, smb)") },
            leadingIcon = { Icon(Icons.Default.Link, null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { playUrl(url) }) { Text("Play link") }
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Open a file") }
        }
        val recent = Prefs.recentStreams()
        if (recent.isNotEmpty()) {
            Text(
                "Recent", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            LazyColumn {
                items(recent) { r ->
                    Row(
                        Modifier.fillMaxWidth().clickable { playUrl(r) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Public, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Text(r, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun PinPad(title: String, onDone: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(8.dp))
        Text(title, fontSize = 16.sp)
        Row(Modifier.padding(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { i ->
                Box(
                    Modifier.size(14.dp).clip(CircleShape).background(
                        if (i < pin.length) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                )
            }
        }
        listOf("123", "456", "789", " 0<").forEach { rowKeys ->
            Row {
                rowKeys.forEach { c ->
                    Box(
                        Modifier.padding(8.dp).size(64.dp).clip(CircleShape)
                            .background(if (c == ' ') Color.Transparent else MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = c != ' ') {
                                if (c == '<') {
                                    pin = pin.dropLast(1)
                                } else {
                                    val p = pin + c
                                    if (p.length >= 4) {
                                        pin = ""
                                        onDone(p)
                                    } else {
                                        pin = p
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (c == '<') Icon(Icons.Default.Backspace, "Delete")
                        else Text(c.toString(), fontSize = 22.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun PrivateScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var unlocked by remember { mutableStateOf(false) }
    var first by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var del by remember { mutableStateOf<MediaItem?>(null) }
    Column {
        Header("Private", onBack)
        if (!unlocked) {
            if (!Prefs.hasPin()) {
                PinPad(if (first == null) "Create a 4-digit PIN" else "Enter the PIN again") { p ->
                    val f = first
                    if (f == null) {
                        first = p
                    } else if (f == p) {
                        Prefs.setPin(p); unlocked = true
                    } else {
                        first = null; ctx.toast("PINs did not match, try again")
                    }
                }
            } else {
                PinPad("Enter your PIN") { p ->
                    if (Prefs.checkPin(p)) unlocked = true else ctx.toast("Wrong PIN")
                }
            }
        } else {
            val files = remember(tick) { PrivateVault.list(ctx) }
            if (files.isEmpty()) {
                Empty("No private videos yet. Tap ⋮ on any video and choose \"Move to Private\".")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(files) { i, f ->
                        MediaRow(f, onClick = { playItems(ctx, files, i) }) {
                            IconButton(onClick = {
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) { PrivateVault.restore(ctx, File(f.path)) }
                                    ctx.toast(if (ok) "Restored to Movies/Vidflix" else "Could not restore")
                                    tick++
                                }
                            }) { Icon(Icons.Default.Restore, "Restore to gallery") }
                            IconButton(onClick = { del = f }) {
                                Icon(Icons.Default.Delete, "Delete forever")
                            }
                        }
                    }
                }
            }
        }
    }
    del?.let { f ->
        ConfirmDialog(
            title = "Delete this video?",
            text = "\"${f.title}\" will be removed for good. This cannot be undone.",
            confirm = "Delete",
            onConfirm = {
                File(f.path).delete()
                del = null
                tick++
            },
            onDismiss = { del = null }
        )
    }
}

@Composable
fun SettingsScreen() {
    val v = Prefs.version
    Column {
        Header("Settings")
        SettingLabel("Playback")
        SwitchRow("Resume from last position", Prefs.resume) { Prefs.resume = it }
        SwitchRow("Background playback", Prefs.backgroundPlay) { Prefs.backgroundPlay = it }
        SwitchRow("Hardware decoding", Prefs.hwDecoding) { Prefs.hwDecoding = it }
        SettingRow(
            "Audio output",
            listOf("Default", "OpenSL ES", "AAudio")[Prefs.audioOut.coerceIn(0, 2)]
        ) {
            Prefs.audioOut = (Prefs.audioOut + 1) % 3
        }
        SettingRow("Double-tap skip", "${Prefs.seekSeconds}s") {
            Prefs.seekSeconds = when (Prefs.seekSeconds) { 5 -> 10; 10 -> 15; 15 -> 30; else -> 5 }
        }
        SettingRow(
            "Subtitle size",
            when (Prefs.subSize) { 20 -> "Small"; 12 -> "Large"; else -> "Medium" }
        ) {
            Prefs.subSize = when (Prefs.subSize) { 20 -> 16; 16 -> 12; else -> 20 }
        }
        SettingLabel("Appearance")
        SettingRow("Theme", listOf("Follow system", "Dark", "Light")[Prefs.theme.coerceIn(0, 2)]) {
            Prefs.theme = (Prefs.theme + 1) % 3
        }
        SettingLabel("About")
        SettingRow("Vidflix", "1.0 · no ads, no tracking") {}
    }
}

@Composable
fun SettingLabel(text: String) {
    Text(
        text, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp)
    )
}

@Composable
fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun ActionRow(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = color)
        Spacer(Modifier.width(14.dp))
        if (danger) Text(label, color = color) else Text(label)
    }
}

@Composable
fun ItemActions(
    item: MediaItem,
    playlist: String?,
    onDismiss: () -> Unit,
    onPrivate: (MediaItem) -> Unit,
    onDelete: (MediaItem) -> Unit
) {
    val ctx = LocalContext.current
    var pick by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val fav = item.path in Prefs.favourites()
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 16.sp) },
        text = {
            Column {
                if (!pick) {
                    ActionRow(Icons.Default.Favorite, if (fav) "Remove from favourites" else "Add to favourites") {
                        Prefs.toggleFavourite(item.path); onDismiss()
                    }
                    ActionRow(Icons.Default.PlaylistAdd, "Add to playlist") { pick = true }
                    if (playlist != null) {
                        ActionRow(Icons.Default.RemoveCircleOutline, "Remove from this playlist") {
                            Prefs.removeFromPlaylist(playlist, item.path); onDismiss()
                        }
                    }
                    if (!item.isAudio) {
                        ActionRow(Icons.Default.Lock, "Move to Private") { onDismiss(); onPrivate(item) }
                    }
                    ActionRow(Icons.Default.Share, "Share") {
                        try {
                            val send = Intent(Intent.ACTION_SEND)
                                .setType(if (item.isAudio) "audio/*" else "video/*")
                                .putExtra(Intent.EXTRA_STREAM, item.uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            ctx.startActivity(Intent.createChooser(send, "Share"))
                        } catch (e: Exception) {
                            ctx.toast("Could not share this file")
                        }
                        onDismiss()
                    }
                    ActionRow(Icons.Default.Delete, "Delete permanently", danger = true) {
                        onDismiss(); onDelete(item)
                    }
                    Text(
                        "${fmtSize(item.size)} · ${item.path}", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Prefs.playlists().keys.forEach { n ->
                        ActionRow(Icons.Default.PlaylistPlay, n) { Prefs.addToPlaylist(n, item.path); onDismiss() }
                    }
                    OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text("New playlist name") })
                    TextButton(onClick = {
                        if (newName.isNotBlank()) {
                            Prefs.addToPlaylist(newName.trim(), item.path); onDismiss()
                        }
                    }) { Text("Create and add") }
                }
            }
        }
    )
}
