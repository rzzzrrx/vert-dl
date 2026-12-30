package com.vertdl.downloader.util

import android.app.DownloadManager
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import com.vertdl.downloader.data.db.DownloadTaskEntity
import com.vertdl.downloader.data.model.DownloadCategory
import com.vertdl.downloader.data.model.ProtocolDownloadConfig
import com.vertdl.downloader.engine.resolver.LinkResolver
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

object MediaStoreHelper {

    sealed class DeleteMediaResult {
        data object Deleted : DeleteMediaResult()
        data class RequiresUserConfirmation(val intentSender: IntentSender) : DeleteMediaResult()
        data class Failed(val reason: String) : DeleteMediaResult()
    }

    const val DEFAULT_DOWNLOAD_RELATIVE_PATH = "Download/vert-dl"
    const val DEFAULT_AUDIO_RELATIVE_PATH = "Download/vert-dl/Converted"

    // Separate folders, so a video and an audio file with the same name don't overwrite each other
    const val ADD_AUDIO_VIDEO_CACHE = "add_audio_video"
    const val ADD_AUDIO_AUDIO_CACHE = "add_audio_audio"
    const val COMBINE_AUDIO_CACHE = "combine_audio"
    const val CONVERTED_RELATIVE_PATH = "$DEFAULT_DOWNLOAD_RELATIVE_PATH/Converted"
    private const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"
    private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"
    private const val EXPORT_BUFFER_BYTES = 1024 * 1024
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "opus", "flac", "wav", "ogg", "mka", "aac")
    private val json = Json { ignoreUnknownKeys = true }

    internal data class TaskFolderTarget(
        val customTreeUri: String?,
        val relativePath: String,
        val fallbackDir: File?
    )

    fun getAppDownloadDir(
        context: Context,
        category: DownloadCategory = DownloadCategory.OTHERS,
        forcePrivate: Boolean = false
    ): File {
        // On Android 10+ (Scoped Storage) or when exporting to a custom SAF folder, stage in
        // internal private storage so only the single exported MediaStore/SAF file is visible
        // to the user's Files app (avoiding duplicate copies in Download/ or Android/data/).
        if (!forcePrivate && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (publicDir != null) {
                val appDir = File(publicDir, "vert-dl/${category.folderName}")
                if ((appDir.exists() || appDir.mkdirs()) && appDir.canWrite()) {
                    return appDir
                }
            }
        }
        return File(context.filesDir, "vert_dl_work/${category.folderName}").apply { mkdirs() }
    }

    fun getAppAudioDir(context: Context): File {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (publicDir != null) {
                val appDir = File(publicDir, "vert-dl/Converted")
                if ((appDir.exists() || appDir.mkdirs()) && appDir.canWrite()) {
                    return appDir
                }
            }
        }
        return File(context.filesDir, "vert_dl_work/Converted").apply { mkdirs() }
    }

    /** Where Combine Audio writes its file before it is published to Download/vert-dl/Converted. */
    fun getCombineAudioOutputDir(context: Context): File =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            getAppAudioDir(context)
        } else {
            combineAudioStagingDir(context).apply { mkdirs() }
        }

    private fun combineAudioStagingDir(context: Context): File =
        File(context.filesDir, "vert_dl_work/CombineAudio")

    /** Removes working copies left behind when the app was killed. Only for use at startup. */
    fun clearCombineAudioFiles(context: Context) {
        clearPickedCopies(context, COMBINE_AUDIO_CACHE)
        combineAudioStagingDir(context).deleteRecursively()
    }

    /** Where Add Audio writes its MP4 before it is published to Download/vert-dl. */
    fun getAddAudioOutputDir(context: Context): File {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (publicDir != null) {
                val appDir = File(publicDir, "vert-dl")
                if ((appDir.exists() || appDir.mkdirs()) && appDir.canWrite()) {
                    return appDir
                }
            }
        }
        return addAudioStagingDir(context).apply { mkdirs() }
    }

    private fun addAudioStagingDir(context: Context): File =
        File(context.filesDir, "vert_dl_work/AddAudio")

    /** Removes working copies left behind when the app was killed. Only for use at startup. */
    fun clearAddAudioFiles(context: Context) {
        clearPickedCopies(context, ADD_AUDIO_VIDEO_CACHE)
        clearPickedCopies(context, ADD_AUDIO_AUDIO_CACHE)
        // Before Android 10 this folder can hold finished exports, see getAddAudioOutputDir
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            addAudioStagingDir(context).deleteRecursively()
        }
    }

    fun clearPickedCopies(context: Context, cacheFolder: String) {
        File(context.cacheDir, cacheFolder).deleteRecursively()
    }

    fun isInternalAppWorkingFile(context: Context, file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (canonical.isBlank()) return false
        val privateRoots = listOfNotNull(
            context.filesDir,
            context.cacheDir,
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ).mapNotNull { dir ->
            runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                .trimEnd('/')
                .takeIf { it.isNotBlank() && it != "/" }
        }
        return privateRoots.any { root -> canonical.startsWith("$root/") || canonical == root }
    }

    /**
     * Indexes or publishes a completed download/audio file into Android's public MediaStore.
     * Downloads go into Download/vert-dl/{Videos,Musics,Compressed,Others}, while converted
     * video-to-audio files stay in their own Download/vert-dl/Converted folder.
     *
     * [checkActive] runs between copied blocks and may throw [CancellationException] to abort a long
     * copy. Whenever the copy doesn't finish, the half-written entry is removed again.
     *
     * [targetRelativePath] replaces the folder that is otherwise chosen from [isAudio] and [category].
     */
    fun publishToMediaStore(
        context: Context,
        sourceFile: File,
        mimeType: String,
        isAudio: Boolean,
        category: DownloadCategory? = null,
        checkActive: () -> Unit = {},
        targetRelativePath: String? = null
    ): Uri? {
        if (!sourceFile.exists()) return null

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || isInPublicMediaDirectory(sourceFile)) {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(sourceFile.absolutePath),
                arrayOf(mimeType),
                null
            )
            return Uri.fromFile(sourceFile)
        }

        if (freeSharedStorageBytes() in 0L until sourceFile.length()) return null

        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = targetRelativePath ?: if (isAudio) {
            "${Environment.DIRECTORY_DOWNLOADS}/vert-dl/Converted"
        } else {
            val sub = (category ?: DownloadCategory.OTHERS).folderName
            "${Environment.DIRECTORY_DOWNLOADS}/vert-dl/$sub"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection, values) ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("MediaStore returned no output stream")
            out.use { copyWholeFile(sourceFile, it, checkActive) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            if (e is CancellationException) throw e
            null
        }
    }

    /** Free space on the volume holding Download/, or -1 when it can't be determined. */
    fun freeSharedStorageBytes(): Long =
        runCatching { Environment.getExternalStorageDirectory()?.usableSpace }
            .getOrNull()
            ?.takeIf { it > 0L } // 0 is also returned when the volume can't be queried
            ?: -1L

    internal fun copyWholeFile(sourceFile: File, out: OutputStream, checkActive: () -> Unit) {
        val expectedBytes = sourceFile.length()
        var copiedBytes = 0L
        sourceFile.inputStream().use { input ->
            val buffer = ByteArray(EXPORT_BUFFER_BYTES)
            while (true) {
                checkActive()
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                copiedBytes += read
            }
        }
        if (copiedBytes != expectedBytes) {
            throw IOException("Copied $copiedBytes of $expectedBytes bytes")
        }
    }

    /**
     * Removes half-written exports left behind when the app was killed during a copy. They are hidden
     * from the user but keep occupying storage. Only entries older than [startedBeforeMs] are removed,
     * so exports of the current process are never touched.
     */
    fun deleteAbandonedExports(context: Context, startedBeforeMs: Long): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val selection = "${MediaStore.MediaColumns.IS_PENDING} = 1" +
            " AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?" +
            " AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" +
            " AND ${MediaStore.MediaColumns.DATE_ADDED} < ?"
        val args = arrayOf(
            context.packageName,
            "$DEFAULT_DOWNLOAD_RELATIVE_PATH/%",
            (startedBeforeMs / 1000L).toString()
        )
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val queryArgs = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            resolver.query(collection, projection, queryArgs, null)
        } else {
            @Suppress("DEPRECATION")
            resolver.query(MediaStore.setIncludePending(collection), projection, selection, args, null)
        }
        val ids = cursor?.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }.orEmpty()
        return ids.count { id ->
            runCatching {
                resolver.delete(ContentUris.withAppendedId(collection, id), null, null) > 0
            }.getOrDefault(false)
        }
    }

    fun formatFolderUriForDisplay(uriString: String?): String {
        if (uriString.isNullOrBlank()) return "Default (vert-dl)"
        val decoded = Uri.decode(uriString)
        val treePart = decoded.substringAfter("/tree/", missingDelimiterValue = decoded)
        val pathPart = treePart.substringAfter(':', missingDelimiterValue = treePart)
        return pathPart.ifBlank { decoded }
    }

    fun exportToTreeUri(
        context: Context,
        sourceFile: File,
        treeUriString: String,
        mimeType: String,
        checkActive: () -> Unit = {}
    ): Uri? {
        if (!sourceFile.exists() || treeUriString.isBlank()) return null
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return null
        val resolver = context.contentResolver
        var createdUri: Uri? = null
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val newUri = DocumentsContract.createDocument(
                resolver,
                parentDocUri,
                mimeType,
                sourceFile.name
            ) ?: return null
            createdUri = newUri
            val out = resolver.openOutputStream(newUri) ?: throw IOException("Folder returned no output stream")
            out.use { copyWholeFile(sourceFile, it, checkActive) }
            newUri
        } catch (e: Exception) {
            // Don't leave a partial copy behind: the caller falls back to Download/vert-dl
            createdUri?.let { partial -> runCatching { DocumentsContract.deleteDocument(resolver, partial) } }
            if (e is CancellationException) throw e
            null
        }
    }

    /**
     * Deletes an exported MediaStore, SAF document, or file:// URI.
     * Catches SecurityException cleanly when external files were moved/deleted or ownership changed.
     */
    fun deleteExportedUri(context: Context, uriString: String): Boolean {
        val trimmed = uriString.trim()
        if (trimmed.isBlank()) return false
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false

        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let(::File) ?: return false
            return runCatching { !file.exists() || file.delete() }.getOrDefault(false)
        }

        if (uri.scheme.equals("content", ignoreCase = true)) {
            val resolver = context.contentResolver
            if (DocumentsContract.isDocumentUri(context, uri) && uri.authority != MEDIA_DOCUMENTS_AUTHORITY) {
                val docDeleted = try {
                    DocumentsContract.deleteDocument(resolver, uri)
                } catch (_: SecurityException) {
                    false
                } catch (_: Exception) {
                    false
                }
                if (docDeleted) return true
            }
            val targetUri = resolveMediaStoreUriFromDocument(context, uri) ?: uri
            return try {
                resolver.delete(targetUri, null, null) > 0
            } catch (_: SecurityException) {
                false
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    /**
     * Deletes a user-selected source media file located in any folder (including external SAF
     * folders outside `Download/vert-dl` on Android 10–15 Scoped Storage).
     *
     * Tries in order:
     * 1. SAF `DocumentsContract.deleteDocument` on the picked document URI.
     * 2. Direct `File.delete()` when writable + MediaStore cleanup.
     * 3. Direct `ContentResolver.delete()` on the resolved MediaStore URI.
     * 4. Android 10 `RecoverableSecurityException` or Android 11+ `MediaStore.createDeleteRequest`
     *    confirmation `IntentSender` when the file is owned by another app.
     */
    fun deleteOriginalMedia(
        context: Context,
        sourceFile: File?,
        sourceUri: Uri?
    ): DeleteMediaResult {
        val resolver = context.contentResolver

        // 1. SAF document deletion (works directly for externalstorage.documents / downloads.documents)
        if (sourceUri != null &&
            sourceUri.scheme.equals("content", ignoreCase = true) &&
            DocumentsContract.isDocumentUri(context, sourceUri) &&
            sourceUri.authority != MEDIA_DOCUMENTS_AUTHORITY
        ) {
            val docDeleted = runCatching {
                DocumentsContract.deleteDocument(resolver, sourceUri)
            }.getOrDefault(false)
            if (docDeleted) {
                return DeleteMediaResult.Deleted
            }
        }

        // Resolve the real on-disk file (skip app-internal cache/work temp copies)
        val realFile = when {
            sourceFile != null && !isInternalAppWorkingFile(context, sourceFile) -> sourceFile
            sourceUri != null -> resolveDirectReadableFile(context, sourceUri)
                ?.takeUnless { isInternalAppWorkingFile(context, it) }
            else -> null
        }

        // 2. Direct filesystem delete (works on Android <= 9 or app-owned directories)
        if (realFile != null && realFile.exists()) {
            val deletedDirect = runCatching { realFile.delete() }.getOrDefault(false)
            if (deletedDirect || !realFile.exists()) {
                runCatching {
                    MediaScannerConnection.scanFile(context, arrayOf(realFile.absolutePath), null, null)
                }
                return DeleteMediaResult.Deleted
            }
        }

        // 3. Resolve MediaStore content URI (from media.documents, media URI, or DATA path query)
        val mediaUri = resolveMediaStoreUri(context, realFile, sourceUri)
        if (mediaUri != null) {
            try {
                if (resolver.delete(mediaUri, null, null) > 0) {
                    return DeleteMediaResult.Deleted
                }
            } catch (sec: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                    return DeleteMediaResult.RequiresUserConfirmation(sec.userAction.actionIntent.intentSender)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val sender = runCatching {
                        MediaStore.createDeleteRequest(resolver, listOf(mediaUri)).intentSender
                    }.getOrNull()
                    if (sender != null) {
                        return DeleteMediaResult.RequiresUserConfirmation(sender)
                    }
                }
            } catch (_: Exception) {
                // Fall through to createDeleteRequest / fallback attempts below
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && (realFile == null || realFile.exists())) {
                val sender = runCatching {
                    MediaStore.createDeleteRequest(resolver, listOf(mediaUri)).intentSender
                }.getOrNull()
                if (sender != null) {
                    return DeleteMediaResult.RequiresUserConfirmation(sender)
                }
            }
        }

        // 4. Generic content URI delete fallback
        if (sourceUri != null && sourceUri.scheme.equals("content", ignoreCase = true) &&
            sourceUri.authority != MEDIA_DOCUMENTS_AUTHORITY
        ) {
            val deleted = runCatching { resolver.delete(sourceUri, null, null) > 0 }.getOrDefault(false)
            if (deleted) return DeleteMediaResult.Deleted
        }

        // 5. File URI fallback
        if (sourceUri != null && sourceUri.scheme.equals("file", ignoreCase = true)) {
            val f = sourceUri.path?.let(::File)
            if (f != null && (!f.exists() || runCatching { f.delete() }.getOrDefault(false))) {
                return DeleteMediaResult.Deleted
            }
        }

        if (realFile != null && !realFile.exists()) {
            return DeleteMediaResult.Deleted
        }

        return DeleteMediaResult.Failed("Android storage denied deletion")
    }

    internal fun parseMediaDocumentId(docId: String?): Pair<String, Long>? {
        val raw = docId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sep = raw.indexOf(':')
        if (sep <= 0) return null
        val type = raw.substring(0, sep).lowercase()
        val id = raw.substring(sep + 1).toLongOrNull() ?: return null
        return type to id
    }

    internal fun resolveMediaStoreUriFromDocument(context: Context, uri: Uri): Uri? {
        if (!uri.scheme.equals("content", ignoreCase = true)) return null
        if (uri.authority == MediaStore.AUTHORITY) return uri
        if (uri.authority != MEDIA_DOCUMENTS_AUTHORITY) return null
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val (type, id) = parseMediaDocumentId(docId) ?: return null
        val collection = when (type) {
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }
        return ContentUris.withAppendedId(collection, id)
    }

    private fun resolveMediaStoreUri(context: Context, file: File?, sourceUri: Uri?): Uri? {
        if (sourceUri != null) {
            resolveMediaStoreUriFromDocument(context, sourceUri)?.let { return it }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                DocumentsContract.isDocumentUri(context, sourceUri)
            ) {
                runCatching { MediaStore.getMediaUri(context, sourceUri) }.getOrNull()?.let { return it }
            }
        }
        val path = file?.absolutePath?.takeIf { it.isNotBlank() } ?: return null
        val resolver = context.contentResolver
        val collections = listOf(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external")
        )
        @Suppress("DEPRECATION")
        val dataCol = MediaStore.MediaColumns.DATA
        for (collection in collections) {
            val found = runCatching {
                resolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "$dataCol = ?",
                    arrayOf(path),
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        ContentUris.withAppendedId(collection, id)
                    } else {
                        null
                    }
                }
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun isInPublicMediaDirectory(file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val publicRoots = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        ).map { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        return publicRoots.any { root -> canonical.startsWith("$root/") || canonical == root }
    }

    /**
     * Resolves a direct readable [File] path from [uri] whenever possible (`file://`, SAF `primary:` /
     * `raw:` documents, or `MediaStore.MediaColumns.DATA`), avoiding an unnecessary full-file copy.
     * Falls back to copying into the app cache only when the provider path is not directly readable.
     */
    fun copyUriToTempFile(context: Context, uri: Uri, cacheFolder: String = "picked_media"): File? {
        resolveDirectReadableFile(context, uri)?.let { return it }

        val resolver = context.contentResolver
        val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: "picked_media_${System.currentTimeMillis()}"

        val cacheDir = File(context.cacheDir, cacheFolder).apply { mkdirs() }
        val target = File(cacheDir, displayName)
        return try {
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: return null
            target
        } catch (_: Exception) {
            null
        }
    }

    fun resolveDirectReadableFile(context: Context, uri: Uri): File? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val f = uri.path?.let(::File)
            if (f != null && f.exists() && f.canRead()) return f
        }

        if (DocumentsContract.isDocumentUri(context, uri)) {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (docId != null) {
                if (docId.startsWith("raw:")) {
                    val rawFile = File(docId.removePrefix("raw:"))
                    if (rawFile.exists() && rawFile.canRead()) return rawFile
                }
                if (uri.authority == "com.android.externalstorage.documents") {
                    val split = docId.split(":", limit = 2)
                    if (split.size == 2 && split[0].equals("primary", ignoreCase = true)) {
                        val candidate = File(Environment.getExternalStorageDirectory(), split[1])
                        if (candidate.exists() && candidate.canRead()) return candidate
                    }
                }
            }
        }

        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                @Suppress("DEPRECATION")
                val dataCol = MediaStore.MediaColumns.DATA
                context.contentResolver.query(uri, arrayOf(dataCol), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val path = cursor.getString(0)
                        if (!path.isNullOrBlank()) {
                            val candidate = File(path)
                            if (candidate.exists() && candidate.canRead()) return candidate
                        }
                    }
                }
            }
        }
        return null
    }

    /** Size of a published file, or 0 when it is missing or can't be opened. */
    fun publishedSizeBytes(context: Context, uri: Uri): Long {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.path?.let(::File)?.length() ?: 0L
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    /** Name a published file ended up with. MediaStore numbers it when the wanted name was taken. */
    fun publishedDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
    }

    /** A still from the start of the video, turned upright, or null when it can't be decoded. */
    fun loadVideoThumbnail(path: String, maxEdgePx: Int = 640): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val frame = retriever.getFrameAtTime(0L) ?: return null
            val scale = maxEdgePx.toFloat() / maxOf(frame.width, frame.height)
            if (scale >= 1f) {
                frame
            } else {
                Bitmap.createScaledBitmap(
                    frame,
                    (frame.width * scale).toInt().coerceAtLeast(1),
                    (frame.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun sharePathOrUri(context: Context, pathOrUri: String, mimeType: String): Boolean = runCatching {
        val uri = if (pathOrUri.startsWith("content://", ignoreCase = true)) {
            Uri.parse(pathOrUri)
        } else {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(pathOrUri))
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri) // lets the share sheet itself read the file
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, "Share with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)

    fun openFileWithExternalApp(context: Context, file: File, mimeType: String?) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Open with"))
        }
    }

    fun openTaskMedia(context: Context, task: DownloadTaskEntity) {
        val outputFile = task.outputFilePath.takeIf { it.isNotBlank() }?.let(::File)
        if (outputFile != null && outputFile.exists()) {
            openFileWithExternalApp(context, outputFile, task.mimeType)
            return
        }

        val exportedUris = parseExportedUris(task.exportedUrisJson)
        val convertedFile = task.convertedAudioPath?.takeIf { it.isNotBlank() }?.let(::File)
        val audioMime = convertedFile?.name?.let { LinkResolver.guessMimeFromFileName(it) }
            ?: task.audioFormat.mimeType

        val audioUris = selectAudioUriCandidates(exportedUris, convertedFile)
        for (uriStr in audioUris) {
            if (openUriWithExternalApp(context, uriStr, audioMime)) return
        }

        if (convertedFile != null && convertedFile.exists()) {
            openFileWithExternalApp(context, convertedFile, audioMime)
            return
        }

        val fallbackMime = if (convertedFile != null) audioMime else task.mimeType
        for (uriStr in exportedUris) {
            if (uriStr !in audioUris && openUriWithExternalApp(context, uriStr, fallbackMime)) {
                return
            }
        }

        runCatching {
            Toast.makeText(context, "File no longer exists on device", Toast.LENGTH_SHORT).show()
        }
    }

    fun openDefaultVertDlFolder(context: Context): Boolean {
        val defaultDir = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?.let { File(it, "vert-dl") }
        }.getOrNull()
        return openFolder(
            context = context,
            customTreeUri = null,
            targetRelativePath = DEFAULT_DOWNLOAD_RELATIVE_PATH,
            fallbackDir = defaultDir
        )
    }

    fun openFolderForTask(context: Context, task: DownloadTaskEntity): Boolean {
        val target = resolveTaskFolderTarget(task)
        return openFolder(
            context = context,
            customTreeUri = target.customTreeUri,
            targetRelativePath = target.relativePath,
            fallbackDir = target.fallbackDir
        )
    }

    fun openContainingFolder(context: Context, file: File) {
        val folder = file.parentFile ?: return
        val relPath = extractRelativePathFromFile(folder) ?: DEFAULT_DOWNLOAD_RELATIVE_PATH
        openFolder(
            context = context,
            customTreeUri = null,
            targetRelativePath = relPath,
            fallbackDir = folder
        )
    }

    fun openFolder(
        context: Context,
        customTreeUri: String? = null,
        targetRelativePath: String = DEFAULT_DOWNLOAD_RELATIVE_PATH,
        fallbackDir: File? = null
    ): Boolean {
        // 1) Configured SAF tree URI: resolve via buildDocumentUriUsingTree and launch ACTION_VIEW
        if (!customTreeUri.isNullOrBlank()) {
            val treeUri = runCatching { Uri.parse(customTreeUri.trim()) }.getOrNull()
            if (treeUri != null) {
                val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                val docUri = if (!docId.isNullOrBlank()) {
                    runCatching { DocumentsContract.buildDocumentUriUsingTree(treeUri, docId) }.getOrNull()
                } else {
                    treeUri
                }
                if (docUri != null) {
                    if (tryStartFolderViewIntent(
                            context = context,
                            uri = docUri,
                            mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
                            grantUriPermissions = true
                        )
                    ) {
                        return true
                    }
                    if (tryStartFolderViewIntent(
                            context = context,
                            uri = docUri,
                            mimeType = "resource/folder",
                            grantUriPermissions = true
                        )
                    ) {
                        return true
                    }
                }
            }
        }

        // 2) Primary external storage DocumentsUI URI for the target relative path
        val cleanRel = targetRelativePath.trim().trim('/').ifEmpty { DEFAULT_DOWNLOAD_RELATIVE_PATH }
        val primaryDocUri = runCatching {
            DocumentsContract.buildDocumentUri(
                EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                buildPrimaryExternalDocumentId(cleanRel)
            )
        }.getOrNull()
        if (primaryDocUri != null &&
            tryStartFolderViewIntent(
                context = context,
                uri = primaryDocUri,
                mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
                grantUriPermissions = false
            )
        ) {
            return true
        }

        // 3) Third-party file manager directory intent ("resource/folder") via FileProvider or doc URI
        val resolvedDir = resolveExistingOrCreatableFolder(fallbackDir, cleanRel)
        if (resolvedDir != null) {
            val folderUri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", resolvedDir)
            }.getOrNull()
            if (folderUri != null &&
                tryStartFolderViewIntent(
                    context = context,
                    uri = folderUri,
                    mimeType = "resource/folder",
                    grantUriPermissions = true
                )
            ) {
                return true
            }
        }
        if (primaryDocUri != null &&
            tryStartFolderViewIntent(
                context = context,
                uri = primaryDocUri,
                mimeType = "resource/folder",
                grantUriPermissions = false
            )
        ) {
            return true
        }

        // 4) Final fallback: system Downloads viewer + path toast
        val displayLocation = resolvedDir?.absolutePath ?: cleanRel
        runCatching {
            Toast.makeText(context, "Saved in: $displayLocation", Toast.LENGTH_LONG).show()
        }
        return runCatching {
            val downloadsIntent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(downloadsIntent)
            true
        }.getOrDefault(false)
    }

    internal fun buildPrimaryExternalDocumentId(relativePath: String): String {
        val clean = relativePath.trim().trim('/')
        return if (clean.isEmpty()) "primary:" else "primary:$clean"
    }

    internal fun extractRelativePathFromFile(
        folder: File,
        storageRoot: File? = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
    ): String? {
        val rootPath = storageRoot?.let {
            runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
        } ?: return null
        val folderPath = runCatching { folder.canonicalPath }.getOrDefault(folder.absolutePath)
        val relPath = when {
            folderPath == rootPath -> ""
            folderPath.startsWith("$rootPath/") -> folderPath.removePrefix("$rootPath/")
            else -> return null
        }
        val normalized = relPath.trimStart('/')
        if (normalized.equals("Android/data", ignoreCase = true) ||
            normalized.startsWith("Android/data/", ignoreCase = true) ||
            normalized.equals("Android/obb", ignoreCase = true) ||
            normalized.startsWith("Android/obb/", ignoreCase = true)
        ) {
            return null
        }
        return relPath
    }

    internal fun resolveTaskFolderTarget(
        task: DownloadTaskEntity,
        storageRoot: File? = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
    ): TaskFolderTarget {
        val customFolderUri = runCatching {
            json.decodeFromString<ProtocolDownloadConfig>(task.protocolMetadataJson)
                .customFolderUri
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()

        val outputFile = task.outputFilePath.takeIf { it.isNotBlank() }?.let(::File)
        val convertedFile = task.convertedAudioPath?.takeIf { it.isNotBlank() }?.let(::File)
        val outputExists = outputFile?.exists() == true
        val category = LinkResolver.classifyCategory(task.fileName, task.mimeType)
        val categoryRelativePath = "$DEFAULT_DOWNLOAD_RELATIVE_PATH/${category.folderName}"

        if (outputExists && outputFile != null) {
            val parent = outputFile.parentFile
            val rel = parent?.let { extractRelativePathFromFile(it, storageRoot) } ?: categoryRelativePath
            return TaskFolderTarget(
                customTreeUri = customFolderUri,
                relativePath = rel,
                fallbackDir = parent
            )
        }

        if (convertedFile != null) {
            val parent = convertedFile.parentFile
            val rel = parent?.let { extractRelativePathFromFile(it, storageRoot) } ?: DEFAULT_AUDIO_RELATIVE_PATH
            return TaskFolderTarget(
                customTreeUri = null,
                relativePath = rel,
                fallbackDir = parent
            )
        }

        if (customFolderUri != null) {
            return TaskFolderTarget(
                customTreeUri = customFolderUri,
                relativePath = categoryRelativePath,
                fallbackDir = outputFile?.parentFile
            )
        }

        if (outputFile != null) {
            val parent = outputFile.parentFile
            val rel = parent?.let { extractRelativePathFromFile(it, storageRoot) } ?: categoryRelativePath
            return TaskFolderTarget(
                customTreeUri = null,
                relativePath = rel,
                fallbackDir = parent
            )
        }

        val exportedUris = parseExportedUris(task.exportedUrisJson)
        if (exportedUris.any(::isAudioUri)) {
            return TaskFolderTarget(
                customTreeUri = null,
                relativePath = DEFAULT_AUDIO_RELATIVE_PATH,
                fallbackDir = null
            )
        }

        return TaskFolderTarget(
            customTreeUri = null,
            relativePath = categoryRelativePath,
            fallbackDir = null
        )
    }

    internal fun parseExportedUris(exportedUrisJson: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(exportedUrisJson) }
            .getOrDefault(emptyList())
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    internal fun selectAudioUriCandidates(
        exportedUris: List<String>,
        convertedFile: File?
    ): List<String> {
        if (exportedUris.isEmpty()) return emptyList()
        val convertedName = convertedFile?.name
        return exportedUris.filter { uriStr ->
            isAudioUri(uriStr) || (convertedName != null && uriStr.contains(convertedName, ignoreCase = true))
        }
    }

    private fun isAudioUri(uriString: String): Boolean {
        if (uriString.contains("/audio/", ignoreCase = true) ||
            uriString.contains("/converted/", ignoreCase = true)
        ) {
            return true
        }
        val pathPart = uriString.substringBefore('?').substringBefore('#')
        val ext = pathPart.substringAfterLast('.', "").lowercase()
        return ext in AUDIO_EXTENSIONS
    }

    fun openPathOrUri(context: Context, pathOrUri: String, mimeType: String?): Boolean {
        val trimmed = pathOrUri.trim()
        if (trimmed.isBlank()) return false
        if (trimmed.startsWith("content://", ignoreCase = true) || trimmed.startsWith("file://", ignoreCase = true)) {
            return openUriWithExternalApp(context, trimmed, mimeType)
        }
        val file = File(trimmed)
        if (!file.exists()) return false
        openFileWithExternalApp(context, file, mimeType)
        return true
    }

    private fun openUriWithExternalApp(context: Context, uriString: String, mimeType: String?): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let(::File) ?: return false
            if (!file.exists()) return false
            openFileWithExternalApp(context, file, mimeType)
            return true
        }
        if (!uri.scheme.equals("content", ignoreCase = true)) return false

        val exists = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
        if (!exists) return false

        val resolvedMime = mimeType?.takeIf { it.isNotBlank() }
            ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "Open with"))
            true
        }.getOrDefault(false)
    }

    private fun tryStartFolderViewIntent(
        context: Context,
        uri: Uri,
        mimeType: String,
        grantUriPermissions: Boolean
    ): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(
                if (grantUriPermissions) {
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK
                } else {
                    Intent.FLAG_ACTIVITY_NEW_TASK
                }
            )
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun resolveExistingOrCreatableFolder(fallbackDir: File?, cleanRel: String): File? {
        if (fallbackDir != null && (fallbackDir.exists() || fallbackDir.mkdirs())) {
            return fallbackDir
        }
        val storageCandidate = runCatching {
            File(Environment.getExternalStorageDirectory(), cleanRel)
        }.getOrNull()
        if (storageCandidate != null && (storageCandidate.exists() || storageCandidate.mkdirs())) {
            return storageCandidate
        }
        return fallbackDir?.parentFile?.takeIf { it.exists() }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var unitIdx = 0
        while (value >= 1024.0 && unitIdx < units.lastIndex) {
            value /= 1024.0
            unitIdx++
        }
        return "%.2f %s".format(value, units[unitIdx])
    }

    fun formatSpeed(bytesPerSec: Long): String =
        if (bytesPerSec <= 0L) "0 KB/s" else "${formatBytes(bytesPerSec)}/s"

    fun formatEta(downloaded: Long, total: Long, speedBps: Long): String {
        if (total <= 0L || speedBps <= 0L || downloaded >= total) return "--:--"
        val remainingSec = (total - downloaded) / speedBps
        val hrs = remainingSec / 3600
        val mins = (remainingSec % 3600) / 60
        val secs = remainingSec % 60
        return if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs) else "%02d:%02d".format(mins, secs)
    }
}
