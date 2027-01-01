package com.vidflix.app

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerActivity : ComponentActivity() {

    private lateinit var libVlc: LibVLC
    private lateinit var mp: MediaPlayer
    private var videoLayout: VLCVideoLayout? = null
    private var attached = false
    private var viewReady = false
    private var pendingPlay = false
    private var pfd: ParcelFileDescriptor? = null
    private var queue: List<MediaItem> = emptyList()
    private var index = 0

    private val current = mutableStateOf<MediaItem?>(null)
    private val inPip = mutableStateOf(false)
    private val scaleIdx = mutableIntStateOf(0)

    private val scaleTypes = arrayOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT,
        MediaPlayer.ScaleType.SURFACE_FILL,
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
        MediaPlayer.ScaleType.SURFACE_16_9,
        MediaPlayer.ScaleType.SURFACE_4_3,
        MediaPlayer.ScaleType.SURFACE_ORIGINAL
    )
    private val scaleNames = listOf("Fit", "Stretch", "Crop", "16:9", "4:3", "Original")

    private val pickSub = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSubtitle(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val options = arrayListOf(
            "--audio-time-stretch",
            "--freetype-rel-fontsize=${Prefs.subSize}"
        )
        // Settings > Audio output. "Default" adds nothing and lets the engine choose.
        when (Prefs.audioOut) {
            1 -> options.add("--aout=opensles")
            2 -> options.add("--aout=aaudio")
        }
        libVlc = LibVLC(this, options)
        mp = MediaPlayer(libVlc)
        mp.setEventListener { event ->
            if (event.type == MediaPlayer.Event.EndReached) {
                window.decorView.post { next(auto = true) }
            }
        }

        if (Prefs.backgroundPlay) {
            try {
                startForegroundService(Intent(this, PlaybackService::class.java))
            } catch (e: Exception) {
            }
        }

        loadFromIntent(intent)
        setContent { VidflixTheme { PlayerUi() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        loadFromIntent(intent)
    }

    private fun loadFromIntent(i: Intent?) {
        if (i?.getBooleanExtra("resume", false) == true && current.value != null) return
        val data = i?.data
        if (data != null) {
            queue = listOf(MediaItem(0, data, data.toString(), data.lastPathSegment ?: "Video", 0, 0, "", 0))
            index = 0
        } else {
            queue = PlayQueue.items
            index = PlayQueue.index
        }
        if (queue.isEmpty()) {
            finish()
            return
        }
        start(index)
    }

    private fun start(i: Int) {
        index = i.coerceIn(0, queue.lastIndex)
        val item = queue[index]
        val oldPfd = pfd
        pfd = null
        val media: Media
        try {
            media = when {
                item.path.startsWith("/") -> Media(libVlc, Uri.fromFile(File(item.path)))
                item.uri.scheme == "content" -> {
                    val p = contentResolver.openFileDescriptor(item.uri, "r")
                        ?: throw IllegalStateException("Cannot open file")
                    pfd = p
                    Media(libVlc, p.fileDescriptor)
                }
                else -> Media(libVlc, item.uri)
            }
        } catch (e: Exception) {
            toast("Could not open this file")
            finish()
            return
        }
        current.value = item
        Prefs.lastPlayed = item.path
        media.setHWDecoderEnabled(Prefs.hwDecoding, false)
        val pos = if (Prefs.resume) Prefs.position(item.path) else 0L
        if (pos > 5000) media.addOption(":start-time=${pos / 1000}")
        if (!item.path.startsWith("/") && item.uri.scheme != "content") {
            media.addOption(":network-caching=1500")
        }
        mp.setMedia(media)
        media.release()
        if (viewReady) mp.play() else pendingPlay = true
        try {
            oldPfd?.close()
        } catch (e: Exception) {
        }
    }

    private fun saveCurrent() {
        val c = current.value ?: return
        val t = mp.time
        val len = mp.length
        if (len > 0 && t >= 0) Prefs.setPosition(c.path, if (t > len - 5000) 0 else t)
    }

    private fun next(auto: Boolean = false) {
        val c = current.value
        if (auto && c != null) Prefs.setPosition(c.path, 0) else saveCurrent()
        if (index < queue.lastIndex) start(index + 1) else if (auto) finish()
    }

    private fun prev() {
        saveCurrent()
        if (index > 0) start(index - 1) else mp.setTime(0)
    }

    private fun attach() {
        val v = videoLayout ?: return
        if (!attached) {
            mp.attachViews(v, null, true, false)
            mp.setVideoScale(scaleTypes[scaleIdx.intValue])
            attached = true
            viewReady = true
            if (pendingPlay) {
                pendingPlay = false
                mp.play()
            } else if (mp.isPlaying) {
                // coming back from background: jump to a clean frame
                mp.setTime(mp.time)
            }
        }
    }

    private fun detach() {
        if (attached) {
            mp.detachViews()
            attached = false
        }
    }

    private fun loadSubtitle(uri: Uri) {
        try {
            var name = "subtitle.srt"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
            val f = File(cacheDir, name)
            contentResolver.openInputStream(uri)?.use { input ->
                f.outputStream().use { out -> input.copyTo(out) }
            }
            mp.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(f), true)
            toast("Subtitle loaded")
        } catch (e: Exception) {
            toast("Could not load subtitle")
        }
    }

    private fun enterPip() {
        try {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
            )
        } catch (e: Exception) {
            toast("Picture-in-picture is not available")
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
    }

    override fun onStart() {
        super.onStart()
        attach()
    }

    override fun onStop() {
        super.onStop()
        saveCurrent()
        if (!(Prefs.backgroundPlay && !isFinishing)) mp.pause()
        detach()
    }

    override fun onDestroy() {
        stopService(Intent(this, PlaybackService::class.java))
        try {
            mp.stop()
            detach()
            mp.release()
            libVlc.release()
            pfd?.close()
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    private fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        return if (b < 0f) 0.5f else b
    }

    private fun setBrightness(level: Float) {
        val lp = window.attributes
        lp.screenBrightness = level
        window.attributes = lp
    }

    @Composable
    private fun PlayerUi() {
        val item = current.value
        val am = remember { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
        val maxVol = remember { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

        var playing by remember { mutableStateOf(true) }
        var pos by remember { mutableLongStateOf(0L) }
        var len by remember { mutableLongStateOf(0L) }
        var controls by remember { mutableStateOf(true) }
        var locked by remember { mutableStateOf(false) }
        var dragging by remember { mutableStateOf(false) }
        var dialog by remember { mutableStateOf("") }
        var more by remember { mutableStateOf(false) }
        var holding by remember { mutableStateOf(false) }
        var hint by remember { mutableStateOf("") }
        var speed by remember { mutableFloatStateOf(1f) }
        var pointA by remember { mutableLongStateOf(-1L) }
        var pointB by remember { mutableLongStateOf(-1L) }
        var sleepAt by remember { mutableLongStateOf(0L) }
        var sleepIdx by remember { mutableIntStateOf(0) }
        var subDelay by remember { mutableLongStateOf(0L) }
        var orientation by remember { mutableIntStateOf(0) }

        LaunchedEffect(Unit) {
            while (true) {
                playing = mp.isPlaying
                len = mp.length.coerceAtLeast(0L)
                if (!dragging) pos = mp.time.coerceAtLeast(0L)
                if (pointA >= 0 && pointB > pointA && pos >= pointB) mp.setTime(pointA)
                if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
                    sleepAt = 0
                    mp.pause()
                    finish()
                }
                delay(400)
            }
        }
        LaunchedEffect(controls, playing, dialog, more) {
            if (controls && playing && dialog.isEmpty() && !more) {
                delay(4000)
                controls = false
            }
        }
        LaunchedEffect(hint) {
            if (hint.isNotEmpty()) {
                delay(900)
                hint = ""
            }
        }

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { c ->
                    VLCVideoLayout(c).also { v ->
                        videoLayout = v
                        attach()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (item?.isAudio == true) {
                Column(
                    Modifier.fillMaxSize().background(Night),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        Modifier.size(180.dp).clip(RoundedCornerShape(28.dp)).background(Card),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.MusicNote, null, tint = Accent, modifier = Modifier.size(80.dp)) }
                    Spacer(Modifier.height(16.dp))
                    Text(item.title, color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.artist, color = Muted, fontSize = 13.sp)
                }
            }

            if (!inPip.value) {
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(locked) {
                            detectTapGestures(
                                onPress = {
                                    // runs on every touch; when the finger lifts, end the 2x hold
                                    tryAwaitRelease()
                                    if (holding) {
                                        holding = false
                                        mp.setRate(speed)
                                    }
                                },
                                onLongPress = {
                                    if (!locked && mp.isPlaying) {
                                        holding = true
                                        controls = false
                                        mp.setRate(if (speed >= 2f) 4f else 2f)
                                    }
                                },
                                onTap = { controls = !controls },
                                onDoubleTap = { o ->
                                    if (!locked) {
                                        val s = Prefs.seekSeconds * 1000L
                                        if (o.x < size.width / 2) {
                                            mp.setTime((mp.time - s).coerceAtLeast(0L))
                                            hint = "-${Prefs.seekSeconds}s"
                                        } else {
                                            mp.setTime(mp.time + s)
                                            hint = "+${Prefs.seekSeconds}s"
                                        }
                                    }
                                }
                            )
                        }
                        .pointerInput(locked) {
                            if (!locked) {
                                var mode = 0
                                var seekTarget = 0L
                                var level = 0f
                                detectDragGestures(
                                    onDragStart = { mode = 0 },
                                    onDragEnd = {
                                        if (mode == 1) mp.setTime(seekTarget)
                                        mode = 0
                                    },
                                    onDragCancel = { mode = 0 }
                                ) { change, d ->
                                    // ignore finger movement while the 2x hold is active
                                    if (holding) return@detectDragGestures
                                    if (mode == 0) {
                                        if (abs(d.x) > abs(d.y)) {
                                            mode = 1
                                            seekTarget = mp.time.coerceAtLeast(0L)
                                        } else if (change.position.x < size.width / 2) {
                                            mode = 2
                                            level = currentBrightness()
                                        } else {
                                            mode = 3
                                            level = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
                                        }
                                    }
                                    when (mode) {
                                        1 -> {
                                            val total = mp.length.coerceAtLeast(0L)
                                            seekTarget = (seekTarget + (d.x / size.width * 120_000f).toLong())
                                                .coerceIn(0L, total)
                                            hint = fmtTime(seekTarget)
                                        }
                                        2 -> {
                                            level = (level - d.y / size.height * 1.2f).coerceIn(0.01f, 1f)
                                            setBrightness(level)
                                            hint = "Brightness ${(level * 100).toInt()}%"
                                        }
                                        3 -> {
                                            level = (level - d.y / size.height * 1.2f).coerceIn(0f, 1f)
                                            am.setStreamVolume(
                                                AudioManager.STREAM_MUSIC, (level * maxVol).roundToInt(), 0
                                            )
                                            hint = "Volume ${(level * 100).toInt()}%"
                                        }
                                    }
                                }
                            }
                        }
                )

                if (hint.isNotEmpty()) {
                    Text(
                        hint, color = Color.White, fontSize = 18.sp,
                        modifier = Modifier.align(Alignment.Center)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xAA000000))
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }

                if (holding) {
                    Row(
                        Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 16.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xCC000000))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.FastForward, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (speed >= 2f) "4x" else "2x", color = Color.White, fontSize = 14.sp)
                    }
                }

                if (controls && locked) {
                    IconButton(
                        onClick = { locked = false },
                        modifier = Modifier.align(Alignment.CenterEnd).padding(24.dp)
                            .clip(CircleShape).background(Color(0xAA000000))
                    ) { Icon(Icons.Default.LockOpen, "Unlock", tint = Color.White) }
                }

                if (controls && !locked) {
                    Row(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth()
                            .background(Color(0x99000000)).statusBarsPadding()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { finish() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
                        Text(
                            item?.title ?: "", color = Color.White, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { enterPip() }) {
                            Icon(Icons.Default.PictureInPictureAlt, "Picture in picture", tint = Color.White)
                        }
                    }

                    Row(
                        Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        IconButton(onClick = { prev() }) { Icon(Icons.Default.SkipPrevious, "Previous", tint = Color.White) }
                        IconButton(onClick = { mp.setTime((mp.time - 10_000).coerceAtLeast(0L)) }) {
                            Icon(Icons.Default.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(32.dp))
                        }
                        Box(
                            Modifier.size(72.dp).clip(CircleShape).background(Color(0x55000000))
                                .clickable { if (mp.isPlaying) mp.pause() else mp.play() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                "Play or pause", tint = Color.White, modifier = Modifier.size(52.dp)
                            )
                        }
                        IconButton(onClick = { mp.setTime(mp.time + 10_000) }) {
                            Icon(Icons.Default.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(32.dp))
                        }
                        IconButton(onClick = { next() }) { Icon(Icons.Default.SkipNext, "Next", tint = Color.White) }
                    }

                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Color(0x99000000)).navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(fmtTime(pos), color = Color.White, fontSize = 12.sp)
                            SeekBar(
                                fraction = if (len > 0) (pos.toFloat() / len).coerceIn(0f, 1f) else 0f,
                                onSeek = { f ->
                                    dragging = true
                                    pos = (f * len).toLong()
                                },
                                onSeekEnd = {
                                    if (dragging) {
                                        mp.setTime(pos)
                                        dragging = false
                                    }
                                },
                                modifier = Modifier.weight(1f).padding(horizontal = 14.dp)
                            )
                            Text(fmtTime(len), color = Muted, fontSize = 12.sp)
                        }
                        // Every option sits at the bottom right. On a narrow (upright) screen
                        // the row scrolls sideways and starts from its right end.
                        Row(
                            Modifier.fillMaxWidth()
                                .horizontalScroll(rememberScrollState(), reverseScrolling = true),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Opt(Icons.Default.Lock, "Lock") {
                                locked = true
                                controls = false
                            }
                            Opt(Icons.Default.ScreenRotation, "Rotate") {
                                orientation = (orientation + 1) % 3
                                requestedOrientation = when (orientation) {
                                    1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
                                }
                                hint = "Rotation: " + listOf("Auto", "Landscape", "Portrait")[orientation]
                            }
                            Opt(Icons.Default.Subtitles, "Subtitles") { dialog = "sub" }
                            Opt(Icons.Default.Audiotrack, "Audio") { dialog = "audio" }
                            Opt(Icons.Default.Speed, "${speed}x") { dialog = "speed" }
                            Opt(Icons.Default.AspectRatio, scaleNames[scaleIdx.intValue]) {
                                scaleIdx.intValue = (scaleIdx.intValue + 1) % scaleTypes.size
                                mp.setVideoScale(scaleTypes[scaleIdx.intValue])
                                hint = scaleNames[scaleIdx.intValue]
                            }
                            Opt(Icons.Default.MoreHoriz, "More") { more = true }
                        }
                    }
                }

                if (more) {
                    // tap outside the panel to close it
                    Box(
                        Modifier.fillMaxSize().pointerInput(Unit) {
                            detectTapGestures { more = false }
                        }
                    )
                    Column(
                        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(280.dp)
                            .background(Color(0xF2151515))
                            .pointerInput(Unit) { detectTapGestures { } }
                            .statusBarsPadding().navigationBarsPadding()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("More", color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                            IconButton(onClick = { more = false }) {
                                Icon(Icons.Default.Close, "Close", tint = Color.White)
                            }
                        }
                        MoreRow(Icons.Default.Timer, "Sleep timer", if (sleepAt > 0) "On" else "Off") {
                            more = false
                            dialog = "timer"
                        }
                        MoreRow(
                            Icons.Default.Repeat, "A-B repeat",
                            when {
                                pointA < 0 -> "Off"
                                pointB < 0 -> "Tap to set B"
                                else -> "On"
                            }
                        ) {
                            when {
                                pointA < 0 -> {
                                    pointA = mp.time
                                    hint = "A set"
                                }
                                pointB < 0 -> {
                                    pointB = mp.time
                                    hint = "Repeating A-B"
                                }
                                else -> {
                                    pointA = -1
                                    pointB = -1
                                    hint = "A-B off"
                                }
                            }
                        }
                    }
                }
            }
        }

        when (dialog) {
            "sub" -> {
                val tracks = mp.spuTracks?.toList() ?: emptyList()
                val cur = mp.spuTrack
                ChoiceDialog(
                    title = "Subtitles",
                    options = tracks.map { it.name ?: "Track ${it.id}" },
                    selected = tracks.indexOfFirst { it.id == cur },
                    onDismiss = { dialog = "" },
                    onPick = { i ->
                        mp.setSpuTrack(tracks[i].id)
                        dialog = ""
                    },
                    extra = {
                        TextButton(onClick = {
                            dialog = ""
                            pickSub.launch(arrayOf("*/*"))
                        }) { Text("Load subtitle file…") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Sync: ${subDelay / 1000} ms", Modifier.weight(1f))
                            TextButton(onClick = {
                                subDelay -= 100_000
                                mp.setSpuDelay(subDelay)
                            }) { Text("−0.1s") }
                            TextButton(onClick = {
                                subDelay += 100_000
                                mp.setSpuDelay(subDelay)
                            }) { Text("+0.1s") }
                        }
                    }
                )
            }
            "audio" -> {
                val tracks = mp.audioTracks?.toList() ?: emptyList()
                val cur = mp.audioTrack
                ChoiceDialog(
                    title = "Audio track",
                    options = tracks.map { it.name ?: "Track ${it.id}" },
                    selected = tracks.indexOfFirst { it.id == cur },
                    onDismiss = { dialog = "" },
                    onPick = { i ->
                        mp.setAudioTrack(tracks[i].id)
                        dialog = ""
                    }
                )
            }
            "speed" -> {
                val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f, 4f)
                ChoiceDialog(
                    title = "Playback speed",
                    options = speeds.map { "${it}x" },
                    selected = speeds.indexOf(speed),
                    onDismiss = { dialog = "" },
                    onPick = { i ->
                        speed = speeds[i]
                        mp.setRate(speed)
                        dialog = ""
                    }
                )
            }
            "timer" -> {
                val mins = listOf(0, 15, 30, 45, 60)
                ChoiceDialog(
                    title = "Sleep timer",
                    options = mins.map { if (it == 0) "Off" else "$it minutes" },
                    selected = sleepIdx,
                    onDismiss = { dialog = "" },
                    onPick = { i ->
                        sleepIdx = i
                        sleepAt = if (mins[i] == 0) 0 else System.currentTimeMillis() + mins[i] * 60_000L
                        dialog = ""
                    }
                )
            }
        }
    }
}

