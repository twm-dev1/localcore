package com.localcore.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localcore.app.models.AsrFormat
import com.localcore.app.models.CatalogModel
import com.localcore.app.models.InstalledModel
import com.localcore.app.models.ModelManager
import com.localcore.app.models.ModelRole
import com.localcore.app.security.AppUsageSummary
import com.localcore.app.security.ClientAppPolicy
import com.localcore.app.security.UsageEvent
import com.localcore.app.ui.DownloadProgress
import com.localcore.app.ui.LocalCoreUiState
import com.localcore.app.ui.LocalCoreViewModel
import com.localcore.app.ui.PlaygroundMode
import com.localcore.sdk.Capability
import com.localcore.sdk.LocalCoreContract
import com.localcore.sdk.RewriteTone
import com.localcore.sdk.SummaryStyle
import kotlin.math.roundToInt

private val BgCanvas = Color(0xFF0B1117)
private val CardSurface = Color(0xFF131C26)
private val CardBorder = Color(0xFF223142)
private val AccentEmerald = Color(0xFF10B981)
private val AccentCyan = Color(0xFF38BDF8)
private val AccentAmber = Color(0xFFF59E0B)
private val AccentCoral = Color(0xFFEF4444)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextMuted = Color(0xFF94A3B8)

private val LocalCoreColors = darkColorScheme(
    primary = AccentEmerald,
    secondary = AccentCyan,
    background = BgCanvas,
    surface = CardSurface,
    onPrimary = Color(0xFF042018),
    onBackground = TextPrimary,
    onSurface = TextPrimary,
)

