package id.omphub

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

@Composable
fun SetupScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by Controller.setupStatus.collectAsStateWithLifecycle()
    val busy by Controller.setupBusy.collectAsStateWithLifecycle()
    val log by Controller.setupLog.lines.collectAsStateWithLifecycle()
    val game by Controller.gameState.collectAsStateWithLifecycle()
    var sampVer by remember { mutableStateOf(Prefs.sampVersion) }
    var openMpUrl by remember { mutableStateOf(Prefs.urlOpenMp) }
    var sampUrl by remember { mutableStateOf(Prefs.urlSamp) }
    var sampDlUrl by remember { mutableStateOf(Prefs.urlSampDl) }
    var lacUrl by remember { mutableStateOf(Prefs.urlLac) }
    var backups by remember { mutableStateOf(Controller.listBackups()) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { Controller.refreshStatus() }
    LaunchedEffect(busy, refreshTick) { Controller.refreshStatus(); backups = Controller.listBackups() }

    val isSamp = st.engine == ServerType.SAMP
    val isLac = st.engine == ServerType.LAC
    val serverName = when {
        isSamp -> "SA-MP ${sampVer.label}"
        isLac -> "LAC"
        else -> "open.mp"
    }
    val installedVersion = remember(st, sampVer, busy) {
        if (isSamp) SampInstaller.installedVersion() else null
    }
    val installed = st.serverInstalled
    val readyToInstall =
        if (isLac) st.binaries && st.lacQemu && !busy && game == RunState.STOPPED
        else st.binaries && st.gameRootfs && !busy && game == RunState.STOPPED

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Setup", style = MaterialTheme.typography.headlineMedium)
            Text("Atur mesin server dan URL unduhan open.mp, SA-MP, atau LAC.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("SETUP MESIN SERVER", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    ServerType.entries.forEach { type ->
                        val selected = st.engine == type
                        if (selected) {
                            Button(
                                onClick = { Prefs.serverType = type; Controller.refreshStatus() },
                                enabled = game == RunState.STOPPED,
                                modifier = Modifier.weight(1f),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(type.label, maxLines = 1, softWrap = false)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { Prefs.serverType = type; Controller.refreshStatus() },
                                enabled = game == RunState.STOPPED,
                                modifier = Modifier.weight(1f),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(type.label, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
                if (isSamp) {
                    Text("Versi SA-MP", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SampVersion.entries.forEach { version ->
                            if (sampVer == version) {
                                Button(onClick = { sampVer = version; Prefs.sampVersion = version }, enabled = game == RunState.STOPPED) { Text(version.label) }
                            } else {
                                OutlinedButton(onClick = { sampVer = version; Prefs.sampVersion = version }, enabled = game == RunState.STOPPED) { Text(version.label) }
                            }
                        }
                    }
                }
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("STATUS INSTALASI", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            when {
                                !st.binaries -> "Komponen runtime belum tersedia di APK"
                                isLac && !st.lacQemu -> "Runtime LAC (qemu x86_64) tidak ada di APK. LAC hanya untuk APK arm64"
                                !isLac && !st.gameRootfs -> "Sistem dasar server belum disiapkan"
                                isSamp && installedVersion == null -> "SA-MP belum diunduh"
                                isSamp && installedVersion != sampVer -> "Terpasang SA-MP ${installedVersion?.label}; versi pilihan berbeda"
                                installed -> "$serverName siap digunakan"
                                else -> "$serverName belum diunduh"
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Button(
                    onClick = { Controller.installServer() },
                    enabled = readyToInstall,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    androidx.compose.material3.Icon(Icons.Default.CloudDownload, contentDescription = null)
                    Spacer(Modifier.padding(start = 4.dp))
                    Text(if (installed) "Update $serverName" else "Unduh $serverName")
                }
                if (isLac) {
                    Text(
                        "LAC: akses admin melalui chat in-game dengan mengetik /<admin code> (path files > .config/unity3d/MA/LAC/ServerConfig.txt).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (game != RunState.STOPPED) {
                    Text("Hentikan server sebelum mengganti atau memperbarui mesin server.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (!st.binaries || (!isLac && !st.gameRootfs)) {
                    Text("Runtime dan sistem dasar disiapkan otomatis saat pertama kali aplikasi dijalankan. Pastikan proses persiapan awal sudah selesai.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Aktivitas unduhan", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { copyText(ctx, "Log unduhan", log.joinToString("\n")) }, enabled = log.isNotEmpty()) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Salin log")
                    }
                    OutlinedButton(onClick = { Controller.setupLog.clear() }, enabled = !busy) {
                        androidx.compose.material3.Icon(Icons.Default.Refresh, contentDescription = null)
                        Text(" Bersihkan")
                    }
                }
                if (busy) {
                    
                    val pct = log.lastOrNull()?.let { Regex("""unduh\s+(\d+)%""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                    val label = if (pct != null) "Mengunduh…" else (log.lastOrNull { it.isNotBlank() }?.trim() ?: "Menyiapkan server…")
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                label,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (pct != null) Text("$pct%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        val barMod = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                        if (pct != null) LinearProgressIndicator(progress = { pct / 100f }, modifier = barMod)
                        else LinearProgressIndicator(modifier = barMod)
                    }
                }
                if (log.isEmpty()) {
                    Text("Belum ada aktivitas. Pilih mesin server lalu tekan Unduh.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LogView(log, Modifier.fillMaxWidth().height(230.dp))
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Backup", style = MaterialTheme.typography.titleMedium)
                Text("Simpan salinan folder server dan database agar bisa dipulihkan kapan saja.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            runCatching { Controller.createBackup() }
                                .onSuccess { toast(ctx, "Backup berhasil: ${it.name}") }
                                .onFailure { toast(ctx, "Backup gagal: ${it.message}") }
                            refreshTick++
                        }
                    },
                    enabled = !busy
                ) { Text("Buat backup sekarang") }
                if (backups.isEmpty()) Text("Belum ada backup.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                backups.forEach { file ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(file.name, style = MaterialTheme.typography.bodyMedium)
                            Text(humanSize(file.length()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    runCatching { Controller.restoreBackup(file) }
                                        .onSuccess { toast(ctx, it) }
                                        .onFailure { toast(ctx, "Restore gagal: ${it.message}") }
                                    refreshTick++
                                }
                            },
                            enabled = game == RunState.STOPPED && !busy
                        ) { Text("Restore") }
                        IconButton(onClick = { file.delete(); refreshTick++ }) {
                            Icon(Icons.Default.Delete, contentDescription = "Hapus backup")
                        }
                    }
                }
                Text("Lokasi: ${Env.backupDir.absolutePath}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("URL unduhan", style = MaterialTheme.typography.titleMedium)
                Text("Masukkan direct URL arsip untuk mesin open.mp, SA-MP, dan LAC saja.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = openMpUrl,
                    onValueChange = { openMpUrl = it; Prefs.urlOpenMp = it.trim() },
                    label = { Text("open.mp Linux x86 (.tar.gz)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sampUrl,
                    onValueChange = { sampUrl = it; Prefs.urlSamp = it.trim() },
                    label = { Text("SA-MP 0.3.7 R2 Linux (.tar.gz)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sampDlUrl,
                    onValueChange = { sampDlUrl = it; Prefs.urlSampDl = it.trim() },
                    label = { Text("SA-MP 0.3DL R1 Linux (.tar.gz)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lacUrl,
                    onValueChange = { lacUrl = it; Prefs.urlLac = it.trim() },
                    label = { Text("LAC Linux x86_64 (.zip)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = {
                    openMpUrl = Prefs.DEF_OPENMP
                    sampUrl = Prefs.DEF_SAMP
                    sampDlUrl = Prefs.DEF_SAMP_DL
                    lacUrl = Prefs.DEF_LAC
                    Prefs.urlLac = lacUrl
                    Prefs.urlOpenMp = openMpUrl
                    Prefs.urlSamp = sampUrl
                    Prefs.urlSampDl = sampDlUrl
                }) { Text("Reset URL ke default") }
            }
        }

    }
}
