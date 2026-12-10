package com.puptracker.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.puptracker.app.core.PupCore
import com.puptracker.app.data.PupRepository
import com.puptracker.app.system.CaptureProvider
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.UiOneShot
import com.puptracker.app.ui.components.RelationshipSwitcher
import com.puptracker.app.ui.components.StatusPill
import com.puptracker.app.ui.dialogs.PupDialogHost
import com.puptracker.app.ui.screens.*
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.PupTrackerTheme
import com.puptracker.app.widgets.Widgets
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

object PupRoutes {
    const val TASKS = "tasks"
    const val REWARDS = "rewards"
    const val CHECKIN = "checkin"
    const val AGREEMENTS = "agreements"
    const val PROGRESS = "progress"
    const val PROFILE = "profile"
    const val SETTINGS = "settings"
}

private data class NavTab(val route: String, val label: String, val icon: ImageVector)

private val ALL_TABS = listOf(
    NavTab(PupRoutes.TASKS, "Tasks", Icons.Rounded.Checklist),
    NavTab(PupRoutes.REWARDS, "Rewards", Icons.Rounded.CardGiftcard),
    NavTab(PupRoutes.CHECKIN, "Check-in", Icons.Rounded.Favorite),
    NavTab(PupRoutes.AGREEMENTS, "Agreements", Icons.Rounded.Handshake),
    NavTab(PupRoutes.PROGRESS, "Progress", Icons.Rounded.BarChart),
    NavTab(PupRoutes.PROFILE, "Profile", Icons.Rounded.Person),
    NavTab(PupRoutes.SETTINGS, "Settings", Icons.Rounded.Settings)
)

class MainActivity : ComponentActivity() {
    private val vm: PupViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            val ui by vm.uiState.collectAsStateWithLifecycle()
            PupTrackerTheme(themeKey = ui.state.profile.theme) {
                PupTrackerRoot(ui = ui, vm = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        PupRepository.setUiForeground(true)
        PupRepository.get(this).onAppResume()
    }

    override fun onPause() {
        PupRepository.setUiForeground(false)
        PupRepository.get(this).onAppBackground()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
            vm.inspectSharedOrClipboardText(text, fromIntent = false)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val handIn = intent.getStringExtra(Widgets.EXTRA_HAND_IN)
        if (!handIn.isNullOrEmpty()) {
            intent.removeExtra(Widgets.EXTRA_HAND_IN)
            vm.openHandInForTaskId(handIn)
        }
        val shared = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.data?.toString()
            else -> null
        }
        if (!shared.isNullOrEmpty()) {
            vm.inspectSharedOrClipboardText(shared, fromIntent = true)
        }
    }
}

