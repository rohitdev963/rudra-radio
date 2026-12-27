package com.rudra.radio.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Local music repository supporting both MediaStore auto-scan and
 * persisted SAF folder picking (`OpenDocumentTree`).
 */
class LocalMusicRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasAudioPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        return ContextCompat.checkSelfPermission(appContext, audioPermission()) == PackageManager.PERMISSION_GRANTED
    }

    fun savedFolderUri(): Uri? =
        prefs.getString(KEY_FOLDER_URI, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun saveFolderUri(uri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        prefs.edit().putString(KEY_FOLDER_URI, uri.toString()).apply()
    }

    suspend fun scanAll(): List<AudioItem> = withContext(Dispatchers.IO) {
        val result = ArrayList<AudioItem>()
        val seenUris = HashSet<String>()

        if (hasAudioPermission()) {
            scanMediaStore(result, seenUris)
        }
        savedFolderUri()?.let { folder ->
            scanDocumentTree(folder, result, seenUris)
        }

        result.sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private fun scanMediaStore(out: MutableList<AudioItem>, seen: MutableSet<String>) {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 10000"
        runCatching {
            appContext.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.TITLE} ASC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext() && out.size < MAX_TRACKS) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val uriStr = contentUri.toString()
                    if (!seen.add(uriStr)) continue
                    val rawTitle = cursor.getString(titleCol).orEmpty().trim()
                    val dispName = cursor.getString(nameCol).orEmpty().substringBeforeLast('.')
                    val artist = cursor.getString(artistCol).orEmpty().takeUnless { it.equals("<unknown>", true) }.orEmpty()
                    val album = cursor.getString(albumCol).orEmpty().takeUnless { it.equals("<unknown>", true) }.orEmpty()
                    val albumId = cursor.getLong(albumIdCol)
                    val artUri = if (albumId > 0L) {
                        ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId).toString()
                    } else null
                    val ext = cursor.getString(nameCol).orEmpty().substringAfterLast('.', "").uppercase(Locale.ROOT)
                    out.add(
                        AudioItem(
                            id = "ms:$id",
                            title = rawTitle.ifEmpty { dispName.ifEmpty { "Track $id" } },
                            subtitle = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Local Audio" },
                            streamUrl = uriStr,
                            artworkUrl = artUri,
                            isLiveRadio = false,
                            codec = ext,
                            durationMs = cursor.getLong(durCol).coerceAtLeast(0L),
                            album = album,
                        )
                    )
                }
            }
        }
    }

    private fun scanDocumentTree(treeUri: Uri, out: MutableList<AudioItem>, seen: MutableSet<String>) {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        val stack = ArrayDeque<Pair<String, Int>>()
        stack.addLast(rootDocId to 0)
        var visited = 0

        while (stack.isNotEmpty() && out.size < MAX_TRACKS && visited < MAX_DOCUMENTS) {
            val (docId, depth) = stack.removeFirst()
            if (depth > MAX_DEPTH) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            runCatching {
                appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext() && out.size < MAX_TRACKS && visited < MAX_DOCUMENTS) {
                        visited++
                        val childId = cursor.getString(0) ?: continue
                        val name = cursor.getString(1).orEmpty()
                        val mime = cursor.getString(2).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            stack.addLast(childId to depth + 1)
                            continue
                        }
                        val lower = name.lowercase(Locale.ROOT)
                        val isAudio = mime.startsWith("audio/") || AUDIO_EXTENSIONS.any { lower.endsWith(it) }
                        if (!isAudio) continue
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val uriStr = docUri.toString()
                        if (!seen.add(uriStr)) continue
                        out.add(
                            AudioItem(
                                id = "saf:$childId",
                                title = name.substringBeforeLast('.').ifEmpty { name },
                                subtitle = "Local Folder",
                                streamUrl = uriStr,
                                isLiveRadio = false,
                                codec = name.substringAfterLast('.', "").uppercase(Locale.ROOT),
                            )
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "rudra_radio_v2_prefs"
        private const val KEY_FOLDER_URI = "music_folder_uri"
        private const val MAX_TRACKS = 3000
        private const val MAX_DOCUMENTS = 20000
        private const val MAX_DEPTH = 8
        private val AUDIO_EXTENSIONS = listOf(
            ".mp3", ".m4a", ".aac", ".flac", ".ogg", ".oga", ".opus", ".wav",
            ".3gp", ".amr", ".mid", ".midi", ".aif", ".aiff",
        )
    }
}