class MainActivity : ComponentActivity() {
    private val viewModel: LocalCoreViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialFilterRole = parseDeepLinkRole(intent)
        setContent {
            MaterialTheme(colorScheme = LocalCoreColors) {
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

    Scaffold(
        containerColor = BgCanvas,
        bottomBar = {
            NavigationBar(containerColor = CardSurface, contentColor = TextPrimary) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                    label = { Text("Models") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                    label = { Text("Playground") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        selectedTab = 2
                        vm.refreshAll()
                    },
                    icon = { Icon(Icons.Outlined.Security, contentDescription = null) },
                    label = { Text("Apps") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = {
                        selectedTab = 3
                        vm.refreshEngineTelemetry()
                    },
                    icon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                    label = { Text("Engine") },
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
                0 -> ModelsTab(state, vm, initialFilterRole)
                1 -> PlaygroundTab(state, vm)
                2 -> AppsTab(state, vm)
                else -> EngineTab(state, vm)
            }
        }
    }
}

@Composable
private fun ModelsTab(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    initialFilterRole: ModelRole? = null,
) {
    // 0 = Installed & Defaults (grouped by function), 1 = Download Catalog (grouped by function)
    var modelsSubView by rememberSaveable {
        mutableIntStateOf(if (initialFilterRole != null) 1 else 0)
    }
    var selectedRoleFilter by remember { mutableStateOf<ModelRole?>(initialFilterRole) }
    var pendingImportRole by remember { mutableStateOf(ModelRole.LLM) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            vm.importLocalModel(
                uri = uri,
                role = pendingImportRole,
                asrFormat = AsrFormat.NONE,
            )
        }
    }

    val visibleRoles = remember(selectedRoleFilter) {
        if (selectedRoleFilter != null) listOf(selectedRoleFilter!!) else ModelRole.entries
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Hub Overview + Defaults per Function (clickable to jump to any function)
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AccentEmerald.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Memory, contentDescription = null, tint = AccentEmerald)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("LocalCore Hub", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "${state.installed.size} local • Disk ${ModelManager.formatSize(state.totalDiskBytes)} • RAM ${state.telemetry.rssMb} MB",
                            color = AccentCyan,
                            fontSize = 12.sp,
                        )
                    }
                    OutlinedButton(
                        onClick = { vm.unloadAllModels() },
                        border = BorderStroke(1.dp, CardBorder),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Unload", color = TextPrimary, fontSize = 12.sp)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    "DEFAULTS BY FUNCTION (TAP TO MANAGE)",
                    color = AccentCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.1.sp,
                )
                Spacer(Modifier.height(6.dp))

                ModelRole.entries.forEach { role ->
                    val localForRole = state.installed.filter { it.role == role }
                    val active = state.activeModel(role)
                    val isSelected = selectedRoleFilter == role
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) AccentCyan.copy(alpha = 0.12f) else Color.Transparent)
                            .clickable {
                                selectedRoleFilter = if (selectedRoleFilter == role) null else role
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(role.shortLabel, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = active?.name ?: "No local model installed",
                                color = if (active != null) AccentEmerald else TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                            )
                        }
                        BadgePill(
                            label = if (localForRole.isEmpty()) "NONE" else "${localForRole.size} LOCAL",
                            color = if (localForRole.isEmpty()) AccentAmber else AccentCyan,
                        )
                    }
                }

                if (state.lastBannerMessage.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(state.lastBannerMessage, color = AccentAmber, fontSize = 12.sp)
                }
            }
        }

        // 2. View Mode Switcher: Installed & Defaults vs Download Catalog
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = { modelsSubView = 0 },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (modelsSubView == 0) AccentEmerald else CardSurface,
                        contentColor = if (modelsSubView == 0) Color(0xFF042018) else TextPrimary,
                    ),
                    border = if (modelsSubView == 0) null else BorderStroke(1.dp, CardBorder),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Local & Defaults (${state.installed.size})", fontSize = 12.sp, maxLines = 1)
                }
                Button(
                    onClick = { modelsSubView = 1 },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (modelsSubView == 1) AccentCyan else CardSurface,
                        contentColor = if (modelsSubView == 1) Color(0xFF041C2B) else TextPrimary,
                    ),
                    border = if (modelsSubView == 1) null else BorderStroke(1.dp, CardBorder),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Download Catalog (${state.catalog.size})", fontSize = 12.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))

            // 3. Function Filter Chips
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(
                    selected = selectedRoleFilter == null,
                    onClick = { selectedRoleFilter = null },
                    label = { Text("All Functions", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentEmerald.copy(alpha = 0.2f),
                        selectedLabelColor = AccentEmerald,
                    ),
                )
                ModelRole.entries.forEach { role ->
                    val localCount = state.installed.count { it.role == role }
                    FilterChip(
                        selected = selectedRoleFilter == role,
                        onClick = { selectedRoleFilter = if (selectedRoleFilter == role) null else role },
                        label = { Text("${role.shortLabel} ($localCount)", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AccentCyan.copy(alpha = 0.2f),
                            selectedLabelColor = AccentCyan,
                        ),
                    )
                }
            }
        }

        if (modelsSubView == 0) {
            // VIEW A: Locally Available Models & Defaults grouped cleanly by Function
            visibleRoles.forEach { role ->
                val localModels = state.installed.filter { it.role == role }
                val activeId = state.activeModel(role)?.id
                item(key = "local_group_${role.wireName}") {
                    LocalFunctionGroupCard(
                        role = role,
                        localModels = localModels,
                        activeModelId = activeId,
                        onSelectDefault = { id -> vm.activateModel(role, id) },
                        onDelete = { id -> vm.deleteModel(id) },
                        onBrowseCatalog = {
                            selectedRoleFilter = role
                            modelsSubView = 1
                        },
                        onImportLocal = {
                            pendingImportRole = role
                            filePicker.launch(arrayOf("*/*"))
                        },
                    )
                }
            }
        } else {
            // VIEW B: Download Catalog grouped by Function (with Set Default & Delete inline)
            visibleRoles.forEach { role ->
                val entries = state.catalog.filter { it.role == role }
                item(key = "cat_hdr_${role.wireName}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = role.displayName.uppercase(),
                                color = AccentCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp,
                            )
                            Text(role.functionSummary, color = TextMuted, fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                pendingImportRole = role
                                filePicker.launch(arrayOf("*/*"))
                            },
                            border = BorderStroke(1.dp, CardBorder),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Outlined.FolderOpen, null, tint = AccentCyan, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import", color = TextPrimary, fontSize = 11.sp)
                        }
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
                        onDelete = { vm.deleteModel(entry.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LocalFunctionGroupCard(
    role: ModelRole,
    localModels: List<InstalledModel>,
    activeModelId: String?,
    onSelectDefault: (String) -> Unit,
    onDelete: (String) -> Unit,
    onBrowseCatalog: () -> Unit,
    onImportLocal: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(role.displayName, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(role.functionSummary, color = TextMuted, fontSize = 11.sp)
            }
            BadgePill(
                label = if (localModels.isEmpty()) "EMPTY" else "${localModels.size} INSTALLED",
                color = if (localModels.isEmpty()) AccentAmber else AccentEmerald,
            )
        }

        Spacer(Modifier.height(10.dp))

        if (localModels.isEmpty()) {
            Text(
                "No local ${role.shortLabel} model installed yet.",
                color = TextMuted,
                fontSize = 12.sp,
            )
        } else {
            localModels.forEachIndexed { idx, model ->
                val isDefault = model.id == activeModelId
                if (idx > 0) {
                    HorizontalDivider(color = CardBorder, modifier = Modifier.padding(vertical = 6.dp))
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isDefault) AccentEmerald.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable { onSelectDefault(model.id) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (isDefault) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = if (isDefault) "Default" else "Set as default",
                        tint = if (isDefault) AccentEmerald else TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = model.name,
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (isDefault) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                        Text(
                            text = buildString {
                                append(ModelManager.formatSize(model.sizeBytes))
                                append(if (model.sha256Verified) " • SHA-256 verified" else " • Local SAF import")
                                if (isDefault) append(" • DEFAULT")
                            },
                            color = if (isDefault) AccentEmerald else TextMuted,
                            fontSize = 11.sp,
                        )
                    }
                    IconButton(
                        onClick = { onDelete(model.id) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete",
                            tint = AccentCoral,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onBrowseCatalog,
                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Icon(Icons.Outlined.CloudDownload, null, tint = AccentCyan, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Browse ${role.shortLabel} Catalog", color = AccentCyan, fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = onImportLocal,
                border = BorderStroke(1.dp, CardBorder),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Icon(Icons.Outlined.FolderOpen, null, tint = TextPrimary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Import File", color = TextPrimary, fontSize = 11.sp)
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
    onDelete: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (entry.recommended) {
                        Spacer(Modifier.width(6.dp))
                        BadgePill("REC", AccentCyan)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "${ModelManager.formatSize(entry.sizeBytes)} • SHA-256 ${entry.sha256.take(10)}…",
                    color = TextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (isActive) {
                BadgePill("ACTIVE", AccentEmerald)
            } else if (isInstalled) {
                BadgePill("READY", AccentCyan)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(entry.description, color = TextMuted, fontSize = 12.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(10.dp))

        if (download != null) {
            Text(download.status, color = AccentCyan, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { download.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = AccentCyan,
                trackColor = CardBorder,
            )
        } else if (isInstalled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isActive) {
                    Button(
                        onClick = onActivate,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Outlined.CheckCircle, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Set Active", fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = onDelete,
                    border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, null, tint = AccentCoral, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Delete", color = AccentCoral, fontSize = 12.sp)
                }
            }
        } else {
            Button(
                onClick = onDownload,
                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF041C2B)),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Outlined.CloudDownload, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Download & Verify (${ModelManager.formatSize(entry.sizeBytes)})", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PlaygroundTab(state: LocalCoreUiState, vm: LocalCoreViewModel) {
    val context = LocalContext.current
    var inputText by rememberSaveable {
        mutableStateOf("LocalCore runs open-weights LLMs, embeddings, vision, and offline speech-to-text completely on-device on GrapheneOS with zero network access in client apps.")
    }
    var secondEmbedText by rememberSaveable {
        mutableStateOf("Private local AI hub for Pixel Recorder, Journal, and Notebook without Google Play Services.")
    }
    var targetLang by rememberSaveable { mutableStateOf("Spanish") }
    var visionPrompt by rememberSaveable { mutableStateOf("Describe this image and transcribe any visible text.") }
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var summaryStyle by remember { mutableStateOf(SummaryStyle.THREE_BULLETS) }
    var rewriteTone by remember { mutableStateOf(RewriteTone.CONCISE) }
    var jsonGrammar by rememberSaveable { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) selectedImageUri = uri
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.transcribeAudioFile(uri)
    }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            vm.startMicTranscription()
        } else {
            Toast.makeText(context, "Microphone permission is required for live speech test", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "PLAYGROUND (LIVE AIDL CLIENT)",
                color = AccentCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.3.sp,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                PlaygroundMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.playgroundMode == mode,
                        onClick = { vm.setPlaygroundMode(mode) },
                        label = { Text(mode.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AccentEmerald.copy(alpha = 0.2f),
                            selectedLabelColor = AccentEmerald,
                        ),
                    )
                }
            }
        }

        item {
            SectionCard {
                when (state.playgroundMode) {
                    PlaygroundMode.VISION -> {
                        OutlinedTextField(
                            value = visionPrompt,
                            onValueChange = { visionPrompt = it },
                            label = { Text("Vision prompt") },
                            modifier = Modifier.fillMaxWidth(),
                            colors = textFieldColors(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { imagePicker.launch(arrayOf("image/*")) },
                                border = BorderStroke(1.dp, CardBorder),
                            ) {
                                Icon(Icons.Outlined.Image, null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (selectedImageUri == null) "Pick Image" else "Change Image", color = TextPrimary, fontSize = 12.sp)
                            }
                            Button(
                                onClick = { selectedImageUri?.let { vm.runVisionPlayground(it, visionPrompt) } },
                                enabled = selectedImageUri != null && !state.isRunningInference,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                            ) {
                                Text("Describe Image", fontSize = 12.sp)
                            }
                        }
                    }

                    PlaygroundMode.SPEECH -> {
                        Text(
                            "Test offline speech-to-text (sherpa-onnx + Silero VAD) via live microphone or an audio file (WAV/M4A/MP3/OGG).",
                            color = TextMuted,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (state.isRecordingMic) {
                                        vm.stopMicTranscription()
                                    } else {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO,
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) vm.startMicTranscription() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (state.isRecordingMic) AccentCoral else AccentEmerald,
                                ),
                            ) {
                                Icon(
                                    if (state.isRecordingMic) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                    null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (state.isRecordingMic) "Stop & Finalize" else "Record Mic", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { audioPicker.launch(arrayOf("audio/*")) },
                                enabled = !state.isRecordingMic && !state.isRunningInference,
                                border = BorderStroke(1.dp, CardBorder),
                            ) {
                                Icon(Icons.Outlined.AudioFile, null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick Audio File", color = TextPrimary, fontSize = 12.sp)
                            }
                        }
                    }

                    PlaygroundMode.EMBEDDINGS -> {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            label = { Text("Text A") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                            colors = textFieldColors(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = secondEmbedText,
                            onValueChange = { secondEmbedText = it },
                            label = { Text("Text B") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                            colors = textFieldColors(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { vm.runEmbeddingsPlayground(inputText, secondEmbedText) },
                            enabled = !state.isRunningInference,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                        ) {
                            Text("Compare Embeddings", fontSize = 12.sp)
                        }
                    }

                    else -> {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            label = { Text("Input text / prompt") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                            colors = textFieldColors(),
                        )
                        Spacer(Modifier.height(8.dp))

                        if (state.playgroundMode == PlaygroundMode.SUMMARIZE) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            ) {
                                SummaryStyle.entries.forEach { st ->
                                    FilterChip(
                                        selected = summaryStyle == st,
                                        onClick = { summaryStyle = st },
                                        label = { Text(st.wireName.replace('_', ' '), fontSize = 11.sp) },
                                    )
                                }
                            }
                        } else if (state.playgroundMode == PlaygroundMode.REWRITE) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            ) {
                                RewriteTone.entries.forEach { tone ->
                                    FilterChip(
                                        selected = rewriteTone == tone,
                                        onClick = { rewriteTone = tone },
                                        label = { Text(tone.wireName, fontSize = 11.sp) },
                                    )
                                }
                            }
                        } else if (state.playgroundMode == PlaygroundMode.TRANSLATE) {
                            OutlinedTextField(
                                value = targetLang,
                                onValueChange = { targetLang = it },
                                label = { Text("Target language") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                colors = textFieldColors(),
                            )
                        } else if (state.playgroundMode == PlaygroundMode.CHAT) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Enforce JSON grammar", color = TextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                Switch(checked = jsonGrammar, onCheckedChange = { jsonGrammar = it })
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { vm.runTextPlayground(inputText, summaryStyle, rewriteTone, targetLang, jsonGrammar) },
                                enabled = !state.isRunningInference,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                            ) {
                                Icon(Icons.Outlined.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Run ${state.playgroundMode.label}", fontSize = 12.sp)
                            }
                            if (state.isRunningInference) {
                                OutlinedButton(
                                    onClick = { vm.cancelInference() },
                                    border = BorderStroke(1.dp, AccentCoral),
                                ) {
                                    Text("Stop", color = AccentCoral, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.outputText.isNotEmpty() || state.lastMetricsText.isNotEmpty()) {
            item {
                SectionCard {
                    Text("OUTPUT", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(state.outputText, color = TextPrimary, fontSize = 13.sp, lineHeight = 19.sp)
                    if (state.speechSegments.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = CardBorder)
                        Spacer(Modifier.height(8.dp))
                        state.speechSegments.forEach { seg ->
                            Text(
                                "[${formatTs(seg.startMs)} - ${formatTs(seg.endMs)}] ${seg.text}",
                                color = TextMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    if (state.lastMetricsText.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(state.lastMetricsText, color = AccentEmerald, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppsTab(state: LocalCoreUiState, vm: LocalCoreViewModel) {
    val context = LocalContext.current
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionCard {
                Text("SUITE TRUST KEY (SIGNATURE AUTO-TRUST)", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Any app signed with your LocalCore Suite key (Recorder, Journal, Notebook, Translate) is automatically authorized with zero prompts and zero INTERNET permission.",
                    color = TextMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    state.selfCertFingerprint,
                    color = AccentEmerald,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("LocalCore SHA-256", state.selfCertFingerprint))
                        Toast.makeText(context, "Signing SHA-256 copied", Toast.LENGTH_SHORT).show()
                    },
                    border = BorderStroke(1.dp, CardBorder),
                ) {
                    Icon(Icons.Outlined.ContentCopy, null, tint = TextPrimary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Signing Fingerprint", color = TextPrimary, fontSize = 12.sp)
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "USAGE AUDIT (METADATA ONLY • NO CONTENT LOGGED)",
                    color = AccentCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.1.sp,
                    modifier = Modifier.weight(1f),
                )
                if (state.usageAudit.recentEvents.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { vm.clearUsageAudit() },
                        border = BorderStroke(1.dp, CardBorder),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Clear", color = TextMuted, fontSize = 11.sp)
                    }
                }
                IconButton(onClick = { vm.refreshAll() }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = TextMuted)
                }
            }
        }

        if (state.usageAudit.appSummaries.isEmpty()) {
            item {
                SectionCard {
                    Text(
                        "No AI calls recorded yet. Whenever LocalRecorder, Playground, or any authorized app uses LocalCore, per-app request counts, tokens, and audio duration appear here (prompts & audio are never stored).",
                        color = TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
        } else {
            items(state.usageAudit.appSummaries, key = { "sum_${it.packageName}" }) { sum ->
                UsageSummaryCard(sum)
            }
            item {
                SectionCard {
                    Text("RECENT ACTIVITY (${state.usageAudit.recentEvents.size})", color = AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                    Spacer(Modifier.height(6.dp))
                    state.usageAudit.recentEvents.take(12).forEachIndexed { idx, ev ->
                        if (idx > 0) HorizontalDivider(color = CardBorder, modifier = Modifier.padding(vertical = 5.dp))
                        UsageEventRow(ev)
                    }
                }
            }
        }

        item {
            Text(
                "THIRD-PARTY CERT-PINNED APPS (${state.clientPolicies.size})",
                color = AccentCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        if (state.clientPolicies.isEmpty()) {
            item {
                SectionCard {
                    Text(
                        "No third-party apps have requested access yet. When an external FOSS app binds to com.localcore.action.AI_SERVICE, it appears here with its APK signing certificate SHA-256 for approval.",
                        color = TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
        } else {
            items(state.clientPolicies, key = { it.packageName }) { policy ->
                ClientPolicyCard(
                    policy = policy,
                    onApprove = { vm.approveClientApp(policy.packageName) },
                    onToggleCap = { cap -> vm.toggleClientCapability(policy.packageName, cap) },
                    onRemove = { vm.removeClientApp(policy.packageName) },
                )
            }
        }
    }
}

@Composable
private fun UsageSummaryCard(sum: AppUsageSummary) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(sum.appLabel, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(sum.packageName, color = TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            BadgePill(
                label = sum.trustTier,
                color = when (sum.trustTier) {
                    "SUITE" -> AccentEmerald
                    "CERT_PINNED" -> AccentCyan
                    else -> AccentAmber
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        val breakdown = buildList {
            if (sum.textRequests > 0) add("Text: ${sum.textRequests}")
            if (sum.speechRequests > 0) add("Speech: ${sum.speechRequests}")
            if (sum.visionRequests > 0) add("Vision: ${sum.visionRequests}")
            if (sum.embedRequests > 0) add("Embed: ${sum.embedRequests}")
        }.joinToString(" • ")
        Text(
            "${sum.totalRequests} calls ($breakdown)",
            color = TextPrimary,
            fontSize = 12.sp,
        )
        Text(
            buildString {
                if (sum.totalTokens > 0) append("${sum.totalTokens} tok • ")
                if (sum.totalAudioMs > 0) append("${"%.1f".format(sum.totalAudioMs / 1000.0)}s audio • ")
                append("${"%.1f".format(sum.totalComputeMs / 1000.0)}s compute")
            },
            color = TextMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun UsageEventRow(ev: UsageEvent) {
    val timeStr = remember(ev.timestampMs) {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ev.timestampMs))
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            "$timeStr • ${ev.appLabel} (${ev.task})",
            color = TextPrimary,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f),
        )
        val detail = when {
            ev.tokensGenerated > 0 -> "${ev.tokensGenerated} tok / ${ev.computeMs}ms"
            ev.audioMs > 0 -> "${"%.1f".format(ev.audioMs / 1000.0)}s / ${ev.computeMs}ms"
            ev.itemCount > 0 -> "${ev.itemCount} items / ${ev.computeMs}ms"
            else -> "${ev.computeMs}ms"
        }
        Text(detail, color = AccentCyan, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun ClientPolicyCard(
    policy: ClientAppPolicy,
    onApprove: () -> Unit,
    onToggleCap: (Capability) -> Unit,
    onRemove: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(policy.label, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(policy.packageName, color = TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            BadgePill(
                label = if (policy.approved) "PINNED" else "PENDING",
                color = if (policy.approved) AccentEmerald else AccentAmber,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Cert SHA-256: ${policy.certSha256.take(24)}…",
            color = TextMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.height(8.dp))
        if (!policy.approved) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                ) {
                    Text("Approve & Pin Cert", fontSize = 12.sp)
                }
                OutlinedButton(onClick = onRemove, border = BorderStroke(1.dp, AccentCoral)) {
                    Text("Deny", color = AccentCoral, fontSize = 12.sp)
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                Capability.entries.forEach { cap ->
                    val enabled = cap in policy.allowedCapabilities
                    FilterChip(
                        selected = enabled,
                        onClick = { onToggleCap(cap) },
                        label = { Text(cap.wireName, fontSize = 11.sp) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = onRemove, border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.5f))) {
                Text("Revoke Access", color = AccentCoral, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun EngineTab(state: LocalCoreUiState, vm: LocalCoreViewModel) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionCard {
                Text("ISOLATED :ENGINE TELEMETRY", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(8.dp))
                MetricRow("Service Status", if (state.telemetry.connected) "Bound (:engine alive)" else "Idle / Disconnected")
                MetricRow("Compute Backend", state.telemetry.cpuBackend)
                if (state.telemetry.kleidiaiStatus.isNotEmpty()) {
                    MetricRow("KleidiAI Kernels", state.telemetry.kleidiaiStatus)
                }
                if (state.telemetry.pinnedCores.isNotEmpty()) {
                    MetricRow("Pinned Cores", state.telemetry.pinnedCores)
                }
                MetricRow("Process Memory (RSS)", "${state.telemetry.rssMb} MB")
                MetricRow("CPU Cores", "${state.telemetry.cores}")
                MetricRow("ARMv9 ISA", state.telemetry.isa.joinToString(", ").ifEmpty { "Detecting…" })
                MetricRow(
                    "Resident Runtimes",
                    buildList {
                        if (state.telemetry.llmLoaded) add("LLM")
                        if (state.telemetry.visionLoaded) add("Vision")
                        if (state.telemetry.embedLoaded) add("Embed")
                        if (state.telemetry.asrLoaded) add("ASR")
                        if (state.telemetry.vadLoaded) add("VAD")
                    }.joinToString(", ").ifEmpty { "None (0 MB model RAM)" },
                )
            }
        }

        item {
            SectionCard {
                Text("RUNTIME PARAMETERS", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(10.dp))

                Text("CPU Threads: ${state.settings.threads}", color = TextPrimary, fontSize = 13.sp)
                Slider(
                    value = state.settings.threads.toFloat(),
                    onValueChange = { v -> vm.updateSettings { it.copy(threads = v.roundToInt().coerceIn(1, 7)) } },
                    valueRange = 1f..7f,
                    steps = 5,
                )

                Spacer(Modifier.height(8.dp))
                Text("Context Length (Gemini Nano baseline = 4096)", color = TextPrimary, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2048, 4096, 8192).forEach { ctx ->
                        FilterChip(
                            selected = state.settings.contextLength == ctx,
                            onClick = { vm.updateSettings { it.copy(contextLength = ctx) } },
                            label = { Text("$ctx", fontSize = 12.sp) },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Pin to Fastest Big Cores", color = TextPrimary, fontSize = 13.sp)
                        Text("Locks worker threads to highest-MHz Prime + Performance cores (avoids efficiency core stalls)", color = TextMuted, fontSize = 11.sp)
                    }
                    Switch(
                        checked = state.settings.pinBigCores,
                        onCheckedChange = { on -> vm.updateSettings { it.copy(pinBigCores = on) } },
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Q8_0 Quantized KV Cache", color = TextPrimary, fontSize = 13.sp)
                        Text("Halves KV cache RAM usage with negligible quality loss", color = TextMuted, fontSize = 11.sp)
                    }
                    Switch(
                        checked = state.settings.quantizedKvCache,
                        onCheckedChange = { on -> vm.updateSettings { it.copy(quantizedKvCache = on) } },
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text("Auto-Unload Idle Timeout", color = TextPrimary, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(60 to "1 min", 120 to "2 min", 300 to "5 min", 0 to "Never").forEach { (sec, label) ->
                        FilterChip(
                            selected = state.settings.idleUnloadSeconds == sec,
                            onClick = { vm.updateSettings { it.copy(idleUnloadSeconds = sec) } },
                            label = { Text(label, fontSize = 11.sp) },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("RAM Budget Guard (Auto-Evict Idle Runtimes)", color = TextPrimary, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(3072 to "3 GB", 4096 to "4 GB", 6144 to "6 GB", 0 to "Unlimited").forEach { (mb, label) ->
                        FilterChip(
                            selected = state.settings.maxRamBudgetMb == mb,
                            onClick = { vm.updateSettings { it.copy(maxRamBudgetMb = mb) } },
                            label = { Text(label, fontSize = 11.sp) },
                        )
                    }
                }
            }
        }

        item {
            SectionCard {
                Text("SPEED BENCHMARK", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { vm.runBenchmark() },
                    enabled = !state.isBenchmarking,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                ) {
                    Icon(Icons.Outlined.Speed, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.isBenchmarking) "Benchmarking…" else "Run Prefill & Decode Benchmark", fontSize = 12.sp)
                }
                if (state.benchmarkResult.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(state.benchmarkResult, color = TextPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CardSurface,
        border = BorderStroke(1.dp, CardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

@Composable
private fun BadgePill(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = TextMuted, fontSize = 12.sp, modifier = Modifier.weight(0.45f))
        Text(value, color = TextPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f))
    }
}

@Composable
private fun textFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AccentCyan,
    unfocusedBorderColor = CardBorder,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary,
    focusedLabelColor = AccentCyan,
    unfocusedLabelColor = TextMuted,
)

private fun formatTs(ms: Long): String {
    val totalSec = ms / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}
