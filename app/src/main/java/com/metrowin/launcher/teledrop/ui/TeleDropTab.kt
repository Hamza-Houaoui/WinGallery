package com.metrowin.launcher.teledrop.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.WorkInfo
import coil.compose.AsyncImage
import com.metrowin.launcher.teledrop.data.prefs.BackupInterval
import com.metrowin.launcher.teledrop.utils.TeleDropPermissions
import com.metrowin.launcher.teledrop.worker.formatDuration
import com.metrowin.launcher.teledrop.worker.formatFileSize
import com.metrowin.launcher.teledrop.worker.formatSpeed
import com.metrowin.launcher.ui.anim.metroPress
import com.metrowin.launcher.ui.components.ButtonRole
import com.metrowin.launcher.ui.components.MetroButton
import com.metrowin.launcher.ui.components.MetroProgressBar
import com.metrowin.launcher.ui.components.MetroText
import com.metrowin.launcher.ui.components.MetroTextField
import com.metrowin.launcher.ui.components.MetroToggle
import com.metrowin.launcher.ui.components.SettingLabel
import com.metrowin.launcher.ui.mini.MiniFrame
import com.metrowin.launcher.ui.theme.Danger
import com.metrowin.launcher.ui.theme.LocalAccent
import com.metrowin.launcher.ui.theme.LocalMetroColors

private val SIDE = 24.dp

@Composable
fun TeleDropTabContent(
    vm: TeleDropViewModel,
    onManageFolders: () -> Unit,
    onBackupSettings: () -> Unit,
) {
    val configured by vm.isConfigured.collectAsState()
    if (!configured) {
        TeleDropSetup(vm)
    } else {
        TeleDropDashboard(vm, onManageFolders, onBackupSettings)
    }
}

