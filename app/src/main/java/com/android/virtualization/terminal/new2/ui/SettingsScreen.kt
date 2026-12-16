/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.virtualization.terminal.new2.ui

import android.content.Intent
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.platform.LocalUriHandler
import com.android.virtualization.terminal.BuildConfig
import androidx.compose.material.icons.filled.Science
import android.icu.number.NumberFormatter
import android.icu.number.NumberRangeFormatter
import android.icu.number.Precision
import android.icu.text.MeasureFormat
import android.icu.util.MeasureUnit
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DisplaySettings
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Share
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import com.android.virtualization.terminal.ForwardRules
import com.android.virtualization.terminal.new2.core.SettingsBackup
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.android.virtualization.terminal.ForwarderHost
import com.android.virtualization.terminal.AppStrings
import com.android.virtualization.terminal.GraphicsManager
import com.android.virtualization.terminal.R
import com.android.virtualization.terminal.new2.core.OpenPort
import com.android.virtualization.terminal.new2.core.VmController
import com.android.virtualization.terminal.new2.ui.main.DisplayResolution
import com.android.virtualization.terminal.new2.ui.main.MainViewModel
import com.android.virtualization.terminal.new2.ui.main.SettingsViewModel
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

enum class SettingsDestination(val title: Int, val icon: ImageVector) {
    VirtualMachines(R.string.plus_virtual_machines, Icons.Default.Memory),
    PortControl(R.string.settings_port_title, Icons.Default.Security),
    Advanced(R.string.settings_advanced_title, Icons.Default.Tune),
    Recovery(R.string.settings_recovery_title, Icons.Default.Restore),
}

enum class KeepAwakeDuration(val minutes: Int, val stringRes: Int) {
    OFF(0, R.string.settings_keep_awake_off),
    ONE_MINUTE(1, R.string.settings_keep_awake_1m),
    FIVE_MINUTES(5, R.string.settings_keep_awake_5m),
    TEN_MINUTES(10, R.string.settings_keep_awake_10m),
    THIRTY_MINUTES(30, R.string.settings_keep_awake_30m),
    ONE_HOUR(60, R.string.settings_keep_awake_1h),
    TWO_HOURS(120, R.string.settings_keep_awake_2h),
    SIX_HOURS(360, R.string.settings_keep_awake_6h),
    ONE_DAY(1440, R.string.settings_keep_awake_1d);

