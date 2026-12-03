package dev.primecd.local

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import dev.primecd.lyrics.LyricsRepository

data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val track: Int,
    val folder: String,
    val path: String?,
    val mime: String,
    val sizeBytes: Long,
    val dateAdded: Long,
) {
    val albumArtUri: Uri get() = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId)

    /** A cover the user picked for this track or its album, else the album art from the media library. */
    val coverUri: Uri get() = dev.primecd.App.instance.covers.find("local:$uri", albumId) ?: albumArtUri

    /** Short codec label for the list, e.g. "FLAC" or "MP3 320k". */
    val badge: String
        get() {
            val codec = when {
                mime.contains("flac") -> "FLAC"
                mime.contains("mpeg") -> "MP3"
                mime.contains("ogg") || mime.contains("opus") -> "OGG"
                mime.contains("wav") -> "WAV"
                mime.contains("mp4") || mime.contains("aac") || mime.contains("m4a") -> "AAC"
                else -> mime.substringAfter('/').uppercase()
            }
            if (durationMs <= 0) return codec
            val kbps = sizeBytes * 8 / durationMs
            return if (codec in setOf("FLAC", "WAV")) codec else "$codec ${kbps}k"
        }
}

enum class SortMode(val label: String) { TITLE("Название"), ARTIST("Артист"), ALBUM("Альбом"), ADDED("Новые") }

/** Folder node for the "Плейлисты"-style browser: a path with its direct subfolders and tracks. */
data class FolderNode(val path: String, val name: String, val folders: List<String>, val tracks: List<LocalTrack>)

object LocalLibrary {

    fun scan(context: Context): List<LocalTrack> {
        val collection = if (Build.VERSION.SDK_INT >= 29)
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DISPLAY_NAME,
        )
        if (Build.VERSION.SDK_INT >= 29) projection += MediaStore.Audio.Media.RELATIVE_PATH
        val out = mutableListOf<LocalTrack>()
        context.contentResolver.query(
            collection, projection.toTypedArray(),
            "${MediaStore.Audio.Media.DURATION} >= ?", arrayOf("15000"), null,
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val rel = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val path = c.getString(7)
                val name = c.getString(11) ?: ""
                val folder = (if (rel >= 0) c.getString(rel) else null)?.trimEnd('/')
                    ?: path?.substringBeforeLast('/')?.substringAfter("/emulated/0/")
                    ?: ""
                val artist = c.getString(2)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: LyricsRepository.UNKNOWN_ARTIST
                out += LocalTrack(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    title = c.getString(1)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                    artist = artist,
                    album = c.getString(3) ?: "",
                    albumId = c.getLong(4),
                    durationMs = c.getLong(5),
                    track = c.getInt(6) % 1000,
                    folder = folder,
                    path = path,
                    mime = c.getString(8) ?: "audio/*",
                    sizeBytes = c.getLong(9),
                    dateAdded = c.getLong(10),
                )
            }
        }
        return out
    }

    fun sort(tracks: List<LocalTrack>, mode: SortMode, reversed: Boolean): List<LocalTrack> {
        val sorted = when (mode) {
            SortMode.TITLE -> tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            SortMode.ARTIST -> tracks.sortedWith(compareBy<LocalTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.album }.thenBy { it.track })
            SortMode.ALBUM -> tracks.sortedWith(compareBy<LocalTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.album }.thenBy { it.track })
            SortMode.ADDED -> tracks.sortedByDescending { it.dateAdded }
        }
        return if (reversed) sorted.reversed() else sorted
    }

    fun filter(tracks: List<LocalTrack>, query: String): List<LocalTrack> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return tracks
        return tracks.filter { t ->
            val hay = "${t.title} ${t.artist} ${t.album} ${t.folder}".lowercase()
            words.all { it in hay }
        }
    }

    /** Builds the node for [path] ("" is the root): a folder plays with its subfolders. */
    fun folder(tracks: List<LocalTrack>, path: String): FolderNode {
        val prefix = if (path.isEmpty()) "" else "$path/"
        val direct = mutableListOf<LocalTrack>()
        val subfolders = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)
        for (t in tracks) {
            when {
                t.folder == path -> direct += t
                t.folder.startsWith(prefix) || path.isEmpty() -> {
                    val rest = t.folder.removePrefix(prefix)
                    if (rest.isNotEmpty()) subfolders += prefix + rest.substringBefore('/')
                }
            }
        }
        return FolderNode(path, path.substringAfterLast('/').ifEmpty { "Все папки" }, subfolders.toList(),
            direct.sortedWith(compareBy<LocalTrack> { it.track }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }))
    }

    fun underFolder(tracks: List<LocalTrack>, path: String): List<LocalTrack> {
        if (path.isEmpty()) return tracks
        return tracks.filter { it.folder == path || it.folder.startsWith("$path/") }
            .sortedWith(compareBy<LocalTrack> { it.folder }.thenBy { it.track }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }
}