@Composable
private fun TeleDropSetup(vm: TeleDropViewModel) {
    val state by vm.setupState.collectAsState()
    val colors = LocalMetroColors.current
    val accent = LocalAccent.current
    val uriHandler = LocalUriHandler.current
    var showGuide by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = SIDE, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MetroText("Sync your photos & videos to Telegram", size = 18.sp, color = colors.subtle)

        MetroText(
            if (showGuide) "hide bot setup guide" else "how to create a bot?",
            size = 16.sp,
            weight = FontWeight.SemiBold,
            color = accent,
            modifier = Modifier.metroPress(onClick = { showGuide = !showGuide }).padding(vertical = 4.dp),
        )

        if (showGuide) {
            Column(
                Modifier.fillMaxWidth().background(colors.surface).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MetroText("1. Open @BotFather on Telegram", size = 15.sp, color = accent, modifier = Modifier.metroPress(onClick = { uriHandler.openUri("https://t.me/BotFather") }))
                MetroText("2. Send /newbot and copy the HTTP API Token.", size = 15.sp, color = colors.subtle)
                MetroText("3. Send /start to your new bot, then tap Find Me.", size = 15.sp, color = colors.subtle)
            }
        }

        SettingLabel("bot token")
        MetroTextField(state.botToken, vm::onTokenChanged, "123456:ABC-DEF...")
        if (!state.botUsername.isNullOrBlank()) {
            MetroButton("open @${state.botUsername}", onClick = { uriHandler.openUri("https://t.me/${state.botUsername}") })
        }

        SettingLabel("chat id")
        MetroTextField(state.chatId, vm::onChatIdChanged, "-100123456789")
        MetroButton("find me", onClick = vm::autoDetectChatId)

        state.infoMessage?.let { MetroText(it, size = 15.sp, color = accent) }
        state.error?.let { MetroText(it, size = 15.sp, color = Danger) }

        if (state.isLoading) {
            MetroProgressBar(Modifier.padding(vertical = 12.dp))
        } else {
            MetroButton("connect", role = ButtonRole.Primary, onClick = vm::verifyAndSave)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TeleDropDashboard(
    vm: TeleDropViewModel,
    onManageFolders: () -> Unit,
    onBackupSettings: () -> Unit,
) {
    val workInfos by vm.workStatus.collectAsState(initial = emptyList())
    val botUsername by vm.botUsernameFlow.collectAsState()
    val colors = LocalMetroColors.current
    val accent = LocalAccent.current
    val uriHandler = LocalUriHandler.current
    val interval by vm.backupInterval.collectAsState()

    LaunchedEffect(interval) {
        if (interval == BackupInterval.WHEN_ADDED) vm.enableAutoSync()
    }

    val isSyncing = workInfos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    val lastWork = workInfos.find { it.state == WorkInfo.State.RUNNING } ?: workInfos.firstOrNull()
    val isSuccess = lastWork?.state == WorkInfo.State.SUCCEEDED

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = SIDE, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().background(colors.surface).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isSyncing) {
                val p = lastWork?.progress
                val current = p?.getInt("current", 0) ?: 0
                val total = p?.getInt("total", 0) ?: 0
                val filename = p?.getString("filename")
                val uri = p?.getString("uri")
                val percent = p?.getInt("uploadPercent", 0) ?: 0
                val uploadedBytes = p?.getLong("uploadedBytes", 0L) ?: 0L
                val totalBytes = p?.getLong("totalBytes", 0L) ?: 0L
                val speed = p?.getLong("uploadSpeedBps", 0L) ?: 0L
                val eta = p?.getLong("etaSeconds", 0L) ?: 0L

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (uri != null) {
                        AsyncImage(
                            model = uri,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp).background(colors.inactive),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        MetroText(if (total > 0) "uploading $current of $total" else "syncing...", size = 20.sp, color = accent)
                        if (filename != null) MetroText(filename, size = 14.sp, color = colors.subtle, maxLines = 1)
                    }
                    if (percent > 0) MetroText("$percent%", size = 22.sp, weight = FontWeight.SemiBold, tabular = true)
                }

                val progressFraction = if (totalBytes > 0) uploadedBytes.toFloat() / totalBytes.toFloat() else null
                MetroProgressBar(progress = progressFraction)

                if (totalBytes > 0 || speed > 0) {
                    val details = buildString {
                        if (totalBytes > 0) append("${formatFileSize(uploadedBytes)} / ${formatFileSize(totalBytes)}")
                        if (speed > 0) {
                            if (isNotEmpty()) append(" · ")
                            append(formatSpeed(speed))
                        }
                        if (eta > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("${formatDuration(eta)} left")
                        }
                    }
                    MetroText(details, size = 14.sp, color = colors.subtle)
                }
            } else {
                MetroText(if (isSuccess) "last sync completed" else "ready to sync", size = 22.sp, color = if (isSuccess) accent else colors.foreground)
                MetroText("Tap sync now to upload new photos and videos from selected folders.", size = 15.sp, color = colors.subtle)
            }
        }

        if (!isSyncing) {
            MetroButton("sync now", role = ButtonRole.Primary, onClick = vm::triggerSync)
        }
        MetroButton("manage folders", onClick = onManageFolders)
        MetroButton("backup settings", onClick = onBackupSettings)
        if (!botUsername.isNullOrBlank()) {
            MetroButton("open @$botUsername", onClick = { uriHandler.openUri("https://t.me/$botUsername") })
        }
        MetroButton("disconnect bot", role = ButtonRole.Danger, onClick = vm::disconnect)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun TeleDropFoldersOverlay(
    vm: TeleDropViewModel,
    onRequestPermissions: () -> Unit,
    onPickFolder: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasPerms = remember { mutableStateOf(TeleDropPermissions.hasMediaPermissions(context)) }
    val folders by vm.folders.collectAsState()
    val loading by vm.foldersLoading.collectAsState()

    LaunchedEffect(Unit) {
        hasPerms.value = TeleDropPermissions.hasMediaPermissions(context)
        if (hasPerms.value) vm.loadFolders()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val now = TeleDropPermissions.hasMediaPermissions(context)
                if (now && !hasPerms.value) vm.loadFolders()
                hasPerms.value = now
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    MiniFrame {
        MetroText("folders", size = 36.sp, modifier = Modifier.padding(start = SIDE, top = 8.dp, bottom = 8.dp))
        when {
            !hasPerms.value -> {
                Column(Modifier.weight(1f).padding(horizontal = SIDE), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetroText("Allow photo & video access to scan folders for Telegram backup.", size = 18.sp, color = LocalMetroColors.current.subtle)
                    MetroButton("allow access", role = ButtonRole.Primary, onClick = {
                        onRequestPermissions()
                        hasPerms.value = TeleDropPermissions.hasMediaPermissions(context)
                        if (hasPerms.value) vm.loadFolders()
                    })
                }
            }
            loading -> {
                Column(Modifier.weight(1f).padding(horizontal = SIDE), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetroProgressBar()
                    MetroText("Scanning folders...", size = 16.sp, color = LocalMetroColors.current.subtle)
                }
            }
            else -> {
                LazyColumn(Modifier.weight(1f).padding(horizontal = SIDE), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(folders, key = { it.path }) { folder ->
                        MetroToggle(
                            label = folder.name,
                            checked = folder.isAutoSync,
                            onChange = { vm.toggleFolderSync(folder, it) },
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(SIDE), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (hasPerms.value) MetroButton("add folder", Modifier.weight(1f), onClick = onPickFolder)
            MetroButton("done", Modifier.weight(1f), role = ButtonRole.Primary, onClick = onClose)
        }
    }
}

@Composable
fun TeleDropSettingsOverlay(
    vm: TeleDropViewModel,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val interval by vm.backupInterval.collectAsState()
    val wifiOnly by vm.wifiOnly.collectAsState()
    val colors = LocalMetroColors.current
    val accent = LocalAccent.current

    MiniFrame {
        MetroText("backup settings", size = 36.sp, modifier = Modifier.padding(start = SIDE, top = 8.dp, bottom = 8.dp))
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = SIDE),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetroToggle("wifi only", wifiOnly, vm::setWifiOnly)
            Spacer(Modifier.height(8.dp))
            SettingLabel("backup schedule")
            BackupInterval.entries.forEach { option ->
                val selected = interval == option
                Box(
                    Modifier
                        .fillMaxWidth()
                        .border(2.dp, if (selected) accent else colors.inactive)
                        .background(if (selected) accent else colors.surface)
                        .metroPress(onClick = { vm.setBackupInterval(option) })
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    MetroText(option.displayName, size = 18.sp, color = if (selected) androidx.compose.ui.graphics.Color.White else colors.foreground)
                }
            }
        }
        MetroButton("done", Modifier.padding(SIDE), role = ButtonRole.Primary, onClick = onClose)
    }
}
