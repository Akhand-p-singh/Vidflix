package com.vidflix.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val path: String,
    val title: String,
    val durationMs: Long,
    val size: Long,
    val folder: String,
    val dateAdded: Long,
    val artist: String = "",
    val isAudio: Boolean = false
)

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun fmtSize(bytes: Long): String = when {
    bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
    bytes >= 1_048_576 -> "%.0f MB".format(bytes / 1_048_576.0)
    else -> "%.0f KB".format(bytes / 1024.0)
}

object PlayQueue {
    var items: List<MediaItem> = emptyList()
    var index: Int = 0
}

fun playItems(ctx: Context, list: List<MediaItem>, index: Int) {
    if (list.isEmpty()) return
    PlayQueue.items = list
    PlayQueue.index = index
    ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
}

// Used on Android 10 and older, where the app deletes the file itself.
fun deleteLegacy(ctx: Context, item: MediaItem): Boolean {
    try {
        ctx.contentResolver.delete(item.uri, null, null)
    } catch (e: Exception) {
    }
    val f = File(item.path)
    try {
        if (f.exists()) f.delete()
    } catch (e: Exception) {
    }
    return !f.exists()
}

object MediaRepo {
    fun videos(ctx: Context): List<MediaItem> = query(ctx, false)
    fun music(ctx: Context): List<MediaItem> = query(ctx, true)

    private fun query(ctx: Context, audio: Boolean): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val base = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val cols = if (audio)
            arrayOf("_id", "_display_name", "_data", "duration", "_size", "date_added", "artist")
        else
            arrayOf("_id", "_display_name", "_data", "duration", "_size", "date_added")
        try {
            ctx.contentResolver.query(
                base, cols, if (audio) "is_music != 0" else null, null, "date_added DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(2)
                    if (path != null) {
                        val id = c.getLong(0)
                        val file = File(path)
                        out.add(
                            MediaItem(
                                id = id,
                                uri = ContentUris.withAppendedId(base, id),
                                path = path,
                                title = c.getString(1) ?: file.name,
                                durationMs = c.getLong(3),
                                size = c.getLong(4),
                                folder = file.parentFile?.name ?: "Storage",
                                dateAdded = c.getLong(5),
                                artist = if (audio) (c.getString(6) ?: "") else "",
                                isAudio = audio
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }
}

object Thumbs {
    private val cache = LruCache<String, Bitmap>(150)

    fun load(ctx: Context, item: MediaItem): Bitmap? {
        cache.get(item.path)?.let { return it }
        val bmp: Bitmap? = try {
            if (item.uri.scheme != "content" || Build.VERSION.SDK_INT < 29) {
                @Suppress("DEPRECATION")
                ThumbnailUtils.createVideoThumbnail(item.path, MediaStore.Video.Thumbnails.MINI_KIND)
            } else {
                ctx.contentResolver.loadThumbnail(item.uri, Size(320, 180), null)
            }
        } catch (e: Exception) {
            null
        }
        if (bmp != null) cache.put(item.path, bmp)
        return bmp
    }
}

object Prefs {
    private lateinit var sp: SharedPreferences

    var version by mutableIntStateOf(0)
        private set

    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences("vidflix", Context.MODE_PRIVATE)
        }
    }

    private fun bump() {
        version++
    }

    var theme: Int
        get() = sp.getInt("theme", 0)
        set(v) {
            sp.edit().putInt("theme", v).apply(); bump()
        }

    var resume: Boolean
        get() = sp.getBoolean("resume", true)
        set(v) {
            sp.edit().putBoolean("resume", v).apply(); bump()
        }

    var backgroundPlay: Boolean
        get() = sp.getBoolean("bg", true)
        set(v) {
            sp.edit().putBoolean("bg", v).apply(); bump()
        }

    var hwDecoding: Boolean
        get() = sp.getBoolean("hw", true)
        set(v) {
            sp.edit().putBoolean("hw", v).apply(); bump()
        }

    // 0 = default, 1 = OpenSL ES, 2 = AAudio
    var audioOut: Int
        get() = sp.getInt("aout", 0)
        set(v) {
            sp.edit().putInt("aout", v).apply(); bump()
        }

    var seekSeconds: Int
        get() = sp.getInt("seek", 10)
        set(v) {
            sp.edit().putInt("seek", v).apply(); bump()
        }

    // libVLC relative font size: 20 = small, 16 = medium, 12 = large
    var subSize: Int
        get() = sp.getInt("subsize", 16)
        set(v) {
            sp.edit().putInt("subsize", v).apply(); bump()
        }

    var lastPlayed: String
        get() = sp.getString("last", "") ?: ""
        set(v) {
            sp.edit().putString("last", v).apply(); bump()
        }

    fun position(path: String): Long = sp.getLong("pos_$path", 0L)

    fun setPosition(path: String, ms: Long) {
        sp.edit().putLong("pos_$path", ms).apply(); bump()
    }

    fun favourites(): Set<String> = sp.getStringSet("favs", emptySet()) ?: emptySet()

    fun toggleFavourite(path: String) {
        val s = favourites().toMutableSet()
        if (!s.add(path)) s.remove(path)
        sp.edit().putStringSet("favs", s).apply(); bump()
    }

    fun playlists(): Map<String, List<String>> {
        val m = LinkedHashMap<String, List<String>>()
        try {
            val o = JSONObject(sp.getString("playlists", "{}") ?: "{}")
            for (k in o.keys()) {
                val a = o.getJSONArray(k)
                m[k] = List(a.length()) { a.getString(it) }
            }
        } catch (e: Exception) {
        }
        return m
    }

    private fun playlistsJson(m: Map<String, List<String>>): String {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, JSONArray(v)) }
        return o.toString()
    }

