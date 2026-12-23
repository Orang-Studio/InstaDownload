package com.vakarux.instadownload

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.text.format.Formatter
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.vakarux.instadownload.ui.AppIcons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.regex.Pattern
import kotlin.math.roundToLong

// Instagram brand gradient colors
internal val IgPurple = Color(0xFF833AB4)
internal val IgPink   = Color(0xFFE1306C)
internal val IgOrange = Color(0xFFF77737)

// Dark equivalents (desaturated per MD3 dark mode guidance)
private val IgPurpleDark = Color(0xFF2D1B2E)
private val IgPinkDark   = Color(0xFF4A1428)
private val IgOrangeDark = Color(0xFF3D1A0A)

open class MainActivity : ComponentActivity() {

    private data class ErrorNotice(
        val message: String,
        val title: String? = null,
        val isIntended: Boolean = false,
        val suggestLogin: Boolean = false,
    )

    private val appSettings by lazy { AppSettings(this) }
    private val selectedFolderName = mutableStateOf(AppSettings.DEFAULT_FOLDER_NAME)
    private val showLibrary = mutableStateOf(false)
    private class SharedUrl(val url: String)
    private val sharedUrl = mutableStateOf(SharedUrl(""))

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri ?: return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val name = runCatching { DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':') }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: getString(R.string.selected_folder_default)
        appSettings.downloadTreeUri = uri.toString()
        appSettings.downloadFolderName = name
        selectedFolderName.value = name
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> /* permission result handled inline */ }

    private val sessionStore by lazy { SessionStore(this) }
    private val loggedIn = mutableStateOf(false)

    private val loginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { loggedIn.value = sessionStore.isLoggedIn }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        loggedIn.value = sessionStore.isLoggedIn
        if (appSettings.needsSetup()) appSettings.forgetInaccessibleFolders()
        selectedFolderName.value = appSettings.downloadFolderName
        sharedUrl.value = SharedUrl(handleSharedIntent(intent))
        if (savedInstanceState == null) showLibrary.value = intent.getBooleanExtra(EXTRA_OPEN_LIBRARY, false)

        setContent {
            val settings = appSettings
            var selectedTheme by remember { mutableStateOf(settings.theme) }
            val useDarkTheme = when (selectedTheme) {
                AppTheme.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
            }
            val systemUriHandler = LocalUriHandler.current
            // SecurityException refusal of opening a link
            val safeUriHandler = remember(systemUriHandler) {
                object : UriHandler {
                    override fun openUri(uri: String) {
                        runCatching { systemUriHandler.openUri(uri) }.onFailure {
                            Toast.makeText(this@MainActivity, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
                InstaDownloadTheme(darkTheme = useDarkTheme) {
                    val view = LocalView.current
                    val activity = view.context as? ComponentActivity
                    val needDarkStatusIcons = showLibrary.value && !useDarkTheme

                    LaunchedEffect(showLibrary.value, useDarkTheme) {
                        if (activity != null) {
                            activity.enableEdgeToEdge(
                                statusBarStyle = if (needDarkStatusIcons) {
                                    SystemBarStyle.light(
                                        android.graphics.Color.TRANSPARENT,
                                        android.graphics.Color.TRANSPARENT
                                    )
                                } else {
                                    SystemBarStyle.dark(
                                        android.graphics.Color.TRANSPARENT
                                    )
                                },
                                navigationBarStyle = if (!useDarkTheme) {
                                    SystemBarStyle.light(
                                        android.graphics.Color.TRANSPARENT,
                                        android.graphics.Color.TRANSPARENT
                                    )
                                } else {
                                    SystemBarStyle.dark(
                                        android.graphics.Color.TRANSPARENT
                                    )
                                }
                            )
                            val insetsController = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                            insetsController.isAppearanceLightStatusBars = needDarkStatusIcons
                            insetsController.isAppearanceLightNavigationBars = !useDarkTheme
                        }
                    }

                    InstagramDownloaderScreen(
                        initialUrl = sharedUrl.value.url,
                        initialUrlKey = sharedUrl.value,
                        useDarkTheme = useDarkTheme,
                        isLoggedIn = loggedIn.value,
                        onLoginClick = { loginLauncher.launch(Intent(this, LoginActivity::class.java)) },
                        onLogoutClick = {
                            sessionStore.clear()
                            CookieManager.getInstance().apply {
                                removeAllCookies(null)
                                flush()
                            }
                            WebStorage.getInstance().deleteAllData()
                            loggedIn.value = false
                        },
                        settings = settings,
                        selectedFolderName = selectedFolderName.value,
                        onChooseFolder = { folderPickerLauncher.launch(null) },
                        onThemeChanged = { selectedTheme = it },
                        onFolderAccessLost = { selectedFolderName.value = AppSettings.DEFAULT_FOLDER_NAME },
                        onOpenLibrary = { showLibrary.value = true },
                        onDownloadsSaved = { if (settings.openLibraryAfterDownload) showLibrary.value = true }
                    )
                    if (showLibrary.value) {
                        DownloadsDialog(onDismiss = { showLibrary.value = false })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedUrl.value = SharedUrl(handleSharedIntent(intent))
        if (intent.getBooleanExtra(EXTRA_OPEN_LIBRARY, false)) showLibrary.value = true
    }

    private fun handleSharedIntent(intent: Intent): String {
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = InstagramDownloader.extractUrl(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: "")
            if (isValidInstagramUrl(text)) return text
        }
        if (intent.action == Intent.ACTION_VIEW) {
            val link = intent.dataString ?: ""
            if (isValidInstagramUrl(link)) return link
        }
        return ""
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun InstagramDownloaderScreen(
        initialUrl: String = "",
        initialUrlKey: Any = initialUrl,
        useDarkTheme: Boolean = isSystemInDarkMode(),
        isLoggedIn: Boolean = false,
        onLoginClick: () -> Unit = {},
        onLogoutClick: () -> Unit = {},
        settings: AppSettings = AppSettings(this),
        selectedFolderName: String = settings.downloadFolderName,
        onChooseFolder: () -> Unit = {},
        onThemeChanged: (AppTheme) -> Unit = {},
        onFolderAccessLost: () -> Unit = {},
        onOpenLibrary: () -> Unit = {},
        onDownloadsSaved: () -> Unit = {}
    ) {
        var url by remember { mutableStateOf(initialUrl) }
        var isLoading by remember { mutableStateOf(false) }
        var isSaving by remember { mutableStateOf(false) }
        var urlError by remember { mutableStateOf<String?>(null) }
        var errorNotice by remember { mutableStateOf<ErrorNotice?>(null) }
        var media by remember { mutableStateOf<List<MediaResult>?>(null) }
        var deselectedIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
        var viewerIndex by remember { mutableStateOf<Int?>(null) }
        var downloadComplete by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var showSetup by remember { mutableStateOf(settings.needsSetup()) }
        var targetWidth by remember { mutableIntStateOf(settings.targetWidth()) }
        var fetchKey by remember { mutableIntStateOf(0) }
        var profileToBrowse by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(initialUrlKey) {
            if (initialUrl.isNotBlank()) {
                url = initialUrl
                fetchKey++
                media = null
                urlError = null
                errorNotice = null
                downloadComplete = false
            }
        }

        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()
        val colorScheme = MaterialTheme.colorScheme
        val uriHandler = LocalUriHandler.current
        val genericError = stringResource(R.string.error_generic)
        val emptyUrlError = stringResource(R.string.error_empty_url)
        val invalidUrlError = stringResource(R.string.error_invalid_url)
        val folderAccessLostError = stringResource(R.string.error_folder_access_lost)
        val folderAccessLostTitle = stringResource(R.string.error_folder_access_lost_title)
        val connectionError = stringResource(R.string.error_connection)
        val connectionErrorTitle = stringResource(R.string.error_connection_title)
        val downloadFailedError = stringResource(R.string.error_download_failed)

        fun Throwable?.toErrorNotice(fallback: String): ErrorNotice = when (this) {
            is IntendedErrorException -> ErrorNotice(
                message = resolveMessage(context),
                title = resolveTitle(context),
                isIntended = true,
                suggestLogin = suggestLogin
            )
            is java.io.IOException -> ErrorNotice(
                message = connectionError,
                title = connectionErrorTitle,
                isIntended = true
            )
            else -> ErrorNotice(
                message = this?.message ?: fallback,
                isIntended = false
            )
        }

        val needsLogin = isStoryUrl(url.trim()) && !isLoggedIn

        val igGradient = Brush.verticalGradient(
            colors = if (useDarkTheme) {
                listOf(IgPurpleDark, IgPinkDark, IgOrangeDark)
            } else {
                listOf(IgPurple, IgPink, IgOrange)
            }
        )

        LaunchedEffect(url, targetWidth, isLoggedIn, fetchKey) {
            val trimmed = url.trim()
            if (trimmed.isBlank() || !isValidInstagramUrl(trimmed) || needsLogin ||
                InstagramDownloader.isProfileUrl(trimmed)) {
                media = null
                return@LaunchedEffect
            }
            delay(350)
            isLoading = true
            urlError = null
            errorNotice = null
            media = null
            deselectedIndices = emptySet()
            downloadComplete = false
            val items = runCatching {
                withContext(Dispatchers.IO) {
                    InstagramDownloader.getMediaItems(trimmed, targetWidth, sessionStore.session, allStories = true)
                }
            }
            isLoading = false
            if (items.isFailure) {
                errorNotice = items.exceptionOrNull().toErrorNotice(genericError)
                return@LaunchedEffect
            }
            hapticStart(context, settings.hapticsEnabled)
            media = items.getOrThrow().also { fetched ->
                if (fetched.size > 1) {
                    deselectedIndices = fetched.indices.filterNot { InstagramDownloader.isSharedStory(trimmed, fetched[it]) }.toSet()
                }
            }
        }

        viewerIndex?.let { index ->
            media?.let { MediaViewer(it, null, index) { viewerIndex = null } }
        }

        if (showSettings) {
            SettingsDialog(
                settings = settings,
                selectedFolderName = selectedFolderName,
                onChooseFolder = onChooseFolder,
                isLoggedIn = isLoggedIn,
                onLoginClick = onLoginClick,
                onLogoutClick = onLogoutClick,
                onThemeChanged = onThemeChanged,
                onDismiss = {
                    showSettings = false
                    targetWidth = settings.targetWidth()
                }
            )
        }

        if (showSetup) {
            SetupDialog(
                settings = settings,
                selectedFolderName = selectedFolderName,
                onChooseFolder = onChooseFolder,
                onDismiss = {
                    settings.finishSetup()
                    showSetup = false
                    targetWidth = settings.targetWidth()
                }
            )
        }

        Scaffold(
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                ) {
                    AnimatedVisibility(
                        visible = isLoading,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(150)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = Color.White,
                            trackColor = Color.White.copy(alpha = 0.3f)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = onOpenLibrary) {
                            Text(
                                stringResource(R.string.downloads_label),
                                color = Color.White
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(
                            onClick = { showSettings = true },
                            modifier = Modifier.size(44.dp),
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = Color.Black.copy(alpha = 0.22f),
                                contentColor = Color.White
                            )
                        ) {
                            Icon(
                                imageVector = AppIcons.Settings,
                                contentDescription = stringResource(R.string.settings_content_description),
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = Color.Transparent,
            modifier = Modifier
                .fillMaxSize()
                .background(igGradient)
                .imePadding()
        ) { innerPadding ->

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {

                Spacer(modifier = Modifier.height(16.dp))

                // ── Hero ──────────────────────────────────────────
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AppIcons.Download,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(44.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    ),
                    textAlign = TextAlign.Center
                )

                Text(
                    text = stringResource(R.string.app_tagline),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        color = Color.White.copy(alpha = 0.8f)
                    ),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp)
                )

                Spacer(modifier = Modifier.height(40.dp))

                // ── Input card ────────────────────────────────────
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    elevation = CardDefaults.elevatedCardElevation(defaultElevation = 6.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = colorScheme.surface
                    )
                ) {
                    Column(modifier = Modifier.padding(24.dp)) {

                        val pasteDescription = stringResource(R.string.paste_clipboard_description)
                        OutlinedTextField(
                            value = url,
                            onValueChange = {
                                url = it
                                if (urlError != null) urlError = null
                                media = null
                                errorNotice = null
                            },
                            label = { Text(stringResource(R.string.url_field_label)) },
                            placeholder = { Text(stringResource(R.string.url_field_placeholder)) },
                            isError = urlError != null,
                            supportingText = {
                                if (urlError != null) {
                                    Text(
                                        urlError!!,
                                        color = colorScheme.error
                                    )
                                }
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        val clipboard = context
                                            .getSystemService(Context.CLIPBOARD_SERVICE)
                                            as ClipboardManager
                                        val pasted = clipboard.primaryClip
                                            ?.getItemAt(0)?.text?.toString() ?: ""
                                        if (pasted.isNotEmpty()) {
                                            url = InstagramDownloader.extractUrl(pasted)
                                            fetchKey++
                                            urlError = null
                                            media = null
                                            errorNotice = null
                                        }
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription = pasteDescription
                                    }
                                ) {
                                    Icon(
                                        imageVector = AppIcons.ContentPaste,
                                        contentDescription = null,
                                        tint = colorScheme.primary
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = false,
                            maxLines = 3,
                            enabled = !isSaving,
                            shape = RoundedCornerShape(16.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = IgPink,
                                focusedLabelColor = IgPink,
                                cursorColor = IgPink,
                            )
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        AnimatedVisibility(
                            visible = needsLogin,
                            enter = fadeIn(tween(200)),
                            exit = fadeOut(tween(200))
                        ) {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 20.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = IgOrange.copy(alpha = 0.15f)
                                )
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        stringResource(R.string.story_login_title),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            color = IgOrange,
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                    Text(
                                        stringResource(R.string.story_login_body),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                            }
                        }

                        if (needsLogin) {
                            Button(
                                onClick = onLoginClick,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = IgOrange,
                                    contentColor = Color.White
                                ),
                                elevation = ButtonDefaults.buttonElevation(
                                    defaultElevation = 4.dp,
                                    pressedElevation = 2.dp
                                )
                            ) {
                                Icon(
                                    imageVector = AppIcons.Login,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    stringResource(R.string.login_to_instagram_button),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                            }
                        } else Button(
                            onClick = {
                                val trimmed = url.trim()
                                when {
                                    trimmed.isBlank() -> urlError = emptyUrlError
                                    !isValidInstagramUrl(trimmed) ->
                                        urlError = invalidUrlError
                                    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                                            && !checkPermissions() -> requestPermissions()
                                    InstagramDownloader.isProfileUrl(trimmed) ->
                                        profileToBrowse = InstagramDownloader.extractProfileUsername(trimmed)
                                    else -> coroutineScope.launch {
                                        errorNotice = null
                                        val items = media ?: run {
                                            isLoading = true
                                            val fetched = runCatching {
                                                withContext(Dispatchers.IO) {
                                                    InstagramDownloader.getMediaItems(trimmed, settings.targetWidth(), sessionStore.session)
                                                }
                                            }
                                            isLoading = false
                                            if (fetched.isFailure) {
                                                errorNotice = fetched.exceptionOrNull().toErrorNotice(genericError)
                                                return@launch
                                            }
                                            fetched.getOrThrow().also { media = it }
                                        }
                                        val selectedItems = items.filterIndexed { i, _ ->
                                            i !in deselectedIndices
                                        }
                                        val itemsToSave = if (settings.reverseCarouselOrder && selectedItems.size > 1) {
                                            selectedItems.asReversed()
                                        } else {
                                            selectedItems
                                        }
                                        hapticStart(context, settings.hapticsEnabled)
                                        isSaving = true
                                        var fellBackToDefaultFolder = false
                                        val dlResult = runCatching {
                                            withContext(Dispatchers.IO) {
                                                itemsToSave.forEach { item ->
                                                    if (saveToDownloads(item, context, settings).fellBackToDefaultFolder) {
                                                        fellBackToDefaultFolder = true
                                                    }
                                                }
                                            }
                                        }
                                        isSaving = false
                                        if (fellBackToDefaultFolder) {
                                            onFolderAccessLost()
                                        }
                                        if (dlResult.isSuccess) {
                                            hapticComplete(context, settings.hapticsEnabled)
                                            downloadComplete = true
                                            if (fellBackToDefaultFolder) {
                                                errorNotice = ErrorNotice(
                                                    message = folderAccessLostError,
                                                    title = folderAccessLostTitle,
                                                    isIntended = true
                                                )
                                            }
                                            delay(2500)
                                            downloadComplete = false
                                            if (media === items) {
                                                media = null
                                                deselectedIndices = emptySet()
                                                onDownloadsSaved()
                                            }
                                        } else {
                                            errorNotice = dlResult.exceptionOrNull().toErrorNotice(downloadFailedError)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                            enabled = !isSaving && media?.size != deselectedIndices.size,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = IgPink,
                                contentColor = Color.White,
                                disabledContainerColor = IgPink.copy(alpha = 0.5f),
                                disabledContentColor = Color.White.copy(alpha = 0.6f)
                            ),
                            elevation = ButtonDefaults.buttonElevation(
                                defaultElevation = 4.dp,
                                pressedElevation = 2.dp
                            )
                        ) {
                            when {
                                isSaving -> {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.5.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        stringResource(R.string.saving_label),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                downloadComplete -> {
                                    Icon(
                                        imageVector = AppIcons.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.saved_label),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                                else -> {
                                    val isProfile = InstagramDownloader.isProfileUrl(url.trim())
                                    Icon(
                                        imageVector = if (isProfile) AppIcons.Image else AppIcons.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        stringResource(if (isProfile) R.string.open_profile_label else R.string.download_label),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ── Preview (inline) ──────────────────────────────
                AnimatedVisibility(
                    visible = media != null,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(200))
                ) {
                    val items = media ?: emptyList()
                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = colorScheme.surface
                        )
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    (if (items.size > 1) stringResource(R.string.items_count_format, items.size)
                                        else stringResource(R.string.preview_label)) +
                                        (items.firstOrNull { it.reduced }
                                            ?.let { stringResource(R.string.data_saver_suffix_format, it.width) } ?: ""),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = colorScheme.onSurface
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                if (items.size > 1) {
                                    TextButton(onClick = {
                                        deselectedIndices = if (deselectedIndices.isEmpty()) items.indices.toSet() else emptySet()
                                    }) {
                                        Text(
                                            stringResource(if (deselectedIndices.isEmpty()) R.string.select_none_label else R.string.select_all_label),
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items.forEachIndexed { index, item ->
                                    MediaThumbnail(
                                        item = item,
                                        isCarousel = items.size > 1,
                                        isSelected = index !in deselectedIndices,
                                        onToggleSelected = {
                                            deselectedIndices = if (index in deselectedIndices)
                                                deselectedIndices - index else deselectedIndices + index
                                        },
                                        onOpen = { viewerIndex = index }
                                    )
                                }
                            }
                        }
                    }
                }

                // ── Error card (copyable) ─────────────────────────
                AnimatedVisibility(
                    visible = errorNotice != null,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(200))
                ) {
                    val err = errorNotice ?: return@AnimatedVisibility
                    val containerColor = if (err.isIntended) colorScheme.secondaryContainer else colorScheme.errorContainer
                    val contentColor = if (err.isIntended) colorScheme.onSecondaryContainer else colorScheme.onErrorContainer
                    ElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = containerColor
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val errorLabel = err.title ?: stringResource(R.string.error_title)
                                Text(
                                    errorLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = contentColor,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                Row {
                                    if (!err.isIntended) {
                                        val copyErrorDescription = stringResource(R.string.copy_error_description)
                                        IconButton(onClick = {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            val clip = android.content.ClipData.newPlainText(errorLabel, err.message)
                                            clipboard.setPrimaryClip(clip)
                                        }) {
                                            Icon(
                                                imageVector = AppIcons.ContentCopy,
                                                contentDescription = copyErrorDescription,
                                                tint = contentColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    TextButton(onClick = { errorNotice = null }) {
                                        Text(
                                            stringResource(R.string.dismiss_label),
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                color = contentColor
                                            )
                                        )
                                    }
                                }
                            }
                            SelectionContainer {
                                Text(
                                    text = err.message,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = contentColor
                                    ),
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }

                            if (err.suggestLogin) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = onLoginClick,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Login,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.login_to_instagram_button),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                            } else if (!err.isIntended) {
                                Spacer(modifier = Modifier.height(12.dp))

                                Text(
                                    stringResource(R.string.update_notice),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = contentColor,
                                        fontWeight = FontWeight.Medium
                                    )
                                )

                                Spacer(modifier = Modifier.height(12.dp))

                                Button(
                                    onClick = {
                                        uriHandler.openUri("https://github.com/Orang-Studio/InstaDownload/releases/latest")
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colorScheme.error,
                                        contentColor = colorScheme.onError
                                    )
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.update_button),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ── GitHub credit ─────────────────────────────────
                GitHubCredit()

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        profileToBrowse?.let { username ->
            AnimatedVisibility(
                visibleState = remember { MutableTransitionState(false) }.apply { targetState = true },
                enter = slideInVertically(tween(250)) { it / 4 } + fadeIn(tween(250))
            ) {
                ProfileBrowser(
                    username = username,
                    settings = settings,
                    session = sessionStore.session,
                    onFolderAccessLost = onFolderAccessLost,
                    onOpenHighlight = {
                        url = it
                        profileToBrowse = null
                    },
                    onClose = { profileToBrowse = null }
                )
            }
        }
    }

    @Composable
    private fun isSystemInDarkMode(): Boolean =
        androidx.compose.foundation.isSystemInDarkTheme()

    @Composable
    fun GitHubCredit() {
        val uriHandler = LocalUriHandler.current
        val context = LocalContext.current
        val version = remember {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull()
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            version?.let {
                Text(
                    stringResource(R.string.version_label_format, it),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.6f)
                    )
                )
            }
            TextButton(
                onClick = { uriHandler.openUri("https://github.com/Orang-Studio/InstaDownload") },
                shape = RoundedCornerShape(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.github),
                        contentDescription = stringResource(R.string.github_content_description),
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(R.string.made_by_label),
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = Color.White.copy(alpha = 0.85f)
                    )
                )
            }
            TextButton(onClick = { uriHandler.openUri("https://github.com/Orang-Studio/InstaDownload/blob/main/PRIVACY.md") }) {
                Text(
                    stringResource(R.string.privacy_policy_label),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.6f)
                    )
                )
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsDialog(
        settings: AppSettings,
        selectedFolderName: String,
        onChooseFolder: () -> Unit,
        isLoggedIn: Boolean,
        onLoginClick: () -> Unit,
        onLogoutClick: () -> Unit,
        onThemeChanged: (AppTheme) -> Unit,
        onDismiss: () -> Unit
    ) {
        var haptics by remember { mutableStateOf(settings.hapticsEnabled) }
        var openLibrary by remember { mutableStateOf(settings.openLibraryAfterDownload) }
        var reverseCarouselOrder by remember { mutableStateOf(settings.reverseCarouselOrder) }
        var theme by remember { mutableStateOf(settings.theme) }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.settings_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    SettingsHeading(stringResource(R.string.account_heading))
                    Text(
                        stringResource(if (isLoggedIn) R.string.status_logged_in else R.string.status_logged_out),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Button(
                        onClick = {
                            if (isLoggedIn) onLogoutClick() else onLoginClick()
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    ) { Text(stringResource(if (isLoggedIn) R.string.log_out_button else R.string.log_in_button)) }
                    Text(
                        stringResource(R.string.login_required_note),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    DownloadSettings(settings, selectedFolderName, onChooseFolder)
                    SettingsHeading(stringResource(R.string.appearance_heading))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.haptic_feedback_label), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(R.string.haptic_feedback_description), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = haptics,
                            onCheckedChange = {
                                haptics = it
                                settings.hapticsEnabled = it
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.open_library_label), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(R.string.open_library_description), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = openLibrary,
                            onCheckedChange = {
                                openLibrary = it
                                settings.openLibraryAfterDownload = it
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.reverse_carousel_order_label), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(R.string.reverse_carousel_order_description), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = reverseCarouselOrder,
                            onCheckedChange = {
                                reverseCarouselOrder = it
                                settings.reverseCarouselOrder = it
                            }
                        )
                    }
                    AppTheme.entries.forEach { option ->
                        SettingsRadio(stringResource(option.labelRes), null, theme == option) {
                            theme = option
                            settings.theme = option
                            onThemeChanged(option)
                        }
                    }
                    SettingsHeading(stringResource(R.string.app_icon_heading))
                    IconPicker()
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done_button)) } }
        )
    }

    @Composable
    private fun SetupDialog(
        settings: AppSettings,
        selectedFolderName: String,
        onChooseFolder: () -> Unit,
        onDismiss: () -> Unit
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.setup_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    DownloadSettings(settings, selectedFolderName, onChooseFolder)
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done_button)) } }
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun DownloadSettings(
        settings: AppSettings,
        selectedFolderName: String,
        onChooseFolder: () -> Unit
    ) {
        var quality by remember { mutableStateOf(settings.quality) }
        var customWidth by remember { mutableIntStateOf(settings.customWidth) }

        SettingsHeading(stringResource(R.string.download_location_heading))
        Text(selectedFolderName, style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(
            onClick = onChooseFolder,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        ) { Text(stringResource(R.string.choose_folder_button)) }
        SettingsHeading(stringResource(R.string.download_quality_heading))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            DownloadQuality.entries.forEachIndexed { i, option ->
                SegmentedButton(
                    selected = quality == option,
                    onClick = {
                        quality = option
                        settings.quality = option
                    },
                    shape = SegmentedButtonDefaults.itemShape(i, DownloadQuality.entries.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    icon = {},
                    label = { Text(stringResource(option.labelRes), maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }
        Text(
            stringResource(quality.descriptionRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )
        if (quality == DownloadQuality.CUSTOM) {
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            ) {
                OutlinedTextField(
                    value = stringResource(R.string.resolution_px_format, customWidth),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.resolution_label)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    listOf(1080, 720, 640, 480, 320, 240).forEach { width ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.resolution_px_format, width)) },
                            onClick = {
                                customWidth = width
                                settings.customWidth = width
                                expanded = false
                            }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun IconPicker() {
        val context = LocalContext.current
        val current = remember { AppIcon.current(context) }
        var chosen by remember { mutableStateOf<AppIcon?>(null) }
        chosen?.let { icon ->
            AlertDialog(
                onDismissRequest = { chosen = null },
                title = { Text(stringResource(R.string.change_icon_title)) },
                text = { Text(stringResource(R.string.change_icon_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        icon.apply(context)
                        finishAndRemoveTask()
                    }) { Text(stringResource(R.string.change_icon_button)) }
                },
                dismissButton = {
                    TextButton(onClick = { chosen = null }) { Text(stringResource(R.string.cancel_label)) }
                }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            AppIcon.entries.forEach { icon ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .selectable(selected = current == icon, role = Role.RadioButton) {
                            if (current != icon) chosen = icon
                        }
                        .padding(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .border(
                                3.dp,
                                if (current == icon) MaterialTheme.colorScheme.primary else Color.Transparent,
                                CircleShape
                            )
                            .padding(5.dp)
                            .clip(CircleShape)
                    ) {
                        listOf(icon.backgroundRes, icon.foregroundRes).forEach { layer ->
                            Image(
                                painterResource(layer),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize().scale(1.5f)
                            )
                        }
                    }
                    Text(
                        stringResource(icon.labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }

    @Composable
    private fun SettingsHeading(text: String) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
        )
    }

    @Composable
    private fun SettingsRadio(
        title: String,
        description: String?,
        selected: Boolean,
        onClick: () -> Unit
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }

    @Composable
    private fun MediaThumbnail(
        item: MediaResult,
        isCarousel: Boolean = false,
        isSelected: Boolean = true,
        onToggleSelected: () -> Unit = {},
        onOpen: () -> Unit = {}
    ) {
        val previewUrl = item.previewUrl
        var loadFailed by remember(previewUrl) { mutableStateOf(false) }
        val bitmap by produceState<ImageBitmap?>(initialValue = null, previewUrl) {
            if (previewUrl == null) {
                value = null
                return@produceState
            }
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = InstagramDownloader.fetchBytes(previewUrl)
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
            if (bmp == null) loadFailed = true
            value = bmp
        }
        val context = LocalContext.current
        val sizeBytes by produceState(-1L, item.url) {
            value = withContext(Dispatchers.IO) {
                runCatching { InstagramDownloader.contentLength(item.url) }.getOrDefault(-1L)
            }
        }
        val meta = listOfNotNull(
            item.takeIf { it.width in 1 until Int.MAX_VALUE && it.height > 0 }?.let { "${it.width}×${it.height}" },
            item.durationSec.takeIf { it > 0 }?.let { DateUtils.formatElapsedTime(it.roundToLong()) },
            sizeBytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }
        )

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.size(width = 120.dp, height = 158.dp)) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(width = 120.dp, height = 150.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.15f))
                    .combinedClickable(onClick = if (isCarousel) onToggleSelected else onOpen, onLongClick = onOpen),
                contentAlignment = Alignment.Center
            ) {
                val bmp = bitmap
                when {
                    bmp != null -> Image(
                        bitmap = bmp,
                        contentDescription = stringResource(
                            if (item.isVideo) R.string.video_preview_description else R.string.image_preview_description
                        ),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (isCarousel && !isSelected) 0.35f else 1f)
                    )
                    previewUrl == null || loadFailed -> Icon(
                        imageVector = if (item.isVideo) AppIcons.Movie else AppIcons.Image,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(36.dp)
                    )
                    else -> CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp)
                    )
                }

                if (item.isVideo && bmp != null) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = AppIcons.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            if (isCarousel) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelected() },
                    colors = CheckboxDefaults.colors(checkedColor = IgPink),
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            }
        }
        if (meta.isNotEmpty()) {
            Text(
                meta.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.width(120.dp).padding(top = 4.dp)
            )
        }
        }
    }

    private fun isValidInstagramUrl(url: String): Boolean =
        InstagramDownloader.isPostUrl(url) || isStoryUrl(url) || InstagramDownloader.isProfileUrl(url) ||
            InstagramDownloader.isFacebookUrl(url)

    private fun isStoryUrl(url: String): Boolean =
        Pattern.compile(
            "^https?://(www\\.)?instagram\\.com/stories/[A-Za-z0-9._]+"
        ).matcher(url).find()

    private fun checkPermissions(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        requestPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    // ── Haptics ────────────────────────────────────────────────────

    // Single crisp tick — download queued
    private fun hapticStart(context: Context, enabled: Boolean = true) {
        if (!enabled) return
        val v = vibrator(context)
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            v.vibrate(
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.8f)
                    .compose()
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createOneShot(40, 140))
        } else {
            @Suppress("DEPRECATION") v.vibrate(40)
        }
    }

    // Light tick then strong click — download finished
    private fun hapticComplete(context: Context, enabled: Boolean = true) {
        if (!enabled) return
        val v = vibrator(context)
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            v.vibrate(
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.4f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f, 60)
                    .compose()
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(
                VibrationEffect.createWaveform(
                    longArrayOf(0, 30, 60, 80),
                    intArrayOf(0, 80, 0, 220),
                    -1
                )
            )
        } else {
            @Suppress("DEPRECATION") v.vibrate(longArrayOf(0, 30, 60, 80), -1)
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrator(context: Context): Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
                .defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

    companion object {
        const val EXTRA_OPEN_LIBRARY = "com.vakarux.instadownload.extra.OPEN_LIBRARY"
    }
}

@Preview(showBackground = true)
@Composable
fun InstagramDownloaderPreview() {
    InstaDownloadTheme { }
}
