package com.localcore.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localcore.app.models.AsrFormat
import com.localcore.app.models.CatalogModel
import com.localcore.app.models.InstalledModel
import com.localcore.app.models.ModelCatalog
import com.localcore.app.models.ModelManager
import com.localcore.app.models.ModelRole
import com.localcore.app.security.AppUsageSummary
import com.localcore.app.security.ClientAppPolicy
import com.localcore.app.ui.ActivityLogScreen
import com.localcore.app.ui.DiagnosticsScreen
import com.localcore.app.ui.DownloadProgress
import com.localcore.app.ui.LocalCoreTheme
import com.localcore.app.ui.LocalCoreUiState
import com.localcore.app.ui.LocalCoreViewModel
import com.localcore.app.ui.PlaygroundScreen
import com.localcore.app.ui.RuntimeTuningScreen
import com.localcore.sdk.Capability
import com.localcore.sdk.LocalCoreContract
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsSubScreen {
    NONE,
    DIAGNOSTICS,
    TUNING,
    PLAYGROUND,
    ACTIVITY_LOG,
}

class MainActivity : ComponentActivity() {
    private val viewModel: LocalCoreViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialFilterRole = parseDeepLinkRole(intent)
        setContent {
            LocalCoreTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                LocalCoreApp(state = state, vm = viewModel, initialFilterRole = initialFilterRole)
            }
        }
    }

    private fun parseDeepLinkRole(intent: Intent?): ModelRole? {
        if (intent?.action != LocalCoreContract.ACTION_SETUP_CAPABILITY) return null
        val cap = Capability.fromWire(intent.getStringExtra(LocalCoreContract.EXTRA_CAPABILITY).orEmpty())
            ?: return null
        return when (cap) {
            Capability.TEXT -> ModelRole.LLM
            Capability.VISION -> ModelRole.VISION_MMPROJ
            Capability.SPEECH -> ModelRole.ASR
            Capability.EMBEDDINGS -> ModelRole.EMBEDDINGS
        }
    }
}