    companion object {
        fun fromMinutes(minutes: Int): KeepAwakeDuration {
            return entries.find { it.minutes == minutes } ?: OFF
        }
    }
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, embedded: Boolean = false, viewModel: MainViewModel = viewModel()) {
    val navigator = rememberListDetailPaneScaffoldNavigator<SettingsDestination>()
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val isMobileMode = configuration.screenWidthDp < 600
    val settingsRequest by viewModel.settingsRequest.collectAsStateWithLifecycle()
    val settingsViewModel: SettingsViewModel = viewModel()

    val selectedProfile by com.android.virtualization.terminal.new2.core.VmProfiles.selected.collectAsStateWithLifecycle()
    val destinations = remember(selectedProfile) {
        SettingsDestination.entries.filter {
            (selectedProfile.isDefault || it != SettingsDestination.Recovery)
        }
    }

    LaunchedEffect(settingsRequest, isMobileMode) {
        if (settingsRequest != null) {
            val destination = settingsRequest!!
            navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, destination)
            if (destination == SettingsDestination.Advanced) {
                settingsViewModel.setShowKeepAwakeDialog(true)
            }
            viewModel.clearSettingsRequest()
        } else if (!isMobileMode && navigator.currentDestination == null) {
            destinations.firstOrNull()?.let {
                navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, it)
            }
        }
    }

    BackHandler {
        if (navigator.canNavigateBack()) {
            scope.launch { navigator.navigateBack() }
        } else {
            onBack()
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        NavigableListDetailPaneScaffold(
            navigator = navigator,
            listPane = {
                AnimatedPane {
                    SettingsListPane(
                        destinations = destinations,
                        onItemClick = { item ->
                            scope.launch {
                                navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, item)
                            }
                        },
                        embedded = embedded,
                        selectedItem =
                            navigator.currentDestination?.contentKey as? SettingsDestination,
                        onBack = onBack,
                    )
                }
            },
            detailPane = {
                AnimatedPane {
                    val destination =
                        (navigator.currentDestination?.contentKey as? SettingsDestination)
                            ?: if (!isMobileMode) destinations.firstOrNull() else null
                    if (destination != null) {
                        SettingsDetailPane(
                            destination = destination,
                            isMobileMode = isMobileMode,
                            embedded = embedded,
                            onBack = { scope.launch { navigator.navigateBack() } },
                            onCloseSettings = onBack,
                        )
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsListPane(
    destinations: List<SettingsDestination>, onItemClick: (SettingsDestination) -> Unit,
    selectedItem: SettingsDestination?, onBack: () -> Unit, embedded: Boolean = false,
) {
    val uriHandler = LocalUriHandler.current
    Scaffold(contentWindowInsets = if (embedded) androidx.compose.foundation.layout.WindowInsets(0,0,0,0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets, topBar = {
        if (!embedded) TopAppBar(title = { Text(stringResource(R.string.settings_title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_btn_back_desc)) } })
    }) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (embedded) item { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)) }
            item {
                Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column {
                        destinations.forEachIndexed { index, item ->
                            ListItem(headlineContent = { Text(stringResource(item.title)) },
                                leadingContent = { Icon(item.icon, null) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                                modifier = Modifier.clickable { onItemClick(item) },
                                colors = ListItemDefaults.colors(containerColor = if (selectedItem == item) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent))
                            if (index < destinations.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                        }
                    }
                }
            }
            item {
                Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    ListItem(headlineContent = { Text(stringResource(R.string.plus_about)) },
                        leadingContent = { Icon(Icons.Default.Info, null) },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.clickable { uriHandler.openUri("https://github.com/KawaiiHachimi/TerminalAppPlus") })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDetailPane(
    destination: SettingsDestination,
    isMobileMode: Boolean,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    embedded: Boolean = false,
) {
    Scaffold(
        contentWindowInsets = if (embedded) androidx.compose.foundation.layout.WindowInsets(0,0,0,0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
        topBar = {
            TopAppBar(
                windowInsets = if (embedded) androidx.compose.foundation.layout.WindowInsets(0,0,0,0) else TopAppBarDefaults.windowInsets,
                title = { Text(stringResource(destination.title)) },
                navigationIcon = {
                    if (isMobileMode) {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.settings_btn_back_desc),
                            )
                        }
                    }
                },
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (destination) {
                SettingsDestination.PortControl -> PortControlPage()
                SettingsDestination.Advanced -> AdvancedPage()
                SettingsDestination.VirtualMachines -> VmManagementPage()
                SettingsDestination.Recovery -> RecoveryPage()
            }
        }
    }
}

@Composable
fun AdvancedPage(
    settingsViewModel: SettingsViewModel = viewModel(),
) {
    val displayResolution by settingsViewModel.displayResolution.collectAsStateWithLifecycle()
    var showResolutionDialog by remember { mutableStateOf(false) }
    val touchpadSpeed by settingsViewModel.touchpadSpeed.collectAsStateWithLifecycle()
    var showTouchpadSpeedDialog by remember { mutableStateOf(false) }
    val keepAwakeMinutes by settingsViewModel.keepAwakeMinutes.collectAsStateWithLifecycle()
    val showKeepAwakeDialog by settingsViewModel.showKeepAwakeDialog.collectAsStateWithLifecycle()
    if (showKeepAwakeDialog) KeepAwakeDialog(keepAwakeMinutes,
        { settingsViewModel.setShowKeepAwakeDialog(false) },
        { settingsViewModel.setKeepAwakeMinutes(it); settingsViewModel.setShowKeepAwakeDialog(false) })
    if (showResolutionDialog) DisplayResolutionDialog(displayResolution,
        { showResolutionDialog = false }, { settingsViewModel.setDisplayResolution(it); showResolutionDialog = false })
    if (showTouchpadSpeedDialog) TouchpadSpeedDialog(touchpadSpeed,
        { showTouchpadSpeedDialog = false },
        { settingsViewModel.setTouchpadSpeed(it); showTouchpadSpeedDialog = false })
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var backupMessage by remember { mutableStateOf<String?>(null) }
    var pendingSettingsImport by remember { mutableStateOf<android.net.Uri?>(null) }
    val settingsExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            backupMessage = runCatching {
                SettingsBackup.export(context, uri)
                AppStrings.get(R.string.plus_settings_exported)
            }.getOrElse { it.message ?: AppStrings.get(R.string.plus_operation_failed) }
        }
    }
    val settingsImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingSettingsImport = uri
    }
    pendingSettingsImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingSettingsImport = null },
            title = { Text(stringResource(R.string.plus_import_settings)) },
            text = { Text(stringResource(R.string.plus_import_settings_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingSettingsImport = null
                    scope.launch {
                        backupMessage = runCatching {
                            SettingsBackup.import(context, uri)
                            AppStrings.get(R.string.plus_settings_imported)
                        }.getOrElse { it.message ?: AppStrings.get(R.string.plus_operation_failed) }
                    }
                }) { Text(stringResource(R.string.plus_import_action)) }
            },
            dismissButton = { TextButton(onClick = { pendingSettingsImport = null }) { Text(stringResource(R.string.plus_cancel)) } },
        )
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            ListItem(headlineContent = { Text(stringResource(R.string.settings_display_resolution_title)) },
                supportingContent = { Text(formatDisplayResolution(displayResolution)) },
                leadingContent = { Icon(Icons.Default.DisplaySettings, null) },
                modifier = Modifier.clickable { showResolutionDialog = true })
            HorizontalDivider()
        }
        item {
            ListItem(headlineContent = { Text(stringResource(R.string.plus_touchpad_speed)) },
                supportingContent = { Text(formatTouchpadSpeed(touchpadSpeed)) },
                leadingContent = { Icon(Icons.Default.Speed, null) },
                modifier = Modifier.clickable { showTouchpadSpeedDialog = true })
            HorizontalDivider()
        }
        item {
            ListItem(headlineContent = { Text(stringResource(R.string.settings_keep_awake_title)) },
                supportingContent = { Text(formatKeepAwakeTime(keepAwakeMinutes)) },
                leadingContent = { Icon(Icons.Default.Power, null) },
                modifier = Modifier.clickable { settingsViewModel.setShowKeepAwakeDialog(true) })
            HorizontalDivider()
        }
        item {
            Text(
                text = stringResource(R.string.plus_settings_backup_section),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp),
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.plus_export_settings)) },
                supportingContent = { Text(stringResource(R.string.plus_export_settings_summary)) },
                leadingContent = { Icon(Icons.Default.Share, null) },
                modifier = Modifier.clickable { settingsExportLauncher.launch("terminal-plus-settings.json") },
            )
            HorizontalDivider()
            ListItem(
                headlineContent = { Text(stringResource(R.string.plus_import_settings)) },
                supportingContent = { Text(stringResource(R.string.plus_import_settings_summary)) },
                leadingContent = { Icon(Icons.Default.Restore, null) },
                modifier = Modifier.clickable { settingsImportLauncher.launch(arrayOf("*/*")) },
            )
            HorizontalDivider()
            backupMessage?.let { message ->
                Text(message, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private fun formatTouchpadSpeed(speed: Float): String =
    String.format(Locale.getDefault(), "%.1f×", speed)

@Composable
private fun TouchpadSpeedDialog(speed: Float, onDismiss: () -> Unit, onConfirm: (Float) -> Unit) {
    var value by remember(speed) { mutableFloatStateOf(speed) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plus_touchpad_speed)) },
        text = {
            Column {
                Text(stringResource(R.string.plus_touchpad_speed_description))
                Text(formatTouchpadSpeed(value), modifier = Modifier.padding(top = 16.dp))
                Slider(
                    value = value,
                    onValueChange = { value = (it * 10).roundToInt() / 10f },
                    valueRange = SettingsViewModel.MIN_TOUCHPAD_SPEED..SettingsViewModel.MAX_TOUCHPAD_SPEED,
                    steps = 14,
                )
                TextButton(onClick = { value = 1f }) {
                    Text(stringResource(R.string.plus_touchpad_speed_reset))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
fun MemorySizeDialog(
    currentMemoryMb: Int,
    minMemoryMb: Int,
    maxMemoryMb: Int,
    onDismissRequest: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val minLog = log2(minMemoryMb.toFloat())
    val maxLog = log2(maxMemoryMb.toFloat())

    var textValue by remember { mutableStateOf(currentMemoryMb.toString()) }
    var sliderValue by remember { mutableFloatStateOf(log2(currentMemoryMb.toFloat())) }

    val currentParsedMemory = textValue.toIntOrNull()
    val isError = currentParsedMemory == null || currentParsedMemory !in minMemoryMb..maxMemoryMb

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.settings_advanced_memory_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = textValue,
                    onValueChange = { newValue ->
                        if (newValue.isEmpty() || newValue.all { it.isDigit() }) {
                            textValue = newValue
                            val parsed = newValue.toIntOrNull()
                            if (parsed != null && parsed in minMemoryMb..maxMemoryMb) {
                                sliderValue = log2(parsed.toFloat())
                            }
                        }
                    },
                    label = { Text(formatMemoryUnit(MeasureUnit.MEGABYTE)) },
                    isError = isError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    supportingText = {
                        if (isError) {
                            val range = formatMemoryRange(minMemoryMb, maxMemoryMb)
                            Text(
                                stringResource(R.string.settings_advanced_memory_valid_range, range)
                            )
                        } else {
                            Text(formatMemorySize(currentParsedMemory ?: currentMemoryMb))
                        }
                    },
                )
                Slider(
                    value = sliderValue,
                    onValueChange = {
                        sliderValue = it
                        val memory = 2f.pow(it).roundToInt().coerceIn(minMemoryMb, maxMemoryMb)
                        textValue = memory.toString()
                    },
                    valueRange = minLog..maxLog,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = formatMemorySize(minMemoryMb),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        text = formatMemorySize(maxMemoryMb),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { currentParsedMemory?.let { onConfirm(it) } },
                enabled = !isError,
            ) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private fun formatMemoryUnit(unit: MeasureUnit): String {
    val formatter = MeasureFormat.getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.NARROW)
    return formatter.getUnitDisplayName(unit)
}

private fun formatMemorySize(mib: Int): String {
    if (mib >= 1000) {
        val formatter =
            NumberFormatter.withLocale(Locale.getDefault())
                .unit(MeasureUnit.GIGABYTE)
                .unitWidth(NumberFormatter.UnitWidth.SHORT)
                .precision(Precision.fixedFraction(1))
                .roundingMode(RoundingMode.DOWN)
        return formatter.format(mib.toDouble() / 1000.0).toString()
    } else {
        val formatter =
            NumberFormatter.withLocale(Locale.getDefault())
                .unit(MeasureUnit.MEGABYTE)
                .unitWidth(NumberFormatter.UnitWidth.SHORT)
        return formatter.format(mib).toString()
    }
}

private fun formatMemoryRange(minMib: Int, maxMib: Int): String {
    return NumberRangeFormatter.withLocale(Locale.getDefault())
        .numberFormatterBoth(NumberFormatter.with().unit(MeasureUnit.MEGABYTE))
        .formatRange(minMib, maxMib)
        .toString()
}

@Composable
fun KeepAwakeDialog(currentMinutes: Int, onDismissRequest: () -> Unit, onConfirm: (Int) -> Unit) {
    var selectedOption by remember { mutableStateOf(KeepAwakeDuration.fromMinutes(currentMinutes)) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.settings_keep_awake_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.settings_keep_awake_battery_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                Column(Modifier.selectableGroup()) {
                    KeepAwakeDuration.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .height(48.dp)
                                .selectable(
                                    selected = (option == selectedOption),
                                    onClick = { selectedOption = option },
                                    role = Role.RadioButton,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = (option == selectedOption), onClick = null)
                            Text(
                                text = stringResource(option.stringRes),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedOption.minutes) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
private fun formatKeepAwakeTime(minutes: Int): String {
    val duration = KeepAwakeDuration.fromMinutes(minutes)
    return if (duration == KeepAwakeDuration.OFF && minutes > 0) {
        "$minutes min"
    } else {
        stringResource(duration.stringRes)
    }
}

@Composable
fun DisplayResolutionDialog(
    currentResolution: DisplayResolution,
    onDismissRequest: () -> Unit,
    onConfirm: (DisplayResolution) -> Unit,
) {
    var selectedOption by remember { mutableStateOf(currentResolution) }

    val resolutionToName =
        mapOf(
            DisplayResolution.FULL to stringResource(R.string.settings_display_resolution_full),
            DisplayResolution.HALF to stringResource(R.string.settings_display_resolution_half),
            DisplayResolution.QUARTER to
                stringResource(R.string.settings_display_resolution_quarter),
        )

    val resolutionToHint =
        mapOf(
            DisplayResolution.FULL to
                stringResource(R.string.settings_display_resolution_full_hint),
            DisplayResolution.HALF to
                stringResource(R.string.settings_display_resolution_half_hint),
            DisplayResolution.QUARTER to
                stringResource(R.string.settings_display_resolution_quarter_hint),
        )

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.settings_display_resolution_title)) },
        text = {
            Column(Modifier.selectableGroup()) {
                DisplayResolution.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth()
                            .height(64.dp)
                            .selectable(
                                selected = (option == selectedOption),
                                onClick = { selectedOption = option },
                                role = Role.RadioButton,
                            )
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = (option == selectedOption), onClick = null)
                        Column(modifier = Modifier.padding(start = 16.dp)) {
                            Text(
                                text = resolutionToName[option] ?: "",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = resolutionToHint[option] ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                    if (option == DisplayResolution.HALF)
                                        MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedOption) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
private fun formatDisplayResolution(resolution: DisplayResolution): String {
    return when (resolution) {
        DisplayResolution.FULL -> stringResource(R.string.settings_display_resolution_full)
        DisplayResolution.HALF -> stringResource(R.string.settings_display_resolution_half)
        DisplayResolution.QUARTER -> stringResource(R.string.settings_display_resolution_quarter)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortControlPage() {
    val ports by VmController.ports.collectAsState()
    val bindFailures by ForwarderHost.bindFailures.collectAsState()
    val activity by ForwarderHost.portActivity.collectAsState()
    val lanAccess by VmController.lanAccess.collectAsState()
    val exposeAll by VmController.exposeAll.collectAsState()
    val mappings by VmController.portMappings.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    var showAddMappingDialog by remember { mutableStateOf(false) }
    var showLanWarning by remember { mutableStateOf(false) }
    var shareTarget by remember { mutableStateOf<ShareTarget?>(null) }

    val activePorts = ports.filter { !it.isSaved() }
    val savedPorts = ports.filter { it.isSaved() }

    LaunchedEffect(lanAccess) {
        if (lanAccess && !VmController.isLanWarningAcknowledged()) showLanWarning = true
    }

    if (showLanWarning) {
        val dismiss = {
            showLanWarning = false
            VmController.acknowledgeLanWarning()
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.plus_port_lan_access)) },
            text = { Text(stringResource(R.string.plus_port_lan_warning)) },
            confirmButton = {
                TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }

    if (showAddDialog) {
        AddPortDialog(
            onDismissRequest = { showAddDialog = false },
            onConfirm = { port ->
                VmController.addManualPort(port)
                showAddDialog = false
            },
            ports = ports,
        )
    }

    if (showAddMappingDialog) {
        AddPortMappingDialog(
            onDismissRequest = { showAddMappingDialog = false },
            onAdd = { hostPort, guestPort, udp -> VmController.addPortMapping(hostPort, guestPort, udp) },
        ) { showAddMappingDialog = false }
    }

    shareTarget?.let { target ->
        SharePortDialog(target = target, lanAccess = lanAccess, onDismiss = { shareTarget = null })
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(
                    painter = painterResource(R.drawable.ic_add),
                    contentDescription = stringResource(R.string.settings_port_btn_add),
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            item { PortExposureSection() }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.plus_port_mapping_section),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showAddMappingDialog = true }) {
                        Text(stringResource(R.string.plus_port_mapping_add))
                    }
                }
                Text(
                    text = stringResource(R.string.plus_port_mapping_summary),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
            if (mappings.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.plus_port_mapping_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    )
                }
            } else {
                items(mappings) { mapping ->
                    ListItem(
                        headlineContent = {
                            Text(
                                stringResource(
                                    R.string.plus_port_mapping_row,
                                    mapping.hostPort,
                                    mapping.guestPort,
                                    if (mapping.udp) "UDP" else "TCP",
                                )
                            )
                        },
                        supportingContent = portSupporting(mapping.hostPort, udp = mapping.udp, bindFailures = bindFailures, activity = activity),
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { shareTarget = ShareTarget(mapping.hostPort, mapping.udp) }) {
                                    Icon(Icons.Default.Share, stringResource(R.string.plus_port_share))
                                }
                                IconButton(onClick = { VmController.removePortMapping(mapping.hostPort, mapping.guestPort, mapping.udp) }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close),
                                        contentDescription = stringResource(R.string.plus_port_mapping_remove, mapping.hostPort),
                                    )
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
            }

            if (activePorts.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.settings_port_title_active_ports),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                items(activePorts) { port ->
                    val tooLow = port.port < ForwardRules.MIN_PORT
                    ListItem(
                        headlineContent = { Text("${port.port} (${port.name})") },
                        supportingContent = portSupporting(port.port, udp = false, bindFailures = bindFailures, activity = activity),
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!tooLow) {
                                    IconButton(onClick = { shareTarget = ShareTarget(port.port, false) }) {
                                        Icon(Icons.Default.Share, stringResource(R.string.plus_port_share))
                                    }
                                }
                                Switch(
                                    checked = port.isForwarded,
                                    enabled = !tooLow,
                                    onCheckedChange = { isChecked ->
                                        VmController.enablePortForwarding(port.port, isChecked)
                                    },
                                )
                            }
                        },
                    )
                    HorizontalDivider()
                }
            }

            if (savedPorts.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.settings_port_title_saved_ports),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                items(savedPorts) { port ->
                    ListItem(
                        headlineContent = { Text(port.port.toString()) },
                        supportingContent = portSupporting(port.port, udp = false, bindFailures = bindFailures, activity = activity),
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { shareTarget = ShareTarget(port.port, false) }) {
                                    Icon(Icons.Default.Share, stringResource(R.string.plus_port_share))
                                }
                                // In expose-all a saved port can be excluded; the switch lets users re-enable it.
                                if (exposeAll) {
                                    Switch(
                                        checked = port.isForwarded,
                                        onCheckedChange = { isChecked ->
                                            VmController.enablePortForwarding(port.port, isChecked)
                                        },
                                    )
                                }
                                IconButton(onClick = { VmController.removeSavedPort(port.port) }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close),
                                        contentDescription = stringResource(R.string.settings_port_btn_delete, port.port),
                                    )
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
            }

            if (ports.isEmpty() && mappings.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(stringResource(R.string.settings_port_message_empty))
                    }
                }
            }
        }
    }
}

