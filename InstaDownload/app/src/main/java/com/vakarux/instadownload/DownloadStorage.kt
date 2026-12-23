package com.vakarux.instadownload

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore

internal fun String.takeSafe(maxCodePoints: Int = Int.MAX_VALUE): String = buildString {
    this@takeSafe.codePoints()
        .filter { it !in 0xD800..0xDFFF }
        .limit(maxCodePoints.toLong())
        .forEach(::appendCodePoint)
}

internal data class SaveOutcome(val fellBackToDefaultFolder: Boolean)

internal fun saveToDownloads(
    item: MediaResult,
    context: Context,
    settings: AppSettings,
    treeUri: String? = settings.downloadTreeUri
): SaveOutcome {
    val base = item.baseName.takeSafe().ifBlank { "instagram_${System.currentTimeMillis()}" }
    val fileName = if (item.isVideo) "$base.mp4" else "$base.jpg"
    val mimeType = if (item.isVideo) "video/mp4" else "image/jpeg"
    val (uri, fellBack) = try {
        saveTo(item, context, treeUri, fileName, mimeType) to false
    } catch (e: Exception) {
        if (treeUri == null || treeUri != settings.downloadTreeUri || canWriteTo(context, treeUri)) throw e
        settings.downloadTreeUri = null
        settings.downloadFolderName = AppSettings.DEFAULT_FOLDER_NAME
        saveTo(item, context, null, fileName, mimeType) to true
    }
    DownloadHistory.add(context, DownloadRecord(
        uri.toString(), fileName, mimeType, System.currentTimeMillis(), item.meta,
        item.width.takeIf { it < Int.MAX_VALUE } ?: 0, item.height, item.durationSec
    ))
    return SaveOutcome(fellBack)
}

private fun canWriteTo(context: Context, downloadTreeUri: String): Boolean = runCatching {
    val treeUri = Uri.parse(downloadTreeUri)
    val folder = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
    context.contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission } &&
        context.contentResolver.query(
            folder, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null
        )?.use { it.moveToFirst() } == true
}.getOrDefault(false)

internal fun freeFile(dir: java.io.File, fileName: String): java.io.File {
    val base = fileName.substringBeforeLast('.')
    val extension = fileName.substringAfterLast('.')
    return generateSequence(0) { it + 1 }
        .map { java.io.File(dir, if (it == 0) fileName else "$base ($it).$extension") }
        .first { !it.exists() }
}

private fun saveTo(
    item: MediaResult,
    context: Context,
    downloadTreeUri: String?,
    fileName: String,
    mimeType: String
): Uri {
    val mediaUrl = item.url
    val isVideo = item.isVideo
    val base = fileName.substringBeforeLast('.')

    if (downloadTreeUri != null) {
        val treeUri = Uri.parse(downloadTreeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, DocumentsContract.getTreeDocumentId(treeUri)
        )
        val fileUri = DocumentsContract.createDocument(
            context.contentResolver, parent, mimeType, fileName
        ) ?: throw Exception(context.getString(R.string.error_create_file_in_folder))
        cleanupOnFailure({ DocumentsContract.deleteDocument(context.contentResolver, fileUri) }) {
            context.contentResolver.openOutputStream(fileUri)?.use { out ->
                InstagramDownloader.downloadToStream(mediaUrl, out)
            } ?: throw Exception(context.getString(R.string.error_write_to_folder))
        }
        if (!isVideo) tagJpeg(item.meta) {
            context.contentResolver.openFileDescriptor(fileUri, "rw")?.use(it)
        }
        return fileUri
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/InstaDownload")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            item.meta?.let {
                put(MediaStore.MediaColumns.TITLE, it.caption?.takeSafe(100)?.ifBlank { null } ?: base)
                put(MediaStore.MediaColumns.ARTIST, it.username)
            }
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw Exception(context.getString(R.string.error_create_file_in_downloads))
        cleanupOnFailure({ resolver.delete(uri, null, null) }) {
            resolver.openOutputStream(uri)?.use { out ->
                InstagramDownloader.downloadToStream(mediaUrl, out)
            } ?: throw Exception(context.getString(R.string.error_create_file_in_downloads))
            if (!isVideo) tagJpeg(item.meta) { resolver.openFileDescriptor(uri, "rw")?.use(it) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri
    } else {
        try {
            val dir = java.io.File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "InstaDownload"
            ).apply { mkdirs() }
            val file = freeFile(dir, fileName)
            val part = java.io.File(dir, "${file.name}.part")
            cleanupOnFailure({ part.delete() }) {
                part.outputStream().use { InstagramDownloader.downloadToStream(mediaUrl, it) }
                if (!isVideo) tagJpeg(item.meta) {
                    ParcelFileDescriptor.open(part, ParcelFileDescriptor.MODE_READ_WRITE).use(it)
                }
                if (!part.renameTo(file)) throw Exception(context.getString(R.string.error_create_file_in_downloads))
            }
            return Uri.fromFile(file)
        } catch (e: SecurityException) {
            throw IntendedErrorException(
                R.string.error_storage_permission_lost,
                titleRes = R.string.error_storage_permission_title,
                cause = e
            )
        }
    }
}

internal inline fun <T> cleanupOnFailure(cleanup: () -> Unit, block: () -> T): T =
    try {
        block()
    } catch (e: Throwable) {
        runCatching { cleanup() }
        throw e
    }

private fun tagJpeg(meta: PostMeta?, withFd: ((ParcelFileDescriptor) -> Unit) -> Unit) {
    if (meta == null) return
    runCatching {
        withFd { pfd ->
            val exif = android.media.ExifInterface(pfd.fileDescriptor)
            meta.username?.let { exif.setAttribute(android.media.ExifInterface.TAG_ARTIST, it) }
            meta.caption?.let { exif.setAttribute(android.media.ExifInterface.TAG_IMAGE_DESCRIPTION, it) }
            exif.setAttribute(
                android.media.ExifInterface.TAG_USER_COMMENT,
                listOfNotNull(meta.url, meta.song?.let { "Song: $it" }).joinToString("\n")
            )
            if (meta.takenAtSec > 0) exif.setAttribute(
                android.media.ExifInterface.TAG_DATETIME_ORIGINAL,
                java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
                    .format(java.util.Date(meta.takenAtSec * 1000))
            )
            exif.saveAttributes()
        }
    }
}