@Composable
private fun LocalCoreApp(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    initialFilterRole: ModelRole? = null,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var subScreen by rememberSaveable { mutableStateOf(SettingsSubScreen.NONE) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.lastBannerMessage) {
        if (state.lastBannerMessage.isNotBlank()) {
            snackbarHostState.showSnackbar(state.lastBannerMessage)
            vm.clearBannerMessage()
        }
    }

    if (subScreen != SettingsSubScreen.NONE) {
        BackHandler { subScreen = SettingsSubScreen.NONE }
        when (subScreen) {
            SettingsSubScreen.DIAGNOSTICS -> DiagnosticsScreen(state, vm, onBack = { subScreen = SettingsSubScreen.NONE })
            SettingsSubScreen.TUNING -> RuntimeTuningScreen(state, vm, onBack = { subScreen = SettingsSubScreen.NONE })
            SettingsSubScreen.PLAYGROUND -> PlaygroundScreen(state, vm, onBack = { subScreen = SettingsSubScreen.NONE })
            SettingsSubScreen.ACTIVITY_LOG -> ActivityLogScreen(state, vm, onBack = { subScreen = SettingsSubScreen.NONE })
            SettingsSubScreen.NONE -> Unit
        }
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                    label = { Text("Models") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        vm.refreshAll()
                    },
                    icon = { Icon(Icons.Outlined.Apps, contentDescription = null) },
                    label = { Text("Apps") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        selectedTab = 2
                        vm.refreshEngineTelemetry()
                    },
                    icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                    label = { Text("Settings") },
                )
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (selectedTab) {
                0 -> ModelsTab(
                    state = state,
                    vm = vm,
                    initialFilterRole = initialFilterRole,
                    onOpenDiagnostics = { subScreen = SettingsSubScreen.DIAGNOSTICS },
                )
                1 -> AppsTab(
                    state = state,
                    vm = vm,
                    onOpenActivityLog = { subScreen = SettingsSubScreen.ACTIVITY_LOG },
                )
                else -> SettingsTab(
                    state = state,
                    vm = vm,
                    onOpenSubScreen = { subScreen = it },
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 1. MODELS TAB — Calm Material 3 Installed & Catalog views + Details Sheet
// -----------------------------------------------------------------------------
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelsTab(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    initialFilterRole: ModelRole? = null,
    onOpenDiagnostics: () -> Unit,
) {
    var modelsSubView by rememberSaveable {
        mutableIntStateOf(if (initialFilterRole != null) 1 else 0)
    }
    var selectedRoleFilter by remember { mutableStateOf(initialFilterRole) }
    var pendingImportRole by remember { mutableStateOf(ModelRole.LLM) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showImportRolePicker by remember { mutableStateOf(false) }
    var inspectInstalled by remember { mutableStateOf<InstalledModel?>(null) }
    var inspectCatalog by remember { mutableStateOf<CatalogModel?>(null) }
    var confirmDeleteModel by remember { mutableStateOf<Pair<String, String>?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            vm.importLocalModel(uri = uri, role = pendingImportRole, asrFormat = AsrFormat.NONE)
        }
    }

    val visibleRoles = remember(selectedRoleFilter) {
        if (selectedRoleFilter != null) listOf(selectedRoleFilter!!) else ModelRole.entries
    }

    if (showImportRolePicker) {
        AlertDialog(
            onDismissRequest = { showImportRolePicker = false },
            title = { Text("Import model file") },
            text = {
                Column {
                    Text(
                        "Choose what type of model you want to import from storage:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    ModelRole.entries.forEach { role ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    pendingImportRole = role
                                    showImportRolePicker = false
                                    filePicker.launch(arrayOf("*/*"))
                                }
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(role.displayName, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    role.functionSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showImportRolePicker = false }) { Text("Cancel") }
            },
        )
    }

    confirmDeleteModel?.let { (id, title) ->
        AlertDialog(
            onDismissRequest = { confirmDeleteModel = null },
            title = { Text("Delete model?") },
            text = { Text("Remove $title from this device? You can download it again anytime.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteModel(id)
                        confirmDeleteModel = null
                        inspectInstalled = null
                        inspectCatalog = null
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteModel = null }) { Text("Cancel") }
            },
        )
    }

    inspectInstalled?.let { installed ->
        val catalogEntry = ModelCatalog.findById(installed.id)
        ModelDetailsSheet(
            displayTitle = ModelCatalog.displayTitleFor(installed.id, installed.name),
            technicalName = installed.name,
            role = installed.role,
            sizeText = ModelManager.formatSize(installed.sizeBytes),
            description = catalogEntry?.description ?: "Imported local model file.",
            sourceUrl = catalogEntry?.url,
            sha256 = catalogEntry?.sha256,
            verified = installed.sha256Verified,
            localPath = installed.localPath,
            isInstalled = true,
            isDefault = state.activeModel(installed.role)?.id == installed.id,
            onSetDefault = {
                vm.activateModel(installed.role, installed.id)
                inspectInstalled = null
            },
            onDelete = {
                confirmDeleteModel = installed.id to ModelCatalog.displayTitleFor(installed.id, installed.name)
            },
            onDismiss = { inspectInstalled = null },
        )
    }

    inspectCatalog?.let { entry ->
        val installed = state.installed.firstOrNull { it.id == entry.id }
        ModelDetailsSheet(
            displayTitle = entry.displayTitle,
            technicalName = entry.name,
            role = entry.role,
            sizeText = ModelManager.formatSize(entry.sizeBytes),
            description = entry.description,
            sourceUrl = entry.url,
            sha256 = entry.sha256,
            verified = installed?.sha256Verified,
            localPath = installed?.localPath,
            isInstalled = installed != null,
            isDefault = state.activeModel(entry.role)?.id == entry.id,
            onSetDefault = {
                vm.activateModel(entry.role, entry.id)
                inspectCatalog = null
            },
            onDelete = {
                confirmDeleteModel = entry.id to entry.displayTitle
            },
            onDismiss = { inspectCatalog = null },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Models") },
            actions = {
                Box {
                    IconButton(onClick = { showOverflowMenu = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Import model file") },
                            leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                showImportRolePicker = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Free memory") },
                            leadingIcon = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                vm.unloadAllModels()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Engine diagnostics") },
                            leadingIcon = { Icon(Icons.Outlined.Speed, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                onOpenDiagnostics()
                            },
                        )
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = modelsSubView == 0,
                        onClick = { modelsSubView = 0 },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        label = { Text("Installed (${state.installed.size})") },
                    )
                    SegmentedButton(
                        selected = modelsSubView == 1,
                        onClick = { modelsSubView = 1 },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        label = { Text("Catalog") },
                    )
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    FilterChip(
                        selected = selectedRoleFilter == null,
                        onClick = { selectedRoleFilter = null },
                        label = { Text("All") },
                    )
                    ModelRole.entries.forEach { role ->
                        FilterChip(
                            selected = selectedRoleFilter == role,
                            onClick = { selectedRoleFilter = if (selectedRoleFilter == role) null else role },
                            label = { Text(role.shortLabel) },
                        )
                    }
                }
            }

            if (modelsSubView == 0) {
                visibleRoles.forEach { role ->
                    val localModels = state.installed.filter { it.role == role }
                    val activeId = state.activeModel(role)?.id
                    item(key = "installed_${role.wireName}") {
                        InstalledCapabilityCard(
                            role = role,
                            models = localModels,
                            activeModelId = activeId,
                            onSelectDefault = { id -> vm.activateModel(role, id) },
                            onInspect = { model -> inspectInstalled = model },
                            onBrowseCatalog = {
                                selectedRoleFilter = role
                                modelsSubView = 1
                            },
                        )
                    }
                }
            } else {
                visibleRoles.forEach { role ->
                    val entries = state.catalog.filter { it.role == role }
                    item(key = "cat_hdr_${role.wireName}") {
                        Column(modifier = Modifier.padding(top = 6.dp, start = 4.dp)) {
                            Text(
                                text = role.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = role.functionSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(entries, key = { it.id }) { entry ->
                        val installed = state.installed.firstOrNull { it.id == entry.id }
                        val isActive = state.activeModel(entry.role)?.id == entry.id
                        val dl = state.activeDownloads[entry.id]
                        CatalogModelCard(
                            entry = entry,
                            isInstalled = installed != null,
                            isActive = isActive,
                            download = dl,
                            onDownload = { vm.downloadCatalogModel(entry) },
                            onActivate = { vm.activateModel(entry.role, entry.id) },
                            onInspect = { inspectCatalog = entry },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledCapabilityCard(
    role: ModelRole,
    models: List<InstalledModel>,
    activeModelId: String?,
    onSelectDefault: (String) -> Unit,
    onInspect: (InstalledModel) -> Unit,
    onBrowseCatalog: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(role.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        role.functionSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (models.isEmpty()) {
                    TextButton(onClick = onBrowseCatalog) {
                        Text("Get model")
                    }
                }
            }

            if (models.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                models.forEachIndexed { idx, model ->
                    if (idx > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    val isDefault = model.id == activeModelId
                    val title = ModelCatalog.displayTitleFor(model.id, model.name)
                    val tier = ModelCatalog.findById(model.id)?.tierLabel.orEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectDefault(model.id) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = isDefault,
                            onClick = { onSelectDefault(model.id) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isDefault) FontWeight.Medium else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildList {
                                    if (tier.isNotEmpty()) add(tier)
                                    add(ModelManager.formatSize(model.sizeBytes))
                                    if (isDefault) add("Default")
                                }.joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onInspect(model) }) {
                            Icon(
                                Icons.Outlined.Info,
                                contentDescription = "Model details",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogModelCard(
    entry: CatalogModel,
    isInstalled: Boolean,
    isActive: Boolean,
    download: DownloadProgress?,
    onDownload: () -> Unit,
    onActivate: () -> Unit,
    onInspect: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onInspect() },
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = buildList {
                            if (entry.tierLabel.isNotEmpty()) add(entry.tierLabel)
                            add(ModelManager.formatSize(entry.sizeBytes))
                            if (entry.recommended) add("Recommended")
                        }.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isActive) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Default",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = entry.userDescription,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(12.dp))
            when {
                download != null -> {
                    Text(
                        text = download.status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { download.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                    )
                }
                isInstalled -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!isActive) {
                            FilledTonalButton(onClick = onActivate) {
                                Text("Set as default")
                            }
                        }
                        TextButton(onClick = onInspect) {
                            Text("Details")
                        }
                    }
                }
                else -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(onClick = onDownload) {
                            Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Download")
                        }
                        TextButton(onClick = onInspect) {
                            Text("Details")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelDetailsSheet(
    displayTitle: String,
    technicalName: String,
    role: ModelRole,
    sizeText: String,
    description: String,
    sourceUrl: String?,
    sha256: String?,
    verified: Boolean?,
    localPath: String?,
    isInstalled: Boolean,
    isDefault: Boolean,
    onSetDefault: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(displayTitle, style = MaterialTheme.typography.headlineSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            DetailRow("Capability", role.displayName)
            DetailRow("Package", technicalName)
            DetailRow("Size", sizeText)
            if (!sourceUrl.isNullOrBlank()) {
                val shortSource = sourceUrl
                    .removePrefix("https://")
                    .replace("/resolve/main/", "/")
                    .replace("/releases/download/", "/")
                DetailRow("Source", shortSource)
            }
            if (verified != null) {
                DetailRow("Integrity", if (verified) "SHA-256 verified" else "Imported locally")
            }
            if (!sha256.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "SHA-256",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            sha256,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            copyToClipboard(context, "Model SHA-256", sha256)
                            Toast.makeText(context, "Checksum copied", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy SHA-256")
                    }
                }
            }
            if (!localPath.isNullOrBlank()) {
                DetailRow("Location", localPath)
            }

            if (isInstalled) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!isDefault) {
                        Button(onClick = onSetDefault, modifier = Modifier.weight(1f)) {
                            Text("Set as default")
                        }
                    }
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 2. APPS TAB — Clean Connected Apps & Permissions + Progressive Details Sheet
// -----------------------------------------------------------------------------
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppsTab(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    onOpenActivityLog: () -> Unit,
) {
    var showOverflowMenu by remember { mutableStateOf(false) }
    var inspectAppPkg by remember { mutableStateOf<String?>(null) }

    val pendingPolicies = remember(state.clientPolicies) { state.clientPolicies.filter { !it.approved } }
    val approvedPolicies = remember(state.clientPolicies) { state.clientPolicies.filter { it.approved } }

    data class ConnectedAppItem(
        val packageName: String,
        val label: String,
        val trustLabel: String,
        val usage: AppUsageSummary?,
        val policy: ClientAppPolicy?,
    )

    val connectedApps = remember(state.usageAudit.appSummaries, approvedPolicies) {
        val byPkg = linkedMapOf<String, ConnectedAppItem>()
        state.usageAudit.appSummaries.forEach { sum ->
            val policy = approvedPolicies.firstOrNull { it.packageName == sum.packageName }
            byPkg[sum.packageName] = ConnectedAppItem(
                packageName = sum.packageName,
                label = sum.appLabel,
                trustLabel = when (sum.trustTier) {
                    "SUITE" -> "Suite app"
                    "CERT_PINNED" -> "Approved app"
                    else -> "LocalCore"
                },
                usage = sum,
                policy = policy,
            )
        }
        approvedPolicies.forEach { policy ->
            if (policy.packageName !in byPkg) {
                byPkg[policy.packageName] = ConnectedAppItem(
                    packageName = policy.packageName,
                    label = policy.label,
                    trustLabel = "Approved app",
                    usage = null,
                    policy = policy,
                )
            }
        }
        byPkg.values.toList()
    }

    inspectAppPkg?.let { pkg ->
        val item = connectedApps.firstOrNull { it.packageName == pkg }
        if (item != null) {
            val appEvents = state.usageAudit.recentEvents.filter { it.packageName == pkg }
            AppDetailsSheet(
                label = item.label,
                packageName = item.packageName,
                trustLabel = item.trustLabel,
                usage = item.usage,
                policy = item.policy,
                recentEvents = appEvents,
                onToggleCap = { cap -> vm.toggleClientCapability(pkg, cap) },
                onRevoke = {
                    vm.removeClientApp(pkg)
                    inspectAppPkg = null
                },
                onDismiss = { inspectAppPkg = null },
            )
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Apps") },
            actions = {
                Box {
                    IconButton(onClick = { showOverflowMenu = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Activity log") },
                            leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                onOpenActivityLog()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Refresh") },
                            leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                vm.refreshAll()
                            },
                        )
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (pendingPolicies.isNotEmpty()) {
                item {
                    Text(
                        "Pending requests",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                items(pendingPolicies, key = { "pending_${it.packageName}" }) { policy ->
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(policy.label, style = MaterialTheme.typography.titleMedium)
                            Text(
                                policy.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.approveClientApp(policy.packageName) }) {
                                    Text("Approve")
                                }
                                OutlinedButton(onClick = { vm.removeClientApp(policy.packageName) }) {
                                    Text("Deny")
                                }
                            }
                        }
                    }
                }
            }

            if (connectedApps.isEmpty() && pendingPolicies.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 72.dp, start = 24.dp, end = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Outlined.Apps,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.size(48.dp),
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "No connected apps yet",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Apps that use LocalCore on this device will appear here so you can manage access and review usage.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else if (connectedApps.isNotEmpty()) {
                item {
                    Text(
                        "Connected apps",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            connectedApps.forEachIndexed { idx, app ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                                val subtitle = buildList {
                                    add(app.trustLabel)
                                    val count = app.usage?.totalRequests ?: 0
                                    if (count > 0) add(if (count == 1) "1 request" else "$count requests")
                                }.joinToString(" • ")

                                ListItem(
                                    headlineContent = { Text(app.label) },
                                    supportingContent = { Text(subtitle) },
                                    leadingContent = {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.secondaryContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = app.label.take(1).uppercase(),
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    },
                                    trailingContent = {
                                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                                    },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    modifier = Modifier.clickable { inspectAppPkg = app.packageName },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppDetailsSheet(
    label: String,
    packageName: String,
    trustLabel: String,
    usage: AppUsageSummary?,
    policy: ClientAppPolicy?,
    recentEvents: List<com.localcore.app.security.UsageEvent>,
    onToggleCap: (Capability) -> Unit,
    onRevoke: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(label, style = MaterialTheme.typography.headlineSmall)
            Text(
                "$trustLabel • $packageName",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (usage != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                DetailRow("Total requests", "${usage.totalRequests}")
                val breakdown = buildList {
                    if (usage.textRequests > 0) add("Text ${usage.textRequests}")
                    if (usage.speechRequests > 0) add("Speech ${usage.speechRequests}")
                    if (usage.visionRequests > 0) add("Vision ${usage.visionRequests}")
                    if (usage.embedRequests > 0) add("Search ${usage.embedRequests}")
                }.joinToString(" • ")
                if (breakdown.isNotEmpty()) {
                    DetailRow("By capability", breakdown)
                }
                if (usage.totalTokens > 0) DetailRow("Tokens generated", "${usage.totalTokens}")
                if (usage.totalAudioMs > 0) DetailRow("Audio processed", "${"%.1f".format(usage.totalAudioMs / 1000.0)} s")
                DetailRow("Compute time", "${"%.1f".format(usage.totalComputeMs / 1000.0)} s")
            }

            if (policy != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text("Allowed capabilities", style = MaterialTheme.typography.titleSmall)
                Capability.entries.forEach { cap ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            cap.wireName.replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = cap in policy.allowedCapabilities,
                            onCheckedChange = { onToggleCap(cap) },
                        )
                    }
                }
                DetailRow("Certificate SHA-256", "${policy.certSha256.take(24)}…")
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onRevoke,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Revoke access", color = MaterialTheme.colorScheme.error)
                }
            }

            if (recentEvents.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text("Recent activity", style = MaterialTheme.typography.titleSmall)
                recentEvents.take(5).forEach { ev ->
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ev.timestampMs))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "$timeStr • ${ev.task.replace('_', ' ')}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "${ev.computeMs} ms",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 3. SETTINGS TAB — Calm Android Settings + Progressive Disclosure to Advanced
// -----------------------------------------------------------------------------
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTab(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    onOpenSubScreen: (SettingsSubScreen) -> Unit,
) {
    val context = LocalContext.current
    var showRamDialog by remember { mutableStateOf(false) }
    var showIdleDialog by remember { mutableStateOf(false) }
    var showSigningKeyDialog by remember { mutableStateOf(false) }

    if (showRamDialog) {
        val options = listOf(3072 to "3 GB", 4096 to "4 GB", 6144 to "6 GB", 8192 to "8 GB", 0 to "Unlimited")
        SingleChoiceSettingDialog(
            title = "Memory limit",
            options = options,
            selectedValue = state.settings.maxRamBudgetMb,
            onSelect = { mb ->
                vm.updateSettings { it.copy(maxRamBudgetMb = mb) }
                showRamDialog = false
            },
            onDismiss = { showRamDialog = false },
        )
    }

    if (showIdleDialog) {
        val options = listOf(60 to "1 minute", 120 to "2 minutes", 300 to "5 minutes", 0 to "Never")
        SingleChoiceSettingDialog(
            title = "Unload idle models",
            options = options,
            selectedValue = state.settings.idleUnloadSeconds,
            onSelect = { sec ->
                vm.updateSettings { it.copy(idleUnloadSeconds = sec) }
                showIdleDialog = false
            },
            onDismiss = { showIdleDialog = false },
        )
    }

    if (showSigningKeyDialog) {
        AlertDialog(
            onDismissRequest = { showSigningKeyDialog = false },
            title = { Text("Suite signing key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Apps signed with this key are trusted automatically without network permissions.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = state.selfCertFingerprint,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        copyToClipboard(context, "LocalCore SHA-256", state.selfCertFingerprint)
                        Toast.makeText(context, "Fingerprint copied", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSigningKeyDialog = false }) { Text("Close") }
            },
        )
    }

    val anyLoaded = state.telemetry.llmLoaded || state.telemetry.visionLoaded ||
        state.telemetry.embedLoaded || state.telemetry.asrLoaded || state.telemetry.vadLoaded

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Settings") })

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SettingsGroup(title = "Memory & storage") {
                    SettingsRow(
                        icon = Icons.Outlined.Memory,
                        title = "Memory limit",
                        subtitle = formatRamBudget(state.settings.maxRamBudgetMb),
                        onClick = { showRamDialog = true },
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = Icons.Outlined.CleaningServices,
                        title = "Unload idle models",
                        subtitle = formatIdleTimeout(state.settings.idleUnloadSeconds),
                        onClick = { showIdleDialog = true },
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = Icons.Outlined.Storage,
                        title = "Free memory now",
                        subtitle = if (anyLoaded) "Models loaded in memory" else "No models currently loaded",
                        onClick = { vm.unloadAllModels() },
                    )
                    SettingsDivider()
                    ListItem(
                        headlineContent = { Text("Storage used") },
                        supportingContent = {
                            val count = state.installed.size
                            val modelWord = if (count == 1) "model" else "models"
                            Text("${ModelManager.formatSize(state.totalDiskBytes)} across $count $modelWord")
                        },
                        leadingContent = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }

            item {
                SettingsGroup(title = "Privacy & trust") {
                    SettingsRow(
                        icon = Icons.Outlined.History,
                        title = "Activity log",
                        subtitle = "Metadata-only history of app requests",
                        onClick = { onOpenSubScreen(SettingsSubScreen.ACTIVITY_LOG) },
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = Icons.Outlined.Key,
                        title = "Suite signing key",
                        subtitle = "View AppVerifier SHA-256 fingerprint",
                        onClick = { showSigningKeyDialog = true },
                    )
                }
            }

            item {
                SettingsGroup(title = "Advanced") {
                    SettingsRow(
                        icon = Icons.Outlined.Speed,
                        title = "Engine diagnostics",
                        subtitle = "Hardware details, memory, and benchmark",
                        onClick = { onOpenSubScreen(SettingsSubScreen.DIAGNOSTICS) },
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = Icons.Outlined.Tune,
                        title = "Runtime tuning",
                        subtitle = "CPU threads, context length, and KV cache",
                        onClick = { onOpenSubScreen(SettingsSubScreen.TUNING) },
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = Icons.Outlined.PlayArrow,
                        title = "Developer playground",
                        subtitle = "Test text, vision, speech, and search locally",
                        onClick = { onOpenSubScreen(SettingsSubScreen.PLAYGROUND) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable { onClick() },
    )
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun SingleChoiceSettingDialog(
    title: String,
    options: List<Pair<Int, String>>,
    selectedValue: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(value) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selectedValue, onClick = { onSelect(value) })
                        Spacer(Modifier.width(8.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.38f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.62f),
        )
    }
}

private fun formatRamBudget(mb: Int): String = when (mb) {
    0 -> "Unlimited"
    else -> "${mb / 1024} GB"
}

private fun formatIdleTimeout(seconds: Int): String = when (seconds) {
    0 -> "Never"
    60 -> "1 minute"
    else -> "${seconds / 60} minutes"
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
