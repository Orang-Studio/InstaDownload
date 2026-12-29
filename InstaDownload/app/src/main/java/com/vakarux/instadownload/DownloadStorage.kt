package com.vakarux.instadownload

import android.content.ContentValues
import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

internal fun String.takeSafe(maxCodePoints: Int = Int.MAX_VALUE): String = buildString {
    this@takeSafe.codePoints()
        .filter { it !in 0xD800..0xDFFF }
        .limit(maxCodePoints.toLong())
        .forEach(::appendCodePoint)
}

private val lastSavedAtSec = AtomicLong()

internal fun nextSavedAtSec(nowSec: Long = System.currentTimeMillis() / 1000): Long =
    lastSavedAtSec.updateAndGet { maxOf(it + 1, nowSec) }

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
        tagMedia(item) {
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
            tagMedia(item) { resolver.openFileDescriptor(uri, "rw")?.use(it) }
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
                tagMedia(item) {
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

private fun tagMedia(item: MediaResult, withFd: ((ParcelFileDescriptor) -> Unit) -> Unit) {
    val meta = item.meta ?: return
    val savedAtSec = nextSavedAtSec()
    runCatching {
        withFd { pfd ->
            if (!item.isVideo) tagJpeg(meta, savedAtSec, pfd)
            else setMp4CreationTime(
                FileInputStream(pfd.fileDescriptor).channel,
                FileOutputStream(pfd.fileDescriptor).channel,
                savedAtSec
            )
        }
    }
}

private fun tagJpeg(meta: PostMeta, savedAtSec: Long, pfd: ParcelFileDescriptor) {
    val exif = ExifInterface(pfd.fileDescriptor)
    meta.username?.let { exif.setAttribute(ExifInterface.TAG_ARTIST, it) }
    meta.caption?.let { exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, it) }
    exif.setAttribute(
        ExifInterface.TAG_USER_COMMENT,
        listOfNotNull(meta.url, meta.song?.let { "Song: $it" }).joinToString("\n")
    )
    val savedAt = Date(savedAtSec * 1000)
    exif.setAttribute(
        ExifInterface.TAG_DATETIME_ORIGINAL,
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(savedAt)
    )
    exif.setAttribute(
        "OffsetTimeOriginal",
        SimpleDateFormat("XXX", Locale.US).format(savedAt).replace("Z", "+00:00")
    )
    exif.saveAttributes()
}

private const val MP4_EPOCH_OFFSET_SEC = 2_082_844_800L

internal fun setMp4CreationTime(input: FileChannel, output: FileChannel, epochSec: Long): Boolean {
    fun read(position: Long, size: Int): ByteBuffer? {
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining()) {
            if (input.read(buffer, position + buffer.position()) < 0) return null
        }
        buffer.flip()
        return buffer
    }

    fun findBox(type: String, from: Long, end: Long): LongRange? {
        var position = from
        while (position + 8 <= end) {
            val header = read(position, 8) ?: return null
            val size32 = header.int.toLong() and 0xFFFFFFFFL
            val name = String(header.array(), 4, 4, Charsets.ISO_8859_1)
            val headerSize = if (size32 == 1L) 16 else 8
            val size = when (size32) {
                0L -> end - position
                1L -> read(position + 8, 8)?.long ?: return null
                else -> size32
            }
            if (size < headerSize || size > end - position) return null
            if (name == type) return position + headerSize until position + size
            position += size
        }
        return null
    }

    val moov = findBox("moov", 0, input.size()) ?: return false
    val mvhd = findBox("mvhd", moov.first, moov.last + 1) ?: return false
    val wide = (read(mvhd.first, 1) ?: return false).get() == 1.toByte()
    val time = epochSec + MP4_EPOCH_OFFSET_SEC
    val bytes = ByteBuffer.allocate(if (wide) 8 else 4)
    if (wide) bytes.putLong(time) else bytes.putInt(time.toInt())
    bytes.flip()
    if (mvhd.last + 1 - mvhd.first < 4 + bytes.remaining()) return false
    while (bytes.hasRemaining()) output.write(bytes, mvhd.first + 4 + bytes.position())
    return true
}