private data class ShareTarget(val port: Int, val udp: Boolean)

/** Supporting text for a port row: bind failures, low ports and live connection info. */
@Composable
private fun portSupporting(
    hostPort: Int,
    udp: Boolean,
    bindFailures: Map<String, String>,
    activity: Map<Int, com.android.virtualization.terminal.PortActivity>,
): (@Composable () -> Unit)? {
    val failed = bindFailures.containsKey(ForwarderHost.failureKey(udp, hostPort))
    val tooLow = hostPort < ForwardRules.MIN_PORT
    val stat = activity[hostPort]?.takeIf { it.total > 0 }
    if (!failed && !tooLow && stat == null) return null
    return {
        Column {
            if (failed) {
                Text(
                    stringResource(R.string.plus_port_bind_failed, hostPort),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (tooLow && !failed) {
                Text(
                    stringResource(R.string.plus_port_below_1024, ForwardRules.MIN_PORT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (stat != null) {
                Text(
                    stringResource(
                        R.string.plus_port_activity,
                        stat.active,
                        stat.total,
                        stat.recentSources.firstOrNull() ?: "-",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PortExposureSection() {
    val exposeAll by VmController.exposeAll.collectAsState()
    val lanAccess by VmController.lanAccess.collectAsState()
    val context = LocalContext.current

    Column {
        Text(
            text = stringResource(R.string.plus_port_section_exposure),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp),
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.plus_port_expose_all)) },
            supportingContent = { Text(stringResource(R.string.plus_port_expose_all_summary)) },
            trailingContent = {
                Switch(checked = exposeAll, onCheckedChange = { VmController.setExposeAll(it) })
            },
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.plus_port_lan_access)) },
            supportingContent = {
                Text(
                    stringResource(R.string.plus_port_lan_warning),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            trailingContent = {
                Switch(checked = lanAccess, onCheckedChange = { VmController.setLanAccess(it) })
            },
        )
        val permission = "android.permission.ACCESS_LOCAL_NETWORK"
        fun isGranted() = context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        var granted by remember { mutableStateOf(isGranted()) }
        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            granted = ok || isGranted()
            if (!granted) {
                // After a permanent denial the system dialog no longer appears; go to app settings.
                val activity = context as? android.app.Activity
                if (activity == null || !activity.shouldShowRequestPermissionRationale(permission)) {
                    openAppPermissionSettings(context)
                }
            }
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    granted = isGranted()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        if (lanAccess && !granted) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.plus_port_lan_permission_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { permissionLauncher.launch(permission) }) {
                    Text(stringResource(R.string.plus_port_lan_permission_grant))
                }
            }
        }
        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
fun AddPortDialog(onDismissRequest: () -> Unit, onConfirm: (Int) -> Unit, ports: List<OpenPort>) {
    var portToAdd by remember { mutableStateOf("") }
    var portErrorResId by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.settings_port_dlg_title_add)) },
        text = {
            Column {
                OutlinedTextField(
                    value = portToAdd,
                    onValueChange = {
                        portToAdd = it
                        portErrorResId = null
                    },
                    label = { Text(stringResource(R.string.settings_port_dlg_hint_port_number)) },
                    isError = portErrorResId != null,
                    supportingText = portErrorResId?.let { { Text(stringResource(it)) } },
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val port = portToAdd.toIntOrNull()
                    if (port == null) {
                        portErrorResId = R.string.settings_port_dlg_error_invalid_input
                    } else if (port < 1024 || port > 65535) {
                        portErrorResId = R.string.settings_port_dlg_error_invalid_range
                    } else if (ports.any { it.port == port }) {
                        portErrorResId = R.string.settings_port_dlg_error_existing
                    } else {
                        onConfirm(port)
                    }
                }
            ) {
                Text(stringResource(R.string.settings_port_dlg_btn_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.settings_port_dlg_btn_cancel))
            }
        },
    )
}

@Composable
private fun AddPortMappingDialog(
    onDismissRequest: () -> Unit,
    onAdd: (Int, Int, Boolean) -> ForwardRules.MappingError?,
    onSuccess: () -> Unit,
) {
    var hostText by remember { mutableStateOf("") }
    var guestText by remember { mutableStateOf("") }
    var udp by remember { mutableStateOf(false) }
    var errorResId by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.plus_port_mapping_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = hostText,
                    onValueChange = { hostText = it; errorResId = null },
                    label = { Text(stringResource(R.string.plus_port_mapping_host)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = guestText,
                    onValueChange = { guestText = it; errorResId = null },
                    label = { Text(stringResource(R.string.plus_port_mapping_guest)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.plus_port_mapping_protocol), modifier = Modifier.padding(end = 8.dp))
                    FilterChip(selected = !udp, onClick = { udp = false; errorResId = null }, label = { Text("TCP") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = udp, onClick = { udp = true; errorResId = null }, label = { Text("UDP") })
                }
                errorResId?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val host = hostText.toIntOrNull()
                val guest = guestText.toIntOrNull()
                val error = when {
                    host == null -> ForwardRules.MappingError.INVALID_HOST
                    guest == null -> ForwardRules.MappingError.INVALID_GUEST
                    else -> onAdd(host, guest, udp)
                }
                errorResId = when (error) {
                    null -> { onSuccess(); null }
                    ForwardRules.MappingError.INVALID_HOST -> R.string.plus_port_mapping_invalid_host
                    ForwardRules.MappingError.INVALID_GUEST -> R.string.plus_port_mapping_invalid_guest
                    ForwardRules.MappingError.DUPLICATE -> R.string.plus_port_mapping_duplicate
                }
            }) { Text(stringResource(R.string.settings_port_dlg_btn_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(R.string.settings_port_dlg_btn_cancel)) }
        },
    )
}

