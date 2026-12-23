package com.vakarux.instadownload

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Tab
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vakarux.instadownload.ui.AppIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToLong

private enum class DownloadKind(val labelRes: Int) {
    ALL(R.string.downloads_all),
    REELS(R.string.downloads_reels),
    POSTS(R.string.downloads_posts),
    STORIES(R.string.downloads_stories)
}

private val DownloadRecord.kind: DownloadKind
    get() = when {
        meta?.url?.contains("/stories/") == true -> DownloadKind.STORIES
        meta?.url?.contains("/reel/") == true || meta?.url?.contains("/reels/") == true -> DownloadKind.REELS
        else -> DownloadKind.POSTS
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var records by remember { mutableStateOf(DownloadHistory.load(context)) }
    var previewRecord by remember { mutableStateOf<DownloadRecord?>(null) }
    var selectedKind by remember { mutableStateOf(DownloadKind.ALL) }
    var fullscreen by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var deleteFilesOnClear by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = {
            if (fullscreen) fullscreen = false
            else if (previewRecord != null) previewRecord = null
            else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val view = LocalView.current
        LaunchedEffect(fullscreen) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            WindowCompat.getInsetsController(window, view).run {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (fullscreen) hide(WindowInsetsCompat.Type.systemBars())
                else show(WindowInsetsCompat.Type.systemBars())
            }
        }
        Surface(
            modifier = Modifier.fillMaxSize()
                .then(if (fullscreen) Modifier else Modifier.statusBarsPadding().navigationBarsPadding()),
            color = if (fullscreen) Color.Black else MaterialTheme.colorScheme.background
        ) {
            Column {
                if (!fullscreen) Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(if (previewRecord == null) R.string.downloads_title else R.string.preview_label),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f).padding(start = 20.dp, top = 16.dp, bottom = 12.dp)
                    )
                    if (previewRecord == null) {
                        if (records.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    deleteFilesOnClear = false
                                    showClearDialog = true
                                },
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Delete,
                                    contentDescription = stringResource(R.string.clear_downloads_label)
                                )
                            }
                        }
                        IconButton(
                            onClick = { records = DownloadHistory.load(context) },
                            modifier = Modifier.padding(top = 8.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.Refresh,
                                contentDescription = stringResource(R.string.refresh_downloads_label)
                            )
                        }
                    }
                    TextButton(onClick = {
                        if (previewRecord == null) onDismiss() else previewRecord = null
                    }, modifier = Modifier.padding(top = 8.dp, end = 12.dp)) {
                        Text(stringResource(if (previewRecord == null) R.string.close_label else R.string.back_label))
                    }
                }
                val record = previewRecord
                if (record != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .then(if (fullscreen) Modifier else Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
                    ) { MediaPreview(record, fullscreen) { fullscreen = it } }
                } else {
                    SecondaryScrollableTabRow(
                        selectedTabIndex = selectedKind.ordinal,
                        edgePadding = 12.dp
                    ) {
                        DownloadKind.entries.forEach { kind ->
                            Tab(
                                selected = selectedKind == kind,
                                onClick = { selectedKind = kind },
                                text = { Text(stringResource(kind.labelRes)) }
                            )
                        }
                    }
                    val visibleRecords = records.filter {
                        selectedKind == DownloadKind.ALL || it.kind == selectedKind
                    }
                    if (visibleRecords.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(32.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.VideoLibrary,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(56.dp)
                                )
                                Text(
                                    if (records.isEmpty()) stringResource(R.string.downloads_empty)
                                    else stringResource(
                                        R.string.downloads_empty_kind,
                                        stringResource(selectedKind.labelRes)
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.padding(top = 16.dp)
                                )
                                if (records.isEmpty()) {
                                    Text(
                                        stringResource(R.string.downloads_empty_hint),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(top = 6.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(visibleRecords, key = { it.uri }) { record ->
                                DownloadRow(
                                    record = record,
                                    onPreview = { previewRecord = record },
                                    onDeleted = {
                                        DownloadHistory.remove(context, record)
                                        records = records.filterNot { it.uri == record.uri }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showClearDialog) {
            AlertDialog(
                onDismissRequest = { if (!isClearing) showClearDialog = false },
                title = { Text(stringResource(R.string.clear_downloads_title)) },
                text = {
                    Column {
                        Text(stringResource(R.string.clear_downloads_body, records.size))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .clickable(enabled = !isClearing) { deleteFilesOnClear = !deleteFilesOnClear }
                        ) {
                            Checkbox(
                                checked = deleteFilesOnClear,
                                onCheckedChange = { if (!isClearing) deleteFilesOnClear = it }
                            )
                            Text(
                                stringResource(R.string.clear_downloads_delete_files),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                        if (deleteFilesOnClear) {
                            Text(
                                stringResource(R.string.clear_downloads_delete_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !isClearing,
                        onClick = {
                            val snapshot = records
                            val alsoDeleteFiles = deleteFilesOnClear
                            isClearing = true
                            coroutineScope.launch {
                                if (!alsoDeleteFiles) {
                                    DownloadHistory.clear(context)
                                    DownloadedFiles.clearCache()
                                    records = emptyList()
                                    Toast.makeText(context, R.string.downloads_cleared, Toast.LENGTH_SHORT).show()
                                } else {
                                    val (deletedUris, permissionDenied, otherFailed) = withContext(Dispatchers.IO) {
                                        val deleted = mutableSetOf<String>()
                                        var permDenied = 0
                                        var failed = 0
                                        snapshot.forEach { rec ->
                                            when (DownloadedFiles.deleteWithOutcome(context, rec)) {
                                                DeleteOutcome.DELETED -> deleted.add(rec.uri)
                                                DeleteOutcome.PERMISSION_DENIED -> permDenied++
                                                DeleteOutcome.FAILED -> failed++
                                            }
                                        }
                                        Triple(deleted, permDenied, failed)
                                    }
                                    DownloadHistory.removeAll(context, deletedUris)
                                    DownloadedFiles.clearCache()
                                    records = DownloadHistory.load(context)
                                    val message = when {
                                        permissionDenied == 0 && otherFailed == 0 ->
                                            context.getString(R.string.downloads_deleted_all_format, deletedUris.size)
                                        permissionDenied > 0 ->
                                            context.getString(
                                                R.string.downloads_deleted_partial_permission_format,
                                                deletedUris.size,
                                                permissionDenied + otherFailed
                                            )
                                        else ->
                                            context.getString(
                                                R.string.downloads_deleted_partial_format,
                                                deletedUris.size,
                                                otherFailed
                                            )
                                    }
                                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                }
                                isClearing = false
                                showClearDialog = false
                            }
                        }
                    ) {
                        Text(
                            stringResource(
                                if (deleteFilesOnClear) R.string.delete_all_label else R.string.clear_list_label
                            ),
                            color = if (deleteFilesOnClear) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !isClearing,
                        onClick = { showClearDialog = false }
                    ) { Text(stringResource(R.string.cancel_label)) }
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadRow(
    record: DownloadRecord,
    onPreview: () -> Unit,
    onDeleted: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val handleClipboardLabel = stringResource(R.string.handle_clipboard_label)
    val captionClipboardLabel = stringResource(R.string.caption_clipboard_label)
    var captionExpanded by remember(record.uri) { mutableStateOf(false) }
    var captionCut by remember(record.uri) { mutableStateOf<Int?>(null) }
    val captionScrollState = rememberScrollState()
    val exists by produceState<Boolean?>(null, record.uri) {
        value = withContext(Dispatchers.IO) { DownloadedFiles.exists(context, record) }
    }
    val size by produceState(-1L, record.uri) {
        value = withContext(Dispatchers.IO) { DownloadedFiles.sizeBytes(context, record) }
    }
    val meta = record.meta
    val username = meta?.username?.takeIf { it.isNotBlank() }
    val caption = meta?.caption?.takeIf { it.isNotBlank() }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                DownloadThumbnail(
                    record = record,
                    exists = exists,
                    onClick = onPreview
                )
                Spacer(Modifier.size(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        username?.let { "@$it" } ?: stringResource(R.string.unknown_account),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.then(
                            if (username == null) Modifier else Modifier.combinedClickable(
                                onClick = {},
                                onLongClick = {
                                    val handle = "@$username"
                                    copyDownloadText(
                                        context = context,
                                        label = handleClipboardLabel,
                                        text = handle,
                                        confirmation = R.string.handle_copied
                                    )
                                }
                            )
                        )
                    )
                    val link = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    val toggleLabel = stringResource(if (captionExpanded) R.string.show_less_label else R.string.show_more_label)
                    Text(
                        when {
                            caption == null -> AnnotatedString(stringResource(R.string.no_caption))
                            captionExpanded && captionCut != null -> buildAnnotatedString {
                                append(caption); append(" "); withStyle(link) { append(toggleLabel) }
                            }
                            captionCut != null -> buildAnnotatedString {
                                append(caption.take(captionCut!!).trimEnd { !it.isLetterOrDigit() }); append("… ")
                                withStyle(link) { append(toggleLabel) }
                            }
                            else -> AnnotatedString(caption)
                        },
                        maxLines = if (captionExpanded) Int.MAX_VALUE else 3,
                        overflow = if (captionExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        onTextLayout = {
                            // first pass leaves room for "… Show more" on the third line, later passes trim until it fits
                            if (!captionExpanded && it.hasVisualOverflow) captionCut =
                                captionCut?.let { cut -> (cut - 3).coerceAtLeast(0) }
                                    ?: (it.getLineEnd(2, visibleEnd = true) - 14).coerceAtLeast(0)
                        },
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .then(
                                if (captionExpanded) {
                                    Modifier.heightIn(max = 160.dp).verticalScroll(captionScrollState)
                                } else {
                                    Modifier
                                }
                            )
                            .then(
                                if (caption == null) Modifier else Modifier.combinedClickable(
                                    onClick = { captionExpanded = !captionExpanded },
                                    onLongClick = {
                                        copyDownloadText(
                                            context = context,
                                            label = captionClipboardLabel,
                                            text = caption,
                                            confirmation = R.string.caption_copied
                                        )
                                    }
                                )
                            )
                    )
                    val details = listOfNotNull(
                        meta?.song,
                        meta?.takenAtSec?.takeIf { it > 0 }
                            ?.let { stringResource(R.string.posted_date_format, formatDate(it * 1000)) },
                        record.takeIf { it.width > 0 && it.height > 0 }
                            ?.let { "${it.width}×${it.height}" },
                        record.durationSec.takeIf { it > 0 }
                            ?.let { DateUtils.formatElapsedTime(it.roundToLong()) },
                        size.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) },
                        stringResource(R.string.downloaded_date_format, formatDate(record.downloadedAt))
                    )
                    Text(
                        details.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    meta?.url?.let { postUrl ->
                        PostLinkRow(
                            postUrl = postUrl,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    } ?: Text(
                        stringResource(R.string.no_post_link),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            }
            if (exists == false) {
                Text(
                    stringResource(R.string.file_missing),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                TextButton(
                    onClick = onPreview,
                    enabled = exists != false,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) { Text(stringResource(R.string.preview_label), maxLines = 1) }
                TextButton(
                    onClick = { startFileAction(context) { DownloadedFiles.openIntent(context, record) } },
                    enabled = exists != false,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) { Text(stringResource(R.string.open_label), maxLines = 1) }
                TextButton(
                    onClick = { startFileAction(context) { DownloadedFiles.shareIntent(context, record) } },
                    enabled = exists != false,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) { Text(stringResource(R.string.share_label), maxLines = 1) }
                TextButton(
                    onClick = {
                        coroutineScope.launch {
                            when (withContext(Dispatchers.IO) { DownloadedFiles.deleteWithOutcome(context, record) }) {
                                DeleteOutcome.DELETED -> onDeleted()
                                DeleteOutcome.PERMISSION_DENIED ->
                                    Toast.makeText(context, R.string.delete_failed_permission, Toast.LENGTH_LONG).show()
                                DeleteOutcome.FAILED ->
                                    Toast.makeText(context, R.string.delete_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) { Text(stringResource(R.string.delete_label), maxLines = 1) }
            }
        }
    }
}

@Composable
private fun DownloadThumbnail(record: DownloadRecord, exists: Boolean?, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, record.uri, exists) {
        if (exists != false) {
            value = withContext(Dispatchers.IO) {
                DownloadedFiles.previewBitmap(context, record, 320)?.asImageBitmap()
            }
        }
    }
    Box(
        modifier = Modifier
            .size(width = 104.dp, height = 132.dp)
            .background(Color.Black.copy(alpha = 0.18f))
            .clickable(enabled = exists != false, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = stringResource(
                    if (record.mimeType.startsWith("video/")) {
                        R.string.video_preview_description
                    } else {
                        R.string.image_preview_description
                    }
                ),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(132.dp)
            )
        } ?: if (exists == null) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp))
        } else {
            Icon(
                imageVector = if (record.mimeType.startsWith("video/")) AppIcons.Movie else AppIcons.Image,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(32.dp)
            )
        }
        if (record.mimeType.startsWith("video/") && bitmap != null) {
            Icon(
                imageVector = AppIcons.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

@Composable
private fun ColumnScope.MediaFrame(fullscreen: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .then(
                if (fullscreen) Modifier.weight(1f).fillMaxWidth()
                else Modifier
                    .weight(1f, fill = false)
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .aspectRatio(9f / 16f, matchHeightConstraintsFirst = true)
            )
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaPreview(record: DownloadRecord, fullscreen: Boolean, onFullscreenChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val handleClipboardLabel = stringResource(R.string.handle_clipboard_label)
    val captionClipboardLabel = stringResource(R.string.caption_clipboard_label)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (record.mimeType.startsWith("video/")) VideoPreview(record, fullscreen, onFullscreenChange)
        else ImagePreview(record)
        if (fullscreen) return@Column
        val meta = record.meta
        val username = meta?.username?.takeIf { it.isNotBlank() }
        val caption = meta?.caption?.takeIf { it.isNotBlank() }
        username?.let { handle ->
            Text(
                "@$handle",
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = {
                            copyDownloadText(
                                context = context,
                                label = handleClipboardLabel,
                                text = "@$handle",
                                confirmation = R.string.handle_copied
                            )
                        }
                    )
            )
        }
        caption?.let { text ->
            Text(
                text,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
                    .combinedClickable(
                        onClick = {},
                        onLongClick = {
                            copyDownloadText(
                                context = context,
                                label = captionClipboardLabel,
                                text = text,
                                confirmation = R.string.caption_copied
                            )
                        }
                    )
                    .padding(top = 4.dp)
            )
        }
        meta?.url?.let { postUrl ->
            PostLinkRow(
                postUrl = postUrl,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = {
                startFileAction(context) { DownloadedFiles.shareIntent(context, record) }
            }) { Text(stringResource(R.string.share_label)) }
        }
    }
}

@Composable
private fun ColumnScope.ImagePreview(record: DownloadRecord) {
    val context = LocalContext.current
    val result by produceState<Result<ImageBitmap>?>(null, record.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                DownloadedFiles.previewBitmap(context, record, 1200)?.asImageBitmap()
                    ?: error("Preview unavailable")
            }
        }
    }

    MediaFrame {
        when {
            result == null -> CircularProgressIndicator(color = Color.White)
            result?.isSuccess == true -> ZoomableBitmap(result!!.getOrThrow())
            else -> Text(
                stringResource(R.string.preview_unavailable),
                color = Color.White,
                modifier = Modifier.padding(16.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.VideoPreview(
    record: DownloadRecord,
    fullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var failed by remember(record.uri) { mutableStateOf(false) }
    var playing by remember(record.uri) { mutableStateOf(false) }
    var durationMs by remember(record.uri) { mutableStateOf(0) }
    var positionMs by remember(record.uri) { mutableFloatStateOf(0f) }
    var seeking by remember(record.uri) { mutableStateOf(false) }
    var controlsVisible by remember(record.uri) { mutableStateOf(true) }
    val videoView = remember(record.uri) {
        VideoView(context).apply {
            setVideoURI(Uri.parse(record.uri))
            setOnPreparedListener {
                durationMs = it.duration
                it.start()
                playing = true
            }
            setOnCompletionListener { playing = false }
            setOnErrorListener { _, _, _ ->
                failed = true
                true
            }
        }
    }
    val togglePlay = {
        if (playing) videoView.pause() else videoView.start()
        playing = !playing
    }
    DisposableEffect(videoView) {
        onDispose { videoView.stopPlayback() }
    }
    LaunchedEffect(fullscreen) { controlsVisible = true }
    LaunchedEffect(controlsVisible, playing, seeking, fullscreen) {
        if (fullscreen && controlsVisible && playing && !seeking) {
            delay(3000)
            controlsVisible = false
        }
    }
    LaunchedEffect(videoView, playing) {
        while (playing) {
            if (!seeking) positionMs = videoView.currentPosition.toFloat()
            delay(200)
        }
    }

    val controls: @Composable (Modifier, Color) -> Unit = { modifier, textColor ->
        Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(
                onClick = togglePlay,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(IconButtonDefaults.mediumContainerSize())
            ) {
                Icon(
                    imageVector = if (playing) AppIcons.Pause else AppIcons.PlayArrow,
                    contentDescription = stringResource(if (playing) R.string.pause_label else R.string.play_label),
                    modifier = Modifier.size(IconButtonDefaults.mediumIconSize)
                )
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                val sliderInteraction = remember { MutableInteractionSource() }
                val sliderState = remember(record.uri) { SliderState() }
                if (!seeking && durationMs > 0) sliderState.value = positionMs / durationMs
                Slider(
                    state = sliderState,
                    onValueChange = {
                        seeking = true
                        sliderState.value = it
                        positionMs = it * durationMs
                        videoView.seekTo(positionMs.toInt())
                    },
                    onValueChangeFinished = { seeking = false },
                    enabled = durationMs > 0,
                    interactionSource = sliderInteraction,
                    thumb = { SliderDefaults.Thumb(sliderInteraction) },
                    track = { state ->
                        LinearWavyProgressIndicator(
                            progress = { state.value },
                            amplitude = { if (playing && !seeking) 1f else 0f },
                            trackColor = Color.White.copy(alpha = 0.3f),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                )
                Text(
                    DateUtils.formatElapsedTime((positionMs / 1000).toLong()) + " / " +
                        DateUtils.formatElapsedTime(durationMs / 1000L),
                    style = MaterialTheme.typography.labelMedium,
                    color = textColor
                )
            }
            IconButton(onClick = { onFullscreenChange(!fullscreen) }) {
                Icon(
                    imageVector = if (fullscreen) AppIcons.FullscreenExit else AppIcons.Fullscreen,
                    contentDescription = stringResource(
                        if (fullscreen) R.string.exit_fullscreen_label else R.string.fullscreen_label
                    ),
                    tint = textColor
                )
            }
        }
    }

    MediaFrame(fullscreen) {
        if (failed) {
            Text(stringResource(R.string.preview_unavailable), color = Color.White)
            return@MediaFrame
        }
        AndroidView(factory = { videoView }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = null, indication = null) {
                    if (!fullscreen) togglePlay() else controlsVisible = !controlsVisible
                }
        )
        if (fullscreen) {
            val shown = controlsVisible || !playing
            val controlsAlpha by animateFloatAsState(if (shown) 1f else 0f, label = "controls")
            if (shown || controlsAlpha > 0f) {
                controls(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .alpha(controlsAlpha)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                        .padding(start = 12.dp, end = 4.dp, top = 24.dp, bottom = 24.dp),
                    Color.White
                )
            }
        }
    }
    if (!failed && !fullscreen) {
        controls(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PostLinkRow(postUrl: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val clipboardLabel = stringResource(R.string.post_link_clipboard_label)
    val copyLink = {
        copyDownloadText(
            context = context,
            label = clipboardLabel,
            text = postUrl,
            confirmation = R.string.post_link_copied
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            postUrl,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .combinedClickable(
                    onClick = { uriHandler.openUri(postUrl) },
                    onLongClick = copyLink
                )
        )
        Icon(
            imageVector = AppIcons.ContentCopy,
            contentDescription = stringResource(R.string.copy_post_link_description),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable(onClick = copyLink)
                .padding(start = 6.dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
                .size(16.dp)
        )
    }
}

private fun copyDownloadText(
    context: Context,
    label: String,
    text: String,
    @androidx.annotation.StringRes confirmation: Int
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    if (AppSettings(context).hapticsEnabled) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        if (vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(35, 120))
            } else {
                @Suppress("DEPRECATION") vibrator.vibrate(35)
            }
        }
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, confirmation, Toast.LENGTH_SHORT).show()
    }
}

private fun startFileAction(context: android.content.Context, intent: () -> android.content.Intent) {
    try {
        context.startActivity(intent())
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(context, R.string.file_action_failed, Toast.LENGTH_SHORT).show()
    }
}

private fun formatDate(timeMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timeMs))
