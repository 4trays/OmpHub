package id.omphub

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

private fun looksBinary(f: File): Boolean = runCatching {
    f.inputStream().use { s ->
        val buf = ByteArray(1024)
        val n = s.read(buf)
        (0 until maxOf(n, 0)).any { buf[it] == 0.toByte() }
    }
}.getOrDefault(true)

private fun displayName(ctx: android.content.Context, uri: Uri): String {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) return c.getString(0)
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TipIconButton(
    tip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(tip) } },
        state = rememberTooltipState()
    ) {
        IconButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content)
    }
}

private object FilesNav {
    val cwd = mutableStateOf<File>(Env.serverDir)
    val editing = mutableStateOf<File?>(null)
    val editText = mutableStateOf("")
    val editName = mutableStateOf("")

    val selected = mutableStateOf<Set<String>>(emptySet())
    val clip = mutableStateOf<List<String>>(emptyList())
    val clipCut = mutableStateOf(false)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val busy = mutableStateOf<String?>(null)
    val refresh = mutableIntStateOf(0)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun FilesScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val root = Env.serverDir
    var cwd by FilesNav.cwd
    SideEffect { if (!cwd.isDirectory || !cwd.path.startsWith(root.path)) cwd = root }
    var tick by remember { mutableIntStateOf(0) }
    var editing by FilesNav.editing
    var editText by FilesNav.editText
    var toDelete by remember { mutableStateOf<File?>(null) }
    var newName by remember { mutableStateOf<Boolean?>(null) }
    var nameInput by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<File?>(null) }
    var renameInput by remember { mutableStateOf("") }

    var selected by FilesNav.selected
    var clip by FilesNav.clip
    var clipCut by FilesNav.clipCut
    val jobBusy by FilesNav.busy
    val refreshTick = FilesNav.refresh.intValue
    val selecting = selected.isNotEmpty()
    var deleteSel by remember { mutableStateOf<List<File>?>(null) }
    var zipItems by remember { mutableStateOf<List<File>?>(null) }
    var zipName by remember { mutableStateOf("") }
    var dropHover by remember { mutableStateOf(false) }
    LaunchedEffect(cwd) { selected = emptySet() }
    fun toggleSel(path: String) { selected = if (path in selected) selected - path else selected + path }

    val game by Controller.gameState.collectAsStateWithLifecycle()
    var backupBusy by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var conflictCount by remember { mutableIntStateOf(0) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            backupBusy = "Mengekspor file…"
            runCatching { FileBackup.export(ctx, uri) }
                .onSuccess { toast(ctx, "Export berhasil: $it file") }
                .onFailure { toast(ctx, "Export gagal: ${it.message}") }
            backupBusy = null
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            backupBusy = "Memeriksa ZIP…"
            runCatching { FileBackup.validate(ctx, uri); FileBackup.countConflicts(ctx, uri) }
                .onSuccess { conflictCount = it; pendingImport = uri }
                .onFailure { toast(ctx, "ZIP tidak valid: ${it.message}") }
            backupBusy = null
        }
    }

    val entries = remember(cwd, tick, refreshTick) {
        cwd.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch(Dispatchers.IO) {
            var n = 0
            uris.forEach { uri ->
                val name = displayName(ctx, uri)
                val out = Zips.safeResolve(cwd, name) ?: return@forEach
                ctx.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                n++
            }
            tick++
            toast(ctx, "$n file diunggah")
        }
    }

    val cwdNow by rememberUpdatedState(cwd)
    val dropTarget = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dropHover = true }
            override fun onExited(event: DragAndDropEvent) { dropHover = false }
            override fun onEnded(event: DragAndDropEvent) { dropHover = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dropHover = false
                val ev = event.toAndroidDragEvent()
                val data = ev.clipData ?: return false
                val uris = (0 until data.itemCount).mapNotNull { data.getItemAt(it).uri }
                if (uris.isEmpty()) return false
                val permission = ctx.asActivity()?.requestDragAndDropPermissions(ev)
                val dest = cwdNow
                FilesNav.scope.launch {
                    FilesNav.busy.value = "Menerima ${uris.size} file…"
                    var ok = 0
                    uris.forEach { u -> runCatching { FileOps.copyUriInto(ctx, u, dest) }.onSuccess { if (it != null) ok++ } }
                    permission?.release()
                    FilesNav.busy.value = null
                    FilesNav.refresh.intValue++
                    toast(ctx, "$ok file diterima di ${dest.name}")
                }
                return true
            }
        }
    }

    Column(
        Modifier.fillMaxSize().dragAndDropTarget(
            shouldStartDragAndDrop = { event -> event.mimeTypes().isNotEmpty() },
            target = dropTarget
        )
    ) {
        if (selecting) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TipIconButton(tip = "Batal memilih", onClick = { selected = emptySet() }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.Close, "Batal memilih")
                }
                Text(
                    "${selected.size} dipilih",
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                    style = MaterialTheme.typography.titleSmall
                )
                TipIconButton(
                    tip = "Pilih semua item di folder ini",
                    onClick = { selected = entries.map { it.path }.toSet() },
                    modifier = Modifier.size(40.dp)
                ) { Icon(Icons.Default.SelectAll, "Pilih semua") }
                TipIconButton(
                    tip = "Potong (pindahkan): setelah ini buka folder tujuan lalu tekan Tempel",
                    onClick = {
                        clip = selected.toList(); clipCut = true; selected = emptySet()
                        scope.launch { toast(ctx, "Buka folder tujuan lalu tekan Tempel") }
                    },
                    modifier = Modifier.size(40.dp)
                ) { Icon(Icons.Default.ContentCut, "Potong") }
                TipIconButton(
                    tip = "Salin: setelah ini buka folder tujuan lalu tekan Tempel",
                    onClick = {
                        clip = selected.toList(); clipCut = false; selected = emptySet()
                        scope.launch { toast(ctx, "Buka folder tujuan lalu tekan Tempel") }
                    },
                    modifier = Modifier.size(40.dp)
                ) { Icon(Icons.Default.ContentCopy, "Salin") }
                TipIconButton(
                    tip = "Kompres item terpilih menjadi satu file ZIP",
                    onClick = {
                        val items = selected.map { File(it) }
                        zipName = if (items.size == 1) items[0].nameWithoutExtension else "arsip"
                        zipItems = items
                    },
                    modifier = Modifier.size(40.dp)
                ) { Icon(Icons.Default.Compress, "Kompres ke ZIP") }
                TipIconButton(
                    tip = "Hapus item terpilih secara permanen",
                    onClick = { deleteSel = selected.map { File(it) } },
                    modifier = Modifier.size(40.dp)
                ) { Icon(Icons.Default.Delete, "Hapus") }
            }
        } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TipIconButton(
                tip = "Naik ke folder induk",
                onClick = { cwd.parentFile?.let { cwd = it } },
                enabled = cwd != root,
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.ArrowBack, "Naik") }
            Spacer(Modifier.weight(1f))
            TipIconButton(
                tip = "Impor file: menambahkan file satuan atau hasil kompresi (ZIP, TAR.GZ) dari HP ke folder ini",
                onClick = { picker.launch(arrayOf("*/*")) },
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.FileDownload, "Impor file ke folder ini") }
            TipIconButton(
                tip = "Ekspor file: menyimpan seluruh isi folder server sebagai satu file ZIP ke HP",
                onClick = { exporter.launch(FileBackup.suggestedName()) },
                enabled = backupBusy == null,
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.FileUpload, "Ekspor file (ZIP)") }
            TipIconButton(
                tip = "Tambah folder baru di folder ini",
                onClick = { newName = true; nameInput = "" },
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.Add, "Folder baru") }
            TipIconButton(
                tip = "Tambah file teks baru (kosong) di folder ini",
                onClick = { newName = false; nameInput = "" },
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.Description, "File baru") }
            TipIconButton(
                tip = "Muat ulang daftar file",
                onClick = { tick++ },
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.Refresh, "Muat ulang") }
        }
        }
        Text(
            "/" + cwd.relativeTo(root).path,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall
        )
        if (clip.isNotEmpty() && !selecting) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(if (clipCut) Icons.Default.ContentCut else Icons.Default.ContentCopy, null, Modifier.size(18.dp))
                Text(
                    "${clip.size} item ${if (clipCut) "akan dipindah" else "akan disalin"}",
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = {
                    val items = clip.map { File(it) }
                    val cut = clipCut
                    val dest = cwd
                    clip = emptyList()
                    FilesNav.scope.launch {
                        FilesNav.busy.value = if (cut) "Memindahkan ${items.size} item…" else "Menyalin ${items.size} item…"
                        var ok = 0
                        var fail = 0
                        var lastErr = ""
                        items.forEach { f ->
                            runCatching {
                                check(f.exists()) { "sumber tidak ditemukan" }
                                if (cut) FileOps.moveInto(f, dest) else FileOps.copyInto(f, dest)
                            }.onSuccess { ok++ }.onFailure { fail++; lastErr = it.message ?: "" }
                        }
                        FilesNav.busy.value = null
                        FilesNav.refresh.intValue++
                        toast(ctx, if (fail == 0) "$ok item selesai" else "$ok berhasil, $fail gagal: $lastErr")
                    }
                }) {
                    Icon(Icons.Default.ContentPaste, null, Modifier.size(18.dp))
                    Text(" Tempel")
                }
                TextButton(onClick = { clip = emptyList() }) { Text("Batal") }
            }
        }
        if (dropHover) {
            Text(
                "Lepaskan file di sini untuk menyalin ke /${cwd.relativeTo(root).path}",
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(10.dp),
                style = MaterialTheme.typography.bodySmall
            )
        }
        (jobBusy ?: backupBusy)?.let {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
        HorizontalDivider()

        if (entries.isEmpty()) Text("Folder kosong", Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries.size) { idx ->
                val f = entries[idx]
                val isSel = f.path in selected
                val rowBg = if (isSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent
                Column {
                Row(
                    Modifier.fillMaxWidth().background(rowBg).combinedClickable(onLongClick = { toggleSel(f.path) }, onClick = {
                        if (selecting) {
                            toggleSel(f.path)
                        } else if (f.isDirectory) {
                            cwd = f
                        } else if (f.length() > 512 * 1024 || looksBinary(f)) {
                            scope.launch { toast(ctx, "File biner / terlalu besar untuk diedit") }
                        } else {
                            editText = f.readText()
                            FilesNav.editName.value = f.name
                            editing = f
                        }
                    }).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (selecting) Checkbox(checked = isSel, onCheckedChange = null)
                    else Icon(if (f.isDirectory) Icons.Default.Folder else Icons.Default.Description, null)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (f.isFile) Text(humanSize(f.length()), style = MaterialTheme.typography.bodySmall)
                    }
                    if (!selecting) {
                    val isTar = f.name.endsWith(".tar.gz") || f.name.endsWith(".tgz") ||
                        f.name.endsWith(".tar.xz") || f.name.endsWith(".tar")
                    val isArchive = f.isFile && (f.name.endsWith(".zip") || isTar)
                    if (isArchive) {
                        TipIconButton(tip = "Ekstrak (unzip) arsip ini ke folder saat ini", onClick = {
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    if (isTar) Extractor.extractTar(f, cwd)
                                    else Zips.unzip(f) { Zips.safeResolve(cwd, it) }
                                }
                                    .onSuccess { tick++; toast(ctx, "Di-unzip") }
                                    .onFailure { toast(ctx, "Unzip gagal: ${it.message}") }
                            }
                        }) { Icon(Icons.Default.Archive, "Unzip") }
                    } else {
                        TipIconButton(
                            tip = if (f.isDirectory) "Ganti nama folder ini" else "Ganti nama file ini",
                            onClick = { renameInput = f.name; renaming = f }
                        ) { Icon(Icons.Default.DriveFileRenameOutline, "Ganti nama") }
                    }
                    TipIconButton(tip = "Hapus permanen (folder beserta isinya)", onClick = { toDelete = f }) {
                        Icon(Icons.Default.Delete, "Hapus")
                    }
                    }
                }
                HorizontalDivider()
                }
            }
        }
    }

    BackHandler(enabled = editing != null) { editing = null }
    BackHandler(enabled = editing == null && cwd != root) { cwd.parentFile?.let { cwd = it } }
    BackHandler(enabled = selecting) { selected = emptySet() }

    editing?.let { file ->
        var editName by FilesNav.editName
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().imePadding().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("Nama file") },
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                    IconButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            val newFileName = editName.trim()
                            val err = when {
                                newFileName.isEmpty() || newFileName == "." || newFileName == ".." ||
                                    newFileName.contains('/') || newFileName.contains('\\') -> "Nama file tidak valid"
                                newFileName != file.name && File(file.parentFile, newFileName).exists() ->
                                    "Sudah ada file bernama $newFileName"
                                else -> null
                            }
                            if (err != null) { toast(ctx, err); return@launch }
                            var target = file
                            runCatching {
                                file.writeText(editText)
                                if (newFileName != file.name) {
                                    target = File(file.parentFile, newFileName)
                                    check(file.renameTo(target)) { "ganti nama gagal" }
                                }
                            }
                                .onSuccess {
                                    editing = target
                                    tick++
                                    toast(ctx, if (target != file) "Tersimpan sebagai ${target.name}" else "Tersimpan")
                                }
                                .onFailure { toast(ctx, "Gagal simpan: ${it.message}") }
                        }
                    }) { Icon(Icons.Default.Save, "Simpan") }
                    IconButton(onClick = { editing = null }) { Icon(Icons.Default.Close, "Tutup") }
                }
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }
    }

    pendingImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("Import file") },
            text = {
                Text(
                    if (conflictCount > 0) "$conflictCount file sudah ada di server. Timpa file yang sama, atau lewati dan pertahankan file yang ada?"
                    else "Ekstrak ZIP ke folder file?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingImport = null
                    scope.launch(Dispatchers.IO) {
                        backupBusy = "Mengimpor file…"
                        runCatching { FileBackup.import(ctx, uri, FileBackup.Conflict.OVERWRITE) }
                            .onSuccess { toast(ctx, "Import selesai: ${it.extracted} file, ${it.skipped} dilewati") }
                            .onFailure { toast(ctx, "Import gagal: ${it.message}") }
                        backupBusy = null
                        tick++
                    }
                }) { Text(if (conflictCount > 0) "Timpa" else "Import") }
            },
            dismissButton = {
                Row {
                    if (conflictCount > 0) TextButton(onClick = {
                        pendingImport = null
                        scope.launch(Dispatchers.IO) {
                            backupBusy = "Mengimpor file…"
                            runCatching { FileBackup.import(ctx, uri, FileBackup.Conflict.SKIP) }
                                .onSuccess { toast(ctx, "Import selesai: ${it.extracted} file, ${it.skipped} dilewati") }
                                .onFailure { toast(ctx, "Import gagal: ${it.message}") }
                            backupBusy = null
                            tick++
                        }
                    }) { Text("Lewati") }
                    TextButton(onClick = { pendingImport = null }) { Text("Batal") }
                }
            }
        )
    }

    deleteSel?.let { items ->
        AlertDialog(
            onDismissRequest = { deleteSel = null },
            title = { Text("Hapus ${items.size} item?") },
            text = { Text("Item terpilih beserta seluruh isinya akan dihapus permanen.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteSel = null
                    selected = emptySet()
                    FilesNav.scope.launch {
                        FilesNav.busy.value = "Menghapus ${items.size} item…"
                        items.forEach { runCatching { deleteTree(it) } }
                        FilesNav.busy.value = null
                        FilesNav.refresh.intValue++
                        toast(ctx, "${items.size} item dihapus")
                    }
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteSel = null }) { Text("Batal") } }
        )
    }

    zipItems?.let { items ->
        AlertDialog(
            onDismissRequest = { zipItems = null },
            title = { Text("Kompres ${items.size} item ke ZIP") },
            text = {
                OutlinedTextField(
                    value = zipName,
                    onValueChange = { zipName = it },
                    singleLine = true,
                    label = { Text("Nama arsip") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    var n = zipName.trim()
                    if (!n.endsWith(".zip", ignoreCase = true)) n += ".zip"
                    if (n.length <= 4 || n.contains('/') || n.contains('\\')) {
                        scope.launch { toast(ctx, "Nama arsip tidak valid") }
                    } else {
                        val dest = FileOps.uniqueTarget(cwd, n)
                        zipItems = null
                        selected = emptySet()
                        FilesNav.scope.launch {
                            FilesNav.busy.value = "Mengompres ${items.size} item…"
                            val r = runCatching { FileOps.zip(items, dest) }
                            if (r.isFailure) dest.delete()
                            FilesNav.busy.value = null
                            FilesNav.refresh.intValue++
                            toast(ctx, if (r.isSuccess) "Dibuat: ${dest.name}" else "Kompres gagal: ${r.exceptionOrNull()?.message}")
                        }
                    }
                }) { Text("Kompres") }
            },
            dismissButton = { TextButton(onClick = { zipItems = null }) { Text("Batal") } }
        )
    }

    renaming?.let { f ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(if (f.isDirectory) "Ganti nama folder" else "Ganti nama file") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("Nama baru") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = renameInput.trim()
                    val err = when {
                        n.isEmpty() || n == "." || n == ".." || n.contains('/') || n.contains('\\') -> "Nama tidak valid"
                        n != f.name && File(f.parentFile, n).exists() -> "Sudah ada \"$n\" di folder ini"
                        else -> null
                    }
                    if (err != null) {
                        scope.launch { toast(ctx, err) }
                    } else {
                        renaming = null
                        if (n != f.name) {
                            scope.launch(Dispatchers.IO) {
                                val ok = f.renameTo(File(f.parentFile, n))
                                tick++
                                toast(ctx, if (ok) "Diganti menjadi $n" else "Ganti nama gagal")
                            }
                        }
                    }
                }) { Text("Ganti") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Batal") } }
        )
    }

    toDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Hapus ${f.name}?") },
            text = { Text(if (f.isDirectory) "Seluruh isi folder ikut terhapus." else "File akan dihapus permanen.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) { deleteTree(f); tick++ }
                    toDelete = null
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Batal") } }
        )
    }

    newName?.let { isFolder ->
        AlertDialog(
            onDismissRequest = { newName = null },
            title = { Text(if (isFolder) "Folder baru" else "File baru") },
            text = {
                OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, singleLine = true, label = { Text("Nama") })
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = Zips.safeResolve(cwd, nameInput.trim())
                    if (target != null && nameInput.isNotBlank()) {
                        if (isFolder) target.mkdirs() else { target.parentFile?.mkdirs(); target.createNewFile() }
                        tick++
                    }
                    newName = null
                }) { Text("Buat") }
            },
            dismissButton = { TextButton(onClick = { newName = null }) { Text("Batal") } }
        )
    }
}