/** Shows LAN addresses and a scannable QR code for a forwarded port. */
@Composable
private fun SharePortDialog(target: ShareTarget, lanAccess: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val addresses = remember { lanAddresses() }
    val address = addresses.firstOrNull()
    val url = address?.let { if (target.udp) "udp://$it:${target.port}" else "http://$it:${target.port}/" }
    val qr = remember(url) { url?.let { generateQr(it) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plus_port_share_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!lanAccess) {
                    Text(stringResource(R.string.plus_port_share_no_lan), color = MaterialTheme.colorScheme.error)
                }
                if (address == null || url == null) {
                    Text(stringResource(R.string.plus_port_share_no_address), color = MaterialTheme.colorScheme.error)
                } else {
                    if (qr != null) {
                        Image(bitmap = qr, contentDescription = url, modifier = Modifier.size(220.dp))
                    }
                    Text(
                        if (target.udp) stringResource(R.string.plus_port_share_udp_hint, address, target.port)
                        else stringResource(R.string.plus_port_share_url, url)
                    )
                    if (addresses.size > 1) {
                        Text(
                            addresses.joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (url != null) {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("url", url))
                }) { Text(stringResource(R.string.plus_copy)) }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_btn_back_desc)) }
        },
    )
}

/** Opens this app's system settings page, where a permanently denied permission can be re-enabled. */
private fun openAppPermissionSettings(context: Context) {
    val intent = android.content.Intent(
        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        android.net.Uri.fromParts("package", context.packageName, null),
    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
        .distinct()
}.getOrDefault(emptyList())

private fun generateQr(text: String, size: Int = 512): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val matrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[y * size + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}.getOrNull()