@Composable
private fun PupTrackerRoot(ui: PupUiState, vm: PupViewModel) {
    val context = LocalContext.current
    val p = LocalPupPalette.current
    val navController = rememberNavController()
    val backEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backEntry?.destination?.route ?: PupRoutes.TASKS
    val snackbarHost = remember { SnackbarHostState() }
    var pendingExportJson by remember { mutableStateOf("") }
    var showMoreMenu by remember { mutableStateOf(false) }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.pickAvatarPhoto(uri)
    }
    val proofPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.addProofPhotoFromUri(uri)
    }
    val cameraCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        vm.handleCameraShotCaptured(ok)
    }
    val audioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.onMicPermissionGranted()
        else Toast.makeText(context, "Microphone permission is needed for voice proof.", Toast.LENGTH_SHORT).show()
    }
    val notifyPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null && pendingExportJson.isNotEmpty()) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    OutputStreamWriter(out, StandardCharsets.UTF_8).use { w -> w.write(pendingExportJson) }
                }
                Toast.makeText(context, "Backup saved!", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(context, "Couldn't write backup file.", Toast.LENGTH_SHORT).show()
            }
            pendingExportJson = ""
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(StandardCharsets.UTF_8)
                } ?: ""
                vm.importBackupContent(text)
            } catch (_: Exception) {
                Toast.makeText(context, "Couldn't read backup file.", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val qrImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.decodeQrImageFromUri(uri) { outcome ->
            if (outcome.ok) Toast.makeText(context, "QR verified • SAS: ${outcome.sasCode}", Toast.LENGTH_LONG).show()
        }
    }
    val importApkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.importAndVerifyLocalUpdateUri(uri)
    }
    val exportApkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri: Uri? ->
        if (uri != null) {
            val saved = context.contentResolver.openOutputStream(uri)?.use { out -> vm.writeVerifiedApkToStream(out) } == true
            Toast.makeText(context, if (saved) "Verified APK saved!" else "Couldn't write APK file.", Toast.LENGTH_SHORT).show()
        }
    }
    val unknownSourcesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.onUnknownSourcesSettingsReturned()
    }

    LaunchedEffect(vm) {
        vm.effects.collect { eff ->
            when (eff) {
                is UiOneShot.Toast -> snackbarHost.showSnackbar(eff.message)
                is UiOneShot.CopyText -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText(eff.label, eff.text))
                    snackbarHost.showSnackbar(eff.toast)
                }
                is UiOneShot.ShareText -> {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, eff.text)
                    }
                    context.startActivity(Intent.createChooser(send, eff.title))
                }
                UiOneShot.RequestCamera -> {
                    try {
                        cameraCaptureLauncher.launch(CaptureProvider.shotUri(context))
                    } catch (_: Exception) {
                        snackbarHost.showSnackbar("No camera app available.")
                    }
                }
                UiOneShot.RequestAudio -> audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                UiOneShot.RequestNotifications -> {
                    if (Build.VERSION.SDK_INT >= 33) {
                        notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                UiOneShot.OpenExactAlarmSettings -> {
                    if (Build.VERSION.SDK_INT >= 31) {
                        val i = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        context.startActivity(i)
                    }
                }
                is UiOneShot.ExportJson -> {
                    pendingExportJson = eff.jsonContent
                    exportLauncher.launch(eff.suggestedName)
                }
                UiOneShot.LaunchImportJson -> importLauncher.launch(arrayOf("application/json", "text/plain"))
                UiOneShot.PickQrImage -> qrImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                UiOneShot.ImportUpdatePackage -> importApkLauncher.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                is UiOneShot.ExportVerifiedApk -> exportApkLauncher.launch(eff.suggestedName)
                is UiOneShot.OpenExternalUrl -> {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(eff.url))) }
                }
                UiOneShot.RequestUnknownSourcesPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        runCatching { unknownSourcesLauncher.launch(i) }.onFailure {
                            snackbarHost.showSnackbar("Open Android Settings to allow installing updates from this app.")
                        }
                    }
                }
                is UiOneShot.PromptInstallApk -> {
                    runCatching { context.startActivity(eff.intent) }.onFailure {
                        snackbarHost.showSnackbar("Could not open Android package installer.")
                    }
                }
            }
        }
    }

    fun navigateTo(route: String) {
        if (currentRoute == route) return
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val partnerName = ui.state.partner?.let { PupCore.memberNameOf(ui.state, it.deviceId) } ?: "Partner"
    val allStates = remember(ui.book) { com.puptracker.app.core.SyncMerge.bookStates(ui.book) }
    val currentTitle = remember(currentRoute) {
        ALL_TABS.find { it.route == currentRoute }?.label ?: "Pup Tracker"
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(p.bgBottom)
    ) {
        val isWide = maxWidth >= 600.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (isWide) {
                NavigationRail(
                    containerColor = p.panel,
                    contentColor = p.ink,
                    modifier = Modifier.statusBarsPadding().navigationBarsPadding()
                ) {
                    Spacer(Modifier.height(14.dp))
                    Icon(
                        imageVector = Icons.Rounded.Pets,
                        contentDescription = "Pup Tracker",
                        tint = p.accent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.height(14.dp))
                    ALL_TABS.forEach { tab ->
                        NavigationRailItem(
                            selected = currentRoute == tab.route,
                            onClick = { navigateTo(tab.route) },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag("rail_${tab.route}")
                        )
                    }
                }
                VerticalDivider(color = p.line)
            }

            Scaffold(
                containerColor = p.bgBottom,
                snackbarHost = { SnackbarHost(snackbarHost) },
                topBar = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(p.bgBottom)
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Pets,
                                    contentDescription = null,
                                    tint = p.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = currentTitle,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = p.ink
                                )
                            }
                            StatusPill(
                                sync = ui.sync,
                                activePartnerName = partnerName,
                                isPaired = ui.state.partner != null,
                                isLiveListening = ui.isLiveListening,
                                onSyncNow = { vm.syncNowWithAll() },
                                onOpenSettings = { navigateTo(PupRoutes.SETTINGS) }
                            )
                        }
                        RelationshipSwitcher(
                            states = allStates,
                            activeRelId = ui.activeRelId,
                            onSelect = { vm.selectRelationship(it) }
                        )
                        HorizontalDivider(color = p.line)
                    }
                },
                bottomBar = {
                    if (!isWide) {
                        Column {
                            HorizontalDivider(color = p.line)
                            NavigationBar(
                                containerColor = p.panel,
                                contentColor = p.ink,
                                tonalElevation = 0.dp
                            ) {
                                val primary = ALL_TABS.take(4)
                                primary.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentRoute == tab.route,
                                        onClick = { navigateTo(tab.route) },
                                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                                        label = { Text(tab.label, maxLines = 1) },
                                        modifier = Modifier.testTag("nav_${tab.route}")
                                    )
                                }
                                val inMore = currentRoute in setOf(PupRoutes.PROGRESS, PupRoutes.PROFILE, PupRoutes.SETTINGS)
                                NavigationBarItem(
                                    selected = inMore,
                                    onClick = { showMoreMenu = true },
                                    icon = {
                                        Box {
                                            Icon(Icons.Rounded.MoreHoriz, contentDescription = "More screens")
                                            DropdownMenu(
                                                expanded = showMoreMenu,
                                                onDismissRequest = { showMoreMenu = false },
                                                containerColor = p.panelElevated
                                            ) {
                                                ALL_TABS.drop(4).forEach { tab ->
                                                    DropdownMenuItem(
                                                        text = { Text(tab.label, color = p.ink) },
                                                        leadingIcon = { Icon(tab.icon, contentDescription = null, tint = p.accent) },
                                                        onClick = {
                                                            showMoreMenu = false
                                                            navigateTo(tab.route)
                                                        },
                                                        modifier = Modifier.testTag("more_${tab.route}")
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    label = { Text("More", maxLines = 1) },
                                    modifier = Modifier.testTag("nav_more")
                                )
                            }
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                            .align(Alignment.TopCenter)
                    ) {
                        NavHost(navController = navController, startDestination = PupRoutes.TASKS) {
                            composable(PupRoutes.TASKS) {
                                TasksScreen(ui = ui, vm = vm, onNavigateRewards = { navigateTo(PupRoutes.REWARDS) })
                            }
                            composable(PupRoutes.REWARDS) {
                                BackHandler { navigateTo(PupRoutes.TASKS) }
                                RewardsScreen(ui = ui, vm = vm)
                            }
                            composable(PupRoutes.CHECKIN) {
                                BackHandler { navigateTo(PupRoutes.TASKS) }
                                CheckinScreen(ui = ui, vm = vm)
                            }
                            composable(PupRoutes.AGREEMENTS) {
                                BackHandler { navigateTo(PupRoutes.TASKS) }
                                AgreementsScreen(ui = ui, vm = vm)
                            }
                            composable(PupRoutes.PROGRESS) {
                                BackHandler { navigateTo(PupRoutes.TASKS) }
                                ProgressScreen(ui = ui, vm = vm)
                            }
                            composable(PupRoutes.PROFILE) {
                                BackHandler { navigateTo(PupRoutes.TASKS) }
                                ProfileScreen(
                                    ui = ui,
                                    vm = vm,
                                    onLaunchAvatarPicker = {
                                        avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }
                                )
                            }
                            composable(PupRoutes.SETTINGS) {
                                BackHandler { navigateTo(PupRoutes.TASKS) }
                                SettingsScreen(ui = ui, vm = vm)
                            }
                        }
                    }
                }
            }
        }
    }

    PupDialogHost(
        ui = ui,
        vm = vm,
        onPickProofPhoto = {
            proofPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    )
}
