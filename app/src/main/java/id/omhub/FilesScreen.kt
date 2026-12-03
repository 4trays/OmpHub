package id.omphub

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
}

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

    val entries = remember(cwd, tick) {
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

    Column(Modifier.fillMaxSize()) {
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
            ) { Icon(Icons.Default.UploadFile, "Impor file ke folder ini") }
            TipIconButton(
                tip = "Ekspor file: menyimpan seluruh isi folder server sebagai satu file ZIP ke HP",
                onClick = { exporter.launch(FileBackup.suggestedName()) },
                enabled = backupBusy == null,
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Default.FileDownload, "Ekspor file (ZIP)") }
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
        Text(
            "/" + cwd.relativeTo(root).path,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall
        )
        backupBusy?.let {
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
                Column {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (f.isDirectory) {
                            cwd = f
                        } else if (f.length() > 512 * 1024 || looksBinary(f)) {
                            scope.launch { toast(ctx, "File biner / terlalu besar untuk diedit") }
                        } else {
                            editText = f.readText()
                            FilesNav.editName.value = f.name
                            editing = f
                        }
                    }.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(if (f.isDirectory) Icons.Default.Folder else Icons.Default.Description, null)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (f.isFile) Text(humanSize(f.length()), style = MaterialTheme.typography.bodySmall)
                    }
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
                HorizontalDivider()
                }
            }
        }
    }

    BackHandler(enabled = editing != null) { editing = null }
    
    BackHandler(enabled = editing == null && cwd != root) { cwd.parentFile?.let { cwd = it } }

    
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