// Thin progress line with a small round handle. Tap or drag to seek.
@Composable
fun SeekBar(
    fraction: Float,
    onSeek: (Float) -> Unit,
    onSeekEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val seek by rememberUpdatedState(onSeek)
    val end by rememberUpdatedState(onSeekEnd)
    Box(
        modifier
            .height(32.dp)
            .pointerInput(Unit) {
                detectTapGestures { o ->
                    seek((o.x / size.width).coerceIn(0f, 1f))
                    end()
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> seek((o.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = { end() },
                    onDragCancel = { end() }
                ) { change, _ ->
                    seek((change.position.x / size.width).coerceIn(0f, 1f))
                }
            }
            .drawBehind {
                val y = size.height / 2f
                val w = 3.dp.toPx()
                val x = size.width * fraction.coerceIn(0f, 1f)
                drawLine(Color(0x55FFFFFF), Offset(0f, y), Offset(size.width, y), w, StrokeCap.Round)
                if (x > 0f) drawLine(Accent, Offset(0f, y), Offset(x, y), w, StrokeCap.Round)
                drawCircle(Color.White, 6.dp.toPx(), Offset(x, y))
            }
    )
}

@Composable
fun Opt(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = Color.White)
        Text(label, color = Color.White, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
fun MoreRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = Color.White)
        Spacer(Modifier.width(14.dp))
        Text(title, color = Color.White, modifier = Modifier.weight(1f))
        Text(value, color = Muted, fontSize = 13.sp)
    }
}

@Composable
fun ChoiceDialog(
    title: String,
    options: List<String>,
    selected: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
    extra: @Composable ColumnScope.() -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (options.isEmpty()) {
                    Text("Nothing to choose here", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                options.forEachIndexed { i, o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(i) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            o, Modifier.weight(1f),
                            color = if (i == selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                        if (i == selected) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
                extra()
            }
        }
    )
}