    private fun savePlaylists(m: Map<String, List<String>>) {
        sp.edit().putString("playlists", playlistsJson(m)).apply(); bump()
    }

    fun createPlaylist(name: String) {
        val m = playlists().toMutableMap()
        if (!m.containsKey(name)) m[name] = emptyList()
        savePlaylists(m)
    }

    fun addToPlaylist(name: String, path: String) {
        val m = playlists().toMutableMap()
        m[name] = ((m[name] ?: emptyList()) + path).distinct()
        savePlaylists(m)
    }

    fun removeFromPlaylist(name: String, path: String) {
        val m = playlists().toMutableMap()
        val list = m[name] ?: return
        m[name] = list.filter { it != path }
        savePlaylists(m)
    }

    fun deletePlaylist(name: String) {
        val m = playlists().toMutableMap()
        m.remove(name)
        savePlaylists(m)
    }

    fun forget(path: String) {
        forgetAll(listOf(path))
    }

    // Called after files are deleted or moved to Private, so nothing points at them any more.
    fun forgetAll(paths: Collection<String>) {
        if (paths.isEmpty()) return
        val gone = paths.toSet()
        val favs = favourites().filter { it !in gone }.toMutableSet()
        val pl = LinkedHashMap<String, List<String>>()
        playlists().forEach { (k, v) -> pl[k] = v.filter { it !in gone } }
        val e = sp.edit()
        e.putStringSet("favs", favs)
        e.putString("playlists", playlistsJson(pl))
        gone.forEach { e.remove("pos_$it") }
        e.apply()
        bump()
    }

    fun recentStreams(): List<String> = try {
        val a = JSONArray(sp.getString("streams", "[]") ?: "[]")
        List(a.length()) { a.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }

    fun addStream(url: String) {
        val l = (listOf(url) + recentStreams()).distinct().take(10)
        sp.edit().putString("streams", JSONArray(l).toString()).apply(); bump()
    }

    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest(("vidflix:$pin").toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun hasPin(): Boolean = sp.contains("pin")
    fun setPin(pin: String) {
        sp.edit().putString("pin", hash(pin)).apply(); bump()
    }

    fun checkPin(pin: String): Boolean = sp.getString("pin", "") == hash(pin)
}

object PrivateVault {
    fun dir(ctx: Context): File = File(ctx.filesDir, "private").apply { mkdirs() }

    fun list(ctx: Context): List<MediaItem> =
        dir(ctx).listFiles()?.sortedBy { it.name }?.map {
            MediaItem(
                id = it.path.hashCode().toLong(),
                uri = Uri.fromFile(it),
                path = it.path,
                title = it.name,
                durationMs = 0,
                size = it.length(),
                folder = "Private",
                dateAdded = it.lastModified() / 1000
            )
        } ?: emptyList()

    // If a file with this name is already in the vault, use "name (1).ext", "name (2).ext"…
    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var n = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
            n++
        }
        return f
    }

    // Returns the copy inside the vault, or null if copying failed.
    fun copyIn(ctx: Context, item: MediaItem): File? {
        val dest = uniqueFile(dir(ctx), item.title)
        return try {
            File(item.path).inputStream().use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
            if (dest.length() > 0) {
                dest
            } else {
                dest.delete()
                null
            }
        } catch (e: Exception) {
            dest.delete()
            null
        }
    }

    fun restore(ctx: Context, file: File): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val uri = insert(ctx, file, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Vidflix")
                    ?: insert(ctx, file, MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Vidflix")
                    ?: return false
                val os = ctx.contentResolver.openOutputStream(uri) ?: return false
                os.use { o -> file.inputStream().use { it.copyTo(o) } }
            } else {
                val dest = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "Vidflix"
                ).apply { mkdirs() }
                file.copyTo(File(dest, file.name), overwrite = true)
            }
            file.delete()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun insert(ctx: Context, file: File, collection: Uri, relPath: String): Uri? = try {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
        }
        ctx.contentResolver.insert(collection, values)
    } catch (e: Exception) {
        null
    }
}
